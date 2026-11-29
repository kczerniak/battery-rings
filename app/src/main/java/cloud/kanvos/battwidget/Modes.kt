package cloud.kanvos.battwidget

import android.Manifest
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.provider.CalendarContract
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/**
 * Stan trybów po jednej stronie. `dnd` = wyciszenie czymś innym niż Sen/Kino
 * (ręczne DND albo inny tryb), bo Sen i Kino same też wyciszają.
 */
data class ModeState(val sleep: Boolean, val theater: Boolean, val dnd: Boolean) {
    fun put(map: DataMap) {
        map.putBoolean("sleep", sleep)
        map.putBoolean("theater", theater)
        map.putBoolean("dnd", dnd)
    }

    companion object {
        fun of(map: DataMap) = ModeState(map.getBoolean("sleep"), map.getBoolean("theater"), map.getBoolean("dnd"))
    }
}

/**
 * Synchronizacja trybów z zegarkiem. Apka nie ma własnych trybów: steruje nią to, co użytkownik
 * ma na telefonie, bo cudzych trybów Android nie pozwala apkom ani odczytać, ani włączyć.
 * - Sen = Pora snu Pixela (wykrywana po powiadomieniu, patrz BedtimeListener).
 * - Kino = telefon wyciszony, a w wybranym kalendarzu trwa wydarzenie (tak włącza się tryb
 *   Kino użytkownika); moment włączenia wyznacza jego tryb, apka tylko rozpoznaje, co to jest.
 * - DND = każde inne wyciszenie.
 * Zegarek → telefon: Sen/Kino/DND z zegarka wyciszają telefon zwykłym DND („lustro”);
 * wyłączenie Snu gasi też Porę snu. Kina z kalendarza wyłączyć się nie da (nie jest nasze).
 *
 * Każda strona publikuje swój stan jako DataItem przy każdej zmianie, druga stosuje różnice.
 * Zastosowanie zmiany wywołuje lokalne zdarzenie i publikację tego samego stanu,
 * a druga strona widzi, że nic się nie różni — pętla się zamyka.
 */
object Modes {
    const val PATH_PHONE = "/modes/phone"
    const val PATH_WATCH = "/modes/watch"

    private const val ENABLED = "enabled"
    private const val SENT = "sent"
    private const val SENT_TS = "sent_ts"
    /** który tryb zegarka odzwierciedla nasze DND na telefonie: "", "sleep", "theater", "dnd" */
    private const val MIRROR = "mirror"
    const val PHONE = "phone_state"
    const val WATCH = "watch_state"
    const val WATCH_CAN_WRITE = "watch_can_write"
    const val WATCH_DND_ACCESS = "watch_dnd_access"
    const val WATCH_CAN_COVER = "watch_can_cover"
    const val WATCH_TS = "watch_ts"
    /** Pora snu Pixela trwa (ustawia BedtimeListener) */
    const val PIXEL_BEDTIME = "pixel_bedtime"
    /** kalendarz, z którego włącza się Kino (-1 = brak) */
    const val KINO_CALENDAR = "kino_calendar"

    fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("modes", Context.MODE_PRIVATE)

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean(ENABLED, false)
    fun hasAccess(ctx: Context) = nm(ctx).isNotificationPolicyAccessGranted

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(ENABLED, on).remove(SENT).apply()
        Store.log(ctx, ctx.getString(if (on) R.string.log_modes_on else R.string.log_modes_off))
        if (!on) setMirror(ctx, "")
        publishAsync(ctx)
    }

    /** Wersja 0.4.0 przed poprawką tworzyła własne tryby „Sen” i „Kino”; sprzątamy je. */
    fun removeLegacyRules(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("legacy_cleaned", false)) return
        try {
            for ((id, rule) in nm(ctx).automaticZenRules) {
                if (rule.conditionId?.authority == ctx.packageName) nm(ctx).removeAutomaticZenRule(id)
            }
            p.edit().putBoolean("legacy_cleaned", true).remove("sleep_rule").remove("theater_rule").apply()
        } catch (e: Exception) {
            // bez dostępu do „Nie przeszkadzać” się nie da; spróbujemy po jego nadaniu
        }
    }

    private fun pixelBedtime(ctx: Context) =
        prefs(ctx).getBoolean(PIXEL_BEDTIME, false) && BedtimeListener.hasAccess(ctx)

    fun readLocal(ctx: Context): ModeState {
        val filter = nm(ctx).currentInterruptionFilter
        val silenced = filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        val mirror = if (silenced) prefs(ctx).getString(MIRROR, "") else ""
        // Pora snu liczy się, gdy faktycznie wycisza (wstrzymana na 30 min — nie)
        val sleep = (silenced && pixelBedtime(ctx)) || mirror == "sleep"
        val theater = !sleep && ((silenced && KinoCalendar.eventNow(ctx)) || mirror == "theater")
        return ModeState(sleep, theater, silenced && !sleep && !theater)
    }

    /** Coś się zmieniło na telefonie (tryb, DND): zapisz i wyślij, jeśli inne niż ostatnio. */
    fun onLocalChange(ctx: Context) {
        if (!enabled(ctx)) return
        // nasze DND ktoś wyłączył (np. kafelkiem Tryby) — lustro przestaje obowiązywać
        if (nm(ctx).currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
            prefs(ctx).edit().putString(MIRROR, "").apply()
        }
        publishAsync(ctx)
    }

    fun publishAsync(ctx: Context) {
        val app = ctx.applicationContext
        appScope.launch {
            try {
                publish(app)
            } catch (e: Exception) {
                Store.log(app, ctx.getString(R.string.log_modes_error, "${e.javaClass.simpleName}: ${e.message}"))
            }
        }
    }

    /** Zdarzenia przychodzą parami (DND + stan trybu); bez blokady oba wysłałyby to samo. */
    private val publishLock = Mutex()

    private suspend fun publish(ctx: Context) = publishLock.withLock {
        val on = enabled(ctx)
        val s = readLocal(ctx)
        val sig = "$on:$s"
        val p = prefs(ctx)
        p.edit().putString(PHONE, encode(s)).apply()
        if (p.getString(SENT, null) == sig) return@withLock
        val ts = System.currentTimeMillis()
        val req = PutDataMapRequest.create(PATH_PHONE).apply {
            dataMap.putBoolean("enabled", on)
            s.put(dataMap)
            dataMap.putLong("ts", ts)
        }.asPutDataRequest().setUrgent()
        // przed wysyłką: odpowiedzi zegarka na wcześniejsze stany od tej chwili są nieaktualne
        p.edit().putLong(SENT_TS, ts).apply()
        Wearable.getDataClient(ctx).putDataItem(req).await()
        p.edit().putString(SENT, sig).apply()
        if (on) Store.log(ctx, ctx.getString(R.string.log_modes_sent, describe(ctx, s)))
    }

    /** Zegarek przysłał swój stan: zastosuj na telefonie to, co się różni. */
    fun applyRemote(ctx: Context, map: DataMap) {
        val remote = ModeState.of(map)
        prefs(ctx).edit()
            .putString(WATCH, encode(remote))
            .putBoolean(WATCH_CAN_WRITE, map.getBoolean("can_write"))
            .putBoolean(WATCH_DND_ACCESS, map.getBoolean("dnd_access"))
            .putBoolean(WATCH_CAN_COVER, map.getBoolean("can_cover"))
            .putLong(WATCH_TS, map.getLong("ts"))
            .apply()
        if (!enabled(ctx)) return
        // Zegarek potwierdza („ack”), który nasz stan już widział. Jeśli nie widział ostatniego,
        // to jest spóźniona odpowiedź na starszy stan (np. DND tuż przed Porą snu) — pomijamy;
        // zegarek dostanie nasz nowszy stan i odeśle aktualny. Przy konflikcie wygrywa telefon.
        if (map.getLong("ack", 0L) < prefs(ctx).getLong(SENT_TS, 0L)) return
        val local = readLocal(ctx)
        if (remote == local) return
        Store.log(ctx, ctx.getString(R.string.log_modes_received, describe(ctx, remote)))
        try {
            // Sen wyłączony na zegarku gasi też Porę snu (włączyć jej z zewnątrz się nie da)
            if (local.sleep && !remote.sleep && pixelBedtime(ctx) && !BedtimeListener.turnOff()) {
                Store.log(ctx, ctx.getString(R.string.log_bedtime_off_failed))
            }
            val mirror = prefs(ctx).getString(MIRROR, "") ?: ""
            val keep = when (mirror) {
                "sleep" -> remote.sleep
                "theater" -> remote.theater
                "dnd" -> remote.dnd
                else -> false
            }
            val next = when {
                keep -> mirror
                remote.sleep && !local.sleep -> "sleep"
                remote.theater && !local.theater -> "theater"
                remote.dnd && !local.dnd -> "dnd"
                else -> ""
            }
            setMirror(ctx, next)
        } catch (e: Exception) {
            Store.log(ctx, ctx.getString(R.string.log_modes_error, "${e.javaClass.simpleName}: ${e.message}"))
        }
        onLocalChange(ctx)
    }

    /** Lustro trybu zegarka = zwykłe DND na telefonie, włączane i wyłączane tylko przez nas. */
    private fun setMirror(ctx: Context, next: String) {
        val p = prefs(ctx)
        val prev = p.getString(MIRROR, "") ?: ""
        if (prev == next) return
        p.edit().putString(MIRROR, next).apply()
        if (!hasAccess(ctx)) return
        if (prev.isEmpty()) {
            nm(ctx).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        } else if (next.isEmpty()) {
            // od Androida 15 wyłącza tylko DND tej apki, nie tryby użytkownika
            nm(ctx).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        }
    }

    fun describe(ctx: Context, s: ModeState): String {
        val on = buildList {
            if (s.sleep) add(ctx.getString(R.string.mode_sleep))
            if (s.theater) add(ctx.getString(R.string.mode_theater))
            if (s.dnd) add(ctx.getString(R.string.mode_dnd))
        }
        return if (on.isEmpty()) ctx.getString(R.string.modes_none) else on.joinToString(", ")
    }

    private fun encode(s: ModeState) = "${s.sleep.b}${s.theater.b}${s.dnd.b}"
    private val Boolean.b get() = if (this) '1' else '0'

    fun decode(v: String?): ModeState? =
        v?.takeIf { it.length == 3 }?.let { ModeState(it[0] == '1', it[1] == '1', it[2] == '1') }

    fun flow(ctx: Context): Flow<Int> = callbackFlow {
        val p = prefs(ctx)
        var n = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(++n) }
        p.registerOnSharedPreferenceChangeListener(listener)
        send(n)
        awaitClose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()
}

