package com.takaotech.departureboard.sleep

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.okio.OkioSerializer
import com.takaotech.departureboard.cache.blockingClose
import com.takaotech.departureboard.cache.ioDispatcher
import com.takaotech.departureboard.cache.jsonDataStore
import com.takaotech.departureboard.debuglog.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.serialization.Serializable
import okio.BufferedSink
import okio.BufferedSource
import okio.IOException

/** Quello che Sleep Mode deve ritrovare dopo una chiusura del processo o un riavvio. */
@Serializable
data class SleepState(
    val config: SleepConfig = SleepConfig(),
    /** Id delle sessioni concluse, di ieri e di oggi. */
    val done: List<String> = emptyList(),
    val active: SleepSession? = null,
    /** Il telefono ha preso il posto del watch nella sessione [active]. */
    val tookOver: Boolean = false,
)

/**
 * Lo stato di Sleep Mode, salvato con DataStore in un file JSON su [path] (assoluto).
 *
 * Un solo [SleepStore] per file alla volta: DataStore rifiuta due istanze sullo stesso file.
 */
class SleepStore(path: String) : AutoCloseable {

    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())

    private val store = jsonDataStore(path, SleepStateSerializer, scope)

    val state: Flow<SleepState> = store.data
        .catch { e ->
            if (e !is IOException) throw e
            DebugLog.d(TAG) { "Lettura fallita (${e.message})" }
            emit(SleepState())
        }

    suspend fun load(): SleepState = state.first()

    /** Cambia lo stato in modo atomico; se non si riesce a scrivere, resta quello di prima. */
    suspend fun update(transform: (SleepState) -> SleepState): SleepState =
        try {
            store.updateData(transform)
        } catch (e: IOException) {
            DebugLog.d(TAG) { "Salvataggio fallito (${e.message})" }
            load()
        }

    override fun close() = blockingClose { scope.coroutineContext.job.cancelAndJoin() }

    companion object {
        const val TAG = "SleepMode"
    }
}

private object SleepStateSerializer : OkioSerializer<SleepState> {
    override val defaultValue = SleepState()

    override suspend fun readFrom(source: BufferedSource): SleepState =
        try {
            SleepJson.decodeFromString(SleepState.serializer(), source.readUtf8())
        } catch (e: IllegalArgumentException) {
            throw CorruptionException("Stato di Sleep Mode illeggibile", e)
        }

    override suspend fun writeTo(t: SleepState, sink: BufferedSink) {
        sink.writeUtf8(SleepJson.encodeToString(SleepState.serializer(), t))
    }
}
