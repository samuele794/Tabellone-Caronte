package com.takaotech.departureboard.sleep

import com.takaotech.departureboard.rfi.LatLng
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlinx.serialization.Serializable

/** Una posizione letta dal dispositivo. [accuracyKm] null = precisione non indicata. */
data class SleepFix(val position: LatLng, val accuracyKm: Double?, val at: Long)

/** Perché una sessione finisce da sola. */
enum class SleepClose {
    /** Passate le ore massime senza che la sveglia sia scattata. */
    TimedOut,

    /** Dopo la partenza l'utente non si è mosso: non è salito sul treno. */
    NotBoarded,

    /** La sveglia ha suonato fino al suo limite senza che nessuno la spegnesse. */
    AlarmExpired,
}

/** La barra della notifica, in unità da 100 m (i progress della notifica sono interi). */
data class SleepProgress(
    val total: Int,
    val current: Int,
    /** Dove scatta la sveglia: il progress point. */
    val alarmPoint: Int,
)

/**
 * Il tratto in corso e quello che si sa finora. Una macchina a stati senza nulla di Android, con
 * tutti i tempi in millisecondi dall'epoch: si salva a ogni passo, così dopo una chiusura del
 * processo si riprende da dove si era.
 */
@Serializable
data class SleepSession(
    val id: String,
    val trainKey: String,
    val label: String,
    val targetName: String,
    val target: LatLng,
    val departure: LatLng? = null,
    val radiusKm: Double,
    val scheduledAt: Long,
    val locationAt: Long,
    val endAt: Long,
    /** Prima posizione letta: da qui si misura quanto ci si è mossi. */
    val firstFix: LatLng? = null,
    /** Inizio della barra: la distanza massima dalla stazione vista finora. */
    val totalKm: Double? = null,
    val lastKm: Double? = null,
    /** La distanza minima vista: la barra non torna indietro sui percorsi tortuosi. */
    val bestKm: Double? = null,
    val lastFixAt: Long = 0,
    /** Si è stati fuori dall'area: da qui entrarci fa scattare la sveglia. */
    val armed: Boolean = false,
    val insideFixes: Int = 0,
    val movedKm: Double = 0.0,
    /** Quando si è iniziato a leggere la posizione. */
    val trackingSince: Long = 0,
    /** Ritardo letto dal monitor, che sposta il controllo "non salito". */
    val delayMinutes: Int = 0,
    val delayChecked: Boolean = false,
    /** Quando è scattata la sveglia; 0 se non è scattata. */
    val ringingAt: Long = 0,
) {
    val ringing: Boolean get() = ringingAt > 0

    /** Da ora serve la posizione, salvo che la sveglia stia già suonando. */
    fun wantsLocation(now: Long): Boolean = !ringing && now >= locationAt

    /** Una posizione nuova. Fa scattare la sveglia solo passando da fuori a dentro l'area. */
    fun onFix(fix: SleepFix): SleepSession {
        val distance = GeoMath.distanceKm(fix.position, target)
        val inside = distance <= radiusKm
        val first = firstFix ?: fix.position
        val insideCount = if (inside) insideFixes + 1 else 0
        val reliable = fix.accuracyKm != null && fix.accuracyKm <= radiusKm / 2
        val fire = !ringing && armed && inside && (reliable || insideCount >= 2)
        return copy(
            firstFix = first,
            totalKm = maxOf(totalKm ?: 0.0, distance, departure?.let { GeoMath.distanceKm(it, target) } ?: 0.0),
            lastKm = distance,
            bestKm = min(bestKm ?: distance, distance),
            lastFixAt = fix.at,
            armed = armed || !inside,
            insideFixes = insideCount,
            movedKm = max(movedKm, GeoMath.distanceKm(first, fix.position)),
            ringingAt = if (fire) fix.at else ringingAt,
        )
    }

    /** Si comincia a leggere la posizione adesso. */
    fun trackingStarted(now: Long): SleepSession =
        if (trackingSince > 0) this else copy(trackingSince = now)

    /** Il ritardo letto dal monitor; null se non si è riusciti a leggerlo o il treno non c'è. */
    fun delayChecked(minutes: Int?): SleepSession = copy(
        delayMinutes = minutes ?: UNKNOWN_DELAY_MINUTES,
        delayChecked = true,
    )

    /** Da quando si controlla se l'utente è salito: mai prima di averlo seguito per un po'. */
    fun notBoardedAt(): Long = maxOf(
        scheduledAt + SleepPlanner.NOT_BOARDED_AFTER.inWholeMilliseconds +
                delayMinutes.minutes.inWholeMilliseconds,
        if (trackingSince > 0) trackingSince + MIN_TRACKING.inWholeMilliseconds else 0,
    )

    /** È ora di leggere il ritardo dal monitor, prima di decidere che l'utente non è salito. */
    fun needsDelayCheck(now: Long): Boolean =
        !ringing && !delayChecked && now >= notBoardedAt() && movedKm < NOT_BOARDED_KM

    /** Se la sessione deve finire da sola adesso, e perché. */
    fun closeReason(now: Long): SleepClose? = when {
        ringing -> if (now >= ringingAt + ALARM_MAX.inWholeMilliseconds) SleepClose.AlarmExpired else null
        now >= endAt -> SleepClose.TimedOut
        delayChecked && now >= notBoardedAt() && movedKm < NOT_BOARDED_KM -> SleepClose.NotBoarded
        else -> null
    }

    /** Il prossimo istante in cui c'è qualcosa da controllare anche senza nessuna posizione. */
    fun nextDeadline(now: Long): Long {
        if (ringing) return ringingAt + ALARM_MAX.inWholeMilliseconds
        val deadlines = listOf(locationAt, notBoardedAt(), endAt).filter { it > now }
        return deadlines.minOrNull() ?: (now + MIN_CHECK.inWholeMilliseconds)
    }

    /**
     * Ogni quanto serve una posizione: il tempo minimo per arrivare all'area a [MAX_SPEED_KMH], così
     * anche il treno più veloce non la attraversa tra due letture. Mai meno di [minIntervalMillis].
     */
    fun locationIntervalMillis(minIntervalMillis: Long): Long {
        val km = lastKm?.let { (it - radiusKm).coerceAtLeast(0.0) } ?: 0.0
        val millis = (km / MAX_SPEED_KMH * 3_600_000).toLong()
        return millis.coerceIn(minIntervalMillis, MAX_INTERVAL.inWholeMilliseconds)
    }

    /** Vicino all'area conviene la precisione alta; lontano basta quella bilanciata. */
    fun wantsHighAccuracy(): Boolean = lastKm?.let { it - radiusKm <= HIGH_ACCURACY_KM } ?: false

    /** Non arrivano posizioni da troppo: la notifica lo dice. */
    fun locationMissing(now: Long): Boolean {
        if (!wantsLocation(now)) return false
        val since = if (lastFixAt > 0) lastFixAt else maxOf(trackingSince, locationAt)
        return now - since >= SleepHandover.NO_FIX.inWholeMilliseconds
    }

    /** Km che mancano alla sveglia; null finché non c'è una posizione. */
    fun kmToAlarm(): Double? = lastKm?.let { (it - radiusKm).coerceAtLeast(0.0) }

    /** La barra della notifica; null finché non c'è una posizione. */
    fun progress(): SleepProgress? {
        val total = totalKm ?: return null
        val best = bestKm ?: return null
        val units = (total * UNITS_PER_KM).roundToInt().coerceAtLeast(1)
        return SleepProgress(
            total = units,
            current = ((total - best) * UNITS_PER_KM).roundToInt().coerceIn(0, units),
            alarmPoint = ((total - radiusKm) * UNITS_PER_KM).roundToInt().coerceIn(0, units),
        )
    }

    /** I dati arrivati dal watch, quando è lui a leggere la posizione. */
    fun withWatchState(state: SleepWatchState): SleepSession =
        copy(totalKm = state.totalKm ?: totalKm, lastKm = state.lastKm ?: lastKm, bestKm = state.bestKm ?: bestKm)

    /** Stato da mandare al telefono. */
    fun watchState(batteryPercent: Int?, now: Long) = SleepWatchState(
        sessionId = id,
        batteryPercent = batteryPercent,
        locationMissing = locationMissing(now),
        totalKm = totalKm,
        lastKm = lastKm,
        bestKm = bestKm,
    )

    companion object {
        /** Spostamento minimo per dire che l'utente è salito sul treno. */
        const val NOT_BOARDED_KM = 3.0

        const val MAX_SPEED_KMH = 300.0
        const val HIGH_ACCURACY_KM = 10.0
        private const val UNITS_PER_KM = 10
        val MAX_INTERVAL = 5.minutes

        /** Senza il dato del monitor si concede ancora questo tempo, per non chiudere per sbaglio. */
        private const val UNKNOWN_DELAY_MINUTES = 30

        /** Aperta tardi, una sessione si segue almeno per questo tempo prima di dirla "non salito". */
        private val MIN_TRACKING = 30.minutes
        private val MIN_CHECK = 5.minutes

        /** Oltre, la sveglia smette di vibrare da sola. */
        val ALARM_MAX = 30.minutes

        fun of(planned: SleepPlanned) = SleepSession(
            id = planned.id,
            trainKey = planned.leg.train.key,
            label = planned.leg.train.label,
            targetName = planned.leg.target.name,
            target = planned.leg.targetPosition,
            departure = planned.leg.train.station.position,
            radiusKm = planned.leg.effectiveRadiusKm,
            scheduledAt = planned.scheduled.toEpochMilliseconds(),
            locationAt = planned.locationAt.toEpochMilliseconds(),
            endAt = planned.endAt.toEpochMilliseconds(),
        )
    }
}

