/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight

import android.app.Application
import android.content.Context
import org.meizu.awlight.manager.AwLightController

class AwLightApplication : Application() {
    private lateinit var controller: AwLightController

    override fun onCreate() {
        super.onCreate()
        controller = AwLightController(this)
    }

    companion object {
        fun controller(context: Context): AwLightController =
            (context.applicationContext as AwLightApplication).controller
    }
}
