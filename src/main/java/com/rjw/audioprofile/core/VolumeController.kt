package com.rjw.audioprofile.core

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.rjw.audioprofile.data.AudioStream
import com.rjw.audioprofile.data.Profile
import kotlin.math.roundToInt

/** Converts between profile levels (0–100 %) and device volume steps, and applies them. */
class VolumeController(context: Context) {

    /** System audio service used for all reads and writes. */
    private val audio = context.getSystemService(AudioManager::class.java)

    /** Highest volume step the device allows for [stream]. */
    fun maxSteps(stream: AudioStream): Int = audio.getStreamMaxVolume(stream.streamType)

    /** Lowest volume step for [stream]. Usually 0, but some streams (such as alarm) may have a higher floor. */
    fun minSteps(stream: AudioStream): Int = audio.getStreamMinVolume(stream.streamType)

    /** The stream's current volume step. */
    fun currentSteps(stream: AudioStream): Int = audio.getStreamVolume(stream.streamType)

    /** True if the phone is in silent (not vibrate) ringer mode. */
    fun isSilentMode(): Boolean = audio.ringerMode == AudioManager.RINGER_MODE_SILENT

    /**
     * Converts a profile level (0-100 %) to a device step, rounded to the nearest step and kept within the
     * stream's minimum and maximum.
     */
    fun percentToSteps(stream: AudioStream, percent: Int): Int {
        val max = maxSteps(stream)
        return (percent * max / 100f).roundToInt().coerceIn(minSteps(stream), max)
    }

    /** Converts a device step to a level (0-100 %), rounded to the nearest whole percent. */
    fun stepsToPercent(stream: AudioStream, steps: Int): Int {
        // Guards against dividing by zero if a device reports a maximum of 0.
        val max = maxSteps(stream).coerceAtLeast(1)
        return (steps * 100f / max).roundToInt().coerceIn(0, 100)
    }

    /**
     * Sets every stream the profile controls. Returns the streams Android refused to change:
     * ring and notification volume cannot be changed while Do Not Disturb is on unless the app
     * has Do Not Disturb access. Changes the live system volumes and ringer mode; nothing is stored here.
     */
    fun apply(profile: Profile): Set<AudioStream> {
        val blocked = mutableSetOf<AudioStream>()
        // Worked out first because it decides both the order and the ringer mode.
        val ringSteps = profile.volumes[AudioStream.RING]?.let { percentToSteps(AudioStream.RING, it) }
        val others = AudioStream.entries.filter { it != AudioStream.RING }
        // Turning the ringer on goes first, so that leaving vibrate/silent does not undo the other
        // levels. Turning it off goes last, so that no later change switches the ringer back on.
        val order = if (ringSteps == 0) others + AudioStream.RING else listOf(AudioStream.RING) + others

        for (stream in order) {
            val percent = profile.volumes[stream] ?: continue
            try {
                if (stream == AudioStream.RING) {
                    applyRing(ringSteps!!, profile.vibrateWhenSilent)
                } else {
                    // Flags 0: no volume UI or sound is shown when the profile is applied.
                    audio.setStreamVolume(stream.streamType, percentToSteps(stream, percent), 0)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Not allowed to change ${stream.key} volume", e)
                blocked += stream
            }
        }
        return blocked
    }

    /**
     * Applies the ring level. Ringtone at 0 means vibrate or silent ringer mode; above 0 it means normal
     * ringer mode. Throws [SecurityException] if Do Not Disturb blocks the change.
     */
    private fun applyRing(steps: Int, vibrateWhenSilent: Boolean) {
        if (steps == 0) {
            audio.setStreamVolume(AudioManager.STREAM_RING, 0, 0)
            // Silent mode needs Do Not Disturb access on many devices; a refusal is reported as blocked.
            audio.ringerMode = if (vibrateWhenSilent) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_SILENT
        } else {
            if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
            audio.setStreamVolume(AudioManager.STREAM_RING, steps, 0)
        }
    }

    /** Log tag. */
    private companion object {
        const val TAG = "VolumeController"
    }
}
