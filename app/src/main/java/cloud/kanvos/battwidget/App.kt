package cloud.kanvos.battwidget

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cloud.kanvos.battwidget.widget.BatteryWidgetReceiver
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "refresh",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES).build(),
        )
        publishWidgetPreview()
    }

    /**
     * Wysyła systemowi wygenerowany podgląd widgetu do selektora widżetów (Android 15+).
     * System ogranicza częstotliwość, więc robimy to raz na wersję apki.
     */
    private fun publishWidgetPreview() {
        if (Build.VERSION.SDK_INT < 35) return
        val version = packageManager.getPackageInfo(packageName, 0).longVersionCode
        val meta = getSharedPreferences("meta", MODE_PRIVATE)
        if (meta.getLong("preview_version", 0L) == version) return
        appScope.launch {
            try {
                val result = GlanceAppWidgetManager(this@App).setWidgetPreviews(BatteryWidgetReceiver::class)
                if (result == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS) {
                    meta.edit().putLong("preview_version", version).apply()
                }
            } catch (e: Exception) {
                Store.log(this@App, "Podgląd widgetu: ${e.javaClass.simpleName}")
            }
        }
    }
}

/** Co 15 min: prośba o baterię zegarka + uzgodnienie stanu połączeń BT. */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Bt.resync(applicationContext)
        WatchLink.request(applicationContext)
        return Result.success()
    }
}
