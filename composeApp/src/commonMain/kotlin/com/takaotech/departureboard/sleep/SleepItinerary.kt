package com.takaotech.departureboard.sleep

import com.takaotech.departureboard.rfi.LatLng
import com.takaotech.departureboard.rfi.Station
import com.takaotech.departureboard.watch.WatchPlan
import com.takaotech.departureboard.watch.WatchSelection
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.math.min
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Un tratto del viaggio: si prende [train] e ci si sveglia entrando nel raggio di [target].
 *
 * [radiusKm] è il raggio scelto; [effectiveRadiusKm] è quello usato davvero, mai oltre metà della
 * distanza dalla partenza: tra Bologna e Modena (circa 40 km), con un raggio di 50, si partirebbe
 * già dentro l'area e la sveglia non avrebbe un confine da attraversare.
 */
data class SleepLeg(
    val train: WatchSelection,
    val target: Station,
    val targetPosition: LatLng,
    val radiusKm: Int,
    val effectiveRadiusKm: Double,
) {
    /** Il raggio è stato ridotto rispetto a quello scelto. */
    val radiusReduced: Boolean get() = effectiveRadiusKm < radiusKm
}

/**
 * L'elenco dei treni seguiti, letto come itinerario: la prima stazione è la partenza e lì la sveglia
 * non suona; ogni treno porta alla stazione del treno dopo e l'ultimo alla stazione finale.
 *
 * Copre il viaggio diretto (A + finale B), i cambi (A, B + finale C) e l'andata e ritorno
 * (A, B + finale A).
 */
object SleepItinerary {

    /** L'elenco va letto come un itinerario, e serve l'avviso che la prima è la partenza. */
    fun needsDepartureWarning(trains: List<WatchSelection>): Boolean = trains.size >= 2

    /**
     * I tratti di [trains]. Mancano quelli che non portano da nessuna parte (due voci di fila sulla
     * stessa stazione) e quelli verso una stazione senza coordinate ([missingPositions]).
     */
    fun legs(trains: List<WatchSelection>, settings: SleepSettings): List<SleepLeg> {
        val final = settings.finalStop ?: return emptyList()
        return trains.mapIndexedNotNull { i, train ->
            val next = trains.getOrNull(i + 1)
            val target = next?.station ?: final.station
            val chosen = if (next != null) next.wakeRadiusKm else final.radiusKm
            val position = target.position
            if (position == null || samePlace(train.station, target)) return@mapIndexedNotNull null
            val radius = settings.radiusKm(chosen)
            val half = train.station.position?.let { GeoMath.distanceKm(it, position) / 2 }
            SleepLeg(train, target, position, radius, min(radius.toDouble(), half ?: radius.toDouble()))
        }
    }

    /** Nomi delle stazioni su cui ci si dovrebbe svegliare, ma di cui non si conosce la posizione. */
    fun missingPositions(trains: List<WatchSelection>, settings: SleepSettings): List<String> =
        (trains.drop(1).map { it.station } + listOfNotNull(settings.finalStop?.station))
            .filter { it.position == null }
            .map { it.name }
            .distinct()

    /**
     * Quello che impedisce di attivare Sleep Mode, o di usarla su qualche treno: l'interfaccia lo
     * mostra così com'è. Vuoto se è tutto a posto.
     */
    fun issues(trains: List<WatchSelection>, settings: SleepSettings): List<String> = buildList {
        if (settings.finalStop == null) add("Imposta la stazione finale del viaggio")
        if (trains.isEmpty()) add("Aggiungi almeno un treno nella sezione Smartwatch")
        val missing = missingPositions(trains, settings)
        if (missing.isNotEmpty()) add("Posizione non disponibile per: ${missing.joinToString()}")
        val final = settings.finalStop?.station
        if (final != null && trains.size == 1 && samePlace(trains.single().station, final)) {
            add("La stazione finale è uguale a quella di partenza")
        }
    }

