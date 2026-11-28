package cloud.kanvos.battwidget

import android.Manifest
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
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
import androidx.compose.material3.darkColorScheme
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
import java.util.regex.Pattern

class MainActivity : ComponentActivity() {

    private val tick = mutableIntStateOf(0)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        tick.intValue++
        refresh()
    }

    private val cdmResult = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        tick.intValue++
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

    private fun associations(): List<AssociationInfo> =
        getSystemService(CompanionDeviceManager::class.java).myAssociations

    /** Powiązanie przez CDM: system pozwala wtedy startować usługę słuchawek z tła. */
    private fun associateBuds() {
        val cdm = getSystemService(CompanionDeviceManager::class.java)
        val request = AssociationRequest.Builder()
            .addDeviceFilter(
                BluetoothDeviceFilter.Builder().setNamePattern(Pattern.compile(".*Buds.*")).build()
            )
            .setSingleDevice(false)
            .build()
        cdm.associate(request, mainExecutor, object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) {
                cdmResult.launch(IntentSenderRequest.Builder(intentSender).build())
            }

            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                Store.log(this@MainActivity, "Powiązano: ${associationInfo.displayName}")
                tick.intValue++
                refresh()
            }

            override fun onFailure(error: CharSequence?) {
                Store.log(this@MainActivity, "Powiązanie nieudane: $error")
            }
        })
    }

    @Composable
    private fun Screen() {
        val ctx = LocalContext.current
        val s by remember { Store.flow(ctx) }.collectAsState(Store.read(ctx))
        val log by remember { Store.logFlow(ctx) }.collectAsState("")
        @Suppress("UNUSED_VARIABLE") val t = tick.intValue // przelicza uprawnienia po powrocie
        val missing = missingPermissions()
        val assoc = associations()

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
                        if (s.budsHasDetail) append("  L ${lvl(s.budsL)} · P ${lvl(s.budsR)} · etui ${lvl(s.budsCase)}")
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

            if (assoc.isEmpty()) {
                Button(onClick = { associateBuds() }, Modifier.fillMaxWidth()) {
                    Text("Powiąż słuchawki (działanie w tle)")
                }
            } else {
                Text(
                    "Powiązane: " + assoc.joinToString { it.displayName?.toString() ?: it.deviceMacAddress.toString() },
                    style = MaterialTheme.typography.bodySmall,
                )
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
}
