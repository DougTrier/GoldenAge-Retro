/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Faster full scans (IMPLEMENTATION-BASELINE-39): single-folder files prepared inside each batch's transaction must
 * publish exactly what the five-step path publishes. Doug: "Is there a way to quickly scan large libraries with out
 * breaking it".
 */
@RunWith(AndroidJUnit4::class)
class BatchedPreparationTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val nested = RootScopeProofVerifier { first, second ->
        when (first.treeDocumentId to second.treeDocumentId) {
            "root-0" to "root-1" -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            "root-1" to "root-0" -> RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
            else -> error("Unexpected proof")
        }
    }

    private fun cartridge(seed: Int): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "T$seed".padEnd(4, 'X').forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private class Outcome(val status: LibraryScanStatus, val entries: List<String>, val items: List<String>, val inlined: Int, val commits: Int)

    /** Everything a scan publishes and prepares, without build- or identity-specific values, so two stores compare. */
    private suspend fun scan(f: LibraryScanFixture, inline: Boolean, verifier: RootScopeProofVerifier,
        clock: () -> Long = System::nanoTime): Outcome {
        val inlined = AtomicInteger()
        val commits = AtomicInteger()
        val status = f.controller(preparation = {
            LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(f.store, inline = inline, checkpoint = { _, label ->
                if (label == "inline") inlined.incrementAndGet()
                if (label == "commit") commits.incrementAndGet()
            }, clock = clock), { SourceObservationDiscovery.forStore(f.store) }, verifier)
        }, publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()
        val entries = f.store.assetTransaction {
            usePrepared("SELECT e.documentId, e.disposition, e.classification, e.platformId, e.reason, e.candidateGameId IS NULL " +
                "FROM library_projection_head h JOIN library_projection_entry e ON e.buildId=h.buildId ORDER BY e.documentId") {
                buildList { while (it.step()) add((0..5).joinToString("|") { i -> if (it.isNull(i)) "-" else it.getText(i) }) }
            }
        }
        val items = f.store.assetTransaction {
            usePrepared("SELECT rootId='' , documentId, kind, reason, gameId IS NULL, ownerRootId=rootId FROM library_preparation_item " +
                "WHERE actionId=(SELECT actionId FROM library_preparation ORDER BY rowid DESC LIMIT 1) ORDER BY documentId, rootId") {
                buildList { while (it.step()) add((1..5).joinToString("|") { i -> if (it.isNull(i)) "-" else it.getText(i) }) }
            }
        }
        // Folder IDs are random per store, so rows are compared as sorted sets, never by folder-ID order.
        return Outcome(status, entries.sorted(), items.sorted(), inlined.get(), commits.get())
    }

    private suspend fun single(inline: Boolean, clock: () -> Long = System::nanoTime): Outcome {
        var outcome: Outcome? = null
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to (0 until 40).associate { "System ${it % 4}/Game $it.gbc" to cartridge(it) } + ("readme.txt" to ByteArray(10)))
            f.roots(1)
            outcome = scan(f, inline, single, clock)
        }
        return requireNotNull(outcome)
    }

    @Test fun aSingleFolderLibraryPreparedInBatchesPublishesExactlyWhatTheFiveStepPathDoes() = runBlocking {
        val batched = single(inline = true)
        val stepwise = single(inline = false)
        assertTrue("$batched.status", batched.status is LibraryScanStatus.Published)
        assertEquals("every file was prepared inside a batch", 41, batched.inlined)
        assertEquals("the five-step path batches nothing", 0, stepwise.inlined)
        assertEquals("the same published entries", stepwise.entries, batched.entries)
        assertEquals("the same prepared items", stepwise.items, batched.items)
        assertEquals(41, batched.entries.size)
    }

    /**
     * INV-173 (IMPLEMENTATION-BASELINE-49): a batch also ends when its work has taken too long, because the write lock it
     * holds is what a user's own edit waits behind. With a clock that jumps a second per reading, every batch closes
     * after its first file; the result must not change, and the commits must.
     */
    @Test fun aSlowBatchEndsEarlyAndPublishesExactlyTheSame() = runBlocking {
        val seconds = java.util.concurrent.atomic.AtomicLong()
        val slow = single(inline = true) { seconds.addAndGet(1_000_000_000L) }
        val normal = single(inline = true)
        val stepwise = single(inline = false)
        assertTrue("${slow.status}", slow.status is LibraryScanStatus.Published)
        assertEquals("every file was still prepared inside a batch", 41, slow.inlined)
        assertTrue("a slow clock makes many more, smaller commits: ${slow.commits} vs ${normal.commits}", slow.commits >= 41 && slow.commits > normal.commits * 4)
        assertEquals("the same published entries", stepwise.entries, slow.entries)
        assertEquals("the same prepared items", stepwise.items, slow.items)
    }

    private suspend fun overlap(inline: Boolean, withoutDescriptor: Boolean = false): Outcome {
        var outcome: Outcome? = null
        withLibraryScanFixture { f ->
            f.overlap = true; f.extraOrdinaryDocuments = 6
            // Without the playlist, no disc-set check proves the folders' relation first: preparation must ask for it.
            if (withoutDescriptor) f.omittedDocumentIds = setOf("root-1-entry")
            f.roots(2)
            outcome = scan(f, inline, nested)
        }
        return requireNotNull(outcome)
    }

    @Test fun aFileWhoseFoldersStillNeedAProofIsNeverBatched() = runBlocking {
        val batched = overlap(inline = true, withoutDescriptor = true)
        val stepwise = overlap(inline = false, withoutDescriptor = true)
        assertTrue("${batched.status}", batched.status is LibraryScanStatus.Published)
        assertEquals(stepwise.entries, batched.entries)
        assertEquals(stepwise.items, batched.items)
    }

    @Test fun filesTwoFoldersSeeStillTakeTheProofPathAndPublishTheSameResult() = runBlocking {
        val batched = overlap(inline = true)
        val stepwise = overlap(inline = false)
        assertTrue("${batched.status}", batched.status is LibraryScanStatus.Published)
        // Files owned by another folder, and any needing a proof first, go the five-step way; the result must not differ.
        assertTrue("some files needed the five-step path: ${batched.inlined} of ${batched.items.size}", batched.inlined < batched.items.size)
        assertEquals(stepwise.entries, batched.entries)
        assertEquals(stepwise.items, batched.items)
    }
}
