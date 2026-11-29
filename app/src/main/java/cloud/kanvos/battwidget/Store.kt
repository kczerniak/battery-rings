package cloud.kanvos.battwidget

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import cloud.kanvos.battwidget.widget.BatteryWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import androidx.glance.appwidget.updateAll
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val TAG = "BattWidget"

/** Wspólny zakres korutyn dla krótkich zadań w tle (proces apki żyje tyle, co komponenty). */
val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

data class Snapshot(
    val budsConnected: Boolean,
    val budsName: String,
    val budsAddress: String,
    /** -1 = brak danych z protokołu Samsunga */
    val budsL: Int,
    val budsR: Int,
    val budsCase: Int,
    val budsLCharging: Boolean,
    val budsRCharging: Boolean,
    val budsCaseCharging: Boolean,
    /** Jedna wartość, którą zna Android (HFP); -1 = brak */
    val budsSystem: Int,
    /** Czy kanał RFCOMM do słuchawek jest teraz otwarty */
    val budsLive: Boolean,
    /** Ostatni znany poziom etui tych słuchawek (-1 = brak); słuchawki poza etui często go nie znają */
    val budsCaseLast: Int,
    val budsCaseLastTs: Long,
    val watchConnected: Boolean,
    val watchName: String,
    val watchLevel: Int,
    val watchCharging: Boolean,
    val watchTs: Long,
    /** język interfejsu; jego zmiana wymusza przerysowanie widgetu */
    val uiLocale: String = "",
) {
    val budsHasDetail get() = budsL >= 0 || budsR >= 0
}

object K {
    const val BUDS_CONNECTED = "buds_connected"
    const val BUDS_NAME = "buds_name"
    const val BUDS_ADDR = "buds_addr"
    const val BUDS_L = "buds_l"
    const val BUDS_R = "buds_r"
    const val BUDS_CASE = "buds_case"
    const val BUDS_L_CHG = "buds_l_chg"
    const val BUDS_R_CHG = "buds_r_chg"
    const val BUDS_CASE_CHG = "buds_case_chg"
    const val BUDS_SYSTEM = "buds_system"
    const val BUDS_LIVE = "buds_live"
    const val BUDS_CASE_LAST = "buds_case_last"
    const val BUDS_CASE_LAST_TS = "buds_case_last_ts"
    const val BUDS_CASE_LAST_ADDR = "buds_case_last_addr"
    const val WATCH_BT = "watch_bt"
    const val WATCH_NEARBY = "watch_nearby"
    const val WATCH_NAME = "watch_name"
    const val WATCH_ADDR = "watch_addr"
    const val WATCH_LEVEL = "watch_level"
    const val WATCH_CHG = "watch_chg"
    const val WATCH_TS = "watch_ts"
    const val UI_LOCALE = "ui_locale"
}

object Store {
    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("batt", Context.MODE_PRIVATE)

    private fun logPrefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("log", Context.MODE_PRIVATE)

    fun read(ctx: Context): Snapshot {
        val p = prefs(ctx)
        val addr = p.getString(K.BUDS_ADDR, "") ?: ""
        val caseLastValid = addr.isNotEmpty() && addr == p.getString(K.BUDS_CASE_LAST_ADDR, null)
        return Snapshot(
            budsConnected = p.getBoolean(K.BUDS_CONNECTED, false),
            budsName = p.getString(K.BUDS_NAME, "") ?: "",
            budsAddress = p.getString(K.BUDS_ADDR, "") ?: "",
            budsL = p.getInt(K.BUDS_L, -1),
            budsR = p.getInt(K.BUDS_R, -1),
            budsCase = p.getInt(K.BUDS_CASE, -1),
            budsLCharging = p.getBoolean(K.BUDS_L_CHG, false),
            budsRCharging = p.getBoolean(K.BUDS_R_CHG, false),
            budsCaseCharging = p.getBoolean(K.BUDS_CASE_CHG, false),
            budsSystem = p.getInt(K.BUDS_SYSTEM, -1),
            budsLive = p.getBoolean(K.BUDS_LIVE, false),
            budsCaseLast = if (caseLastValid) p.getInt(K.BUDS_CASE_LAST, -1) else -1,
            budsCaseLastTs = if (caseLastValid) p.getLong(K.BUDS_CASE_LAST_TS, 0L) else 0L,
            watchConnected = p.getBoolean(K.WATCH_BT, false) || p.getBoolean(K.WATCH_NEARBY, false),
            watchName = p.getString(K.WATCH_NAME, "") ?: "",
            watchLevel = p.getInt(K.WATCH_LEVEL, -1),
            watchCharging = p.getBoolean(K.WATCH_CHG, false),
            watchTs = p.getLong(K.WATCH_TS, 0L),
            uiLocale = p.getString(K.UI_LOCALE, "") ?: "",
        )
    }

    fun getString(ctx: Context, key: String): String = prefs(ctx).getString(key, "") ?: ""
    fun getBoolean(ctx: Context, key: String): Boolean = prefs(ctx).getBoolean(key, false)

    /** Zapis + odświeżenie widgetu. */
    fun edit(ctx: Context, block: SharedPreferences.Editor.() -> Unit) {
        prefs(ctx).edit().apply(block).apply()
        refreshWidget(ctx)
    }

    fun refreshWidget(ctx: Context) {
        val app = ctx.applicationContext
        appScope.launch {
            try {
                BatteryWidget().updateAll(app)
            } catch (e: Exception) {
                Log.w(TAG, "updateAll", e)
            }
        }
    }

    fun flow(ctx: Context): Flow<Snapshot> = callbackFlow {
        val p = prefs(ctx)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(read(ctx)) }
        p.registerOnSharedPreferenceChangeListener(listener)
        send(read(ctx))
        awaitClose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()

    // --- prosty dziennik do podglądu w apce (osobny plik, żeby nie budzić widgetu) ---

    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    @Synchronized
    fun log(ctx: Context, msg: String) {
        Log.i(TAG, msg)
        val p = logPrefs(ctx)
        val lines = (p.getString("lines", "") ?: "").lines().filter { it.isNotBlank() }
        val next = (lines + "${fmt.format(Date())} $msg").takeLast(60)
        p.edit().putString("lines", next.joinToString("\n")).apply()
    }

    fun logFlow(ctx: Context): Flow<String> = callbackFlow {
        val p = logPrefs(ctx)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
            trySend(sp.getString("lines", "") ?: "")
        }
        p.registerOnSharedPreferenceChangeListener(listener)
        send(p.getString("lines", "") ?: "")
        awaitClose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()
}
