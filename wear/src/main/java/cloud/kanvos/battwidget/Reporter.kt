package cloud.kanvos.battwidget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private const val TAG = "BattWidgetWear"
const val PATH_DATA = "/battery"
const val PATH_REQUEST = "/battery/request"

data class Reading(val level: Int, val charging: Boolean)

/** Czyta baterię zegarka i publikuje ją jako DataItem, który telefon odbiera. */
object Reporter {
    fun read(ctx: Context): Reading {
        // null receiver = tylko odczyt ostatniego (sticky) stanu baterii, nic nie rejestrujemy na stałe
        val i = ContextCompat.registerReceiver(
            ctx, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val level = ctx.getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        // "podłączony do ładowarki", także gdy bateria już pełna
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return Reading(level, plugged)
    }

    suspend fun push(ctx: Context, r: Reading = read(ctx)) {
        val name = Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)
            ?: Build.MODEL
        val req = PutDataMapRequest.create(PATH_DATA).apply {
            dataMap.putInt("level", r.level)
            dataMap.putBoolean("charging", r.charging)
            dataMap.putString("name", name)
            // wersja apki: telefon wysyła nowszą, jeśli zegarek odstaje
            dataMap.putLong("ver", WatchUpdater.versionCode(ctx))
            dataMap.putString("ver_name", WatchUpdater.versionName(ctx))
            dataMap.putBoolean("can_install", WatchUpdater.canInstall(ctx))
            // ekran budzika z telefonu otwiera się z tła tylko z „wyświetlaniem nad innymi”
            dataMap.putBoolean("can_ring", AlarmRinger.canRing(ctx))
            // znacznik czasu wymusza zmianę DataItemu, więc telefon zawsze dostaje zdarzenie
            dataMap.putLong("ts", System.currentTimeMillis())
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(ctx).putDataItem(req).await()
        Log.i(TAG, "sent: ${r.level}% charging=${r.charging}")
    }

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        wm.enqueueUniquePeriodicWork(
            "push",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<PushWorker>(15, TimeUnit.MINUTES).build(),
        )
        armCharging(ctx, ExistingWorkPolicy.KEEP)
    }

    /** Zadanie, które system odpala dopiero po podłączeniu ładowarki. */
    fun armCharging(ctx: Context, policy: ExistingWorkPolicy) {
        val req = OneTimeWorkRequestBuilder<ChargingWorker>()
            .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("charging", policy, req)
    }

    fun pushSoon(ctx: Context) {
        WorkManager.getInstance(ctx).enqueue(OneTimeWorkRequestBuilder<PushWorker>().build())
    }
}

class PushWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = try {
        Reporter.push(applicationContext)
        Result.success()
    } catch (e: Exception) {
        Log.w(TAG, "push failed", e)
        Result.retry()
    }
}

/**
 * Startuje, gdy zegarek trafi na ładowarkę: od razu wysyła "ładuje się", potem
 * kolejne % w miarę ładowania. Po odłączeniu system przerywa zadanie (warunek
 * "ładuje się" przestaje być spełniony) i w `finally` wysyłamy stan bez ładowania.
 * Zadanie trzyma zegarek wybudzony, ale tylko na ładowarce.
 */
class ChargingWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val started = SystemClock.elapsedRealtime()
        var last: Reading? = null
        try {
            // limit zadań w tle to 10 min, kończymy wcześniej i ustawiamy kolejne
            while (SystemClock.elapsedRealtime() - started < 8 * 60_000L) {
                val now = Reporter.read(ctx)
                if (now != last) {
                    Reporter.push(ctx, now)
                    last = now
                }
                if (!now.charging) break
                delay(20_000)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "ChargingWorker", e)
        } finally {
            val now = Reporter.read(ctx)
            if (now != last) {
                withContext(NonCancellable) {
                    try { Reporter.push(ctx, now) } catch (e: Exception) { Log.w(TAG, "final push failed", e) }
                }
            }
        }
        // kolejna runda: ruszy od razu, jeśli nadal ładuje, albo przy następnym podłączeniu
        Reporter.armCharging(ctx, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }
}

/** Telefon prosi o świeży odczyt (przy odświeżeniu widgetu, po połączeniu itd.), zmienia tryb albo dzwoni budzikiem. */
class WatchListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type != DataEvent.TYPE_CHANGED) continue
            when (e.dataItem.uri.path) {
                PATH_MODES_PHONE -> {
                    WatchModes.applyRemote(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                    WatchModes.arm(this, ExistingWorkPolicy.KEEP)
                }
                PATH_UPDATE_APK -> WatchUpdater.arm(this, fresh = true)
            }
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            PATH_ALARM_RING -> return AlarmRinger.start(this, DataMap.fromByteArray(event.data), event.sourceNodeId)
            PATH_ALARM_STOP -> return AlarmRinger.stop(this, DataMap.fromByteArray(event.data).getString("key"))
            PATH_REQUEST -> Unit
            else -> return
        }
        Reporter.schedule(this)
        WatchModes.arm(this, ExistingWorkPolicy.KEEP)
        WatchUpdater.arm(this, fresh = false)
        // onMessageReceived działa w wątku w tle, więc blokowanie jest tu w porządku
        try {
            runBlocking { Reporter.push(this@WatchListenerService) }
        } catch (e: Exception) {
            Log.w(TAG, "on-request push failed", e)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) WatchUpdater.onReplaced(context)
        WatchUpdater.arm(context, fresh = false)
        Reporter.schedule(context)
        Reporter.pushSoon(context)
        WatchModes.arm(context, ExistingWorkPolicy.KEEP)
    }
}
