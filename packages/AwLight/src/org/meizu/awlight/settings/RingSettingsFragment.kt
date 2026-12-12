/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import com.android.settingslib.PrimarySwitchPreference
import com.android.settingslib.widget.MainSwitchPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.android.settingslib.widget.SliderPreference
import com.google.android.material.slider.Slider
import java.text.NumberFormat
import org.meizu.awlight.AwLightApplication
import org.meizu.awlight.AwLightSettingsActivity
import org.meizu.awlight.R
import org.meizu.awlight.manager.AwLightController
import org.meizu.awlight.preference.StockMainPreviewPreference

internal fun Preference.configure(key: String, title: Int) {
    this.key = key
    setTitle(title)
    isPersistent = false
    isIconSpaceReserved = false
}

class RingSettingsFragment : SettingsBasePreferenceFragment() {
    private lateinit var controller: AwLightController
    private lateinit var preview: StockMainPreviewPreference
    private lateinit var automatic: MainSwitchPreference
    private lateinit var brightness: SliderPreference
    private var brightnessSlider: Slider? = null
    private val updateBrightness = Runnable {
        val slider = brightnessSlider
        if (isResumed && slider != null) {
            controller.setTemporaryAutoBrightness(slider.value / 100f)
        }
    }
    private lateinit var schedule: Preference
    private lateinit var disableInPowerSave: SwitchPreferenceCompat
    private lateinit var disableWhenFaceUp: SwitchPreferenceCompat
    private lateinit var charging: PrimarySwitchPreference
    private lateinit var reverseCharging: SwitchPreferenceCompat
    private lateinit var calls: PrimarySwitchPreference
    private lateinit var notifications: PrimarySwitchPreference
    private lateinit var volume: PrimarySwitchPreference
    private lateinit var music: PrimarySwitchPreference
    private lateinit var fireworks: Preference
    private lateinit var weather: Preference
    private lateinit var letter: Preference
    private val observer = AwLightController.Observer(::render)
    private val phonePermission =
        registerForActivityResult(RequestPermission()) { granted ->
            controller.setCallsEnabled(granted)
            render(controller.snapshot)
        }
    private val audioPermission =
        registerForActivityResult(RequestPermission()) { granted ->
            controller.setMusicEnabled(granted)
            render(controller.snapshot)
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        controller = AwLightApplication.controller(context)
        val screen = preferenceManager.createPreferenceScreen(context)
        preferenceScreen = screen

        preview = StockMainPreviewPreference(context)
        screen.addPreference(preview)
        automatic =
            MainSwitchPreference(context).apply {
                configure("automatic", R.string.app_name)
                onToggle(controller::setAutoEnabled)
            }
        screen.addPreference(automatic)
        brightness = brightnessPreference()
        screen.addPreference(brightness)
        schedule =
            Preference(context).apply {
                configure("schedule", R.string.remind_light_effect_enable_period)
                intent = featureIntent("schedule")
            }
        screen.addPreference(schedule)
        disableInPowerSave =
            SwitchPreferenceCompat(context).apply {
                configure("disable_in_power_save", R.string.disable_in_power_save)
                onToggle(controller::setDisableInPowerSave)
            }
        screen.addPreference(disableInPowerSave)
        disableWhenFaceUp =
            SwitchPreferenceCompat(context).apply {
                configure("disable_when_face_up", R.string.disable_when_face_up)
                onToggle(controller::setDisableWhenFaceUp)
            }
        screen.addPreference(disableWhenFaceUp)

        val reminders = screen.category(R.string.remind_light_effect)
        calls =
            reminders.feature("calls", R.string.incall_light_effect).apply {
                onToggleWithPermission(
                    Manifest.permission.READ_PHONE_STATE,
                    phonePermission,
                    controller::setCallsEnabled,
                )
            }
        notifications =
            reminders.feature("notifications", R.string.notification_light_effect).apply {
                onToggle(controller::setNotificationsEnabled)
            }
        val specials = screen.category(R.string.more_light_effect)
        charging =
            specials.feature("charging", R.string.charging_light_effect).apply {
                onToggle(controller::setChargingEnabled)
            }
        reverseCharging =
            SwitchPreferenceCompat(context).apply {
                configure("reverse_charging", R.string.charge_reverse)
                onToggle(controller::setReverseChargingEnabled)
            }
        specials.addPreference(reverseCharging)
        volume =
            specials.feature("volume", R.string.volume_adjust_light_effect).apply {
                onToggle(controller::setVolumeEnabled)
            }
        music =
            specials.feature("music", R.string.music_light_effect).apply {
                onToggleWithPermission(
                    Manifest.permission.RECORD_AUDIO,
                    audioPermission,
                    controller::setMusicEnabled,
                )
            }
        fireworks = specials.action("fireworks", R.string.fireworks) { preview(56, 0) }
        weather = specials.action("weather", R.string.weather_effect, ::chooseWeather)
        letter = specials.action("letter", R.string.letter_effect, ::chooseLetter)
        val segmented = resources.getBoolean(R.bool.config_segmented_ring)
        volume.isVisible = segmented
        letter.isVisible = segmented
        weather.isVisible = segmented
        fireworks.isVisible = segmented
        reverseCharging.isVisible = segmented
        render(controller.snapshot)
    }

