/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.goldenageretro.persistence.ScanProgress
import com.goldenageretro.persistence.ScanProgressReader
import java.text.NumberFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps a user-started scan alive while another app, such as an emulator, is in front (IMPLEMENTATION-BASELINE-38).
 * Its ongoing notification names Goldenage Retro, as Doug asked, shows live counts and offers Stop. It never starts or
 * resumes a scan: START_NOT_STICKY, and it exists only while [ScanSession] runs one.
 */
class ScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var updates: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { ScanSession.stop(this); return START_NOT_STICKY }
        channel(this)
        val first = notification(this, null)
        // Android may refuse once its dataSync time limit is spent (INV-602): the scan stops cleanly, never a crash.
        try { startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        catch (_: IllegalStateException) { ScanSession.stop(this); stopSelf(); return START_NOT_STICKY }
        foreground = true
        // A scan can end before Android starts this service (baseline 40: twenty mashed starts of a scan with nothing to
        // scan). The service still had to reach the foreground first; now it leaves at once.
        if (!ScanSession.running.value) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        if (updates == null) updates = scope.launch {
            val reader = ScanProgressReader.open(this@ScanService)
            val manager = getSystemService(NotificationManager::class.java)
            while (isActive) {
                delay(UPDATE_MILLIS)
                val progress = runCatching { reader.read() }.getOrNull() ?: continue
                manager.notify(ID, notification(this@ScanService, progress))
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15's dataSync limit ended the scan's foreground time (audit A-17, INV-602): stop the scan and the service. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        ScanSession.stop(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { foreground = false; scope.cancel(); super.onDestroy() }

    companion object {
        internal const val CHANNEL = "goldenage_retro_scans"
        internal const val ID = 4717
        private const val ACTION_STOP = "com.goldenageretro.launcher.action.STOP_SCAN"
        private const val UPDATE_MILLIS = 3_000L

        /** Main-thread state: the running service has called startForeground. */
        private var foreground = false

        fun start(context: Context) {
            val intent = Intent(context, ScanService::class.java)
            // Refused once Android's time limit is spent (INV-602): the scan goes on while Goldenage is in front.
            // Cancellation is an IllegalStateException too, and is never absorbed (INV-697, batch 2).
            try { context.startForegroundService(intent) } catch (refused: IllegalStateException) {
                if (refused is java.util.concurrent.CancellationException) throw refused
            }
        }

        /**
         * Android ends the app if a service started with startForegroundService is stopped before it calls
         * startForeground. So a stop reaches the service only once it is in the foreground; one still starting stops
         * itself when it finds the scan over. Both run on the main thread, so they cannot interleave.
         */
        fun stop(context: Context) {
            val app = context.applicationContext
            Handler(Looper.getMainLooper()).post { if (foreground) app.stopService(Intent(app, ScanService::class.java)) }
        }

        /** "Goldenage Retro scans": a channel named for the app so it is never mistaken for another one. */
        internal fun channel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.scan_channel_name),
                NotificationManager.IMPORTANCE_LOW).apply { description = context.getString(R.string.scan_channel_description) })
        }

        /** Counts only, never a file or folder path. */
        internal fun notification(context: Context, progress: ScanProgress?): Notification {
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(context, 1, Intent(context, ScanService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE)
            val numbers = NumberFormat.getIntegerInstance()
            val text = progress?.let {
                context.getString(R.string.scan_notification_counts, numbers.format(it.filesChecked), numbers.format(it.foldersChecked))
            } ?: context.getString(R.string.scan_notification_starting)
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_scan_notification)
                .setContentTitle(context.getString(R.string.scan_notification_title))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.stop_scan), stop).build())
                .build()
        }
    }
}
