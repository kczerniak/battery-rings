package cloud.kanvos.battwidget.widget

import android.app.LocaleManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import cloud.kanvos.battwidget.Bt
import cloud.kanvos.battwidget.R
import cloud.kanvos.battwidget.Snapshot
import cloud.kanvos.battwidget.Store
import cloud.kanvos.battwidget.WatchLink

/**
 * Widget w stylu systemowego widgetu baterii Pixela: każde urządzenie to pierścień
 * poziomu z ikoną w środku i procentem pod spodem, kolory z motywu (Material You).
 */
class BatteryWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = Store.read(context)
        provideContent {
            val s by Store.flow(context).collectAsState(initial)
            GlanceTheme { Content(s) }
        }
    }

    /** Podgląd w selektorze widżetów (Android 15+): prawdziwy wygląd na przykładowych danych. */
    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        provideContent { GlanceTheme { Content(previewSnapshot()) } }
    }

    companion object {
        fun previewSnapshot() = Snapshot(
            budsConnected = true, budsName = "Galaxy Buds2", budsAddress = "",
            budsL = 80, budsR = 78, budsCase = 45,
            budsLCharging = false, budsRCharging = false, budsCaseCharging = true,
            budsSystem = 79, budsLive = true, budsCaseLast = -1, budsCaseLastTs = 0L,
            watchConnected = true, watchName = "Galaxy Watch", watchLevel = 73,
            watchCharging = false, watchTs = System.currentTimeMillis(),
        )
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

/**
 * Kontekst w bieżącym języku apki. Sesja Glance może trzymać kontekst sprzed zmiany języka
 * (np. po zmianie w Ustawienia → Aplikacje → Język), więc język ustalamy przy każdym rysowaniu.
 */
private fun localized(ctx: Context): Context {
    val appLocales = ctx.getSystemService(LocaleManager::class.java)?.applicationLocales
    val locales = if (appLocales != null && !appLocales.isEmpty) appLocales
    else Resources.getSystem().configuration.locales
    if (ctx.resources.configuration.locales == locales) return ctx
    val config = Configuration(ctx.resources.configuration).apply { setLocales(locales) }
    return ctx.createConfigurationContext(config)
}

/** Jedno kółko w widgecie. level -1 = brak danych. */
private data class Item(
    @DrawableRes val icon: Int,
    val level: Int,
    val charging: Boolean,
    /** stary odczyt (etui poza zasięgiem, długo nieodświeżany zegarek) */
    val stale: Boolean,
    /** krótki dopisek przed procentem, np. "L" */
    val tag: String?,
    val description: String,
)

private fun items(ctx: Context, s: Snapshot): List<Item> {
    val out = mutableListOf<Item>()
    if (s.watchConnected && s.watchLevel >= 0) {
        val stale = System.currentTimeMillis() - s.watchTs > 60 * 60_000L
        out += Item(R.drawable.ic_dev_watch, s.watchLevel, s.watchCharging && !stale, stale, null, ctx.getString(R.string.cd_watch))
    }
    if (s.budsConnected) {
        if (s.budsHasDetail) {
            out += Item(R.drawable.ic_dev_bud_left, s.budsL, s.budsLCharging, false, ctx.getString(R.string.tag_left), ctx.getString(R.string.cd_bud_left))
            out += Item(R.drawable.ic_dev_bud_right, s.budsR, s.budsRCharging, false, ctx.getString(R.string.tag_right), ctx.getString(R.string.cd_bud_right))
            when {
                s.budsCase >= 0 -> out += Item(R.drawable.ic_dev_case, s.budsCase, s.budsCaseCharging, false, null, ctx.getString(R.string.cd_case))
                s.budsCaseLast >= 0 -> out += Item(R.drawable.ic_dev_case, s.budsCaseLast, false, true, null, ctx.getString(R.string.cd_case))
            }
        } else {
            out += Item(R.drawable.ic_dev_buds, s.budsSystem, false, false, null, ctx.getString(R.string.cd_buds))
        }
    }
    return out
}

@Composable
private fun Content(s: Snapshot) {
    val ctx = localized(LocalContext.current)
    val list = items(ctx, s)
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(android.R.dimen.system_app_widget_background_radius)
            .padding(8.dp)
            .clickable(actionRunCallback<RefreshAction>()),
        contentAlignment = Alignment.Center,
    ) {
        if (list.isEmpty()) {
            Text(
                ctx.getString(R.string.widget_empty),
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                ),
            )
        } else {
            Grid(list)
        }
    }
}

