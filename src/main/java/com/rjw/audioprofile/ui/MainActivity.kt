package com.rjw.audioprofile.ui

import android.Manifest
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import com.rjw.audioprofile.R
import com.rjw.audioprofile.core.ProfileManager
import com.rjw.audioprofile.core.StatusText
import com.rjw.audioprofile.core.VolumeController
import com.rjw.audioprofile.data.AudioStream
import com.rjw.audioprofile.data.Profile
import com.rjw.audioprofile.data.ProfileStore
import com.rjw.audioprofile.databinding.ActivityMainBinding
import com.rjw.audioprofile.databinding.DialogAddNetworkBinding
import com.rjw.audioprofile.databinding.ItemProfileBinding
import com.rjw.audioprofile.service.WifiMonitorService
import com.rjw.audioprofile.service.WifiNames
import com.rjw.audioprofile.tile.ProfileTileService
import java.util.Calendar
import com.google.android.material.R as MaterialR

/**
 * The app's single launcher screen.
 * Shows the current profile with Next and Hold controls, the four profile cards, the Wi-Fi automation
 * settings and, until the tile has been added, a Quick Settings tile card. It renders everything from
 * [ProfileStore] and re-renders whenever the store changes, so changes made by the tile, the service or
 * the hold alarm appear straight away.
 */
class MainActivity : AppCompatActivity() {

    /** View binding for activity_main.xml. */
    private lateinit var binding: ActivityMainBinding
    /** Shared settings and profile storage; the single source of truth for what the screen shows. */
    private lateinit var store: ProfileStore
    /** Bindings of the four included profile cards, in profile order (ids 1 to 4). */
    private lateinit var cards: List<ItemProfileBinding>

    /** Profile ids behind the entries of the two Wi-Fi dropdowns: "Don't change", then 1–4. */
    private val dropdownIds = listOf(Profile.NONE) + Profile.IDS

    /** True while render() is setting widget state, so change listeners ignore it. */
    private var rendering = false
    /** Set when the user tapped Add network without location access, so the dialog opens once it is granted. */
    private var addNetworkAfterPermission = false

