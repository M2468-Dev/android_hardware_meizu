/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.utils

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import java.io.File
import java.util.Collections
import org.meizu.awlight.R

class LightPreferences(context: Context) {
    @ConsistentCopyVisibility
    data class Values
    private constructor(
        val autoEnabled: Boolean,
        val disableInPowerSave: Boolean = true,
        val disableWhenFaceUp: Boolean = true,
        val autoBrightness: Float = 1f,
        val chargingEnabled: Boolean = true,
        val reverseChargingEnabled: Boolean = true,
        val notificationsEnabled: Boolean = true,
        val notificationColor: Int = 0xffffff,
        val manualEffect: Int = 47,
        val manualColor: Int = 0x007fff,
        val manualBrightness: Float = 0.5f,
        val scheduleEnabled: Boolean = false,
        val scheduleStartMinute: Int = 480,
        val scheduleEndMinute: Int = 1320,
        val chargingWhenMoved: Boolean = false,
        val volumeEnabled: Boolean = false,
        val musicEnabled: Boolean = false,
        val musicAllowedPackages: Set<String> = DEFAULT_MUSIC_PACKAGES,
        val notificationBlockedPackages: Set<String> = emptySet(),
        val callsEnabled: Boolean = false,
        val callColor: Int = 0xffffff,
        val callRhythm: Boolean = false,
    ) {
        init {
            require(
                isNotificationColor(notificationColor) &&
                    isNotificationColor(callColor) &&
                    isManualEffect(manualEffect) &&
                    isColor(manualColor) &&
                    isBrightness(manualBrightness) &&
                    isBrightness(autoBrightness) &&
                    isMinuteOfDay(scheduleStartMinute) &&
                    isMinuteOfDay(scheduleEndMinute) &&
                    validPackages(notificationBlockedPackages) &&
                    validPackages(musicAllowedPackages)
            ) {
                "Invalid light preferences"
            }
        }

        fun buildUpon() = Builder(this)

        fun isNotificationPackageAllowed(packageName: String): Boolean =
            packageName !in notificationBlockedPackages

        class Builder(values: Values = defaults(true)) {
            var autoEnabled = values.autoEnabled
            var disableInPowerSave = values.disableInPowerSave
            var disableWhenFaceUp = values.disableWhenFaceUp
            var autoBrightness = values.autoBrightness
            var chargingEnabled = values.chargingEnabled
            var reverseChargingEnabled = values.reverseChargingEnabled
            var notificationsEnabled = values.notificationsEnabled
            var notificationColor = values.notificationColor
            var manualEffect = values.manualEffect
            var manualColor = values.manualColor
            var manualBrightness = values.manualBrightness
            var scheduleEnabled = values.scheduleEnabled
            var scheduleStartMinute = values.scheduleStartMinute
            var scheduleEndMinute = values.scheduleEndMinute
            var chargingWhenMoved = values.chargingWhenMoved
            var volumeEnabled = values.volumeEnabled
            var musicEnabled = values.musicEnabled
            val musicAllowedPackages = values.musicAllowedPackages.toMutableSet()
            var notificationBlockedPackages = values.notificationBlockedPackages.toMutableSet()
            var callsEnabled = values.callsEnabled
            var callColor = values.callColor
            var callRhythm = values.callRhythm

            fun build() =
                Values(
                    autoEnabled = autoEnabled,
                    disableInPowerSave = disableInPowerSave,
                    disableWhenFaceUp = disableWhenFaceUp,
                    autoBrightness = autoBrightness,
                    chargingEnabled = chargingEnabled,
                    reverseChargingEnabled = reverseChargingEnabled,
                    notificationsEnabled = notificationsEnabled,
                    notificationColor = notificationColor,
                    manualEffect = manualEffect,
                    manualColor = manualColor,
                    manualBrightness = manualBrightness,
                    scheduleEnabled = scheduleEnabled,
                    scheduleStartMinute = scheduleStartMinute,
                    scheduleEndMinute = scheduleEndMinute,
                    chargingWhenMoved = chargingWhenMoved,
                    volumeEnabled = volumeEnabled,
                    musicEnabled = musicEnabled,
                    musicAllowedPackages =
                        Collections.unmodifiableSet(HashSet(musicAllowedPackages)),
                    notificationBlockedPackages =
                        Collections.unmodifiableSet(HashSet(notificationBlockedPackages)),
                    callsEnabled = callsEnabled,
                    callColor = callColor,
                    callRhythm = callRhythm,
                )
        }

        companion object {
            fun defaults(autoEnabled: Boolean) = Values(autoEnabled)
        }
    }

    data class Loaded(val values: Values, val valid: Boolean)

    private val storage = context.createDeviceProtectedStorageContext()

