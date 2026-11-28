package cloud.kanvos.battwidget.widget

import android.content.Context
import android.appwidget.AppWidgetManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import cloud.kanvos.battwidget.Bt
import cloud.kanvos.battwidget.Snapshot
import cloud.kanvos.battwidget.Store
import cloud.kanvos.battwidget.WatchLink

class BatteryWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = Store.read(context)
        provideContent {
            val s by Store.flow(context).collectAsState(initial)
            GlanceTheme { Content(s) }
        }
    }
}

class BatteryWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = BatteryWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        Bt.resync(context)
        WatchLink.requestAsync(context)
    }
}

/** Dotknięcie widgetu = ręczne odświeżenie. */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Bt.resync(context)
        WatchLink.request(context)
    }
}

@Composable
private fun Content(s: Snapshot) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(20.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clickable(actionRunCallback<RefreshAction>()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val showWatch = s.watchConnected && s.watchLevel >= 0
        if (!showWatch && !s.budsConnected) {
            Text(
                "Brak połączonych urządzeń",
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp),
            )
        }
        if (showWatch) {
            DeviceHeader("⌚", shortName(s.watchName, "Galaxy Watch"), pct(s.watchLevel, s.watchCharging))
            Spacer(GlanceModifier.height(4.dp))
            Bar(s.watchLevel)
            val ageMin = (System.currentTimeMillis() - s.watchTs) / 60_000
            if (ageMin >= 30) {
                Text(
                    "odczyt sprzed $ageMin min",
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 10.sp),
                )
            }
        }
        if (showWatch && s.budsConnected) Spacer(GlanceModifier.height(10.dp))
        if (s.budsConnected) {
            val summary = when {
                s.budsHasDetail -> ""
                s.budsSystem >= 0 -> "${s.budsSystem}%"
                else -> "…"
            }
            DeviceHeader("🎧", shortName(s.budsName, "Galaxy Buds"), summary)
            Spacer(GlanceModifier.height(4.dp))
            if (s.budsHasDetail) {
                Row(modifier = GlanceModifier.fillMaxWidth()) {
                    Cell("L", s.budsL, s.budsLCharging, GlanceModifier.defaultWeight())
                    Cell("P", s.budsR, s.budsRCharging, GlanceModifier.defaultWeight())
                    if (s.budsCase < 0 && s.budsCaseLast >= 0) {
                        // słuchawki teraz nie znają etui: ostatni odczyt, przygaszony
                        Cell("Etui", s.budsCaseLast, false, GlanceModifier.defaultWeight(), stale = true)
                    } else {
                        Cell("Etui", s.budsCase, s.budsCaseCharging, GlanceModifier.defaultWeight())
                    }
                }
            } else {
                Bar(s.budsSystem)
            }
        }
    }
}

@Composable
private fun DeviceHeader(icon: String, name: String, value: String) {
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "$icon  $name",
            modifier = GlanceModifier.defaultWeight(),
            maxLines = 1,
            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp),
        )
        Text(
            value,
            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Bold),
        )
    }
}

@Composable
private fun Bar(level: Int) {
    LinearProgressIndicator(
        progress = (level.coerceIn(0, 100)) / 100f,
        modifier = GlanceModifier.fillMaxWidth().height(6.dp),
        color = GlanceTheme.colors.primary,
        backgroundColor = GlanceTheme.colors.secondaryContainer,
    )
}

@Composable
private fun Cell(label: String, level: Int, charging: Boolean, modifier: GlanceModifier, stale: Boolean = false) {
    Column(modifier = modifier) {
        Text(label, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp))
        Text(
            when {
                level < 0 -> "—"
                stale -> "~$level%"
                else -> pct(level, charging)
            },
            style = TextStyle(
                color = if (stale) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}

private fun pct(level: Int, charging: Boolean) = "$level%" + if (charging) " ⚡" else ""

/** "Galaxy Buds2 (A1B2)" → "Galaxy Buds2" */
private fun shortName(name: String, fallback: String) =
    name.substringBefore(" (").trim().ifEmpty { fallback }
