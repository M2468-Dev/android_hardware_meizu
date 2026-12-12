/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.manager

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.RemoteException
import android.os.ServiceManager
import android.os.ServiceSpecificException
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.system.OsConstants
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.roundToInt
import org.meizu.awlight.AwLightTileService
import org.meizu.awlight.R
import org.meizu.awlight.utils.LightPreferences
import org.meizu.awlight.utils.LightPreferences.Values
import org.meizu.awlight.utils.LightPreferences.Values.Builder
import vendor.meizu.hardware.aw_light.IAwLight
import vendor.meizu.hardware.aw_light.IAwLightClient
import vendor.meizu.hardware.aw_light.LightRequest
import vendor.meizu.hardware.aw_light.LightState

class AwLightController(private val context: Context) {
    private companion object {
        const val LIGHT_SERVICE = "android.hardware.light.ILights/default"
        const val CHARGE_LEVEL = 1
        const val CHARGE_CONNECT = 2
        const val CHARGE_STATUS = 3
        const val NOTIFICATION = 4
        const val VOLUME = 5
        const val CALL = 6
        const val REVERSE_CHARGE = 7
        const val MANUAL = 8
        const val PREVIEW = 9
        const val CAMERA = 10
        const val MUSIC = 11
        const val COLOR = 0xffffff
        const val SENSOR_STATIC_DETECT = 65540
        const val SENSOR_POSTURE = 65543
        const val MOTION_POSTURE = 1
        const val MOTION_STATIC = 2
        val RETRY_MS = longArrayOf(0, 250, 1000, 3000, 10000)
    }

    fun interface Observer {
        fun onStateChanged(snapshot: Snapshot)
    }

    data class Snapshot(
        val preferences: Values,
        val preferencesValid: Boolean,
        val connected: Boolean,
        val canEdit: Boolean,
        val canToggleManual: Boolean,
        val motionSupported: Boolean,
        val postureSupported: Boolean,
        val exactAlarmsAllowed: Boolean,
        val powerSaveBlocked: Boolean,
        val autoBrightness: Float,
        val manualRequested: Boolean,
        val manualBrightness: Float,
        val manualActive: Boolean,
        val safetyBlocked: Boolean,
        internal val activeRequestId: Int,
        internal val activeEffect: Int,
        internal val lastError: Int,
    )

    private fun createSnapshot(): Snapshot {
        val own = nativeActive && ownOwner != 0L && ownOwner == nativeOwner
        val activeId = if (own) nativeRequestId else -1
        return Snapshot(
            preferences = values,
            preferencesValid = preferencesValid,
            connected = remote != null,
            canEdit = canEdit(),
            canToggleManual = ownerAllowed() && (manualRequested || newManualAllowed()),
            motionSupported = staticSensor != null && postureSensor != null,
            postureSupported = postureSensor != null,
            exactAlarmsAllowed = schedule?.exactAlarmsAllowed() == true,
            powerSaveBlocked = powerSaveBlocked(),
            autoBrightness = autoBrightness(),
            manualRequested = manualRequested,
            manualBrightness = manualBrightness(),
            manualActive = activeId == MANUAL && manualBrightness() > 0,
            safetyBlocked = safetyBlocked(),
            activeRequestId = activeId,
            activeEffect = if (own) nativeEffect else 0,
            lastError = lastError,
        )
    }

    class Rank private constructor(val key: String, val eligible: Boolean) {
        companion object {
            fun from(key: String, map: NotificationListenerService.RankingMap?): Rank {
                val ranking = NotificationListenerService.Ranking()
                val eligible =
                    map?.getRanking(key, ranking) == true &&
                        ranking.importance >= NotificationManager.IMPORTANCE_DEFAULT &&
                        ranking.matchesInterruptionFilter() &&
                        ranking.suppressedVisualEffects and
                            NotificationManager.Policy.SUPPRESSED_EFFECT_LIGHTS == 0
                return Rank(key, eligible)
            }
        }
    }

    class Notice
    private constructor(
        val key: String,
        val packageName: String,
        private val acceptable: Boolean,
        val onlyOnce: Boolean,
        var ranked: Boolean,
        val incomingCall: Boolean,
    ) {
        fun eligible() = acceptable && ranked

        companion object {
            fun from(
                sbn: StatusBarNotification,
                ranking: NotificationListenerService.RankingMap?,
            ): Notice {
                val notification = sbn.notification
                val user = sbn.user.identifier
                val currentUser = user == UserHandle.myUserId() || user == UserHandle.USER_ALL
                return Notice(
                    sbn.key,
                    sbn.packageName,
                    acceptable =
                        currentUser &&
                            !sbn.isOngoing &&
                            notification.flags and Notification.FLAG_FOREGROUND_SERVICE == 0 &&
                            !notification.isSilent &&
                            !notification.suppressAlertingDueToGrouping(),
                    onlyOnce = notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0,
                    ranked = Rank.from(sbn.key, ranking).eligible,
                    incomingCall =
                        currentUser &&
                            notification.category == Notification.CATEGORY_CALL &&
                            notification.extras?.getInt(Notification.EXTRA_CALL_TYPE, 0) ==
                                Notification.CallStyle.CALL_TYPE_INCOMING,
                )
            }
        }
    }

    private data class Spec(
        val id: Int,
        val effect: Int,
        val progress: Int,
        val priority: Int,
        val timeout: Int,
        val resume: Boolean,
        val generation: Long,
        val color: Int,
        val strength: Float,
        val letter: Int = 0,
        val expires: Long =
            if (timeout == 0) Long.MAX_VALUE else SystemClock.elapsedRealtime() + timeout,
        val amplitude: Int = 0,
    ) {
        // Completion callbacks use object identity to distinguish a renewed request.
        fun withStrength(value: Float) =
            if (strength.compareTo(value) == 0) this else copy(strength = value)

        fun request() =
            LightRequest().also {
                it.effect = effect
                it.color = color
                it.strength = strength
                it.letter = letter
                it.progress = progress
                it.amplitude = amplitude
                it.priority = priority
                it.timeoutMs =
                    if (timeout == 0) 0
                    else (expires - SystemClock.elapsedRealtime()).coerceAtLeast(1).toInt()
                it.resume = resume
            }
    }

    private class Flight(var spec: Spec, var canceling: Boolean = false) {
        // Both clocks use BOOTTIME. A renewed lease cannot expire before this deadline.
        fun isStaleVolumeTimeout(state: LightState) =
            !canceling &&
                spec.id == VOLUME &&
                spec.effect == 49 &&
                !state.active &&
                state.requestId == VOLUME &&
                state.effect == 49 &&
                state.error == OsConstants.ETIMEDOUT &&
                spec.expires > SystemClock.elapsedRealtime()
    }

