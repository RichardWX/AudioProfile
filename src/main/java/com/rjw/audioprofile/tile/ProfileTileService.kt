package com.rjw.audioprofile.tile

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.ContextThemeWrapper
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.rjw.audioprofile.R
import com.rjw.audioprofile.core.ProfileManager
import com.rjw.audioprofile.core.StatusText
import com.rjw.audioprofile.data.ProfileStore
import com.rjw.audioprofile.ui.themedIcon

/**
 * Quick Settings tile showing the current profile's icon and name.
 * Tap: move to the next profile, or, while a hold is active, show a dialog offering to release it.
 * Long-press: Android opens MainActivity, which declares the QS_TILE_PREFERENCES intent filter.
 * The tile is always shown as active; its subtitle shows the hold status when held.
 *
 * Android only binds a TileService while the tile is visible, so redraws from elsewhere in the app
 * go through [requestUpdate].
 */
class ProfileTileService : TileService() {

    /** The user added the tile to Quick Settings; remembered so the app can stop suggesting it. */
    override fun onTileAdded() {
        super.onTileAdded()
        ProfileStore.get(this).tileAdded = true
    }

    /** The user removed the tile from Quick Settings. */
    override fun onTileRemoved() {
        super.onTileRemoved()
        ProfileStore.get(this).tileAdded = false
    }

    /** The tile became visible; draw it from the stored state. */
    override fun onStartListening() {
        super.onStartListening()
        // Only an added tile is ever shown; this also catches tiles added before the app tracked it.
        ProfileStore.get(this).tileAdded = true
        render()
    }

    /**
     * Tap handler. Switching profile while held would defeat the hold, so a held tile asks
     * first. Otherwise this switches profile (changing volumes) and redraws.
     */
    override fun onClick() {
        super.onClick()
        val store = ProfileStore.get(this)
        if (store.isHeld) {
            showHeldDialog(store)
        } else {
            ProfileManager.activateNext(this)
            render()
        }
    }

    /**
     * Shows "profile held until ..." with Keep and Release buttons. Release ends the hold and applies
     * any profile that Wi-Fi automation asked for during it.
     */
    private fun showHeldDialog(store: ProfileStore) {
        // The service has no activity theme, so wrap it in the app theme for the Material dialog.
        val themed = ContextThemeWrapper(this, R.style.Theme_AudioProfile)
        val dialog = MaterialAlertDialogBuilder(themed)
            .setIcon(themed.themedIcon(R.drawable.ic_lock))
            .setTitle(R.string.tile_held_title)
            .setMessage(getString(R.string.tile_held_message, store.currentProfile.name, StatusText.time(this, store.holdUntil)))
            .setNegativeButton(R.string.action_keep_hold, null)
            .setPositiveButton(R.string.action_release_hold) { _, _ ->
                ProfileManager.releaseHold(this, applyPending = true)
                render()
            }
            .create()
        // TileService.showDialog collapses the shade and shows the dialog above it.
        showDialog(dialog)
    }

    /** Redraws the tile with the current profile's icon and name, and the hold status or default subtitle. */
    private fun render() {
        // qsTile is null when the tile is not currently bound.
        val tile = qsTile ?: return
        val store = ProfileStore.get(this)
        val profile = store.currentProfile
        tile.icon = Icon.createWithResource(this, profile.icon.drawable)
        tile.label = profile.name
        tile.contentDescription = getString(R.string.tile_content_description, profile.name)
        tile.subtitle = StatusText.hold(this, store) ?: getString(R.string.tile_subtitle)
        tile.state = Tile.STATE_ACTIVE
        tile.updateTile()
    }

    companion object {
        /**
         * Asks Android to bind the tile so it redraws with the current profile.
         * Failures are ignored: the tile is optional, and if Android refuses the request the tile simply
         * redraws from the stored state the next time it is shown.
         */
        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, ProfileTileService::class.java))
            }
        }
    }
}
