package cloud.kanvos.battwidget

import android.Manifest
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import java.time.Duration

const val PATH_MODES_PHONE = "/modes/phone"
const val PATH_MODES_WATCH = "/modes/watch"

/**
 * Tryby na zegarku. Galaxy Watch ma dwa zestawy kluczy w Settings.Global:
 * - Wear OS: `bedtime_mode`, `theater_mode_on` — włączają systemowe tryby (reguły DND, efekty),
 * - Samsung: `setting_bedtime_mode_running_state`, `setting_theater_mode_on` — stan kafelka i ikona
 *   na tarczy; tak zapisuje kafelek Samsunga, sam zapis nie wycisza.
 * Włączając tryb, ustawiamy oba (działa i wygląda tak samo jak z kafelka); stan czytamy z obu.
 * Zapis wymaga WRITE_SECURE_SETTINGS, nadawanego raz przez adb. Prawdziwego trybu snu Samsunga
 * apki nie włączą (uprawnienia z podpisem Samsunga), ale jego tarczę z godziną i „Wyłącz” tak.
 */
object WatchModes {
    private const val TAG = "BattWidgetModes"
    private const val WEAR_SLEEP = "bedtime_mode"
    private const val WEAR_THEATER = "theater_mode_on"
    private const val SEC_SLEEP = "setting_bedtime_mode_running_state"
    private const val SEC_THEATER = "setting_theater_mode_on"
    private val WATCHED = listOf(WEAR_SLEEP, WEAR_THEATER, SEC_SLEEP, SEC_THEATER, "zen_mode")

    data class State(val sleep: Boolean, val theater: Boolean, val dnd: Boolean)

    private class Raw(val wearSleep: Boolean, val secSleep: Boolean, val wearTheater: Boolean, val secTheater: Boolean, val filter: Int) {
        val sleep get() = wearSleep || secSleep
        val theater get() = wearTheater || secTheater
        val state: State
            get() {
                val silenced = filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                    filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                return State(sleep, theater, silenced && !sleep && !theater)
            }
        val sig get() = "${wearSleep.b}${secSleep.b}${wearTheater.b}${secTheater.b}${state.dnd.b}"
    }

