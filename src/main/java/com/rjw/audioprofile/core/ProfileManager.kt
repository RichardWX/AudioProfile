package com.rjw.audioprofile.core

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.rjw.audioprofile.data.Profile
import com.rjw.audioprofile.data.ProfileStore
import com.rjw.audioprofile.service.ProfileActionReceiver
import com.rjw.audioprofile.service.WifiMonitorService
import com.rjw.audioprofile.tile.ProfileTileService

/**
 * The single place where the current profile changes. Every caller (the screen, the tile,
 * the notification, the Wi-Fi service and the hold alarm) goes through here so that holds
 * are respected and every surface is refreshed.
 */
object ProfileManager {

    /** Log tag. */
    private const val TAG = "ProfileManager"

    /**
     * Why a profile is being applied. [USER] and [WIFI] are new choices and replace any pending
     * profile; [HOLD_ENDED] and [REAPPLY] only (re)apply volumes. [USER] is the screen, tile or notification,
     * [WIFI] is automation (deferred during a hold), [HOLD_ENDED] applies the profile Wi-Fi wanted during the hold,
     * and [REAPPLY] re-applies the current profile, for example after it was edited.
     */
    enum class Trigger { USER, WIFI, HOLD_ENDED, REAPPLY }

    /**
     * Makes [profileId] current and applies its volumes.
     *
     * A [Trigger.WIFI] change during a hold is not applied; it is remembered and applied when
     * the hold ends. A user change is always applied (the screen asks to release a hold first).
     *
     * Applying a profile changes system volumes, saves the current profile and the streams Android
     * blocked, and refreshes the tile and notification.
     *
     * @return true if the profile was applied, false if it was deferred because of a hold.
     */
    fun activate(context: Context, profileId: Int, trigger: Trigger): Boolean {
        val store = ProfileStore.get(context)
        if(trigger == Trigger.WIFI && store.isHeld) {
            Log.i(TAG, "Hold active: deferring profile $profileId")
            store.pendingProfileId = profileId
            refreshSurfaces(context)
            return false
        }
        val profile = store.profile(profileId)
        val blocked = VolumeController(context).apply(profile)
        store.currentProfileId = profile.id
        store.blockedStreams = blocked.map { it.key }.toSet()
        // A new choice supersedes whatever was waiting. Re-applying or ending a hold must not clear it.
        if(trigger == Trigger.USER || trigger == Trigger.WIFI) store.pendingProfileId = Profile.NONE
        Log.i(TAG, "Activated '${profile.name}' (${trigger.name})")
        refreshSurfaces(context)
        return true
    }

    /**
     * Moves to the next profile in the list, wrapping from the last to the first (used by the tile and
     * notification). Does nothing and returns false during a hold.
     */
    fun activateNext(context: Context): Boolean {
        val store = ProfileStore.get(context)
        if(store.isHeld) return false
        // Ids run 1..COUNT, so the modulo wraps COUNT back to 1.
        val next = store.currentProfileId % Profile.COUNT + 1
        return activate(context, next, Trigger.USER)
    }

    /** Re-applies the current profile's volumes, e.g. after it has been edited. */
    fun reapplyCurrent(context: Context) {
        val store = ProfileStore.get(context)
        activate(context, store.currentProfileId, Trigger.REAPPLY)
    }

    // ---- Hold -----------------------------------------------------------------------------

    /**
     * Keeps the current profile until [untilMillis] (wall-clock ms); automatic changes wait until then.
     * Saves the end time, schedules the hold alarm and refreshes the tile and notification.
     */
    fun hold(context: Context, untilMillis: Long) {
        val store = ProfileStore.get(context)
        store.holdUntil = untilMillis
        scheduleHoldAlarm(context, untilMillis)
        refreshSurfaces(context)
    }

    /**
     * Ends the hold. With [applyPending], a profile that Wi-Fi automation asked for during the
     * hold is applied now so the volumes catch up with where the phone is. Clears the stored hold,
     * any pending profile and the alarm. Called when the hold ends or when the user cancels it.
     */
    fun releaseHold(context: Context, applyPending: Boolean) {
        val store = ProfileStore.get(context)
        val pending = store.pendingProfileId
        store.holdUntil = 0L
        store.pendingProfileId = Profile.NONE
        cancelHoldAlarm(context)
        if(applyPending && pending != Profile.NONE && pending != store.currentProfileId) {
            activate(context, pending, Trigger.HOLD_ENDED)
        } else {
            refreshSurfaces(context)
        }
    }

