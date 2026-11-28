/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.transfer.Transfer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The nearby page's state: off, or open with what the other device needs (IMP-32.17, baseline 1063). */
internal sealed interface Nearby {
    data object Off : Nearby
    data object Starting : Nearby
    /** No Wi-Fi or Ethernet: mobile data is never served on. */
    data object NoNetwork : Nearby
    data object Failed : Nearby
    /** Android's foreground time limit refused or ended it (Android 15+). */
    data object TimedOut : Nearby
    /** Ten wrong codes closed it; a Start gives a new code. */
    data object Locked : Nearby
    /** Android would not make the hotspot: its reason (WifiManager.LocalOnlyHotspotCallback, or LocalHotspot's own). */
    data class HotspotFailed(val reason: Int) : Nearby
    /** [installed]: new copies that reported the very file sent; [different]: ones that reported another (baseline 1069). */
    data class Open(val link: String, val address: String, val code: String, val downloads: Int,
        val installed: Int = 0, val different: Int = 0,
        /** Set when this device is making the hotspot: what the other device joins first (baseline 1070). */
        val join: HotspotJoin? = null) : Nearby
}

/** The one nearby page, process-wide; opened only by the person's Start, never by saved state. */
internal object NearbyShare {
    private val state = MutableStateFlow<Nearby>(Nearby.Off)
    val now: StateFlow<Nearby> get() = state.asStateFlow()
    internal fun set(value: Nearby) { state.value = value }
    @Volatile internal var server: NearbyServer? = null

    fun start(context: Context) {
        if (state.value is Nearby.Open || state.value == Nearby.Starting) return
        state.value = Nearby.Starting
        try { context.startForegroundService(Intent(context, NearbyService::class.java).setAction(NearbyService.ACTION_START)) }
        catch (_: IllegalStateException) { state.value = Nearby.TimedOut }
    }

    /** Android 13+: make a local-only hotspot first, then open the page on it (baseline 1070). */
    fun startHotspot(context: Context) {
        if (state.value is Nearby.Open || state.value == Nearby.Starting) return
        state.value = Nearby.Starting
        try { context.startForegroundService(Intent(context, NearbyService::class.java).setAction(NearbyService.ACTION_HOTSPOT)) }
        catch (_: IllegalStateException) { state.value = Nearby.TimedOut }
    }

    fun stop(context: Context) {
        context.startService(Intent(context, NearbyService::class.java).setAction(NearbyService.ACTION_STOP))
    }
}

/**
 * Keeps the nearby page open while the person wants it: a data-sync foreground service with a notification and its
 * Stop. It closes after ten minutes with no request or byte sent, when the network changes away, after ten wrong codes,
 * or on Stop, and never restarts by itself.
 */
