package cloud.kanvos.battwidget

import android.app.Activity
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Budzik z telefonu dzwoni też na zegarku, a wyłącza się go na którymkolwiek z nich.
 * Dzwoniący budzik dowolnej apki zegara to powiadomienie kategorii „alarm” z pełnoekranowym
 * intentem; widzi je BedtimeListener. Zegarek pokazuje wtedy własny ekran dzwonka (Alarmu
 * Samsunga nie da się uruchomić na żądanie), a jego „Wyłącz”/„Drzemka” wraca tu wiadomością
 * i naciskamy odpowiedni przycisk w powiadomieniu budzika.
 */
object Alarms {
    private const val TAG = "BattWidgetAlarm"
    const val PATH_RING = "/alarm/ring"
    const val PATH_STOP = "/alarm/stop"
    const val PATH_ACTION = "/alarm/action"
    const val TEST_KEY = "test"

    private const val ENABLED = "enabled"
    private const val RINGING = "ringing"
    /** Czy zegarek umie pokazać ekran dzwonka (brak klucza = zegarek jeszcze się nie odezwał). */
    const val WATCH_CAN_RING = "watch_can_ring"

    fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("alarms", Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean(ENABLED, false)

    fun setEnabled(ctx: Context, on: Boolean) {
        val ringing = ringing(ctx)
        prefs(ctx).edit().putBoolean(ENABLED, on).remove(RINGING).apply()
        Store.log(ctx, ctx.getString(if (on) R.string.log_alarms_on else R.string.log_alarms_off))
        if (!on) for (key in ringing) sendAsync(ctx, PATH_STOP, DataMap().apply { putString("key", key) })
    }

    private fun ringing(ctx: Context): Set<String> = prefs(ctx).getStringSet(RINGING, emptySet()) ?: emptySet()

    /** Dzwoniący budzik (albo minutnik): kategoria „alarm” i ekran na pełny ekran. */
    fun isFiring(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        return n.category == Notification.CATEGORY_ALARM && n.fullScreenIntent != null
    }

    @Synchronized
    fun onPosted(ctx: Context, sbn: StatusBarNotification) {
        if (!enabled(ctx) || !isFiring(sbn)) return
        val ringing = ringing(ctx)
        // to samo powiadomienie bywa aktualizowane; dzwonimy raz, do jego zniknięcia
        if (sbn.key in ringing) return
        prefs(ctx).edit().putStringSet(RINGING, ringing + sbn.key).apply()
        val n = sbn.notification
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val label = listOf(title, text).filter { it.isNotBlank() }.joinToString(" · ")
        Store.log(ctx, ctx.getString(R.string.log_alarm_sent, label.ifEmpty { sbn.packageName }))
        sendAsync(ctx, PATH_RING, DataMap().apply {
            putString("key", sbn.key)
            putString("title", title)
            putBoolean("snooze", BedtimeListener.findAction(n, snooze = true) != null)
        })
    }

    @Synchronized
    fun onRemoved(ctx: Context, sbn: StatusBarNotification) {
        val ringing = ringing(ctx)
        if (sbn.key !in ringing) return
        prefs(ctx).edit().putStringSet(RINGING, ringing - sbn.key).apply()
        sendAsync(ctx, PATH_STOP, DataMap().apply { putString("key", sbn.key) })
    }

    /** Próbny dzwonek na zegarku; jego odpowiedź trafia tylko do dziennika. */
    fun test(ctx: Context) {
        sendAsync(ctx, PATH_RING, DataMap().apply {
            putString("key", TEST_KEY)
            putString("title", ctx.getString(R.string.alarm_test_title))
            putBoolean("snooze", true)
        })
    }

    enum class Press { DONE, NEEDS_OVERLAY, FAILED }

    /** Powiązane urządzenie (CDM, np. słuchawki) daje apce przywilej otwierania ekranów z tła. */
    private fun hasCompanion(ctx: Context) =
        ctx.getSystemService(CompanionDeviceManager::class.java)?.myAssociations?.isNotEmpty() == true

    /** Czy przycisk otwierający ekran (budzik z rutyną) zadziała z zegarka. */
    fun canOpenScreens(ctx: Context) = hasCompanion(ctx) || Settings.canDrawOverlays(ctx)

    /**
     * Od Androida 14 nadawca PendingIntent musi jawnie użyczyć swojego przywileju otwierania
     * ekranów z tła; bez tego ekran Zegara po cichu się nie otwiera.
     */
    @Suppress("DEPRECATION")
    fun backgroundStart(): Bundle? = when {
        Build.VERSION.SDK_INT >= 36 -> ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS)
            .toBundle()
        Build.VERSION.SDK_INT >= 34 -> ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .toBundle()
        else -> null
    }

