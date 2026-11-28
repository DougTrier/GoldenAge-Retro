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

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.HandlerThread
import com.goldenageretro.peer.net.NetworkWatch

/**
 * Android's default network, watched only while the BBS is on or a call is placed (IMPLEMENTATION-BASELINE-541; QA-09.16,
 * AV-10), through the approved ACCESS_NETWORK_STATE ("notice a network change and re-find the friend instead of hanging").
 *
 * - **One callback for the whole process**, registered by the first [subscribe] and unregistered, that very instance, by
 *   the last close: Android limits callbacks per app and throws past the limit (coil #2567), and unregistering an instance
 *   it does not know throws too (flutter #68265).
 * - Its reports go to [NetworkWatch], which decides what they mean (a late loss of a replaced network is not "offline").
 *   They arrive on this watch's own thread, with the starting point read there too, so they are taken in order.
 * - A callback Android refuses leaves nothing known: nothing then says "no network", and connections keep their own timers.
 */
object AndroidNetworkWatch {
    private val watch = NetworkWatch()
    private var users = 0
    private var registered: Registration? = null
    /** The callback whose reports count; a report from one already unregistered is dropped. Guarded by [watch]. */
    private var live: ConnectivityManager.NetworkCallback? = null

    private class Registration(val manager: ConnectivityManager, val callback: ConnectivityManager.NetworkCallback,
        val thread: HandlerThread)

    /** False only while the watch runs and Android says this device has no network. */
    val online: Boolean get() = watch.online

    /** Callbacks registered with Android by this watch now: never more than one (tests). */
    val registrations: Int get() = synchronized(this) { if (registered != null) 1 else 0 }

    /**
     * Tells [listener] when the network is lost, comes back or moves, until the result is closed (closing twice is harmless).
     * Told on this watch's thread: the listener only notes the event.
     */
    fun subscribe(context: Context, listener: (NetworkWatch.Event) -> Unit): AutoCloseable = synchronized(this) {
        val handle = watch.listen(listener)
        if (users++ == 0) register(context.applicationContext)
        var open = true
        AutoCloseable {
            synchronized(this) {
                if (open) {
                    open = false
                    handle.close()
                    if (--users == 0) unregister()
                }
            }
        }
    }

    private fun register(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val thread = HandlerThread(THREAD).apply { start() }
        val handler = Handler(thread.looper)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = report { watch.available(network) }
            override fun onLost(network: Network) = report { watch.lost(network) }
            private fun report(what: () -> Unit) = synchronized(watch) { if (live === this) what() }
        }
        synchronized(watch) { live = callback }
        try {
            manager.registerDefaultNetworkCallback(callback, handler)
        } catch (_: RuntimeException) {
            // Too many callbacks in this process, or refused: nothing is known, so nothing claims "no network".
            synchronized(watch) { live = null }
            thread.quitSafely()
            return
        }
        registered = Registration(manager, callback, thread)
        // With no network Android reports nothing, so the starting point is asked for, on the same thread as the reports.
        handler.post { synchronized(watch) { if (live === callback) watch.initial(manager.activeNetwork) } }
    }

    private fun unregister() {
        val r = registered ?: return
        registered = null
        synchronized(watch) { live = null; watch.reset() }
        try {
            r.manager.unregisterNetworkCallback(r.callback)
        } catch (_: IllegalArgumentException) {
            // Already gone from Android's side; nothing else to give back.
        }
        r.thread.quitSafely()
    }

    private const val THREAD = "goldenage-network"
}
