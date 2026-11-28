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
import androidx.sqlite.SQLiteConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GenreProvenance
import com.goldenageretro.persistence.LibraryGenreIdentity
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.ProviderReferenceClear
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreState
import com.goldenageretro.persistence.SourceGenreWrite
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Genre456 source sign-out across a real cold restart (INV-01/36/41/47/89/90/94/95/96/109/117/152/157/159/166/332).
 * Prepare commits a USER choice on game0 and a source-only ScreenScraper observation on game1, then clears that
 * exact synthetic credential reference (the store half of sign-out, not vault Forget) and copies the closed store
 * into the genre445-owned SOURCE_SIGNED_OUT scenario. Root force-stops the process and proves PID absence; verify
 * then opens that evidence in a new process without creating, repairing, reseeding, re-signing-in or replaying any
 * write. Both methods run only when Root selects them by [PHASE_ARGUMENT]; an aggregate run skips them by assumption
 * and earns no restart credit.
 */
@RunWith(AndroidJUnit4::class)
class GenreSourceRestartPhaseTest {

    @Test fun prepareSignedOutSourceBeforeColdRestart() {
        selected(PREPARE)
        prepare()
        awaitGenreRestartHostCut()
    }

    @Test fun verifySignedOutSourceAfterColdRestart() {
        selected(VERIFY)
        verify()
    }

    /** What phase 1 observed after revocation; only [facts] is sealed, the rest is reported raw for Root's join. */
    private class SignedOut(val facts: GenreRestartFacts, val rows: SourceRows, val identities: List<String>,
        val state: SourceGenreState, val user: GenreProvenance.Provenance.User)

    /** Raw read-only observation of one store file: source rows, user receipt chain and game identities. */
    private data class RawRows(val rows: SourceRows, val receipts: String, val identities: List<String>,
        val ids: Set<String>)

    /** Phase 1: real public writes and revocation, closed copy before fixture cleanup, copy fidelity, seal. */
    private fun prepare() {
        val evidence = GenreRestartEvidence.create(SCENARIO)
        var prepared = false
        try {
            val fixture = GenreEditorFixture(gameCount = 2)
            val signedOut = try {
                val observed = signOutBeforeDeath(fixture)
                fixture.drain()
                evidence.copyClosedRoot(fixture)
                observed
            } finally {
                fixture.close()
            }
            copyFidelity(evidence, signedOut)
            val sealed = evidence.seal(signedOut.facts)
            sameProcessRefused(evidence)
            report("GENRE456_PHASE=prepare SCENARIO=${SCENARIO.key} TOKEN=${sealed.token} PID=${sealed.pid} " +
                "PROCESS_START=${sealed.processStart} PROCESS_TOKEN=${sealed.processToken} " +
                "GENERATION=${sealed.generation} EPOCH=${sealed.epoch} GAME0=${sealed.game0} GAME1=${sealed.game1} " +
                "SOURCE_ROWS=${signedOut.rows.observations} SOURCE_MEMBERS=${signedOut.rows.members} " +
                "SOURCE_META=${signedOut.rows.meta} SOURCE_EPOCH=${signedOut.state.sourceEpoch} " +
                "SOURCE_REVISION=${signedOut.state.sourceRevision} USER=${sealed.durable} " +
                "USER_REVISION=${sealed.revision} RECEIPTS=${sealed.receipts} " +
                "COPY_FIDELITY=SAME_PROCESS_NOT_RESTART_PROOF SAME_PROCESS_VERIFY=REFUSED")
            prepared = true
        } finally {
            if (!prepared) evidence.erase()
        }
    }

