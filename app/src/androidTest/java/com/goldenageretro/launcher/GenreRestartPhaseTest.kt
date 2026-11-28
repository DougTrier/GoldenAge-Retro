/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Bundle
import android.system.Os
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryGenreStatus
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline445 cold-restart and Undo evidence (INV-89/90/94/96/109/117/152/166/332). Four phase methods run only when
 * Root selects them by instrumentation argument [PHASE_ARGUMENT]; Root runs prepare, a real force-stop with PID
 * absence, then verify in a new process. An aggregate class run skips them by assumption and is never restart proof.
 * The two negatives are self-contained and own separate namespaces.
 */
@RunWith(AndroidJUnit4::class)
class GenreRestartPhaseTest {

    @Test fun prepareKeptChoiceBeforeColdRestart() {
        selected(PREPARE_KEPT)
        prepare(GenreRestartScenario.KEPT)
        awaitGenreRestartHostCut()
    }

    @Test fun verifyKeptChoiceAfterColdRestart() {
        selected(VERIFY_KEPT)
        verify(GenreRestartScenario.KEPT)
    }

    @Test fun prepareUndoneChoiceBeforeColdRestart() {
        selected(PREPARE_UNDO)
        prepare(GenreRestartScenario.UNDO)
        awaitGenreRestartHostCut()
    }

    @Test fun verifyUndoneChoiceAfterColdRestart() {
        selected(VERIFY_UNDO)
        verify(GenreRestartScenario.UNDO)
    }

