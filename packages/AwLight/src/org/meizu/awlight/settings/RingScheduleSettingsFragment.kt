/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.settings

import android.app.TimePickerDialog
import android.content.Context
import android.os.Bundle
import android.text.format.DateFormat
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.android.settingslib.widget.SelectorWithWidgetPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import java.util.Calendar
import org.meizu.awlight.AwLightApplication
import org.meizu.awlight.R
import org.meizu.awlight.manager.AwLightController

class RingScheduleSettingsFragment : SettingsBasePreferenceFragment() {
    private lateinit var controller: AwLightController
    private lateinit var always: SelectorWithWidgetPreference
    private lateinit var scheduled: SelectorWithWidgetPreference
    private lateinit var times: PreferenceCategory
    private lateinit var start: Preference
    private lateinit var end: Preference
    private var picker: TimePickerDialog? = null
    private val observer = AwLightController.Observer(::render)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        controller = AwLightApplication.controller(context)
        val screen = preferenceManager.createPreferenceScreen(context)
        preferenceScreen = screen
        always =
            SelectorWithWidgetPreference(context, false).apply {
                configure("always", R.string.enable_always)
                setOnClickListener { if (!it.isChecked) controller.setScheduleEnabled(false) }
            }
        screen.addPreference(always)
        scheduled =
            SelectorWithWidgetPreference(context, false).apply {
                configure("scheduled", R.string.enable_scheduled)
                setOnClickListener { if (!it.isChecked) controller.setScheduleEnabled(true) }
            }
        screen.addPreference(scheduled)
        times = PreferenceCategory(context)
        screen.addPreference(times)
        start = timePreference("start", R.string.start_time, true)
        end = timePreference("end", R.string.end_time, false)
        render(controller.snapshot)
    }

    private fun timePreference(key: String, title: Int, isStart: Boolean): Preference {
        val preference = Preference(requireContext())
        preference.configure(key, title)
        preference.setOnPreferenceClickListener {
            val values = controller.snapshot.preferences
            val minute = if (isStart) values.scheduleStartMinute else values.scheduleEndMinute
            val dialog =
                TimePickerDialog(
                    requireContext(),
                    { _, hour, minutes ->
                        if (isStart) controller.setScheduleStartMinute(hour * 60 + minutes)
                        else controller.setScheduleEndMinute(hour * 60 + minutes)
                    },
                    minute / 60,
                    minute % 60,
                    DateFormat.is24HourFormat(requireContext()),
                )
            dialog.setTitle(title)
            dialog.setOnDismissListener { if (picker === dialog) picker = null }
            picker?.dismiss()
            picker = dialog
            dialog.show()
            true
        }
        times.addPreference(preference)
        return preference
    }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(R.string.remind_light_effect_enable_period)
        controller.addObserver(observer)
    }

    override fun onPause() {
        picker?.dismiss()
        picker = null
        controller.removeObserver(observer)
        super.onPause()
    }

    private fun render(state: AwLightController.Snapshot) {
        if (!::always.isInitialized || !isAdded) return
        val values = state.preferences
        val canSchedule = state.canEdit && state.exactAlarmsAllowed
        always.isChecked = !values.scheduleEnabled
        scheduled.isChecked = values.scheduleEnabled
        always.isEnabled = state.canEdit
        scheduled.isEnabled = canSchedule
        times.isVisible = values.scheduleEnabled
        start.isEnabled = canSchedule
        end.isEnabled = canSchedule
        start.summary = formatTime(requireContext(), values.scheduleStartMinute)
        end.summary = formatTime(requireContext(), values.scheduleEndMinute)
    }

    companion object {
        fun formatTime(context: Context, minute: Int): String {
            val time =
                Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, minute / 60)
                    set(Calendar.MINUTE, minute % 60)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
            return DateFormat.getTimeFormat(context).format(time.time)
        }
    }
}
