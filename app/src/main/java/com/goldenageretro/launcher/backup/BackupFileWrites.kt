/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import java.io.IOException

/** Runtime-only capture stamp; every write attempt invalidates older stamps, including ABA and failed writes. */
internal class BackupWriteClock(initialRevision: Long = 0) {
    private val lock = Any()
    private var revision = initialRevision.also { require(it >= 0) }
    private var active = 0
    private var exhausted = false

    private fun advance() {
        if (revision == Long.MAX_VALUE) exhausted = true else revision++
    }
    private fun begin() = synchronized(lock) { active++; advance() }
    private fun end() = synchronized(lock) { active--; advance() }

    /** Only bookkeeping holds the monitor; the actual ordinary write keeps its existing lock/error contract. */
    fun <T> changing(action: () -> T): T {
        begin()
        try { return action() } finally { end() }
    }
    /** The selected restore phase can suspend, after its independent recovery capture has finished. */
    suspend fun <T> changingAsync(action: suspend () -> T): T {
        begin()
        try { return action() } finally { end() }
    }
    /** A stamp is valid only with no in-flight writer and a representable revision. */
    fun stamp(): Long = synchronized(lock) {
        if (active != 0 || exhausted) throw IOException("Backup file capture is unavailable")
        revision
    }
    /** Verification never waits for a writer or mistakes a failed/ABA write for stability. */
    fun verify(expected: Long) = synchronized(lock) {
        if (active != 0 || exhausted || revision != expected)
            throw IOException("Backed-up files changed during capture")
    }
}

/** The application has one process; no stamp is durable, exported or reused after process death. */
internal object BackupFileWrites {
    private val clock = BackupWriteClock()
    fun <T> changing(action: () -> T): T = clock.changing(action)
    suspend fun <T> changingAsync(action: suspend () -> T): T = clock.changingAsync(action)
    fun stamp(): Long = clock.stamp()
    fun verify(expected: Long) = clock.verify(expected)
}
