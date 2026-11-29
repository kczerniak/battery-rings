package cloud.kanvos.battwidget

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Działa tylko wtedy, gdy słuchawki są połączone. Trzyma otwarty kanał RFCOMM
 * do Buds i odbiera z niego aktualizacje baterii (L/P/etui). Bezczynne gniazdo
 * RFCOMM praktycznie nie zużywa energii.
 */
@SuppressLint("MissingPermission")
class BudsService : Service() {

    companion object {
        /** UUID usługi SPP nowszych Galaxy Buds (Buds+, Live, Pro, Buds2…) */
        val SPP_UUID: UUID = UUID.fromString("2e73a4ad-332d-41fc-90e2-16bef06523f2")
        private const val CHANNEL = "buds"
        private const val NOTIF_ID = 1

        @Volatile var running = false
            private set

        fun start(ctx: Context, address: String) {
            val i = Intent(ctx, BudsService::class.java).putExtra("addr", address)
            try {
                ctx.startForegroundService(i)
            } catch (e: Exception) {
                // np. ForegroundServiceStartNotAllowedException, gdy brak powiązania CDM
                Store.log(ctx, ctx.getString(R.string.log_fgs_blocked, e.javaClass.simpleName))
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, BudsService::class.java))
        }
    }

    @Volatile private var active = false
    private var worker: Thread? = null
    private var socket: BluetoothSocket? = null
    private var address: String? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val d = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            if (d?.address != address) return
            val level = intent.getIntExtra(Bt.EXTRA_BATTERY_LEVEL, -1)
            if (level >= 0) Store.edit(context) { putInt(K.BUDS_SYSTEM, level) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_MIN)
        )
        ContextCompat.registerReceiver(
            this, batteryReceiver, IntentFilter(Bt.ACTION_BATTERY_LEVEL_CHANGED), ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)

        val addr = intent?.getStringExtra("addr") ?: Store.getString(this, K.BUDS_ADDR)
        if (addr.isEmpty() || !Store.getBoolean(this, K.BUDS_CONNECTED)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker?.isAlive == true && addr == address) return START_STICKY

        stopWorker()
        address = addr
        active = true
        worker = thread(name = "buds-rfcomm") { loop(addr) }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        stopWorker()
        unregisterReceiver(batteryReceiver)
        Store.edit(this) { putBoolean(K.BUDS_LIVE, false) }
        super.onDestroy()
    }

    private fun stopWorker() {
        active = false
        try { socket?.close() } catch (_: IOException) {}
        worker?.interrupt()
        worker = null
    }

    private fun loop(addr: String) {
        val device = Bt.adapter(this)?.getRemoteDevice(addr) ?: return
        var backoffMs = 5_000L
        var loggedCrc = false
        while (active) {
            try {
                val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
                socket = s
                s.connect()
                Store.log(this, getString(R.string.log_rfcomm_connected, device.name))
                Store.edit(this) { putBoolean(K.BUDS_LIVE, true) }
                backoffMs = 5_000L

                val parser = BudsProtocol.Parser()
                val input = s.inputStream
                val buf = ByteArray(2048)
                while (active) {
                    val n = input.read(buf)
                    if (n < 0) break
                    for (msg in parser.feed(buf, n)) {
                        if (!msg.crcOk && !loggedCrc) {
                            loggedCrc = true
                            Store.log(this, getString(R.string.log_crc_mismatch, msg.id))
                        }
                        handle(msg)
                    }
                }
            } catch (e: IOException) {
                if (active) Store.log(this, getString(R.string.log_rfcomm_error, e.message ?: ""))
            } catch (e: SecurityException) {
                Store.log(this, getString(R.string.log_no_bt_permission))
                active = false
            } finally {
                try { socket?.close() } catch (_: IOException) {}
                socket = null
                Store.edit(this) { putBoolean(K.BUDS_LIVE, false) }
            }

            if (!active || !Store.getBoolean(this, K.BUDS_CONNECTED)) break
            // Przy wyłączeniu BT nie przychodzi ACL_DISCONNECTED, więc sprawdzamy sami
            try { Thread.sleep(1_500) } catch (_: InterruptedException) { break }
            if (!Bt.isConnected(device)) {
                Bt.budsGone(this)
                break
            }
            try {
                Thread.sleep(backoffMs)
            } catch (_: InterruptedException) {
                break
            }
            backoffMs = (backoffMs * 2).coerceAtMost(120_000L)
        }
        if (active) stopSelf()
    }

    private var last: BudsProtocol.Battery? = null

    private fun handle(msg: BudsProtocol.Message) {
        val b = BudsProtocol.battery(msg) ?: return
        val prev = last
        // Buds wysyłają status co kilkanaście sekund; zapisujemy tylko zmiany
        if (prev != null && prev.left == b.left && prev.right == b.right && prev.case == b.case &&
            (b.leftCharging == null || (prev.leftCharging == b.leftCharging &&
                prev.rightCharging == b.rightCharging && prev.caseCharging == b.caseCharging))
        ) return
        last = if (b.leftCharging == null && prev != null) {
            b.copy(leftCharging = prev.leftCharging, rightCharging = prev.rightCharging, caseCharging = prev.caseCharging)
        } else b
        Store.log(this, getString(R.string.log_buds_battery, b.left, b.right, b.case, msg.id))
        Store.edit(this) {
            putInt(K.BUDS_L, b.left.takeIf { it in 1..100 } ?: -1)
            putInt(K.BUDS_R, b.right.takeIf { it in 1..100 } ?: -1)
            // etui poza zakresem = słuchawki nie znają stanu etui (zwykle są poza nim)
            val case = b.case.takeIf { it in 1..100 } ?: -1
            putInt(K.BUDS_CASE, case)
            if (case >= 0) {
                putInt(K.BUDS_CASE_LAST, case)
                putLong(K.BUDS_CASE_LAST_TS, System.currentTimeMillis())
                putString(K.BUDS_CASE_LAST_ADDR, address)
            }
            b.leftCharging?.let { putBoolean(K.BUDS_L_CHG, it) }
            b.rightCharging?.let { putBoolean(K.BUDS_R_CHG, it) }
            b.caseCharging?.let { putBoolean(K.BUDS_CASE_CHG, it) }
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(getString(R.string.notif_title))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
