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
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.goldenageretro.bbs.BbsDialer

/**
 * The call this device is making, kept alive while Goldenage is not in front (IMPLEMENTATION-BASELINE-92; INV-317). The
 * owner's three-device test found it: picking a file to send opened Android's picker, Goldenage went to the background,
 * Android blocked its network (APP_BACKGROUND) and froze it, and the call ended. The SYSOP's side never did, because
 * [BbsService] is a foreground service; the caller's side now is one too, for exactly as long as the call lasts.
 *
 * - **Only while a call is live.** [AndroidBbs.dial] starts it from the Connect screen in front; it ends itself as soon as
 *   the call is over (hung up, ended, refused or never answered), and Hang up on its notification ends the call.
 * - **Never restarted by Android.** START_NOT_STICKY: if Android ends it, the call ends and is not placed again unseen.
 * - **Said plainly.** One ongoing, silent notification while the call lasts (INV-146, INV-213).
 */
class BbsCallService : Service() {
    private var watcher: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HANG_UP) {
            AndroidBbs.hangUp()
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION, notification())
        }
        running = true
        if (watcher == null) {
            // Ends the service once the call is over: never a notice, or a foreground service, left after the call.
            watcher = Thread({
                try {
                    while (!Thread.currentThread().isInterrupted && live(AndroidBbs.call)) Thread.sleep(WATCH_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                stopSelf()
            }, WATCHER_NAME).apply { isDaemon = true; start() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        watcher?.interrupt()
        watcher = null
        running = false
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(BbsService.CHANNEL, getString(R.string.bbs_channel), NotificationManager.IMPORTANCE_LOW))
        val hangUp = PendingIntent.getService(this, 0, Intent(this, BbsCallService::class.java).setAction(ACTION_HANG_UP),
            PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, BbsService.CHANNEL)
            .setSmallIcon(R.drawable.bbs_notification)
            .setContentTitle(getString(R.string.bbs_call_on_title))
            .setContentText(getString(R.string.bbs_call_on_text))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.bbs_call_hang_up), hangUp).build())
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            builder.setContentIntent(PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    companion object {
        const val NOTIFICATION = 0x0BB6
        const val ACTION_HANG_UP = "com.goldenageretro.bbs.HANG_UP"
        /** The watcher's thread name, for tests. */
        const val WATCHER_NAME = "goldenage-bbs-call"
        private const val WATCH_MS = 1_000L

        /** True while the service holds the call in the foreground; for the screens and tests. */
        @Volatile var running = false
            private set

        private val OVER = setOf(BbsDialer.Status.NOT_FOUND, BbsDialer.Status.FULL, BbsDialer.Status.DECLINED,
            BbsDialer.Status.UNAVAILABLE, BbsDialer.Status.NOT_THE_SAME_BBS, BbsDialer.Status.ENDED)

        /** Whether [call] is still being placed or connected. */
        fun live(call: BbsDialer?): Boolean = call != null && call.view.status !in OVER

        /**
         * Keeps the call going while Goldenage is not in front; call from the screen that dialled. False when Android
         * refused (started from the background on Android 12+): the call then lasts only while Goldenage is in front.
         */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, BbsCallService::class.java))
            true
        } catch (_: IllegalStateException) {
            false
        }
    }
}
