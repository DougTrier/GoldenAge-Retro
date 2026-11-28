/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.content.Context
import com.goldenageretro.launcher.ScanSession
import com.goldenageretro.persistence.ContentHashTarget
import com.goldenageretro.persistence.GameContentHashes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serializes stop/start passes so a new pass never overlaps a previously cancelled pass that is still unwinding
 * blocking storage I/O (GA-FA-12).
 */
internal class SerialPassRunner(private val scope: CoroutineScope) {
    private val passMutex = Mutex()
    @Volatile private var job: Job? = null

    fun start(work: suspend () -> Unit): Job = synchronized(this) {
        val current = job
        if (current != null && current.isActive) return current
        val previous = current
        scope.launch {
            previous?.join()
            currentCoroutineContext().ensureActive()
            passMutex.withLock {
                currentCoroutineContext().ensureActive()
                work()
            }
        }.also { job = it }
    }

    fun stop() {
        synchronized(this) { job }?.cancel()
    }

    suspend fun awaitCurrentPass(pass: Job? = synchronized(this) { job }) {
        pass?.join()
    }
}

/**
 * The pass after a scan. In 1.33.0.0 it only signals the scan's finish (INV-873): Games stored twice is off (Doug,
 * 2026-11-25), so no content proofs are gathered, no renamed file is merged and no copy is hidden. [run] keeps the
 * proof pass (slice 1 of docs/plans/LIBRARY-ALIASES-DESIGN.md; INV-541) for its tests only: it records proofs and
 * hides renamed copies, and nothing in 1.33.0.0 calls it.
 */
internal object ContentHashWork {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runner = SerialPassRunner(scope)

    /** Starts one pass unless one is under way; waits for any cancelled prior pass to unwind before starting (GA-FA-12). */
    fun start(context: Context) {
        val app = context.applicationContext
        runner.start {
            try {
                // Games stored twice is off in 1.33.0.0 (Doug, 2026-11-25, after Codex's eighth release re-audit):
                // no content proofs are gathered after a scan, no renamed file is merged into its old card and no
                // network copy is hidden in favor of the device's (INV-829 waits for a later update). Every file is
                // its own card. The waiters still see the scan's finish (INV-873).
                ScanSession.proofsSettled(app)
            }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
                // The store refused or changed; the next scan tries again.
            }
        }
    }

    /** Stops the pass under way, so a game starting never shares the storage with it. */
    fun stop() { runner.stop() }

    /** Waits for the captured pass; cancelling the waiter never cancels the separately owned worker. */
    internal suspend fun awaitCurrentPass(pass: Job? = null) {
        if (pass != null) pass.join() else runner.awaitCurrentPass()
    }

    /** One pass over every nominated file; the number recorded. [read] answers a file's hash, or null if unreadable. */
    internal suspend fun run(hashes: GameContentHashes, read: suspend (ContentHashTarget) -> String?): Int {
        var recorded = 0
        var after: ContentHashTarget? = null
        while (true) {
            val batch = hashes.nominated(after)
            if (batch.isEmpty()) {
                hashes.reconcileRelocations()
                return recorded
            }
            for (target in batch) {
                currentCoroutineContext().ensureActive()
                val hash = read(target) ?: continue
                if (hashes.record(target, hash)) recorded++
            }
            after = batch.last()
        }
    }
}
