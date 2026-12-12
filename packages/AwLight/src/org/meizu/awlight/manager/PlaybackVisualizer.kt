/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.manager

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.UserHandle

internal class PlaybackVisualizer(
    private val context: Context,
    private val handler: Handler,
    private val usage: Int,
    private val callback: Callback,
) {
    data class Sample(val available: Boolean, val active: Boolean, val amplitude: Int)

    fun interface Callback {
        fun onSample(sample: Sample)
    }

    init {
        require(
            usage == AudioAttributes.USAGE_MEDIA ||
                usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE
        ) {
            "Unsupported playback usage"
        }
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val userId = context.userId
    private var enabled = false
    private var allowedPackages = emptySet<String>()
    private var registered = false
    private var session = 0
    private var uid = -1
    private var visualizer: Visualizer? = null
    private var silentFrames = 0
    private var active = false
    private var last = Sample(false, false, 0)
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null

    private val captureTimeout = Runnable {
        if (visualizer == null || !enabled) return@Runnable
        silentFrames = 0
        active = false
        publish(false, false, 0)
    }

    private val capture =
        object : Visualizer.OnDataCaptureListener {
            override fun onWaveFormDataCapture(
                source: Visualizer,
                waveform: ByteArray?,
                rate: Int,
            ) {}

            override fun onFftDataCapture(source: Visualizer, fft: ByteArray?, rate: Int) {
                if (source !== visualizer || !enabled || fft == null || fft.size != 128) return
                val amplitude = amplitude(fft)
                if (amplitude != 0) {
                    silentFrames = 0
                    active = true
                } else if (silentFrames >= 10) {
                    active = false
                } else {
                    silentFrames++
                }
                handler.removeCallbacks(captureTimeout)
                handler.postDelayed(captureTimeout, CAPTURE_TIMEOUT_MS)
                publish(true, active, amplitude)
            }
        }

    fun isAvailable(): Boolean =
        audio != null &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.MODIFY_AUDIO_ROUTING) ==
                PackageManager.PERMISSION_GRANTED

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        refresh()
    }

    fun setAllowedPackages(packages: Set<String>) {
        if (allowedPackages == packages) return
        allowedPackages = packages
        if (enabled) refresh()
    }

    fun refresh() {
        if (!enabled || audio == null || !isAvailable()) {
            stop()
            return
        }
        try {
            if (!registered) {
                val callback =
                    object : AudioManager.AudioPlaybackCallback() {
                        override fun onPlaybackConfigChanged(
                            configs: List<AudioPlaybackConfiguration>
                        ) {
                            if (this === playbackCallback && registered && enabled)
                                selectSession(configs)
                        }
                    }
                playbackCallback = callback
                registered = true
                audio.registerAudioPlaybackCallback(callback, handler)
                if (usage == AudioAttributes.USAGE_MEDIA) {
                    val listener =
                        object : AudioManager.OnModeChangedListener {
                            override fun onModeChanged(mode: Int) {
                                if (this === modeListener && registered && enabled) refresh()
                            }
                        }
                    modeListener = listener
                    audio.addOnModeChangedListener(handler::post, listener)
                }
            }
            if (visualizer == null) {
                session = 0
                uid = -1
            }
            selectSession(audio.activePlaybackConfigurations)
        } catch (_: RuntimeException) {
            stop()
        }
    }

    private fun selectSession(configs: List<AudioPlaybackConfiguration>) {
        var selectedSession = 0
        var selectedUid = -1
        val media = usage == AudioAttributes.USAGE_MEDIA
        if (!media || mediaAllowed()) {
            for (config in configs) {
                val candidateUid = if (media) config.clientUid else -1
                if (
                    !config.isActive ||
                        config.isMuted ||
                        config.sessionId <= 0 ||
                        config.audioAttributes.usage != usage ||
                        (media && !isMediaUidAllowed(candidateUid))
                )
                    continue
                if (config.sessionId == session && candidateUid == uid) {
                    selectedSession = session
                    selectedUid = candidateUid
                    break
                }
                if (selectedSession == 0) {
                    selectedSession = config.sessionId
                    selectedUid = candidateUid
                }
            }
        }
        if (selectedSession == session && selectedUid == uid) return
        release()
        session = selectedSession
        uid = selectedUid
        publish(false, false, 0)
        if (
            selectedSession == 0 ||
                !enabled ||
                !registered ||
                session != selectedSession ||
                uid != selectedUid
        )
            return
        try {
            val effect = Visualizer(selectedSession)
            visualizer = effect
            val rate = Visualizer.getMaxCaptureRate() / 2
            if (
                effect.setCaptureSize(128) != Visualizer.SUCCESS ||
                    effect.setDataCaptureListener(capture, rate, false, true) != Visualizer.SUCCESS
            ) {
                release()
                return
            }
            effect.setServerDiedListener {
                if (visualizer === effect) {
                    release()
                    publish(false, false, 0)
                }
            }
            if (effect.setEnabled(true) != Visualizer.SUCCESS) release()
        } catch (_: RuntimeException) {
            release()
        } catch (_: UnsatisfiedLinkError) {
            release()
        }
    }

    private fun mediaAllowed(): Boolean =
        try {
            audio != null &&
                audio.mode == AudioManager.MODE_NORMAL &&
                !audio.isStreamMute(AudioManager.STREAM_MUSIC) &&
                audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0
        } catch (_: RuntimeException) {
            false
        }

    private fun isMediaUidAllowed(uid: Int): Boolean {
        if (uid < 0 || UserHandle.getUserId(uid) != userId || allowedPackages.isEmpty())
            return false
        return try {
            val packages = context.packageManager.getPackagesForUid(uid)
            // Playback identifies the UID. Respect every opt-out on a shared UID.
            !packages.isNullOrEmpty() && packages.all { it in allowedPackages }
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun stop() {
        val callback = playbackCallback
        playbackCallback = null
        val listener = modeListener
        modeListener = null
        if (registered) {
            registered = false
            try {
                if (callback != null) audio?.unregisterAudioPlaybackCallback(callback)
            } catch (_: RuntimeException) {
                // The audio service may have died. Local capture still needs releasing.
            }
        }
        if (listener != null) {
            try {
                audio?.removeOnModeChangedListener(listener)
            } catch (_: RuntimeException) {
                // The audio service may already have removed this listener.
            }
        }
        release()
        session = 0
        uid = -1
        publish(false, false, 0)
    }

    private fun release() {
        handler.removeCallbacks(captureTimeout)
        val effect = visualizer
        visualizer = null
        silentFrames = 0
        active = false
        try {
            effect?.release()
        } catch (_: RuntimeException) {
            // A dead effect must not prevent the fallback state from being published.
        }
    }

    private fun publish(available: Boolean, active: Boolean, amplitude: Int) {
        if (last.available == available && last.active == active && last.amplitude == amplitude)
            return
        last = Sample(available, active, amplitude)
        callback.onSample(last)
    }

    companion object {
        private const val CAPTURE_TIMEOUT_MS = 1000L

        fun amplitude(fft: ByteArray): Int {
            val a = magnitude(fft, 0)
            val b = magnitude(fft, 1)
            val c = magnitude(fft, 2)
            val d = magnitude(fft, 3)
            val e = magnitude(fft, 4)
            val f = magnitude(fft, 5)
            // Stock divides the sum of the first four smoothed bins by three.
            var level =
                ((a + (a + b + c) / 3f + (a + b + c + d + e) / 5f + (b + c + d + e + f) / 5f) / 3f)
                    .toInt()
            for (i in 4 until 50) level = maxOf(level, magnitude(fft, i).toInt())
            level = minOf(level, 127)
            return when {
                level > 100 -> (level - 100) * 22 / 27 + 50
                level > 90 -> (level - 90) * 5 / 10 + 45
                level > 75 -> (level - 75) * 10 / 15 + 35
                level > 60 -> (level - 60) * 5 / 15 + 30
                level >= 1 -> (level - 1) * 25 / 59 + 5
                else -> level
            }.coerceAtMost(60)
        }

        private fun magnitude(fft: ByteArray, bin: Int): Float {
            val index = 2 + bin * 2
            return Math.hypot(fft[index].toDouble(), fft[index + 1].toDouble()).toFloat()
        }
    }
}
