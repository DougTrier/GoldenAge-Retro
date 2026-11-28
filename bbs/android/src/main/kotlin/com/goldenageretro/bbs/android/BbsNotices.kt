/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.peer.relay.NostrEvent

/**
 * The notices while Goldenage is not in front (IMPLEMENTATION-BASELINE-83 and 653; INV-146, INV-286, INV-296 as amended):
 * silent heads-ups, at most once per friend per [QUIET_MS], tap to open the BBS page. With Goldenage in front nothing is
 * posted: every page shows the call (INV-316).
 *
 * - **A call:** "BBS call: Mike" with their number and two buttons, Let in for 1 hour and Decline ([BbsCallActions]),
 *   a pop-up for Android's few seconds, then kept quietly in the shade only while they wait
 *   ([com.goldenageretro.bbs.CallNoticeRule.KEPT_MS]). Doug: "Not something that needs to nag, just notify".
 * - **A friend joined:** "Mike joined your BBS", no buttons, gone after a minute.
 */
class BbsNotices(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var waiting = emptySet<String>()
    private var connected = emptySet<String>()

    init {
        manager.createNotificationChannel(channel(context))
    }

    /** Compares the engine's waiting callers and connected friends with the last look and posts what is new. */
    fun look(engine: BbsEngine) {
        val (waiting, nowConnected) = try {
            engine.sysop { desk, host ->
                desk.waiting().associate { NostrEvent.hex(it.fingerprint) to (it.name to it.number) } to
                    host.connected().associate { NostrEvent.hex(it.fingerprint) to it.name }
            }
        } catch (e: InterruptedException) {
            // Being stopped is not a failed look: the stop is passed on so the watcher ends (a swallowed one kept an old
            // watcher running into the next turn-on and doubled every notice; found on the Flip 2, 2026-09-29).
            Thread.currentThread().interrupt()
            return
        } catch (_: Exception) { return }
        observe(waiting.mapValues { it.value.first }, nowConnected, waiting.mapValues { it.value.second })
    }

    /**
     * One look: [nowWaiting] and [nowConnected] map each caller's key to their name, [numbers] a waiting caller's key to
     * their BBS number; what is new is posted.
     */
    fun observe(nowWaiting: Map<String, String>, nowConnected: Map<String, String>, numbers: Map<String, String> = emptyMap()) {
        for ((key, name) in nowWaiting) if (key !in waiting) postCall(key, name, numbers[key])
        // A caller no longer waiting (let in, declined, gone) has their call notice withdrawn at once (baseline 655).
        for (key in com.goldenageretro.bbs.CallNoticeRule.withdrawn(waiting, nowWaiting.keys)) cancelCall(key)
        for ((key, name) in nowConnected) if (key !in connected) post(key, context.getString(R.string.bbs_notice_joined, name))
        waiting = nowWaiting.keys
        connected = nowConnected.keys
    }

    /** Withdraws [key]'s call notice only: a joined notice that replaced it under the same number is left alone. */
    private fun cancelCall(key: String) {
        val id = noticeId(key)
        val call = context.getString(R.string.bbs_notice_call, "")
        manager.activeNotifications.firstOrNull { it.id == id }?.takeIf {
            it.notification.extras.getString(Notification.EXTRA_TITLE)?.startsWith(call) == true
        }?.let { manager.cancel(id) }
    }

    /**
     * A caller waiting: their name and number, Let in for 1 hour and Decline; a pop-up for Android's few seconds, then kept
     * quietly in the shade only while they wait (INV-296 as amended in baselines 653 and 655).
     */
    private fun postCall(key: String, name: String, number: String?) {
        fun button(letIn: Boolean, label: Int): Notification.Action {
            val sent = PendingIntent.getBroadcast(context, 0, BbsCallActions.intent(context, key, letIn),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return Notification.Action.Builder(null, context.getString(label), sent).apply {
                // Android 12+ asks for the unlock before letting anyone in; the receiver refuses a locked device on every version.
                if (letIn && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) setAuthenticationRequired(true)
            }.build()
        }
        post(key, context.getString(R.string.bbs_notice_call, name),
            number?.let { context.getString(R.string.bbs_caller_number, it) },
            com.goldenageretro.bbs.CallNoticeRule.KEPT_MS,
            listOf(button(true, R.string.bbs_notice_let_in), button(false, R.string.bbs_decline)))
    }

    private fun post(key: String, text: String, line: String? = null, timeout: Long = TIMEOUT_MS,
                     actions: List<Notification.Action> = emptyList()) {
        if (AndroidBbs.inFront) return
        val now = clock()
        if (!AndroidBbs.reserveNotice(context, key, now)) return
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            putExtra(AndroidBbs.EXTRA_OPEN, AndroidBbs.OPEN_BBS)
            // The Goldenage already open is brought back and told, never a second copy (found on API 37).
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        // A fresh intent each time: updating an old one keeps its old launch flags and the BBS page would not open.
        val tap = open?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT) }
        val notice = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.bbs_notification)
            .setContentTitle(text)
            .setContentText(line ?: context.getString(R.string.bbs_notice_tap))
            .setAutoCancel(true)
            .setTimeoutAfter(timeout)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SOCIAL)
            .apply { if (tap != null) setContentIntent(tap) }
            .apply { actions.forEach { addAction(it) } }
            .build()
        manager.notify(noticeId(key), notice)
    }

    companion object {
        /**
         * The notices' channel as this build defines it: heads-up but silent, never a sound or a buzz over a game (INV-146,
         * INV-213). Android keeps a channel's first settings, so this is checked here, not only on a device.
         */
        fun channel(context: Context) = NotificationChannel(CHANNEL, context.getString(R.string.bbs_notices_channel),
            NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
            description = context.getString(R.string.bbs_notices_channel_about)
        }

        const val CHANNEL = "goldenage-bbs-notices"
        const val QUIET_MS = com.goldenageretro.bbs.BbsNoticeHistory.QUIET_MS
        const val TIMEOUT_MS = 60_000L
        const val NOTICE_BASE = 0x0BB60000

        /** A friend's notice number: one per friend, so a call notice and a joined notice replace each other. */
        fun noticeId(key: String): Int = NOTICE_BASE + (key.hashCode() and 0xFFFF)
    }
}