    private fun brightnessPreference() =
        SliderPreference(requireContext()).apply {
            configure("auto_brightness", R.string.auto_brightness)
            setMin(0)
            setMax(100)
            setSliderIncrement(1)
            setAdjustable(true)
            setUpdatesContinuously(false)
            setShowSliderValue(true)
            val percent = NumberFormat.getPercentInstance(resources.configuration.locales[0])
            percent.maximumFractionDigits = 0
            setLabelFormater { percent.format(it / 100.0) }
            setOnPreferenceChangeListener { _, value ->
                if (value !is Int) return@setOnPreferenceChangeListener false
                controller.setAutoBrightness(value / 100f)
                true
            }
            setExtraChangeListener { slider, _, fromUser ->
                if (fromUser && brightnessSlider != null) {
                    slider.removeCallbacks(updateBrightness)
                    slider.postOnAnimation(updateBrightness)
                }
            }
            setExtraTouchListener(
                object : Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: Slider) {
                        brightnessSlider = slider
                    }

                    override fun onStopTrackingTouch(slider: Slider) {
                        slider.removeCallbacks(updateBrightness)
                        brightnessSlider = null
                        controller.clearTemporaryAutoBrightness()
                    }
                }
            )
        }

    private fun Preference.onToggle(setter: (Boolean) -> Unit) {
        setOnPreferenceChangeListener { _, value ->
            if (value !is Boolean) return@setOnPreferenceChangeListener false
            setter(value)
            true
        }
    }

    private fun PrimarySwitchPreference.onToggleWithPermission(
        permission: String,
        launcher: ActivityResultLauncher<String>,
        setter: (Boolean) -> Unit,
    ) {
        setOnPreferenceChangeListener { _, value ->
            if (value !is Boolean) return@setOnPreferenceChangeListener false
            if (
                value &&
                    requireContext().checkSelfPermission(permission) !=
                        PackageManager.PERMISSION_GRANTED
            ) {
                launcher.launch(permission)
                switch?.isChecked = false
                return@setOnPreferenceChangeListener false
            }
            setter(value)
            true
        }
    }

    private fun featureIntent(feature: String) =
        Intent(requireContext(), AwLightSettingsActivity::class.java)
            .putExtra(AwLightSettingsActivity.EXTRA_FEATURE, feature)

    private fun PreferenceGroup.category(title: Int) =
        PreferenceCategory(requireContext()).also {
            it.setTitle(title)
            it.isIconSpaceReserved = false
            addPreference(it)
        }

    private fun PreferenceGroup.feature(feature: String, title: Int) =
        PrimarySwitchPreference(requireContext()).also {
            it.configure(feature, title)
            it.intent = featureIntent(feature)
            addPreference(it)
        }

    private fun PreferenceGroup.action(key: String, title: Int, action: () -> Unit) =
        Preference(requireContext()).also {
            it.configure(key, title)
            it.setOnPreferenceClickListener {
                action()
                true
            }
            addPreference(it)
        }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(R.string.app_name)
        controller.addObserver(observer)
        preview.setResumed(true)
    }

    override fun onPause() {
        preview.setResumed(false)
        brightnessSlider?.let { slider ->
            slider.removeCallbacks(updateBrightness)
            controller.setAutoBrightness(slider.value / 100f)
        }
        brightnessSlider = null
        controller.clearTemporaryAutoBrightness()
        controller.removeObserver(observer)
        controller.cancelPreview()
        super.onPause()
    }

    override fun onDestroyView() {
        preview.release()
        super.onDestroyView()
    }

    private fun render(state: AwLightController.Snapshot) {
        if (!::automatic.isInitialized || !isAdded) return
        val preferences = state.preferences
        preview.setHaloEnabled(preferences.autoEnabled)
        automatic.isChecked = preferences.autoEnabled
        automatic.isEnabled = state.canEdit
        schedule.summary =
            if (preferences.scheduleEnabled) {
                val context = requireContext()
                val start =
                    RingScheduleSettingsFragment.formatTime(
                        context,
                        preferences.scheduleStartMinute,
                    )
                val end =
                    RingScheduleSettingsFragment.formatTime(context, preferences.scheduleEndMinute)
                "$start – $end"
            } else {
                getString(R.string.enable_always)
            }
        schedule.isEnabled = state.canEdit
        disableInPowerSave.isChecked = preferences.disableInPowerSave
        disableInPowerSave.isEnabled = state.canEdit
        disableWhenFaceUp.isChecked = preferences.disableWhenFaceUp
        disableWhenFaceUp.isEnabled =
            state.canEdit && (state.postureSupported || preferences.disableWhenFaceUp)
        if (brightnessSlider == null) brightness.setValue(Math.round(state.autoBrightness * 100))
        val canConfigureEffects = state.canEdit && preferences.autoEnabled
        brightness.isEnabled = canConfigureEffects
        charging.setChecked(preferences.chargingEnabled)
        reverseCharging.isChecked = preferences.reverseChargingEnabled
        reverseCharging.isEnabled = canConfigureEffects
        calls.setChecked(preferences.callsEnabled)
        notifications.setChecked(preferences.notificationsEnabled)
        volume.setChecked(preferences.volumeEnabled)
        music.setChecked(preferences.musicEnabled)
        for (preference in arrayOf(charging, calls, notifications, volume, music)) {
            preference.isEnabled = canConfigureEffects
            preference.setSwitchEnabled(canConfigureEffects)
        }
        val canPreview =
            state.canEdit &&
                state.preferencesValid &&
                state.connected &&
                !state.safetyBlocked &&
                !state.powerSaveBlocked
        fireworks.isEnabled = canPreview
        weather.isEnabled = canPreview
        letter.isEnabled = canPreview
    }

    private fun preview(effect: Int, letter: Int) {
        controller.startPreview(effect, 0xffffff, letter, 0)
    }

    private fun chooseWeather() {
        val entries = Array(WEATHER_NAMES.size) { getString(WEATHER_NAMES[it]) }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.weather_effect)
            .setItems(entries) { _, which -> preview(WEATHER_EFFECTS[which], 0) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseLetter() {
        val letters = Array(26) { ('A' + it).toString() }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.letter_effect)
            .setItems(letters) { _, which -> preview(62, 'A'.code + which) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private companion object {
        val WEATHER_NAMES =
            intArrayOf(
                R.string.weather_sunny,
                R.string.weather_cloudy,
                R.string.weather_overcast,
                R.string.weather_rain,
                R.string.weather_snow,
                R.string.weather_thunder,
            )
        val WEATHER_EFFECTS = intArrayOf(51, 52, 53, 55, 54, 69)
    }
}
