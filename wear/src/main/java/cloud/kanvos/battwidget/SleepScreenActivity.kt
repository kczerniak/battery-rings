package cloud.kanvos.battwidget

import android.app.Activity
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import java.util.Date
import java.util.Locale

/**
 * Tarcza snu: data, godzina i „Wyłącz”, pokazywana po każdym wybudzeniu, dopóki trwa Sen
 * z telefonu. Systemowej tarczy Samsunga nie da się użyć: jej przycisk wyłącza tylko tryb
 * włączony przez Samsunga. Zamyka się sama, gdy Sen się skończy (np. z telefonu).
 */
class SleepScreenActivity : Activity() {

    private lateinit var date: TextView

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!WatchModes.sleepActive(this@SleepScreenActivity)) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
        }
        root.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_sleep_bed)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFF4C5FD5.toInt())
                }
                setPadding(dp(10), dp(10), dp(10), dp(10))
                contentDescription = getString(R.string.sleep_mode)
            },
            LinearLayout.LayoutParams(dp(44), dp(44)),
        )
        date = TextView(this).apply {
            setTextColor(0xFFBDBDBD.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
        }
        root.addView(date, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        root.addView(
            TextClock(this).apply {
                format24Hour = "HH:mm"
                format12Hour = "h:mm"
                textSize = 56f
                setTextColor(0xFFE0E0E0.toInt())
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(-2, -2),
        )
        root.addView(
            Button(this).apply {
                text = getString(R.string.sleep_turn_off)
                isAllCaps = false
                textSize = 15f
                setTextColor(Color.WHITE)
                stateListAnimator = null
                background = GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setColor(0xFF2E2E2E.toInt())
                }
                setPadding(dp(28), 0, dp(28), 0)
                setOnClickListener {
                    WatchModes.turnOffSleep(this@SleepScreenActivity)
                    finish()
                }
            },
            LinearLayout.LayoutParams(-2, dp(48)).apply { topMargin = dp(10) },
        )
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        if (!WatchModes.sleepActive(this)) {
            finish()
            return
        }
        for (k in WatchModes.SLEEP_KEYS) {
            contentResolver.registerContentObserver(Settings.Global.getUriFor(k), false, observer)
        }
    }

    override fun onResume() {
        super.onResume()
        date.text = DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM"), Date())
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(observer)
        super.onStop()
    }
}
