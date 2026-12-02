package cloud.kanvos.battwidget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Aktualizacje z GitHub Releases.
 *
 * Telefon raz dziennie pyta o najnowsze wydanie, pobiera APK, sprawdza nazwę pakietu, wersję
 * i podpis (musi być ten sam klucz co zainstalowanej apki) i instaluje przez PackageInstaller.
 * Apka aktualizująca samą siebie, z prawem do instalowania aplikacji, robi to bez pytania
 * (Android 12+: USER_ACTION_NOT_REQUIRED + UPDATE_PACKAGES_WITHOUT_USER_ACTION).
 *
 * Zegarek zawsze dostaje wersję telefonu: telefon pobiera APK zegarka z wydania o swoim numerze
 * i wystawia je jako zasób DataItemu. Data Layer dostarczy go, gdy zegarek będzie w zasięgu.
 */
object Updater {
    private const val REPO = "kczerniak/battery-rings"
    private const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    const val PATH_WATCH_APK = "/update/watch"
    const val PATH_WATCH_STATUS = "/update/status"
    private const val CHANNEL = "updates"
    private const val NOTIF_ID = 2

    // klucze w prefs "update"
    const val LATEST = "latest"
    const val CHECKED = "checked"
    const val STATE = "state"
    const val STATE_TS = "state_ts"
    const val TARGET = "target"
    const val ERROR = "error"
    /** wynik ręcznego sprawdzenia ("latest", "available", "error") + kiedy, dla dymka w apce */
    const val MANUAL_RESULT = "manual_result"
    const val MANUAL_TS = "manual_ts"
    const val NOTIFIED = "notified"
    /** Czy przy ostatnim wejściu do apki była zgoda na instalowanie (żeby złapać moment jej nadania). */
    const val INSTALL_ALLOWED = "install_allowed"
    const val WATCH_VER = "watch_ver"
    const val WATCH_VER_NAME = "watch_ver_name"
    const val WATCH_CAN_INSTALL = "watch_can_install"
    const val WATCH_SENT = "watch_sent"
    const val WATCH_STATE = "watch_state"
    const val WATCH_STATE_VER = "watch_state_ver"
    const val WATCH_MSG = "watch_msg"

    // STATE
    const val IDLE = ""
    const val CHECKING = "checking"
    const val DOWNLOADING = "downloading"
    const val INSTALLING = "installing"
    const val CONFIRM = "confirm"
    const val FAILED = "failed"

    fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("update", Context.MODE_PRIVATE)

    fun flow(ctx: Context): Flow<Int> = callbackFlow {
        val p = prefs(ctx)
        var n = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(++n) }
        p.registerOnSharedPreferenceChangeListener(listener)
        send(n)
        awaitClose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()

    /**
     * Stan do pokazania. Sprawdzanie, pobieranie i instalacja trwają sekundy; jeśli wiszą dłużej,
     * proces zginął w trakcie (np. instalacja wersji bez UpdatedReceivera), więc je pomijamy.
     */
    fun state(ctx: Context): String {
        val p = prefs(ctx)
        val s = p.getString(STATE, IDLE) ?: IDLE
        val working = s == CHECKING || s == DOWNLOADING || s == INSTALLING
        return if (working && now() - p.getLong(STATE_TS, 0L) > 10 * 60_000L) IDLE else s
    }

    private fun info(ctx: Context) = ctx.packageManager.getPackageInfo(ctx.packageName, SIGNING)
    fun versionName(ctx: Context): String = info(ctx).versionName ?: ""
    fun versionCode(ctx: Context): Long = info(ctx).longVersionCode

    /**
     * „Instalowanie nieznanych aplikacji” dla tej apki. To jednocześnie włącznik automatycznych
     * aktualizacji: ze zgodą instalujemy sami, bez niej tylko powiadamiamy o nowej wersji.
     */
    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun available(ctx: Context): String? =
        prefs(ctx).getString(LATEST, null)?.takeIf { isNewerVersion(it, versionName(ctx)) }

