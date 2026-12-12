/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.manager

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.service.notification.ScheduleCalendar
import android.service.notification.ZenModeConfig.ScheduleInfo
import java.util.TimeZone
import org.meizu.awlight.ScheduleReceiver
import org.meizu.awlight.utils.LightPreferences

internal class AutomaticLightSchedule(context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val boundary =
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ScheduleReceiver::class.java).setAction(ScheduleReceiver.ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    private val calendar = ScheduleCalendar()
    private var start = -1
    private var end = -1
    private var permissionKnown = false
    private var dirty = true
    private var enabled = false
    private var exactAlarmsAllowed = false
    private var failed = false
    private var next = 0L

    fun refresh() {
        val allowed =
            try {
                alarms?.canScheduleExactAlarms() == true
            } catch (_: RuntimeException) {
                false
            }
        dirty = dirty || !permissionKnown || exactAlarmsAllowed != allowed || failed
        exactAlarmsAllowed = allowed
        permissionKnown = true
    }

    fun timeChanged() {
        dirty = true
    }

    fun update(automaticOwner: Boolean, values: LightPreferences.Values) {
        val enable = automaticOwner && values.scheduleEnabled
        if (!permissionKnown || (enable && !enabled)) refresh()
        val changed =
            dirty ||
                enabled != enable ||
                start != values.scheduleStartMinute ||
                end != values.scheduleEndMinute
        val now = System.currentTimeMillis()
        if (!changed && (failed || next == 0L || next > now)) return
        if (changed) {
            val info =
                ScheduleInfo().apply {
                    days = intArrayOf(1, 2, 3, 4, 5, 6, 7)
                    startHour = values.scheduleStartMinute / 60
                    startMinute = values.scheduleStartMinute % 60
                    endHour = values.scheduleEndMinute / 60
                    endMinute = values.scheduleEndMinute % 60
                }
            calendar.setTimeZone(TimeZone.getDefault())
            calendar.setSchedule(info)
        }
        enabled = enable
        start = values.scheduleStartMinute
        end = values.scheduleEndMinute
        dirty = false
        val nextBoundary =
            if (enabled && exactAlarmsAllowed && start != end) {
                calendar.getNextChangeTime(now)
            } else {
                0L
            }
        if (!changed && nextBoundary == next) return
        next = nextBoundary
        failed =
            try {
                if (next == 0L) {
                    alarms?.cancel(boundary)
                } else {
                    alarms?.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, boundary)
                }
                false
            } catch (_: RuntimeException) {
                true
            }
    }

    fun isAllowed(): Boolean =
        !enabled ||
            (exactAlarmsAllowed &&
                !failed &&
                (start == end || calendar.isInSchedule(System.currentTimeMillis())))

    fun exactAlarmsAllowed(): Boolean = exactAlarmsAllowed

    fun nextBoundary(): Long = next

    fun failed(): Boolean = failed
}