    fun load(): Loaded {
        try {
            val path = storage.getSharedPreferencesPath(NAME)
            val existed = path.exists() || File(path.path + ".bak").exists()
            val data = preferences().all
            var values = decode(data, existed) ?: return invalid()
            if (!storage.resources.getBoolean(R.bool.config_segmented_ring)) {
                values =
                    values
                        .buildUpon()
                        .apply {
                            if (manualEffect == 67) manualEffect = 32
                            volumeEnabled = false
                        }
                        .build()
            }
            // Freeze the v10 selection before another install can change its interpretation.
            if (data[VERSION] == 10 && !save(values)) return invalid()
            return Loaded(values, true)
        } catch (_: RuntimeException) {
            return invalid()
        }
    }

    private fun decode(data: Map<String, *>, existed: Boolean): Values? {
        if (!existed && data.isEmpty()) return Values.defaults(true)
        val version = data[VERSION] as? Int ?: return null
        if (version !in 1..CURRENT_VERSION) return null

        val builder = Values.Builder()
        with(builder) {
            autoEnabled = data[AUTO] as? Boolean ?: return null
            chargingEnabled = data[CHARGING] as? Boolean ?: return null
            notificationsEnabled = data[NOTIFICATIONS] as? Boolean ?: return null
            notificationColor = data[NOTIFICATION_COLOR] as? Int ?: return null
            manualEffect = data[MANUAL_EFFECT] as? Int ?: return null
            manualColor = data[MANUAL_COLOR] as? Int ?: return null
            manualBrightness = data[MANUAL_BRIGHTNESS] as? Float ?: return null
            if (version >= 2) autoBrightness = data[AUTO_BRIGHTNESS] as? Float ?: return null
            if (version >= 3) {
                scheduleEnabled = data[SCHEDULE] as? Boolean ?: return null
                scheduleStartMinute = data[SCHEDULE_START] as? Int ?: return null
                scheduleEndMinute = data[SCHEDULE_END] as? Int ?: return null
                chargingWhenMoved = data[CHARGING_WHEN_MOVED] as? Boolean ?: return null
                volumeEnabled = data[VOLUME] as? Boolean ?: return null
                notificationBlockedPackages =
                    readPackages(data[NOTIFICATION_BLOCKED_PACKAGES]) ?: return null
            }
            if (version >= 4) {
                callsEnabled = data[CALLS] as? Boolean ?: return null
                callColor = data[CALL_COLOR] as? Int ?: return null
                callRhythm = data[CALL_RHYTHM] as? Boolean ?: return null
            }
            reverseChargingEnabled =
                if (version >= 5) {
                    data[REVERSE_CHARGING] as? Boolean ?: return null
                } else {
                    chargingEnabled
                }
            if (version >= 6) musicEnabled = data[MUSIC] as? Boolean ?: return null
            if (version >= 8)
                disableInPowerSave = data[DISABLE_IN_POWER_SAVE] as? Boolean ?: return null
            if (version >= 9)
                disableWhenFaceUp = data[DISABLE_WHEN_FACE_UP] as? Boolean ?: return null
            if (version == 10) {
                val blocked = readPackages(data[MUSIC_BLOCKED_PACKAGES]) ?: return null
                if (!validPackages(blocked)) return null
                if (blocked.isNotEmpty()) {
                    // v10 stored opt-outs only. Keep the effective choices of installed apps.
                    val flags =
                        PackageManager.MATCH_DIRECT_BOOT_AWARE or
                            PackageManager.MATCH_DIRECT_BOOT_UNAWARE
                    for (app in storage.packageManager.getInstalledApplications(flags)) {
                        if (!app.isResourceOverlay && isPackageName(app.packageName)) {
                            musicAllowedPackages.add(app.packageName)
                        }
                    }
                    musicAllowedPackages.removeAll(blocked)
                }
            } else if (version >= 11) {
                musicAllowedPackages.clear()
                musicAllowedPackages.addAll(
                    readPackages(data[MUSIC_ALLOWED_PACKAGES]) ?: return null
                )
            }
        }
        return builder.build()
    }

