package com.rjw.audioprofile.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Reading Wi-Fi network names (SSIDs), which Android only reveals to apps with location access.
 *
 * Without the permission Android returns "<unknown ssid>" or nothing, so the name looks hidden.
 * That is why the app asks for location: matching "only selected networks" needs the name.
 * Background location is also wanted because [WifiMonitorService] reads names while the app is not open.
 */
object WifiNames {

    /** The placeholder Android returns in place of a name it is hiding. */
    private const val UNKNOWN_SSID = "<unknown ssid>"

    /** True if precise location is granted, which is what lets Android reveal the SSID while the app is in use. */
    fun hasForegroundLocation(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** True if "allow all the time" location is granted, needed to read the SSID from the background service. */
    fun hasBackgroundLocation(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Turns a raw SSID ("\"Home\"", "<unknown ssid>") into a display name, or null if hidden. */
    fun clean(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == UNKNOWN_SSID) return null
        return raw.removeSurrounding("\"").takeIf { it.isNotBlank() }
    }

    /** The SSID carried by [caps], falling back to WifiManager on Android 10–11. */
    fun fromCapabilities(context: Context, caps: NetworkCapabilities?): String? {
        // Before Android 12 the capabilities carry no WifiInfo, so only the legacy lookup works.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val info = caps?.transportInfo as? WifiInfo
            clean(info?.ssid)?.let { return it }
        }
        return legacySsid(context)
    }

    /** Reads the SSID from the deprecated WifiManager.connectionInfo, the only source before Android 12. */
    @Suppress("DEPRECATION")
    private fun legacySsid(context: Context): String? =
        clean(context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid)

    /**
     * Looks up the network the phone is connected to now and calls [onResult] on the main thread
     * with its name, or null if not on Wi-Fi or the name is not available.
     *
     * On Android 12 and later this registers a short-lived network callback, which it removes after the
     * first result or after two seconds, whichever comes first.
     */
    fun fetchCurrent(context: Context, onResult: (String?) -> Unit) {
        val appContext = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            main.post { onResult(legacySsid(appContext)) }
            return
        }
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        // Guards against the result and the timeout both firing.
        var done = false
        lateinit var callback: ConnectivityManager.NetworkCallback
        fun finish(result: String?) {
            if (done) return
            done = true
            runCatching { cm.unregisterNetworkCallback(callback) }
            onResult(result)
        }
        // The flag asks Android to include location-dependent data (the SSID) in the capabilities.
        callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val ssid = fromCapabilities(appContext, caps)
                main.post { finish(ssid) }
            }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        cm.registerNetworkCallback(request, callback, main)
        main.postDelayed({ finish(null) }, 2_000L)
    }
}
