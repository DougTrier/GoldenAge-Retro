/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.goldenageretro.launcher.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.InetAddress

/** Receiving mode's state: off, or open with what the computer needs (CONNECTIVITY.md "proposed experience"). */
internal sealed interface Receiving {
    data object Off : Receiving
    data object NoNetwork : Receiving
    data object Failed : Receiving
    /** Android's foreground time limit ended receiving (Android 15+); a Start from Goldenage begins again. */
    data object TimedOut : Receiving
    data class Open(val address: String, val code: String, val fingerprint: String, val locked: Boolean = false) : Receiving
}

/** The one receiving session, process-wide; opened only by the person, never by saved state (CONNECTIVITY.md). */
internal object Transfer {
    val discardWork = TransferDiscardWork()
    private val state = MutableStateFlow<Receiving>(Receiving.Off)
    val now: StateFlow<Receiving> get() = state.asStateFlow()
    internal fun set(value: Receiving) { state.value = value }
    @Volatile internal var server: TransferServer? = null
    @Volatile private var journal: TransferStore? = null

    /** The one receiving journal, read once per process. */
    fun store(context: Context): TransferStore = journal ?: synchronized(this) {
        journal ?: TransferStore(context.applicationContext).also { journal = it }
    }

    fun start(context: Context) {
        if (state.value is Receiving.Open) return
        // Android may refuse a foreground start once its time limit is spent (INV-602): said, never a crash.
        try { context.startForegroundService(Intent(context, TransferService::class.java).setAction(TransferService.ACTION_START)) }
        catch (_: IllegalStateException) { state.value = Receiving.TimedOut }
    }

    fun stop(context: Context) {
        context.startService(Intent(context, TransferService::class.java).setAction(TransferService.ACTION_STOP))
    }

    /** The local network's own IPv4 address (Wi-Fi or Ethernet), or null; mobile data is never served on. */
    fun localAddress(context: Context): InetAddress? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = manager.activeNetwork ?: return null
        val caps = manager.getNetworkCapabilities(network) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return null
        return manager.getLinkProperties(network)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
    }
}

/**
 * Keeps receiving open behind a game while the person wants it (IMP-16.04): a data-sync foreground service with a
 * notification and its Stop. It ends after five minutes with no data, when the network changes away, or on Stop, and
 * never restarts by itself; a later session needs the person's Start again, while a remembered computer reconnects
 * without the code.
 */
internal class TransferService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    /** Monotonic (INV-222, INV-603): a clock set back never keeps receiving open past its idle limit. */
    @Volatile private var lastActivity = android.os.SystemClock.elapsedRealtime()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> open()
            else -> close()
        }
        return START_NOT_STICKY
    }

    private fun open() {
        if (Transfer.server != null) return
        try { startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        catch (_: IllegalStateException) { Transfer.set(Receiving.TimedOut); stopSelf(); return } // INV-602
        val address = Transfer.localAddress(this) ?: run { Transfer.set(Receiving.NoNetwork); close(); return }
        val server = TransferServer(this, address, Transfer.store(this)) { lastActivity = android.os.SystemClock.elapsedRealtime() }
        try { server.start() } catch (_: Exception) { Transfer.set(Receiving.Failed); close(); return }
        Transfer.server = server
        lastActivity = android.os.SystemClock.elapsedRealtime()
        Transfer.set(Receiving.Open(server.origin, server.code, server.fingerprint))
        handler.postDelayed(object : Runnable {
            override fun run() {
                val live = Transfer.server ?: return
                val stillHere = Transfer.localAddress(this@TransferService) == address
                if (!stillHere || android.os.SystemClock.elapsedRealtime() - lastActivity > IDLE_MS) { close(); return }
                // The code shown follows the server's, which changes after a pairing or five wrong tries; ten lock it.
                (Transfer.now.value as? Receiving.Open)?.let {
                    if (it.code != live.code || it.locked != live.locked) Transfer.set(it.copy(code = live.code, locked = live.locked))
                }
                handler.postDelayed(this, TICK_MS)
            }
        }, TICK_MS)
    }

    private fun close() {
        handler.removeCallbacksAndMessages(null)
        Transfer.server?.stop()
        Transfer.server = null
        if (Transfer.now.value is Receiving.Open) Transfer.set(Receiving.Off)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android 15's dataSync limit (6 h a day) ended receiving (audit A-17, INV-602): stop at once and say so. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        close()
        Transfer.set(Receiving.TimedOut)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        Transfer.server?.stop()
        Transfer.server = null
        if (Transfer.now.value is Receiving.Open) Transfer.set(Receiving.Off)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.transfer_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, TransferService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.mipmap.ic_launcher).setOngoing(true)
            .setContentTitle(getString(R.string.transfer_receiving))
            .addAction(Notification.Action.Builder(null, getString(R.string.transfer_stop), stop).build()).build()
    }

    companion object {
        const val ACTION_START = "com.goldenageretro.launcher.transfer.START"
        const val ACTION_STOP = "com.goldenageretro.launcher.transfer.STOP"
        private const val NOTIFICATION = 1601
        private const val CHANNEL = "transfer"
        private const val IDLE_MS = 5 * 60 * 1000L
        private const val TICK_MS = 15_000L
    }
}
