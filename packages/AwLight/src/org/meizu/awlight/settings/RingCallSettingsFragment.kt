/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.preference.PreferenceCategory
import com.android.settingslib.widget.MainSwitchPreference
import com.android.settingslib.widget.SelectorWithWidgetPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import org.meizu.awlight.AwLightApplication
import org.meizu.awlight.R
import org.meizu.awlight.manager.AwLightController
import org.meizu.awlight.preference.LightColorPreference
import org.meizu.awlight.preference.StockPreviewPreference
import org.meizu.awlight.utils.LightPreferences

class RingCallSettingsFragment : SettingsBasePreferenceFragment() {
    private lateinit var controller: AwLightController
    private lateinit var preview: StockPreviewPreference
    private lateinit var enabled: MainSwitchPreference
    private lateinit var breath: SelectorWithWidgetPreference
    private lateinit var rhythm: SelectorWithWidgetPreference
    private lateinit var color: LightColorPreference
    private val observer = AwLightController.Observer(::render)
    private val phonePermission =
        registerForActivityResult(RequestPermission()) { granted ->
            controller.setCallsEnabled(granted)
            render(controller.snapshot)
        }
    private val audioPermission =
        registerForActivityResult(RequestPermission()) { granted ->
            controller.setCallRhythm(granted)
            render(controller.snapshot)
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        controller = AwLightApplication.controller(context)
        val screen = preferenceManager.createPreferenceScreen(context)
        preferenceScreen = screen

        preview = StockPreviewPreference(context)
        screen.addPreference(preview)

        enabled =
            MainSwitchPreference(context).apply {
                configure("enabled", R.string.incall_light_effect)
                setOnPreferenceChangeListener { _, value ->
                    if (value !is Boolean) return@setOnPreferenceChangeListener false
                    val permission = Manifest.permission.READ_PHONE_STATE
                    if (
                        value &&
                            context.checkSelfPermission(permission) !=
                                PackageManager.PERMISSION_GRANTED
                    ) {
                        phonePermission.launch(permission)
                        return@setOnPreferenceChangeListener false
                    }
                    controller.setCallsEnabled(value)
                    true
                }
            }
        screen.addPreference(enabled)

        val mode = PreferenceCategory(context).apply { setTitle(R.string.incall_light_effect_mode) }
        screen.addPreference(mode)
        breath =
            SelectorWithWidgetPreference(context, false).apply {
                configure("mode_flicker", R.string.mode_flicker)
                setOnClickListener { if (!it.isChecked) controller.setCallRhythm(false) }
            }
        mode.addPreference(breath)
        rhythm =
            SelectorWithWidgetPreference(context, false).apply {
                configure("mode_with_music", R.string.mode_with_music)
                setOnClickListener {
                    if (it.isChecked) return@setOnClickListener
                    val permission = Manifest.permission.RECORD_AUDIO
                    if (
                        context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
                    ) {
                        audioPermission.launch(permission)
                    } else {
                        controller.setCallRhythm(true)
                    }
                }
            }
        mode.addPreference(rhythm)

        val colors = PreferenceCategory(context).apply { setTitle(R.string.light_color) }
        screen.addPreference(colors)
        color =
            LightColorPreference(context).apply {
                key = "call_color"
                isIconSpaceReserved = false
                setOnPreferenceChangeListener { _, value ->
                    if (value !is Int || !LightPreferences.isNotificationColor(value)) {
                        return@setOnPreferenceChangeListener false
                    }
                    controller.setCallColor(value)
                    true
                }
            }
        colors.addPreference(color)
        render(controller.snapshot)
    }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(R.string.incall_light_effect)
        controller.addObserver(observer)
        preview.setResumed(true)
    }

    override fun onPause() {
        preview.setResumed(false)
        controller.removeObserver(observer)
        super.onPause()
    }

    override fun onDestroyView() {
        preview.release()
        super.onDestroyView()
    }

    private fun render(state: AwLightController.Snapshot) {
        if (!::enabled.isInitialized || !isAdded) return
        val preferences = state.preferences
        enabled.isChecked = preferences.callsEnabled
        enabled.isEnabled = state.canEdit
        val useRhythm = preferences.callRhythm
        val canConfigure = state.canEdit && preferences.callsEnabled
        breath.isChecked = !useRhythm
        rhythm.isChecked = useRhythm
        breath.isEnabled = canConfigure
        rhythm.isEnabled = canConfigure
        color.setValue(preferences.callColor)
        color.isEnabled = canConfigure
        preview.setColorAsset(
            if (useRhythm) "call/music/phone_music_" else "call/breath/phone_breath_",
            preferences.callColor,
        )
        preview.setSummary(
            if (useRhythm) R.string.incall_light_effect_music_tip
            else R.string.incall_light_effect_tip
        )
    }
}
