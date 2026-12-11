package com.rjw.audioprofile.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.rjw.audioprofile.R
import com.rjw.audioprofile.core.ProfileManager
import com.rjw.audioprofile.core.StatusText
import com.rjw.audioprofile.data.ProfileStore
import com.rjw.audioprofile.ui.MainActivity

/**
 * Foreground service that watches Wi-Fi and tells [ProfileManager] when the phone joins or
 * leaves a known network. Runs only while automatic switching is turned on.
 *
 * It registers a [ConnectivityManager.NetworkCallback] for Wi-Fi networks, keeps a note of which are up,
 * and reports a settled state to [ProfileManager.onWifiState] after a short delay. The delay hides the
 * brief flapping seen when roaming between access points. While running it shows an ongoing
 * notification (see [buildNotification]), which Android requires of a foreground service.
 * Network names need location permission; see [WifiNames].
 */
class WifiMonitorService : Service() {

    /** Main-thread handler used for both the network callback and the debounce timer. */
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var connectivity: ConnectivityManager
    private lateinit var store: ProfileStore

    /** The registered Wi-Fi callback, kept so [onDestroy] can unregister it. Null when not registered. */
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Wi-Fi networks currently up, with their names when Android reveals them. */
    private val wifiNetworks = mutableMapOf<Network, String?>()

    /** The last (connected, name) pair sent to [ProfileManager], used to skip duplicate reports. */
    private var lastReported: Pair<Boolean, String?>? = null

    /** Delayed task that reports the settled Wi-Fi state; see [schedule]. */
    private val evaluateRunnable = Runnable { evaluate(force = false) }

