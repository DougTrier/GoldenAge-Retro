/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreState
import com.goldenageretro.persistence.SourceGenreWrite
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

/**
 * Disposable store and owner for the440 control tests (INV-89–96/117/159/166). The real accepted SourceGameGenres
 * facade of a unique ScraperGenreImportFixture store does every write; the accepted SourceGenreControlProbe only gates,
 * loses a reply after the real commit, or fails reads, as labelled deterministic fault injection. No network, vault
 * key, account, sign-in or personal namespace.
 */
internal class SourceGenreControlsFixture {
    val store = ScraperGenreImportFixture()
    val probe = SourceGenreControlProbe(SourceGenreControlAccess.of(store.source))
    /** A test-owned Main scope that outlives one composition, as a longer-lived integration owner would. */
    val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** All operation receipts in the disposable store; a control acknowledgment always adds one. */
    fun receiptCount(): Long = store.database().use { db ->
        db.prepare("SELECT COUNT(*) FROM operation_receipt").use { check(it.step()); it.getLong(0) }
    }

    fun state() = runBlocking { store.source.state() }

    fun close() {
        owner.cancel()
        store.close()
    }
}

/**
 * Root C1 test-only wrapper around a REAL access: when [holdNext] is set, the next state read is performed for real,
 * its snapshot kept in [heldSnapshot], and only then held at the gate before being returned unchanged. It never
 * fabricates a state or a reply; controls pass straight through. Used to deliver an old read after a change.
 */
internal class SnapshotHeldAccess(private val inner: SourceGenreControlAccess) : SourceGenreControlAccess {
    @Volatile var holdNext: CompletableDeferred<Unit>? = null
    @Volatile var heldSnapshot: SourceGenreState? = null
    val held = MutableStateFlow(false)
    val reads = MutableStateFlow(0)

    override suspend fun state(): SourceGenreState {
        val read = inner.state()
        holdNext?.let { gate ->
            holdNext = null
            heldSnapshot = read
            held.value = true
            gate.await()
        }
        reads.value = reads.value + 1
        return read
    }

    override suspend fun control(request: SourceGenreControl): SourceGenreWrite = inner.control(request)
}
