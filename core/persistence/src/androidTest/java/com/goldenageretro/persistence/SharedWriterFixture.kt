/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue

/** Existing-table progress of the real scan route (baseline 200), read through the store. */
internal data class SharedWriterProgress(val generations: Long, val observations: Long, val headRevision: Long,
    val headEntries: Long)

/** One real background scan: its controller status, browse result and wall-clock bounds. */
internal data class ScanRun(val status: LibraryScanStatus, val browse: LibraryBrowseResult, val startedNanos: Long,
    val finishedNanos: Long)

/**
 * The store-owned navigation lane and foreground queue of a real large-library store, beside real bounded scan work
 * (baseline 200). Holds are a real store transaction on the same admission and writer connection that scans use,
 * waiting on a finite gate the helper releases itself. Nothing here is a new production hook.
 */
internal class SharedWriter(val library: LargeLibrary) {
    val store: DurableStore get() = library.store

    fun slot(surface: NavigationSurface = NavigationSurface.Primary, workspace: UUID = UUID.randomUUID()) =
        NavigationSlot(workspace, surface, CheckpointKind.Manual)

    fun payload(query: String): NavigationPayload =
        NavigationCodec.encode(PaneNavigation(ManualLocation(NavigationToken("intro.home"), 1, query)))

    /** A Put of [query], expecting [previous]'s outcome when given, otherwise the handle's last read revision. */
    fun plan(handle: NavigationHandle, query: String, previous: NavigationTicket? = null,
        cadence: CheckpointCadence = CheckpointCadence.Immediate): NavigationPlan {
        val read = handle.current.value.snapshot
        val expected = previous?.let { NavigationRevision.After(it) } ?: NavigationRevision.At(read.revision ?: 0)
        return NavigationPlan(read.status.generation, read.status.epoch, UUID.randomUUID(), expected, payload(query),
            cadence = cadence)
    }

    suspend fun open(queue: NavigationQueue, slot: NavigationSlot): NavigationHandle {
        val opened = queue.open(slot, UUID.randomUUID())
        assertTrue("prerequisite: the slot opens ($opened)", opened is NavigationOpen.Opened)
        return (opened as NavigationOpen.Opened).handle
    }

    fun accepted(admission: NavigationAdmission): NavigationTicket {
        assertTrue("prerequisite: the ticket is accepted ($admission)", admission is NavigationAdmission.Accepted)
        return (admission as NavigationAdmission.Accepted).ticket
    }

    suspend fun durable(ticket: NavigationTicket): NavigationResult.Durable {
        val result = ticket.await().result
        assertTrue("the ticket is durable ($result)", result is NavigationResult.Durable)
        return result as NavigationResult.Durable
    }

    fun query(read: NavigationRead?): String? =
        ((read?.decoded as? NavigationDecoded.State)?.value as? PaneNavigation)?.current?.let { it as? ManualLocation }
            ?.query

    /**
     * Runs [block] while a real store transaction is held open on the shared admission and writer, after it has
     * entered; the gate is released in finally and the holder joined, so no hold outlives its test.
     */
    suspend fun <T> holding(block: suspend () -> T): T = coroutineScope {
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val holder = launch { store.assetTransaction { entered.complete(Unit); gate.await() } }
        try {
            entered.await()
            block()
        } finally {
            gate.complete(Unit)
            holder.join()
        }
    }

    /**
     * The production scan route over the fixture's provider tree with [added] more valid cartridges in root-0
     * "System 2" (numbered from [first]): controller scan with preparation and publication, then browse publication.
     */
    suspend fun scan(added: Int, first: Int = 0): ScanRun {
        val f = library.f
        val bytes = LargeLibrary.cartridge()
        val extra = (first until first + added).associate { "System 2/Added %04d.gbc".format(it) to bytes }
        f.treeFiles = f.treeFiles + ("root-0" to f.treeFiles.getValue("root-0") + extra)
        val started = SystemClock.elapsedRealtimeNanos()
        val disjoint = RootScopeProofVerifier { _, _ ->
            RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
        }
        val status = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, disjoint) },
            publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true,
            fastPath = true).scanGames()
        val browse = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        return ScanRun(status, browse, started, SystemClock.elapsedRealtimeNanos())
    }

    /** The head entries of the added cartridges, by their own source-document prefix. */
    suspend fun addedInHead(): Long = library.f.count("library_browse_entry",
        "browseId=(SELECT browseId FROM library_browse_head WHERE scopeKind='local_library') AND " +
            "substr(sourceDocumentId,1,26)='root-0-file-System 2/Added'")

    suspend fun progress(): SharedWriterProgress = SharedWriterProgress(library.f.count("scan_generation"),
        library.f.count("scan_observation"), store.assetTransaction {
            usePrepared("SELECT revision FROM library_browse_head WHERE scopeKind='local_library'") {
                check(it.step()); it.getLong(0)
            }
        }, library.headCount())

    /**
     * Runs [block] with the debug transaction probe failing the first real transaction that reaches [step] (only
     * transactions that record user or navigation state reach it, never scan work); restored in finally.
     */
    suspend fun <T> failingAt(step: TransactionStep, block: suspend () -> T): T {
        var armed = true
        TransactionProbe.onStep = { reached, _ ->
            if (armed && reached == step) {
                armed = false
                throw IllegalStateException("injected $step failure")
            }
        }
        return try { block() } finally { TransactionProbe.onStep = { _, _ -> } }
    }
}
