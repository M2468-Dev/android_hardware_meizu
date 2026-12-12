/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.io.FileDescriptor
import java.io.PrintWriter
import java.util.concurrent.atomic.AtomicLong
import org.meizu.awlight.manager.AwLightController

class AwLightNotificationService : NotificationListenerService() {
    private val session = nextSession.incrementAndGet()
    private var connected = false
    private val controller: AwLightController
        get() = AwLightApplication.controller(this)

    override fun onListenerConnected() {
        connected = true
        try {
            val ranking = currentRanking
            val baseline =
                activeNotifications.orEmpty().map { AwLightController.Notice.from(it, ranking) }
            controller.listenerConnected(session, baseline, currentListenerHints)
        } catch (_: RuntimeException) {
            onListenerDisconnected()
        }
    }

    override fun onListenerDisconnected() {
        connected = false
        controller.listenerDisconnected(session)
    }

    override fun onNotificationPosted(notification: StatusBarNotification?, ranking: RankingMap?) {
        if (connected && notification != null) {
            controller.notificationPosted(
                session,
                AwLightController.Notice.from(notification, ranking),
            )
        }
    }

    override fun onNotificationRemoved(
        notification: StatusBarNotification?,
        ranking: RankingMap?,
        reason: Int,
    ) {
        if (connected && notification != null) {
            controller.notificationRemoved(session, notification.key)
        }
    }

    override fun onNotificationRankingUpdate(ranking: RankingMap?) {
        if (!connected || ranking == null) return
        val ranks = ranking.orderedKeys.map { AwLightController.Rank.from(it, ranking) }
        controller.rankingsChanged(session, ranks)
    }

    override fun onListenerHintsChanged(hints: Int) {
        if (connected) controller.listenerHintsChanged(session, hints)
    }

    override fun onInterruptionFilterChanged(interruptionFilter: Int) {
        if (!connected) return
        try {
            onNotificationRankingUpdate(currentRanking)
        } catch (_: RuntimeException) {
            onListenerDisconnected()
        }
    }

    override fun onDestroy() {
        onListenerDisconnected()
        super.onDestroy()
    }

    override fun dump(fd: FileDescriptor, writer: PrintWriter, args: Array<out String>) {
        writer.print(controller.dumpSnapshot())
    }

    companion object {
        private val nextSession = AtomicLong()
    }
}
