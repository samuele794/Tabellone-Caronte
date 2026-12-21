package com.takaotech.departureboard.sleep

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.takaotech.departureboard.debuglog.DebugLog
import com.takaotech.departureboard.rfi.LatLng

/**
 * Le posizioni, a [update] con l'intervallo e la precisione che servono adesso.
 *
 * Con il Fused Location Provider, che su un watch senza GPS le prende dal telefono; dove non ci sono
 * i Google Play Services (app installata a mano su telefoni senza), con il LocationManager di sistema.
 * Sono le posizioni a risvegliare il dispositivo: non servono attese tenute attive a mano.
 */
@SuppressLint("MissingPermission") // Il servizio parte solo con i permessi; l'errore si intercetta.
class SleepLocationReader(context: Context, private val onFix: (SleepFix) -> Unit) {

    private val context = context.applicationContext
    private val usePlayServices = GoogleApiAvailabilityLight.getInstance()
        .isGooglePlayServicesAvailable(this.context) == ConnectionResult.SUCCESS
    private val fused = LocationServices.getFusedLocationProviderClient(this.context)
    private val manager = this.context.getSystemService(LocationManager::class.java)

    private var current: Pair<Long, Boolean>? = null

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let(::deliver)
        }
    }

    private val platformListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = deliver(location)

        @Deprecated("Serve solo prima di Android 10, che lo chiama e senza implementazione si chiude")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = Unit
    }

    private fun deliver(location: Location) {
        val accuracy = if (location.hasAccuracy()) location.accuracy / 1000.0 else null
        onFix(SleepFix(LatLng(location.latitude, location.longitude), accuracy, System.currentTimeMillis()))
    }

    /** Chiede le posizioni ogni [intervalMillis]; se è già così non tocca nulla. */
    fun update(intervalMillis: Long, highAccuracy: Boolean) {
        val wanted = intervalMillis to highAccuracy
        if (current == wanted) return
        stop()
        current = wanted
        try {
            if (usePlayServices) {
                val priority =
                    if (highAccuracy) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY
                val request = LocationRequest.Builder(priority, intervalMillis)
                    .setMinUpdateIntervalMillis(intervalMillis / 2)
                    .setMaxUpdateDelayMillis(0)
                    .build()
                fused.requestLocationUpdates(request, fusedCallback, Looper.getMainLooper())
            } else {
                val providers = buildList {
                    if (manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
                    if (highAccuracy && manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
                }
                providers.forEach {
                    manager.requestLocationUpdates(it, intervalMillis, 0f, platformListener, Looper.getMainLooper())
                }
            }
        } catch (e: SecurityException) {
            DebugLog.d(SleepStore.TAG) { "Posizione non concessa (${e.message})" }
            current = null
        }
    }

    fun stop() {
        if (current == null) return
        current = null
        if (usePlayServices) {
            fused.removeLocationUpdates(fusedCallback)
        } else {
            manager.removeUpdates(platformListener)
        }
    }
}
