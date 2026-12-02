package cloud.kanvos.battwidget

import android.content.Context
import android.net.Uri
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/** Komunikacja z apką na zegarku przez Wearable Data Layer. */
object WatchLink {
    const val CAPABILITY = "battery_reporter"
    const val PATH_DATA = "/battery"
    const val PATH_REQUEST = "/battery/request"

    /** Prosi zegarek o świeży odczyt i od razu bierze ostatni znany. */
    suspend fun request(ctx: Context) {
        try {
            val nodes = Wearable.getCapabilityClient(ctx)
                .getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
            Store.edit(ctx) { putBoolean(K.WATCH_NEARBY, nodes.any { it.isNearby }) }
            val messages = Wearable.getMessageClient(ctx)
            for (n in nodes) messages.sendMessage(n.id, PATH_REQUEST, null).await()

            val items = Wearable.getDataClient(ctx)
                .getDataItems(Uri.parse("wear://*$PATH_DATA")).await()
            try {
                items.maxByOrNull { DataMapItem.fromDataItem(it).dataMap.getLong("ts") }
                    ?.let { apply(ctx, DataMapItem.fromDataItem(it).dataMap) }
            } finally {
                items.release()
            }
        } catch (e: Exception) {
            Store.log(ctx, ctx.getString(R.string.log_watch_error, "${e.javaClass.simpleName}: ${e.message}"))
        }
    }

    fun requestAsync(ctx: Context) {
        val app = ctx.applicationContext
        appScope.launch { request(app) }
    }

    fun apply(ctx: Context, map: DataMap) {
        val ts = map.getLong("ts")
        if (ts < Store.read(ctx).watchTs) return
        // od 0.5.0 zegarek podaje swoją wersję; starsze nie umieją się aktualizować
        if (map.containsKey("ver")) {
            Updater.onWatchVersion(ctx, map.getLong("ver"), map.getString("ver_name") ?: "", map.getBoolean("can_install"))
        }
        Alarms.onWatchData(ctx, map)
        Store.edit(ctx) {
            putInt(K.WATCH_LEVEL, map.getInt("level", -1))
            putBoolean(K.WATCH_CHG, map.getBoolean("charging"))
            putLong(K.WATCH_TS, ts)
            // nazwa z Bluetootha ("Galaxy Watch7 (07FW)") jest ładniejsza niż model z zegarka
            if (Store.getString(ctx, K.WATCH_NAME).isEmpty()) {
                map.getString("name")?.takeIf { it.isNotBlank() }?.let { putString(K.WATCH_NAME, it) }
            }
        }
    }
}

class PhoneListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type != DataEvent.TYPE_CHANGED) continue
            when (e.dataItem.uri.path) {
                WatchLink.PATH_DATA -> WatchLink.apply(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                Modes.PATH_WATCH -> Modes.applyRemote(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                Updater.PATH_WATCH_STATUS -> Updater.onWatchStatus(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
            }
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == Alarms.PATH_ACTION) Alarms.onWatchAction(this, DataMap.fromByteArray(event.data))
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        if (info.name != WatchLink.CAPABILITY) return
        val nearby = info.nodes.any { it.isNearby }
        Store.log(this, getString(if (nearby) R.string.log_watch_nearby else R.string.log_watch_away))
        Store.edit(this) { putBoolean(K.WATCH_NEARBY, nearby) }
        Bt.resync(this)
        if (nearby) WatchLink.requestAsync(this)
    }
}
