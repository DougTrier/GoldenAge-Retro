/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.transfer.Receiving
import com.goldenageretro.launcher.transfer.ThemeColorSession
import com.goldenageretro.launcher.transfer.Transfer
import com.goldenageretro.launcher.transfer.TransferServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A separate foreground-only capability. No service, saved authorization or automatic restart. */
internal object ComputerThemeEditor {
    private val lock = Any()
    private var server: TransferServer? = null
    private var generation = 0L
    private val state = MutableStateFlow<Receiving>(Receiving.Off)
    val now = state.asStateFlow()

    fun generation(): Long = synchronized(lock) { generation }

    fun start(context: android.content.Context, expected: Long = generation()) {
        if (!isCurrent(expected)) return
        val address = Transfer.localAddress(context)
        if (address == null) {
            synchronized(lock) {
                if (expected == generation && server == null) state.value = Receiving.NoNetwork
            }
        } else {
            val next = TransferServer(context.applicationContext, address, Transfer.store(context),
                ThemeColorSession(context.applicationContext)) {}
            if (reserve(next, expected)) open(next) else next.stop()
        }
    }

    private fun isCurrent(expected: Long): Boolean = synchronized(lock) { expected == generation }

    private fun reserve(next: TransferServer, expected: Long): Boolean = synchronized(lock) {
        if (expected != generation || server != null) false else { server = next; true }
    }

    /** Crypto, socket and provider startup failures close the unpublished receiver and surface Failed. */
    private fun open(next: TransferServer) {
        try {
            next.start()
            val published = synchronized(lock) {
                if (server === next) {
                    state.value = Receiving.Open(next.origin, next.code, next.fingerprint)
                    true
                } else false
            }
            if (!published) next.stop()
        } catch (_: Exception) {
            next.stop()
            synchronized(lock) { if (server === next) { server = null; state.value = Receiving.Failed } }
        }
    }

    fun refresh(context: android.content.Context) {
        val live = synchronized(lock) { server } ?: return
        val address = Transfer.localAddress(context)?.hostAddress
        if (address != java.net.URI(live.origin).host) {
            val removed = synchronized(lock) {
                if (server === live) { server = null; state.value = Receiving.NoNetwork; true } else false
            }
            if (removed) live.stop()
            return
        }
        synchronized(lock) {
            if (server === live && state.value is Receiving.Open) {
                state.value = Receiving.Open(live.origin, live.code, live.fingerprint, live.locked)
            }
        }
    }

    fun stop() {
        val old = synchronized(lock) { server.also { generation++; server = null; state.value = Receiving.Off } }
        old?.stop()
    }
}
