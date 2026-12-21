package com.takaotech.departureboard.sleep

import com.takaotech.departureboard.watch.WatchSelection
import kotlinx.coroutines.flow.StateFlow

/** I permessi di cui Sleep Mode ha bisogno. */
data class SleepPermissions(
    val location: Boolean = false,
    /** "Consenti sempre": senza, la sessione si avvia solo toccando una notifica. */
    val backgroundLocation: Boolean = false,
    val notifications: Boolean = false,
    /** Senza, la sessione può partire con qualche minuto di ritardo. */
    val exactAlarms: Boolean = false,
    /** Senza, la sveglia è una notifica in evidenza invece di una schermata intera. */
    val fullScreen: Boolean = false,
) {
    /** Senza questi la sveglia non può proprio funzionare. */
    val essential: Boolean get() = location && notifications
}

/**
 * Sleep Mode, dove la piattaforma la ha (Android): senza, le impostazioni non mostrano la sezione.
 */
interface SleepControl {
    val permissions: StateFlow<SleepPermissions>

    /** Viaggio o impostazioni sono cambiati: si riprogramma la sveglia e si avvisa il watch. */
    fun configChanged(trains: List<WatchSelection>, settings: SleepSettings)

    /** Chiede il prossimo permesso che manca, spiegandolo dove il sistema lo prevede. */
    fun requestPermissions()

    /** Rilegge i permessi: l'utente può averli cambiati dalle impostazioni di sistema. */
    fun refreshPermissions()
}
