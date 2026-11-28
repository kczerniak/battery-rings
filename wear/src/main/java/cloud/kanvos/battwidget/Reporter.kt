package cloud.kanvos.battwidget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

private const val TAG = "BattWidgetWear"
const val PATH_DATA = "/battery"
const val PATH_REQUEST = "/battery/request"

/** Czyta baterię zegarka i publikuje ją jako DataItem, który telefon odbiera. */
object Reporter {
    suspend fun push(ctx: Context) {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val name = Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)
            ?: Build.MODEL
        val req = PutDataMapRequest.create(PATH_DATA).apply {
            dataMap.putInt("level", level)
            dataMap.putBoolean("charging", charging)
            dataMap.putString("name", name)
            // znacznik czasu wymusza zmianę DataItemu, więc telefon zawsze dostaje zdarzenie
            dataMap.putLong("ts", System.currentTimeMillis())
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(ctx).putDataItem(req).await()
        Log.i(TAG, "wysłano: $level% charging=$charging")
    }

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        wm.enqueueUniquePeriodicWork(
            "push",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<PushWorker>(15, TimeUnit.MINUTES).build(),
        )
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
        Log.w(TAG, "push nieudany", e)
        Result.retry()
    }
}

/** Telefon prosi o świeży odczyt (przy odświeżeniu widgetu, po połączeniu itd.). */
class WatchListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != PATH_REQUEST) return
        Reporter.schedule(this)
        // onMessageReceived działa w wątku w tle, więc blokowanie jest tu w porządku
        try {
            runBlocking { Reporter.push(this@WatchListenerService) }
        } catch (e: Exception) {
            Log.w(TAG, "push na żądanie nieudany", e)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Reporter.schedule(context)
        Reporter.pushSoon(context)
    }
}
