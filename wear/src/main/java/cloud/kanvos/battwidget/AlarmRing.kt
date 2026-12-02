package cloud.kanvos.battwidget

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import androidx.core.content.ContextCompat
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.Wearable

private const val TAG = "BattWidgetAlarm"
const val PATH_ALARM_RING = "/alarm/ring"
const val PATH_ALARM_STOP = "/alarm/stop"
const val PATH_ALARM_ACTION = "/alarm/action"

/**
 * Budzik z telefonu: telefon daje znać, gdy jego budzik zaczyna dzwonić, a zegarek wibruje
 * i pokazuje ekran z „Wyłącz” i „Drzemka”. Wybór wraca do telefonu, który naciska ten sam
 * przycisk w powiadomieniu budzika. Gdy budzik skończy się na telefonie, zegarek cichnie.
 */
// trzymamy tylko kontekst aplikacji, nie aktywności
@SuppressLint("StaticFieldLeak")
object AlarmRinger {
    private const val TIMEOUT_MS = 10 * 60_000L
    private val WAVE = longArrayOf(0, 700, 500, 700, 1300)

    data class Ring(val key: String, val title: String, val snooze: Boolean, val node: String)

    /** Tylko z głównego wątku. */
    var current: Ring? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    private var app: Context? = null
    private var screenOn: BroadcastReceiver? = null
    private val timeout = Runnable { app?.let { end(it) } }

    /** Otwarcie ekranu dzwonka z tła wymaga „wyświetlania nad innymi” (appops przez adb). */
    fun canRing(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun start(ctx: Context, map: DataMap, node: String) {
        val ring = Ring(
            key = map.getString("key") ?: return,
            title = map.getString("title").orEmpty(),
            snooze = map.getBoolean("snooze"),
            node = node,
        )
        val c = ctx.applicationContext
        main.post {
            app = c
            current = ring
            Log.i(TAG, "ring ${ring.title}")
            vibrator(c).alarm(VibrationEffect.createWaveform(WAVE, 0))
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, TIMEOUT_MS)
            watchScreen(c)
            show(c)
            changed()
        }
    }

    /** Telefon: budzik skończył dzwonić (wyłączony, drzemka albo sam ucichł). */
    fun stop(ctx: Context, key: String?) {
        val c = ctx.applicationContext
        main.post { if (key == null || current?.key == key) end(c) }
    }

    /** „Wyłącz” albo „Drzemka” na zegarku. */
    fun userAction(ctx: Context, snooze: Boolean) {
        val ring = current ?: return
        end(ctx.applicationContext)
        val data = DataMap().apply {
            putString("key", ring.key)
            putString("action", if (snooze) "snooze" else "dismiss")
        }.toByteArray()
        Wearable.getMessageClient(ctx.applicationContext).sendMessage(ring.node, PATH_ALARM_ACTION, data)
            .addOnFailureListener { Log.w(TAG, "action not sent", it) }
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun changed() = listeners.toList().forEach { it() }

    private fun end(ctx: Context) {
        if (current == null) return
        current = null
        vibrator(ctx).cancel()
        main.removeCallbacks(timeout)
        screenOn?.let { ctx.unregisterReceiver(it) }
        screenOn = null
        changed()
    }

    /** Ekran zgaszony w trakcie dzwonienia: Wear OS wraca potem na tarczę, więc otwieramy go ponownie. */
    private fun watchScreen(ctx: Context) {
        if (screenOn != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (current != null) show(context.applicationContext)
            }
        }
        ContextCompat.registerReceiver(ctx, r, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
        screenOn = r
    }

    fun show(ctx: Context) {
        try {
            ctx.startActivity(Intent(ctx, AlarmRingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "alarm screen", e)
        }
    }

    private fun vibrator(ctx: Context): Vibrator =
        if (Build.VERSION.SDK_INT >= 31) {
            ctx.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Vibrator::class.java)
        }

    /** Wibracja jako budzik: przechodzi przez Nie przeszkadzać i działa z tła. */
    @Suppress("DEPRECATION")
    private fun Vibrator.alarm(effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= 33) {
            vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }
}

/** Ekran dzwonka: godzina, nazwa budzika, „Wyłącz” i (jeśli telefon ją ma) „Drzemka”. */
class AlarmRingActivity : Activity() {

    private lateinit var title: TextView
    private lateinit var snooze: Button
    private val listener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // cofnięcie nie wycisza budzika (jak w systemowym budziku)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {}
        }
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun pill(color: Int) = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor(color)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
        }
        title = TextView(this).apply {
            setTextColor(0xFFBDBDBD.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            maxLines = 1
        }
        root.addView(title, LinearLayout.LayoutParams(-2, -2))
        root.addView(
            TextClock(this).apply {
                format24Hour = "HH:mm"
                format12Hour = "h:mm"
                textSize = 52f
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(-2, -2),
        )
        root.addView(
            Button(this).apply {
                text = getString(R.string.sleep_turn_off)
                isAllCaps = false
                textSize = 16f
                setTextColor(Color.BLACK)
                stateListAnimator = null
                background = pill(0xFFFFB74D.toInt())
                setOnClickListener {
                    AlarmRinger.userAction(this@AlarmRingActivity, snooze = false)
                    finish()
                }
            },
            LinearLayout.LayoutParams(dp(150), dp(52)).apply { topMargin = dp(6) },
        )
        snooze = Button(this).apply {
            text = getString(R.string.alarm_snooze)
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            stateListAnimator = null
            background = pill(0xFF2E2E2E.toInt())
            setOnClickListener {
                AlarmRinger.userAction(this@AlarmRingActivity, snooze = true)
                finish()
            }
        }
        root.addView(snooze, LinearLayout.LayoutParams(dp(120), dp(42)).apply { topMargin = dp(8) })
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        AlarmRinger.addListener(listener)
        refresh()
    }

    override fun onStop() {
        AlarmRinger.removeListener(listener)
        super.onStop()
    }

    private fun refresh() {
        val ring = AlarmRinger.current
        if (ring == null) {
            finish()
            return
        }
        title.text = ring.title.ifBlank { getString(R.string.alarm_title) }
        snooze.visibility = if (ring.snooze) android.view.View.VISIBLE else android.view.View.GONE
    }
}