    private fun signOutBeforeDeath(fixture: GenreEditorFixture): SignedOut {
        val game0 = fixture.identity(0)
        val game1 = fixture.identity(1)
        assertEquals(fixture.games[0].gameId, game0.gameId)
        assertEquals(fixture.games[1].gameId, game1.gameId)

        // The durable USER choice, through the actual workspace/session writer.
        val workspace = fixture.workspace()
        val session = fixture.session(workspace, 0)
        fixture.main { session.choose(listOf(PUZZLE)) }
        val kept = settledAfter(session, 0)
        assertEquals(LibraryGenreStatus.KEPT, kept.stored.status)
        assertEquals(listOf(PUZZLE), kept.stored.durable)
        assertNull(kept.recovered)
        fixture.clearWorkspace(workspace)
        val revision = kept.stored.durableRevision
        editorAgrees(fixture, revision)
        assertEquals(1, fixture.receiptCount())
        val start = fixture.database().use { raw(it) }
        assertChain(start.receipts, revision, 1)
        assertEquals(fixture.games.map { it.gameId.toString() }.toSet(), start.ids)
        assertEquals(0L, start.rows.observations)
        assertEquals(0L, start.rows.members)

        // Configure, opt in and observe: the source data must positively exist before it can be revoked.
        val (reference, authorized) = withSourceStore(fixture.context) { store ->
            val source = store.sourceGenres()
            assertFalse(source.state().authorized)
            val configured = configureSyntheticSource(store)
            assertEquals(configured, store.read(SourceGameGenres.PROVIDER).record?.reference)
            val enabled = optInSource(source)
            assertTrue("Explicit opt-in commits: $enabled", enabled is SourceGenreWrite.Durable)
            assertTrue(source.state().authorized)
            val write = observeSource(source, game1.gameId, game1.identityLinkRevision, listOf(RACING_SOURCE_ID))
            assertTrue("Source observation commits: $write", write is SourceGenreWrite.Durable)
            val observed = checkNotNull(sourceObservation(source, game1.gameId, game1.identityLinkRevision))
            assertEquals(setOf(RACING), observed.genreIds.toSet())
            assertEquals(game1.gameId.toString(), observed.gameId)
            assertEquals(SCREENSCRAPER, observed.sourceId)
            assertNull(sourceObservation(source, game0.gameId, game0.identityLinkRevision))
            configured to source.state()
        }
        val observedRows = fixture.database().use { sourceRows(it) }
        assertEquals(1L, observedRows.observations)
        assertEquals(1L, observedRows.members)
        val before = effectiveResolutions(fixture.context)
        assertEquals(setOf(game0.gameId, game1.gameId), before.keys)
        val user = userPuzzle(before[game0.gameId], game0.gameId, revision)
        val sourced = before[game1.gameId]
        assertTrue("Source-only game1 resolves from the source before sign-out: $sourced",
            sourced is GenreProvenance.Resolution.Resolved)
        assertEquals(setOf(RACING), (sourced as GenreProvenance.Resolution.Resolved).genreIds)
        val provenance = sourced.provenance
        assertTrue("Source provenance before sign-out: $provenance", provenance is GenreProvenance.Provenance.Source)
        assertEquals(SCREENSCRAPER, (provenance as GenreProvenance.Provenance.Source).sourceId)
        assertEquals(authorized.sourceEpoch, provenance.epoch)

        // Store half of sign-out: clear exactly that reference through the typed public path.
        val state = withSourceStore(fixture.context) { store ->
            assertEquals(ProviderReferenceClear.Cleared,
                store.clearCredentialReference(SourceGameGenres.PROVIDER, reference))
            signedOutState(store, game0, game1).also {
                assertTrue(it.sourceEpoch > authorized.sourceEpoch)
                assertTrue(it.sourceRevision > authorized.sourceRevision)
            }
        }
        val after = fixture.database().use { raw(it) }
        assertEquals(0L, after.rows.observations)
        assertEquals(0L, after.rows.members)
        assertEquals("User receipts are untouched by revocation", start.receipts, after.receipts)
        assertEquals("Game identities are untouched by revocation", start.identities, after.identities)
        assertEquals(1, fixture.receiptCount())
        val resolved = effectiveResolutions(fixture.context)
        assertEquals(setOf(game0.gameId, game1.gameId), resolved.keys)
        assertEquals("USER choice is unchanged by sign-out", before[game0.gameId], resolved[game0.gameId])
        assertEquals("Unknown source evidence is not a user empty", GenreProvenance.Resolution.None,
            resolved[game1.gameId])
        assertEquals(PUZZLE, searchGenres(fixture.context, game0.gameId))
        assertEquals("", searchGenres(fixture.context, game1.gameId))
        editorAgrees(fixture, revision)
        val facts = GenreRestartFacts(game0, game1, listOf(PUZZLE), revision, after.receipts, 1, PUZZLE,
            GenreRestartMarker.NO_RECOVERY)
        return SignedOut(facts, after.rows, after.identities, state, user)
    }