/** Kalendarz, z którego wydarzeń włącza się tryb Kino użytkownika. */
object KinoCalendar {
    data class Cal(val id: Long, val name: String, val account: String)

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun selected(ctx: Context) = Modes.prefs(ctx).getLong(Modes.KINO_CALENDAR, -1L)

    fun select(ctx: Context, id: Long) {
        Modes.prefs(ctx).edit().putLong(Modes.KINO_CALENDAR, id).apply()
        Modes.onLocalChange(ctx)
    }

    fun calendars(ctx: Context): List<Cal> {
        if (!hasPermission(ctx)) return emptyList()
        val out = mutableListOf<Cal>()
        ctx.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
            ),
            "${CalendarContract.Calendars.VISIBLE} = 1", null,
            "${CalendarContract.Calendars.ACCOUNT_NAME}, ${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME}",
        )?.use { c ->
            while (c.moveToNext()) out += Cal(c.getLong(0), c.getString(1) ?: "?", c.getString(2) ?: "")
        }
        return out
    }

    /** Czy w wybranym kalendarzu trwa teraz wydarzenie (bez całodniowych i odrzuconych). */
    fun eventNow(ctx: Context): Boolean {
        val id = selected(ctx)
        if (id < 0 || !hasPermission(ctx)) return false
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 24 * 3600_000L)
            ContentUris.appendId(it, now + 3600_000L)
        }.build()
        return try {
            ctx.contentResolver.query(
                uri,
                arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END),
                "${CalendarContract.Instances.CALENDAR_ID} = ? AND ${CalendarContract.Instances.ALL_DAY} = 0 AND " +
                    "${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED}",
                arrayOf(id.toString()), null,
            )?.use { c ->
                // tryb startuje równo z wydarzeniem; minuta zapasu na różnice zegarów
                var any = false
                while (!any && c.moveToNext()) any = c.getLong(0) <= now + 60_000 && c.getLong(1) > now
                any
            } ?: false
        } catch (e: Exception) {
            false
        }
    }
}

/**
 * Zmiana DND/trybu na telefonie. System wysyła ten broadcast wprost do apek
 * z dostępem do „Nie przeszkadzać”.
 */
class ModesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED,
            NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED -> {
                val pending = goAsync()
                val app = context.applicationContext
                appScope.launch {
                    try {
                        Modes.removeLegacyRules(app)
                        Modes.onLocalChange(app)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}
