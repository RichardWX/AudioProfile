package com.rjw.audioprofile.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rjw.audioprofile.core.ProfileManager
import com.rjw.audioprofile.data.ProfileStore

/**
 * Restarts monitoring and re-arms any profile hold after a reboot or app update.
 *
 * Declared in the manifest for BOOT_COMPLETED, the manufacturer quick-boot broadcasts and MY_PACKAGE_REPLACED.
 * Alarms and running services do not survive either event, so both the hold alarm and [WifiMonitorService]
 * need starting again. These broadcasts are among the few that let an app start a foreground service from
 * the background. Android only delivers them if the app has been opened at least once since it was installed
 * or force-stopped, and battery restrictions on some phones can block them; see the battery banner in
 * MainActivity.
 */
class BootReceiver : BroadcastReceiver() {
    /** Re-arms or ends the hold, then restarts the Wi-Fi monitor if automatic switching is on. */
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, ACTION_QUICKBOOT_POWERON, ACTION_HTC_QUICKBOOT_POWERON,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                ProfileManager.restoreHold(context)
                val store = ProfileStore.get(context)
                if (store.autoEnabled) {
                    // Re-check Wi-Fi from scratch rather than trusting the state from before the reboot.
                    store.lastAutomationState = -1
                    // Android may refuse a foreground start from the background; start() logs it rather than crashing.
                    WifiMonitorService.start(context)
                }
            }
        }
    }

    private companion object {
        /** Sent instead of BOOT_COMPLETED by some phones after a fast restart. */
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"

        /** HTC's version of [ACTION_QUICKBOOT_POWERON]. */
        const val ACTION_HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON"
    }
}

/**
 * Handles the notification buttons and the end-of-hold alarm.
 *
 * Not exported, so only this app's own [PendingIntent]s (see [pendingIntent]) can reach it.
 */
class ProfileActionReceiver : BroadcastReceiver() {
    /** Routes each action to [ProfileManager]; these may switch profile or end a hold. */
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_NEXT -> ProfileManager.activateNext(context)
            ACTION_RELEASE_HOLD -> ProfileManager.releaseHold(context, applyPending = true)
            ACTION_HOLD_ENDED -> ProfileManager.onHoldTimeReached(context)
        }
    }

    companion object {
        /** Notification button: switch to the next profile. */
        const val ACTION_NEXT = "com.rjw.audioprofile.action.NEXT_PROFILE"

        /** Notification button: end the current hold and apply any profile Wi-Fi asked for meanwhile. */
        const val ACTION_RELEASE_HOLD = "com.rjw.audioprofile.action.RELEASE_HOLD"

        /** Sent by the hold alarm when the hold time arrives. */
        const val ACTION_HOLD_ENDED = "com.rjw.audioprofile.action.HOLD_ENDED"

        /**
         * Builds a broadcast [PendingIntent] that delivers [action] to [ProfileActionReceiver].
         * The request code comes from the action so each action gets its own distinct intent.
         */
        fun pendingIntent(context: Context, action: String): PendingIntent =
            PendingIntent.getBroadcast(
                context, action.hashCode(),
                Intent(context, ProfileActionReceiver::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
