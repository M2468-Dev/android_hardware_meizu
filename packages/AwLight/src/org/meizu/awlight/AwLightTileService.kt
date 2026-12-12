/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlin.math.roundToInt
import org.meizu.awlight.manager.AwLightController

class AwLightTileService : TileService() {
    private val observer = AwLightController.Observer(::updateTile)
    private val controller by lazy { AwLightApplication.controller(this) }
    private var listening = false

    override fun onStartListening() {
        super.onStartListening()
        if (!listening) {
            listening = true
            controller.addObserver(observer)
        } else {
            updateTile(controller.snapshot)
        }
    }

    override fun onStopListening() {
        stopListening()
        super.onStopListening()
    }

    override fun onUnbind(intent: Intent): Boolean {
        stopListening()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopListening()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (controller.snapshot.canToggleManual) controller.toggleManual()
    }

    private fun stopListening() {
        if (listening) {
            listening = false
            controller.removeObserver(observer)
        }
    }

    private fun updateTile(state: AwLightController.Snapshot) {
        if (!listening) return
        val tile = qsTile ?: return
        val subtitle =
            when {
                state.safetyBlocked -> getString(R.string.safety_blocked)
                !state.preferencesValid || !state.connected ->
                    getString(R.string.service_unavailable)
                !state.canToggleManual -> getString(R.string.unlock_required)
                state.manualRequested && !state.manualActive && state.manualBrightness != 0f ->
                    getString(R.string.tile_waiting)
                else -> selectedMode(state)
            }
        val label = getString(R.string.app_name)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_light_ring)
        tile.label = label
        tile.subtitle = subtitle
        tile.contentDescription = "$label, $subtitle"
        tile.state = if (state.manualActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    private fun selectedMode(state: AwLightController.Snapshot): String {
        val mode =
            when (state.preferences.manualEffect) {
                32 -> R.string.mode_cycle
                67 -> R.string.mode_rotate
                else -> R.string.mode_solid
            }
        return getString(
            R.string.tile_choice,
            getString(mode),
            (state.manualBrightness * 100).roundToInt(),
        )
    }

    companion object {
        fun requestUpdate(context: Context) {
            val app = context.applicationContext
            requestListeningState(app, ComponentName(app, AwLightTileService::class.java))
        }
    }
}