internal class NearbyService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    /** Monotonic: a clock set back never keeps the page open past its limit. */
    @Volatile private var lastActivity = SystemClock.elapsedRealtime()
    private var hotspot: LocalHotspot? = null
    private var join: HotspotJoin? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> open(null)
            ACTION_HOTSPOT -> hotspot()
            else -> close(Nearby.Off)
        }
        return START_NOT_STICKY
    }

    /**
     * Android 13+: the local-only hotspot, then the page on the address it brings up. Its name and password are fresh
     * each time (Android's own), and it closes with the page.
     */
    private fun hotspot() {
        if (NearbyShare.server != null || hotspot != null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) { NearbyShare.set(Nearby.HotspotFailed(LocalHotspot.ERROR_NOT_ALLOWED)); stopSelf(); return }
        try { startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        catch (_: IllegalStateException) { NearbyShare.set(Nearby.TimedOut); stopSelf(); return }
        val before = LocalInterfaces.current().flatMap { it.second }.toSet<java.net.InetAddress>()
        val made = LocalHotspot(this, handler)
        hotspot = made
        made.start(started = { credentials ->
            // Android brings the access point's address up just after onStarted; wait for it, a bounded while.
            val deadline = SystemClock.elapsedRealtime() + ADDRESS_WAIT_MS
            handler.post(object : Runnable {
                override fun run() {
                    if (hotspot !== made) return
                    val address = LocalInterfaces.appeared(before, LocalInterfaces.current(), LocalInterfaces.mobile(this@NearbyService))
                    when {
                        address != null -> { join = credentials; open(address) }
                        SystemClock.elapsedRealtime() > deadline -> close(Nearby.HotspotFailed(LocalHotspot.ERROR_NO_ADDRESS))
                        else -> handler.postDelayed(this, ADDRESS_POLL_MS)
                    }
                }
            })
        }, failed = { reason -> hotspot = null; close(Nearby.HotspotFailed(reason)) },
            stopped = { if (hotspot === made) { hotspot = null; close(Nearby.Off) } })
    }

    /**
     * Opens the page: on [given] (the hotspot just made), else on the Wi-Fi joined, else on a hotspot or tethering this
     * device already offers (Android's own hotspot, turned on by the person); never on mobile data.
     */
    private fun open(given: java.net.InetAddress?) {
        if (NearbyShare.server != null) return
        if (given == null) {
            try { startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
            catch (_: IllegalStateException) { NearbyShare.set(Nearby.TimedOut); stopSelf(); return }
        }
        val address = given ?: Transfer.localAddress(this) ?: LocalInterfaces.serving(this)
            ?: run { close(Nearby.NoNetwork); return }
        val facts = AppPackage.facts(this)?.takeUnless { it.split } ?: run { close(Nearby.Failed); return }
        Thread({
            // The file's SHA-256 is its ETag and is shown on the page: read once, off the main thread.
            val sha = runCatching { AppPackage.sha256(facts.file) }.getOrNull()
            handler.post {
                if (sha == null) { close(Nearby.Failed); return@post }
                if (NearbyShare.now.value != Nearby.Starting) { close(NearbyShare.now.value); return@post }
                val server = NearbyServer(address, facts, sha, packageName) { lastActivity = SystemClock.elapsedRealtime() }
                try { server.start() } catch (_: Exception) { close(Nearby.Failed); return@post }
                NearbyShare.server = server
                lastActivity = SystemClock.elapsedRealtime()
                publish(server)
                handler.postDelayed(object : Runnable {
                    override fun run() {
                        val live = NearbyShare.server ?: return
                        val stillHere = LocalInterfaces.current().any { (_, list) -> address in list }
                        when {
                            live.locked -> close(Nearby.Locked)
                            !stillHere || SystemClock.elapsedRealtime() - lastActivity > IDLE_MS -> close(Nearby.Off)
                            else -> { publish(live); handler.postDelayed(this, TICK_MS) }
                        }
                    }
                }, TICK_MS)
            }
        }, "goldenage-nearby-hash").apply { isDaemon = true; start() }
    }

    private fun publish(server: NearbyServer) {
        val open = Nearby.Open(server.link, server.origin.removePrefix("http://"), server.code, server.downloads,
            server.installed, server.different, join)
        if (NearbyShare.now.value != open) NearbyShare.set(open)
    }

    private fun close(then: Nearby) {
        handler.removeCallbacksAndMessages(null)
        hotspot?.close(); hotspot = null; join = null
        NearbyShare.server?.stop()
        NearbyShare.server = null
        NearbyShare.set(then)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) = close(Nearby.TimedOut)

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        hotspot?.close(); hotspot = null
        NearbyShare.server?.stop()
        NearbyShare.server = null
        val now = NearbyShare.now.value
        if (now is Nearby.Open || now == Nearby.Starting) NearbyShare.set(Nearby.Off)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.share1063_channel),
            NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, NearbyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.mipmap.ic_launcher).setOngoing(true)
            .setContentTitle(getString(R.string.share1063_sharing))
            .addAction(Notification.Action.Builder(null, getString(R.string.share1063_stop), stop).build()).build()
    }

    companion object {
        const val ACTION_START = "com.goldenageretro.launcher.share.NEARBY_START"
        const val ACTION_STOP = "com.goldenageretro.launcher.share.NEARBY_STOP"
        const val ACTION_HOTSPOT = "com.goldenageretro.launcher.share.NEARBY_HOTSPOT"
        private const val ADDRESS_WAIT_MS = 5_000L
        private const val ADDRESS_POLL_MS = 250L
        private const val NOTIFICATION = 1701
        private const val CHANNEL = "share-nearby"
        const val IDLE_MS = 10 * 60 * 1000L
        private const val TICK_MS = 2_000L
    }
}