    /** Same-process copy check before death; it proves the copy, never a restart. */
    private fun copyFidelity(evidence: GenreRestartEvidence, signedOut: SignedOut) {
        val facts = signedOut.facts
        val before = evidence.database().use { raw(it) }
        assertEquals(signedOut.rows, before.rows)
        assertEquals(facts.receipts, before.receipts)
        assertEquals(signedOut.identities, before.identities)
        val copy = GenreRestartStore(evidence.store)
        try {
            assertEquals(facts.game0.generation to facts.game0.epoch, copy.generation())
            val state = retained(copy, facts.game0, facts.game1, facts.revision, signedOut.user)
            assertEquals(signedOut.state, state)
        } finally {
            copy.close()
        }
        assertEquals("Copy check wrote nothing", before, evidence.database().use { raw(it) })
    }

    /** This scenario's verify in the preparing process is refused before it opens, consumes or rewrites anything. */
    private fun sameProcessRefused(evidence: GenreRestartEvidence) {
        val marker = Files.readAllBytes(evidence.marker.toPath())
        try {
            verify()
            fail("A same-process verify must be refused")
        } catch (rejected: GenreRestartRejected) {
            assertEquals(GenreRestartRefusal.SAME_PROCESS, rejected.reason)
        }
        assertArrayEquals("Refused verify left the evidence intact", marker,
            Files.readAllBytes(evidence.marker.toPath()))
    }

    /** Phase 2: validated evidence, a distinct process, then the reopened store's own state; no write of any kind. */
    private fun verify() {
        val (evidence, marker) = GenreRestartEvidence.open(SCENARIO)
        evidence.requireColdRestart(marker)
        try {
            report("GENRE456_PHASE=verify SCENARIO=${SCENARIO.key} TOKEN=${marker.token} PRIOR_PID=${marker.pid} " +
                "PRIOR_PROCESS_START=${marker.processStart} PRIOR_PROCESS_TOKEN=${marker.processToken} " +
                "PID=${GenreRestartProcess.pid} PROCESS_START=${GenreRestartProcess.start} " +
                "PROCESS_TOKEN=${GenreRestartProcess.token}")
            assertEquals(GenreRestartMarker.NO_RECOVERY, marker.manualRecovery)
            assertEquals("set:$PUZZLE", marker.durable)
            assertEquals(PUZZLE, marker.search)
            assertChain(marker.receipts, marker.revision, 1)
            val before = evidence.database().use { raw(it) }
            assertEquals(0L, before.rows.observations)
            assertEquals(0L, before.rows.members)
            assertEquals(marker.receipts, before.receipts)
            assertEquals(setOf(marker.game0.toString(), marker.game1.toString()), before.ids)
            val store = GenreRestartStore(evidence.store)
            val state = try {
                assertEquals(marker.generation to marker.epoch, store.generation())
                retained(store, marker.identity(), marker.identity(marker.game1), marker.revision, null)
            } finally {
                store.close()
            }
            val after = evidence.database().use { raw(it) }
            assertEquals("No write after restart", before, after)
            report("GENRE456_VERIFY_OBSERVED SCENARIO=${SCENARIO.key} TOKEN=${marker.token} " +
                "GENERATION=${marker.generation} EPOCH=${marker.epoch} SOURCE_RECEIPT_EPOCH=${state.receiptEpoch} " +
                "SOURCE_ROWS=${after.rows.observations} SOURCE_MEMBERS=${after.rows.members} " +
                "SOURCE_META=${after.rows.meta} SOURCE_EPOCH=${state.sourceEpoch} " +
                "SOURCE_REVISION=${state.sourceRevision} USER=${marker.durable} USER_REVISION=${marker.revision} " +
                "RECEIPTS=${after.receipts}")
        } finally {
            // Only reached after the cold restart was proven: erase exactly this owned scenario.
            evidence.erase()
        }
        report("GENRE456_EVIDENCE_CONSUMED SCENARIO=${SCENARIO.key} TOKEN=${marker.token}")
    }

