package com.rjw.audioprofile.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.GridLayout
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.rjw.audioprofile.R
import com.rjw.audioprofile.core.ProfileManager
import com.rjw.audioprofile.core.VolumeController
import com.rjw.audioprofile.data.AudioStream
import com.rjw.audioprofile.data.Profile
import com.rjw.audioprofile.data.ProfileIcon
import com.rjw.audioprofile.data.ProfileStore
import com.rjw.audioprofile.databinding.ActivityProfileEditBinding
import com.rjw.audioprofile.databinding.ItemVibrateRowBinding
import com.rjw.audioprofile.databinding.ItemVolumeRowBinding

/** Edits one profile's name, icon and volume levels. */
class ProfileEditActivity : AppCompatActivity() {

    /** View binding for activity_profile_edit.xml. */
    private lateinit var binding: ActivityProfileEditBinding
    /** Profile storage; the edited profile is written here by [save]. */
    private lateinit var store: ProfileStore
    /** Reads the device's volume steps and converts between steps and percentages. */
    private lateinit var volumes: VolumeController
    /** The profile as stored when the screen opened; used to detect changes and to keep unmoved levels exact. */
    private lateinit var original: Profile

    /** Icon currently chosen in the icon grid. */
    private var selectedIcon = ProfileIcon.LOUD
    /** One toggle button per icon in the grid. */
    private val iconButtons = mutableMapOf<ProfileIcon, MaterialButton>()
    /** Volume row for each audio stream, in display order. */
    private val rows = linkedMapOf<AudioStream, ItemVolumeRowBinding>()
    /** The extra "when silent" row shown under the ringtone row. */
    private lateinit var vibrateRow: ItemVibrateRowBinding

