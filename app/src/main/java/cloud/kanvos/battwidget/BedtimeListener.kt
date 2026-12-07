package cloud.kanvos.battwidget

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Słuchacz powiadomień patrzy tylko na dwa rodzaje (resztę ignoruje):
 * - Pora snu Pixela (Cyfrowa równowaga) nie ma publicznego API, ale dopóki trwa, wisi jej
 *   stałe powiadomienie na kanale `wind_down_notifications` → Modes. Wyłączenie z zegarka =
 *   akcja „Na razie wyłącz” z tego powiadomienia.
 * - dzwoniący budzik dowolnej apki zegara → Alarms. Wyłączenie/drzemka z zegarka = przycisk
 *   z powiadomienia budzika.
 */
class BedtimeListener : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
        val active = activeNotifications.orEmpty()
        update(active.any(::isBedtime))
        for (sbn in active) Alarms.onPosted(this, sbn)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (isBedtime(sbn)) update(true)
        Alarms.onPosted(this, sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (isWellbeing(sbn)) update(activeNotifications?.any(::isBedtime) == true)
        Alarms.onRemoved(this, sbn)
    }

    // pewniejsze niż broadcast: słuchacz jest stale podpięty przez system
    override fun onInterruptionFilterChanged(interruptionFilter: Int) {
        Modes.onLocalChange(this)
    }

    private fun update(active: Boolean) {
        val p = Modes.prefs(this)
        if (p.getBoolean(Modes.PIXEL_BEDTIME, false) != active) {
            p.edit().putBoolean(Modes.PIXEL_BEDTIME, active).apply()
            Log.i(TAG, "Pixel bedtime: $active")
        }
        Modes.onLocalChange(this)
    }

    /** Naciska ostatnią akcję powiadomienia („Na razie wyłącz”; pierwsza to „Wstrzymaj na 30 min”). */
    private fun turnOffBedtime(): Boolean {
        val sbn = activeNotifications?.firstOrNull(::isBedtime) ?: return false
        val action = sbn.notification.actions?.lastOrNull() ?: return false
        return try {
            action.actionIntent.send()
            true
        } catch (e: Exception) {
            Log.w(TAG, "bedtime off", e)
            false
        }
    }

    /**
     * Przycisk „Wyłącz”/„Drzemka” w powiadomieniu dzwoniącego budzika. Zwykle to sygnał w tle,
     * ale budzik z rutyną (np. budzik Pory snu z Cyfrowej równowagi) Zegar Google wyłącza
     * swoim ekranem — a cudzy ekran z tła otworzy się tylko z przywilejem, patrz Alarms.press.
     */
    private fun pressAlarmAction(key: String, snooze: Boolean): Alarms.Press {
        val sbn = activeNotifications?.firstOrNull { it.key == key }
            ?: activeNotifications?.firstOrNull(Alarms::isFiring)
            ?: return Alarms.Press.FAILED
        val action = findAction(sbn.notification, snooze) ?: return Alarms.Press.FAILED
        val screen = action.actionIntent.isActivity
        Log.i(TAG, "alarm ${if (snooze) "snooze" else "dismiss"}: ${action.title}${if (screen) " (screen)" else ""}")
        return Alarms.press(this, action.actionIntent, screen)
    }

    companion object {
        private const val WELLBEING = "com.google.android.apps.wellbeing"
        private const val CHANNEL = "wind_down_notifications"

        @Volatile
        private var instance: BedtimeListener? = null

        private fun isWellbeing(sbn: StatusBarNotification) = sbn.packageName == WELLBEING

        private fun isBedtime(sbn: StatusBarNotification) =
            isWellbeing(sbn) && sbn.notification.channelId == CHANNEL &&
                sbn.notification.flags and Notification.FLAG_ONGOING_EVENT != 0

        fun component(ctx: Context) = ComponentName(ctx, BedtimeListener::class.java)

        fun hasAccess(ctx: Context) = ctx.getSystemService(android.app.NotificationManager::class.java)
            .isNotificationListenerAccessGranted(component(ctx))

        fun turnOff(): Boolean = instance?.turnOffBedtime() ?: false

        fun pressAlarm(key: String, snooze: Boolean): Alarms.Press =
            instance?.pressAlarmAction(key, snooze) ?: Alarms.Press.FAILED

        private val SNOOZE_WORDS = listOf("snooze", "drzem", "schlummer", "posponer", "rappel", "répét", "posticip")
        private val DISMISS_WORDS = listOf(
            "dismiss", "stop", "turn off", "odrzuć", "wyłącz", "zatrzymaj", "beenden", "ausschalten", "descartar",
            "detener", "arrêter", "ignorer", "interrompi", "disattiva",
        )

        private fun Notification.Action.matches(words: List<String>): Boolean {
            val t = title?.toString()?.lowercase() ?: return false
            return words.any { t.contains(it) }
        }

        /**
         * Apki zegara nie oznaczają przycisków, więc szukamy po nazwie. Gdy nic nie pasuje:
         * „Wyłącz” = ostatni przycisk, który nie jest drzemką, a „Drzemka” = pierwszy z dwóch
         * (tak układa je Zegar Google i Samsunga).
         */
        fun findAction(n: Notification, snooze: Boolean): Notification.Action? {
            val actions = n.actions?.toList().orEmpty()
            if (actions.isEmpty()) return null
            val byName = actions.firstOrNull { it.matches(if (snooze) SNOOZE_WORDS else DISMISS_WORDS) }
            if (byName != null) return byName
            return if (snooze) {
                actions.takeIf { it.size == 2 && !it[1].matches(SNOOZE_WORDS) }?.first()
            } else {
                actions.lastOrNull { !it.matches(SNOOZE_WORDS) }
            }
        }
    }
}
