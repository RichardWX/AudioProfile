package com.rjw.audioprofile.core

import android.content.Context
import android.text.format.DateFormat
import com.rjw.audioprofile.R
import com.rjw.audioprofile.data.Profile
import com.rjw.audioprofile.data.ProfileStore
import java.util.Date

/** Status sentences shared by the screen, the tile and the notification. */
object StatusText {

    /** Formats [millis] as a time of day using the user's 12 or 24 hour setting. */
    fun time(context: Context, millis: Long): String =
        DateFormat.getTimeFormat(context).format(Date(millis))

    /** "Held until 15:30" (plus the profile to follow, if Wi-Fi asked for one), or null if not held. */
    fun hold(context: Context, store: ProfileStore): String? {
        if (!store.isHeld) return null
        val until = time(context, store.holdUntil)
        val pending = store.pendingProfileId
        return if (pending != Profile.NONE && pending != store.currentProfileId) {
            context.getString(R.string.status_held_then, until, store.profile(pending).name)
        } else {
            context.getString(R.string.status_held, until)
        }
    }

    /**
     * One-line Wi-Fi status for display: automation off, disconnected, connected, or connected to a named
     * network (flagged as not selected when only selected networks count and this one is not among them).
     */
    fun wifi(context: Context, store: ProfileStore): String {
        if (!store.autoEnabled) return context.getString(R.string.status_auto_off)
        if (!store.wifiConnected) return context.getString(R.string.status_wifi_disconnected)
        // The name is unknown when it cannot be read (for example without location permission).
        val ssid = store.wifiSsid ?: return context.getString(R.string.status_wifi_connected)
        return if (store.onlySelectedNetworks && ssid !in store.knownNetworks) {
            context.getString(R.string.status_wifi_connected_other, ssid)
        } else {
            context.getString(R.string.status_wifi_connected_to, ssid)
        }
    }
}
