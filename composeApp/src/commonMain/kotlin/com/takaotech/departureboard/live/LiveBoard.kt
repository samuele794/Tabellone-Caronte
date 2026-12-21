package com.takaotech.departureboard.live

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.savedstate.serialization.SavedStateConfiguration
import com.takaotech.departureboard.BackgroundSound
import com.takaotech.departureboard.BoardColors
import com.takaotech.departureboard.BoardFooter
import com.takaotech.departureboard.BoardLabels
import com.takaotech.departureboard.BoardLayout
import com.takaotech.departureboard.BoardStyle
import com.takaotech.departureboard.Departure
import com.takaotech.departureboard.DepartureBoard
import com.takaotech.departureboard.FlapClatter
import com.takaotech.departureboard.LocalFlapClatter
import com.takaotech.departureboard.MapCamera
import com.takaotech.departureboard.MapStation
import com.takaotech.departureboard.StationMapSupported
import com.takaotech.departureboard.announce.Announcement
import com.takaotech.departureboard.announce.Announcer
import com.takaotech.departureboard.announce.PlaceNames
import com.takaotech.departureboard.cache.StationCache
import com.takaotech.departureboard.cache.StationSource
import com.takaotech.departureboard.debuglog.DebugLog
import com.takaotech.departureboard.rfi.BoardMode
import com.takaotech.departureboard.rfi.LatLng
import com.takaotech.departureboard.rfi.RfiMapper
import com.takaotech.departureboard.rfi.Station
import com.takaotech.departureboard.viaggiatreno.StationPositions
import com.takaotech.departureboard.viaggiatreno.ViaggiaTrenoClient
import com.takaotech.departureboard.sleep.SleepControl
import com.takaotech.departureboard.sleep.SleepItinerary
import com.takaotech.departureboard.sleep.SleepLocationSource
import com.takaotech.departureboard.sleep.SleepSettings
import com.takaotech.departureboard.sleep.SleepStop
import com.takaotech.departureboard.watch.WatchPlan
import com.takaotech.departureboard.watch.WatchSelection
import com.takaotech.departureboard.watch.WatchSync
import com.takaotech.departureboard.watch.WatchedTrain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format
import kotlinx.datetime.format.DayOfWeekNames
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.format.char
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/**
 * Stato del tabellone collegato a uno dei [sources] (RFI, FNM…), scelto insieme alla stazione.
 * Con un [announcer] le variazioni tra un aggiornamento e il successivo vengono annunciate a voce;
 * con una [stationCache] gli elenchi stazioni si scaricano al più una volta al mese; con un
 * [settingsStore] stazione, scorrimento, annunci e intervalli di aggiornamento si ritrovano alla
 * riapertura dell'app. Con un [flapClatter] il tabellone a palette crepita quando gira; con un
 * [backgroundSound] suona in loop il sottofondo di stazione. Con un [watchSync] si sceglie anche il
 * treno da seguire sullo smartwatch. Con [viaggiaTreno] gli elenchi stazioni arrivano con la posizione
 * di ogni stazione, per la mappa.
 */
