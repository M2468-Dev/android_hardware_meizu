/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.doze

import android.hardware.display.AmbientDisplayConfiguration
import android.os.Bundle
import android.os.SystemProperties
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings.Secure
import android.util.Log
import androidx.preference.ListPreference
import androidx.preference.SwitchPreferenceCompat
import com.android.settingslib.widget.MainSwitchPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment

class DozeSettingsFragment : SettingsBasePreferenceFragment() {
    private lateinit var doze: MainSwitchPreference
    private lateinit var alwaysOn: SwitchPreferenceCompat
    private lateinit var brightness: ListPreference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.doze_settings, rootKey)
        val context = requireContext()
        val resolver = context.contentResolver
        doze = findPreference("doze_enable")!!
        alwaysOn = findPreference("always_on_display")!!
        alwaysOn.isVisible = AmbientDisplayConfiguration(context).alwaysOnAvailable()
        brightness = findPreference("doze_brightness")!!
        brightness.setOnPreferenceChangeListener { _, value ->
            try {
                SystemProperties.set(BRIGHTNESS_PROP, value as String)
                true
            } catch (e: RuntimeException) {
                Log.e("MeizuDoze", "Failed to set AOD brightness", e)
                false
            }
        }
        alwaysOn.setOnPreferenceChangeListener { _, value ->
            Secure.putInt(resolver, Secure.DOZE_ALWAYS_ON, if (value as Boolean) 1 else 0)
        }
        doze.setOnPreferenceChangeListener { _, value ->
            if (value == false && alwaysOn.isVisible) {
                if (!Secure.putInt(resolver, Secure.DOZE_ALWAYS_ON, 0)) {
                    return@setOnPreferenceChangeListener false
                }
                alwaysOn.isChecked = false
            }
            Secure.putInt(resolver, Secure.DOZE_ENABLED, if (value as Boolean) 1 else 0)
        }
    }

    override fun onResume() {
        super.onResume()
        val context = requireContext()
        val user = UserHandle.myUserId()
        val config = AmbientDisplayConfiguration(context)
        val users = context.getSystemService(UserManager::class.java)!!
        doze.isEnabled = !users.hasUserRestriction(UserManager.DISALLOW_AMBIENT_DISPLAY)
        doze.isChecked = Secure.getInt(context.contentResolver, Secure.DOZE_ENABLED, 1) != 0
        alwaysOn.isEnabled = config.alwaysOnAvailableForUser(user)
        alwaysOn.isChecked = config.alwaysOnEnabled(user)
        val mode = SystemProperties.get(BRIGHTNESS_PROP)
        brightness.isVisible = alwaysOn.isVisible && brightness.findIndexOfValue(mode) >= 0
        if (brightness.isVisible) brightness.value = mode
    }

    companion object {
        private const val BRIGHTNESS_PROP = "persist.sys.meizu.aod_light_mode"
    }
}