    fun save(values: Values?): Boolean {
        if (values == null) return false
        return try {
            preferences()
                .edit()
                .clear()
                .putInt(VERSION, CURRENT_VERSION)
                .putBoolean(AUTO, values.autoEnabled)
                .putBoolean(DISABLE_IN_POWER_SAVE, values.disableInPowerSave)
                .putBoolean(DISABLE_WHEN_FACE_UP, values.disableWhenFaceUp)
                .putFloat(AUTO_BRIGHTNESS, values.autoBrightness)
                .putBoolean(CHARGING, values.chargingEnabled)
                .putBoolean(REVERSE_CHARGING, values.reverseChargingEnabled)
                .putBoolean(NOTIFICATIONS, values.notificationsEnabled)
                .putInt(NOTIFICATION_COLOR, values.notificationColor)
                .putInt(MANUAL_EFFECT, values.manualEffect)
                .putInt(MANUAL_COLOR, values.manualColor)
                .putFloat(MANUAL_BRIGHTNESS, values.manualBrightness)
                .putBoolean(SCHEDULE, values.scheduleEnabled)
                .putInt(SCHEDULE_START, values.scheduleStartMinute)
                .putInt(SCHEDULE_END, values.scheduleEndMinute)
                .putBoolean(CHARGING_WHEN_MOVED, values.chargingWhenMoved)
                .putBoolean(VOLUME, values.volumeEnabled)
                .putBoolean(MUSIC, values.musicEnabled)
                .putStringSet(MUSIC_ALLOWED_PACKAGES, values.musicAllowedPackages)
                .putBoolean(CALLS, values.callsEnabled)
                .putInt(CALL_COLOR, values.callColor)
                .putBoolean(CALL_RHYTHM, values.callRhythm)
                .putStringSet(
                    NOTIFICATION_BLOCKED_PACKAGES,
                    HashSet(values.notificationBlockedPackages),
                )
                .commit()
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun preferences(): SharedPreferences =
        storage.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    private fun invalid() = Loaded(Values.defaults(false), false)

    companion object {
        val COLOR_PRESETS =
            intArrayOf(
                0xffffff,
                0x7f0000,
                0x007f00,
                0x007fff,
                0xff1f00,
                0xff7f00,
                0x7f001f,
                0x1f3f00,
                0x3fffff,
                0x7f007f,
            )
        val MANUAL_EFFECTS = intArrayOf(47, 32, 67)

        // MusicLightAppSettingsFetcher in Flyme 12 Settings lists these across its two regions.
        private val DEFAULT_MUSIC_PACKAGES =
            Collections.unmodifiableSet(
                setOf(
                    "com.meizu.media.music",
                    "com.tencent.qqmusic",
                    "com.netease.cloudmusic",
                    "com.kugou.android",
                    "com.kugou.android.lite",
                    "cn.kuwo.player",
                    "com.tencent.karaoke",
                    "com.changba",
                    "com.apple.android.music",
                    "com.luna.music",
                    "cmccwm.mobilemusic",
                    "cn.wenyu.bodian",
                    "com.salt.music",
                    "com.spotify.music",
                    "com.tencent.ibg.joox",
                )
            )

        private const val CURRENT_VERSION = 12
        private const val NAME = "aw_light"
        private const val VERSION = "version"
        private const val AUTO = "auto_enabled"
        private const val DISABLE_IN_POWER_SAVE = "disable_in_power_save"
        private const val DISABLE_WHEN_FACE_UP = "disable_when_face_up"
        private const val AUTO_BRIGHTNESS = "auto_brightness"
        private const val CHARGING = "charging_enabled"
        private const val REVERSE_CHARGING = "reverse_charging_enabled"
        private const val NOTIFICATIONS = "notifications_enabled"
        private const val NOTIFICATION_COLOR = "notification_color"
        private const val MANUAL_EFFECT = "manual_effect"
        private const val MANUAL_COLOR = "manual_color"
        private const val MANUAL_BRIGHTNESS = "manual_brightness"
        private const val SCHEDULE = "schedule_enabled"
        private const val SCHEDULE_START = "schedule_start_minute"
        private const val SCHEDULE_END = "schedule_end_minute"
        private const val CHARGING_WHEN_MOVED = "charging_when_moved"
        private const val VOLUME = "volume_enabled"
        private const val MUSIC = "music_enabled"
        private const val MUSIC_BLOCKED_PACKAGES = "music_blocked_packages"
        private const val MUSIC_ALLOWED_PACKAGES = "music_allowed_packages"
        private const val NOTIFICATION_BLOCKED_PACKAGES = "notification_blocked_packages"
        private const val CALLS = "calls_enabled"
        private const val CALL_COLOR = "call_color"
        private const val CALL_RHYTHM = "call_rhythm"

        private fun validPackages(packages: Set<*>): Boolean =
            packages.all { it is String && isPackageName(it) }

        private fun readPackages(stored: Any?): MutableSet<String>? {
            if (stored !is Set<*>) return null
            val result = mutableSetOf<String>()
            for (entry in stored) result.add(entry as? String ?: return null)
            return result
        }

        fun isPackageName(name: String?): Boolean {
            if (name == "android") return true
            if (name.isNullOrEmpty() || name.length > 223) return false
            var start = true
            var separator = false
            for (c in name) {
                when (c) {
                    '.' -> {
                        if (start) return false
                        start = true
                        separator = true
                    }
                    in 'a'..'z',
                    in 'A'..'Z' -> start = false
                    in '0'..'9',
                    '_' -> if (start) return false
                    else -> return false
                }
            }
            return separator && !start
        }

        fun isMinuteOfDay(minute: Int): Boolean = minute in 0 until 1440

        fun isNotificationColor(color: Int): Boolean = color in COLOR_PRESETS

        fun isManualEffect(effect: Int): Boolean = effect in MANUAL_EFFECTS

        fun isColor(color: Int): Boolean = color in 0..0xffffff

        fun isBrightness(brightness: Float): Boolean = brightness.isFinite() && brightness in 0f..1f
    }
}
