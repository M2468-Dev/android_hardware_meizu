/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class CameraLightReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        var pending: PendingResult? = null
        try {
            val extras = intent.extras ?: return
            val command = extras.getString("command")
            val token = extras.getBinder("token")
            val startedAt = extras.getLong("startedAt", -1L)
            val durationMs = extras.getInt("durationMs", 0)
            val eventAt = extras.getLong("eventAt", -1L)
            val sequence = extras.getLong("sequence", 0L)
            val result = goAsync()
            pending = result
            AwLightApplication.controller(context)
                .onCameraEvent(
                    command,
                    token,
                    startedAt,
                    durationMs,
                    eventAt,
                    sequence,
                    result::finish,
                )
        } catch (_: RuntimeException) {
            pending?.finish()
        }
    }

    companion object {
        private const val ACTION = "org.meizu.awlight.action.CAMERA_TIMER"
    }
}
