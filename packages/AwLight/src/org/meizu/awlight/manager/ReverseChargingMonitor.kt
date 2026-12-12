/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.manager

import android.content.Context
import android.os.FileUtils
import android.os.Handler
import android.os.PowerManager
import android.os.UEventObserver
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

internal class ReverseChargingMonitor(
    context: Context,
    private val handler: Handler,
    private val listener: Listener,
) {
    enum class State {
        UNKNOWN,
        OFF,
        STANDBY,
        ACTIVE,
    }

    fun interface Listener {
        fun onStateChanged(state: State)
    }

    private val wakeLock =
        try {
            context
                .getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AwLight:ReverseRead")
                ?.apply { setReferenceCounted(false) }
        } catch (_: RuntimeException) {
            null
        }
    private val reader = Executors.newSingleThreadExecutor { Thread(it, "AwLightReverse") }
    private var observer: UEventObserver? = null
    private var enabled = false
    private var reading = false
    private var pending = false
    private var generation = 0
    private var wakeGeneration = -1
    private var state = State.UNKNOWN

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        generation++
        if (enabled) {
            val observer = createObserver()
            this.observer = observer
            try {
                observer.startObserving("POWER_SUPPLY_NAME=wireless")
            } catch (_: RuntimeException) {
                this.enabled = false
                stopObserving()
                publish(State.UNKNOWN)
                return
            }
            refresh()
        } else {
            stopObserving()
            pending = false
            releaseWake(wakeGeneration)
            publish(State.UNKNOWN)
        }
    }

    fun refresh() {
        if (!enabled) return
        pending = true
        if (!reading) read()
    }

    private fun read() {
        pending = false
        val readGeneration = generation
        if (wakeLock == null) {
            publish(State.UNKNOWN)
            return
        }
        wakeGeneration = readGeneration
        try {
            wakeLock.acquire(3000L)
        } catch (_: RuntimeException) {
            releaseWake(readGeneration)
            publish(State.UNKNOWN)
            return
        }
        reading = true
        try {
            reader.execute {
                val result = readState()
                handler.post {
                    releaseWake(readGeneration)
                    reading = false
                    if (enabled && readGeneration == generation) publish(result)
                    if (enabled && pending) read()
                }
            }
        } catch (_: RejectedExecutionException) {
            reading = false
            releaseWake(readGeneration)
            publish(State.UNKNOWN)
        }
    }

    private fun releaseWake(generation: Int) {
        if (wakeLock == null || wakeGeneration != generation) return
        wakeGeneration = -1
        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (_: RuntimeException) {
            // The timed wake lock may already have expired.
        }
    }

    private fun stopObserving() {
        val oldObserver = observer
        observer = null
        try {
            oldObserver?.stopObserving()
        } catch (_: RuntimeException) {
            // Events from this observer are ignored once it has been detached.
        }
    }

    private fun createObserver(): UEventObserver =
        object : UEventObserver() {
            private val refreshState = Runnable { if (enabled && observer === this) refresh() }
            private val removed = Runnable {
                if (!enabled || observer !== this) return@Runnable
                generation++
                pending = false
                releaseWake(wakeGeneration)
                publish(State.UNKNOWN)
            }

            override fun onUEvent(event: UEvent) {
                if (event["POWER_SUPPLY_NAME"] != "wireless") return
                handler.removeCallbacks(refreshState)
                handler.post(if (event["ACTION"] == "remove") removed else refreshState)
            }
        }

    private fun publish(state: State) {
        if (this.state == state) return
        this.state = state
        listener.onStateChanged(state)
    }

    private companion object {
        val STATUS = File("/sys/class/qcom-battery/reverse_chg_state")

        fun readState(): State =
            try {
                when (FileUtils.readTextFile(STATUS, 32, null).trim()) {
                    "0" -> State.OFF
                    "1" -> State.STANDBY
                    "2" -> State.ACTIVE
                    else -> State.UNKNOWN
                }
            } catch (_: IOException) {
                State.UNKNOWN
            } catch (_: SecurityException) {
                State.UNKNOWN
            }
    }
}
