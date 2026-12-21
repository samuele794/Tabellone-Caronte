package com.takaotech.departureboard.sleep

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.net.toUri

/** Il passo successivo per ottenere i permessi di Sleep Mode. */
sealed interface SleepPermissionStep {
    /** Permessi da chiedere con il dialogo di sistema. */
    data class Ask(val permissions: List<String>) : SleepPermissionStep

    /** Una pagina delle impostazioni di sistema, perché questo permesso non ha un dialogo. */
    data class OpenSettings(val intent: Intent) : SleepPermissionStep
}

object SleepPermissionsReader {

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasLocation(context: Context) =
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
                granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun hasBackgroundLocation(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    private fun hasNotifications(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                granted(context, Manifest.permission.POST_NOTIFICATIONS)

    fun canScheduleExact(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun canFullScreen(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    fun current(context: Context) = SleepPermissions(
        location = hasLocation(context),
        backgroundLocation = hasBackgroundLocation(context),
        notifications = hasNotifications(context),
        exactAlarms = canScheduleExact(context),
        fullScreen = canFullScreen(context),
    )

    /**
     * Il prossimo permesso da ottenere; null se ci sono tutti. Uno per volta: la posizione in
     * background il sistema la concede solo dopo quella normale, e con una richiesta a parte.
     */
    fun nextStep(context: Context): SleepPermissionStep? {
        val first = buildList {
            if (!hasLocation(context)) {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            if (!hasNotifications(context)) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val packageUri = "package:${context.packageName}".toUri()
        return when {
            first.isNotEmpty() -> SleepPermissionStep.Ask(first)
            !hasBackgroundLocation(context) ->
                SleepPermissionStep.Ask(listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))

            !canScheduleExact(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                SleepPermissionStep.OpenSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri))

            !canFullScreen(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                SleepPermissionStep.OpenSettings(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri))

            else -> null
        }
    }
}