    /** Re-renders on any change to the stored state, wherever the change came from. */
    private val storeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> render() }

    /** Receives the confirmation message from [ProfileEditActivity] after a save and shows it as a snackbar. */
    private val editProfile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringExtra(ProfileEditActivity.EXTRA_MESSAGE)?.let { snack(it) }
    }

    /** Asks for POST_NOTIFICATIONS (Android 13+) for the service notification; the result only needs a re-render. */
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        render()
    }

    /** Asks for foreground location, which Android needs before apps can read the Wi-Fi network name. */
    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (addNetworkAfterPermission) {
            addNetworkAfterPermission = false
            showAddNetworkDialog()
        } else if (WifiNames.hasForegroundLocation(this) && !WifiNames.hasBackgroundLocation(this)) {
            // Android requires background location to be requested after, not with, foreground location.
            showBackgroundLocationRationale()
        }
        render()
    }

    /** Asks for background location so the service can read the network name while the app is closed. */
    private val backgroundLocationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        render()
    }

    /** Inflates the layout, applies edge-to-edge padding and wires up every section of the screen. */
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.scroll.padForSystemBars()

        store = ProfileStore.get(this)
        cards = listOf(binding.profile1, binding.profile2, binding.profile3, binding.profile4)

        setUpToolbar()
        setUpCurrentProfileCard()
        setUpProfileCards()
        setUpAutomation()
        setUpTileCard()
    }

    /** Registers the store listener while visible and restarts the Wi-Fi service if automation is on. */
    override fun onStart() {
        super.onStart()
        store.addListener(storeListener)
        // The service may have been stopped by the system; bring it back while the app is open.
        if (store.autoEnabled && !WifiMonitorService.isRunning) WifiMonitorService.start(this)
    }

    /** Re-checks things that can change while the app is in the background: DND access and hold expiry. */
    override fun onResume() {
        super.onResume()
        // Do Not Disturb access may just have been granted in Settings: retry the blocked volumes.
        if (store.blockedStreams.isNotEmpty() && hasPolicyAccess()) ProfileManager.reapplyCurrent(this)
        // A hold may have ended while the screen was off.
        ProfileManager.onHoldTimeReached(this)
        render()
    }

    /** Stops listening for store changes while not visible. */
    override fun onStop() {
        store.removeListener(storeListener)
        super.onStop()
    }

    // ---- Set-up ---------------------------------------------------------------------------

    /** Opens the About screen from the toolbar menu. */
    private fun setUpToolbar() {
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_about -> { startActivity(AboutActivity.intent(this)); true }
                else -> false
            }
        }
    }

    /** Next and Hold or Release buttons on the current profile card. */
    private fun setUpCurrentProfileCard() {
        binding.nextButton.setOnClickListener {
            if (ProfileManager.activateNext(this)) {
                snack(getString(R.string.profile_activated, store.currentProfile.name))
            }
        }
        binding.holdButton.setOnClickListener { showHoldDialog() }
        binding.releaseButton.setOnClickListener {
            ProfileManager.releaseHold(this, applyPending = true)
            snack(getString(R.string.hold_released))
        }
    }

    /** Tap or long press on a card, and its edit button, open the editor; a tap on a card activates the profile. */
    private fun setUpProfileCards() {
        cards.forEachIndexed { index, card ->
            val id = index + 1
            card.card.setOnClickListener { onProfileTapped(id) }
            card.card.setOnLongClickListener { openEditor(id); true }
            card.editButton.setOnClickListener { openEditor(id) }
        }
    }

    /** Wi-Fi automation switch, the connect and disconnect profile dropdowns and the network list controls. */
    private fun setUpAutomation() {
        binding.autoRow.setOnClickListener { binding.autoSwitch.toggle() }
        binding.autoSwitch.setOnCheckedChangeListener { _, checked ->
            if (!rendering) setAutomation(checked)
        }
        binding.connectDropdown.setOnItemClickListener { _, _, position, _ ->
            store.connectProfileId = dropdownIds[position]
        }
        binding.disconnectDropdown.setOnItemClickListener { _, _, position, _ ->
            store.disconnectProfileId = dropdownIds[position]
        }
        binding.networkModeGroup.addOnButtonCheckedListener { _, buttonId, isChecked ->
            if (rendering || !isChecked) return@addOnButtonCheckedListener
            val selected = buttonId == R.id.selectedNetworksButton
            store.onlySelectedNetworks = selected
            if (selected && store.autoEnabled && !WifiNames.hasForegroundLocation(this)) requestLocationAccess()
        }
        binding.addNetworkButton.setOnClickListener {
            if (WifiNames.hasForegroundLocation(this)) {
                showAddNetworkDialog()
            } else {
                addNetworkAfterPermission = true
                requestLocationAccess()
            }
        }
    }

    /**
     * On Android 13+ the Add tile button asks the system to add the Quick Settings tile; older versions
     * show manual instructions instead.
     */
    private fun setUpTileCard() {
        val canRequest = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        binding.tileText.setText(if (canRequest) R.string.tile_card_text else R.string.tile_card_manual)
        binding.addTileButton.isVisible = canRequest
        if (!canRequest) return
        binding.addTileButton.setOnClickListener {
            getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(this, ProfileTileService::class.java),
                getString(R.string.tile_label),
                Icon.createWithResource(this, store.currentProfile.icon.drawable),
                mainExecutor,
            ) { result ->
                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                    result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                ) {
                    store.tileAdded = true
                    snack(getString(R.string.tile_added))
                }
            }
        }
    }

    // ---- Rendering ------------------------------------------------------------------------

    /**
     * Redraws every section from the store.
     * The rendering flag stops listeners treating these programmatic changes as user input.
     */
    private fun render() {
        if (!::binding.isInitialized) return
        rendering = true
        try {
            renderCurrent()
            renderProfiles()
            renderAutomation()
            renderBanner()
            renderTileCard()
        } finally {
            rendering = false
        }
    }

    /** Current profile card: icon, name, Wi-Fi status line and the hold controls. */
    private fun renderCurrent() {
        val current = store.currentProfile
        binding.currentIcon.setImageResource(current.icon.drawable)
        binding.currentName.text = current.name

        binding.wifiStatus.text = StatusText.wifi(this, store)
        binding.wifiStatus.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (store.autoEnabled && store.wifiConnected) R.drawable.ic_wifi else R.drawable.ic_wifi_off, 0, 0, 0,
        )

        val hold = StatusText.hold(this, store)
        binding.holdStatus.isVisible = hold != null
        binding.holdStatus.text = hold
        binding.holdButton.isVisible = hold == null
        binding.releaseButton.isVisible = hold != null
        binding.nextButton.isEnabled = hold == null
    }

    /** Profile cards: text, summary and the highlight colours for the profile that is in use. */
    private fun renderProfiles() {
        val currentId = store.currentProfileId
        store.profiles.forEachIndexed { index, profile ->
            val card = cards[index]
            val inUse = profile.id == currentId
            card.icon.setImageResource(profile.icon.drawable)
            card.name.text = profile.name
            card.summary.text = summarise(profile)
            card.inUse.isVisible = inUse
            card.editButton.contentDescription = getString(R.string.edit_profile_description, profile.name)
            ViewCompat.setStateDescription(card.card, if (inUse) getString(R.string.profile_in_use) else null)

            fun color(attr: Int) = MaterialColors.getColor(card.card, attr)
            card.card.strokeWidth = dp(if (inUse) 2 else 1)
            card.card.strokeColor = color(if (inUse) androidx.appcompat.R.attr.colorPrimary else MaterialR.attr.colorOutlineVariant)
            card.card.setCardBackgroundColor(
                color(if (inUse) MaterialR.attr.colorSecondaryContainer else MaterialR.attr.colorSurfaceContainerLow),
            )
            card.iconBubble.backgroundTintList = android.content.res.ColorStateList.valueOf(
                color(if (inUse) androidx.appcompat.R.attr.colorPrimary else MaterialR.attr.colorSecondaryContainer),
            )
            card.icon.imageTintList = android.content.res.ColorStateList.valueOf(
                color(if (inUse) MaterialR.attr.colorOnPrimary else MaterialR.attr.colorOnSecondaryContainer),
            )
        }
    }

    /**
     * One-line summary of a profile's levels, such as "Ring 70% · Media 50%".
     * A ring level of 0 steps reads as silent or vibrate.
     */
    private fun summarise(profile: Profile): String {
        if (profile.volumes.isEmpty()) return getString(R.string.profile_summary_unchanged)
        return AudioStream.entries
            .filter { it in profile.volumes }
            .joinToString("\n") { stream ->
                val percent = profile.volumes.getValue(stream)
                // A ring level of 0 steps means silent or vibrate rather than "0%".
                if (stream == AudioStream.RING && VolumeController(this).percentToSteps(stream, percent) == 0) {
                    getString(if (profile.vibrateWhenSilent) R.string.summary_ring_vibrate else R.string.summary_ring_silent)
                } else {
                    getString(R.string.profile_summary_item, getString(stream.shortLabel), percent)
                }
            }
    }

    /** Automation card: switch, dropdowns, network mode toggle and the chips for the selected networks. */
    private fun renderAutomation() {
        binding.autoSwitch.isChecked = store.autoEnabled

        val names = listOf(getString(R.string.option_no_change)) + store.profiles.map { it.name }
        bindDropdown(binding.connectDropdown, names, store.connectProfileId)
        bindDropdown(binding.disconnectDropdown, names, store.disconnectProfileId)

        val selectedOnly = store.onlySelectedNetworks
        binding.networkModeGroup.check(if (selectedOnly) R.id.selectedNetworksButton else R.id.anyNetworkButton)
        binding.networkModeHint.setText(if (selectedOnly) R.string.networks_selected_hint else R.string.networks_any_hint)
        binding.selectedNetworksSection.isVisible = selectedOnly

        val networks = store.knownNetworks
        binding.networkChips.removeAllViews()
        networks.forEach { ssid ->
            binding.networkChips.addView(Chip(this).apply {
                text = ssid
                chipIcon = ContextCompat.getDrawable(context, R.drawable.ic_wifi)
                chipIconTint = android.content.res.ColorStateList.valueOf(
                    MaterialColors.getColor(context, MaterialR.attr.colorOnSurfaceVariant, 0),
                )
                isCloseIconVisible = true
                closeIconContentDescription = getString(R.string.remove_network_description, ssid)
                setOnCloseIconClickListener { removeNetwork(ssid) }
            })
        }
        binding.networkChips.isVisible = networks.isNotEmpty()
        binding.networksEmpty.isVisible = networks.isEmpty()
    }

    /** The Quick Settings section is only needed until the tile is in the panel. */
    private fun renderTileCard() {
        val needed = !store.tileAdded
        binding.tileHeading.isVisible = needed
        binding.tileCard.isVisible = needed
    }

    /**
     * Fills a profile dropdown. The text is set without filtering, otherwise only the matching entry would be listed.
     */
    private fun bindDropdown(
        view: com.google.android.material.textfield.MaterialAutoCompleteTextView,
        names: List<String>,
        selectedId: Int,
    ) {
        view.setSimpleItems(names.toTypedArray())
        // An unknown id (indexOf returns -1) falls back to the first entry, "Don't change".
        view.setText(names[dropdownIds.indexOf(selectedId).coerceAtLeast(0)], false)
    }

    /** Shows the most important problem the user can fix, if any. */
    private fun renderBanner() {
        data class Banner(val text: Int, val action: Int, val onAction: () -> Unit)

        // Order is priority: only the first problem found is shown.
        val banner = when {
            store.blockedStreams.isNotEmpty() && !hasPolicyAccess() -> Banner(R.string.banner_dnd, R.string.action_allow) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
            store.autoEnabled && store.onlySelectedNetworks &&
                (!WifiNames.hasForegroundLocation(this) || !WifiNames.hasBackgroundLocation(this)) ->
                Banner(R.string.banner_location, R.string.action_allow) { requestLocationAccess() }
            store.autoEnabled && !notificationsAllowed() -> Banner(R.string.banner_notifications, R.string.action_settings) {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                )
            }
            // Samsung users know this as "Unrestricted" battery usage under App info, so send them there.
            store.autoEnabled && !batteryUnrestricted() && usesSamsungBatterySettings() ->
                Banner(R.string.banner_battery_samsung, R.string.action_settings) { requestSamsungBatteryExemption() }
            store.autoEnabled && !batteryUnrestricted() -> Banner(R.string.banner_battery, R.string.action_allow) {
                requestBatteryExemption()
            }
            else -> null
        }
        binding.banner.isVisible = banner != null
        if (banner != null) {
            binding.bannerText.setText(banner.text)
            binding.bannerAction.setText(banner.action)
            binding.bannerAction.setOnClickListener { banner.onAction() }
        }
    }

    // ---- Profiles -------------------------------------------------------------------------

    /** Activates a tapped profile. During a hold, switching to another profile first asks to release the hold. */
    private fun onProfileTapped(id: Int) {
        if (store.isHeld && id != store.currentProfileId) {
            val target = store.profile(id).name
            MaterialAlertDialogBuilder(this)
                .setIcon(themedIcon(R.drawable.ic_lock))
                .setTitle(R.string.release_switch_title)
                .setMessage(
                    getString(
                        R.string.release_switch_message,
                        store.currentProfile.name, StatusText.time(this, store.holdUntil), target,
                    ),
                )
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_switch) { _, _ ->
                    ProfileManager.releaseHold(this, applyPending = false)
                    activateNow(id)
                }
                .show()
        } else {
            activateNow(id)
        }
    }

    /** Switches to the profile as a user action, which is always applied, and confirms with a snackbar. */
    private fun activateNow(id: Int) {
        ProfileManager.activate(this, id, ProfileManager.Trigger.USER)
        snack(getString(R.string.profile_activated, store.profile(id).name))
    }

    /** Opens the editor for a profile; the result is handled by [editProfile]. */
    private fun openEditor(id: Int) {
        editProfile.launch(ProfileEditActivity.intent(this, id))
    }

    // ---- Hold -----------------------------------------------------------------------------

    /** Lists the preset hold durations plus a "until a time" entry, and starts the hold for the one chosen. */
    private fun showHoldDialog() {
        val minutes = resources.getIntArray(R.array.hold_duration_minutes)
        val labels = resources.getStringArray(R.array.hold_durations) + getString(R.string.hold_until_time)
        MaterialAlertDialogBuilder(this)
            .setIcon(themedIcon(R.drawable.ic_timer))
            .setTitle(getString(R.string.hold_title, store.currentProfile.name))
            .setItems(labels) { _, which ->
                if (which < minutes.size) {
                    startHold(System.currentTimeMillis() + minutes[which] * 60_000L)
                } else {
                    pickHoldEndTime()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** Shows a time picker for the end of a hold, starting at one hour from now. */
    private fun pickHoldEndTime() {
        val suggestion = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(if (DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
            .setHour(suggestion.get(Calendar.HOUR_OF_DAY))
            .setMinute(0)
            .setTitleText(R.string.hold_pick_time)
            .build()
        picker.addOnPositiveButtonClickListener {
            val end = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, picker.hour)
                set(Calendar.MINUTE, picker.minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                // A time earlier than now means tomorrow.
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_MONTH, 1)
            }
            startHold(end.timeInMillis)
        }
        picker.show(supportFragmentManager, "hold_end_time")
    }

    /** Starts a hold on the current profile until the given time and confirms with a snackbar. */
    private fun startHold(untilMillis: Long) {
        ProfileManager.hold(this, untilMillis)
        snack(getString(R.string.hold_started, store.currentProfile.name, StatusText.time(this, untilMillis)))
    }

    // ---- Wi-Fi automation -----------------------------------------------------------------

    /**
     * Turns Wi-Fi automation on or off, starting or stopping [WifiMonitorService].
     * Turning it on asks for notification permission, then location if only selected networks are used.
     */
    private fun setAutomation(enabled: Boolean) {
        if (enabled) {
            // Forget the last state so the rule for the current Wi-Fi state applies straight away.
            store.lastAutomationState = -1
            store.autoEnabled = true
            WifiMonitorService.start(this)
            if (!notificationsAllowed()) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (store.onlySelectedNetworks && !WifiNames.hasForegroundLocation(this)) {
                requestLocationAccess()
            }
        } else {
            store.autoEnabled = false
            WifiMonitorService.stop(this)
            ProfileManager.refreshSurfaces(this)
        }
    }

    /**
     * Dialog to add a network name to the list. The name can be typed, or is pre-filled from the current
     * connection when location access allows it. An empty name is rejected.
     */
    private fun showAddNetworkDialog() {
        val view = DialogAddNetworkBinding.inflate(layoutInflater)
        view.ssidHelp.setText(R.string.add_network_manual)
        val dialog = MaterialAlertDialogBuilder(this)
            .setIcon(themedIcon(R.drawable.ic_wifi))
            .setTitle(R.string.add_network_title)
            .setView(view.root)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_add, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = view.ssidInput.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    view.ssidLayout.error = getString(R.string.name_required)
                } else {
                    addNetwork(name)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()

        if (WifiNames.hasForegroundLocation(this)) {
            WifiNames.fetchCurrent(this) { ssid ->
                // The lookup is asynchronous: ignore it if the dialog has closed or the user has already typed a name.
                if (!dialog.isShowing || !view.ssidInput.text.isNullOrEmpty()) return@fetchCurrent
                if (ssid != null && ssid !in store.knownNetworks) {
                    view.ssidInput.setText(ssid)
                    view.ssidInput.setSelection(ssid.length)
                    view.ssidHelp.setText(R.string.add_network_prefilled)
                } else if (ssid == null) {
                    view.ssidHelp.setText(R.string.ssid_unavailable)
                }
            }
        }
    }

    /** Adds a network to the stored list; if automation is on, background location is needed to match it. */
    private fun addNetwork(ssid: String) {
        store.knownNetworks = store.knownNetworks + ssid
        snack(getString(R.string.network_added, ssid))
        if (store.autoEnabled && !WifiNames.hasBackgroundLocation(this)) showBackgroundLocationRationale()
    }

    /** Removes a network from the list and offers Undo in a snackbar. */
    private fun removeNetwork(ssid: String) {
        store.knownNetworks = store.knownNetworks - ssid
        Snackbar.make(binding.root, getString(R.string.network_removed, ssid), Snackbar.LENGTH_LONG)
            .setAction(R.string.action_undo) { store.knownNetworks = store.knownNetworks + ssid }
            .show()
    }

    // ---- Permissions ----------------------------------------------------------------------

    /** Asks for foreground location first, then moves on to the background location explanation. */
    private fun requestLocationAccess() {
        if (!WifiNames.hasForegroundLocation(this)) {
            locationPermission.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        } else if (!WifiNames.hasBackgroundLocation(this)) {
            showBackgroundLocationRationale()
        }
    }

    /** Android requires background location to be asked for separately, after explaining why. */
    private fun showBackgroundLocationRationale() {
        MaterialAlertDialogBuilder(this)
            .setIcon(themedIcon(R.drawable.ic_wifi))
            .setTitle(R.string.location_rationale_title)
            .setMessage(R.string.location_rationale_message)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_continue) { _, _ ->
                backgroundLocationPermission.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .show()
    }

    /** True if the app has Do Not Disturb access, which is needed to set the ringer to silent. */
    private fun hasPolicyAccess() =
        getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted

    /**
     * True if the app is exempt from battery optimisation. Without the exemption, Android and some
     * manufacturers' battery savers may stop the app or keep it from starting monitoring after a reboot.
     */
    private fun batteryUnrestricted() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    /**
     * Shows Android's "let app always run in background?" dialog. Falls back to the battery optimisation
     * list on phones that do not offer the dialog. onResume redraws the banner when the user returns.
     */
    private fun requestBatteryExemption() {
        val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        try {
            startActivity(request)
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    /**
     * True on Samsung phones with Android 12 (One UI 4) or later, where App info > Battery offers
     * Unrestricted, Optimised and Restricted. Unrestricted is the same exemption [batteryUnrestricted] checks.
     */
    private fun usesSamsungBatterySettings() =
        Build.MANUFACTURER.equals("samsung", ignoreCase = true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /**
     * Opens this app's App info page, where the user can set battery usage to Unrestricted. Samsung has no
     * supported way to open its battery page directly. onResume redraws the banner when the user returns.
     */
    private fun requestSamsungBatteryExemption() {
        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    /** True if notifications can be shown; before Android 13 no runtime permission exists. */
    private fun notificationsAllowed() =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** Shows a short message at the bottom of the screen. */
    private fun snack(text: String) {
        Snackbar.make(binding.root, text, Snackbar.LENGTH_SHORT).show()
    }
}
