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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cloud.kanvos.battwidget.widget.BatteryWidgetReceiver

class MainActivity : ComponentActivity() {

    private val tick = mutableIntStateOf(0)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        tick.intValue++
        refresh()
    }

    private val backgroundResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        tick.intValue++
        if (backgroundAllowed()) Store.log(this, "Działanie w tle: dozwolone")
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
            Store.log(this, "Launcher nie obsługuje dodawania z apki — dodaj widget ręcznie")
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
            Text("Baterie Galaxy", style = MaterialTheme.typography.headlineSmall)

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Zegarek: " + if (s.watchConnected && s.watchLevel >= 0)
                        "${s.watchName} ${s.watchLevel}%${if (s.watchCharging) " ⚡" else ""}"
                    else if (s.watchConnected) "połączony, czekam na odczyt" else "niepołączony")
                    Text("Słuchawki: " + if (!s.budsConnected) "niepołączone" else buildString {
                        append(s.budsName)
                        if (s.budsHasDetail) append("  L ${lvl(s.budsL)} · P ${lvl(s.budsR)} · etui ${caseText(s)}")
                        if (s.budsSystem >= 0) append("  (system: ${s.budsSystem}%)")
                    })
                    if (s.budsConnected) Text(
                        if (s.budsLive) "Kanał Samsunga (RFCOMM): połączony" else "Kanał Samsunga (RFCOMM): brak",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            if (missing.isNotEmpty()) {
                Button(onClick = { permissions.launch(missing.toTypedArray()) }, Modifier.fillMaxWidth()) {
                    Text("Nadaj uprawnienia (Bluetooth, powiadomienia)")
                }
            }

            if (!background) {
                Button(onClick = { requestBackground() }, Modifier.fillMaxWidth()) {
                    Text("Pozwól działać w tle (odczyt słuchawek)")
                }
            } else {
                Text("Działanie w tle: dozwolone", style = MaterialTheme.typography.bodySmall)
            }

            if (!hasWidget()) {
                Button(onClick = { pinWidget() }, Modifier.fillMaxWidth()) {
                    Text("Dodaj widget na ekran główny")
                }
            }

            OutlinedButton(onClick = { refresh() }, Modifier.fillMaxWidth()) { Text("Odśwież") }

            Text("Dziennik", style = MaterialTheme.typography.titleSmall)
            Text(
                log.lines().reversed().joinToString("\n"),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
            )
        }
    }

    private fun lvl(v: Int) = if (v >= 0) "$v%" else "—"

    private fun caseText(s: Snapshot): String {
        if (s.budsCase >= 0 || s.budsCaseLast < 0) return lvl(s.budsCase)
        val min = (System.currentTimeMillis() - s.budsCaseLastTs) / 60_000
        val age = when {
            min < 1 -> "przed chwilą"
            min < 60 -> "$min min temu"
            min < 48 * 60 -> "${min / 60} h temu"
            else -> "${min / (24 * 60)} dni temu"
        }
        return "~${s.budsCaseLast}% (ostatni odczyt $age)"
    }
}