/**
 * Quando il telefono prende il posto del watch, con la posizione affidata allo smartwatch. Non si
 * distingue un watch spento da uno solo scollegato: in entrambi i casi subentra e ci resta fino a
 * fine sessione.
 */
object SleepHandover {
    /** Ogni quanto il watch dà notizie, anche senza posizioni nuove. */
    val HEARTBEAT = 2.minutes

    /** Senza notizie da questo tempo il watch si dà per perso. */
    val SILENCE = 5.minutes

    /** Senza posizioni da questo tempo la lettura si dà per fallita. */
    val NO_FIX = 5.minutes

    /** Sotto questa batteria il watch si considera scarico. */
    const val LOW_BATTERY_PERCENT = 10

    /**
     * Se il telefono deve subentrare: [state] è l'ultimo stato ricevuto per questa sessione,
     * [lastHeard] quando è arrivato (o quando la sessione è stata aperta, se non è arrivato nulla),
     * misurato con l'orologio del telefono.
     */
    fun shouldTakeOver(state: SleepWatchState?, lastHeard: Long, now: Long): Boolean {
        if (now - lastHeard >= SILENCE.inWholeMilliseconds) return true
        if (state == null) return false
        return state.locationMissing ||
                (state.batteryPercent != null && state.batteryPercent <= LOW_BATTERY_PERCENT)
    }
}
