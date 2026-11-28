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

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.goldenageretro.bbs.CallNoticeRule

/**
 * A call notice's two buttons, Let in for 1 hour and Decline (IMPLEMENTATION-BASELINE-653; INV-286 and INV-296 as amended).
 * Never exported: only Goldenage's own notice reaches it. It answers and opens nothing: Android 12+ forbids an activity
 * started from a notification's receiver, and the game in front keeps the screen (INV-146).
 *
 * - Letting in is carried out only on an unlocked device ([CallNoticeRule.carriedOut]); Android 12+ also asks for the unlock
 *   itself before the button is sent.
 * - Only a caller waiting now is answered ([com.goldenageretro.bbs.BbsDesk.answerWaiting]): a late tap is nothing.
 * - 1 day, Always and Block stay on the BBS page.
 */
class BbsCallActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.data?.schemeSpecificPart?.takeIf { KEY.matches(it) } ?: return
        val letIn = when (intent.action) {
            ACTION_LET_IN -> true
            ACTION_DECLINE -> false
            else -> return
        }
        val app = context.applicationContext
        val pending = goAsync()
        // The BBS's own thread answers; this one only waits for it, never the main thread.
        Thread({
            try { answer(app, key, letIn) } finally { pending.finish() }
        }, THREAD).start()
    }

    companion object {
        const val ACTION_LET_IN = "com.goldenageretro.bbs.CALL_LET_IN"
        const val ACTION_DECLINE = "com.goldenageretro.bbs.CALL_DECLINE"
        private const val SCHEME = "goldenage-bbs-call"
        private const val THREAD = "goldenage-bbs-call-answer"
        private val KEY = Regex("[0-9a-f]{64}")

        /** The intent a notice button sends: the caller's key in its data, so each caller's buttons are their own. */
        fun intent(context: Context, key: String, letIn: Boolean): Intent = Intent(context, BbsCallActions::class.java)
            .setAction(if (letIn) ACTION_LET_IN else ACTION_DECLINE)
            .setData(Uri.fromParts(SCHEME, key, null))

        /** Carries out a notice's answer; false when it was refused (locked, the BBS off, or the caller gone). */
        fun answer(context: Context, key: String, letIn: Boolean): Boolean {
            val engine = BbsService.current ?: return false
            val locked = context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked ?: true
            if (!CallNoticeRule.carriedOut(letIn, locked)) return false
            val fingerprint = ByteArray(32) { key.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val done = try { engine.answerFromNotice(fingerprint, letIn) } catch (_: Exception) { false }
            if (done) context.getSystemService(NotificationManager::class.java)?.cancel(BbsNotices.noticeId(key))
            return done
        }
    }
}