@Stable
class LiveBoardState(
    private val sources: Map<StationSource, BoardSource>,
    initialSource: StationSource = StationSource.Rfi,
    initial: Station = sources.getValue(initialSource).defaultStation,
    private val announcer: Announcer? = null,
    private val stationCache: StationCache? = null,
    private val settingsStore: SettingsStore? = null,
    /** Suono delle palette; null = la piattaforma non lo riproduce. */
    val flapClatter: FlapClatter? = null,
    /** Sottofondo di stazione; null = la piattaforma non lo riproduce. */
    val backgroundSound: BackgroundSound? = null,
    /** Collegamento con lo smartwatch; null = la piattaforma non ne ha. */
    val watchSync: WatchSync? = null,
    /** Posizioni delle stazioni; null = la piattaforma non mostra la mappa. */
    private val viaggiaTreno: ViaggiaTrenoClient? = null,
    /** Sleep Mode; null = la piattaforma non ne ha. */
    val sleepControl: SleepControl? = null,
) {
    /** Gli annunci del tabellone, se la piattaforma li ha: tacciono se spenti o silenziati. */
    private val voice = announcer?.let { announcer ->
        object : BoardVoice {
            override fun announce(news: List<Announcement>): Boolean {
                if (announce && !soundsHeld) {
                    announcer.enqueue(news)
                    return true
                }
                DebugLog.d(Announcer.TAG) {
                    "Annunci ${if (soundsHeld) "silenziati" else "spenti"}: scartati ${news.joinToString { it.code }}"
                }
                return false
            }

            override fun clear() = announcer.clear()
        }
    }

    /** Dati e aggiornamento del tabellone a tutto schermo. */
    val feed = BoardFeed(sources, { BoardTarget(source, station, mode) }, { announceBlink }, voice)

    /** Fornitori disponibili, nell'ordine delle schede del dialogo stazione. */
    val availableSources: List<StationSource> = StationSource.entries.filter { it in sources }

    private var stationLists by mutableStateOf<Map<StationSource, List<Station>>>(emptyMap())
    private var stationErrors by mutableStateOf<Map<StationSource, String>>(emptyMap())

    /** Elenco stazioni di [source]; vuoto finché non è caricato. */
    fun stations(source: StationSource): List<Station> = stationLists[source].orEmpty()

    fun stationsError(source: StationSource): String? = stationErrors[source]

    /**
     * Posizione della stazione mostrata. Una scelta salvata prima che ci fossero le posizioni ne è
     * senza: la si prende dall'elenco, appena caricato.
     */
    val stationPosition: LatLng?
        get() = station.position ?: stations(source).firstOrNull { it.id == station.id }?.position

    /** È aperta la mappa: il tabellone non si aggiorna. */
    var showMap by mutableStateOf(false)
        private set

    /**
     * Stazioni di tutti gli elenchi caricati che hanno una posizione, una per punto: la stessa
     * stazione RFI e FNM (Milano Centrale) è un solo segnaposto.
     */
    val mapStations: List<MapStation> by derivedStateOf {
        availableSources
            .flatMap { source ->
                stations(source).mapNotNull { s -> s.position?.let { Triple(it, source, s) } }
            }
            .groupBy { it.first }
            .map { (position, entries) ->
                MapStation(
                    entries.first().third.name,
                    position,
                    entries.distinctBy { it.second }.associate { it.second to it.third },
                )
            }
    }

    /**
     * Finestra di [station] sulla mappa, col tabellone del primo dei suoi fornitori: si aggiorna
     * come quello a tutto schermo, ma senza annunci. [slot] la sposta nella cascata delle finestre.
     */
    fun mapBoard(station: MapStation, slot: Int = 0): MapBoard {
        val (source, boardStation) = station.stations.entries.first()
        return MapBoard(station, source, boardStation, sources, { announceBlink }, slot)
    }

    /**
     * Finestre dei tabelloni aperte sulla mappa, l'ultima sopra le altre. Stanno qui e non nella
     * schermata, così una rotazione le ritrova con i loro dati; si chiudono uscendo dalla mappa.
     */
    var mapBoards by mutableStateOf<List<MapBoard>>(emptyList())
        private set

    /**
     * Apre la finestra di [station], o porta sopra le altre quella già aperta. Con già
     * [MAX_MAP_BOARDS] finestre non chiude nulla e restituisce false.
     */
    fun openMapBoard(station: MapStation): Boolean {
        val board = mapBoards.firstOrNull { it.station == station } ?: run {
            if (mapBoards.size >= MAX_MAP_BOARDS) return false
            mapBoard(station, slot = mapBoards.size)
        }
        if (mapBoards.lastOrNull() != board) mapBoards = mapBoards - board + board
        return true
    }

    fun closeMapBoard(board: MapBoard) {
        mapBoards -= board
    }

    /**
     * Il tabellone a tutto schermo passa alla stazione e alla modalità di [board], come
     * scegliendole nelle impostazioni; poi va chiusa la mappa.
     */
    fun showOnBoard(board: MapBoard) {
        select(board.source, board.boardStation)
        mode = board.mode
    }

    /** Inquadratura della mappa aperta, per ritrovarla dopo una rotazione. */
    var mapCamera: MapCamera? = null

    /**
     * Si apre la mappa: gli aggiornamenti si fermano e i dati del tabellone si buttano, perché al
     * ritorno sarebbero vecchi. Il primo tabellone dopo la mappa fa da nuova base per gli annunci,
     * così le variazioni accumulate nel frattempo non si annunciano in blocco.
     */
    fun openMap() {
        // Già aperta: la schermata è stata solo ricomposta (rotazione), si tiene tutto.
        if (showMap) return
        showMap = true
        feed.clear()
        sources.values.forEach { it.invalidateList() }
    }

    /**
     * Si torna al tabellone, che riparte subito con un aggiornamento. Finestre e inquadratura
     * della mappa si dimenticano.
     */
    fun closeMap() {
        showMap = false
        mapBoards = emptyList()
        mapCamera = null
    }

    /**
     * Elenchi di tutti i fornitori, per la mappa: si caricano (dalla cache, se c'è) quelli non
     * ancora caricati o ancora senza posizioni. Uno alla volta, perché condividono le posizioni.
     */
    suspend fun loadMapStations() {
        availableSources
            .filter { source -> stations(source).none { it.position != null } }
            .forEach { loadStations(it) }
    }

    var source by mutableStateOf(initialSource)
        private set
    var station by mutableStateOf(initial)
        private set
    var mode by mutableStateOf(BoardMode.Departures)
    private var autoScrollState by mutableStateOf(true)
    private var announceState by mutableStateOf(true)
    private var ecoModeState by mutableStateOf(false)
    private var screenOnOnlyWhenChargingState by mutableStateOf(false)
    private var oledPaletteState by mutableStateOf(false)
    private var boardStyleState by mutableStateOf(BoardStyle.Led)
    private var flapSoundState by mutableStateOf(true)
    private var flapVolumeState by mutableIntStateOf(DEFAULT_FLAP_VOLUME)
    private var flapPagePauseState by mutableStateOf(DEFAULT_FLAP_PAGE_PAUSE)
    private var announceBlinkState by mutableStateOf(DEFAULT_ANNOUNCE_BLINK)
    private var announceVolumeState by mutableIntStateOf(DEFAULT_ANNOUNCE_VOLUME)
    private var backgroundState by mutableStateOf(true)
    private var backgroundVolumeState by mutableIntStateOf(DEFAULT_BACKGROUND_VOLUME)
    private var introState by mutableStateOf(true)
    private var dashboardState by mutableStateOf(false)
    private var watchTrainsState by mutableStateOf<List<WatchSelection>>(emptyList())
    private var sleepSettingsState by mutableStateOf(SleepSettings())

    init {
        backgroundSound?.volume = DEFAULT_BACKGROUND_VOLUME / 100f
    }

    /**
     * Se le impostazioni salvate sono già state ripristinate (o non c'è niente da ripristinare):
     * fino ad allora il tabellone non scarica nulla per la stazione iniziale.
     */
    var restored by mutableStateOf(settingsStore == null)
        private set

    /** Impostazioni cambiate prima del ripristino: vincono su quelle salvate. */
    private val changedBeforeRestore = mutableSetOf<Setting>()

    private enum class Setting {
        Selection, AutoScroll, Announce, Refresh, ListRefresh, EcoMode, ScreenOnOnlyWhenCharging, OledPalette,
        BoardStyle, FlapSound, FlapVolume, FlapPagePause, AnnounceBlink, AnnounceVolume,
        Background, BackgroundVolume, Intro, Dashboard, Watch, Sleep,
    }

    /** Intervalli di aggiornamento scelti, per fornitore; chi manca usa [DEFAULT_REFRESH]. */
    private var refreshIntervals by mutableStateOf<Map<StationSource, Duration>>(emptyMap())

    /** Ogni quanto si riscarica il tabellone di [source] (per FNM: i dettagli dei treni). */
    fun refreshInterval(source: StationSource = this.source): Duration =
        refreshIntervals[source] ?: DEFAULT_REFRESH

    /** Cambia l'intervallo dei dettagli, senza andare oltre [maxRefreshInterval]. */
    fun setRefreshInterval(source: StationSource, interval: Duration) {
        val max = maxRefreshInterval(source)
        refreshIntervals += source to if (max == null) interval else interval.coerceAtMost(max)
        changed(Setting.Refresh)
    }

    /** Intervallo predefinito dell'elenco treni, per i fornitori che lo riscaricano a parte. */
    private val defaultListRefresh: Map<StationSource, Duration> =
        sources.mapNotNull { (source, client) -> client.listRefresh?.let { source to it } }.toMap()

    /** Intervalli dell'elenco treni scelti, per fornitore; chi manca usa il suo predefinito. */
    private var listRefreshIntervals by mutableStateOf<Map<StationSource, Duration>>(emptyMap())

    /** Ogni quanto si riscarica l'elenco treni di [source]; null se non lo riscarica a parte. */
    fun listRefreshInterval(source: StationSource): Duration? =
        listRefreshIntervals[source] ?: defaultListRefresh[source]

    /** Cambia l'intervallo dell'elenco treni, senza scendere sotto [minListRefreshInterval]. */
    fun setListRefreshInterval(source: StationSource, interval: Duration) {
        val min = minListRefreshInterval(source) ?: return
        applyListRefresh(listRefreshIntervals + (source to interval.coerceAtLeast(min)))
        changed(Setting.ListRefresh)
    }

    /**
     * L'intervallo più lungo per i dettagli di [source]: non oltre l'elenco treni, che non deve
     * riscaricarsi più spesso dei dettagli (senza un elenco aggiornato non avrebbero treni nuovi
     * da chiedere). null se il fornitore non riscarica l'elenco a parte.
     */
    fun maxRefreshInterval(source: StationSource): Duration? {
        val list = listRefreshInterval(source) ?: return null
        return REFRESH_OPTIONS.lastOrNull { it <= list } ?: list
    }

    /** L'intervallo più breve per l'elenco treni di [source]: non sotto i dettagli; null se non c'è. */
    fun minListRefreshInterval(source: StationSource): Duration? {
        if (listRefreshInterval(source) == null) return null
        val details = refreshInterval(source)
        return LIST_REFRESH_OPTIONS.firstOrNull { it >= details } ?: details
    }

    /** Abbassa i dettagli di [source] se superano l'elenco treni; true se li ha cambiati. */
    private fun clampRefresh(source: StationSource): Boolean {
        val max = maxRefreshInterval(source) ?: return false
        if (refreshInterval(source) <= max) return false
        refreshIntervals += source to max
        return true
    }

    /** Tiene gli intervalli dei soli fornitori che li supportano e li passa ai fornitori. */
    private fun applyListRefresh(intervals: Map<StationSource, Duration>) {
        listRefreshIntervals = intervals.filterKeys { it in defaultListRefresh }
        listRefreshIntervals.forEach { (source, interval) ->
            sources.getValue(source).listRefresh = interval
        }
        // Il conto alla rovescia dell'elenco si sposta subito, senza aspettare il prossimo giro.
        feed.listRefreshChanged()
    }

    /** Cambia fornitore e stazione insieme. */
    fun select(source: StationSource, station: Station) {
        require(source in sources) { "Fornitore $source non disponibile" }
        this.source = source
        this.station = station
        changed(Setting.Selection)
    }

    /** Scorrimento automatico delle righe che non stanno nel tabellone. */
    var autoScroll: Boolean
        get() = autoScrollState
        set(value) {
            autoScrollState = value
            changed(Setting.AutoScroll)
        }

    /** Annunci sonori attivi; spegnendoli si interrompe anche quello in corso. */
    var announce: Boolean
        get() = announceState
        set(value) {
            announceState = value
            if (!value) announcer?.clear()
            changed(Setting.Announce)
        }

    /** Modalità risparmio: marquee e scorrimento a 5 scatti al secondo, ":" dell'orologio fissi. */
    var ecoMode: Boolean
        get() = ecoModeState
        set(value) {
            ecoModeState = value
            changed(Setting.EcoMode)
        }

    /** Schermo sempre acceso solo in carica, sulle piattaforme che sanno se lo sono. */
    var screenOnOnlyWhenCharging: Boolean
        get() = screenOnOnlyWhenChargingState
        set(value) {
            screenOnOnlyWhenChargingState = value
            changed(Setting.ScreenOnOnlyWhenCharging)
        }

    /** Fondo e moduli neri ([BoardColors.Oled]). */
    var oledPalette: Boolean
        get() = oledPaletteState
        set(value) {
            oledPaletteState = value
            changed(Setting.OledPalette)
        }

    /** Aspetto del tabellone: LED o palette. */
    var boardStyle: BoardStyle
        get() = boardStyleState
        set(value) {
            boardStyleState = value
            changed(Setting.BoardStyle)
        }

    /** Crepitio delle palette quando girano (solo con [boardStyle] a palette). */
    var flapSound: Boolean
        get() = flapSoundState
        set(value) {
            flapSoundState = value
            changed(Setting.FlapSound)
        }

    /**
     * Volume del crepitio delle palette, in percentuale; agganciato all'opzione più vicina di
     * [FLAP_VOLUME_OPTIONS].
     */
    var flapVolume: Int
        get() = flapVolumeState
        set(value) {
            applyFlapVolume(value)
            changed(Setting.FlapVolume)
        }

    private fun applyFlapVolume(percent: Int) {
        flapVolumeState = FLAP_VOLUME_OPTIONS.minBy { abs(it - percent) }
        flapClatter?.volume = flapVolumeState / 100f
    }

    /**
     * Volume degli annunci (jingle e voce), in percentuale; agganciato all'opzione più vicina di
     * [ANNOUNCE_VOLUME_OPTIONS]. Vale dall'annuncio seguente.
     */
    var announceVolume: Int
        get() = announceVolumeState
        set(value) {
            applyAnnounceVolume(value)
            changed(Setting.AnnounceVolume)
        }

    private fun applyAnnounceVolume(percent: Int) {
        announceVolumeState = ANNOUNCE_VOLUME_OPTIONS.minBy { abs(it - percent) }
        announcer?.volume = announceVolumeState / 100f
    }

    /** Sottofondo di stazione in loop, mentre il tabellone è visibile. */
    var background: Boolean
        get() = backgroundState
        set(value) {
            backgroundState = value
            changed(Setting.Background)
        }

    /**
     * Volume del sottofondo, in percentuale; agganciato all'opzione più vicina di
     * [BACKGROUND_VOLUME_OPTIONS]. Vale subito, anche a sottofondo in corso.
     */
    var backgroundVolume: Int
        get() = backgroundVolumeState
        set(value) {
            applyBackgroundVolume(value)
            changed(Setting.BackgroundVolume)
        }

    private fun applyBackgroundVolume(percent: Int) {
        backgroundVolumeState = BACKGROUND_VOLUME_OPTIONS.minBy { abs(it - percent) }
        backgroundSound?.volume = backgroundVolumeState / 100f
    }

    /** Se il tabellone ha un motore per il sottofondo. */
    val canPlayBackground get() = backgroundSound != null

    /** Intro "terminale circolazione" a ogni avvio dell'app. */
    var intro: Boolean
        get() = introState
        set(value) {
            introState = value
            changed(Setting.Intro)
        }

    /**
     * Il tabellone resta nel cruscotto dell'intro (intestazione, colonne laterali, fascia della
     * prossima partenza) invece di andare a tutto schermo; vale anche senza intro.
     */
    var dashboard: Boolean
        get() = dashboardState
        set(value) {
            dashboardState = value
            changed(Setting.Dashboard)
        }

    /**
     * Treni seguiti sullo smartwatch, in ordine di osservazione ([WatchPlan]); il watch ne mostra
     * uno alla volta. Ogni cambio arriva subito al watch.
     */
    var watchTrains: List<WatchSelection>
        get() = watchTrainsState
        private set(value) {
            watchTrainsState = value
            watchSync?.trainsChanged(value)
            changed(Setting.Watch)
            sleepControl?.configChanged(value, sleepSettingsState)
        }

    /** Impostazioni di Sleep Mode. Ogni cambio riprogramma la sveglia e arriva al watch. */
    var sleepSettings: SleepSettings
        get() = sleepSettingsState
        private set(value) {
            sleepSettingsState = value
            changed(Setting.Sleep)
            sleepControl?.configChanged(watchTrainsState, value)
        }

    /** Spegne Sleep Mode; la stazione finale resta per la prossima volta. */
    fun disableSleep() {
        sleepSettings = sleepSettings.copy(enabled = false)
    }

    /**
     * Prova ad accendere Sleep Mode: serve la stazione finale, e le posizioni delle stazioni, che
     * le scelte salvate prima delle posizioni non hanno e che si recuperano dagli elenchi.
     * Restituisce quello che lo impedisce, vuoto se si è accesa.
     */
    suspend fun enableSleep(): List<String> {
        locateSleepStations()
        val issues = SleepItinerary.issues(watchTrains, sleepSettings)
        if (issues.isEmpty()) sleepSettings = sleepSettings.copy(enabled = true)
        return issues
    }

    /** La stazione finale del viaggio. Il raggio già scelto resta. */
    fun setSleepFinal(source: StationSource, station: Station) {
        val radius = sleepSettings.finalStop?.radiusKm
        sleepSettings = sleepSettings.copy(finalStop = SleepStop(source, station, radius))
    }

    fun setSleepDefaultRadius(radiusKm: Int) {
        sleepSettings = sleepSettings.copy(defaultRadiusKm = SleepSettings.clampRadius(radiusKm))
    }

    fun setSleepLocationSource(source: SleepLocationSource) {
        sleepSettings = sleepSettings.copy(locationSource = source)
    }

    /**
     * Il raggio di una stazione del viaggio: della voce [trainKey], o della stazione finale se
     * null. Con [radiusKm] null si torna a quello predefinito.
     */
    fun setSleepRadius(trainKey: String?, radiusKm: Int?) {
        val radius = radiusKm?.let(SleepSettings::clampRadius)
        if (trainKey == null) {
            sleepSettings = sleepSettings.copy(
                finalStop = sleepSettings.finalStop?.copy(radiusKm = radius),
            )
        } else {
            watchTrains = watchTrains.map {
                if (it.key == trainKey) it.copy(wakeRadiusKm = radius) else it
            }
        }
    }

    /** Completa le posizioni mancanti di treni e stazione finale, dagli elenchi delle stazioni. */
    private suspend fun locateSleepStations() {
        val wanted = (watchTrains.map { it.source to it.station } +
                listOfNotNull(sleepSettings.finalStop?.let { it.source to it.station }))
            .filter { (_, station) -> station.position == null }
        wanted.map { (source, _) -> source }.distinct().forEach { source ->
            if (stations(source).isEmpty()) loadStations(source)
        }
        fun located(source: StationSource, station: Station): Station = station.position?.let { station }
            ?: stations(source).firstOrNull { it.id == station.id } ?: station
        val trains = watchTrains.map { it.copy(station = located(it.source, it.station)) }
        if (trains != watchTrains) watchTrains = trains
        sleepSettings.finalStop?.let { stop ->
            val station = located(stop.source, stop.station)
            if (station != stop.station) sleepSettings = sleepSettings.copy(finalStop = stop.copy(station = station))
        }
    }

    /**
     * Segue anche [train], al suo posto nell'ordine. Riscrivendo il numero di un treno già trovato
     * in tabellone non se ne perdono i dati.
     */
    fun followOnWatch(train: WatchSelection) {
        watchTrains = WatchPlan.added(watchTrains, train)
    }

    fun unfollowOnWatch(train: WatchSelection) {
        watchTrains = watchTrains.filterNot(train::sameTrain)
    }

    /** Treni in partenza da [station] tra cui scegliere quello per lo smartwatch. */
    suspend fun watchCandidates(source: StationSource, station: Station): List<WatchedTrain> =
        checkNotNull(watchSync) { "Smartwatch non disponibile" }.candidates(source, station)

    /**
     * Treni seguiti, scelti solo per numero, comparsi in tabellone ([seen]): se ne tengono
     * etichetta e orario, e vanno al loro posto nell'ordine, qui, nelle impostazioni salvate e
     * sul watch.
     */
    fun watchTrainsSeen(seen: List<WatchSelection>) {
        val completed = WatchPlan.withDetails(watchTrains, seen)
        if (completed != watchTrains) watchTrains = completed
    }

    private var introPlayingState by mutableStateOf(false)

    /**
     * L'intro è in corso: come con [muted], annunci, sottofondo e palette tacciono (e gli annunci
     * si scartano), così non si sovrappongono alla sua musica. Non si salva.
     */
    var introPlaying: Boolean
        get() = introPlayingState
        set(value) {
            introPlayingState = value
            if (value) announcer?.clear()
        }

    /** Il tabellone non deve suonare nulla: audio silenziato o intro in corso. */
    val soundsHeld: Boolean get() = muted || introPlaying

    private var mutedState by mutableStateOf(false)

    /**
     * Audio silenziato per il momento: annunci, sottofondo e palette tacciono senza che le loro
     * impostazioni cambino. Non si salva: alla riapertura dell'app il tabellone torna a suonare.
     * Silenziando si interrompe anche l'annuncio in corso; gli annunci che arrivano nel frattempo
     * si scartano e le righe lampeggiano subito, come con gli annunci sonori spenti.
     */
    var muted: Boolean
        get() = mutedState
        set(value) {
            mutedState = value
            if (value) announcer?.clear()
        }

    /** Se il tabellone ha almeno un suono da poter silenziare. */
    val canMute get() = canAnnounce || canPlayBackground || canFlapSound

    /**
     * Pausa su ogni pagina di un testo lungo nel tabellone a palette, contata dalla fine della
     * girata; agganciata all'opzione più vicina di [FLAP_PAGE_PAUSE_OPTIONS].
     */
    var flapPagePause: Duration
        get() = flapPagePauseState
        set(value) {
            flapPagePauseState = value.nearestOf(FLAP_PAGE_PAUSE_OPTIONS)
            changed(Setting.FlapPagePause)
        }

    /**
     * Quanto lampeggia (a LED) la riga del treno annunciato, da quando comincia il jingle (o
     * da quando si vede la variazione, con gli annunci sonori spenti);
     * agganciata all'opzione più vicina di [ANNOUNCE_BLINK_OPTIONS].
     */
    var announceBlink: Duration
        get() = announceBlinkState
        set(value) {
            announceBlinkState = value.nearestOf(ANNOUNCE_BLINK_OPTIONS)
            changed(Setting.AnnounceBlink)
        }

    /**
     * Mentre si diffonde un annuncio abbassa il crepitio delle palette
     * ([FlapClatter.DUCKED_VOLUME]) e, a poco a poco, il sottofondo: comincia a scendere quando
     * comincia il jingle e arriva a [BackgroundSound.DUCKED_VOLUME] quando il jingle finisce; a
     * fine annuncio risale in [BackgroundSound.RESTORE_DURATION]. Gira finché non viene cancellata.
     */
    suspend fun duckSoundsDuringAnnouncements(): Unit = coroutineScope {
        val announcer = announcer ?: return@coroutineScope
        val background = backgroundSound
        if (flapClatter == null && background == null) return@coroutineScope
        if (background != null) launch {
            announcer.started.collect {
                background.duck(announcer.jingleDuration() ?: BackgroundSound.QUICK_DUCK)
            }
        }
        try {
            announcer.speaking.collect { speaking ->
                flapClatter?.ducked = speaking
                if (!speaking) background?.restore()
            }
        } finally {
            flapClatter?.ducked = false
            background?.restore()
        }
    }

    /**
     * Fa lampeggiare per [announceBlink] la riga di ogni annuncio: quando comincia a sentirsi
     * (col jingle) o, se gli annunci sonori sono spenti, appena il tabellone mostra la
     * variazione. Gira finché non viene cancellata.
     */
    suspend fun blinkAnnouncedRows(): Unit = coroutineScope {
        announcer?.let { announcer ->
            launch { announcer.started.collect { feed.blink(listOf(it.train.number)) } }
        }
        feed.runBlinks()
    }

    /** Numeri dei treni annunciati la cui riga lampeggia in questo momento. */
    val blinkingTrains: Set<String> get() = feed.blinkingTrains

    /** Le righe del tabellone, con quelle dei treni annunciati che lampeggiano. */
    val boardDepartures: List<Departure> get() = feed.boardDepartures

    /** Se il tabellone ha un motore per il suono delle palette. */
    val canFlapSound get() = flapClatter != null

    /** Riporta le impostazioni a quelle salvate; dalla seconda volta non fa nulla. */
    suspend fun restoreSettings() {
        if (restored) return
        val saved = settingsStore?.load() ?: BoardSettings()
        val selection = saved.selection
        if (selection != null && selection.source in sources && Setting.Selection !in changedBeforeRestore) {
            source = selection.source
            station = selection.station
        }
        if (Setting.AutoScroll !in changedBeforeRestore) autoScrollState = saved.autoScroll
        if (Setting.Announce !in changedBeforeRestore) announceState = saved.announce
        if (Setting.EcoMode !in changedBeforeRestore) ecoModeState = saved.ecoMode
        if (Setting.ScreenOnOnlyWhenCharging !in changedBeforeRestore) {
            screenOnOnlyWhenChargingState = saved.screenOnOnlyWhenCharging
        }
        if (Setting.OledPalette !in changedBeforeRestore) oledPaletteState = saved.oledPalette
        if (Setting.BoardStyle !in changedBeforeRestore) boardStyleState = saved.boardStyle
        if (Setting.FlapSound !in changedBeforeRestore) flapSoundState = saved.flapSound
        if (Setting.FlapVolume !in changedBeforeRestore) applyFlapVolume(saved.flapVolume)
        if (Setting.FlapPagePause !in changedBeforeRestore) {
            flapPagePauseState = saved.flapPageSeconds.seconds.nearestOf(FLAP_PAGE_PAUSE_OPTIONS)
        }
        if (Setting.AnnounceVolume !in changedBeforeRestore) applyAnnounceVolume(saved.announceVolume)
        if (Setting.Background !in changedBeforeRestore) backgroundState = saved.background
        if (Setting.BackgroundVolume !in changedBeforeRestore) {
            applyBackgroundVolume(saved.backgroundVolume)
        }
        if (Setting.Intro !in changedBeforeRestore) introState = saved.intro
        if (Setting.Dashboard !in changedBeforeRestore) dashboardState = saved.dashboard
        if (Setting.Watch !in changedBeforeRestore) {
            watchTrainsState = saved.followedTrains.filter { it.source in sources }
        }
        // Il watch può aver perso i treni (app reinstallata): glieli si rimanda.
        watchSync?.trainsChanged(watchTrainsState)
        if (Setting.Sleep !in changedBeforeRestore) {
            sleepSettingsState = saved.sleep.takeIf { it.finalStop?.source?.let(sources::containsKey) != false }
                ?: saved.sleep.copy(enabled = false, finalStop = null)
        }
        sleepControl?.configChanged(watchTrainsState, sleepSettingsState)
        if (Setting.AnnounceBlink !in changedBeforeRestore) {
            announceBlinkState =
                saved.announceBlinkSeconds.seconds.nearestOf(ANNOUNCE_BLINK_OPTIONS)
        }
        // Per gli intervalli vince, fornitore per fornitore, quello scelto prima del ripristino.
        val refresh = saved.refreshSeconds.toIntervals(REFRESH_OPTIONS).filterKeys { it in sources }
        refreshIntervals =
            if (Setting.Refresh in changedBeforeRestore) refresh + refreshIntervals else refresh
        val listRefresh = saved.listRefreshSeconds.toIntervals(LIST_REFRESH_OPTIONS)
        applyListRefresh(
            if (Setting.ListRefresh in changedBeforeRestore) listRefresh + listRefreshIntervals else listRefresh
        )
        // Un file scritto a mano, o un cambio prima del ripristino, può avere i dettagli più
        // radi dell'elenco: si tiene l'elenco e si abbassano i dettagli.
        val clamped = defaultListRefresh.keys.map(::clampRefresh).any { it }
        restored = true
        if (changedBeforeRestore.isNotEmpty() || clamped) save()
    }

    private fun changed(setting: Setting) {
        if (restored) save() else changedBeforeRestore += setting
    }

    private fun save() {
        settingsStore?.save(
            BoardSettings(
                Selection(source, station),
                autoScroll,
                announce,
                refreshSeconds = refreshIntervals.inSeconds(),
                listRefreshSeconds = listRefreshIntervals.inSeconds(),
                ecoMode = ecoMode,
                screenOnOnlyWhenCharging = screenOnOnlyWhenCharging,
                oledPalette = oledPalette,
                boardStyle = boardStyle,
                flapSound = flapSound,
                flapVolume = flapVolume,
                flapPageSeconds = flapPagePause.inWholeSeconds.toInt(),
                announceBlinkSeconds = announceBlink.inWholeSeconds.toInt(),
                announceVolume = announceVolume,
                background = background,
                backgroundVolume = backgroundVolume,
                intro = intro,
                dashboard = dashboard,
                watchTrains = watchTrains,
                sleep = sleepSettings,
            )
        )
    }

    /** Se il tabellone ha un motore per gli annunci sonori. */
    val canAnnounce get() = announcer != null

    val departures: List<Departure> get() = feed.departures
    val notices: List<String> get() = feed.notices
    val updatedAt: LocalDateTime? get() = feed.updatedAt
    val loading: Boolean get() = feed.loading
    val error: String? get() = feed.error

    /** Si può chiedere un aggiornamento a mano: impostazioni ripristinate e nessun download in corso. */
    val canRefreshNow get() = restored && feed.canRefreshNow

    /** Aggiorna subito, elenco dei treni compreso: vedi [BoardFeed.requestRefresh]. */
    fun requestRefresh() {
        if (canRefreshNow) feed.requestRefresh()
    }

    suspend fun waitForRefresh(after: Duration) = feed.waitForRefresh(after)

    fun nextRefreshIn(interval: Duration): Duration = feed.nextRefreshIn(interval)

    /** Il tabellone non è più visibile: vedi [BoardFeed.pause]. */
    fun pause() = feed.pause()

    suspend fun refresh() = feed.refresh()

    suspend fun loadStations(source: StationSource = this.source) {
        stationErrors -= source
        val client = sources.getValue(source)
        try {
            val fetch = suspend { located(client.stations()) }
            // Un elenco salvato senza nessuna posizione (da prima delle posizioni, o con
            // ViaggiaTreno giù) si riscarica; intanto resta buono come ripiego.
            val complete =
                { list: List<Station> -> viaggiaTreno == null || list.any { it.position != null } }
            val list = stationCache?.stations(source, complete, fetch) ?: fetch()
            stationLists += source to list
            announcer?.places = PlaceNames(stationLists.values.flatten().map { it.name }.distinct())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            stationErrors += source to "Elenco stazioni non disponibile: ${e.message ?: e::class.simpleName}"
        }
    }

    /** Posizioni ViaggiaTreno, scaricate al più una volta per sessione e condivise tra i fornitori. */
    private var positions: StationPositions? = null

    /**
     * [stations] con la posizione di ognuna dove è nota. Senza ViaggiaTreno, o se non risponde,
     * l'elenco resta com'è: la mappa non deve togliere il tabellone.
     */
    private suspend fun located(stations: List<Station>): List<Station> {
        val client = viaggiaTreno ?: return stations
        val known = positions ?: try {
            client.stationPositions().also { positions = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.d(StationCache.TAG) { "Posizioni stazioni non disponibili: ${e.message}" }
            return stations
        }
        return known.locate(stations)
    }

    /**
     * Stazioni già nella cache, senza scaricare nulla: prima quelle del fornitore attuale, se non
     * ci sono quelle degli altri. Vuoto senza cache.
     */
    suspend fun cachedStations(): List<Station> {
        val cache = stationCache ?: return emptyList()
        return cache.cached(source).ifEmpty {
            availableSources.filter { it != source }.flatMap { cache.cached(it) }
        }
    }

    companion object {
        /** Finestre dei tabelloni aperte insieme sulla mappa. */
        const val MAX_MAP_BOARDS = 3

        /** Volume degli annunci se non se ne è scelto un altro, in percentuale. */
        const val DEFAULT_ANNOUNCE_VOLUME = 100

        /** Volumi degli annunci tra cui scegliere, in percentuale. */
        val ANNOUNCE_VOLUME_OPTIONS = (10..100 step 10).toList()

        /** Volume del sottofondo se non se ne è scelto un altro, in percentuale. */
        const val DEFAULT_BACKGROUND_VOLUME = 50

        /** Volumi del sottofondo tra cui scegliere, in percentuale. */
        val BACKGROUND_VOLUME_OPTIONS = (10..100 step 10).toList()

        /** Lampeggio della riga del treno annunciato se non se ne è scelto un altro. */
        val DEFAULT_ANNOUNCE_BLINK = 10.seconds

        /** Durate del lampeggio della riga del treno annunciato tra cui scegliere. */
        val ANNOUNCE_BLINK_OPTIONS = (10..30).map { it.seconds }

        /** Intervallo di aggiornamento se non se ne è scelto un altro. */
        val DEFAULT_REFRESH = 30.seconds

        /** Intervalli di aggiornamento tra cui scegliere. */
        val REFRESH_OPTIONS = listOf(
            15.seconds, 20.seconds, 30.seconds, 45.seconds,
            1.minutes, 90.seconds, 2.minutes, 3.minutes, 5.minutes,
        )

        /** Intervalli di riscaricamento dell'elenco treni tra cui scegliere. */
        val LIST_REFRESH_OPTIONS = listOf(1, 2, 3, 5, 10, 15, 30).map { it.minutes }

        /** Volume delle palette se non se ne è scelto un altro, in percentuale. */
        const val DEFAULT_FLAP_VOLUME = 100

        /** Volumi delle palette tra cui scegliere, in percentuale. */
        val FLAP_VOLUME_OPTIONS = (10..100 step 10).toList()

        /** Pausa sulle pagine dei testi lunghi se non se ne è scelta un'altra. */
        val DEFAULT_FLAP_PAGE_PAUSE = 5.seconds

        /** Pause sulle pagine dei testi lunghi tra cui scegliere. */
        val FLAP_PAGE_PAUSE_OPTIONS = listOf(2, 3, 4, 5, 6, 8, 10, 15, 20, 30).map { it.seconds }
    }
}

/** Secondi salvati agganciati all'opzione più vicina, anche se il file è stato scritto a mano. */
private fun Map<StationSource, Int>.toIntervals(options: List<Duration>): Map<StationSource, Duration> =
    mapValues { (_, seconds) -> seconds.seconds.nearestOf(options) }

private fun Duration.nearestOf(options: List<Duration>): Duration =
    options.minBy { (it - this).absoluteValue }

private fun Map<StationSource, Duration>.inSeconds(): Map<StationSource, Int> =
    mapValues { it.value.inWholeSeconds.toInt() }

/**
 * Tabellone live a tutto schermo; stazione, modalità e scorrimento si cambiano dalla rotella.
 *
 * Gli aggiornamenti si fermano mentre l'app non è visibile (sotto [Lifecycle.State.STARTED]) e
 * ripartono al ritorno. [charging] dice se il dispositivo è in carica; null se la piattaforma
 * non lo sa, e allora lo schermo resta sempre acceso.
 */
@Composable
fun LiveBoard(state: LiveBoardState, now: LocalDateTime, charging: Boolean? = null) {
    // Navigation 3 crea le NavEntry solo quando cambia il back stack: la lambda del tabellone
    // deve leggere ora e ricarica da uno State, o resterebbe ferma ai valori di quando si è aperta.
    val currentNow by rememberUpdatedState(now)
    val currentCharging by rememberUpdatedState(charging)
    LaunchedEffect(Unit) { state.restoreSettings() }
    LaunchedEffect(state) { state.duckSoundsDuringAnnouncements() }
    LaunchedEffect(state) { state.blinkAnnouncedRows() }
    // Dopo il ripristino, che altrimenti riporterebbe la selezione salvata prima.
    LaunchedEffect(state, state.restored) {
        if (state.restored) state.watchSync?.completed?.collect(state::watchTrainsSeen)
    }
    LaunchedEffect(state.source, state.restored) {
        if (state.restored && state.stations(state.source).isEmpty()) state.loadStations()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.background, state.soundsHeld, state.restored, lifecycle) {
        val sound = state.backgroundSound
        if (sound == null || !state.restored || !state.background || state.soundsHeld) return@LaunchedEffect
        // Come gli aggiornamenti, il sottofondo tace mentre l'app non è visibile; di notte tace comunque.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { sound.playOutsideQuietHours() }
    }
    // Con la mappa aperta il tabellone non si aggiorna; chiudendola riparte subito.
    AutoRefresh(
        state.feed,
        state.refreshInterval(),
        target = Triple(state.source, state.station.id, state.mode),
        enabled = state.restored && !state.showMap,
    )
    // Il tabellone è la radice e le pagine delle impostazioni gli si impilano sopra. Gli effetti
    // qui sopra restano attivi anche a impostazioni aperte: aggiornamenti e annunci continuano.
    val backStack = rememberNavBackStack(RouteSaving, BoardRoute)
    // La mappa è aperta finché sta nel back stack, che si salva: una rotazione la ricompone
    // senza chiuderla, e le sue finestre restano.
    val mapOpen = MapRoute in backStack
    LaunchedEffect(mapOpen) { if (mapOpen) state.openMap() else state.closeMap() }
    // Dalla cima del back stack, non da chi è composto: col gesto indietro il tabellone si vede
    // già sotto le impostazioni, e ruotarlo lì ricreerebbe l'Activity annullando il gesto. Le barre
    // poi sono una cosa sola per tutte le pagine, e passando dall'una all'altra non sfarfallano.
    val top = backStack.lastOrNull()
    if (top == BoardRoute) LandscapeLock()
    if (top is SettingsPage) SystemBarsShown()
    NavDisplay(
        backStack = backStack,
        // Mentre le pagine sfumano si vede cosa c'è sotto: lo sfondo del tema, non quello chiaro
        // della finestra.
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        onBack = { backStack.pop() },
        transitionSpec = { pageTransition(forward = true) },
        popTransitionSpec = { pageTransition(forward = false) },
        predictivePopTransitionSpec = { pageTransition(forward = false) },
        entryProvider = { route ->
            when (route) {
                BoardRoute -> NavEntry(route) {
                    BoardScreen(
                        state,
                        currentNow,
                        currentCharging,
                        onSettingsClick = { backStack.open(SettingsPage.Main) },
                        onMapClick = { backStack.open(MapRoute) },
                    )
                }

                MapRoute -> NavEntry(route) {
                    MapScreen(
                        state,
                        onBack = { backStack.pop() },
                        onOpenBoard = { board ->
                            state.showOnBoard(board)
                            backStack.pop()
                        },
                    )
                }

                is SettingsPage -> NavEntry(route) {
                    SettingsScreen(
                        state,
                        route,
                        knowsCharging = charging != null,
                        onOpen = { backStack.open(it) },
                        onBack = { backStack.pop() },
                    )
                }

                else -> error("Destinazione sconosciuta: $route")
            }
        },
    )
}

/** Il tabellone, radice della navigazione. */
@Serializable
data object BoardRoute : NavKey

/** La mappa delle stazioni a tutto schermo, sopra il tabellone. */
@Serializable
data object MapRoute : NavKey

/**
 * Per salvare il back stack (rotazione, processo chiuso dal sistema) fuori da Android vanno
 * registrate tutte le destinazioni.
 */
private val RouteSaving = SavedStateConfiguration {
    serializersModule = SerializersModule {
        polymorphic(NavKey::class) {
            subclass(BoardRoute::class, BoardRoute.serializer())
            subclass(MapRoute::class, MapRoute.serializer())
            subclass(SettingsPage.Main::class, SettingsPage.Main.serializer())
            subclass(SettingsPage.Audio::class, SettingsPage.Audio.serializer())
            subclass(SettingsPage.Appearance::class, SettingsPage.Appearance.serializer())
            subclass(SettingsPage.Watch::class, SettingsPage.Watch.serializer())
            subclass(SettingsPage.Refresh::class, SettingsPage.Refresh.serializer())
            subclass(SettingsPage.Sleep::class, SettingsPage.Sleep.serializer())
            subclass(SettingsPage.SleepRadius::class, SettingsPage.SleepRadius.serializer())
        }
    }
}

/** Apre [route], se non è già in cima (doppio tocco mentre la pagina entra). */
private fun NavBackStack<NavKey>.open(route: NavKey) {
    if (lastOrNull() != route) add(route)
}

/** Torna indietro, ma il tabellone resta: NavDisplay non accetta un back stack vuoto. */
private fun NavBackStack<NavKey>.pop() {
    if (size > 1) removeAt(lastIndex)
}

/**
 * Avanti la pagina nuova entra da destra e la vecchia scivola a sinistra, sfumando; indietro al
 * contrario. Lo spostamento è un quinto della larghezza, non tutto lo schermo.
 */
private fun pageTransition(forward: Boolean): ContentTransform {
    val direction = if (forward) 1 else -1
    return (slideInHorizontally(tween(PAGE_MILLIS)) { direction * it / PAGE_SLIDE } +
            fadeIn(tween(PAGE_MILLIS)))
        .togetherWith(
            slideOutHorizontally(tween(PAGE_MILLIS)) { -direction * it / PAGE_SLIDE } +
                    fadeOut(tween(PAGE_MILLIS / 2))
        )
}

private const val PAGE_MILLIS = 300
private const val PAGE_SLIDE = 5

/**
 * Aggiorna [feed] ogni [interval] mentre l'app è visibile (almeno [Lifecycle.State.STARTED]) ed
 * [enabled]; quando cambia [target] riparte subito con un aggiornamento. Cambiando intervallo, o
 * tornando in primo piano, si attende solo il resto dall'ultimo aggiornamento.
 */
@Composable
internal fun AutoRefresh(feed: BoardFeed, interval: Duration, target: Any, enabled: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(feed, target, enabled, interval, lifecycle) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                feed.waitForRefresh(feed.nextRefreshIn(interval))
                while (isActive) {
                    feed.refresh()
                    feed.waitForRefresh(interval)
                }
            } finally {
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) feed.pause()
            }
        }
    }
}

