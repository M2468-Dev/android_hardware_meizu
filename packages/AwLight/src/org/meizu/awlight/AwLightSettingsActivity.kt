/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight

import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.os.UserManager
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import org.meizu.awlight.settings.RingAppsFragment
import org.meizu.awlight.settings.RingCallSettingsFragment
import org.meizu.awlight.settings.RingEffectSettingsFragment
import org.meizu.awlight.settings.RingScheduleSettingsFragment
import org.meizu.awlight.settings.RingSettingsFragment

class AwLightSettingsActivity : CollapsingToolbarBaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!canOpen(this)) {
            finish()
            return
        }
        val feature = intent.getStringExtra(EXTRA_FEATURE)
        val supported =
            when (feature) {
                null,
                "calls",
                "schedule",
                "notification_apps",
                "music_apps",
                "charging",
                "notifications",
                "music" -> true
                "volume" -> resources.getBoolean(R.bool.config_segmented_ring)
                else -> false
            }
        if (!supported) {
            finish()
            return
        }
        if (savedInstanceState != null) return

        val fragment =
            when (feature) {
                null -> RingSettingsFragment()
                "calls" -> RingCallSettingsFragment()
                "schedule" -> RingScheduleSettingsFragment()
                "notification_apps",
                "music_apps" -> RingAppsFragment()
                else -> RingEffectSettingsFragment()
            }
        if (feature != null) {
            fragment.arguments = Bundle().apply { putString(EXTRA_FEATURE, feature) }
        }
        supportFragmentManager
            .beginTransaction()
            .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame, fragment)
            .commit()
    }

    override fun onResume() {
        super.onResume()
        if (!canOpen(this)) finish()
    }

    companion object {
        const val EXTRA_FEATURE = "feature"

        fun canOpen(context: Context): Boolean {
            val users = context.getSystemService(UserManager::class.java) ?: return false
            val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return false
            return try {
                users.isUserUnlocked &&
                    users.isUserForeground &&
                    !users.isManagedProfile &&
                    !keyguard.isKeyguardLocked
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}
