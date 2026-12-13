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
import android.os.IBinder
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
import kotlinx.coroutines.withContext

/** Main-thread ownership. A notification Stop is itself a new Android service start. */
internal class ScanServiceStarts {
    private var latest: Int? = null
    var owner: String? = null
        private set

    fun promoted(startId: Int, token: String?) {
        latest = startId
        owner = token
    }

    fun stopAction(startId: Int): Boolean {
        if (latest == null) return false
        latest = startId
        return true
    }

    fun current(token: String?, runningOwner: String?): Boolean =
        token != null && token == owner && token == runningOwner

    fun stopIfIdle(running: Boolean, stop: (Int) -> Boolean): Boolean {
        val id = latest ?: return false
        // Android also checks for a newer start submitted but not yet delivered to onStartCommand.
        if (running || !stop(id)) return false
        clear()
        return true
    }

    fun clear(): Int? {
        val id = latest
        latest = null
        owner = null
        return id
    }
}

/**
 * Keeps a user-started scan alive while another app, such as an emulator, is in front (IMPLEMENTATION-BASELINE-38).
 * Its ongoing notification names Goldenage Retro, as Doug asked, shows live counts and offers Stop. It never starts or
 * resumes a scan: START_NOT_STICKY, and it exists only while [ScanSession] runs one.
 */
class ScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val starts = ScanServiceStarts()
    private var updates: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // A queued completion may reach Main after another scan has already claimed the session.
        scope.launch { ScanSession.running.collect { running -> if (!running) stopIfIdle() } }
    }

    private fun stopIfIdle() {
        if (starts.stopIfIdle(ScanSession.running.value, ::stopSelfResult)) updates?.cancel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.identifier
        if (intent?.action == ACTION_STOP) {
            if (!starts.stopAction(startId)) {
                // A late notification started a plain service after its original scan had already ended.
                stopSelfResult(startId)
            } else {
                if (starts.current(token, ScanSession.owner)) ScanSession.stop(this, token)
                stopIfIdle()
            }
            return START_NOT_STICKY
        }
        updates?.cancel()
        channel(this)
        val first = notification(this, null, token)
        // Android may refuse once its dataSync time limit is spent (INV-602): the scan stops cleanly, never a crash.
        try { startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        catch (_: IllegalStateException) {
            if (token != null) ScanSession.stop(this, token)
            starts.clear()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        // A scan can end before Android starts this service (baseline 40: twenty mashed starts of a scan with nothing to
        // scan). The service still had to reach the foreground first; now it leaves at once.
        starts.promoted(startId, token)
        stopIfIdle()
        if (starts.current(token, ScanSession.owner)) updates = scope.launch(Dispatchers.Default) {
            val reader = ScanProgressReader.open(this@ScanService)
            val manager = getSystemService(NotificationManager::class.java)
            while (isActive) {
                delay(UPDATE_MILLIS)
                val progress = try {
                    reader.read()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: continue
                val next = notification(this@ScanService, progress, token)
                withContext(Dispatchers.Main.immediate) {
                    if (starts.current(token, ScanSession.owner)) manager.notify(ID, next)
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15's dataSync limit ended the scan's foreground time (audit A-17, INV-602): stop the scan and the service. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        starts.owner?.let { ScanSession.stop(this, it) }
        updates?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(starts.clear() ?: startId)
    }

    override fun onDestroy() { starts.clear(); scope.cancel(); super.onDestroy() }

    companion object {
        internal const val CHANNEL = "goldenage_retro_scans"
        internal const val ID = 4717
        private const val ACTION_STOP = "com.goldenageretro.launcher.action.STOP_SCAN"
        private const val UPDATE_MILLIS = 3_000L

        fun start(context: Context, token: String? = ScanSession.owner) {
            val intent = Intent(context, ScanService::class.java).setIdentifier(token)
            // Refused once Android's time limit is spent (INV-602): the scan goes on while Goldenage is in front.
            // Cancellation is an IllegalStateException too, and is never absorbed (INV-697, batch 2).
            try { context.startForegroundService(intent) } catch (refused: IllegalStateException) {
                if (refused is java.util.concurrent.CancellationException) throw refused
            }
        }

        /** "Goldenage Retro scans": a channel named for the app so it is never mistaken for another one. */
        internal fun channel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.scan_channel_name),
                NotificationManager.IMPORTANCE_LOW).apply { description = context.getString(R.string.scan_channel_description) })
        }

        /** Counts only, never a file or folder path. */
        internal fun notification(context: Context, progress: ScanProgress?, token: String? = null): Notification {
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(context, 1,
                Intent(context, ScanService::class.java).setAction(ACTION_STOP).setIdentifier(token),
                PendingIntent.FLAG_IMMUTABLE)
            val numbers = NumberFormat.getIntegerInstance()
            val text = progress?.takeUnless { it.awaitingObservations() }?.let {
                val files = context.resources.getQuantityString(
                    R.plurals.scan_notification_files,
                    it.filesChecked.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    numbers.format(it.filesChecked),
                )
                val folders = context.resources.getQuantityString(
                    R.plurals.scan_notification_folders,
                    it.foldersChecked.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    numbers.format(it.foldersChecked),
                )
                context.getString(R.string.scan_notification_counts, files, folders)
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