/** Il tabellone a tutto schermo; la rotella chiama [onSettingsClick], la cartina [onMapClick]. */
@Composable
private fun BoardScreen(
    state: LiveBoardState,
    now: LocalDateTime,
    charging: Boolean?,
    onSettingsClick: () -> Unit,
    onMapClick: () -> Unit,
) {
    val screenOn = !state.screenOnOnlyWhenCharging || charging != false
    val clatter = state.flapClatter.takeIf {
        state.boardStyle == BoardStyle.SplitFlap && state.flapSound && !state.soundsHeld
    }
    Box(
        Modifier.fillMaxSize().background(rememberBoardColors(state).frame).safeDrawingPadding()
            .then(if (screenOn) Modifier.keepScreenOn() else Modifier)
    ) {
        CompositionLocalProvider(LocalFlapClatter provides clatter) {
            LiveDepartureBoard(
                state,
                state.feed,
                state.mode,
                footer = boardFooter(now, state.notices, state.station.name),
                onSettingsClick = onSettingsClick,
                onMuteClick = if (state.canMute) ({ state.muted = !state.muted }) else null,
                onRefreshClick = state::requestRefresh,
                refreshEnabled = state.canRefreshNow,
                onMapClick = onMapClick.takeIf { StationMapSupported },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Colori del tabellone scelti nelle impostazioni. */
@Composable
private fun rememberBoardColors(state: LiveBoardState): BoardColors =
    remember(state.oledPalette) { if (state.oledPalette) BoardColors.Oled else BoardColors() }

/**
 * Il tabellone di [feed] in [mode], con l'aspetto scelto nelle impostazioni di [state]: lo stesso
 * a tutto schermo e nelle schede della mappa, che ne spengono dei pezzi. Con [rows] mostra al più
 * quelle righe, ferme (con [fitHeight] rimpicciolite fino a entrare in altezza); senza [footer] non ha orologio né avvisi; i bottoni null non compaiono.
 */
@Composable
internal fun LiveDepartureBoard(
    state: LiveBoardState,
    feed: BoardFeed,
    mode: BoardMode,
    modifier: Modifier = Modifier,
    rows: Int? = null,
    fitHeight: Boolean = false,
    footer: BoardFooter? = null,
    onSettingsClick: (() -> Unit)? = null,
    onMuteClick: (() -> Unit)? = null,
    onRefreshClick: () -> Unit = feed::requestRefresh,
    refreshEnabled: Boolean = feed.canRefreshNow,
    onMapClick: (() -> Unit)? = null,
) {
    DepartureBoard(
        departures = feed.boardDepartures.let { if (rows != null) it.take(rows) else it },
        footer = footer,
        labels = if (mode == BoardMode.Arrivals) BoardLabels.Arrivals else BoardLabels(),
        layout = BoardLayout(
            rows = rows,
            fitHeight = fitHeight,
            autoScroll = state.autoScroll,
            logoCols = RfiMapper.LOGO_COLS,
            logoDensity = RfiMapper.LOGO_DENSITY,
            ledStepMillis = if (state.ecoMode) ECO_LED_STEP_MILLIS else 100,
            marqueeColsPerSecond = if (state.ecoMode) ECO_MARQUEE_COLS_PER_SECOND else 10f,
            blinkingColon = !state.ecoMode,
            flapPageMillis = state.flapPagePause.inWholeMilliseconds *
                    if (state.ecoMode) ECO_FLAP_PAGE_FACTOR else 1,
        ),
        colors = rememberBoardColors(state),
        style = state.boardStyle,
        status = statusLabel(
            feed,
            secondsLeft = secondsToRefresh(feed.nextRefreshAt),
            listSecondsLeft = secondsToRefresh(feed.nextListRefreshAt),
        ),
        onSettingsClick = onSettingsClick,
        onMuteClick = onMuteClick,
        muted = state.muted,
        onRefreshClick = onRefreshClick,
        refreshEnabled = refreshEnabled,
        onMapClick = onMapClick,
        modifier = modifier,
    )
}

/** Modalità risparmio: 5 scatti al secondo invece di 10, una colonna di marquee per scatto. */
private const val ECO_LED_STEP_MILLIS = 200L
private const val ECO_MARQUEE_COLS_PER_SECOND = 5f

/** Modalità risparmio, tabellone a palette: le pagine dei testi lunghi girano la metà delle volte. */
private const val ECO_FLAP_PAGE_FACTOR = 2

/**
 * Scritta accanto alla rotella: ora dell'ultimo aggiornamento, o perché manca, e quanto manca
 * al prossimo ([secondsLeft]). Per i fornitori che riscaricano l'elenco treni più di rado
 * ([listSecondsLeft]) mostra i due conti alla rovescia: dettagli ed elenco.
 */
internal fun statusLabel(
    feed: BoardFeed,
    secondsLeft: Long?,
    listSecondsLeft: Long?
): String? {
    val updated = feed.updatedAt?.format(TimeWithSeconds)
    val last = when {
        feed.error != null && updated != null -> "Aggiornamento non riuscito · dati delle $updated"
        feed.error != null -> "Aggiornamento non riuscito"
        updated != null -> "Aggiornato alle $updated"
        feed.loading -> return "Aggiornamento…"
        else -> return null
    }
    val list = listSecondsLeft?.let { " · elenco tra ${countdown(it)}" }.orEmpty()
    val next = when {
        feed.loading -> "aggiornamento…"
        secondsLeft == null -> return last + list
        feed.error != null -> "nuovo tentativo tra ${countdown(secondsLeft)}"
        listSecondsLeft != null -> "dettagli tra ${countdown(secondsLeft)}"
        else -> "prossimo tra ${countdown(secondsLeft)}"
    }
    return "$last · $next$list"
}

/** "45 s", "4:05". */
private fun countdown(seconds: Long): String =
    if (seconds < 60) "$seconds s" else "${seconds / 60}:${
        (seconds % 60).toString().padStart(2, '0')
    }"

/** Secondi interi (per eccesso) che mancano a [target], aggiornati allo scatto di ogni secondo. */
@Composable
private fun secondsToRefresh(target: TimeSource.Monotonic.ValueTimeMark?): Long? {
    val seconds by produceState<Long?>(null, target) {
        // produceState tiene il valore tra un target e l'altro: senza target va azzerato, o
        // resterebbe il conto alla rovescia di prima (es. l'elenco FNM tornando a RFI).
        if (target == null) {
            value = null
            return@produceState
        }
        while (true) {
            val left = -target.elapsedNow()
            val s = ceil(left.toDouble(DurationUnit.SECONDS)).toLong().coerceAtLeast(0)
            value = s
            if (s == 0L) break
            delay(left - (s - 1).seconds)
        }
    }
    return seconds
}

/**
 * Ora locale al minuto (il tabellone mostra solo HH:MM), per desktop e web, dove il sistema non
 * avvisa dei cambi d'ora: la si rilegge ogni secondo, così segue anche le correzioni dell'orologio
 * e il risveglio dallo stop. Lo stato cambia, e il tabellone si ridisegna, solo al cambio di minuto.
 * Si ferma mentre l'app non è visibile. Su Android l'ora la dà il sistema (rememberSystemTime).
 */
@Composable
fun rememberNow(): LocalDateTime {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(localNow().truncatedToMinute(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = localNow().truncatedToMinute()
                delay(1.seconds)
            }
        }
    }
    return now
}

internal fun localNow(): LocalDateTime =
    Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())

private fun LocalDateTime.truncatedToMinute() = LocalDateTime(date, LocalTime(hour, minute))

private val TimeWithSeconds = LocalDateTime.Format {
    hour(); char(':'); minute(); char(':'); second()
}

private val ClockFormat = LocalDateTime.Format { hour(); char(':'); minute() }

/** Abbreviazioni italiane a 3 lettere, come `EEE`/`MMM` di `Locale.ITALIAN`. */
private val DayNames = DayOfWeekNames("lun", "mar", "mer", "gio", "ven", "sab", "dom")
private val MonthAbbreviations = MonthNames(
    "gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic",
)

/**
 * Fascia inferiore con orologio e data locali: gli avvisi scorrono nella prima riga, la seconda
 * mostra la stazione del tabellone.
 */
fun boardFooter(now: LocalDateTime, notices: List<String>, station: String): BoardFooter =
    BoardFooter(
        clock = now.format(ClockFormat),
        date = listOf(
            DayNames.names[now.dayOfWeek.ordinal],
            now.day.toString(),
            MonthAbbreviations.names[now.month.ordinal],
        ),
        messages = listOf(notices.joinToString("   "), station),
    )
