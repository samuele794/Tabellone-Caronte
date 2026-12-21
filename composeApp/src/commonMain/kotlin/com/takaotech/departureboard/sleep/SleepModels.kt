package com.takaotech.departureboard.sleep

import com.takaotech.departureboard.cache.StationSource
import com.takaotech.departureboard.rfi.Station
import com.takaotech.departureboard.watch.WatchSelection
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Chi legge la posizione quando ci sono sia il telefono sia il watch. */
@Serializable
enum class SleepLocationSource { Phone, Watch }

/** La stazione finale del viaggio: c'è la stazione e il suo raggio, ma nessun treno da prendere. */
@Serializable
data class SleepStop(
    val source: StationSource,
    val station: Station,
    /** Raggio scelto per questa stazione; null = quello predefinito. */
    val radiusKm: Int? = null,
)

/**
 * Impostazioni di Sleep Mode. La stazione finale è obbligatoria: senza, Sleep Mode non si attiva
 * perché con il solo elenco dei treni non si saprebbe su quale stazione svegliarsi per ultima.
 */
@Serializable
data class SleepSettings(
    val enabled: Boolean = false,
    val defaultRadiusKm: Int = DEFAULT_RADIUS_KM,
    val locationSource: SleepLocationSource = SleepLocationSource.Phone,
    val finalStop: SleepStop? = null,
) {
    /** Attiva davvero: un file salvato a mano o una stazione tolta non la accendono senza finale. */
    val active: Boolean get() = enabled && finalStop != null

    /** Il raggio di una stazione, entro i limiti: [chosen] se c'è, altrimenti quello predefinito. */
    fun radiusKm(chosen: Int?): Int = clampRadius(chosen ?: defaultRadiusKm)

    companion object {
        const val MIN_RADIUS_KM = 5
        const val MAX_RADIUS_KM = 50

        /** A 300 km/h sono 3 minuti, a 100 km/h 9: abbastanza per svegliarsi e prepararsi. */
        const val DEFAULT_RADIUS_KM = 15

        fun clampRadius(radiusKm: Int): Int = radiusKm.coerceIn(MIN_RADIUS_KM, MAX_RADIUS_KM)

        /** Quello che il campo del raggio tiene di [input]: solo cifre, senza zeri davanti, al più 2. */
        fun radiusDigits(input: String): String =
            input.filter { it in '0'..'9' }.trimStart('0').take(2)

        /** Il raggio scritto in [text]; null se non è un numero tra [MIN_RADIUS_KM] e [MAX_RADIUS_KM]. */
        fun parseRadiusKm(text: String): Int? =
            text.toIntOrNull()?.takeIf { it in MIN_RADIUS_KM..MAX_RADIUS_KM }
    }
}

/**
 * Tutto quello che serve per programmare la sveglia. Il telefono la manda al watch ([SleepPaths.CONFIG])
 * e ognuno la tiene in [SleepStore], così funzionano anche se l'altro non c'è.
 */
@Serializable
data class SleepConfig(
    val settings: SleepSettings = SleepSettings(),
    val trains: List<WatchSelection> = emptyList(),
) {
    fun encode(): String = SleepJson.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String): SleepConfig? = decodeOrNull { SleepJson.decodeFromString(serializer(), text) }
    }
}

/**
 * Stato del watch mandato al telefono ([SleepPaths.STATE]), a ogni posizione e comunque ogni
 * [SleepHandover.HEARTBEAT]. Sono anche i dati con cui il telefono disegna la sua notifica.
 */
@Serializable
data class SleepWatchState(
    val sessionId: String,
    /** Batteria del watch in percentuale; null se non si sa. */
    val batteryPercent: Int? = null,
    /** Il watch non riceve posizioni da oltre [SleepHandover.NO_FIX]. */
    val locationMissing: Boolean = false,
    val totalKm: Double? = null,
    val lastKm: Double? = null,
    val bestKm: Double? = null,
) {
    fun encode(): String = SleepJson.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String): SleepWatchState? = decodeOrNull { SleepJson.decodeFromString(serializer(), text) }
    }
}

/** La sveglia è scattata: [SleepPaths.ALARM], verso l'altro dispositivo. */
@Serializable
data class SleepAlarmMessage(val sessionId: String, val targetName: String) {
    fun encode(): String = SleepJson.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String): SleepAlarmMessage? = decodeOrNull { SleepJson.decodeFromString(serializer(), text) }
    }
}

/**
 * La sessione [sessionId] è finita sull'altro dispositivo ([SleepPaths.STOP]): sveglia spenta,
 * oppure, con [wholeDay], l'utente ha interrotto Sleep Mode per tutta la giornata.
 */
@Serializable
data class SleepStopMessage(val sessionId: String, val wholeDay: Boolean = false) {
    fun encode(): String = SleepJson.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String): SleepStopMessage? = decodeOrNull { SleepJson.decodeFromString(serializer(), text) }
    }
}

/** Percorsi del Wearable Data Layer di Sleep Mode. */
object SleepPaths {
    const val PREFIX = "/sleep/"

    /** DataItem dal telefono: [SleepConfig]. */
    const val CONFIG = "/sleep/config"

    /** Messaggio dal watch: [SleepWatchState]. */
    const val STATE = "/sleep/state"

    /** Messaggio in entrambi i sensi: [SleepAlarmMessage]. */
    const val ALARM = "/sleep/alarm"

    /** Messaggio in entrambi i sensi: [SleepStopMessage]. */
    const val STOP = "/sleep/stop"

    /** Messaggio dal telefono: da qui legge lui la posizione; il contenuto è l'id della sessione. */
    const val TAKEOVER = "/sleep/takeover"
}

/** Come per le impostazioni: un campo nuovo non rompe chi ha una versione precedente dell'app. */
internal val SleepJson = Json { ignoreUnknownKeys = true }

private inline fun <T> decodeOrNull(decode: () -> T): T? =
    try {
        decode()
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