    /**
     * Il raggio massimo usato davvero per la voce [trainKey], o per la stazione finale se null: metà
     * della distanza dalla stazione da cui ci si arriva. null se non si può calcolare.
     */
    fun halfDistanceKm(trains: List<WatchSelection>, trainKey: String?, final: Station? = null): Double? {
        val index = if (trainKey == null) trains.size else trains.indexOfFirst { it.key == trainKey }
        val from = trains.getOrNull(index - 1)?.station?.position ?: return null
        val to = (if (trainKey == null) final else trains[index].station)?.position ?: return null
        return GeoMath.distanceKm(from, to) / 2
    }

    private fun samePlace(a: Station, b: Station): Boolean =
        a.name == b.name || (a.position != null && a.position == b.position)
}

/** Un tratto in un giorno preciso: da qui si ricavano gli orari della sessione. */
class SleepPlanned(val leg: SleepLeg, val day: LocalDate, val scheduled: Instant) {
    val id: String get() = SleepPlanner.sessionId(day, leg.train)
    val openAt: Instant get() = scheduled - SleepPlanner.WINDOW_BEFORE
    val locationAt: Instant get() = scheduled - SleepPlanner.LOCATION_BEFORE
    val endAt: Instant get() = scheduled + SleepPlanner.MAX_DURATION

    /** Dopo questo istante non si apre più: il treno è partito da un pezzo. */
    val lastOpenAt: Instant get() = scheduled + SleepPlanner.NOT_BOARDED_AFTER
}

/** Decide quale tratto seguire e quando: una sessione alla volta, in ordine di apertura. */
object SleepPlanner {
    /** Come la fascia attuale del watch: la notifica compare da qui. */
    val WINDOW_BEFORE = WatchPlan.WINDOW_BEFORE

    /** Da qui si comincia a leggere la posizione: prima sarebbe solo batteria sprecata. */
    val LOCATION_BEFORE = 10.minutes

    /** Passato questo tempo dalla partenza, senza essersi mossi, l'utente non è salito. */
    val NOT_BOARDED_AFTER = 60.minutes

    /** Tetto alla durata di una sessione, se la sveglia non scatta mai. */
    val MAX_DURATION = 8.hours

    fun sessionId(day: LocalDate, train: WatchSelection): String = "$day/${train.key}"

    /** Giornata di una sessione (il prefisso di [sessionId]). */
    fun dayOf(sessionId: String): String = sessionId.substringBefore('/')

    /**
     * Il prossimo tratto da seguire: quello con l'apertura più vicina tra quelli non ancora conclusi
     * ([done]). Se la sua apertura è già passata, è da aprire adesso. null se non ce n'è nessuno
     * con un orario noto.
     */
    fun next(legs: List<SleepLeg>, done: Set<String>, now: Instant): SleepPlanned? {
        val today = WatchPlan.serviceDay(now)
        val days = listOf(today.minus(DatePeriod(days = 1)), today, today.plus(DatePeriod(days = 1)))
        return days.flatMap { day ->
            legs.mapNotNull { leg ->
                val time = leg.train.time ?: return@mapNotNull null
                WatchPlan.scheduled(time, day)?.let { SleepPlanned(leg, day, it) }
            }
        }
            .filter { it.id !in done && now <= it.lastOpenAt }
            .minByOrNull { it.openAt }
    }

    /** Tutti i tratti della giornata [day], da segnare conclusi quando l'utente interrompe. */
    fun idsOfDay(legs: List<SleepLeg>, day: LocalDate): List<String> =
        legs.map { sessionId(day, it.train) }

    /** I tratti conclusi da ricordare: quelli di ieri e di oggi, il resto non torna più. */
    fun pruned(done: Collection<String>, now: Instant): List<String> {
        val today = WatchPlan.serviceDay(now)
        val keep = setOf(today.toString(), today.minus(DatePeriod(days = 1)).toString())
        return done.filter { dayOf(it) in keep }
    }
}