    private val segmentedRing = context.resources.getBoolean(R.bool.config_segmented_ring)
    private val handler = Handler(HandlerThread("AwLightEvents").apply { start() }.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val power = context.getSystemService(PowerManager::class.java)
    private val users = context.getSystemService(UserManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val cameras = context.getSystemService(CameraManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private var calls: IncomingCallMonitor? = null
    private var callsAvailable = false
    private var ringing = false
    private var ringtone: PlaybackVisualizer? = null
    private var callSample = PlaybackVisualizer.Sample(false, false, 0)
    private var music: PlaybackVisualizer? = null
    private var musicAvailable = false
    private var musicSample = PlaybackVisualizer.Sample(false, false, 0)
    private val reconcilePlayback = Runnable { reconcile(false) }
    private var interruptionFilter = NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    private var camera: CameraLightSession? = null
    private var cameraEvents = 0L
    private var reverse: ReverseChargingMonitor? = null
    private var reverseState = ReverseChargingMonitor.State.UNKNOWN
    private var reversePending = false
    private var reverseGeneration = 0L
    private var reverseDisplays = 0L
    private var schedule: AutomaticLightSchedule? = null
    private var staticSensor: Sensor? = null
    private var postureSensor: Sensor? = null
    private var motionListener: SensorEventListener? = null
    private var motionSensors = 0
    private var registeredMotionSensors = 0
    private var stationary: Boolean? = null
    private var posture = -1
    private var motionEpoch = 0L
    private var motionEvents = 0L
    private var motionDisplays = 0L
    private var motionFailures = 0L
    private var volumeEvents = 0L
    private var volumeProgress = -1
    private val torchStates = hashMapOf<String, Boolean?>()
    private var torchRegistered = false
    private var thermalRegistered = false
    private var safetyReady = false
    private var thermalStatus = PowerManager.THERMAL_STATUS_SHUTDOWN
    private var preferences: LightPreferences? = null
    private var values = Values.defaults(false)
    private var preferencesValid = false
    private var manualRequested = false
    private var temporaryManualBrightness = Float.NaN
    private var temporaryAutoBrightness = Float.NaN
    private var preview: Spec? = null
    private var previewGeneration = 0L
    private var ownOwner = 0L
    private val observers = CopyOnWriteArraySet<Observer>()
    private val notices = hashMapOf<String, Notice>()
    private val pending = hashSetOf<String>()
    private val wanted = hashMapOf<Int, Spec>()
    private val flights = hashMapOf<Int, Flight>()
    private val blocked = hashSetOf<Int>()
    @Volatile private var dump = "AwLight: initializing\n"
    private var ready = false
    private var foreground = false
    private var unlocked = false
    private var managed = false
    private var interactive = true
    private var keyguardLocked = false
    private var powerSave = false
    private var batteryKnown = false
    private var batteryStatus = BatteryManager.BATTERY_STATUS_UNKNOWN
    private var level = 0
    private var chargeGeneration = 0L
    private var connectArmed = false
    private var listenerSession = 0L
    private var listenerReady = false
    private var listenerHints = 0
    private var remote: IAwLight? = null
    private var remoteBinder: IBinder? = null
    private var death: IBinder.DeathRecipient? = null
    private var client: IAwLightClient? = null
    private var clientEpoch = 0L
    private var version = 0
    private var attempts = 0
    private var reconnectScheduled = false
    private val connectTask = Runnable(::connect)
    private var lastError = 0
    private var nativeActive = false
    private var nativeEffect = 0
    private var nativeOwner = 0L
    private var nativeRequestId = -1
    private var posts = 0L
    private var removals = 0L
    private var rankingChanges = 0L
    private var requests = 0L
    private var cancels = 0L
    private var releases = 0L
    private var callbacks = 0L
    private var connectFailures = 0L
    @Volatile
    var snapshot = createSnapshot()
        private set

    private val notifyTask = Runnable(::notifyObservers)

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val action = intent.action
                refreshEnvironment()
                val userAvailable =
                    action == Intent.ACTION_USER_UNLOCKED || action == Intent.ACTION_USER_FOREGROUND
                when (action) {
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED -> schedule?.timeChanged()
                    Intent.ACTION_USER_UNLOCKED,
                    Intent.ACTION_USER_FOREGROUND,
                    AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ->
                        schedule?.refresh()
                }
                if (userAvailable) refreshCalls()
                when (action) {
                    Intent.ACTION_BATTERY_CHANGED -> batteryChanged(intent)
                    Intent.ACTION_SCREEN_ON,
                    Intent.ACTION_USER_PRESENT -> {
                        interactive = true
                        pending.clear()
                    }
                    Intent.ACTION_USER_BACKGROUND -> {
                        foreground = false
                        pending.clear()
                        manualRequested = false
                        preview = null
                    }
                    AudioManager.VOLUME_CHANGED_ACTION -> if (segmentedRing) volumeChanged(intent)
                }
                val stream =
                    if (action == AudioManager.VOLUME_CHANGED_ACTION) {
                        intent.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, -1)
                    } else -1
                if (
                    action == AudioManager.RINGER_MODE_CHANGED_ACTION ||
                        stream == AudioManager.STREAM_RING
                ) {
                    ringtone?.refresh()
                }
                if (userAvailable || stream == AudioManager.STREAM_MUSIC) refreshMusic()
                reconcile(true)
            }
        }

    init {
        handler.post(::initialize)
    }