    /**
     * The retained signed-out state through the reopened public APIs: game identities, USER choice, no reference,
     * unauthorized source with no observation, and effective/user search. [user], when known in-process, must match.
     */
    private fun retained(store: GenreRestartStore, game0: LibraryGenreIdentity, game1: LibraryGenreIdentity,
        revision: Long, user: GenreProvenance.Provenance.User?): SourceGenreState {
        val (identity0, view0) = store.view(game0.gameId, game0.identityLinkRevision)
        assertEquals(game0, identity0)
        assertEquals(LibraryGenreStatus.KEPT, view0.status)
        assertTrue(view0.durableKnown)
        assertEquals(listOf(PUZZLE), view0.durable)
        assertEquals(revision, view0.durableRevision)
        val (identity1, view1) = store.view(game1.gameId, game1.identityLinkRevision)
        assertEquals(game1, identity1)
        assertFalse("Source-only game1 has no user choice", view1.durableKnown)
        val state = withSourceStore(store.context) { signedOutState(it, game0, game1) }
        val resolved = effectiveResolutions(store.context)
        assertEquals(setOf(game0.gameId, game1.gameId), resolved.keys)
        val observed = userPuzzle(resolved[game0.gameId], game0.gameId, revision)
        if (user != null) assertEquals(user, observed)
        assertEquals("Unknown source evidence is not a user empty", GenreProvenance.Resolution.None,
            resolved[game1.gameId])
        assertEquals(PUZZLE, searchGenres(store.context, game0.gameId))
        assertEquals("", searchGenres(store.context, game1.gameId))
        return state
    }

    /** Signed out: no reference, configuration retained, desired preference kept but not authorized, no data. */
    private suspend fun signedOutState(store: ProviderStore,
        game0: LibraryGenreIdentity, game1: LibraryGenreIdentity): SourceGenreState {
        val record = store.read(SourceGameGenres.PROVIDER).record
        assertNotNull("Signed-out configuration row is retained", record)
        assertNull("No credential reference remains", record?.reference)
        val source = store.sourceGenres()
        val state = source.state()
        assertEquals(game0.generation, state.generation)
        assertTrue("Desired preference is kept", state.enabled)
        assertTrue(state.everConfigured)
        assertFalse(state.canEnable)
        assertFalse(state.authorized)
        assertNull(sourceObservation(source, game1.gameId, game1.identityLinkRevision))
        assertNull(sourceObservation(source, game0.gameId, game0.identityLinkRevision))
        assertNull("No current fetch scope after sign-out", source.scope(game1.gameId, game1.identityLinkRevision))
        return state
    }

    private fun userPuzzle(resolution: GenreProvenance.Resolution?, gameId: UUID, revision: Long):
        GenreProvenance.Provenance.User {
        assertTrue("game0 resolves from its USER choice: $resolution",
            resolution is GenreProvenance.Resolution.Resolved)
        val resolved = resolution as GenreProvenance.Resolution.Resolved
        assertEquals(gameId.toString(), resolved.gameId)
        assertEquals(setOf(PUZZLE), resolved.genreIds)
        val user = resolved.provenance
        assertTrue("USER provenance wins: $user", user is GenreProvenance.Provenance.User)
        assertEquals(revision, user.revision)
        return user as GenreProvenance.Provenance.User
    }

    private fun raw(db: SQLiteConnection) =
        RawRows(sourceRows(db), receiptChain(db), gameIdentities(db), gameIds(db))

    private fun editorAgrees(fixture: GenreEditorFixture, revision: Long) {
        val editor = fixture.editor(0)
        try {
            assertEquals(LibraryGenreStatus.KEPT, editor.state.value.status)
            assertEquals(listOf(PUZZLE), editor.state.value.durable)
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

    /** Diagnostic line in the raw instrumentation output Root joins; logcat-only println never reaches it. */
    private fun report(message: String) = InstrumentationRegistry.getInstrumentation()
        .sendStatus(0, Bundle().apply { putString("stream", message + "\n") })

    private fun selected(phase: String) = assumeTrue("Root selects $PHASE_ARGUMENT=$phase for its joined run",
        InstrumentationRegistry.getArguments().getString(PHASE_ARGUMENT) == phase)

    private companion object {
        const val PHASE_ARGUMENT = "genre456Phase"
        const val PREPARE = "prepare-source-signed-out"
        const val VERIFY = "verify-source-signed-out"
        val SCENARIO = GenreRestartScenario.SOURCE_SIGNED_OUT
        const val PUZZLE = "puzzle"
        const val RACING = "racing"
        const val SCREENSCRAPER = "screenscraper"
        /** ScreenScraper numeric genre mapped to racing in SourceGameGenresTest's accepted examples. */
        const val RACING_SOURCE_ID = 2884
    }
}
