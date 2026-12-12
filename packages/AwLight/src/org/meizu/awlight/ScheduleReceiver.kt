/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val result = goAsync()
        AwLightApplication.controller(context).onScheduleAlarm(result::finish)
    }

    companion object {
        const val ACTION = "org.meizu.awlight.SCHEDULE_BOUNDARY"
    }
}