    private fun initialize() {
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_USER_UNLOCKED)
                addAction(Intent.ACTION_USER_FOREGROUND)
                addAction(Intent.ACTION_USER_BACKGROUND)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
                addAction(AudioManager.VOLUME_CHANGED_ACTION)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
        try {
            schedule = AutomaticLightSchedule(context)
            calls =
                IncomingCallMonitor(context, handler) {
                    ringing = it
                    if (!it) ringtone?.setEnabled(false)
                    handler.post { reconcile(true) }
                }
            callsAvailable = calls?.isAvailable() == true
            ringtone =
                PlaybackVisualizer(context, handler, AudioAttributes.USAGE_NOTIFICATION_RINGTONE) {
                    callSample = it
                    postPlaybackUpdate()
                }
            music =
                PlaybackVisualizer(context, handler, AudioAttributes.USAGE_MEDIA) {
                    musicSample = it
                    postPlaybackUpdate()
                }
            musicAvailable = music?.isAvailable() == true
            if (segmentedRing) {
                camera = CameraLightSession(handler) { handler.post { reconcile(true) } }
                reverse =
                    ReverseChargingMonitor(context, handler) { state ->
                        handler.post { reverseChanged(state) }
                    }
            }
            try {
                postureSensor = sensors?.getDefaultSensor(SENSOR_POSTURE, true)
                staticSensor = sensors?.getDefaultSensor(SENSOR_STATIC_DETECT, true)
            } catch (_: RuntimeException) {
                motionFailures++
            }
            val store = LightPreferences(context)
            preferences = store
            val loaded = store.load()
            values = loaded.values
            preferencesValid = loaded.valid
            music?.setAllowedPackages(values.musicAllowedPackages)
            val battery =
                context.registerReceiver(receiver, filter, null, handler, Context.RECEIVER_EXPORTED)
            ready = power != null && users != null && keyguard != null
            refreshEnvironment()
            battery?.let(::batteryChanged)
            reconcile(true)
        } catch (_: RuntimeException) {
            ready = false
            lastError = 5
            updateDump()
        }
    }

    private fun postPlaybackUpdate() {
        handler.removeCallbacks(reconcilePlayback)
        handler.post(reconcilePlayback)
    }

    private fun refreshCalls() {
        calls?.let {
            callsAvailable = it.isAvailable()
            it.refresh()
        }
    }

    private fun refreshMusic() {
        music?.let {
            musicAvailable = it.isAvailable()
            it.refresh()
        }
    }

    fun refresh() {
        handler.post {
            refreshEnvironment()
            schedule?.refresh()
            refreshCalls()
            reverse?.refresh()
            ringtone?.refresh()
            refreshMusic()
            motionSensors = registeredMotionSensors
            reconcile(false)
            readNativeState()
            updateDump()
        }
    }

    fun onScheduleAlarm(finished: Runnable) {
        handler.post {
            try {
                refreshEnvironment()
                reconcile(true)
            } finally {
                finished.run()
            }
        }
    }

    fun addObserver(observer: Observer) {
        observers.add(observer)
        mainHandler.post { if (observer in observers) observer.onStateChanged(snapshot) }
        refresh()
    }

    fun removeObserver(observer: Observer) {
        observers.remove(observer)
    }

    private fun notifyObservers() {
        val current = snapshot
        observers.forEach { it.onStateChanged(current) }
        AwLightTileService.requestUpdate(context)
    }

    fun setAutoEnabled(enabled: Boolean) = editPreferences { autoEnabled = enabled }

    fun setDisableInPowerSave(enabled: Boolean) = editPreferences { disableInPowerSave = enabled }

    fun setDisableWhenFaceUp(enabled: Boolean) = editPreferences {
        disableWhenFaceUp = enabled
        motionSensors = registeredMotionSensors
    }

    fun setAutoBrightness(brightness: Float) = setBrightness(brightness, manual = false)

    fun setManualBrightness(brightness: Float) = setBrightness(brightness, manual = true)

    private fun setBrightness(brightness: Float, manual: Boolean) {
        handler.post {
            if (manual) temporaryManualBrightness = Float.NaN
            else temporaryAutoBrightness = Float.NaN
            refreshEnvironment()
            val permitted =
                LightPreferences.isBrightness(brightness) && canEdit() && preferences != null
            val saved = if (manual) values.manualBrightness else values.autoBrightness
            if (permitted && (!preferencesValid || saved.compareTo(brightness) != 0)) {
                val builder = values.buildUpon()
                if (manual) builder.manualBrightness = brightness
                else builder.autoBrightness = brightness
                savePreferences(builder.build())
            }
            reconcile(permitted)
        }
    }

    fun setTemporaryAutoBrightness(brightness: Float) =
        setTemporaryBrightness(brightness, manual = false)

    fun setTemporaryManualBrightness(brightness: Float) =
        setTemporaryBrightness(brightness, manual = true)

    private fun setTemporaryBrightness(brightness: Float, manual: Boolean) {
        if (!LightPreferences.isBrightness(brightness)) return
        handler.post {
            refreshEnvironment()
            if (!canEdit() || !preferencesValid || safetyBlocked()) return@post
            val current = if (manual) manualBrightness() else autoBrightness()
            if (current.compareTo(brightness) == 0) return@post
            if (manual) temporaryManualBrightness = brightness
            else temporaryAutoBrightness = brightness
            reconcile(false)
        }
    }

    fun clearTemporaryAutoBrightness() = clearTemporaryBrightness(manual = false)

    fun clearTemporaryManualBrightness() = clearTemporaryBrightness(manual = true)

    private fun clearTemporaryBrightness(manual: Boolean) {
        handler.post {
            val current = if (manual) temporaryManualBrightness else temporaryAutoBrightness
            if (current.isNaN()) return@post
            if (manual) temporaryManualBrightness = Float.NaN
            else temporaryAutoBrightness = Float.NaN
            refreshEnvironment()
            reconcile(false)
        }
    }

    private fun autoBrightness() =
        temporaryAutoBrightness.takeUnless { it.isNaN() } ?: values.autoBrightness

    private fun manualBrightness() =
        temporaryManualBrightness.takeUnless { it.isNaN() } ?: values.manualBrightness

    fun setChargingEnabled(enabled: Boolean) = editPreferences { chargingEnabled = enabled }

    fun setReverseChargingEnabled(enabled: Boolean) = editPreferences {
        reverseChargingEnabled = enabled
        reversePending = enabled && reverseState == ReverseChargingMonitor.State.ACTIVE
    }

    fun setCallsEnabled(enabled: Boolean) = editPreferences {
        refreshCalls()
        callsEnabled = enabled
    }

    fun setCallColor(color: Int) {
        if (LightPreferences.isNotificationColor(color)) editPreferences { callColor = color }
    }

    fun setCallRhythm(enabled: Boolean) = editPreferences {
        ringtone?.refresh()
        callRhythm = enabled
    }

    fun onCameraEvent(
        command: String?,
        token: IBinder?,
        startedAt: Long,
        durationMs: Int,
        eventAt: Long,
        sequence: Long,
        finished: Runnable,
    ) {
        handler.post {
            try {
                refreshEnvironment()
                val session = camera ?: return@post
                cameraEvents++
                session.accept(command, token, startedAt, durationMs, eventAt, sequence)
                if (!cameraAllowed()) session.clear()
                reconcile(true)
            } finally {
                finished.run()
            }
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) = editPreferences {
        notificationsEnabled = enabled
    }

    fun setNotificationColor(color: Int) {
        if (LightPreferences.isNotificationColor(color))
            editPreferences { notificationColor = color }
    }

    fun setScheduleEnabled(enabled: Boolean) = editPreferences { scheduleEnabled = enabled }

    fun setScheduleStartMinute(minute: Int) {
        if (minute in 0 until 1440) editPreferences { scheduleStartMinute = minute }
    }

    fun setScheduleEndMinute(minute: Int) {
        if (minute in 0 until 1440) editPreferences { scheduleEndMinute = minute }
    }

    fun setChargingWhenMoved(enabled: Boolean) = editPreferences { chargingWhenMoved = enabled }

    fun setVolumeEnabled(enabled: Boolean) {
        if (segmentedRing) editPreferences { volumeEnabled = enabled }
    }

    fun setMusicEnabled(enabled: Boolean) = editPreferences {
        musicAvailable = music?.isAvailable() == true
        musicEnabled = enabled && musicAvailable
        music?.refresh()
    }

    fun setMusicPackagesAllowed(packageNames: Set<String>, allowed: Boolean) =
        updatePackageSet(packageNames, allowed) { musicAllowedPackages }

    fun setNotificationPackagesAllowed(packageNames: Set<String>, allowed: Boolean) =
        updatePackageSet(packageNames, !allowed) { notificationBlockedPackages }

    private fun updatePackageSet(
        packageNames: Set<String>,
        add: Boolean,
        packageSet: Builder.() -> MutableSet<String>,
    ) {
        if (packageNames.isEmpty()) return
        val names = packageNames.toSet()
        if (names.any { !LightPreferences.isPackageName(it) }) return
        editPreferences { if (add) packageSet().addAll(names) else packageSet().removeAll(names) }
    }

    fun setManualEffect(effect: Int) {
        if (!LightPreferences.isManualEffect(effect) || (!segmentedRing && effect == 67)) return
        editPreferences { manualEffect = effect }
    }

    fun setManualColor(color: Int) {
        if (LightPreferences.isColor(color)) editPreferences { manualColor = color }
    }

    private fun editPreferences(edit: Builder.() -> Unit) {
        handler.post {
            refreshEnvironment()
            if (!canEdit() || preferences == null) return@post
            try {
                savePreferences(values.buildUpon().apply(edit).build())
            } catch (_: IllegalArgumentException) {
                return@post
            }
            reconcile(true)
        }
    }

    private fun savePreferences(updated: Values) {
        if (preferences?.save(updated) == true) {
            values = updated
            preferencesValid = true
            lastError = 0
            music?.setAllowedPackages(updated.musicAllowedPackages)
        } else {
            values = Values.defaults(false)
            preferencesValid = false
            manualRequested = false
            temporaryManualBrightness = Float.NaN
            temporaryAutoBrightness = Float.NaN
            preview = null
            lastError = 5
        }
        if (!values.autoEnabled || !values.notificationsEnabled) pending.clear()
    }

    fun setManualEnabled(enabled: Boolean) {
        handler.post { changeManualEnabled(enabled) }
    }

    fun toggleManual() {
        handler.post { changeManualEnabled(!manualRequested) }
    }

    private fun changeManualEnabled(enabled: Boolean) {
        refreshEnvironment()
        if (enabled && !newManualAllowed()) return
        manualRequested = enabled
        reconcile(true)
    }

    fun startPreview(effect: Int, color: Int, letter: Int, progress: Int) {
        if (!LightPreferences.isColor(color) || progress !in 0..100) return
        val hardware = effect == 42 || effect == 66
        val supported =
            when (effect) {
                47,
                32,
                42,
                66,
                in 34..37,
                48 -> true
                67,
                in 51..56,
                62,
                69 -> segmentedRing
                else -> false
            }
        if (!supported || (hardware && !LightPreferences.isNotificationColor(color))) return
        if (effect == 62 && letter !in 'A'.code..'Z'.code && letter !in 'a'.code..'z'.code) return
        handler.post {
            refreshEnvironment()
            if (
                !canEdit() ||
                    !preferencesValid ||
                    powerSaveBlocked() ||
                    safetyBlocked() ||
                    remote == null
            )
                return@post
            preview =
                Spec(
                    PREVIEW,
                    effect,
                    progress,
                    70,
                    10000,
                    false,
                    ++previewGeneration,
                    color,
                    if (hardware) 1f else autoBrightness(),
                    if (effect == 62) letter else 0,
                )
            reconcile(true)
        }
    }

    fun cancelPreview() {
        handler.post {
            preview = null
            wanted.remove(PREVIEW)
            reconcile(true)
        }
    }

    private fun refreshEnvironment() {
        if (!ready || users == null || power == null || keyguard == null) return
        try {
            foreground = users.isUserForeground
            unlocked = users.isUserUnlocked
            managed = users.isManagedProfile
            interactive = power.isInteractive
            keyguardLocked = keyguard.isKeyguardLocked
            powerSave = power.isPowerSaveMode
            interruptionFilter =
                notificationManager?.currentInterruptionFilter
                    ?: NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            initializeSafety()
        } catch (_: RuntimeException) {
            foreground = false
            unlocked = false
            interactive = true
            lastError = 5
        }
    }

    private fun automaticEnabled() =
        ownerAllowed() && preferencesValid && values.autoEnabled && !powerSaveBlocked()

    private fun allowed() = automaticEnabled() && !safetyBlocked() && schedule?.isAllowed() == true

    private fun powerSaveBlocked() = powerSave && values.disableInPowerSave

    private fun ownerAllowed() = ready && foreground && unlocked && !managed

    private fun canEdit() = ownerAllowed() && !keyguardLocked

    private fun newManualAllowed() =
        ownerAllowed() && preferencesValid && !safetyBlocked() && remote != null

    private fun chargingAllowed() =
        allowed() &&
            !interactive &&
            values.chargingEnabled &&
            autoBrightness() > 0 &&
            reverseState != ReverseChargingMonitor.State.ACTIVE

    private fun reverseAllowed() =
        allowed() &&
            !interactive &&
            batteryKnown &&
            values.reverseChargingEnabled &&
            autoBrightness() > 0

    private fun reverseDisplayAllowed() =
        reverseAllowed() &&
            reverseState == ReverseChargingMonitor.State.ACTIVE &&
            !directionBlocked()

    private fun directionBlocked() = values.disableWhenFaceUp && posture == 1

    private fun directional(request: Spec) =
        when (request.id) {
            CHARGE_LEVEL,
            CHARGE_CONNECT,
            CHARGE_STATUS,
            REVERSE_CHARGE,
            CALL,
            NOTIFICATION -> true
            else -> false
        }

    private fun reverseChanged(state: ReverseChargingMonitor.State) {
        if (state == reverseState) return
        reverseState = state
        reversePending = state == ReverseChargingMonitor.State.ACTIVE
        reverseGeneration++
        if (reversePending) invalidateCharge() else wanted.remove(REVERSE_CHARGE)
        refreshEnvironment()
        reconcile(true)
    }

    private fun showReverseCharge(): Boolean {
        if (!reverseDisplayAllowed() || remote == null || REVERSE_CHARGE in wanted) return false
        reversePending = false
        reverseDisplays++
        wanted[REVERSE_CHARGE] =
            Spec(
                REVERSE_CHARGE,
                70,
                level,
                35,
                2100,
                false,
                ++reverseGeneration,
                COLOR,
                autoBrightness(),
            )
        return true
    }

    private fun safetyBlocked(camera: Boolean = false) =
        !safetyReady ||
            torchStates.isEmpty() ||
            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE ||
            torchStates.values.any { it == true || (!camera && it == null) }

    private fun initializeSafety() {
        if (safetyReady || power == null || cameras == null) return
        try {
            if (!thermalRegistered) {
                thermalStatus = power.currentThermalStatus
                power.addThermalStatusListener(handler::post) { status ->
                    thermalStatus = status
                    refreshEnvironment()
                    reconcile(true)
                }
                thermalRegistered = true
            }
            if (!torchRegistered) {
                torchStates.clear()
                for (id in cameras.cameraIdList) {
                    if (
                        cameras
                            .getCameraCharacteristics(id)[
                                CameraCharacteristics.FLASH_INFO_AVAILABLE] == true
                    ) {
                        torchStates[id] = null
                    }
                }
                cameras.registerTorchCallback(
                    object : CameraManager.TorchCallback() {
                        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) =
                            updateTorch(cameraId, enabled)

                        override fun onTorchModeUnavailable(cameraId: String) =
                            updateTorch(cameraId, null)
                    },
                    handler,
                )
                torchRegistered = true
            }
            safetyReady = true
        } catch (_: CameraAccessException) {
            safetyReady = false
        } catch (_: RuntimeException) {
            safetyReady = false
        }
    }

    private fun updateTorch(cameraId: String, enabled: Boolean?) {
        torchStates[cameraId] = enabled
        refreshEnvironment()
        reconcile(true)
    }

    private fun charging() =
        batteryKnown &&
            (batteryStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
                batteryStatus == BatteryManager.BATTERY_STATUS_FULL)

    private fun notificationAllowed(): Boolean {
        val hints =
            NotificationListenerService.HINT_HOST_DISABLE_EFFECTS or
                NotificationListenerService.HINT_HOST_DISABLE_NOTIFICATION_EFFECTS
        return allowed() &&
            !interactive &&
            values.notificationsEnabled &&
            listenerReady &&
            listenerHints and hints == 0
    }

    private fun volumeAllowed() =
        segmentedRing && allowed() && values.volumeEnabled && autoBrightness() > 0

    private fun musicAllowed() =
        allowed() && values.musicEnabled && musicAvailable && autoBrightness() > 0

    private fun callAllowed(): Boolean {
        val hints =
            NotificationListenerService.HINT_HOST_DISABLE_EFFECTS or
                NotificationListenerService.HINT_HOST_DISABLE_CALL_EFFECTS
        if (
            !allowed() ||
                !values.callsEnabled ||
                !ringing ||
                autoBrightness() <= 0 ||
                (listenerReady && listenerHints and hints != 0)
        )
            return false
        return when (interruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> true
            NotificationManager.INTERRUPTION_FILTER_PRIORITY ->
                listenerReady && notices.values.any { it.incomingCall && it.ranked }
            else -> false
        }
    }

    private fun cameraAllowed() =
        ownerAllowed() && preferencesValid && !safetyBlocked(camera = true)

    private fun volumeChanged(intent: Intent) {
        if (
            intent.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, -1) !=
                AudioManager.STREAM_MUSIC || audio == null || !volumeAllowed() || remote == null
        )
            return
        val value = intent.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_VALUE, -1)
        try {
            val minimum = audio.getStreamMinVolume(AudioManager.STREAM_MUSIC)
            val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (maximum <= minimum || value !in minimum..maximum) return
            volumeEvents++
            volumeProgress = (18.0 * (value - minimum) / (maximum - minimum)).roundToInt()
            wanted[VOLUME] =
                Spec(VOLUME, 49, volumeProgress, 50, 2000, false, 0, COLOR, autoBrightness())
        } catch (_: RuntimeException) {
            // The audio service may be restarting.
        }
    }

    private fun updateMotionRegistration() {
        var mask = 0
        if (remote != null && postureSensor != null) {
            val movement =
                chargingAllowed() && charging() && values.chargingWhenMoved ||
                    reverseAllowed() && reverseState == ReverseChargingMonitor.State.ACTIVE
            val direction =
                values.disableWhenFaceUp &&
                    wanted.values.any {
                        directional(it) &&
                            it.id !in blocked &&
                            it.expires > SystemClock.elapsedRealtime()
                    }
            if (movement || direction) mask = mask or MOTION_POSTURE
            if (movement && staticSensor != null) mask = mask or MOTION_STATIC
        }
        if (mask == motionSensors) return
        val previousSensors = registeredMotionSensors
        val previousPosture = posture
        val previousStatic = stationary
        unregisterMotion()
        motionSensors = mask
        if (mask == 0) return
        val epoch = ++motionEpoch
        motionListener =
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) = motionChanged(epoch, event)

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
            }
        if (registerMotionSensor(postureSensor)) {
            registeredMotionSensors = registeredMotionSensors or MOTION_POSTURE
            if (previousSensors and MOTION_POSTURE != 0) posture = previousPosture
            if (mask and MOTION_STATIC != 0 && registerMotionSensor(staticSensor)) {
                registeredMotionSensors = registeredMotionSensors or MOTION_STATIC
                if (previousSensors and MOTION_STATIC != 0) stationary = previousStatic
            }
        }
        if (registeredMotionSensors == 0) {
            motionListener = null
            motionEpoch++
        }
    }

    private fun registerMotionSensor(sensor: Sensor?): Boolean {
        val listener = motionListener ?: return false
        if (sensors == null || sensor == null) return false
        try {
            if (
                sensors.registerListener(
                    listener,
                    sensor,
                    SensorManager.SENSOR_DELAY_NORMAL,
                    handler,
                )
            )
                return true
        } catch (_: RuntimeException) {
            // A failed registration may still have installed the listener.
        }
        try {
            sensors.unregisterListener(listener, sensor)
        } catch (_: RuntimeException) {
            // Count the registration failure once.
        }
        motionFailures++
        return false
    }

    private fun unregisterMotion() {
        motionListener?.let {
            try {
                sensors?.unregisterListener(it)
            } catch (_: RuntimeException) {
                motionFailures++
            }
        }
        motionListener = null
        motionSensors = 0
        registeredMotionSensors = 0
        motionEpoch++
        stationary = null
        posture = -1
    }

    private fun motionChanged(epoch: Long, event: SensorEvent) {
        if (motionListener == null || epoch != motionEpoch) return
        val value = event.values.firstOrNull()?.takeIf { it.isFinite() } ?: return
        val trigger =
            when (event.sensor.type) {
                SENSOR_STATIC_DETECT -> {
                    if (registeredMotionSensors and MOTION_STATIC == 0) return
                    val moved = stationary == true && value != 0f && posture == 2
                    stationary = value == 0f
                    moved
                }
                SENSOR_POSTURE -> {
                    if (registeredMotionSensors and MOTION_POSTURE == 0) return
                    val next = value.toInt()
                    if (next !in 0..2 || next.toFloat() != value) return
                    val flipped = posture >= 0 && posture != 2 && next == 2
                    posture = next
                    flipped
                }
                else -> return
            }
        motionEvents++
        refreshEnvironment()
        val requested =
            trigger &&
                chargingAllowed() &&
                charging() &&
                values.chargingWhenMoved &&
                CHARGE_CONNECT !in wanted &&
                CHARGE_STATUS !in wanted
        if (requested) {
            motionDisplays++
            showChargeStatus()
        }
        val reverseShown = (trigger || reversePending) && showReverseCharge()
        reconcile(requested || reverseShown)
    }

    private fun batteryChanged(intent: Intent) {
        val known = batteryKnown
        val wasCharging = charging()
        val oldLevel = level
        val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        batteryStatus =
            intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        batteryKnown =
            scale > 0 &&
                rawLevel in 0..scale &&
                batteryStatus in
                    BatteryManager.BATTERY_STATUS_CHARGING..BatteryManager.BATTERY_STATUS_FULL &&
                intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)
        if (batteryKnown) level = (rawLevel.toLong() * 100 / scale).toInt()
        if (!charging()) {
            if (wasCharging || !batteryKnown) {
                invalidateCharge()
                if (wasCharging && batteryKnown && chargingAllowed() && remote != null) {
                    wanted[CHARGE_STATUS] = transientSpec(CHARGE_STATUS, 48, 3000)
                }
            }
        } else if (known && !wasCharging && chargingAllowed() && remote != null) {
            invalidateCharge()
            connectArmed = true
            wanted[CHARGE_CONNECT] = transientSpec(CHARGE_CONNECT, 35, 10000)
        } else if (
            known &&
                wasCharging &&
                oldLevel < 100 &&
                level >= 100 &&
                !values.chargingWhenMoved &&
                !connectArmed &&
                chargingAllowed() &&
                remote != null
        ) {
            wanted[CHARGE_STATUS] = transientSpec(CHARGE_STATUS, 36, 10000)
        }
    }

    private fun transientSpec(id: Int, effect: Int, timeout: Int) =
        Spec(id, effect, level, 30, timeout, false, chargeGeneration, COLOR, autoBrightness())

    private fun showChargeStatus() {
        wanted[CHARGE_STATUS] =
            if (level < 100) transientSpec(CHARGE_STATUS, 37, 5000)
            else transientSpec(CHARGE_STATUS, 36, 10000)
    }

    private fun updateStrength(id: Int) {
        wanted[id]?.let { wanted[id] = it.withStrength(autoBrightness()) }
    }

    private fun invalidateCharge() {
        chargeGeneration++
        connectArmed = false
        wanted.remove(CHARGE_LEVEL)
        wanted.remove(CHARGE_CONNECT)
        wanted.remove(CHARGE_STATUS)
    }

    fun listenerConnected(session: Long, baseline: List<Notice>, hints: Int) {
        handler.post {
            if (session < listenerSession) return@post
            listenerSession = session
            listenerReady = true
            listenerHints = hints
            notices.clear()
            pending.clear()
            baseline.associateByTo(notices) { it.key }
            refreshEnvironment()
            reconcile(true)
        }
    }

    fun listenerDisconnected(session: Long) {
        handler.post {
            if (session < listenerSession) return@post
            listenerSession = session
            listenerReady = false
            notices.clear()
            pending.clear()
            reconcile(true)
        }
    }

    private fun listenerEvent(session: Long, event: () -> Unit) {
        handler.post {
            if (!listenerReady || session != listenerSession) return@post
            event()
            reconcile(true)
        }
    }

    fun notificationPosted(session: Long, notice: Notice) =
        listenerEvent(session) {
            posts++
            val update = notices.put(notice.key, notice) != null
            refreshEnvironment()
            if (!notice.eligible() || !values.isNotificationPackageAllowed(notice.packageName)) {
                pending.remove(notice.key)
            } else if (notificationAllowed() && (!update || !notice.onlyOnce)) {
                pending.add(notice.key)
            }
        }

    fun notificationRemoved(session: Long, key: String) =
        listenerEvent(session) {
            removals++
            notices.remove(key)
            pending.remove(key)
        }

    fun rankingsChanged(session: Long, ranks: List<Rank>) =
        listenerEvent(session) {
            rankingChanges++
            notices.values.forEach { it.ranked = false }
            ranks.forEach { notices[it.key]?.ranked = it.eligible }
            refreshEnvironment()
        }

    fun listenerHintsChanged(session: Long, hints: Int) =
        listenerEvent(session) { listenerHints = hints }

    private fun reconcile(externalEvent: Boolean) {
        if (externalEvent) blocked.clear()
        schedule?.update(automaticEnabled(), values)
        reverse?.setEnabled(
            automaticEnabled() &&
                (values.chargingEnabled || values.reverseChargingEnabled) &&
                schedule?.isAllowed() == true &&
                remote != null
        )
        calls?.setEnabled(allowed() && values.callsEnabled && remote != null)
        ringtone?.setEnabled(
            callAllowed() &&
                !directionBlocked() &&
                values.callRhythm &&
                remote != null &&
                CALL !in blocked
        )
        music?.setEnabled(musicAllowed() && remote != null && MUSIC !in blocked)
        pending.removeIf { key ->
            val notice = notices[key]
            notice == null ||
                !notice.eligible() ||
                !values.isNotificationPackageAllowed(notice.packageName)
        }
        if (!ownerAllowed()) {
            manualRequested = false
            temporaryManualBrightness = Float.NaN
            temporaryAutoBrightness = Float.NaN
            preview = null
            camera?.clear()
            invalidateCharge()
            wanted.clear()
        } else {
            updateChargingRequests()
            updatePlaybackRequests()
            updateCameraRequest()
            updateUserRequests()
        }
        if (wanted.isEmpty()) releaseClient()
        updateMotionRegistration()
        val service = remote
        if (service == null) {
            if (externalEvent && attempts >= RETRY_MS.size) attempts = 0
            scheduleConnect()
        } else {
            sendRequests(service)
            updateMotionRegistration()
        }
        updateDump()
    }

    private fun updateChargingRequests() {
        if (
            directionBlocked() &&
                (connectArmed || CHARGE_CONNECT in wanted || CHARGE_STATUS in wanted)
        ) {
            invalidateCharge()
        }
        if (!reverseDisplayAllowed()) wanted.remove(REVERSE_CHARGE)
        else if (reversePending) showReverseCharge()
        updateStrength(REVERSE_CHARGE)
        if (!chargingAllowed()) {
            invalidateCharge()
            return
        }
        if (charging() && !values.chargingWhenMoved) {
            wanted[CHARGE_LEVEL] =
                Spec(
                    CHARGE_LEVEL,
                    34,
                    level,
                    20,
                    0,
                    true,
                    chargeGeneration,
                    COLOR,
                    autoBrightness(),
                )
        } else wanted.remove(CHARGE_LEVEL)
        updateStrength(CHARGE_CONNECT)
        updateStrength(CHARGE_STATUS)
    }

    private fun updatePlaybackRequests() {
        if (volumeAllowed()) updateStrength(VOLUME) else wanted.remove(VOLUME)
        if (musicAllowed() && musicSample.available && musicSample.active) {
            wanted[MUSIC] =
                Spec(
                    MUSIC,
                    38,
                    0,
                    45,
                    0,
                    true,
                    0,
                    COLOR,
                    autoBrightness(),
                    amplitude = musicSample.amplitude,
                )
        } else wanted.remove(MUSIC)
        when {
            !callAllowed() -> wanted.remove(CALL)
            !values.callRhythm || !callSample.available ->
                wanted[CALL] = Spec(CALL, 41, 0, 55, 0, true, 0, values.callColor, autoBrightness())
            callSample.active ->
                wanted[CALL] =
                    Spec(
                        CALL,
                        50,
                        0,
                        55,
                        0,
                        true,
                        0,
                        values.callColor,
                        autoBrightness(),
                        amplitude = callSample.amplitude,
                    )
            else -> wanted.remove(CALL)
        }
    }

    private fun updateCameraRequest() {
        if (!cameraAllowed()) camera?.clear()
        val request = camera?.request()
        if (request?.effect == 63 && powerSaveBlocked()) {
            camera?.finishVisual(request.generation)
            wanted.remove(CAMERA)
            return
        }
        if (
            request == null ||
                request.expires <= SystemClock.elapsedRealtime() ||
                (request.effect == 63 && (!values.autoEnabled || schedule?.isAllowed() != true))
        ) {
            wanted.remove(CAMERA)
            return
        }
        val timeout =
            when (request.effect) {
                39 -> 10000
                40 -> 3000
                else -> 300
            }
        wanted[CAMERA] =
            Spec(
                CAMERA,
                request.effect,
                0,
                80,
                timeout,
                false,
                request.generation,
                COLOR,
                autoBrightness(),
                expires = request.expires,
            )
    }

    private fun updateUserRequests() {
        if (notificationAllowed() && pending.isNotEmpty()) {
            wanted[NOTIFICATION] =
                Spec(NOTIFICATION, 42, 0, 40, 0, true, 0, values.notificationColor, 1f)
        } else wanted.remove(NOTIFICATION)
        if (manualRequested && !safetyBlocked()) {
            wanted[MANUAL] =
                Spec(
                    MANUAL,
                    values.manualEffect,
                    0,
                    60,
                    0,
                    true,
                    0,
                    values.manualColor,
                    manualBrightness(),
                )
        } else wanted.remove(MANUAL)
        val request = preview
        if (
            request == null ||
                !canEdit() ||
                powerSaveBlocked() ||
                safetyBlocked() ||
                request.expires <= SystemClock.elapsedRealtime()
        ) {
            preview = null
            wanted.remove(PREVIEW)
        } else {
            val strength =
                if (request.effect == 42 || request.effect == 66) 1f else autoBrightness()
            val updated = request.withStrength(strength)
            preview = updated
            wanted[PREVIEW] = updated
        }
    }

    private fun sendRequests(service: IAwLight) {
        var operationId = -1
        try {
            for ((id, flight) in flights.entries.toList()) {
                val request = wanted[id]?.takeUnless { directionBlocked() && directional(it) }
                if (
                    !flight.canceling &&
                        (request == null ||
                            request.effect != flight.spec.effect ||
                            request.generation != flight.spec.generation ||
                            flight.spec.expires <= SystemClock.elapsedRealtime())
                ) {
                    flight.canceling = true
                    operationId = id
                    service.cancel(client, id)
                    cancels++
                }
            }
            for (request in wanted.values.toList()) {
                val id = request.id
                if (request.expires <= SystemClock.elapsedRealtime()) {
                    wanted.remove(id)
                    if (id == CHARGE_CONNECT) connectArmed = false
                    if (id == PREVIEW) preview = null
                    continue
                }
                if (id in blocked || (directionBlocked() && directional(request))) continue
                val flight = flights[id]
                if (flight == null) {
                    ensureClient()
                    flights[id] = Flight(request)
                } else {
                    if (flight.canceling || flight.spec == request) continue
                    flight.spec = request
                }
                operationId = id
                service.request(client, id, request.request())
                attempts = 0
                requests++
            }
        } catch (error: ServiceSpecificException) {
            lastError = error.errorCode
            if (operationId >= 0) {
                blocked.add(operationId)
                flights.remove(operationId)
                when (operationId) {
                    CHARGE_CONNECT,
                    CHARGE_STATUS,
                    VOLUME,
                    PREVIEW,
                    CAMERA,
                    REVERSE_CHARGE -> wanted.remove(operationId)
                }
                when (operationId) {
                    CHARGE_CONNECT -> connectArmed = false
                    PREVIEW -> preview = null
                    CAMERA -> camera?.clear()
                }
                postPlaybackUpdate()
            }
        } catch (_: RemoteException) {
            connectionLost(5)
        } catch (_: RuntimeException) {
            connectionLost(5)
        }
    }

    private fun scheduleConnect() {
        if (
            !ready ||
                !foreground ||
                managed ||
                remote != null ||
                reconnectScheduled ||
                attempts >= RETRY_MS.size
        )
            return
        reconnectScheduled = true
        handler.postDelayed(connectTask, RETRY_MS[attempts])
    }

    private fun connect() {
        reconnectScheduled = false
        if (remote != null || !foreground || managed) return
        attempts++
        try {
            val extension = checkNotNull(ServiceManager.checkService(LIGHT_SERVICE)?.extension)
            val service = IAwLight.Stub.asInterface(extension)
            val interfaceVersion = service.interfaceVersion
            check(interfaceVersion >= 1)
            val state = checkNotNull(service.state)
            val recipient =
                IBinder.DeathRecipient {
                    handler.post { if (remoteBinder === extension) connectionLost(32) }
                }
            extension.linkToDeath(recipient, 0)
            death = recipient
            remoteBinder = extension
            remote = service
            version = interfaceVersion
            lastError = 0
            setNativeState(state)
            blocked.clear()
            refreshEnvironment()
            reconcile(false)
        } catch (_: RemoteException) {
            connectFailed()
        } catch (_: RuntimeException) {
            connectFailed()
        }
    }

    private fun connectFailed() {
        connectFailures++
        lastError = 19
        scheduleConnect()
        updateDump()
    }

    private fun ensureClient() {
        if (client != null) return
        val epoch = ++clientEpoch
        ownOwner = 0
        client =
            object : IAwLightClient.Stub() {
                override fun onStateChanged(state: LightState?) {
                    if (state != null) handler.post { stateChanged(epoch, state) }
                }

                override fun getInterfaceVersion() = IAwLightClient.VERSION

                override fun getInterfaceHash() = IAwLightClient.HASH
            }
    }

    private fun stateChanged(epoch: Long, state: LightState) {
        if (epoch != clientEpoch || client == null) return
        callbacks++
        val id = state.requestId
        val flight = flights[id]
        if (flight?.isStaleVolumeTimeout(state) == true) return
        ownOwner = state.owner
        if (state.active) {
            lastError = 0
            setNativeState(state)
            updateDump()
            return
        }
        if (state.owner == nativeOwner && id == nativeRequestId) {
            nativeActive = false
            nativeEffect = 0
            nativeRequestId = -1
        }
        if (flight == null || flight.spec.effect != state.effect) {
            updateDump()
            return
        }
        flights.remove(id)
        val request = wanted[id]
        val sameRequest = request === flight.spec
        val chain =
            id == CHARGE_CONNECT &&
                state.effect == 35 &&
                state.error == 0 &&
                !flight.canceling &&
                sameRequest &&
                connectArmed &&
                flight.spec.generation == chargeGeneration
        if (sameRequest && !flight.spec.resume) {
            wanted.remove(id)
            if (id == PREVIEW) preview = null
        }
        if (id == CHARGE_CONNECT && flight.spec.generation == chargeGeneration) connectArmed = false
        if (flight.spec.resume && request != null && !flight.canceling) blocked.add(id)
        if (
            state.error != 0 &&
                state.error != OsConstants.ECANCELED &&
                state.error != OsConstants.ETIMEDOUT
        ) {
            lastError = state.error
            if (id == CAMERA && camera?.request()?.generation == flight.spec.generation)
                camera?.clear()
        }
        if (id == CAMERA) camera?.finishVisual(flight.spec.generation)
        refreshEnvironment()
        if (chain && chargingAllowed() && charging()) showChargeStatus()
        reconcile(false)
    }

    private fun releaseClient() {
        val previous = client
        client = null
        ownOwner = 0
        clientEpoch++
        flights.clear()
        nativeActive = false
        nativeEffect = 0
        nativeOwner = 0
        nativeRequestId = -1
        val service = remote ?: return
        if (previous == null) return
        try {
            service.release(previous)
            releases++
        } catch (_: RemoteException) {
            lastError = 5
        } catch (_: RuntimeException) {
            lastError = 5
        }
    }

    private fun connectionLost(error: Int) {
        releaseClient()
        death?.let {
            try {
                remoteBinder?.unlinkToDeath(it, 0)
            } catch (_: RuntimeException) {
                // The service may already have died.
            }
        }
        remote = null
        remoteBinder = null
        death = null
        version = 0
        lastError = error
        preview = null
        wanted.remove(PREVIEW)
        wanted.remove(VOLUME)
        wanted.remove(CALL)
        wanted.remove(MUSIC)
        wanted.remove(CAMERA)
        wanted.remove(REVERSE_CHARGE)
        reversePending = false
        reverse?.setEnabled(false)
        ringtone?.setEnabled(false)
        music?.setEnabled(false)
        camera?.clear()
        invalidateCharge()
        updateMotionRegistration()
        attempts = attempts.coerceAtLeast(1)
        scheduleConnect()
        updateDump()
    }

    fun dumpSnapshot() = dump

    private fun setNativeState(state: LightState) {
        nativeActive = state.active
        nativeEffect = state.effect
        nativeOwner = state.owner
        nativeRequestId = state.requestId
    }

    private fun readNativeState() {
        val service = remote ?: return
        try {
            setNativeState(service.state)
        } catch (_: RemoteException) {
            connectionLost(5)
        } catch (_: RuntimeException) {
            connectionLost(5)
        }
    }

    private fun updateDump() {
        dump = buildString {
            appendLine("AwLight automatic events")
            appendLine(
                "ready=$ready foreground=$foreground unlocked=$unlocked " +
                    "managed=$managed interactive=$interactive keyguard=$keyguardLocked"
            )
            appendLine(
                "batteryKnown=$batteryKnown status=$batteryStatus percent=$level " +
                    "chargingWhenMoved=${values.chargingWhenMoved}"
            )
            appendLine(
                "preferencesValid=$preferencesValid auto=${values.autoEnabled} " +
                    "autoBrightness=${autoBrightness()} " +
                    "savedAutoBrightness=${values.autoBrightness} " +
                    "charging=${values.chargingEnabled} " +
                    "notifications=${values.notificationsEnabled}"
            )
            appendLine(
                "calls=${values.callsEnabled} callsAvailable=$callsAvailable " +
                    "ringing=$ringing cameraEvents=$cameraEvents"
            )
            appendLine(
                "music=${values.musicEnabled} musicAvailable=$musicAvailable " +
                    "musicCapturing=${musicSample.available} " +
                    "musicActive=${musicSample.active} " +
                    "musicAmplitude=${musicSample.amplitude} " +
                    "allowedMusicApps=${values.musicAllowedPackages.size}"
            )
            appendLine(
                "powerSave=$powerSave disableInPowerSave=${values.disableInPowerSave} " +
                    "powerSaveBlocked=${powerSaveBlocked()}"
            )
            appendLine(
                "reverse=$reverseState " +
                    "reverseEnabled=${values.reverseChargingEnabled} " +
                    "reverseDisplays=$reverseDisplays"
            )
            appendLine(
                "schedule=${values.scheduleEnabled} " +
                    "scheduleAllowed=${schedule?.isAllowed() == true} " +
                    "exactAlarmsAllowed=${schedule?.exactAlarmsAllowed() == true} " +
                    "nextBoundary=${schedule?.nextBoundary() ?: 0} " +
                    "scheduleFailed=${schedule?.failed() == true}"
            )
            appendLine(
                "motionSupported=${staticSensor != null && postureSensor != null} " +
                    "motionRegistered=${motionListener != null} " +
                    "motionSensors=$registeredMotionSensors posture=$posture " +
                    "disableWhenFaceUp=${values.disableWhenFaceUp} " +
                    "motionEvents=$motionEvents motionDisplays=$motionDisplays " +
                    "motionFailures=$motionFailures"
            )
            appendLine(
                "volume=${values.volumeEnabled} volumeEvents=$volumeEvents " +
                    "volumeProgress=$volumeProgress " +
                    "blockedNotificationApps=${values.notificationBlockedPackages.size}"
            )
            appendLine(
                "manualRequested=$manualRequested manualEffect=${values.manualEffect} " +
                    "brightness=${manualBrightness()} " +
                    "savedBrightness=${values.manualBrightness} " +
                    "safetyBlocked=${safetyBlocked()} thermal=$thermalStatus"
            )
            appendLine(
                "listenerConnected=$listenerReady tracked=${notices.size} " +
                    "pending=${pending.size}"
            )
            appendLine(
                "nativeConnected=${remote != null} interfaceVersion=$version " +
                    "active=$nativeActive effect=$nativeEffect lastError=$lastError"
            )
            appendLine("wanted=${wanted.size} inFlight=${flights.size} connectArmed=$connectArmed")
            appendLine(
                "posts=$posts removals=$removals rankings=$rankingChanges " +
                    "requests=$requests cancels=$cancels releases=$releases " +
                    "callbacks=$callbacks connectFailures=$connectFailures"
            )
        }
        val updated = createSnapshot()
        if (updated != snapshot) {
            snapshot = updated
            mainHandler.removeCallbacks(notifyTask)
            mainHandler.post(notifyTask)
        }
    }
}
