package com.takaotech.departureboard.sleep

import android.content.Context
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.takaotech.departureboard.debuglog.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * L'altro dispositivo, con il Wearable Data Layer. Senza Google Play Services o senza l'altra app le
 * chiamate falliscono: per Sleep Mode vuol dire solo che l'altro non è raggiungibile.
 */
class SleepPeer(context: Context, private val capability: String) {

    private val messages = Wearable.getMessageClient(context)
    private val data = Wearable.getDataClient(context)
    private val capabilities = Wearable.getCapabilityClient(context)

    private suspend fun reachableNodes(): List<String> = guarded(emptyList()) {
        capabilities.getCapability(capability, CapabilityClient.FILTER_REACHABLE).await()
            .nodes.map { it.id }
    }

    suspend fun reachable(): Boolean = reachableNodes().isNotEmpty()

    /** Manda [text] su [path] a tutti i nodi raggiungibili; false se non è arrivato a nessuno. */
    suspend fun send(path: String, text: String): Boolean =
        reachableNodes().map { node ->
            guarded(false) {
                messages.sendMessage(node, path, text.encodeToByteArray()).await()
                true
            }
        }.any { it }

    /** Pubblica la configurazione: il sistema la consegna appena l'altro è raggiungibile. */
    suspend fun publishConfig(config: SleepConfig) = guarded(Unit) {
        val request = PutDataMapRequest.create(SleepPaths.CONFIG).apply {
            dataMap.putString(KEY_JSON, config.encode())
        }.asPutDataRequest().setUrgent()
        data.putDataItem(request).await()
        Unit
    }

    /** L'ultima configurazione già sincronizzata; null se non ce n'è. */
    suspend fun loadConfig(): SleepConfig? = guarded(null) {
        val items = data.dataItems.await()
        try {
            items.firstOrNull { it.uri.path == SleepPaths.CONFIG }
                ?.let { DataMapItem.fromDataItem(it).dataMap.getString(KEY_JSON) }
                ?.let(SleepConfig::decode)
        } finally {
            items.release()
        }
    }

    private suspend fun <T> guarded(default: T, block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.d(SleepStore.TAG) { "Data Layer non disponibile (${e.message})" }
            default
        }

    companion object {
        /** Chiave del JSON nel DataItem. */
        const val KEY_JSON = "json"
    }
}