    /**
     * Called by the hold alarm, on boot and when the screen opens, to end a hold whose time has passed.
     * If the time has not quite arrived the alarm is set again.
     */
    fun onHoldTimeReached(context: Context) {
        val store = ProfileStore.get(context)
        val until = store.holdUntil
        when {
            // No hold stored: nothing to do.
            until == 0L -> Unit
            // Alarms can fire slightly early; a hold that has under a second left counts as ended.
            until - System.currentTimeMillis() <= 1_000L -> releaseHold(context, applyPending = true)
            // Fired too early: set the alarm again for the remaining time.
            else -> scheduleHoldAlarm(context, until)
        }
    }

    /** Re-arms the hold alarm after a reboot or app update, or ends an expired hold. */
    fun restoreHold(context: Context) {
        val store = ProfileStore.get(context)
        // Alarms are cleared by a reboot or an update, but the end time is still stored.
        if(store.holdUntil == 0L) return
        if(store.isHeld) scheduleHoldAlarm(context, store.holdUntil) else onHoldTimeReached(context)
    }

    /**
     * Broadcast to [ProfileActionReceiver] when the hold alarm fires. A fixed request code and
     * [PendingIntent.FLAG_UPDATE_CURRENT] mean the same alarm is replaced or cancelled, never duplicated.
     */
    private fun holdAlarmIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, 1,
            Intent(context, ProfileActionReceiver::class.java).setAction(ProfileActionReceiver.ACTION_HOLD_ENDED),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Sets the single hold alarm for [atMillis] (wall-clock): exact if permitted, otherwise inexact. */
    private fun scheduleHoldAlarm(context: Context, atMillis: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val pi = holdAlarmIntent(context)
        // canScheduleExactAlarms() exists from API 31; earlier versions need no permission.
        val exactAllowed = android.os.Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        if(exactAllowed) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        } else {
            // Without exact-alarm access Android may deliver this a few minutes late. Holds are checked
            // against the clock, so a Wi-Fi change after the end time still applies on time, but a profile
            // deferred during the hold is only applied when this alarm arrives (or the main screen opens).
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        }
    }

    /** Cancels the hold alarm. Safe to call if none is scheduled. */
    private fun cancelHoldAlarm(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(holdAlarmIntent(context))
    }

    // ---- Wi-Fi automation -----------------------------------------------------------------

    /**
     * Called by the monitoring service whenever Wi-Fi settles. Acts only on a transition
     * between "on a known network" and "not on a known network".
     *
     * Always stores the live status for display. If automation is on, a change of state applies the
     * connect or disconnect profile via [Trigger.WIFI], which a hold defers. Repeated reports of the
     * same state do nothing, so a manual choice is not overridden every time Wi-Fi flaps.
     *
     * @param ssid network name, or null if not connected or not readable (no location permission).
     */
    fun onWifiState(context: Context, connected: Boolean, ssid: String?) {
        val store = ProfileStore.get(context)
        store.wifiConnected = connected
        store.wifiSsid = ssid
        // Status is stored above even with automation off, so the screen still shows the network.
        if(!store.autoEnabled) return

        // With "only selected networks" off, any Wi-Fi connection counts as known.
        val onKnown = connected && (!store.onlySelectedNetworks ||
                (ssid != null && ssid in store.knownNetworks))
        // Matches [ProfileStore.lastAutomationState]: 1 = on a known network, 0 = not.
        val state = if(onKnown) 1 else 0
        if(store.lastAutomationState == state) {
            refreshSurfaces(context)
            return
        }
        store.lastAutomationState = state

        val target = if(onKnown) store.connectProfileId else store.disconnectProfileId
        Log.i(TAG, "Wi-Fi ${if(onKnown) "connected to known network" else "left known network"} ($ssid) -> $target")
        if(target == Profile.NONE) {
            refreshSurfaces(context)
            return
        }
        // Applied even if already current, so the volumes match the profile again.
        activate(context, target, Trigger.WIFI)
    }

    /** Asks the tile and the service notification to redraw from the stored state. */
    fun refreshSurfaces(context: Context) {
        ProfileTileService.requestUpdate(context)
        WifiMonitorService.refreshNotification(context)
    }
}
