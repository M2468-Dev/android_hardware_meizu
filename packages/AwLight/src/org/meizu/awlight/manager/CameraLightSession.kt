/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.manager

import android.os.Handler
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock

internal class CameraLightSession(private val handler: Handler, private val changed: Runnable) {
    data class Request(val effect: Int, val expires: Long, val generation: Long)

    private val expire = Runnable(::clear)
    private var token: IBinder? = null
    private var death: IBinder.DeathRecipient? = null
    private var startedAt = -1L
    private var sequence = 0L
    private var eventAt = 0L
    private var generation = 0L
    private var durationMs = 0
    private var completed = false
    private var request: Request? = null

    fun request(): Request? = request

    fun finishVisual(generation: Long) {
        if (request?.generation == generation) request = null
    }

    fun accept(
        command: String?,
        token: IBinder?,
        startedAt: Long,
        durationMs: Int,
        eventAt: Long,
        sequence: Long,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (
            token == null ||
                sequence <= 0 ||
                startedAt < 0 ||
                eventAt < startedAt ||
                eventAt > now ||
                now - eventAt > MAX_EVENT_AGE_MS ||
                (durationMs != 3000 && durationMs != 10000)
        )
            return
        if (command != "start" && command != "complete" && command != "cancel") return
        if (
            startedAt < this.startedAt || (startedAt == this.startedAt && sequence <= this.sequence)
        ) {
            return
        }
        if (command == "start") {
            if (token == this.token || now - startedAt > MAX_EVENT_AGE_MS) return
            val deadline = startedAt + durationMs
            if (deadline <= now) return
            val death = IBinder.DeathRecipient { handler.post { if (token == this.token) clear() } }
            try {
                token.linkToDeath(death, 0)
            } catch (_: RemoteException) {
                return
            } catch (_: RuntimeException) {
                return
            }
            reset()
            this.token = token
            this.death = death
            this.startedAt = startedAt
            this.durationMs = durationMs
            this.sequence = sequence
            this.eventAt = eventAt
            request = Request(if (durationMs == 3000) 40 else 39, deadline, ++generation)
            handler.postDelayed(expire, deadline + COMPLETION_GRACE_MS - now)
            changed.run()
            return
        }
        if (token != this.token) {
            if (now - startedAt > durationMs + COMPLETION_GRACE_MS) return
            reset()
            this.startedAt = startedAt
            this.sequence = sequence
            this.eventAt = eventAt
            changed.run()
            return
        }
        if (
            eventAt < this.eventAt ||
                startedAt != this.startedAt ||
                durationMs != this.durationMs ||
                now > startedAt + durationMs + COMPLETION_GRACE_MS
        )
            return
        if (command == "cancel") {
            this.sequence = sequence
            clear()
        } else if (!completed) {
            this.sequence = sequence
            this.eventAt = eventAt
            if (eventAt < startedAt + durationMs - COMPLETION_TOLERANCE_MS) {
                clear()
                return
            }
            completed = true
            handler.removeCallbacks(expire)
            val expires = eventAt + 300
            request = Request(63, expires, ++generation)
            handler.postDelayed(expire, (expires - now).coerceAtLeast(0))
            changed.run()
        }
    }

    fun clear() {
        val notify = token != null || request != null
        reset()
        if (notify) changed.run()
    }

    private fun reset() {
        handler.removeCallbacks(expire)
        try {
            death?.let { token?.unlinkToDeath(it, 0) }
        } catch (_: RuntimeException) {
            // The camera process may already have died.
        }
        token = null
        death = null
        request = null
        completed = false
    }

    private companion object {
        const val MAX_EVENT_AGE_MS = 1000L
        const val COMPLETION_GRACE_MS = 3000L
        const val COMPLETION_TOLERANCE_MS = 250L
    }
}
