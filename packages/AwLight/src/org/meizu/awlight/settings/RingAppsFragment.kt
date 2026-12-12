/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.settings

import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import java.text.Collator
import java.util.concurrent.Executors
import org.meizu.awlight.AwLightApplication
import org.meizu.awlight.AwLightSettingsActivity
import org.meizu.awlight.R
import org.meizu.awlight.manager.AwLightController

class RingAppsFragment : SettingsBasePreferenceFragment() {
    private val loader = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val apps = linkedMapOf<String, SwitchPreferenceCompat>()
    private val observer = AwLightController.Observer(::render)
    private lateinit var controller: AwLightController
    private var music = false
    private lateinit var selectAll: SwitchPreferenceCompat
    private lateinit var allowed: PreferenceCategory
    private lateinit var blocked: PreferenceCategory
    private var shownPackages: Set<String>? = null
    private var destroyed = false

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        music = requireArguments().getString(AwLightSettingsActivity.EXTRA_FEATURE) == "music_apps"
        val context = requireContext()
        controller = AwLightApplication.controller(context)
        val screen = preferenceManager.createPreferenceScreen(context)
        preferenceScreen = screen
        selectAll =
            SwitchPreferenceCompat(context).apply {
                configure("select_all", R.string.select_all)
                isEnabled = false
                setOnPreferenceChangeListener { _, value ->
                    if (value !is Boolean || apps.isEmpty() || !controller.snapshot.canEdit) {
                        return@setOnPreferenceChangeListener false
                    }
                    setPackagesAllowed(apps.keys, value)
                    true
                }
            }
        screen.addPreference(selectAll)
        screen.addPreference(
            Preference(context).apply {
                setTitle(com.android.internal.R.string.loading)
                isSelectable = false
            }
        )
        val application = context.applicationContext
        loader.execute {
            val entries = loadApplications(application, music)
            main.post { if (!destroyed && isAdded) showApplications(entries) }
        }
    }

    private fun loadApplications(context: Context, includeDisabled: Boolean): List<AppEntry> {
        val packages = context.packageManager
        val entries = mutableListOf<AppEntry>()
        try {
            for (info in packages.getInstalledApplications(0)) {
                if (Thread.currentThread().isInterrupted) return entries
                if ((!info.enabled && !includeDisabled) || info.isResourceOverlay) continue
                try {
                    entries.add(
                        AppEntry(
                            info.packageName,
                            info.loadLabel(packages).toString(),
                            info.loadIcon(packages),
                        )
                    )
                } catch (_: RuntimeException) {
                    // Packages can be removed while this list is loading.
                }
            }
            val collator = Collator.getInstance(context.resources.configuration.locales[0])
            entries.sortWith { first, second ->
                val order = collator.compare(first.label, second.label)
                if (order != 0) order else first.packageName.compareTo(second.packageName)
            }
        } catch (_: RuntimeException) {
            entries.clear()
        }
        return entries
    }

    private fun showApplications(entries: List<AppEntry>) {
        val context = requireContext()
        val screen = checkNotNull(preferenceScreen)
        screen.removeAll()
        apps.clear()
        shownPackages = null
        screen.addPreference(selectAll)
        allowed = PreferenceCategory(context).apply { setTitle(R.string.enabled) }
        blocked = PreferenceCategory(context).apply { setTitle(R.string.disabled) }
        screen.addPreference(allowed)
        screen.addPreference(blocked)
        for (entry in entries) {
            apps[entry.packageName] =
                SwitchPreferenceCompat(context).apply {
                    key = entry.packageName
                    title = entry.label
                    icon = entry.icon
                    isPersistent = false
                    order = apps.size
                    setOnPreferenceChangeListener { _, value ->
                        if (value !is Boolean) return@setOnPreferenceChangeListener false
                        setPackagesAllowed(setOf(entry.packageName), value)
                        true
                    }
                }
        }
        if (entries.isEmpty()) {
            screen.addPreference(
                Preference(context).apply {
                    setTitle(R.string.no_applications)
                    isSelectable = false
                }
            )
        }
        render(controller.snapshot)
    }

    private fun setPackagesAllowed(packages: Set<String>, allowed: Boolean) {
        if (music) controller.setMusicPackagesAllowed(packages, allowed)
        else controller.setNotificationPackagesAllowed(packages, allowed)
    }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(R.string.supported_applications)
        controller.addObserver(observer)
    }

    override fun onPause() {
        controller.removeObserver(observer)
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        loader.shutdownNow()
        super.onDestroy()
    }

    private fun render(state: AwLightController.Snapshot) {
        if (!::allowed.isInitialized || destroyed || !isAdded) return
        val packages =
            if (music) state.preferences.musicAllowedPackages
            else state.preferences.notificationBlockedPackages
        val list =
            if (shownPackages != null && packages != shownPackages && view != null) listView
            else null
        val layout = list?.layoutManager
        val position = layout?.onSaveInstanceState()
        var allAllowed = apps.isNotEmpty()
        for ((packageName, row) in apps) {
            val isAllowed =
                if (music) packageName in packages
                else state.preferences.isNotificationPackageAllowed(packageName)
            val target = if (isAllowed) allowed else blocked
            if (row.parent !== target) {
                row.parent?.removePreference(row)
                target.addPreference(row)
            }
            row.isChecked = isAllowed
            row.isEnabled = state.canEdit
            allAllowed = allAllowed && isAllowed
        }
        allowed.isVisible = allowed.preferenceCount != 0
        blocked.isVisible = blocked.preferenceCount != 0
        shownPackages = packages
        if (position != null) {
            list.post {
                if (view != null && listView === list && list.layoutManager === layout) {
                    layout.onRestoreInstanceState(position)
                }
            }
        }
        selectAll.isChecked = allAllowed
        selectAll.isEnabled = state.canEdit && apps.isNotEmpty()
    }

    private class AppEntry(val packageName: String, val label: String, val icon: Drawable)
}
