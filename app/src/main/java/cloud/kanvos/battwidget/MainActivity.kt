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
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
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

    private val tick = mutableIntStateOf(0)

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
        tick.intValue++
        refresh()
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

            if (!hasWidget()) {
                Button(onClick = { pinWidget() }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.btn_add_widget))
                }
            }

            OutlinedButton(onClick = { refresh() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.btn_refresh)) }

            Text(stringResource(R.string.log_title), style = MaterialTheme.typography.titleSmall)
            Text(
                log.lines().reversed().joinToString("\n"),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
            )
        }
    }

    @Composable
    private fun ModesCard() {
        val ctx = LocalContext.current
        @Suppress("UNUSED_VARIABLE") val n by remember { Modes.flow(ctx) }.collectAsState(0)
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
                    Button(
                        onClick = {
                            startActivity(
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                    BedtimeListener.component(ctx).flattenToString(),
                                )
                            )
                        },
                        Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.btn_bedtime_access)) }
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
        val options = listOf(KinoCalendar.Cal(-1L, stringResource(R.string.kino_calendar_none), "")) +
            KinoCalendar.calendars(ctx)
        for (c in options) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = c.id == selected, role = Role.RadioButton) {
                        KinoCalendar.select(ctx, c.id); tick.intValue++
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = c.id == selected, onClick = null)
                Column(Modifier.padding(start = 8.dp)) {
                    Text(c.name)
                    if (c.account.isNotEmpty() && c.account != c.name) {
                        Text(c.account, style = MaterialTheme.typography.bodySmall)
                    }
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
