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
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Automatic cleanup cut before the reserve check, inside a real schema 55 to 56 upgrade (baseline 196). The contained
 * failure must not let the upgrade's later manifest invalidate the unfinished retirement's recorded active authority
 * unnoticed: the journal stays byte-identical and pending, its target is retiring, the exact resume is refused by name,
 * and the exact explicit stop reconciles with every remaining byte kept. Startup itself opening is D-196-1 (observed,
 * acceptance open). Research: SQLite testing §3.2–3.4 (methodology only); same-process cuts, no power-loss claim.
 */
@RunWith(AndroidJUnit4::class)
class AutomaticCleanupSiteATest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = AutomaticCleanupFixture(context, "persistence-test-cleanup-a-${UUID.randomUUID()}.db")

    /** Restores the probe, closes the store and deletes only this owned namespace. */
    @After fun cleanup() = runBlocking { fixture.close() }

    private class Interrupted(val legacy: Legacy55, val target: UUID, val before: Map<String, String>,
        val cut: CleanupCut, val journal: ByteArray) {
        val operation: String get() = cleanupJournal(journal, "operation")
    }

    /** The first hit of [step] in cleanup before the reserve check; the upgrade kept every value and the journal. */
    private suspend fun interrupt(step: UpgradeStep): Interrupted {
        val legacy = fixture.legacy(superseded = true)
        val target = requireNotNull(legacy.superseded)
        val before = cleanupDigests(fixture.folder(target))
        val cut = CleanupCut(fixture.root, step)
        val snapshot = fixture.startup(cut)
        assertTrue("the cut happened in cleanup before the reserve check (${cut.seen})",
            cut.cutBefore(UpgradeStep.AfterSnapshot))
        fixture.assertMigrated(legacy, snapshot)
        assertNotNull("the cut found its unfinished journal", cut.journal)
        val journal = requireNotNull(cut.journal)
        assertEquals("the journal is unfinished", "false", cleanupJournal(journal, "complete"))
        assertArrayEquals("the upgrade left the unfinished journal byte-identical", journal,
            File(fixture.root, "retirement.record").readBytes())
        assertEquals("it records the pre-upgrade active authority", legacy.active.toString(),
            cleanupJournal(journal, "active"))
        assertEquals("it targets the superseded generation", target.toString(), cleanupJournal(journal, "generation"))
        return Interrupted(legacy, target, before, cut, journal)
    }

    /**
     * The later manifest's invalidation is noticed: retiring while present, the exact resume refused by its recorded
     * active authority, and the exact stop reconciling. Returns the target's remaining files after the stop.
     */
    private suspend fun reconcile(run: Interrupted): Map<String, String> {
        val store = fixture.store
        val inventory = store.inspectRecovery()
        val present = fixture.folder(run.target).exists()
        if (present) assertCleanupRetiring(inventory, run.target)
        val pending = fixture.pending(run.journal)
        assertEquals("the exact resume is refused by its recorded active authority", "Active recovery path changed",
            cleanupRefusal { store.retireGeneration(pending) })
        fixture.stop()
        val remaining = cleanupDigests(fixture.folder(run.target))
        assertEquals("the old active and any kept target are explicit choices again",
            setOfNotNull(run.legacy.active, run.target.takeIf { present }), fixture.idleChoices())
        fixture.assertUsable(run.legacy)
        return remaining
    }

    /** A01: a cut after the journal and before the fence leaves the target whole through the upgrade and the stop. */
    @Test fun a01PreparedCutIsNoticedAfterTheUpgradeAndTheStopKeepsEveryTargetByte() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementPrepared)
        assertNotEquals("no fence was published before the cut", run.operation, run.cut.manifest?.fence.toString())
        assertCleanupKept("the target is whole after the upgrade", run.before,
            cleanupDigests(fixture.folder(run.target)))
        assertCleanupKept("and after the explicit stop", run.before, reconcile(run))
    }

    /** A02: a cut after the durable fence, before any unlink: the later manifest's fence is noticed, nothing lost. */
    @Test fun a02FencedCutIsNoticedAfterTheUpgradeAndTheStopKeepsEveryTargetByte() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementFenced)
        assertEquals("the fence was durable before the cut", run.operation, run.cut.manifest?.fence.toString())
        assertCleanupKept("the target is whole after the upgrade", run.before,
            cleanupDigests(fixture.folder(run.target)))
        assertCleanupKept("and after the explicit stop", run.before, reconcile(run))
    }

    /** A03: a cut after one verified unlink: only a recorded file is gone, every other byte survives the stop. */
    @Test fun a03FileRemovedCutUnlinkedOnlyARecordedFileAndTheStopKeepsTheRest() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementFileRemoved)
        assertEquals("the fence was durable before any unlink", run.operation, run.cut.manifest?.fence.toString())
        val after = cleanupDigests(fixture.folder(run.target))
        val removed = run.before.keys - after.keys
        assertEquals("exactly one file was unlinked before the cut", 1, removed.size)
        val recorded = cleanupJournalDigests(run.journal)
        for (file in removed) {
            assertEquals("only a recorded, verified file was unlinked: $file", run.before[file], recorded[file])
        }
        assertCleanupKept("every other file is byte-identical", run.before - removed, after)
        assertCleanupKept("and survives the explicit stop", run.before - removed, reconcile(run))
    }

    /** A04: a cut after the directory unlink: every unlinked file was recorded, and the stop still reconciles. */
    @Test fun a04DirectoryRemovedCutUnlinkedOnlyRecordedFilesAndTheStopReconciles() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementDirectoryRemoved)
        assertEquals("the fence was durable before any unlink", run.operation, run.cut.manifest?.fence.toString())
        assertEquals("every unlinked file was recorded with its verified bytes", run.before,
            cleanupJournalDigests(run.journal))
        assertFalse("the target directory is gone", fixture.folder(run.target).exists())
        assertEquals("nothing remains of the target after the stop", emptyMap<String, String>(), reconcile(run))
    }

    /** A05: a cut after the completion journal is durable: no residue, and the later cleanup retires the old active. */
    @Test fun a05CompletedCutLeavesNothingPendingAndTheLaterCleanupProceeds() = runBlocking {
        val legacy = fixture.legacy(superseded = true)
        val target = requireNotNull(legacy.superseded)
        val cut = CleanupCut(fixture.root, UpgradeStep.RetirementCompleted)
        val snapshot = fixture.startup(cut)
        assertTrue("the cut happened in cleanup before the reserve check (${cut.seen})",
            cut.cutBefore(UpgradeStep.AfterSnapshot))
        fixture.assertMigrated(legacy, snapshot)
        assertNotNull("the cut found the journal", cut.journal)
        assertEquals("the cut followed the durable completion", "true",
            cleanupJournal(requireNotNull(cut.journal), "complete"))
        assertFalse("the superseded generation was retired", fixture.folder(target).exists())
        assertFalse("the later cleanup retired the superseded old active", fixture.folder(legacy.active).exists())
        fixture.store.inspectRecovery()
        assertEquals("nothing is left to choose", emptySet<UUID>(), fixture.idleChoices())
        fixture.assertUsable(legacy)
    }

    /**
     * J01: a cut after the first journal's synced temporary. The later cleanup's own journal write then fails before
     * its sync (a cleanup failure while a prior one is unreconciled), contained; the exact metadata discard
     * reconciles.
     */
    @Test fun j01TemporaryJournalCutIsHeldPendingUntilTheExactDiscardWithEveryByteKept() = runBlocking {
        val legacy = fixture.legacy(superseded = true)
        val target = requireNotNull(legacy.superseded)
        val before = cleanupDigests(fixture.folder(target))
        val cut = CleanupCut(fixture.root, UpgradeStep.RetirementJournalSynced)
        val snapshot = fixture.startup(cut)
        assertTrue("the cut happened in cleanup before the reserve check (${cut.seen})",
            cut.cutBefore(UpgradeStep.AfterSnapshot))
        assertTrue("the later cleanup ran after the manifest", UpgradeStep.AfterManifest in cut.seen)
        assertEquals("only the first journal write reached its sync", 1,
            cut.seen.count { it == UpgradeStep.RetirementJournalSynced })
        assertNull("no journal was committed", cut.journal)
        assertNotNull("the synced temporary existed at the cut", cut.temporary)
        fixture.assertMigrated(legacy, snapshot)
        assertArrayEquals("the temporary journal is byte-identical", cut.temporary,
            File(fixture.root, "retirement.record.tmp").readBytes())
        assertCleanupKept("the target is whole", before, cleanupDigests(fixture.folder(target)))
        assertTrue("the old active was not retired", fixture.folder(legacy.active).exists())
        val store = fixture.store
        assertCleanupMetadataPending(store.inspectRecovery())
        val metadata = store.inspectRecoveryMetadata().pending
        assertEquals("exactly the retirement temporary is pending", listOf(MetadataSlot(MetadataKind.Retirement)),
            metadata.map { it.slot })
        assertEquals("with no committed journal", "absent", metadata.single().committedToken)
        assertEquals("the exact discard removes it", MetadataDiscardResult.Removed,
            store.discardRecoveryMetadata(metadata.single()))
        assertEquals("both generations are explicit choices", setOf(legacy.active, target), fixture.idleChoices())
        assertCleanupKept("and the target is still whole", before, cleanupDigests(fixture.folder(target)))
        fixture.assertUsable(legacy)
    }

    /**
     * C01: compound recovery. While a prior cleanup cut is reconciled, the explicit stop itself is cut after its fence;
     * after a same-process reopen everything is metadata-pending and the same stop request completes, every byte kept.
     */
    @Test fun c01AStopCutWhileReconcilingAPriorCleanupCutCompletesAfterReopen() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementPrepared)
        val store = fixture.store
        assertCleanupRetiring(store.inspectRecovery(), run.target)
        val pending = fixture.pending(run.journal)
        assertEquals("the exact resume is refused by its recorded active authority", "Active recovery path changed",
            cleanupRefusal { store.retireGeneration(pending) })
        val choice = store.inspectRetirementStop().choice
        assertNotNull("the explicit stop is offered", choice)
        val request = RetirementStopRequest(UUID.randomUUID(), requireNotNull(choice))
        val stopCut = CleanupCut(fixture.root, UpgradeStep.StopFenced)
        stopCut.install()
        val interrupted = try { runCatching { store.stopRetirement(request) } } finally { UpgradeProbe.onStep = {} }
        val failure = interrupted.exceptionOrNull()
        assertTrue("the stop was cut by this test's own fault ($failure)", failure is IOException)
        assertEquals("at its fence", "automatic cleanup cut at StopFenced", failure?.message)
        assertEquals("the stop's fence was durable", request.operationId, stopCut.manifest?.fence)
        assertCleanupMetadataPending(fixture.reopen())
        assertEquals("the same stop request completes after reopen", RetirementStopped(request.operationId),
            fixture.store.stopRetirement(request))
        assertCleanupKept("every target byte survives both cuts", run.before,
            cleanupDigests(fixture.folder(run.target)))
        assertEquals("the old active and the target are explicit choices", setOf(run.legacy.active, run.target),
            fixture.idleChoices())
        fixture.assertUsable(run.legacy)
    }
}