    @Test fun missingMalformedStaleOrEscapingEvidenceIsRefusedWithoutReseeding() {
        val evidence = GenreRestartEvidence.owned(GenreRestartScenario.REFUSAL)
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.canonicalFile
        val outside = File(cache, "genre445-outside-${UUID.randomUUID()}")
        val ownerLink = File(cache, "genre445-owner-link-${UUID.randomUUID()}")
        evidence.erase()
        try {
            refused(GenreRestartRefusal.MISSING)
            assertFalse(Files.exists(evidence.directory.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertTrue(evidence.directory.mkdirs())
            refused(GenreRestartRefusal.MISSING)
            assertEquals(0, evidence.directory.list().orEmpty().size)

            val sample = sample()
            val lines = sample.encoded().lines()
            evidence.marker.writeText("not a genre445 marker\n")
            refused(GenreRestartRefusal.MALFORMED)
            evidence.marker.writeText(sample.encoded() + lines[0] + "\n")
            refused(GenreRestartRefusal.MALFORMED)
            evidence.marker.writeText(listOf(lines[1], lines[0]).plus(lines.drop(2)).joinToString("\n"))
            refused(GenreRestartRefusal.MALFORMED)
            evidence.marker.writeText("x".repeat(GenreRestartMarker.MAX_BYTES + 1))
            refused(GenreRestartRefusal.MALFORMED)
            evidence.marker.writeText(sample.copy(job = "genre442-other").encoded())
            refused(GenreRestartRefusal.STALE)
            evidence.marker.writeText(sample.copy(targetInstalled = sample.targetInstalled - 1).encoded())
            refused(GenreRestartRefusal.STALE)

            evidence.marker.writeText(sample.encoded())
            refused(GenreRestartRefusal.MISSING)
            assertTrue(evidence.store.mkdirs())
            File(evidence.store, "genre445.token").writeText(UUID.randomUUID().toString())
            refused(GenreRestartRefusal.STALE)
            File(evidence.store, "genre445.token").writeText(sample.token.toString())
            refused(GenreRestartRefusal.MISSING)
            // Refusal opened no store: nothing was seeded, created or repaired beside the supplied files.
            assertEquals(setOf("genre445.token"), evidence.store.list().orEmpty().toSet())
            assertEquals(setOf("phase1.marker", "store"), evidence.directory.list().orEmpty().toSet())

            assertTrue(outside.mkdirs())
            Os.symlink(outside.path, File(evidence.store, "escape").path)
            refused(GenreRestartRefusal.SYMLINK)
            evidence.erase()
            assertTrue("Erasing removed the link, never its target", outside.isDirectory)
            assertEquals(0, outside.list().orEmpty().size)

            Os.symlink(outside.path, evidence.directory.path)
            refused(GenreRestartRefusal.ESCAPE)
            assertEquals(0, outside.list().orEmpty().size)

            // A linked owner or linked parent cannot redirect erase traversal into another directory.
            val kept = File(outside, "kept").apply { writeText("not owned by genre445") }
            Os.symlink(outside.path, ownerLink.path)
            eraseRefused(File(ownerLink, "kept"), ownerLink)
            eraseRefused(File(evidence.directory, "kept"), evidence.namespace)
            assertEquals("not owned by genre445", kept.readText())
        } finally {
            evidence.erase()
            GenreRestartEvidence.eraseOwned(ownerLink, cache)
            GenreRestartEvidence.eraseOwned(outside, cache)
        }
    }

    @Test fun sameProcessReplayCannotClaimColdRestart() {
        GenreRestartEvidence.owned(GenreRestartScenario.REPLAY).erase()
        val (evidence, sealed) = prepare(GenreRestartScenario.REPLAY)
        try {
            val marker = Files.readAllBytes(evidence.marker.toPath())
            refused(GenreRestartRefusal.SAME_PROCESS, GenreRestartScenario.REPLAY)
            evidence.replaceMarkerForRefusal(sealed.copy(processToken = UUID.randomUUID()))
            refused(GenreRestartRefusal.SAME_PROCESS, GenreRestartScenario.REPLAY)
            evidence.replaceMarkerForRefusal(sealed)
            assertArrayEquals("Refused replay did not consume or rewrite evidence", marker,
                Files.readAllBytes(evidence.marker.toPath()))
            assertEquals(sealed.receipts, evidence.database().use { receiptChain(it) })
        } finally {
            evidence.erase()
        }
    }

    /** Phase 1: real public actions on GenreEditorFixture, closed copy before its cleanup, copy fidelity, seal. */
    private fun prepare(scenario: GenreRestartScenario): Pair<GenreRestartEvidence, GenreRestartMarker> {
        val evidence = GenreRestartEvidence.create(scenario)
        var sealed: GenreRestartMarker? = null
        try {
            val fixture = GenreEditorFixture(gameCount = 2)
            val facts = try {
                val observed = if (scenario == GenreRestartScenario.UNDO) undoBeforeDeath(fixture)
                else keptBeforeDeath(fixture)
                fixture.drain()
                evidence.copyClosedRoot(fixture)
                observed
            } finally {
                fixture.close()
            }
            copyFidelity(evidence, facts)
            sealed = evidence.seal(facts)
            report("GENRE445_PHASE=prepare SCENARIO=${scenario.key} TOKEN=${sealed.token} PID=${sealed.pid} " +
                "PROCESS_START=${sealed.processStart} PROCESS_TOKEN=${sealed.processToken} " +
                "REVISION=${sealed.revision} RECEIPTS=${sealed.receiptCount} " +
                "COPY_FIDELITY=SAME_PROCESS_NOT_RESTART_PROOF")
            return evidence to sealed
        } finally {
            if (sealed == null) evidence.erase()
        }
    }

    private fun keptBeforeDeath(fixture: GenreEditorFixture): GenreRestartFacts {
        val workspace = fixture.workspace()
        val session = fixture.session(workspace, 0)
        fixture.main { session.choose(listOf("kart-racing")) }
        val kept = settledAfter(session, 0)
        assertEquals(LibraryGenreStatus.KEPT, kept.stored.status)
        assertEquals(listOf("kart-racing"), kept.stored.durable)
        assertNull(kept.recovered)
        fixture.clearWorkspace(workspace)
        editorAgrees(fixture, 0, listOf("kart-racing"), kept.stored.durableRevision)
        fixture.editor(1).let { editor ->
            try { assertFalse(editor.state.value.durableKnown) } finally { editor.close() }
        }
        // An unapproved choice that never reached the store; phase 2 can supply it only MANUALLY.
        val review = checkNotNull(GenreDraft.create(fixture.identity(1), 0, listOf("puzzle")))
        return facts(fixture, listOf("kart-racing"), kept.stored.durableRevision, 1, review.encoded())
    }

    private fun undoBeforeDeath(fixture: GenreEditorFixture): GenreRestartFacts {
        val workspace = fixture.workspace()
        val session = fixture.session(workspace, 0)
        fixture.main { session.choose(listOf("action")) }
        val first = settledAfter(session, 0)
        assertEquals(LibraryGenreStatus.KEPT, first.stored.status)
        assertEquals(listOf("action"), first.stored.durable)
        assertNotNull(first.undo)
        fixture.main { session.choose(listOf("racing")) }
        val second = settledAfter(session, first.stored.durableRevision)
        assertEquals(LibraryGenreStatus.KEPT, second.stored.status)
        assertEquals(listOf("racing"), second.stored.durable)
        val undo = checkNotNull(second.undo)
        assertEquals(listOf("action"), undo.before)
        assertEquals(listOf("racing"), undo.after)
        assertEquals(second.stored.durableRevision, undo.revision)
        fixture.main { session.undo() }
        val undone = settledAfter(session, second.stored.durableRevision)
        assertEquals(LibraryGenreStatus.KEPT, undone.stored.status)
        assertEquals(listOf("action"), undone.stored.durable)
        fixture.clearWorkspace(workspace)
        editorAgrees(fixture, 0, listOf("action"), undone.stored.durableRevision)
        return facts(fixture, listOf("action"), undone.stored.durableRevision, 3, GenreRestartMarker.NO_RECOVERY)
    }

    private fun facts(fixture: GenreEditorFixture, durable: List<String>, revision: Long, receipts: Int,
        manualRecovery: String): GenreRestartFacts {
        val search = searchGenres(fixture.context, fixture.games[0].gameId)
        assertEquals(durable.sorted().joinToString(","), search)
        assertEquals(receipts, fixture.receiptCount())
        val chain = fixture.database().use { receiptChain(it) }
        assertChain(chain, revision, receipts)
        return GenreRestartFacts(fixture.identity(0), fixture.identity(1), durable, revision, chain, receipts,
            search, manualRecovery)
    }

    /** Same-process copy check before death; this proves the copy, never a restart. */
    private fun copyFidelity(evidence: GenreRestartEvidence, facts: GenreRestartFacts) {
        val copy = GenreRestartStore(evidence.store)
        try {
            assertEquals(facts.game0.generation to facts.game0.epoch, copy.generation())
            val (identity, view) = copy.view(facts.game0.gameId, facts.game0.identityLinkRevision)
            assertEquals(facts.game0, identity)
            assertEquals(LibraryGenreStatus.KEPT, view.status)
            assertEquals(facts.durable, view.durable)
            assertEquals(facts.revision, view.durableRevision)
            assertEquals(facts.search, searchGenres(copy.context, facts.game0.gameId))
        } finally {
            copy.close()
        }
        assertEquals(facts.receipts, evidence.database().use { receiptChain(it) })
    }

    /** Phase 2: validated evidence, a distinct process, then the reopened store's own identity and effect. */
    private fun verify(scenario: GenreRestartScenario) {
        val (evidence, marker) = GenreRestartEvidence.open(scenario)
        evidence.requireColdRestart(marker)
        report("GENRE445_PHASE=verify SCENARIO=${scenario.key} TOKEN=${marker.token} PRIOR_PID=${marker.pid} " +
            "PID=${GenreRestartProcess.pid} PROCESS_START=${GenreRestartProcess.start} " +
            "PROCESS_TOKEN=${GenreRestartProcess.token}")
        assertChain(marker.receipts, marker.revision, marker.receiptCount)
        val store = GenreRestartStore(evidence.store)
        try {
            val (identity, view) = store.view(marker.game0, marker.link)
            assertEquals(marker.identity(), identity)
            assertEquals(LibraryGenreStatus.KEPT, view.status)
            assertTrue(view.durableKnown)
            assertEquals(marker.durable, genreText(view.durable))
            assertEquals(marker.revision, view.durableRevision)
            assertEquals(marker.search, searchGenres(store.context, marker.game0))
            if (scenario == GenreRestartScenario.UNDO) undoneAfterRestart(store, marker)
            else keptAfterRestart(store, marker)
        } finally {
            store.close()
        }
        assertEquals("No write after restart", marker.receipts, evidence.database().use { receiptChain(it) })
        // Single-use evidence: a later replay of this phase finds nothing and is refused as MISSING.
        evidence.erase()
        report("GENRE445_EVIDENCE_CONSUMED SCENARIO=${scenario.key} TOKEN=${marker.token}")
    }

    private fun keptAfterRestart(store: GenreRestartStore, marker: GenreRestartMarker) {
        assertNotEquals(GenreRestartMarker.NO_RECOVERY, marker.manualRecovery)
        val draft = checkNotNull(GenreDraft.decode(marker.manualRecovery))
        assertEquals(marker.identity(marker.game1), draft.identity)
        // Force-stop discarded Android saved state; this handle is supplied MANUALLY and proves no OS restoration.
        report("GENRE445_SAVED_STATE=MANUAL_NOT_ANDROID_RESTORATION SCENARIO=${marker.scenario.key}")
        val saved = SavedStateHandle(mapOf(GenreWorkspace.RECOVERY_KEY to arrayListOf(marker.manualRecovery)))
        val session = store.session(store.workspace(saved), marker.game1, marker.link)
        val shown = session.state.value
        assertNotNull(shown.recovered)
        assertTrue(shown.recoveryMatches)
        assertEquals(listOf("puzzle"), shown.desired)
        assertFalse(shown.stored.durableKnown)
        store.main { session.checkSavedChoice() }
        val reviewed = runBlocking { withTimeout(10_000) { session.state.first { it.savedChoiceVisible } } }
        assertNotNull("Review keeps the recovered choice separate and unsaved", reviewed.recovered)
        assertFalse(reviewed.stored.durableKnown)
        val (_, game1) = store.view(marker.game1, marker.link)
        assertFalse("Recovered intent was never replayed into the store", game1.durableKnown)
    }

    private fun undoneAfterRestart(store: GenreRestartStore, marker: GenreRestartMarker) {
        assertEquals(GenreRestartMarker.NO_RECOVERY, marker.manualRecovery)
        // Cold force-stop leaves no saved state; an empty handle is that cold input, not a restoration claim.
        val session = store.session(store.workspace(SavedStateHandle()), marker.game0, marker.link)
        val shown = session.state.value
        assertNull(shown.recovered)
        assertEquals(LibraryGenreStatus.KEPT, shown.stored.status)
        assertEquals(marker.durable, genreText(shown.desired))
        assertEquals(marker.revision, shown.stored.durableRevision)
        // Undo availability after restart is deliberately not asserted: the durable Undo EFFECT is the proof.
    }

    private fun editorAgrees(fixture: GenreEditorFixture, index: Int, durable: List<String>, revision: Long) {
        val editor = fixture.editor(index)
        try {
            assertEquals(LibraryGenreStatus.KEPT, editor.state.value.status)
            assertEquals(durable, editor.state.value.durable)
            assertEquals(revision, editor.state.value.durableRevision)
        } finally {
            editor.close()
        }
    }

    /** Each receipt is bound to its exact predecessor revision, ending at the durable revision. */
    private fun assertChain(receipts: String, revision: Long, count: Int) {
        val rows = receipts.split(';').map { it.split('/') }
        assertEquals(count, rows.size)
        var prior = 0L
        rows.forEach { row ->
            assertEquals("Receipt base is its predecessor: $receipts", prior, row[2].toLong())
            prior = row[3].toLong()
        }
        assertEquals(revision, prior)
    }

    private fun refused(reason: GenreRestartRefusal,
        scenario: GenreRestartScenario = GenreRestartScenario.REFUSAL) {
        try {
            verify(scenario)
            fail("Evidence must be refused as $reason")
        } catch (rejected: GenreRestartRejected) {
            assertEquals(reason, rejected.reason)
        }
    }

    private fun eraseRefused(target: File, owner: File) {
        try {
            GenreRestartEvidence.eraseOwned(target, owner)
            fail("Erase through a linked owner or parent must be refused: $target")
        } catch (_: IllegalStateException) {
            assertTrue("Refused erase left the link target's file", File(target.parentFile, "kept").exists())
        }
    }

    /** Parser input for the refusal negative only; it never reaches a store and is not phase evidence. */
    private fun sample(): GenreRestartMarker {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        return GenreRestartMarker(GenreRestartMarker.JOB, GenreRestartScenario.REFUSAL, UUID.randomUUID(),
            Int.MAX_VALUE, UUID.randomUUID(), 0, 0, GenreRestartEvidence.installed(instrumentation.targetContext),
            GenreRestartEvidence.installed(instrumentation.context), UUID.randomUUID(), 1, UUID.randomUUID(),
            UUID.randomUUID(), 1, "set:kart-racing", 1, 1, "${UUID.randomUUID()}/digest/0/1", "kart-racing",
            GenreRestartMarker.NO_RECOVERY)
    }

    /** Diagnostic line in the raw instrumentation output Root joins; logcat-only println never reaches it. */
    private fun report(message: String) = InstrumentationRegistry.getInstrumentation()
        .sendStatus(0, Bundle().apply { putString("stream", message + "\n") })

    private fun selected(phase: String) = assumeTrue("Root selects $PHASE_ARGUMENT=$phase for its joined run",
        InstrumentationRegistry.getArguments().getString(PHASE_ARGUMENT) == phase)

    private companion object {
        const val PHASE_ARGUMENT = "genre445Phase"
        const val PREPARE_KEPT = "prepare-kept"
        const val VERIFY_KEPT = "verify-kept"
        const val PREPARE_UNDO = "prepare-undo"
        const val VERIFY_UNDO = "verify-undo"
    }
}
