package cloud.kanvos.battwidget

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.IntentCompat

enum class Kind { BUDS, WATCH, OTHER }

@SuppressLint("MissingPermission")
object Bt {
    // Ukryte API Androida; działa przez refleksję (lista "unsupported", nie zablokowana)
    const val ACTION_BATTERY_LEVEL_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
    const val EXTRA_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"

    fun adapter(ctx: Context): BluetoothAdapter? =
        ctx.getSystemService(BluetoothManager::class.java)?.adapter

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun kind(d: BluetoothDevice): Kind {
        val name = d.name ?: ""
        return when {
            name.contains("Buds", ignoreCase = true) -> Kind.BUDS
            name.contains("Watch", ignoreCase = true) -> Kind.WATCH
            d.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.WEARABLE -> Kind.WATCH
            else -> Kind.OTHER
        }
    }

    /** Model zamiast nazwy nadanej przez użytkownika; Galaxy Buds poznajemy po usłudze SPP Samsunga. */
    fun budsName(ctx: Context, d: BluetoothDevice): String {
        val isGalaxy = d.uuids?.any { it.uuid == BudsService.SPP_UUID } == true
        return Names.buds(d.name, isGalaxy).ifEmpty { ctx.getString(R.string.fallback_buds_name) }
    }

    fun systemBattery(d: BluetoothDevice): Int = try {
        d.javaClass.getMethod("getBatteryLevel").invoke(d) as Int
    } catch (e: Exception) {
        -1
    }

    fun isConnected(d: BluetoothDevice): Boolean = try {
        d.javaClass.getMethod("isConnected").invoke(d) as Boolean
    } catch (e: Exception) {
        false
    }

    fun onConnected(ctx: Context, d: BluetoothDevice) {
        when (kind(d)) {
            Kind.BUDS -> {
                Store.log(ctx, ctx.getString(R.string.log_buds_connected, d.name))
                Store.edit(ctx) {
                    putBoolean(K.BUDS_CONNECTED, true)
                    putString(K.BUDS_NAME, budsName(ctx, d))
                    putString(K.BUDS_ADDR, d.address)
                    // nowa sesja: kasujemy stare odczyty L/P/etui
                    putInt(K.BUDS_L, -1); putInt(K.BUDS_R, -1); putInt(K.BUDS_CASE, -1)
                    putBoolean(K.BUDS_L_CHG, false); putBoolean(K.BUDS_R_CHG, false); putBoolean(K.BUDS_CASE_CHG, false)
                    putBoolean(K.BUDS_LIVE, false)
                    putInt(K.BUDS_SYSTEM, systemBattery(d))
                }
                BudsService.start(ctx, d.address)
            }
            Kind.WATCH -> {
                Store.log(ctx, ctx.getString(R.string.log_watch_connected, d.name))
                Store.edit(ctx) {
                    putBoolean(K.WATCH_BT, true)
                    putString(K.WATCH_ADDR, d.address)
                    d.name?.let { putString(K.WATCH_NAME, it) }
                }
                WatchLink.requestAsync(ctx)
            }
            Kind.OTHER -> Unit
        }
    }

    // Po adresie, nie po nazwie: przy wyłączonym BT getName() zwraca null
    fun onDisconnected(ctx: Context, d: BluetoothDevice) {
        when (d.address) {
            Store.getString(ctx, K.BUDS_ADDR) -> budsGone(ctx)
            Store.getString(ctx, K.WATCH_ADDR) -> watchGone(ctx)
        }
    }

    fun budsGone(ctx: Context) {
        if (!Store.getBoolean(ctx, K.BUDS_CONNECTED)) return
        Store.log(ctx, ctx.getString(R.string.log_buds_disconnected))
        Store.edit(ctx) { putBoolean(K.BUDS_CONNECTED, false); putBoolean(K.BUDS_LIVE, false) }
        BudsService.stop(ctx)
    }

    private fun watchGone(ctx: Context) {
        if (!Store.getBoolean(ctx, K.WATCH_BT)) return
        Store.log(ctx, ctx.getString(R.string.log_watch_disconnected))
        Store.edit(ctx) { putBoolean(K.WATCH_BT, false) }
    }

    /** Uzgadnia zapisany stan z tym, co faktycznie jest połączone (np. po instalacji lub restarcie). */
    fun resync(ctx: Context) {
        if (!hasPermission(ctx)) return
        val adapter = adapter(ctx) ?: return
        val bonded = if (adapter.isEnabled) adapter.bondedDevices.orEmpty() else emptySet()
        val s = Store.read(ctx)
        var budsSeen = false
        var watchSeen = false
        for (d in bonded) {
            if (!isConnected(d)) continue
            when (kind(d)) {
                Kind.BUDS -> {
                    budsSeen = true
                    if (!(s.budsConnected && s.budsAddress == d.address)) {
                        onConnected(ctx, d)
                    } else {
                        Store.edit(ctx) {
                            putInt(K.BUDS_SYSTEM, systemBattery(d))
                            putString(K.BUDS_NAME, budsName(ctx, d))
                        }
                        if (!BudsService.running) BudsService.start(ctx, d.address)
                    }
                }
                Kind.WATCH -> {
                    watchSeen = true
                    if (!Store.getBoolean(ctx, K.WATCH_BT)) onConnected(ctx, d)
                }
                Kind.OTHER -> Unit
            }
        }
        if (!budsSeen) budsGone(ctx)
        if (!watchSeen) watchGone(ctx)
    }
}

class BtReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Bt.hasPermission(context)) return
        val d = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            ?: return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> Bt.onConnected(context, d)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> Bt.onDisconnected(context, d)
        }
    }
}
