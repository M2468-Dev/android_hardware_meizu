/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.manager

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.telecom.TelecomManager
import android.telephony.TelephonyManager

internal class IncomingCallMonitor(
    private val context: Context,
    private val handler: Handler,
    private val callback: Callback,
) {
    fun interface Callback {
        fun onRingingChanged(ringing: Boolean)
    }

    private val telecom = context.getSystemService(TelecomManager::class.java)
    private var enabled = false
    private var registered = false
    private var ringing = false

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (registered && intent.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) {
                    refresh()
                }
            }
        }

    fun isAvailable(): Boolean =
        telecom != null &&
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        refresh()
    }

    fun refresh() {
        if (!enabled || !isAvailable()) {
            if (registered) {
                context.unregisterReceiver(receiver)
                registered = false
            }
            publish(false)
            return
        }
        try {
            if (!registered) {
                context.registerReceiver(
                    receiver,
                    IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
                    null,
                    handler,
                    Context.RECEIVER_EXPORTED,
                )
                registered = true
            }
            publish(telecom?.callState == TelephonyManager.CALL_STATE_RINGING)
        } catch (_: SecurityException) {
            publish(false)
        } catch (_: IllegalStateException) {
            publish(false)
        }
    }

    private fun publish(ringing: Boolean) {
        if (this.ringing == ringing) return
        this.ringing = ringing
        callback.onRingingChanged(ringing)
    }
}