    /**
     * Re-evaluates immediately when the user edits the network settings, or when the stored
     * automation state is reset to -1 (for example at boot), so the new rules apply without
     * waiting for a Wi-Fi change.
     */
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == ProfileStore.KEY_ONLY_SELECTED || key == ProfileStore.KEY_KNOWN_NETWORKS ||
            key == ProfileStore.KEY_LAST_STATE && store.lastAutomationState == -1
        ) {
            handler.post { evaluate(force = true) }
        }
    }

    /** Not a bound service. */
    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Goes foreground, then starts listening for Wi-Fi changes and for setting changes.
     * Stops itself at once if Android refuses foreground status.
     */
    override fun onCreate() {
        super.onCreate()
        store = ProfileStore.get(this)
        connectivity = getSystemService(ConnectivityManager::class.java)
        if (!goForeground()) {
            stopSelf()
            return
        }
        isRunning = true
        store.addListener(settingsListener)
        registerWifiCallback()
    }

    /** Re-asserts foreground status on each start and stops if automatic switching has been turned off. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must reach startForeground() even when about to stop, or Android treats it as a crash.
        if (!goForeground() || !store.autoEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    /** Cancels pending work, unregisters the network callback and removes the notification. */
    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        store.removeListener(settingsListener)
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    /**
     * Returns false if Android refuses foreground status, e.g. when it restarts this sticky
     * service while the app is in the background. The app restarts monitoring next time it opens.
     */
    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(this),
            // From Android 14 a foreground service must declare a type; it matches the manifest's specialUse.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else 0,
        )
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException is an IllegalStateException.
        Log.w(TAG, "Could not start in the foreground", e)
        false
    }

    /**
     * Registers a callback for Wi-Fi networks only. From Android 12 the location-info flag is needed
     * for the callback's capabilities to carry the SSID (and then only with location permission).
     */
    private fun registerWifiCallback() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            WifiCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO)
        } else {
            WifiCallback()
        }
        connectivity.registerNetworkCallback(request, cb, handler)
        callback = cb
        // If no Wi-Fi network exists, no callback arrives, so evaluate "disconnected" after a moment.
        schedule(INITIAL_DELAY_MS)
    }

    /** Debounces: replaces any pending evaluation with one run after [delayMs]. */
    private fun schedule(delayMs: Long) {
        handler.removeCallbacks(evaluateRunnable)
        handler.postDelayed(evaluateRunnable, delayMs)
    }

    /**
     * Works out whether Wi-Fi is up and under what name, and passes it to [ProfileManager.onWifiState].
     * Unless [force] is true, an unchanged state is not reported again. The name is null when no
     * network is up or when Android hides it (no location permission).
     */
    private fun evaluate(force: Boolean) {
        val connected = wifiNetworks.isNotEmpty()
        val ssid = wifiNetworks.values.firstOrNull { it != null }
        val report = connected to ssid
        if (!force && report == lastReported) return
        lastReported = report
        Log.i(TAG, "Wi-Fi state: connected=$connected ssid=$ssid")
        ProfileManager.onWifiState(this, connected, ssid)
    }

    /**
     * Tracks Wi-Fi networks in [wifiNetworks] and schedules an evaluation on every change.
     * The flags constructor exists only on Android 12 and later, hence the two constructors.
     */
    private inner class WifiCallback : ConnectivityManager.NetworkCallback {
        constructor() : super()

        @RequiresApi(Build.VERSION_CODES.S)
        constructor(flags: Int) : super(flags)

        /** A Wi-Fi network came up; its name arrives later through [onCapabilitiesChanged]. */
        override fun onAvailable(network: Network) {
            if (network !in wifiNetworks) wifiNetworks[network] = null
            schedule(SETTLE_DELAY_MS)
        }

        /** Records the network's current name (null if hidden). Can fire repeatedly for one network. */
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            wifiNetworks[network] = WifiNames.fromCapabilities(this@WifiMonitorService, caps)
            schedule(SETTLE_DELAY_MS)
        }

        /** A Wi-Fi network went away; a full disconnect is only reported after a longer delay. */
        override fun onLost(network: Network) {
            wifiNetworks.remove(network)
            // Roaming between access points briefly drops Wi-Fi; wait before calling it a disconnect.
            schedule(if (wifiNetworks.isEmpty()) LOST_DELAY_MS else SETTLE_DELAY_MS)
        }
    }

    companion object {
        private const val TAG = "WifiMonitorService"

        /** Notification channel for the ongoing notification; the channel itself is created in AudioProfileApp. */
        const val CHANNEL_ID = "monitor"
        private const val NOTIFICATION_ID = 1

        /** Wait after a network change before reporting, so related callbacks arrive together. */
        private const val SETTLE_DELAY_MS = 1_000L

        /** Wait after the last Wi-Fi network is lost, to ride out roaming between access points. */
        private const val LOST_DELAY_MS = 5_000L

        /** Wait after start-up before assuming there is no Wi-Fi at all (no callback fires when there is none). */
        private const val INITIAL_DELAY_MS = 1_500L

        /** True while the service is alive; read by the UI and by [refreshNotification]. */
        @Volatile
        var isRunning = false
            private set

        /**
         * Starts the service as a foreground service. Android may refuse when the app is in the background
         * and has no exemption (such as having just received BOOT_COMPLETED); the refusal is logged, not thrown,
         * and the app tries again the next time it is opened.
         */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, WifiMonitorService::class.java))
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException (Android 12+) is an IllegalStateException.
                Log.w(TAG, "Not allowed to start monitoring now", e)
            }
        }

        /** Stops the service, which removes its notification and unregisters the network callback. */
        fun stop(context: Context) {
            context.stopService(Intent(context, WifiMonitorService::class.java))
        }

        /** Redraws the ongoing notification, if the service is running. */
        fun refreshNotification(context: Context) {
            if (!isRunning) return
            context.getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(context))
        }

        /**
         * Builds the silent, ongoing notification showing the current profile and either the hold
         * status or the Wi-Fi status. Tapping it opens the app. Its single button is "Release hold"
         * while a hold is active, otherwise "Next profile".
         */
        private fun buildNotification(context: Context): Notification {
            val store = ProfileStore.get(context)
            val profile = store.currentProfile
            val held = StatusText.hold(context, store)

            val openApp = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            // The held text, if any, replaces the Wi-Fi status line.
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(profile.icon.drawable)
                .setContentTitle(context.getString(R.string.notification_title, profile.name))
                .setContentText(held ?: StatusText.wifi(context, store))
                .setContentIntent(openApp)
                .setOngoing(true)
                .setSilent(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                // Android 12 delays foreground notifications by default; show this one straight away.
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

            if (held != null) {
                builder.addAction(
                    R.drawable.ic_lock_open, context.getString(R.string.action_release_hold),
                    ProfileActionReceiver.pendingIntent(context, ProfileActionReceiver.ACTION_RELEASE_HOLD),
                )
            } else {
                builder.addAction(
                    R.drawable.ic_skip_next, context.getString(R.string.action_next_profile),
                    ProfileActionReceiver.pendingIntent(context, ProfileActionReceiver.ACTION_NEXT),
                )
            }
            return builder.build()
        }
    }
}
