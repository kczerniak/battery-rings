package cloud.kanvos.battwidget

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Pora snu Pixela (Cyfrowa równowaga) nie ma publicznego API, ale dopóki trwa, wisi jej
 * stałe powiadomienie na kanale `wind_down_notifications`. Słuchacz powiadomień patrzy tylko
 * na to jedno (resztę ignoruje) i daje znać Modes. Wyłączenie z zegarka = akcja
 * „Na razie wyłącz” z tego powiadomienia.
 */
class BedtimeListener : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
        update(activeNotifications?.any(::isBedtime) == true)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (isBedtime(sbn)) update(true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (isWellbeing(sbn)) update(activeNotifications?.any(::isBedtime) == true)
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
    }
}
