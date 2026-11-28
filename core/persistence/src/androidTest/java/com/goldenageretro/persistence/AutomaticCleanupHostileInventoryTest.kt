/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Hostile inventory met by automatic cleanup inside a real schema 55 to 56 upgrade (baseline 196). Each case is
 * refused by name inside the cleanup, contained, the store opens with every value, nothing unverified is unlinked and
 * explicit inspection reports the same typed refusal or state. Both cleanups refusing leaves the generations in place:
 * D-196-2 (no version 57 upgrade exists to exercise the reserve; owner-13 no-lockout stays open, never claimed).
 */
@RunWith(AndroidJUnit4::class)
class AutomaticCleanupHostileInventoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = AutomaticCleanupFixture(context, "persistence-test-cleanup-h-${UUID.randomUUID()}.db")

    /** Restores the probe, closes the store and deletes only this owned namespace (a link itself, never its target). */
    @After fun cleanup() = runBlocking { fixture.close() }

    /** The startup with every step recorded and none cut; neither cleanup may begin a retirement journal. */
    private suspend fun startupRefusingCleanup(legacy: Legacy55) {
        val recorder = CleanupCut(fixture.root, UpgradeStep.RetirementCompleted, interrupt = false)
        val snapshot = fixture.startup(recorder)
        assertTrue("the cleanup after the manifest ran (${recorder.seen})", UpgradeStep.AfterManifest in recorder.seen)
        assertFalse("neither cleanup began a retirement journal (${recorder.seen})",
            UpgradeStep.RetirementJournalSynced in recorder.seen)
        fixture.assertMigrated(legacy, snapshot)
        assertFalse("no retirement journal exists", DatabaseGenerations.exists(File(fixture.root, "retirement.record")))
        assertTrue("the old active is retained", fixture.folder(legacy.active).exists())
    }

    /** H01: an unknown owned file in the superseded generation is refused by name and kept byte-exact. */
    @Test fun h01AnUnknownOwnedFileIsRefusedByNameAndKeptByteExact() = runBlocking {
        val legacy = fixture.legacy(superseded = true)
        val target = requireNotNull(legacy.superseded)
        File(fixture.folder(target), "notes.bin").writeBytes(ByteArray(48) { it.toByte() })
        val before = cleanupDigests(fixture.folder(target))
        startupRefusingCleanup(legacy)
        assertCleanupKept("the generation and its unknown file are byte-exact", before,
            cleanupDigests(fixture.folder(target)))
        val store = fixture.store
        store.inspectRecovery()
        assertEquals("explicit inspection refuses by the same name", "Unknown generation file; retained for inspection",
            cleanupRefusal { store.inspectRetirement() })
        assertCleanupKept("and still nothing was unlinked", before, cleanupDigests(fixture.folder(target)))
        fixture.assertUsable(legacy)
    }

    /** H02: a generation name that is a link to an owned generation is never followed, unlinked through or replaced. */
    @Test fun h02ALinkedGenerationIsNeverFollowedAndItsTargetIsKept() = runBlocking {
        val legacy = fixture.legacy(superseded = true)
        val target = requireNotNull(legacy.superseded)
        val link = UUID.randomUUID()
        Os.symlink(fixture.folder(target).path, fixture.folder(link).path)
        val before = cleanupDigests(fixture.folder(target))
        startupRefusingCleanup(legacy)
        assertEquals("the link is kept, naming its owned target", fixture.folder(target).path,
            Os.readlink(fixture.folder(link).path))
        assertCleanupKept("nothing was unlinked through the link", before, cleanupDigests(fixture.folder(target)))
        val store = fixture.store
        val candidates = store.inspectRecovery().candidates
        assertEquals("the linked generation is an invalid candidate", listOf(RecoveryReadability.Invalid),
            candidates.filter { it.physicalGeneration == link }.map { it.readability })
        assertEquals("metadata inspection reports it unsafe", listOf(link),
            store.inspectRecoveryMetadata().unsafeGenerations)
        assertEquals("explicit inspection refuses at the no-follow directory check (D-196-3: unnamed)", "Check failed.",
            cleanupRefusal { store.inspectRetirement() })
        assertCleanupKept("and still nothing was unlinked", before, cleanupDigests(fixture.folder(target)))
        fixture.assertUsable(legacy)
    }

    /** H03: a damaged recovery receipt in the superseded generation is refused by name and kept byte-exact. */
    @Test fun h03ADamagedRecoveryReceiptIsRefusedByNameAndKeptByteExact() = runBlocking {
        val legacy = fixture.legacy(superseded = true)
        val target = requireNotNull(legacy.superseded)
        File(fixture.folder(target), "recovery.record").writeBytes("GARREC9\ndamaged receipt\n".toByteArray())
        val before = cleanupDigests(fixture.folder(target))
        startupRefusingCleanup(legacy)
        assertCleanupKept("the generation and its damaged receipt are byte-exact", before,
            cleanupDigests(fixture.folder(target)))
        val store = fixture.store
        store.inspectRecovery()
        assertEquals("explicit inspection refuses by the same name", "Unsupported recovery receipt format",
            cleanupRefusal { store.inspectRetirement() })
        assertCleanupKept("and still nothing was unlinked", before, cleanupDigests(fixture.folder(target)))
        fixture.assertUsable(legacy)
    }

    /**
     * H04: an independent publication changes the selector identity (same active/previous, fresh fence) after the
     * cleanup's journal and before its fence: refused stale by name, nothing unlinked; the exact resume is refused by
     * the same name, the exact stop reconciles, and a fresh explicit selection then retires the old active verified.
     */
    @Test fun h04AChangedSelectorIdentityIsRefusedStaleAndReconciledExplicitly() = runBlocking {
        val legacy = fixture.legacy(superseded = false)
        val root = fixture.root
        val cut = CleanupCut(root, UpgradeStep.RetirementPrepared, interrupt = false) {
            val current = DatabaseGenerations.readManifest(File(root, "active.record"))
            DatabaseGenerations.writeManifest(root, current.copy(fence = UUID.randomUUID()))
        }
        val snapshot = fixture.startup(cut)
        assertTrue("the publication happened in cleanup after the manifest (${cut.seen})",
            cut.cutAfter(UpgradeStep.AfterManifest))
        assertFalse("the stale selection never fenced", UpgradeStep.RetirementFenced in cut.seen)
        fixture.assertMigrated(legacy, snapshot)
        assertNotNull("the cut found the unfinished journal", cut.journal)
        val journal = requireNotNull(cut.journal)
        val recorded = cleanupJournalDigests(journal)
        assertCleanupKept("the stale selection unlinked nothing", recorded,
            cleanupDigests(fixture.folder(legacy.active)))
        val store = fixture.store
        assertCleanupRetiring(store.inspectRecovery(), legacy.active)
        val pending = fixture.pending(journal)
        assertEquals("the exact resume is refused stale by name", "Retirement fence is stale",
            cleanupRefusal { store.retireGeneration(pending) })
        fixture.stop()
        assertCleanupKept("the stop kept every byte", recorded, cleanupDigests(fixture.folder(legacy.active)))
        assertEquals("the old active is an explicit choice again", setOf(legacy.active), fixture.idleChoices())
        val fresh = RetirementRequest(UUID.randomUUID(), store.inspectRetirement().choices.single())
        assertEquals("the fresh explicit retirement completes", RetirementApplied(fresh.operationId, legacy.active,
            fresh.choice.bytes), store.retireGeneration(fresh))
        assertFalse("the old active is retired", fixture.folder(legacy.active).exists())
        fixture.assertUsable(legacy)
    }
}
