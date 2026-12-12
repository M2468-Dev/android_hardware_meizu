/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.settings

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.android.settingslib.widget.MainSwitchPreference
import com.android.settingslib.widget.SelectorWithWidgetPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import org.meizu.awlight.AwLightApplication
import org.meizu.awlight.AwLightNotificationService
import org.meizu.awlight.AwLightSettingsActivity
import org.meizu.awlight.R
import org.meizu.awlight.manager.AwLightController
import org.meizu.awlight.preference.LightColorPreference
import org.meizu.awlight.preference.StockPreviewPreference
import org.meizu.awlight.utils.LightPreferences

class RingEffectSettingsFragment : SettingsBasePreferenceFragment() {
    private lateinit var controller: AwLightController
    private lateinit var preview: StockPreviewPreference
    private var charging = false
    private var notifications = false
    private var music = false
    private var titleRes = 0
    private lateinit var enabled: MainSwitchPreference
    private lateinit var color: LightColorPreference
    private lateinit var access: Preference
    private var apps: Preference? = null
    private lateinit var always: SelectorWithWidgetPreference
    private lateinit var whenMoved: SelectorWithWidgetPreference
    private val observer = AwLightController.Observer(::render)
    private val audioPermission =
        registerForActivityResult(RequestPermission()) { granted ->
            controller.setMusicEnabled(granted)
            render(controller.snapshot)
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val feature = requireArguments().getString(AwLightSettingsActivity.EXTRA_FEATURE)
        charging = feature == "charging"
        notifications = feature == "notifications"
        music = feature == "music"
        titleRes =
            when {
                charging -> R.string.charging_light_effect
                notifications -> R.string.notification_light_effect
                music -> R.string.music_light_effect
                feature == "volume" && resources.getBoolean(R.bool.config_segmented_ring) ->
                    R.string.volume_adjust_light_effect
                else -> {
                    requireActivity().finish()
                    return
                }
            }
        val context = requireContext()
        controller = AwLightApplication.controller(context)
        val screen = preferenceManager.createPreferenceScreen(context)
        preferenceScreen = screen

        preview = StockPreviewPreference(context)
        if (!notifications) {
            preview.setAsset(
                when {
                    charging -> "charging/charge.json"
                    music -> "music/music.json"
                    else -> "volume/volume.json"
                }
            )
        }
        preview.setSummary(
            when {
                charging -> R.string.charging_light_effect_tip
                notifications -> R.string.notification_light_effect_tip
                music -> R.string.music_light_effect_tip
                else -> R.string.volume_adjust_light_effect_tip
            }
        )
        screen.addPreference(preview)

        enabled =
            MainSwitchPreference(context).apply {
                configure("enabled", titleRes)
                setOnPreferenceChangeListener { _, value ->
                    if (value !is Boolean) return@setOnPreferenceChangeListener false
                    val permission = Manifest.permission.RECORD_AUDIO
                    if (
                        music &&
                            value &&
                            context.checkSelfPermission(permission) !=
                                PackageManager.PERMISSION_GRANTED
                    ) {
                        audioPermission.launch(permission)
                        return@setOnPreferenceChangeListener false
                    }
                    when {
                        charging -> controller.setChargingEnabled(value)
                        notifications -> controller.setNotificationsEnabled(value)
                        music -> controller.setMusicEnabled(value)
                        else -> controller.setVolumeEnabled(value)
                    }
                    true
                }
            }
        screen.addPreference(enabled)

        if (charging) {
            val display =
                PreferenceCategory(context).apply {
                    setTitle(R.string.charging_light_effect_display)
                }
            screen.addPreference(display)
            always =
                SelectorWithWidgetPreference(context, false).apply {
                    configure("show_always", R.string.show_always)
                    setOnClickListener { if (!it.isChecked) controller.setChargingWhenMoved(false) }
                }
            display.addPreference(always)
            whenMoved =
                SelectorWithWidgetPreference(context, false).apply {
                    configure("shown_when_moved", R.string.shown_when_moved)
                    setOnClickListener { if (!it.isChecked) controller.setChargingWhenMoved(true) }
                }
            display.addPreference(whenMoved)
        }

        if (notifications) {
            access =
                Preference(context).apply {
                    configure("access", R.string.notification_access)
                    setOnPreferenceClickListener {
                        openAccess()
                        true
                    }
                }
            screen.addPreference(access)
        }
        if (notifications || music) {
            val appsFeature = if (music) "music_apps" else "notification_apps"
            apps =
                Preference(context)
                    .apply {
                        configure(appsFeature, R.string.supported_applications)
                        intent =
                            Intent(context, AwLightSettingsActivity::class.java)
                                .putExtra(AwLightSettingsActivity.EXTRA_FEATURE, appsFeature)
                    }
                    .also { screen.addPreference(it) }
        }
        if (notifications) {
            val colors = PreferenceCategory(context).apply { setTitle(R.string.light_color) }
            screen.addPreference(colors)
            color =
                LightColorPreference(context).apply {
                    key = "notification_color"
                    isIconSpaceReserved = false
                    setOnPreferenceChangeListener { _, value ->
                        if (value !is Int || !LightPreferences.isNotificationColor(value)) {
                            return@setOnPreferenceChangeListener false
                        }
                        controller.setNotificationColor(value)
                        true
                    }
                }
            colors.addPreference(color)
        }
        render(controller.snapshot)
    }

    override fun onResume() {
        super.onResume()
        if (!::controller.isInitialized) return
        requireActivity().setTitle(titleRes)
        controller.addObserver(observer)
        preview.setResumed(true)
    }

    override fun onPause() {
        if (::controller.isInitialized) {
            preview.setResumed(false)
            controller.removeObserver(observer)
            controller.cancelPreview()
        }
        super.onPause()
    }

    override fun onDestroyView() {
        if (::preview.isInitialized) preview.release()
        super.onDestroyView()
    }

    private fun render(state: AwLightController.Snapshot) {
        if (!::enabled.isInitialized || !isAdded) return
        val preferences = state.preferences
        val active =
            when {
                charging -> preferences.chargingEnabled
                notifications -> preferences.notificationsEnabled
                music -> preferences.musicEnabled
                else -> preferences.volumeEnabled
            }
        enabled.isChecked = active
        enabled.isEnabled = state.canEdit
        if (charging) {
            always.isChecked = !preferences.chargingWhenMoved
            whenMoved.isChecked = preferences.chargingWhenMoved
            always.isEnabled = state.canEdit && active
            whenMoved.isEnabled = state.canEdit && active && state.motionSupported
        }
        apps?.isEnabled = state.canEdit && active
        if (notifications) {
            preview.setColorAsset("notification/message_", preferences.notificationColor)
            color.setValue(preferences.notificationColor)
            color.isEnabled = state.canEdit && active
            val manager = requireContext().getSystemService(NotificationManager::class.java)
            val granted =
                manager?.isNotificationListenerAccessGranted(notificationService()) == true
            access.setSummary(
                if (granted) R.string.notification_access_granted
                else R.string.notification_access_missing
            )
            access.isEnabled = state.canEdit
        }
    }

    private fun notificationService() =
        ComponentName(requireContext(), AwLightNotificationService::class.java)

    private fun openAccess() {
        val intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    notificationService().flattenToString(),
                )
        if (intent.resolveActivity(requireContext().packageManager) != null) startActivity(intent)
    }
}
