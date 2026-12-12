/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.meizu.awlight.manager.AwLightController
import org.meizu.awlight.settings.AwLightPanel

class AwLightPanelActivity : AppCompatActivity() {
    private var controller: AwLightController? = null
    private var panel: AwLightPanel? = null
    private var receiverRegistered = false
    private val dismissReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        theme.applyStyle(
            com.google.android.material.R.style.ThemeOverlay_Material3_DynamicColors_DayNight,
            true,
        )
        super.onCreate(savedInstanceState)
        if (!AwLightSettingsActivity.canOpen(this)) {
            finish()
            return
        }
        setFinishOnTouchOutside(true)
        val controller = AwLightApplication.controller(this)
        this.controller = controller
        panel = AwLightPanel(this, controller)
    }

    override fun onStart() {
        super.onStart()
        val panel = panel
        if (panel == null || !AwLightSettingsActivity.canOpen(this)) {
            finish()
            return
        }
        val filter =
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_USER_BACKGROUND)
                addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
            }
        registerReceiver(dismissReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        panel.start()
    }

    override fun onResume() {
        super.onResume()
        if (!AwLightSettingsActivity.canOpen(this)) finish()
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(dismissReceiver)
            receiverRegistered = false
        }
        panel?.stop()
        controller?.cancelPreview()
        super.onStop()
        if (!isChangingConfigurations) finish()
    }
}
