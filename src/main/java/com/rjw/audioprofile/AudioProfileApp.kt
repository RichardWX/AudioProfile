package com.rjw.audioprofile

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.google.android.material.color.DynamicColors
import com.rjw.audioprofile.core.ProfileManager
import com.rjw.audioprofile.data.ProfileStore
import com.rjw.audioprofile.service.WifiMonitorService

/**
 * Application class, created once per process before any activity, service, tile or receiver.
 *
 * Sets up Material You colours, creates the notification channel for the Wi-Fi monitor service and
 * makes sure a hold that ended while the process was not running is cleared.
 */
class AudioProfileApp : Application() {

    /** Applies dynamic colours, creates the monitor notification channel and restores hold state. */
    override fun onCreate() {
        super.onCreate()
        // Material You: use the wallpaper-based palette where the device supports it.
        DynamicColors.applyToActivitiesIfAvailable(this)

        // The channel must exist before the foreground service posts its notification (Android 8+). Creating it
        // again with the same id is harmless and keeps any settings the user has changed.
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                WifiMonitorService.CHANNEL_ID,
                getString(R.string.channel_monitor),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.channel_monitor_description)
                setShowBadge(false)
            },
        )

        // A hold may have ended while the app was not running.
        // Creates the store first, which writes the default profiles on first run.
        ProfileStore.get(this)
        ProfileManager.restoreHold(this)
    }
}
