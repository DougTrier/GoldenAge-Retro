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
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Automatic cleanup cut after the manifest, inside a real schema 55 to 56 upgrade (baseline 196): the cleanup retires
 * the superseded old active under the published manifest's authority. Every cut leaves the store opening with every
 * value, the old active's unrecorded bytes untouched, and the exact explicit resume (after the exact metadata discard
 * for a temporary journal) completing to an idle store. Same-process cuts only; no power-loss or process-death claim.
 */
@RunWith(AndroidJUnit4::class)
class AutomaticCleanupSiteBTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = AutomaticCleanupFixture(context, "persistence-test-cleanup-b-${UUID.randomUUID()}.db")

    /** Restores the probe, closes the store and deletes only this owned namespace. */
    @After fun cleanup() = runBlocking { fixture.close() }

    private class Interrupted(val legacy: Legacy55, val cut: CleanupCut, val journal: ByteArray) {
        val operation: String get() = cleanupJournal(journal, "operation")
        val recorded: Map<String, String> get() = cleanupJournalDigests(journal)
    }

    /** The [hit]th hit of [step] in cleanup after the manifest; the store opened with every value and the journal. */
    private suspend fun interrupt(step: UpgradeStep, hit: Int = 1): Interrupted {
        val legacy = fixture.legacy(superseded = false)
        val cut = CleanupCut(fixture.root, step, hit)
        val snapshot = fixture.startup(cut)
        assertTrue("the cut happened in cleanup after the manifest (${cut.seen})",
            cut.cutAfter(UpgradeStep.AfterManifest))
        fixture.assertMigrated(legacy, snapshot)
        assertNotNull("the cut found its unfinished journal", cut.journal)
        val journal = requireNotNull(cut.journal)
        assertEquals("the journal is unfinished", "false", cleanupJournal(journal, "complete"))
        assertArrayEquals("the journal is byte-identical since the cut", journal,
            File(fixture.root, "retirement.record").readBytes())
        val manifest = DatabaseGenerations.readManifest(File(fixture.root, "active.record"))
        assertEquals("it records the published active authority", manifest.active.toString(),
            cleanupJournal(journal, "active"))
        assertEquals("it targets the superseded old active", legacy.active.toString(),
            cleanupJournal(journal, "generation"))
        return Interrupted(legacy, cut, journal)
    }

    /** The exact explicit resume of the unfinished retirement completes, verified, to an idle and usable store. */
    private suspend fun resume(run: Interrupted) {
        val store = fixture.store
        val inventory = store.inspectRecovery()
        if (fixture.folder(run.legacy.active).exists()) assertCleanupRetiring(inventory, run.legacy.active)
        val pending = fixture.pending(run.journal)
        assertEquals("the exact resume completes", RetirementApplied(pending.operationId, run.legacy.active,
            pending.choice.bytes), store.retireGeneration(pending))
        assertFalse("the old active is retired", fixture.folder(run.legacy.active).exists())
        assertEquals("nothing is left to choose", emptySet<UUID>(), fixture.idleChoices())
        fixture.assertUsable(run.legacy)
    }

    /** B01: a cut after the journal and before the fence: the old active is whole until the exact resume. */
    @Test fun b01PreparedCutAfterTheManifestResumesExactly() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementPrepared)
        assertNotEquals("no fence was published before the cut", run.operation, run.cut.manifest?.fence.toString())
        assertCleanupKept("the old active is whole", run.recorded, cleanupDigests(fixture.folder(run.legacy.active)))
        resume(run)
    }

    /** B02: a cut after the durable fence: the fence stays this operation's and the old active is whole. */
    @Test fun b02FencedCutAfterTheManifestResumesExactly() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementFenced)
        assertEquals("the fence was durable before the cut", run.operation, run.cut.manifest?.fence.toString())
        assertEquals("and is still this operation's", run.operation,
            DatabaseGenerations.readManifest(File(fixture.root, "active.record")).fence.toString())
        assertCleanupKept("the old active is whole", run.recorded, cleanupDigests(fixture.folder(run.legacy.active)))
        resume(run)
    }

    /** B03: a cut after one verified unlink: only a recorded file is gone and every other byte waits for the resume. */
    @Test fun b03FileRemovedCutAfterTheManifestUnlinkedOnlyARecordedFile() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementFileRemoved)
        assertEquals("the fence was durable before any unlink", run.operation, run.cut.manifest?.fence.toString())
        val after = cleanupDigests(fixture.folder(run.legacy.active))
        val removed = run.recorded.keys - after.keys
        assertEquals("exactly one recorded file was unlinked before the cut", 1, removed.size)
        assertEquals("the unlink followed the recorded order", setOf(run.recorded.keys.sorted().first()), removed)
        assertCleanupKept("every other recorded file is byte-identical", run.recorded - removed, after)
        resume(run)
    }

    /** B04: a cut after the directory unlink: the resume completes the journal without any further unlink. */
    @Test fun b04DirectoryRemovedCutAfterTheManifestCompletesOnResume() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementDirectoryRemoved)
        assertEquals("the fence was durable before any unlink", run.operation, run.cut.manifest?.fence.toString())
        assertFalse("the old active's directory is gone", fixture.folder(run.legacy.active).exists())
        resume(run)
    }

    /** B05: a cut after the durable completion journal leaves no residue and nothing pending. */
    @Test fun b05CompletedCutAfterTheManifestLeavesNothingPending() = runBlocking {
        val legacy = fixture.legacy(superseded = false)
        val cut = CleanupCut(fixture.root, UpgradeStep.RetirementCompleted)
        val snapshot = fixture.startup(cut)
        assertTrue("the cut happened in cleanup after the manifest (${cut.seen})",
            cut.cutAfter(UpgradeStep.AfterManifest))
        fixture.assertMigrated(legacy, snapshot)
        assertNotNull("the cut found the journal", cut.journal)
        assertEquals("the cut followed the durable completion", "true",
            cleanupJournal(requireNotNull(cut.journal), "complete"))
        assertFalse("the old active was retired", fixture.folder(legacy.active).exists())
        fixture.store.inspectRecovery()
        assertEquals("nothing is left to choose", emptySet<UUID>(), fixture.idleChoices())
        fixture.assertUsable(legacy)
    }

    /**
     * J02: a cut after the completion journal's synced temporary, with the unfinished journal committed and the old
     * active already unlinked after its durable fence: held metadata-pending, the exact discard, then the exact resume.
     */
    @Test fun j02CompletionTemporaryCutIsDiscardedExactlyThenTheResumeCompletes() = runBlocking {
        val run = interrupt(UpgradeStep.RetirementJournalSynced, hit = 2)
        assertNotNull("the completion temporary existed at the cut", run.cut.temporary)
        assertEquals("it is the completion", "true", cleanupJournal(requireNotNull(run.cut.temporary), "complete"))
        assertEquals("the fence was durable before any unlink", run.operation, run.cut.manifest?.fence.toString())
        assertFalse("the old active was unlinked", fixture.folder(run.legacy.active).exists())
        val store = fixture.store
        assertCleanupMetadataPending(store.inspectRecovery())
        val metadata = store.inspectRecoveryMetadata().pending
        assertEquals("exactly the retirement temporary is pending", listOf(MetadataSlot(MetadataKind.Retirement)),
            metadata.map { it.slot })
        assertEquals("beside the committed unfinished journal", "present:${cleanupSha(run.journal)}",
            metadata.single().committedToken)
        assertEquals("the exact discard removes it", MetadataDiscardResult.Removed,
            store.discardRecoveryMetadata(metadata.single()))
        resume(run)
    }
}