    // --- planowanie ---

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            "update",
            ExistingPeriodicWorkPolicy.KEEP,
            // nie od razu po instalacji, żeby okno instalatora nie wyskoczyło w trakcie konfiguracji
            PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(1, TimeUnit.HOURS)
                .setConstraints(online)
                .build(),
        )
    }

    /** Przycisk w apce: sprawdź teraz, a z [install] od razu zainstaluj nowszą wersję. */
    fun checkNow(ctx: Context, install: Boolean) {
        prefs(ctx).edit().putString(STATE, CHECKING).putLong(STATE_TS, now()).remove(ERROR).apply()
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "update-now",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<UpdateWorker>()
                .setInputData(workDataOf(UpdateWorker.MANUAL to true, UpdateWorker.INSTALL to install))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(online)
                .build(),
        )
    }

    /** Zegarek ma starszą wersję niż telefon: wyślij mu APK, gdy będzie internet. */
    fun syncWatchSoon(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "update-watch",
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<UpdateWorker>()
                .setInputData(workDataOf(UpdateWorker.WATCH_ONLY to true))
                .setConstraints(online)
                .build(),
        )
    }

    // --- główna ścieżka ---

    private data class Release(val version: String, val apkUrl: String, val apkSize: Long)

    /**
     * Sprawdza GitHuba i ewentualnie instaluje. Najpierw zegarek: instalacja telefonu zabija
     * proces, a nowa wersja i tak dogoni zegarek po starcie (UpdatedReceiver).
     */
    suspend fun run(ctx: Context, manual: Boolean, install: Boolean, watchOnly: Boolean = false) = withContext(Dispatchers.IO) {
        val p = prefs(ctx)
        try {
            syncWatch(ctx)
        } catch (e: Exception) {
            Store.log(ctx, ctx.getString(R.string.log_watch_update_error, e.message ?: e.javaClass.simpleName))
        }
        if (watchOnly) return@withContext

        p.edit().putString(STATE, CHECKING).putLong(STATE_TS, now()).remove(ERROR).apply()
        val rel = try {
            latest()
        } catch (e: Exception) {
            fail(ctx, e.message ?: e.javaClass.simpleName)
            if (manual) p.edit().putString(MANUAL_RESULT, "error").putLong(MANUAL_TS, now()).apply()
            return@withContext
        }
        val newer = isNewerVersion(rel.version, versionName(ctx))
        val edit = p.edit().putString(LATEST, rel.version).putLong(CHECKED, now()).putString(STATE, IDLE)
        if (manual) edit.putString(MANUAL_RESULT, if (newer) "available" else "latest").putLong(MANUAL_TS, now())
        edit.apply()
        if (!newer) return@withContext

        if (!install) {
            if (p.getString(NOTIFIED, null) != rel.version) {
                Store.log(ctx, ctx.getString(R.string.log_update_available, rel.version))
                if (!manual) notifyAvailable(ctx, rel.version)
                p.edit().putString(NOTIFIED, rel.version).apply()
            }
            return@withContext
        }

        try {
            p.edit().putString(STATE, DOWNLOADING).putLong(STATE_TS, now()).putString(TARGET, rel.version).apply()
            val apk = File(ctx.cacheDir, "update/phone.apk")
            download(rel.apkUrl, apk, rel.apkSize)
            verify(ctx, apk, versionCode(ctx))?.let { throw IOException(it) }
            p.edit().putString(STATE, INSTALLING).putLong(STATE_TS, now()).apply()
            Store.log(ctx, ctx.getString(R.string.log_update_installing, rel.version))
            install(ctx, apk)
        } catch (e: Exception) {
            fail(ctx, e.message ?: e.javaClass.simpleName)
        }
    }

    fun fail(ctx: Context, msg: String) {
        prefs(ctx).edit().putString(STATE, FAILED).putString(ERROR, msg).apply()
        Store.log(ctx, ctx.getString(R.string.log_update_error, msg))
    }

    private fun now() = System.currentTimeMillis()

    private fun open(url: String, api: Boolean): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "battery-rings-updater")
        if (api) c.setRequestProperty("Accept", "application/vnd.github+json")
        val code = c.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            c.disconnect()
            throw IOException("HTTP $code")
        }
        return c
    }

    private fun latest(): Release {
        val c = open(API_LATEST, api = true)
        val o = try {
            JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
        val version = o.getString("tag_name").removePrefix("v")
        val assets = o.getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.getString("name")
            if (name.startsWith("battery-rings-phone-") && name.endsWith(".apk")) {
                return Release(version, a.getString("browser_download_url"), a.getLong("size"))
            }
        }
        throw IOException("no phone APK in v$version")
    }

    private fun download(url: String, dest: File, size: Long) {
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        val c = open(url, api = false)
        try {
            c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
        } finally {
            c.disconnect()
        }
        if (size > 0 && part.length() != size) {
            part.delete()
            throw IOException("incomplete download")
        }
        dest.delete()
        if (!part.renameTo(dest)) throw IOException("can't save the APK")
    }

    // --- weryfikacja i instalacja ---

    private val SIGNING = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())

    private fun signers(info: android.content.pm.PackageInfo?): Set<String>? =
        info?.signingInfo?.apkContentsSigners?.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }?.toSet()?.takeIf { it.isNotEmpty() }

    /** null = APK w porządku, inaczej opis problemu. */
    fun verify(ctx: Context, apk: File, newerThan: Long): String? {
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, SIGNING) ?: return "not an APK"
        if (info.packageName != ctx.packageName) return "wrong package ${info.packageName}"
        if (info.longVersionCode <= newerThan) return "not newer (${info.longVersionCode})"
        val theirs = signers(info) ?: return "unsigned APK"
        if (theirs != signers(info(ctx))) return "signature mismatch"
        return null
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setSize(apk.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            apk.inputStream().use { input ->
                s.openWrite("base.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    s.fsync(out)
                }
            }
            val intent = Intent(ctx, InstallReceiver::class.java)
            // system dopisuje do intencji wynik, więc musi być modyfikowalna
            val pending = PendingIntent.getBroadcast(
                ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            s.commit(pending.intentSender)
        }
    }

    // --- zegarek ---

    /** Wystawia zegarkowi APK wersji telefonu, jeśli zegarek ma starszą. */
    private suspend fun syncWatch(ctx: Context) {
        val p = prefs(ctx)
        val target = versionCode(ctx)
        val watchVer = p.getLong(WATCH_VER, -1L)
        if (watchVer < 0 || watchVer >= target) return
        if (p.getLong(WATCH_SENT, -1L) == target) return
        val name = versionName(ctx)
        val apk = File(ctx.cacheDir, "update/watch.apk")
        download("https://github.com/$REPO/releases/download/v$name/battery-rings-watch-v$name.apk", apk, -1)
        verify(ctx, apk, watchVer)?.let { throw IOException(it) }
        ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            val req = PutDataMapRequest.create(PATH_WATCH_APK).apply {
                dataMap.putAsset("apk", Asset.createFromFd(fd))
                dataMap.putLong("ver", target)
                dataMap.putString("name", name)
                dataMap.putLong("ts", now())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(ctx).putDataItem(req).await()
        }
        apk.delete()
        p.edit().putLong(WATCH_SENT, target).remove(WATCH_STATE).apply()
        Store.log(ctx, ctx.getString(R.string.log_watch_update_sent, name))
    }

    /** Zegarek podał swoją wersję (w DataItemie baterii). */
    fun onWatchVersion(ctx: Context, ver: Long, name: String, canInstall: Boolean) {
        val p = prefs(ctx)
        val before = p.getLong(WATCH_VER, -1L)
        p.edit()
            .putLong(WATCH_VER, ver)
            .putString(WATCH_VER_NAME, name)
            .putBoolean(WATCH_CAN_INSTALL, canInstall)
            .apply()
        val own = versionCode(ctx)
        if (ver < own) {
            syncWatchSoon(ctx)
        } else if (before in 0 until ver && p.getLong(WATCH_SENT, -1L) > 0) {
            // zegarek zainstalował aktualizację: zwolnij miejsce po APK w Data Layer
            dropWatchApk(ctx)
        }
    }

    /** Wynik instalacji na zegarku. */
    fun onWatchStatus(ctx: Context, map: DataMap) {
        val state = map.getString("state") ?: return
        val msg = map.getString("msg") ?: ""
        prefs(ctx).edit()
            .putString(WATCH_STATE, state)
            .putLong(WATCH_STATE_VER, map.getLong("ver"))
            .putString(WATCH_MSG, msg)
            .apply()
        val name = map.getString("name") ?: ""
        when (state) {
            "ok" -> Store.log(ctx, ctx.getString(R.string.log_watch_updated, name))
            "error" -> Store.log(ctx, ctx.getString(R.string.log_watch_update_error, msg))
            "no_permission" -> Store.log(ctx, ctx.getString(R.string.log_watch_update_no_permission))
        }
    }

    private fun dropWatchApk(ctx: Context) {
        prefs(ctx).edit().remove(WATCH_SENT).apply()
        Wearable.getDataClient(ctx).deleteDataItems(Uri.Builder().scheme("wear").path(PATH_WATCH_APK).build())
    }

    // --- powiadomienia ---

    private fun notify(ctx: Context, title: String, text: String, tap: PendingIntent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.notif_update_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_ID, n)
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notifyAvailable(ctx: Context, version: String) = notify(
        ctx,
        ctx.getString(R.string.notif_update_available, version),
        ctx.getString(R.string.notif_update_available_text),
        openApp(ctx),
    )

    fun notifyConfirm(ctx: Context, confirm: Intent) {
        val version = prefs(ctx).getString(TARGET, "") ?: ""
        val tap = PendingIntent.getActivity(
            ctx, 1, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        notify(ctx, ctx.getString(R.string.notif_update_confirm, version), ctx.getString(R.string.notif_update_confirm_text), tap)
    }

    fun notifyUpdated(ctx: Context) {
        val version = versionName(ctx)
        val page = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$REPO/releases/tag/v$version"))
        val tap = PendingIntent.getActivity(ctx, 2, page, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        notify(ctx, ctx.getString(R.string.notif_updated, version), ctx.getString(R.string.notif_updated_text), tap)
    }

    /**
     * Wejście do apki. Jeśli zgoda na instalowanie właśnie się pojawiła (przycisk w apce albo okno
     * systemu przy pierwszej aktualizacji, które kończy sesję przy przejściu do Ustawień),
     * sprawdzamy i instalujemy od razu.
     */
    fun onAppResumed(ctx: Context) {
        val p = prefs(ctx)
        val can = canInstall(ctx)
        val before = if (p.contains(INSTALL_ALLOWED)) p.getBoolean(INSTALL_ALLOWED, false) else can
        if (!p.contains(INSTALL_ALLOWED) || before != can) p.edit().putBoolean(INSTALL_ALLOWED, can).apply()
        // sprawdzamy od razu: zainstaluje nowszą wersję albo pokaże „Masz najnowszą wersję”
        if (can && !before) checkNow(ctx, install = true)
    }

    fun cancelNotification(ctx: Context) =
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    companion object {
        const val MANUAL = "manual"
        const val INSTALL = "install"
        const val WATCH_ONLY = "watch_only"
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (inputData.getBoolean(WATCH_ONLY, false)) {
            Updater.run(ctx, manual = false, install = false, watchOnly = true)
        } else {
            val manual = inputData.getBoolean(MANUAL, false)
            // bez zgody na instalowanie sesja i tak czekałaby na użytkownika: w tle tylko powiadomienie
            val install = inputData.getBoolean(INSTALL, false) || Updater.canInstall(ctx)
            Updater.run(ctx, manual, install)
        }
        return Result.success()
    }
}

/** Wynik sesji PackageInstaller. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // pierwsza aktualizacja albo brak zgody na instalowanie: system pyta użytkownika
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                Updater.prefs(ctx).edit().putString(Updater.STATE, Updater.CONFIRM).apply()
                if (MainActivity.visible) ctx.startActivity(confirm) else Updater.notifyConfirm(ctx, confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.prefs(ctx).edit().putString(Updater.STATE, Updater.IDLE).apply()
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                // anulowane albo przejście do Ustawień po zgodę (Android kończy wtedy sesję):
                // wracamy do „Zaktualizuj do X” bez komunikatu o błędzie
                Updater.prefs(ctx).edit().putString(Updater.STATE, Updater.IDLE).apply()
                Store.log(ctx, ctx.getString(R.string.log_update_cancelled))
            }
            else -> Updater.fail(ctx, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status")
        }
    }
}

/** Nowa wersja apki wystartowała (po aktualizacji z apki albo ręcznej). */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val p = Updater.prefs(ctx)
        val ours = p.getString(Updater.STATE, "") == Updater.INSTALLING
        p.edit().putString(Updater.STATE, Updater.IDLE).remove(Updater.ERROR).apply()
        File(ctx.cacheDir, "update").deleteRecursively()
        Store.log(ctx, ctx.getString(R.string.log_updated, Updater.versionName(ctx)))
        if (ours) Updater.notifyUpdated(ctx) else Updater.cancelNotification(ctx)
        // zegarek dogania telefon; usługa słuchawek zginęła razem ze starym procesem
        Updater.syncWatchSoon(ctx)
        Bt.resync(ctx)
    }
}