    private val Boolean.b get() = if (this) '1' else '0'

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    fun canWrite(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun dndAccess(ctx: Context) = nm(ctx).isNotificationPolicyAccessGranted

    /** Tarcza snu: „wyświetlanie nad innymi” (otwarcie z tła) + podpięta SleepCoverService; oba przez adb. */
    fun canShowCover(ctx: Context) = Settings.canDrawOverlays(ctx) &&
        nm(ctx).isNotificationListenerAccessGranted(ComponentName(ctx, SleepCoverService::class.java))

    /**
     * Sen przyszedł z telefonu: od teraz każde wybudzenie pokazuje tarczę snu (jak w trybie
     * Samsunga). Przy zgaszeniu ekranu Wear OS wraca na tarczę zegarka, dlatego ekran snu
     * otwiera ponownie SleepCoverService po każdym włączeniu ekranu.
     */
    private fun startSleepCover(ctx: Context) {
        prefs(ctx).edit().putBoolean("cover", true).apply()
        if (ctx.getSystemService(PowerManager::class.java).isInteractive) launchCover(ctx)
    }

    /** Wywoływane po włączeniu ekranu. */
    fun showCoverIfWanted(ctx: Context) {
        if (!prefs(ctx).getBoolean("cover", false)) return
        // dzwoniący budzik ma pierwszeństwo, jego ekran otwiera AlarmRinger
        if (AlarmRinger.current != null) return
        if (raw(ctx).sleep) launchCover(ctx) else prefs(ctx).edit().putBoolean("cover", false).apply()
    }

    private fun launchCover(ctx: Context) {
        try {
            ctx.startActivity(
                android.content.Intent(ctx, SleepScreenActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Log.w(TAG, "sleep screen", e)
        }
    }

    /** Sen wyłączony z telefonu; tarcza snu zamknie się sama (obserwuje klucze). */
    private fun hideSleepCover(ctx: Context) {
        prefs(ctx).edit().putBoolean("cover", false).apply()
    }

    val SLEEP_KEYS = listOf(WEAR_SLEEP, SEC_SLEEP)

    fun sleepActive(ctx: Context) = raw(ctx).sleep

    /**
     * „Wyłącz” na tarczy snu. Stan do telefonu wyśle ModesWorker po zmianie kluczy
     * (z opóźnieniem, aż zgaśnie też wyciszenie), a telefon wyłączy Porę snu.
     */
    fun turnOffSleep(ctx: Context) {
        prefs(ctx).edit().putBoolean("cover", false).apply()
        put(ctx, WEAR_SLEEP, false)
        put(ctx, SEC_SLEEP, false)
    }

    private fun get(ctx: Context, key: String): Boolean = try {
        Settings.Global.getInt(ctx.contentResolver, key, 0) == 1
    } catch (e: Exception) {
        Log.w(TAG, "read $key", e)
        false
    }

    private fun put(ctx: Context, key: String, on: Boolean) {
        try {
            Settings.Global.putInt(ctx.contentResolver, key, if (on) 1 else 0)
        } catch (e: Exception) {
            Log.w(TAG, "write $key", e)
        }
    }

    private fun raw(ctx: Context) = Raw(
        wearSleep = get(ctx, WEAR_SLEEP),
        secSleep = get(ctx, SEC_SLEEP),
        wearTheater = get(ctx, WEAR_THEATER),
        secTheater = get(ctx, SEC_THEATER),
        filter = nm(ctx).currentInterruptionFilter,
    )

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("modes", Context.MODE_PRIVATE)

    /**
     * Coś się zmieniło na zegarku. Najpierw sprzątanie: jeśli kafelek Samsunga wyłączył tryb,
     * który włączyliśmy kluczem Wear OS, wyłączamy też ten drugi — inaczej zegarek zostałby wyciszony.
     */
    @Synchronized
    fun onLocalChange(ctx: Context) {
        val p = prefs(ctx)
        var r = raw(ctx)
        val prevSig = p.getString("raw", null)
        if (prevSig != null && canWrite(ctx)) {
            val prevSecSleep = prevSig[1] == '1'
            val prevSecTheater = prevSig[3] == '1'
            var fixed = false
            if (prevSecSleep && !r.secSleep && r.wearSleep) { put(ctx, WEAR_SLEEP, false); fixed = true }
            if (prevSecTheater && !r.secTheater && r.wearTheater) { put(ctx, WEAR_THEATER, false); fixed = true }
            if (fixed) r = raw(ctx)
        }
        // Sen zgasł (np. „Wyłącz” na tarczy snu) — tarcza nie jest już nasza do zamykania
        if (!r.sleep) p.edit().putBoolean("cover", false).apply()
        p.edit().putString("raw", r.sig).apply()
        publish(ctx, r.state)
    }

    private fun publish(ctx: Context, s: State) {
        val p = prefs(ctx)
        val caps = "${canWrite(ctx).b}${dndAccess(ctx).b}${canShowCover(ctx).b}"
        val sig = "${s.sleep.b}${s.theater.b}${s.dnd.b}$caps"
        if (p.getString("sent", null) == sig) return
        val req = PutDataMapRequest.create(PATH_MODES_WATCH).apply {
            dataMap.putBoolean("sleep", s.sleep)
            dataMap.putBoolean("theater", s.theater)
            dataMap.putBoolean("dnd", s.dnd)
            dataMap.putBoolean("can_write", canWrite(ctx))
            dataMap.putBoolean("dnd_access", dndAccess(ctx))
            dataMap.putBoolean("can_cover", canShowCover(ctx))
            dataMap.putLong("ack", p.getLong("phone_ts", 0L))
            dataMap.putLong("ts", System.currentTimeMillis())
        }.asPutDataRequest().setUrgent()
        try {
            runBlocking { Wearable.getDataClient(ctx).putDataItem(req).await() }
            p.edit().putString("sent", sig).apply()
            Log.i(TAG, "sent $s")
        } catch (e: Exception) {
            Log.w(TAG, "publish failed", e)
        }
    }

    /** Telefon przysłał swój stan: ustaw na zegarku to, co się różni. */
    @Synchronized
    fun applyRemote(ctx: Context, map: DataMap) {
        // którą wersję stanu telefonu widzieliśmy — wysyłamy ją z każdym naszym stanem („ack”)
        prefs(ctx).edit()
            .putBoolean("enabled", map.getBoolean("enabled"))
            .putLong("phone_ts", map.getLong("ts"))
            .apply()
        if (!map.getBoolean("enabled")) return
        val sleep = map.getBoolean("sleep")
        val theater = map.getBoolean("theater")
        val dnd = map.getBoolean("dnd")
        val before = raw(ctx)
        Log.i(TAG, "remote sleep=$sleep theater=$theater dnd=$dnd, local ${before.state}")
        if (canWrite(ctx)) {
            if (sleep != before.sleep) {
                put(ctx, WEAR_SLEEP, sleep)
                put(ctx, SEC_SLEEP, sleep)
                if (sleep) startSleepCover(ctx) else hideSleepCover(ctx)
            }
            if (theater != before.theater) {
                put(ctx, WEAR_THEATER, theater)
                put(ctx, SEC_THEATER, theater)
            }
        }
        // DND z telefonu włączamy sami i pamiętamy to („our_dnd”), bo Sen/Kino włączone później
        // je przykrywają — bez tego zostałoby po ich wyłączeniu. Zostające wyciszenie, którego
        // telefon nie chce (np. po trybie Samsunga z kafelka), też zdejmujemy.
        val after = raw(ctx)
        val p = prefs(ctx)
        val ours = p.getBoolean("our_dnd", false)
        val silenced = after.filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            after.filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        val filter = when {
            dnd && !silenced -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
            !dnd && (ours || after.state.dnd) -> NotificationManager.INTERRUPTION_FILTER_ALL
            else -> null
        }
        if (filter != null && dndAccess(ctx)) {
            try {
                nm(ctx).setInterruptionFilter(filter)
                p.edit().putBoolean("our_dnd", filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY).apply()
            } catch (e: Exception) {
                Log.w(TAG, "dnd", e)
            }
        }
        // Bez publikacji tutaj: wyciszenie gaśnie asynchronicznie i odczyt teraz bywa nieaktualny.
        // Stan po ustaleniu wyśle ModesWorker/ModesReceiver (zmiana kluczy lub DND).
    }

    /**
     * Zadanie, które system odpala przy zmianie któregoś z kluczy (tak działa też, gdy apka śpi).
     * Każde odpalenie zużywa zadanie, więc po pracy ustawiamy kolejne.
     */
    fun arm(ctx: Context, policy: ExistingWorkPolicy) {
        val constraints = Constraints.Builder().apply {
            for (k in WATCHED) addContentUriTrigger(Settings.Global.getUriFor(k), false)
            setTriggerContentUpdateDelay(Duration.ofMillis(500))
            setTriggerContentMaxDelay(Duration.ofSeconds(3))
        }.build()
        val req = OneTimeWorkRequestBuilder<ModesWorker>().setConstraints(constraints).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("modes", policy, req)
    }
}

class ModesWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        try {
            WatchModes.onLocalChange(applicationContext)
        } catch (e: Exception) {
            Log.w("BattWidgetModes", "worker", e)
        }
        WatchModes.arm(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }
}

/** DND na zegarku: system wysyła ten broadcast wprost do apek z dostępem do „Nie przeszkadzać”. */
class ModesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                WatchModes.onLocalChange(context.applicationContext)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/**
 * Trzyma proces przy życiu, dopóki system ma ją podpiętą (dostęp do powiadomień nadawany
 * przez adb), żeby móc słuchać włączenia ekranu — tego broadcastu nie da się złapać z manifestu.
 * Samych powiadomień nie czyta.
 */
class SleepCoverService : android.service.notification.NotificationListenerService() {
    private var receiver: BroadcastReceiver? = null

    override fun onListenerConnected() {
        if (receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                WatchModes.showCoverIfWanted(context.applicationContext)
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, r, android.content.IntentFilter(Intent.ACTION_SCREEN_ON),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiver = r
    }

    override fun onListenerDisconnected() {
        receiver?.let { unregisterReceiver(it) }
        receiver = null
    }
}
