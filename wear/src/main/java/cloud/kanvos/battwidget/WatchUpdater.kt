package cloud.kanvos.battwidget

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import java.io.File
import java.security.MessageDigest

private const val TAG = "BattWidgetWear"
const val PATH_UPDATE_APK = "/update/watch"
const val PATH_UPDATE_STATUS = "/update/status"

/**
 * Aktualizacja apki na zegarku. Telefon wystawia APK swojej wersji jako zasób DataItemu
 * /update/watch; zegarek sprawdza paczkę (pakiet, wersja, podpis) i instaluje ją sam.
 * Zegarek nie ma ekranu ustawień dla tej zgody, więc nadaje się ją raz przez adb:
 * `appops set cloud.kanvos.battwidget REQUEST_INSTALL_PACKAGES allow`.
 */
object WatchUpdater {
    private const val RETRY_MS = 6 * 60 * 60_000L

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("update", Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private fun packageInfo(ctx: Context, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            ctx.packageManager.getPackageInfo(ctx.packageName, flags)
        }

    fun versionCode(ctx: Context): Long = packageInfo(ctx, 0).longVersionCode
    fun versionName(ctx: Context): String = packageInfo(ctx, 0).versionName ?: ""

    /** Sprawdź, czy telefon czeka z nowszą wersją; [fresh] = właśnie przyszła, próbuj od razu. */
    fun arm(ctx: Context, fresh: Boolean) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "watch-update",
            if (fresh) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<WatchUpdateWorker>().setInputData(workDataOf("fresh" to fresh)).build(),
        )
    }

    suspend fun run(ctx: Context, fresh: Boolean) {
        val dc = Wearable.getDataClient(ctx)
        val items = dc.getDataItems(Uri.parse("wear://*$PATH_UPDATE_APK")).await()
        val map = try {
            items.map { DataMapItem.fromDataItem(it).dataMap }.maxByOrNull { it.getLong("ver") }
        } finally {
            items.release()
        }
        if (map == null) return
        val ver = map.getLong("ver")
        val name = map.getString("name") ?: ""
        if (ver <= versionCode(ctx)) return

        // tej samej wersji nie próbujemy w kółko; ponownie po kilku godzinach albo po nadaniu zgody
        val p = prefs(ctx)
        val can = canInstall(ctx)
        val repeat = p.getLong("attempt_ver", -1L) == ver && p.getBoolean("attempt_can", false) == can &&
            System.currentTimeMillis() - p.getLong("attempt_ts", 0L) < RETRY_MS
        if (!fresh && repeat) return
        p.edit()
            .putLong("attempt_ver", ver)
            .putBoolean("attempt_can", can)
            .putLong("attempt_ts", System.currentTimeMillis())
            .apply()

        if (!can) {
            report(ctx, ver, name, "no_permission")
            return
        }
        val asset = map.getAsset("apk") ?: return
        val apk = File(ctx.cacheDir, "update/watch.apk")
        apk.parentFile?.mkdirs()
        try {
            dc.getFdForAsset(asset).await().inputStream.use { input -> apk.outputStream().use { input.copyTo(it) } }
            verify(ctx, apk)?.let {
                report(ctx, ver, name, "error", it)
                return
            }
            report(ctx, ver, name, "installing")
            install(ctx, apk)
        } catch (e: Exception) {
            Log.w(TAG, "update failed", e)
            report(ctx, ver, name, "error", e.message ?: e.javaClass.simpleName)
        }
    }

    private fun signers(info: PackageInfo?): Set<String>? =
        info?.signingInfo?.apkContentsSigners?.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }?.toSet()?.takeIf { it.isNotEmpty() }

    /** null = APK w porządku, inaczej opis problemu. */
    @Suppress("DEPRECATION")
    private fun verify(ctx: Context, apk: File): String? {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val info = (if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(apk.path, flags)
        }) ?: return "not an APK"
        if (info.packageName != ctx.packageName) return "wrong package ${info.packageName}"
        if (info.longVersionCode <= versionCode(ctx)) return "not newer (${info.longVersionCode})"
        val theirs = signers(info) ?: return "unsigned APK"
        if (theirs != signers(packageInfo(ctx, flags))) return "signature mismatch"
        return null
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            apk.inputStream().use { input ->
                s.openWrite("base.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    s.fsync(out)
                }
            }
            val pending = PendingIntent.getBroadcast(
                ctx, id, Intent(ctx, InstallReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            s.commit(pending.intentSender)
        }
        Log.i(TAG, "installing update")
    }

    /** Wynik dla telefonu (pokazuje go w karcie „Aktualizacje”). */
    fun report(ctx: Context, ver: Long, name: String, state: String, msg: String = "") {
        Log.i(TAG, "update $name: $state $msg")
        val req = PutDataMapRequest.create(PATH_UPDATE_STATUS).apply {
            dataMap.putLong("ver", ver)
            dataMap.putString("name", name)
            dataMap.putString("state", state)
            dataMap.putString("msg", msg)
            dataMap.putLong("ts", System.currentTimeMillis())
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(ctx).putDataItem(req)
    }

    /** Nowa wersja wystartowała: jeśli to nasza aktualizacja, daj znać telefonowi. */
    fun onReplaced(ctx: Context) {
        val ver = versionCode(ctx)
        if (prefs(ctx).getLong("attempt_ver", -1L) == ver) report(ctx, ver, versionName(ctx), "ok")
        File(ctx.cacheDir, "update").deleteRecursively()
    }

    fun reportPending(ctx: Context, state: String, msg: String = "") {
        val p = prefs(ctx)
        report(ctx, p.getLong("attempt_ver", -1L), "", state, msg)
    }
}

class WatchUpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        try {
            WatchUpdater.run(applicationContext, inputData.getBoolean("fresh", false))
        } catch (e: Exception) {
            Log.w(TAG, "update check failed", e)
        }
        return Result.success()
    }
}

/** Wynik sesji PackageInstaller. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = (if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }) ?: return
                // start z tła działa dzięki SYSTEM_ALERT_WINDOW (ta sama zgoda co tarcza snu)
                try {
                    ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Log.w(TAG, "can't show install confirmation", e)
                }
                WatchUpdater.reportPending(ctx, "confirm")
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i(TAG, "update installed")
            else -> WatchUpdater.reportPending(
                ctx, "error", intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
            )
        }
    }
}