    /**
     * Naciska przycisk powiadomienia. Przycisk-ekran z samą zgodą „wyświetlanie nad innymi”
     * idzie przez AlarmActionActivity: ta zgoda pozwala otworzyć NASZ ekran z tła, a dopiero
     * z widocznego okna Android przepuści cudzy.
     */
    fun press(ctx: Context, pi: PendingIntent, screen: Boolean): Press = try {
        when {
            !screen || hasCompanion(ctx) -> pi.send(ctx, 0, null, null, null, null, backgroundStart())
            Settings.canDrawOverlays(ctx) -> ctx.startActivity(
                Intent(ctx, AlarmActionActivity::class.java)
                    .putExtra(AlarmActionActivity.EXTRA_PI, pi)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
            else -> {
                pi.send(ctx, 0, null, null, null, null, backgroundStart())
                return Press.NEEDS_OVERLAY
            }
        }
        Press.DONE
    } catch (e: Exception) {
        Log.w(TAG, "alarm action", e)
        Press.FAILED
    }

    /** Zegarek: „Wyłącz” albo „Drzemka”. */
    fun onWatchAction(ctx: Context, map: DataMap) {
        val key = map.getString("key") ?: return
        val snooze = map.getString("action") == "snooze"
        val what = ctx.getString(if (snooze) R.string.alarm_snooze else R.string.alarm_turn_off)
        if (key == TEST_KEY) {
            Store.log(ctx, ctx.getString(R.string.log_alarm_test, what))
            return
        }
        when (BedtimeListener.pressAlarm(key, snooze)) {
            Press.DONE -> Store.log(ctx, ctx.getString(if (snooze) R.string.log_alarm_snoozed else R.string.log_alarm_dismissed))
            Press.NEEDS_OVERLAY -> Store.log(ctx, ctx.getString(R.string.log_alarm_needs_overlay))
            Press.FAILED -> Store.log(ctx, ctx.getString(R.string.log_alarm_action_failed, what))
        }
    }

    fun onWatchData(ctx: Context, map: DataMap) {
        if (map.containsKey("can_ring")) {
            val can = map.getBoolean("can_ring")
            val p = prefs(ctx)
            if (!p.contains(WATCH_CAN_RING) || p.getBoolean(WATCH_CAN_RING, false) != can) {
                p.edit().putBoolean(WATCH_CAN_RING, can).apply()
            }
        }
    }

    private fun sendAsync(ctx: Context, path: String, map: DataMap) {
        val app = ctx.applicationContext
        appScope.launch {
            try {
                val nodes = Wearable.getCapabilityClient(app)
                    .getCapability(WatchLink.CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
                val messages = Wearable.getMessageClient(app)
                for (n in nodes) messages.sendMessage(n.id, path, map.toByteArray()).await()
                Log.i(TAG, "$path → ${nodes.size} node(s)")
            } catch (e: Exception) {
                Log.w(TAG, "send $path", e)
                Store.log(app, app.getString(R.string.log_watch_error, "${e.javaClass.simpleName}: ${e.message}"))
            }
        }
    }

    fun flow(ctx: Context): Flow<Int> = callbackFlow {
        val p = prefs(ctx)
        var n = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(++n) }
        p.registerOnSharedPreferenceChangeListener(listener)
        send(n)
        awaitClose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()
}

/**
 * Niewidoczny ekran na ułamek sekundy: z jego okna naciskamy przycisk budzika, który otwiera
 * ekran Zegara (budzik z rutyną). Startuje z tła dzięki „wyświetlaniu nad innymi”.
 */
class AlarmActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        val pi = intent.getParcelableExtra(EXTRA_PI, PendingIntent::class.java)
        try {
            pi?.send(this, 0, null, null, null, null, Alarms.backgroundStart())
        } catch (e: Exception) {
            Log.w("BattWidgetAlarm", "alarm action (screen)", e)
        }
        finish()
    }

    companion object {
        const val EXTRA_PI = "pi"
    }
}
