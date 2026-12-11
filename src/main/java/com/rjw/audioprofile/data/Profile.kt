package com.rjw.audioprofile.data

import android.media.AudioManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.rjw.audioprofile.R

/**
 * The audio streams a profile can control, in the order they are shown in the editor and on the
 * profile cards. [key] is the stable storage key, so reordering does not affect saved profiles.
 */
enum class AudioStream(
    val key: String,
    val streamType: Int,
    @StringRes val label: Int,
    @StringRes val shortLabel: Int,
    @DrawableRes val icon: Int,
) {
    /** Ringtone and incoming call volume. A level of 0 also selects vibrate or silent ringer mode. */
    RING("ring", AudioManager.STREAM_RING, R.string.stream_ring, R.string.stream_ring_short, R.drawable.ic_stream_ring),
    /** Notification sounds. */
    NOTIFICATION("notification", AudioManager.STREAM_NOTIFICATION, R.string.stream_notification, R.string.stream_notification_short, R.drawable.ic_stream_notification),
    /** Music, video and other media (the system music stream). */
    MEDIA("media", AudioManager.STREAM_MUSIC, R.string.stream_media, R.string.stream_media_short, R.drawable.ic_stream_media),
    /** Alarm clock sounds. */
    ALARM("alarm", AudioManager.STREAM_ALARM, R.string.stream_alarm, R.string.stream_alarm_short, R.drawable.ic_stream_alarm),
    /** System sounds such as touch and keyboard feedback. */
    SYSTEM("system", AudioManager.STREAM_SYSTEM, R.string.stream_system, R.string.stream_system_short, R.drawable.ic_stream_system);

    companion object {
        /** The stream stored under [key], or null if the key is unknown (for example a removed stream). */
        fun fromKey(key: String): AudioStream? = entries.firstOrNull { it.key == key }
    }
}

/** Icons a user can pick for a profile. Shown in the app, the notification and the Quick Settings tile. */
enum class ProfileIcon(val key: String, @DrawableRes val drawable: Int, @StringRes val label: Int) {
    /** Default icon, also used when a stored key is unrecognised. */
    LOUD("volume_up", R.drawable.ic_profile_loud, R.string.icon_loud),
    QUIET("volume_down", R.drawable.ic_profile_quiet, R.string.icon_quiet),
    SILENT("silent", R.drawable.ic_profile_silent, R.string.icon_silent),
    VIBRATE("vibrate", R.drawable.ic_profile_vibrate, R.string.icon_vibrate),
    HOME("home", R.drawable.ic_profile_home, R.string.icon_home),
    WORK("work", R.drawable.ic_profile_work, R.string.icon_work),
    CAR("car", R.drawable.ic_profile_car, R.string.icon_car),
    MUSIC("music", R.drawable.ic_profile_music, R.string.icon_music),
    HEADPHONES("headphones", R.drawable.ic_profile_headphones, R.string.icon_headphones),
    MEETING("meeting", R.drawable.ic_profile_meeting, R.string.icon_meeting),
    BEDTIME("bedtime", R.drawable.ic_profile_bedtime, R.string.icon_bedtime),
    NOTIFICATIONS("notifications", R.drawable.ic_profile_notifications, R.string.icon_notifications);

    companion object {
        /** The icon stored under [key], or [LOUD] if the key is missing or unknown. */
        fun fromKey(key: String?): ProfileIcon = entries.firstOrNull { it.key == key } ?: LOUD
    }
}

/**
 * One of the four user profiles. [id] runs from 1 to [COUNT] and never changes; it is the number stored to
 * record which profile is current, pending or chosen for Wi-Fi automation. [name] and [icon] are user-editable.
 *
 * [volumes] holds a level from 0 to 100 (percent of the stream's maximum) for each stream the profile
 * changes. A stream missing from the map is left as it is when the profile is applied.
 *
 * When the ringtone level works out at 0, [vibrateWhenSilent] chooses vibrate (true) or
 * silent (false) ringer mode.
 */
data class Profile(
    val id: Int,
    val name: String,
    val icon: ProfileIcon,
    val volumes: Map<AudioStream, Int>,
    val vibrateWhenSilent: Boolean = true,
) {
    companion object {
        /** Number of profiles. Fixed at four. */
        const val COUNT = 4
        /** Stands for "no profile" in places that hold a profile id, such as no pending profile or no Wi-Fi action. */
        const val NONE = -1
        /**
         * A level meaning "leave this stream as it is". Accepted where levels are written by hand (the default
         * profiles) and in stored JSON; it never appears in [volumes], where the stream is simply left out.
         */
        const val UNCHANGED = -1
        /** All valid profile ids, 1 to [COUNT]. */
        val IDS = 1..COUNT
    }
}