/** Liczba kolumn i średnica kółka dająca największe kółka w danym rozmiarze widgetu. */
private fun bestLayout(n: Int, width: Dp, height: Dp): Pair<Int, Dp> {
    val labelH = 22.dp
    var best = 1 to 0.dp
    for (cols in 1..n) {
        val rows = (n + cols - 1) / cols
        val cellW = (width - 16.dp) / cols
        val cellH = (height - 16.dp) / rows
        val d = minOf(cellW * 0.78f, cellH - labelH)
        if (d > best.second) best = cols to d
    }
    return best.first to best.second.coerceIn(28.dp, 76.dp)
}

@Composable
private fun Grid(list: List<Item>) {
    val size = LocalSize.current
    val (cols, d) = bestLayout(list.size, size.width, size.height)
    Column(
        modifier = GlanceModifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        list.chunked(cols).forEach { row ->
            Row(
                modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                row.forEach { item ->
                    Box(
                        modifier = GlanceModifier.defaultWeight().fillMaxHeight(),
                        contentAlignment = Alignment.Center,
                    ) { Ring(item, d) }
                }
            }
        }
    }
}

@Composable
private fun Ring(item: Item, d: Dp) {
    val arcColor = if (item.stale) GlanceTheme.colors.outline else GlanceTheme.colors.primary
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = GlanceModifier.size(d), contentAlignment = Alignment.BottomEnd) {
            Box(modifier = GlanceModifier.size(d), contentAlignment = Alignment.Center) {
                Image(
                    provider = ImageProvider(Rings.get(100)),
                    contentDescription = null,
                    modifier = GlanceModifier.size(d),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.surfaceVariant),
                )
                if (item.level > 0) {
                    Image(
                        provider = ImageProvider(Rings.get(item.level)),
                        contentDescription = null,
                        modifier = GlanceModifier.size(d),
                        colorFilter = ColorFilter.tint(arcColor),
                    )
                }
                Box(
                    modifier = GlanceModifier
                        .size(d * 0.72f)
                        .cornerRadius(d * 0.36f)
                        .background(GlanceTheme.colors.secondaryContainer),
                ) {}
                Image(
                    provider = ImageProvider(item.icon),
                    contentDescription = item.description,
                    modifier = GlanceModifier.size(d * 0.42f),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                )
            }
            if (item.charging) Badge(d)
        }
        Spacer(GlanceModifier.height(4.dp))
        Label(item, d)
    }
}

/** Piorun w kółku na dole pierścienia, jak w systemowym widgecie. */
@Composable
private fun Badge(d: Dp) {
    Box(
        modifier = GlanceModifier
            .size(d * 0.34f)
            .cornerRadius(d * 0.17f)
            .background(GlanceTheme.colors.widgetBackground)
            .padding(2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .cornerRadius(d * 0.15f)
                .background(GlanceTheme.colors.primary),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_bolt),
                contentDescription = localized(LocalContext.current).getString(R.string.cd_charging),
                modifier = GlanceModifier.size(d * 0.2f),
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary),
            )
        }
    }
}

@Composable
private fun Label(item: Item, d: Dp) {
    val fontSize = (d.value * 0.22f).coerceIn(11f, 16f).sp
    val value = when {
        item.level < 0 -> "—"
        item.stale -> "~${item.level}%"
        else -> "${item.level}%"
    }
    val valueColor: ColorProvider =
        if (item.stale) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.onSurface
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (item.tag != null) {
            Text(
                item.tag + " ",
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = fontSize),
            )
        }
        Text(
            value,
            style = TextStyle(color = valueColor, fontSize = fontSize, fontWeight = FontWeight.Medium),
        )
    }
}

/**
 * Pierścienie jako bitmapy w kolorze białym, barwione w widgecie kolorami motywu.
 * Glance nie ma pierścienia z określonym postępem, więc rysujemy go sami (raz na poziom).
 */
private object Rings {
    private const val PX = 192
    private const val STROKE = PX * 0.09f
    private val cache = arrayOfNulls<Bitmap>(101)

    fun get(level: Int): Bitmap {
        val l = level.coerceIn(0, 100)
        return cache[l] ?: draw(l).also { cache[l] = it }
    }

    private fun draw(level: Int): Bitmap {
        val bmp = Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        val inset = STROKE / 2f + 1f
        val rect = RectF(inset, inset, PX - inset, PX - inset)
        val canvas = Canvas(bmp)
        if (level >= 100) canvas.drawOval(rect, paint)
        else if (level > 0) canvas.drawArc(rect, -90f, 360f * level / 100f, false, paint)
        return bmp
    }
}
