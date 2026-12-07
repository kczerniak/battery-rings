package cloud.kanvos.battwidget

import android.Manifest
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.companion.CompanionDeviceManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cloud.kanvos.battwidget.widget.BatteryWidgetReceiver

/** Ustawienia → Tryby (stała ukryta w SDK) */
private const val ZEN_SETTINGS = "android.settings.ZEN_MODE_SETTINGS"

class MainActivity : ComponentActivity() {

    private fun uiPrefs() = getSharedPreferences("ui", MODE_PRIVATE)

    companion object {
        private const val LOG_OPEN = "log_open"

        /** Czy ekran apki jest na wierzchu (wtedy potwierdzenie instalacji otwiera się od razu). */
        @Volatile
        var visible = false
    }

    private val tick = mutableIntStateOf(0)

    /** Wynik ręcznego sprawdzenia aktualizacji pokazany już w dymku. */
    private var toastedCheck = 0L

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        tick.intValue++
        refresh()
    }

    private val backgroundResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        tick.intValue++
        if (backgroundAllowed()) Store.log(this, getString(R.string.log_background_allowed))
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toastedCheck = Updater.prefs(this).getLong(Updater.MANUAL_TS, 0L)
        setContent {
            val ctx = LocalContext.current
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        tick.intValue++
        refresh()
        Updater.onAppResumed(this)
    }

    override fun onPause() {
        super.onPause()
        visible = false
    }

    private fun refresh() {
        Modes.removeLegacyRules(this)
        Modes.onLocalChange(this)
        if (!Bt.hasPermission(this)) return
        Bt.resync(this)
        WatchLink.requestAsync(this)
    }

    private fun missingPermissions() = listOf(
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.POST_NOTIFICATIONS,
    ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /**
     * Wyłączona optymalizacja baterii = Android pozwala startować usługę słuchawek z tła
     * (po połączeniu Buds, bez otwierania apki). Powiązanie przez CDM też to daje, ale jego
     * okno wyszukiwania nie widzi już sparowanych słuchawek, więc się nie nadaje.
     */
    private fun backgroundAllowed() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) ||
            getSystemService(CompanionDeviceManager::class.java).myAssociations.isNotEmpty()

    @SuppressLint("BatteryLife") // apka spoza Sklepu Play, a działanie w tle to jej cała rola
    private fun requestBackground() {
        backgroundResult.launch(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        )
    }

    private val widgetComponent get() = ComponentName(this, BatteryWidgetReceiver::class.java)

    private fun hasWidget() =
        AppWidgetManager.getInstance(this).getAppWidgetIds(widgetComponent).isNotEmpty()

    /** Launcher pokazuje własne okienko "Dodać do ekranu głównego?" */
    private fun pinWidget() {
        val awm = AppWidgetManager.getInstance(this)
        if (awm.isRequestPinAppWidgetSupported) {
            awm.requestPinAppWidget(widgetComponent, null, null)
        } else {
            Store.log(this, getString(R.string.log_pin_unsupported))
        }
    }

    @Composable
    private fun Screen() {
        val ctx = LocalContext.current
        val s by remember { Store.flow(ctx) }.collectAsState(Store.read(ctx))
        val log by remember { Store.logFlow(ctx) }.collectAsState("")
        @Suppress("UNUSED_VARIABLE") val t = tick.intValue // przelicza uprawnienia po powrocie
        val missing = missingPermissions()
        val background = backgroundAllowed()

        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val watch = when {
                        s.watchConnected && s.watchLevel >= 0 ->
                            "${s.watchName} ${s.watchLevel}%${if (s.watchCharging) " ⚡" else ""}"
                        s.watchConnected -> stringResource(R.string.watch_waiting)
                        else -> stringResource(R.string.watch_not_connected)
                    }
                    Text(stringResource(R.string.label_watch) + ": " + watch)
                    val buds = if (!s.budsConnected) stringResource(R.string.buds_not_connected) else buildString {
                        append(s.budsName)
                        if (s.budsHasDetail) {
                            append("  ")
                            append(stringResource(R.string.buds_detail, lvl(s.budsL), lvl(s.budsR), caseText(s)))
                        }
                        if (s.budsSystem >= 0) append("  " + stringResource(R.string.buds_system, s.budsSystem))
                    }
                    Text(stringResource(R.string.label_buds) + ": " + buds)
                    if (s.budsConnected) Text(
                        stringResource(if (s.budsLive) R.string.rfcomm_connected else R.string.rfcomm_none),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            if (missing.isNotEmpty()) {
                Button(onClick = { permissions.launch(missing.toTypedArray()) }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.btn_permissions))
                }
            }

            if (!background) {
                Button(onClick = { requestBackground() }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.btn_background))
                }
            } else {
                Text(stringResource(R.string.background_allowed), style = MaterialTheme.typography.bodySmall)
            }

            ModesCard()

            AlarmsCard()

            UpdatesCard(s.watchConnected)

            if (!hasWidget()) {
                Button(onClick = { pinWidget() }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.btn_add_widget))
                }
            }

            OutlinedButton(onClick = { refresh() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.btn_refresh)) }

            // dziennik domyślnie zwinięty; wybór zapamiętany między uruchomieniami
            var logOpen by remember { mutableStateOf(uiPrefs().getBoolean(LOG_OPEN, false)) }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        logOpen = !logOpen
                        uiPrefs().edit().putBoolean(LOG_OPEN, logOpen).apply()
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.log_title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(if (logOpen) R.string.log_hide else R.string.log_show) + if (logOpen) " ▴" else " ▾",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (logOpen) {
                Text(
                    log.lines().reversed().joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
            }
        }
    }

    @Composable
    private fun ModesCard() {
        val ctx = LocalContext.current
        // .value czytane tutaj: dopiero odczyt zapisuje kartę na zmiany (samo `by` bez użycia nic nie robi)
        @Suppress("UNUSED_VARIABLE") val changes = remember { Modes.flow(ctx) }.collectAsState(0).value
        @Suppress("UNUSED_VARIABLE") val t = tick.intValue
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.modes_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.modes_desc), style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = Modes.enabled(ctx),
                        onCheckedChange = { Modes.setEnabled(ctx, it); tick.intValue++ },
                    )
                }
                if (!Modes.enabled(ctx)) return@Column
                if (!Modes.hasAccess(ctx)) {
                    Button(
                        onClick = { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
                        Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.btn_dnd_access)) }
                }
                if (!BedtimeListener.hasAccess(ctx)) {
                    Button(onClick = { openListenerAccess() }, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.btn_bedtime_access))
                    }
                    Text(stringResource(R.string.bedtime_access_desc), style = MaterialTheme.typography.bodySmall)
                }
                KinoCalendarPicker()
                val p = Modes.prefs(ctx)
                Text(stringResource(R.string.modes_phone, Modes.describe(ctx, Modes.readLocal(ctx))))
                val watch = Modes.decode(p.getString(Modes.WATCH, null))
                Text(
                    stringResource(
                        R.string.modes_watch,
                        watch?.let { Modes.describe(ctx, it) } ?: stringResource(R.string.modes_watch_unknown),
                    )
                )
                if (watch != null && !(p.getBoolean(Modes.WATCH_CAN_WRITE, false) && p.getBoolean(Modes.WATCH_DND_ACCESS, false) &&
                        p.getBoolean(Modes.WATCH_CAN_COVER, false))) {
                    Text(stringResource(R.string.modes_watch_setup), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    onClick = { startActivity(Intent(ZEN_SETTINGS)) },
                    Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.btn_modes_settings)) }
            }
        }
    }

    @Composable
    private fun AlarmsCard() {
        val ctx = LocalContext.current
        @Suppress("UNUSED_VARIABLE") val changes = remember { Alarms.flow(ctx) }.collectAsState(0).value
        @Suppress("UNUSED_VARIABLE") val t = tick.intValue
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.alarms_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.alarms_desc), style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = Alarms.enabled(ctx),
                        onCheckedChange = { Alarms.setEnabled(ctx, it); tick.intValue++ },
                    )
                }
                if (!Alarms.enabled(ctx)) return@Column
                if (!BedtimeListener.hasAccess(ctx)) {
                    Button(onClick = { openListenerAccess() }, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.btn_alarm_access))
                    }
                    Text(stringResource(R.string.alarm_access_desc), style = MaterialTheme.typography.bodySmall)
                }
                if (!Alarms.canOpenScreens(ctx)) {
                    OutlinedButton(
                        onClick = {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        },
                        Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.btn_alarm_overlay)) }
                    Text(stringResource(R.string.alarm_overlay_desc), style = MaterialTheme.typography.bodySmall)
                }
                val p = Alarms.prefs(ctx)
                if (p.contains(Alarms.WATCH_CAN_RING) && !p.getBoolean(Alarms.WATCH_CAN_RING, false)) {
                    Text(stringResource(R.string.alarm_watch_setup), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = { Alarms.test(ctx) }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.btn_alarm_test))
                }
            }
        }
    }

    private fun openListenerAccess() {
        startActivity(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                BedtimeListener.component(this).flattenToString(),
            )
        )
    }

    @Composable
    private fun UpdatesCard(watchConnected: Boolean) {
        val ctx = LocalContext.current
        @Suppress("UNUSED_VARIABLE") val changes = remember { Updater.flow(ctx) }.collectAsState(0).value
        @Suppress("UNUSED_VARIABLE") val t = tick.intValue
        val p = Updater.prefs(ctx)
        val state = Updater.state(ctx)
        val target = p.getString(Updater.TARGET, "") ?: ""
        val available = Updater.available(ctx)
        val checked = p.getLong(Updater.CHECKED, 0L)

        // dymek z wynikiem po stuknięciu „Sprawdź aktualizacje”
        val manualTs = p.getLong(Updater.MANUAL_TS, 0L)
        val manualResult = p.getString(Updater.MANUAL_RESULT, "") ?: ""
        val toastText = when (manualResult) {
            "latest" -> stringResource(R.string.update_latest)
            "available" -> stringResource(R.string.update_available, available ?: "")
            else -> stringResource(R.string.update_check_failed)
        }
        LaunchedEffect(manualTs) {
            if (manualTs > toastedCheck) {
                toastedCheck = manualTs
                Toast.makeText(ctx, toastText, Toast.LENGTH_SHORT).show()
            }
        }

        val busy = state == Updater.CHECKING || state == Updater.DOWNLOADING || state == Updater.INSTALLING
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.updates_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.update_installed, Updater.versionName(ctx)))
                val status = when {
                    state == Updater.CHECKING -> stringResource(R.string.update_checking)
                    state == Updater.DOWNLOADING -> stringResource(R.string.update_downloading, target)
                    state == Updater.INSTALLING -> stringResource(R.string.update_installing, target)
                    state == Updater.CONFIRM -> stringResource(R.string.update_confirm)
                    state == Updater.FAILED ->
                        stringResource(R.string.update_failed, p.getString(Updater.ERROR, "") ?: "")
                    available != null -> stringResource(R.string.update_available, available)
                    checked > 0 -> stringResource(R.string.update_latest) + " · " + stringResource(
                        R.string.update_checked,
                        DateUtils.formatDateTime(
                            ctx, checked,
                            DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
                        ),
                    )
                    else -> stringResource(R.string.update_never)
                }
                Text(status, style = MaterialTheme.typography.bodyMedium)
                watchUpdateText(watchConnected)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

                // zgoda na instalowanie = automatyczne aktualizacje; po jej nadaniu przycisk znika
                if (Updater.canInstall(ctx)) {
                    Text(stringResource(R.string.auto_updates_on), style = MaterialTheme.typography.bodySmall)
                } else {
                    Button(
                        onClick = {
                            startActivity(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                            )
                        },
                        Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.btn_auto_updates)) }
                    Text(stringResource(R.string.auto_updates_desc), style = MaterialTheme.typography.bodySmall)
                }
                if (available != null) {
                    Button(
                        onClick = { Updater.checkNow(ctx, install = true) },
                        Modifier.fillMaxWidth(),
                        enabled = !busy,
                    ) { Text(stringResource(R.string.btn_update_now, available)) }
                } else {
                    OutlinedButton(
                        onClick = { Updater.checkNow(ctx, install = false) },
                        Modifier.fillMaxWidth(),
                        enabled = !busy,
                    ) { Text(stringResource(R.string.btn_check_updates)) }
                }
            }
        }
    }

    /** Stan apki na zegarku względem wersji telefonu. */
    @Composable
    private fun watchUpdateText(watchConnected: Boolean): String? {
        val ctx = LocalContext.current
        val p = Updater.prefs(ctx)
        val ver = p.getLong(Updater.WATCH_VER, -1L)
        if (ver < 0) return if (watchConnected) stringResource(R.string.watch_update_unknown) else null
        val own = Updater.versionCode(ctx)
        val name = p.getString(Updater.WATCH_VER_NAME, "") ?: ""
        val phone = Updater.versionName(ctx)
        val watchState = if (p.getLong(Updater.WATCH_STATE_VER, -1L) == own) p.getString(Updater.WATCH_STATE, null) else null
        val text = when {
            ver >= own -> stringResource(R.string.watch_update_ok, name)
            watchState == "error" ->
                stringResource(R.string.watch_update_failed, name, p.getString(Updater.WATCH_MSG, "") ?: "")
            watchState == "confirm" -> stringResource(R.string.watch_update_confirm, name)
            watchState == "installing" -> stringResource(R.string.watch_update_installing, name, phone)
            watchState == "no_permission" || !p.getBoolean(Updater.WATCH_CAN_INSTALL, false) ->
                stringResource(R.string.watch_update_setup, name)
            p.getLong(Updater.WATCH_SENT, -1L) == own -> stringResource(R.string.watch_update_sent, name, phone)
            else -> stringResource(R.string.watch_update_pending, name, phone)
        }
        return stringResource(R.string.label_watch) + ": " + text
    }

    /** Kalendarz, z którego włącza się tryb Kino użytkownika. */
    @Composable
    private fun KinoCalendarPicker() {
        val ctx = LocalContext.current
        // bez tego odczytu Compose pomija tę część przy odświeżeniu i zaznaczenie się nie zmienia
        @Suppress("UNUSED_VARIABLE") val t = tick.intValue
        Text(stringResource(R.string.kino_calendar_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.kino_calendar_desc), style = MaterialTheme.typography.bodySmall)
        if (!KinoCalendar.hasPermission(ctx)) {
            OutlinedButton(
                onClick = { permissions.launch(arrayOf(Manifest.permission.READ_CALENDAR)) },
                Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.btn_calendar_permission)) }
            return
        }
        val selected = KinoCalendar.selected(ctx)
        val none = KinoCalendar.Cal(-1L, stringResource(R.string.kino_calendar_none), "")
        val options = listOf(none) + KinoCalendar.calendars(ctx)
        val current = options.firstOrNull { it.id == selected } ?: none
        var open by remember { mutableStateOf(false) }
        // zwinięta lista: przycisk z wybranym kalendarzem, reszta w rozwijanym menu
        Box {
            OutlinedButton(onClick = { open = true }, Modifier.fillMaxWidth()) {
                Text(current.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (open) "▴" else "▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (c in options) {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(c.name)
                                if (c.account.isNotEmpty() && c.account != c.name) {
                                    Text(c.account, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        },
                        leadingIcon = { RadioButton(selected = c.id == selected, onClick = null) },
                        onClick = {
                            open = false
                            KinoCalendar.select(ctx, c.id); tick.intValue++
                        },
                    )
                }
            }
        }
    }

    private fun lvl(v: Int) = if (v >= 0) "$v%" else "—"

    @Composable
    private fun caseText(s: Snapshot): String {
        if (s.budsCase >= 0 || s.budsCaseLast < 0) return lvl(s.budsCase)
        val min = ((System.currentTimeMillis() - s.budsCaseLastTs) / 60_000).toInt()
        val age = when {
            min < 1 -> stringResource(R.string.age_just_now)
            min < 60 -> stringResource(R.string.age_minutes, min)
            min < 48 * 60 -> stringResource(R.string.age_hours, min / 60)
            else -> pluralStringResource(R.plurals.age_days, min / (24 * 60), min / (24 * 60))
        }
        return stringResource(R.string.case_stale, s.budsCaseLast, age)
    }
}
