/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exclusive wire access, but never hold the wire monitor across vault or socket admission. */
internal class SmbLane<C : Any> {
    private val pool = HashMap<String, C>()
    private var opening: CountDownLatch? = null
    private var generation = 0L

    @Synchronized
    fun retire(close: (C) -> Unit) {
        generation++
        pool.values.forEach(close)
        pool.clear()
    }

    fun <T> use(
        name: String,
        listing: Boolean,
        cancelled: () -> Boolean,
        valid: () -> Unit,
        open: () -> C,
        alive: (C) -> Boolean,
        close: (C) -> Unit,
        action: (C) -> T,
    ): T {
        val ticket = synchronized(this) { generation }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(35)
        while (true) {
            if (cancelled() || Thread.currentThread().isInterrupted) throw SmbFailure(SmbProblem.Closed)
            var leader = false
            val signal = synchronized(this) {
                if (generation != ticket) throw SmbFailure(SmbProblem.Closed)
                valid()
                if (listing) pool.keys.filter { it != name }.forEach { pool.remove(it)?.let(close) }
                pool[name]?.let { client ->
                    if (alive(client)) {
                        try { return action(client) }
                        catch (failure: SmbFailure) {
                            if (failure.problem !in setOf(SmbProblem.NotFound, SmbProblem.NotAFolder, SmbProblem.AccessDenied)) {
                                pool.remove(name)
                                close(client)
                            }
                            throw failure
                        }
                    }
                    pool.remove(name)
                    close(client)
                }
                opening ?: CountDownLatch(1).also { opening = it; leader = true }
            }
            if (!leader) {
                if (System.nanoTime() >= deadline) throw SmbFailure(SmbProblem.TimedOut)
                try { signal.await(100, TimeUnit.MILLISECONDS) }
                catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw SmbFailure(SmbProblem.Closed)
                }
                continue
            }
            try {
                val fresh = open()
                try {
                    synchronized(this) {
                        if (ticket != generation || cancelled()) throw SmbFailure(SmbProblem.Closed)
                        valid()
                        pool[name] = fresh
                    }
                } catch (failure: Throwable) {
                    close(fresh)
                    throw failure
                }
            } finally {
                synchronized(this) { opening = null }
                signal.countDown()
            }
        }
    }
}