    /**
     * Loads the profile named in the intent, builds the form, then fills it from the saved draft after a
     * rotation or from the stored profile otherwise.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityProfileEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.scroll.padForSystemBars()
        binding.saveFab.marginForSystemBars()

        store = ProfileStore.get(this)
        volumes = VolumeController(this)
        original = store.profile(intent.getIntExtra(EXTRA_PROFILE_ID, 1))

        binding.toolbar.subtitle = original.name
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        // Back asks before discarding edits.
        onBackPressedDispatcher.addCallback(this) {
            if (hasChanges()) confirmDiscard() else finish()
        }

        buildIconGrid()
        buildVolumeRows()

        if (savedInstanceState != null) restoreDraft(savedInstanceState) else showProfile(original)

        binding.nameInput.doAfterTextChanged { binding.nameLayout.error = null }
        binding.useCurrentButton.setOnClickListener { copyDeviceVolumes() }
        binding.saveFab.setOnClickListener { save() }
        binding.scroll.setOnScrollChangeListener { _, _, y, _, oldY ->
            if (y > oldY + 8) binding.saveFab.shrink() else if (y < oldY - 8) binding.saveFab.extend()
        }
    }

    // ---- Building the form ----------------------------------------------------------------

    /** Fills the icon grid with one outlined toggle button for every [ProfileIcon]. */
    private fun buildIconGrid() {
        val margin = dp(2)
        ProfileIcon.entries.forEach { icon ->
            val button = layoutInflater.inflate(R.layout.item_icon_choice, binding.iconGrid, false) as MaterialButton
            button.setIconResource(icon.drawable)
            button.contentDescription = getString(icon.label)
            // State is restored by selectedIcon in this activity, not by the view.
            button.isSaveEnabled = false
            button.setOnClickListener { selectIcon(icon) }
            button.layoutParams = GridLayout.LayoutParams().apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                setMargins(margin, margin, margin, margin)
            }
            binding.iconGrid.addView(button)
            iconButtons[icon] = button
        }
    }

    /**
     * Adds a row (icon, label, slider, include checkbox) for each audio stream.
     * The slider runs in device steps. The vibrate row is added straight after the ringtone row.
     */
    private fun buildVolumeRows() {
        AudioStream.entries.forEach { stream ->
            val row = ItemVolumeRowBinding.inflate(layoutInflater, binding.volumeContainer, true)
            val min = volumes.minSteps(stream)
            // A stream with a single step would give an empty slider range.
            val max = volumes.maxSteps(stream).coerceAtLeast(min + 1)
            row.icon.setImageResource(stream.icon)
            row.label.setText(stream.label)
            row.slider.valueFrom = min.toFloat()
            row.slider.valueTo = max.toFloat()
            row.slider.setLabelFormatter { "${it.toInt()}" }
            row.slider.contentDescription = getString(stream.label)
            row.include.contentDescription = getString(R.string.volume_include_description, getString(stream.label))
            // Rows share view ids, so their state is saved by this activity instead.
            row.slider.isSaveEnabled = false
            row.include.isSaveEnabled = false

            row.include.setOnCheckedChangeListener { _, _ -> updateRow(stream) }
            row.slider.addOnChangeListener { _, _, _ -> updateRow(stream) }
            row.root.setOnClickListener { row.include.toggle() }
            rows[stream] = row

            if (stream == AudioStream.RING) {
                vibrateRow = ItemVibrateRowBinding.inflate(layoutInflater, binding.volumeContainer, true)
                vibrateRow.vibrate.isSaveEnabled = false
                vibrateRow.vibrate.setOnCheckedChangeListener { _, _ -> updateVibrateRow() }
                vibrateRow.root.setOnClickListener { vibrateRow.vibrate.toggle() }
            }
        }
    }

    // ---- State ----------------------------------------------------------------------------

    /**
     * Fills the whole form from a stored profile.
     * A stream the profile leaves out starts at the device's current volume, but unticked.
     */
    private fun showProfile(profile: Profile) {
        binding.nameInput.setText(profile.name)
        selectIcon(profile.icon)
        vibrateRow.vibrate.isChecked = profile.vibrateWhenSilent
        AudioStream.entries.forEach { stream ->
            val percent = profile.volumes[stream]
            val steps = if (percent != null) volumes.percentToSteps(stream, percent) else volumes.currentSteps(stream)
            setRow(stream, percent != null, steps)
        }
    }

    /** Sets one row's slider and include switch together, then refreshes its text and enabled state. */
    private fun setRow(stream: AudioStream, included: Boolean, steps: Int) {
        val row = rows.getValue(stream)
        // The slider throws if the value is outside its range, which can happen if the device's steps changed.
        row.slider.value = steps.toFloat().coerceIn(row.slider.valueFrom, row.slider.valueTo)
        row.include.isChecked = included
        updateRow(stream)
    }

    /**
     * Refreshes one row: the slider is only usable when the stream is included, and the text shows the
     * step out of the maximum or "unchanged".
     */
    private fun updateRow(stream: AudioStream) {
        val row = rows.getValue(stream)
        val included = row.include.isChecked
        row.slider.isEnabled = included
        row.value.text = if (included) {
            getString(R.string.volume_steps, row.slider.value.toInt(), row.slider.valueTo.toInt())
        } else {
            getString(R.string.volume_unchanged)
        }
        if (stream == AudioStream.RING) updateVibrateRow()
    }

    /**
     * The vibrate option only matters when the profile sets the ringtone, and can only be
     * changed while the ringtone is at 0; otherwise it is shown disabled with the reason.
     */
    private fun updateVibrateRow() {
        val ring = rows[AudioStream.RING] ?: return
        if (!::vibrateRow.isInitialized) return
        vibrateRow.root.isVisible = ring.include.isChecked
        val atZero = ring.slider.value.toInt() == 0

        vibrateRow.vibrate.isEnabled = atZero
        vibrateRow.root.isEnabled = atZero
        vibrateRow.root.isClickable = atZero
        // Material's disabled-content opacity.
        val alpha = if (atZero) 1f else 0.38f
        vibrateRow.icon.alpha = alpha
        vibrateRow.title.alpha = alpha
        vibrateRow.summary.alpha = alpha

        vibrateRow.summary.setText(
            when {
                !atZero -> R.string.vibrate_summary_unavailable
                vibrateRow.vibrate.isChecked -> R.string.vibrate_summary_vibrate
                else -> R.string.vibrate_summary_silent
            },
        )
    }

    /** Marks one icon as chosen and clears the others. */
    private fun selectIcon(icon: ProfileIcon) {
        selectedIcon = icon
        iconButtons.forEach { (key, button) -> button.isChecked = key == icon }
    }

    /**
     * Copies the phone's current volumes into every row (all included), after the user taps Use current volumes.
     * The vibrate option follows the ringer mode. Nothing is saved until Save is pressed.
     */
    private fun copyDeviceVolumes() {
        // Only the silent ringer mode means "no vibration"; any other mode counts as vibrate when the ring is 0.
        vibrateRow.vibrate.isChecked = !volumes.isSilentMode()
        AudioStream.entries.forEach { setRow(it, true, volumes.currentSteps(it)) }
        Snackbar.make(binding.root, R.string.volumes_copied, Snackbar.LENGTH_SHORT)
            .setAnchorView(binding.saveFab)
            .show()
    }

    /** Slider step for a stream, or null if the stream is left unchanged. */
    private fun steps(stream: AudioStream): Int? {
        val row = rows.getValue(stream)
        return if (row.include.isChecked) row.slider.value.toInt() else null
    }

    /** Builds the edited profile. Levels the user did not move keep their exact stored value. */
    private fun draft(): Profile {
        val levels = buildMap {
            AudioStream.entries.forEach { stream ->
                val steps = steps(stream) ?: return@forEach
                val old = original.volumes[stream]
                val keepOld = old != null && volumes.percentToSteps(stream, old) == steps
                put(stream, if (keepOld) old!! else volumes.stepsToPercent(stream, steps))
            }
        }
        return Profile(
            id = original.id,
            name = binding.nameInput.text?.toString()?.trim().orEmpty(),
            icon = selectedIcon,
            volumes = levels,
            vibrateWhenSilent = vibrateRow.vibrate.isChecked,
        )
    }

    /** True if the form differs from the stored profile; used to decide whether leaving needs confirmation. */
    private fun hasChanges(): Boolean {
        val d = draft()
        return d.name != original.name || d.icon != original.icon || d.volumes != original.volumes ||
            d.vibrateWhenSilent != original.vibrateWhenSilent
    }

    /** Saves the draft form state, since the rows share view ids and are not restored by the view system. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ICON, selectedIcon.key)
        outState.putBoolean(STATE_VIBRATE, vibrateRow.vibrate.isChecked)
        AudioStream.entries.forEach { stream ->
            outState.putBoolean(STATE_INCLUDED + stream.key, rows.getValue(stream).include.isChecked)
            outState.putInt(STATE_STEPS + stream.key, rows.getValue(stream).slider.value.toInt())
        }
    }

    /** Refills the form from [onSaveInstanceState] after the activity was recreated. */
    private fun restoreDraft(state: Bundle) {
        // The name field restores itself.
        selectIcon(ProfileIcon.fromKey(state.getString(STATE_ICON)))
        vibrateRow.vibrate.isChecked = state.getBoolean(STATE_VIBRATE, true)
        AudioStream.entries.forEach { stream ->
            setRow(stream, state.getBoolean(STATE_INCLUDED + stream.key), state.getInt(STATE_STEPS + stream.key))
        }
    }

    // ---- Saving ---------------------------------------------------------------------------

    /**
     * Validates the name, then stores the profile.
     * If it is the profile in use, its volumes are applied straight away; otherwise only the tile and
     * notification are refreshed. Returns a message to [MainActivity] for its snackbar and closes the screen.
     */
    private fun save() {
        val profile = draft()
        if (profile.name.isEmpty()) {
            binding.nameLayout.error = getString(R.string.name_required)
            binding.nameInput.requestFocus()
            return
        }
        store.saveProfile(profile)
        val message = if (profile.id == store.currentProfileId) {
            ProfileManager.reapplyCurrent(this)
            getString(R.string.saved_applied)
        } else {
            ProfileManager.refreshSurfaces(this)
            getString(R.string.saved)
        }
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_MESSAGE, message))
        finish()
    }

    /** Asks whether to throw away unsaved edits when the user goes back. */
    private fun confirmDiscard() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.discard_title)
            .setMessage(R.string.discard_message)
            .setNegativeButton(R.string.action_keep_editing, null)
            .setPositiveButton(R.string.action_discard) { _, _ -> finish() }
            .show()
    }

    /** Intent extras and saved-state keys, and the factory for the launch intent. */
    companion object {
        /** Extra holding the id (1 to 4) of the profile to edit. */
        private const val EXTRA_PROFILE_ID = "profile_id"
        /** Result extra holding the confirmation message for the caller to show. */
        const val EXTRA_MESSAGE = "message"
        /** Saved-state key for the chosen icon. */
        private const val STATE_ICON = "icon"
        /** Saved-state key for the vibrate option. */
        private const val STATE_VIBRATE = "vibrate"
        /** Saved-state key prefix for a stream's include switch; the stream key is appended. */
        private const val STATE_INCLUDED = "included_"
        /** Saved-state key prefix for a stream's slider position; the stream key is appended. */
        private const val STATE_STEPS = "steps_"

        /** Creates the intent that opens the editor for the profile with the given id. */
        fun intent(context: Context, profileId: Int) =
            Intent(context, ProfileEditActivity::class.java).putExtra(EXTRA_PROFILE_ID, profileId)
    }
}
