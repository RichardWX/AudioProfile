package com.rjw.audioprofile.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.rjw.audioprofile.R
import org.json.JSONArray
import org.json.JSONObject

/**
 * All persistent app state, kept in one SharedPreferences file.
 *
 * Screens observe changes through [addListener]; every write goes through SharedPreferences,
 * so the activity, tile and service always see the same state.
 */
class ProfileStore private constructor(context: Context) {

    /** Application context, so the singleton never holds an activity. */
    private val appContext = context.applicationContext
    /** Backing SharedPreferences file ([PREFS_NAME]). */
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // First run: save the default profiles so later reads always find a stored list.
        if (!prefs.contains(KEY_PROFILES)) {
            writeProfiles(defaultProfiles())
        }
    }

    // ---- Profiles -------------------------------------------------------------------------

    /** The four profiles in id order. Read from storage on each call. */
    val profiles: List<Profile>
        get() = readProfiles()

    /** The profile with [id], or the first profile if the id is unknown. */
    fun profile(id: Int): Profile =
        profiles.firstOrNull { it.id == id } ?: profiles.first()

    /** Replaces the stored profile with the same id. Does not apply its volumes (see ProfileManager.reapplyCurrent). */
    fun saveProfile(profile: Profile) {
        writeProfiles(profiles.map { if (it.id == profile.id) profile else it })
    }

    /** Id (1 to [Profile.COUNT]) of the profile last applied. Defaults to 1 and is always kept in range. */
    var currentProfileId: Int
        get() = prefs.getInt(KEY_CURRENT, 1).coerceIn(Profile.IDS)
        set(value) = prefs.edit { putInt(KEY_CURRENT, value) }

    /** The profile for [currentProfileId]. */
    val currentProfile: Profile
        get() = profile(currentProfileId)

    // ---- Hold -----------------------------------------------------------------------------

    /** Wall-clock time (ms) until which the current profile is held; 0 when not held. */
    var holdUntil: Long
        get() = prefs.getLong(KEY_HOLD_UNTIL, 0L)
        set(value) = prefs.edit { putLong(KEY_HOLD_UNTIL, value) }

    /** True while a hold is set and its end time is still in the future. */
    val isHeld: Boolean
        get() = holdUntil > System.currentTimeMillis()

    /** A profile an automatic rule wanted while the hold was active; applied when the hold ends. */
    var pendingProfileId: Int
        get() = prefs.getInt(KEY_PENDING, Profile.NONE)
        set(value) = prefs.edit { putInt(KEY_PENDING, value) }

    // ---- Wi-Fi automation -----------------------------------------------------------------

    /** Whether Wi-Fi automation is switched on. Off by default. */
    var autoEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_AUTO_ENABLED, value) }

    /** Profile to apply on connecting to a known network, or [Profile.NONE]. */
    var connectProfileId: Int
        get() = prefs.getInt(KEY_CONNECT_PROFILE, 2)
        set(value) = prefs.edit { putInt(KEY_CONNECT_PROFILE, value) }

    /** Profile to apply on leaving a known network, or [Profile.NONE]. */
    var disconnectProfileId: Int
        get() = prefs.getInt(KEY_DISCONNECT_PROFILE, 1)
        set(value) = prefs.edit { putInt(KEY_DISCONNECT_PROFILE, value) }

    /** When true only [knownNetworks] count; otherwise any Wi-Fi network does. */
    var onlySelectedNetworks: Boolean
        get() = prefs.getBoolean(KEY_ONLY_SELECTED, false)
        set(value) = prefs.edit { putBoolean(KEY_ONLY_SELECTED, value) }

    /** Names (SSIDs) of the known networks, sorted ignoring case. Used only if [onlySelectedNetworks] is true. */
    var knownNetworks: Set<String>
        get() = prefs.getStringSet(KEY_KNOWN_NETWORKS, emptySet())!!.toSortedSet(String.CASE_INSENSITIVE_ORDER)
        set(value) = prefs.edit { putStringSet(KEY_KNOWN_NETWORKS, HashSet(value)) }

    /** Last state the automation acted on: 1 = on a known network, 0 = not, -1 = not yet known. */
    var lastAutomationState: Int
        get() = prefs.getInt(KEY_LAST_STATE, -1)
        set(value) = prefs.edit { putInt(KEY_LAST_STATE, value) }

    // Live Wi-Fi status, published by the monitoring service for display.
    /** True if the phone is on Wi-Fi, whether or not the network is a known one. */
    var wifiConnected: Boolean
        get() = prefs.getBoolean(KEY_WIFI_CONNECTED, false)
        set(value) = prefs.edit { putBoolean(KEY_WIFI_CONNECTED, value) }

    /** Name of the connected network, or null if not connected or the name could not be read. */
    var wifiSsid: String?
        get() = prefs.getString(KEY_WIFI_SSID, null)
        set(value) = prefs.edit { putString(KEY_WIFI_SSID, value) }

    // ---- Quick Settings tile --------------------------------------------------------------

    /**
     * Whether the tile is in the Quick Settings panel, as last reported by the tile service.
     * Android offers no way to ask, so this is only as fresh as the last add, remove or showing of the tile.
     */
    var tileAdded: Boolean
        get() = prefs.getBoolean(KEY_TILE_ADDED, false)
        set(value) = prefs.edit { putBoolean(KEY_TILE_ADDED, value) }

    // ---- Problems to show the user --------------------------------------------------------

    /** Streams that could not be changed last time a profile was applied (usually Do Not Disturb). */
    var blockedStreams: Set<String>
        get() = prefs.getStringSet(KEY_BLOCKED_STREAMS, emptySet())!!
        set(value) = prefs.edit { putStringSet(KEY_BLOCKED_STREAMS, HashSet(value)) }

    // ---- Observation ----------------------------------------------------------------------

    /** Calls [listener] when any stored value changes. Keep a reference: SharedPreferences holds it weakly. */
    fun addListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    /** Unregisters a listener added with [addListener]. */
    fun removeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    // ---- Serialization --------------------------------------------------------------------

    /** Reads the profiles from JSON. Unreadable or missing entries fall back to the defaults. */
    private fun readProfiles(): List<Profile> {
        val stored = runCatching {
            val array = JSONArray(prefs.getString(KEY_PROFILES, "[]"))
            (0 until array.length()).map { parseProfile(array.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        // Always return exactly four profiles, in id order, filling any gap with a default.
        val defaults = defaultProfiles()
        return Profile.IDS.map { id -> stored.firstOrNull { it.id == id } ?: defaults[id - 1] }
    }

    /** Writes [list] as a JSON array under [KEY_PROFILES]. */
    private fun writeProfiles(list: List<Profile>) {
        val array = JSONArray()
        list.forEach { array.put(toJson(it)) }
        prefs.edit { putString(KEY_PROFILES, array.toString()) }
    }

    /** Serialises one profile. Volumes are saved by stream key, so reordering [AudioStream] is safe. */
    private fun toJson(p: Profile) = JSONObject().apply {
        put("id", p.id)
        put("name", p.name)
        put("icon", p.icon.key)
        put("volumes", JSONObject().apply { p.volumes.forEach { (s, v) -> put(s.key, v) } })
        put("vibrate", p.vibrateWhenSilent)
    }

    /**
     * Reads one profile from JSON, capping levels at 100 and defaulting a missing name, icon or vibrate flag.
     * A negative level ([Profile.UNCHANGED]) leaves that stream out, so it is not changed.
     */
    private fun parseProfile(o: JSONObject): Profile {
        val vols = o.optJSONObject("volumes") ?: JSONObject()
        val volumes = buildMap {
            // Keys for streams the app no longer controls (e.g. the old "call") are dropped here.
            vols.keys().forEach { key ->
                val stream = AudioStream.fromKey(key) ?: return@forEach
                val level = vols.getInt(key)
                // Not clamped up to 0: that would turn "unchanged" into "muted".
                if (level >= 0) put(stream, level.coerceAtMost(100))
            }
        }
        return Profile(
            id = o.getInt("id"),
            name = o.optString("name").ifBlank { appContext.getString(R.string.profile_fallback_name, o.getInt("id")) },
            icon = ProfileIcon.fromKey(o.optString("icon")),
            volumes = volumes,
            vibrateWhenSilent = o.optBoolean("vibrate", true),
        )
    }

    /** The factory profiles: silent, vibrate, quiet and loud. See the rows below for their levels. */
    private fun defaultProfiles(): List<Profile> {
        /**
         * Builds a volume map from levels in percent. A level of -1 ([Profile.UNCHANGED]) leaves the stream
         * out, so applying the profile does not change it.
         */
        fun v(ring: Int, notif: Int, media: Int, alarm: Int, system: Int) = mapOf(
            AudioStream.RING to ring, AudioStream.NOTIFICATION to notif, AudioStream.MEDIA to media,
            AudioStream.ALARM to alarm, AudioStream.SYSTEM to system,
        ).filterValues { it >= 0 }
        return listOf(
            Profile(1, appContext.getString(R.string.default_profile_1), ProfileIcon.SILENT, v(0, 0, -1, 70, 0), vibrateWhenSilent = false),
            Profile(2, appContext.getString(R.string.default_profile_2), ProfileIcon.VIBRATE, v(0, 0, -1, 70, 0), vibrateWhenSilent = true),
            Profile(3, appContext.getString(R.string.default_profile_3), ProfileIcon.QUIET, v(20, 20, -1, 70, 0)),
            Profile(4, appContext.getString(R.string.default_profile_4), ProfileIcon.LOUD, v(100, 100, -1, 70, 0)),
        )
    }

    companion object {
        /** Name of the SharedPreferences file. */
        private const val PREFS_NAME = "audio_profiles"
        /** JSON array of the four profiles. */
        const val KEY_PROFILES = "profiles"
        /** Int: id of the current profile. */
        const val KEY_CURRENT = "current_profile"
        /** Long: hold end time in wall-clock ms; 0 means no hold. */
        const val KEY_HOLD_UNTIL = "hold_until"
        /** Int: profile id waiting for the hold to end; [Profile.NONE] (-1) means none. */
        const val KEY_PENDING = "pending_profile"
        /** Boolean: Wi-Fi automation on or off. */
        const val KEY_AUTO_ENABLED = "auto_enabled"
        /** Int: profile id to apply on joining a known network; [Profile.NONE] (-1) means do nothing. */
        const val KEY_CONNECT_PROFILE = "connect_profile"
        /** Int: profile id to apply on leaving a known network; [Profile.NONE] (-1) means do nothing. */
        const val KEY_DISCONNECT_PROFILE = "disconnect_profile"
        /** Boolean: only the networks in the known list count. */
        const val KEY_ONLY_SELECTED = "only_selected_networks"
        /** String set: names of the known networks. */
        const val KEY_KNOWN_NETWORKS = "known_networks"
        /** Int: last automation state; 1 on a known network, 0 not, -1 not yet known. */
        const val KEY_LAST_STATE = "last_automation_state"
        /** Boolean: live Wi-Fi connection state. */
        const val KEY_WIFI_CONNECTED = "wifi_connected"
        /** String: live network name, absent if unknown. */
        const val KEY_WIFI_SSID = "wifi_ssid"
        /** String set: [AudioStream.key] values that could not be changed on the last apply. */
        const val KEY_BLOCKED_STREAMS = "blocked_streams"
        /** Boolean: whether the Quick Settings tile is added. */
        const val KEY_TILE_ADDED = "tile_added"

        @Volatile
        /** The shared store; created on first use. */
        private var instance: ProfileStore? = null

        /** Returns the process-wide store, creating it on first call. Thread safe. */
        fun get(context: Context): ProfileStore =
            instance ?: synchronized(this) {
                instance ?: ProfileStore(context).also { instance = it }
            }
    }
}
