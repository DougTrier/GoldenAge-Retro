/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.ProviderReferenceClear
import com.goldenageretro.persistence.ScreenScraperGenreMap
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreRequest
import com.goldenageretro.persistence.SourceGenreWrite
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline439 explicit source-genre control session over the real accepted434 facade on a disposable synthetic store
 * (INV-47/89–96/117/159/166). Asynchronous order is made deterministic with an explicit gate in the probe; the only
 * failures injected are a read failure, a failure before the store is reached and a reply lost after the real commit.
 * No network, vault key, credential, personal namespace or UI.
 */
@RunWith(AndroidJUnit4::class)
class SourceGenreControlSessionTest {
    private val fixture = ScraperGenreImportFixture()
    private val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After fun close() {
        owner.cancel()
        fixture.close()
    }

    private fun probe() = SourceGenreControlProbe(SourceGenreControlAccess.of(fixture.source))

    @Test fun openingReadsTheDisabledDefaultWithoutWritingAPreference() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        val view = session.settled()
        assertEquals(SourceGenreControlStatus.Idle, view.status)
        assertEquals(SourceGenrePreference(enabled = false, authorized = false, canEnable = true, everConfigured = false),
            view.current)
        assertNull(view.desired)
        assertTrue("no control is sent without an explicit intent", probe.requests.isEmpty())
        val state = fixture.source.state()
        assertFalse(state.enabled)
        assertEquals("no preference epoch was created", 0L, state.sourceEpoch)
    }

    @Test fun explicitEnableAndDisableAreAcknowledgedAndThenReadAgain() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        assertTrue(onSessionMain { session.request(true) })
        val enabled = session.until { it.status is SourceGenreControlStatus.Acknowledged }
        assertEquals(true, enabled.current?.enabled)
        assertEquals(true, enabled.current?.authorized)
        assertNull("an acknowledged intent is no longer pending desire", enabled.desired)
        assertEquals(probe.requests.single().operationId,
            (enabled.status as SourceGenreControlStatus.Acknowledged).operationId)
        assertTrue(onSessionMain { session.request(false) })
        val disabled = session.untilAcknowledged(probe, 1)
        assertEquals(false, disabled.current?.enabled)
        assertFalse(fixture.source.state().enabled)
    }

    @Test fun aRevokedProviderIsReadAgainAndNeverReenabledAutomatically() = runBlocking {
        val reference = fixture.syntheticReference()
        fixture.configure(reference)
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        onSessionMain { session.request(true) }
        assertEquals(true, session.until { it.status is SourceGenreControlStatus.Acknowledged }.current?.authorized)
        assertEquals(ProviderReferenceClear.Cleared,
            fixture.store.clearCredentialReference(SourceGameGenres.PROVIDER, reference))
        assertTrue(onSessionMain { session.refresh() })
        val revoked = session.until { it.status == SourceGenreControlStatus.Idle }
        assertEquals("desired preference survives the revocation", true, revoked.current?.enabled)
        assertEquals(false, revoked.current?.authorized)
        assertEquals("a refresh never writes", 1, probe.requests.size)
        onSessionMain { session.request(true) }
        val refused = session.until { it.status is SourceGenreControlStatus.Refused }
        assertEquals(SourceGenreWrite.Reason.UNAUTHORIZED, (refused.status as SourceGenreControlStatus.Refused).reason)
        assertEquals(false, refused.current?.authorized)
        assertEquals("the refused intent stays visible, unapplied", true, refused.desired)
        assertEquals("no automatic resend", 2, probe.requests.size)
    }

    @Test fun repeatingAnUnchangedPreferencePreservesSourceObservations() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        onSessionMain { session.request(true) }
        session.until { it.status is SourceGenreControlStatus.Acknowledged }
        val game = fixture.games[0]
        val scope = checkNotNull(fixture.source.scope(game.gameId, game.identityLinkRevision))
        assertTrue(fixture.source.set(SourceGenreRequest(scope, UUID.randomUUID(), ScreenScraperGenreMap.map(setOf(2884)),
            5_000)) is SourceGenreWrite.Durable)
        val before = fixture.observed(0)
        val epoch = fixture.source.state().sourceEpoch
        onSessionMain { session.request(true) }
        session.untilAcknowledged(probe, 1)
        assertEquals(before, fixture.observed(0))
        assertEquals(epoch, fixture.source.state().sourceEpoch)
    }

    @Test fun rapidIntentsKeepOnlyTheLatestSuccessor() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        val gate = CompletableDeferred<Unit>()
        probe.gate = gate
        onSessionMain { session.request(true) }
        probe.awaitEntered(1)
        onSessionMain {
            session.request(false)
            session.request(true)
            session.request(false)
        }
        assertEquals("the latest intent is shown as desired, not current", false, session.state.value.desired)
        assertTrue(session.state.value.status is SourceGenreControlStatus.Pending)
        gate.complete(Unit)
        probe.awaitReturned(2)
        val final = session.untilAcknowledged(probe, 1)
        assertEquals("one admitted plus only the latest successor", listOf(true, false), probe.requests.map { it.enabled })
        assertEquals(false, final.current?.enabled)
        assertNull(final.desired)
    }

    @Test fun aStaleProviderRevisionIsRefusedAndShownTruthfully() = runBlocking {
        val reference = fixture.syntheticReference()
        fixture.configure(reference)
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        val gate = CompletableDeferred<Unit>()
        probe.gate = gate
        onSessionMain { session.request(true) }
        probe.awaitEntered(1)
        fixture.configure(reference, label = "Synthetic relabel")
        gate.complete(Unit)
        val refused = session.until { it.status is SourceGenreControlStatus.Refused }
        assertEquals(SourceGenreWrite.Reason.PROVIDER_CHANGED, (refused.status as SourceGenreControlStatus.Refused).reason)
        assertEquals(false, refused.current?.enabled)
        assertEquals(true, refused.desired)
        assertEquals(1, probe.requests.size)
    }

    @Test fun aStaleSourceEpochIsRefusedWithoutRebasing() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        val gate = CompletableDeferred<Unit>()
        probe.gate = gate
        onSessionMain { session.request(true) }
        probe.awaitEntered(1)
        assertTrue(fixture.preference(true) is SourceGenreWrite.Durable)
        gate.complete(Unit)
        val refused = session.until { it.status is SourceGenreControlStatus.Refused }
        assertEquals(SourceGenreWrite.Reason.SOURCE_CHANGED, (refused.status as SourceGenreControlStatus.Refused).reason)
        assertEquals("the other writer's state is read, not the session's", true, refused.current?.enabled)
        assertEquals(1, probe.requests.size)
    }

    @Test fun aLostCommittedReplyIsUncertainAndOnlyTheExactRetryAcknowledges() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        probe.loseNextReply = true
        onSessionMain { session.request(true) }
        val uncertain = session.until { it.status is SourceGenreControlStatus.Uncertain }
        val committed = probe.replies.single() as SourceGenreWrite.Durable
        assertEquals("the store committed; the session still does not claim it", true, uncertain.current?.enabled)
        assertEquals(true, uncertain.desired)
        val readsBefore = probe.reads.value
        assertTrue(onSessionMain { session.refresh() })
        withTimeout(20_000) {
            probe.reads.first { it > readsBefore }
            // Returning from IO precedes Main publication. Join actual admitted work before the next retry.
            // Keep the original20s budget, every outcome assertion and the single explicit retry.
            checkNotNull(owner.coroutineContext[kotlinx.coroutines.Job]).children.toList().forEach { it.join() }
        }
        val read = onSessionMain { session.state.value }
        assertTrue("a current read keeps the command uncertain", read.status is SourceGenreControlStatus.Uncertain)
        assertEquals(true, read.current?.enabled)
        assertTrue(onSessionMain { session.retry() })
        val acknowledged = session.until { it.status is SourceGenreControlStatus.Acknowledged }
        assertEquals(2, probe.requests.size)
        assertSame("the retry resends the same frozen command", probe.requests[0], probe.requests[1])
        assertEquals(committed.revision, (acknowledged.status as SourceGenreControlStatus.Acknowledged).revision)
        assertEquals(true, acknowledged.current?.enabled)
        assertNull(acknowledged.desired)
        assertFalse("nothing is left to retry", onSessionMain { session.retry() })
    }

    @Test fun aNewIntentAfterAnUncertainOutcomeReadsAgainAndNeverRebasesIt() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        probe.failNextBeforeCommit = true
        onSessionMain { session.request(true) }
        session.until { it.status is SourceGenreControlStatus.Uncertain }
        assertFalse(fixture.source.state().enabled)
        onSessionMain { session.request(true) }
        session.until { it.status is SourceGenreControlStatus.Acknowledged }
        assertEquals(2, probe.requests.size)
        assertNotEquals("a fresh command, not the abandoned one", probe.requests[0].operationId,
            probe.requests[1].operationId)
        assertTrue(fixture.source.state().enabled)
        assertFalse("the abandoned command is never retried", onSessionMain { session.retry() })
    }

    @Test fun aStorageReadFailureIsUnavailableNeverOff() = runBlocking {
        val probe = probe()
        probe.failReads = true
        val session = openSourceSession(owner, probe)
        val failed = session.settled()
        assertEquals(SourceGenreControlStatus.StorageUnavailable, failed.status)
        assertNull("unknown, not disabled", failed.current)
        probe.failReads = false
        assertTrue(onSessionMain { session.refresh() })
        val read = session.until { it.status == SourceGenreControlStatus.Idle }
        assertEquals(false, read.current?.enabled)
        assertTrue(probe.requests.isEmpty())
    }

    @Test fun ownerCancellationPropagatesAndLeavesTheCommandUncertain() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val probe = probe()
        val session = openSourceSession(scope, probe)
        session.settled()
        val gate = CompletableDeferred<Unit>()
        probe.gate = gate
        onSessionMain { session.request(true) }
        probe.awaitEntered(1)
        onSessionMain { scope.cancel() }
        val view = session.until { it.status is SourceGenreControlStatus.Uncertain }
        assertEquals(probe.requests.single().operationId, (view.status as SourceGenreControlStatus.Uncertain).operationId)
        gate.complete(Unit)
        assertEquals("the cancelled caller never reached the store", 0, probe.returned.value)
        assertFalse(fixture.source.state().enabled)
    }

    @Test fun closingDropsLateRepliesWithoutCancellingAdmittedWork() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        val gate = CompletableDeferred<Unit>()
        probe.gate = gate
        onSessionMain { session.request(true) }
        probe.awaitEntered(1)
        val readsBefore = probe.reads.value
        onSessionMain { session.close() }
        assertEquals(SourceGenreControlStatus.Closed, session.state.value.status)
        gate.complete(Unit)
        probe.awaitReturned(1)
        withTimeout(20_000) { probe.reads.first { it > readsBefore } }
        onSessionMain { }
        assertTrue("admitted work completed", probe.replies.single() is SourceGenreWrite.Durable)
        assertTrue(fixture.source.state().enabled)
        assertEquals("a late reply never reopens the session", SourceGenreControlStatus.Closed, session.state.value.status)
        assertFalse(onSessionMain { session.request(false) })
        assertEquals(1, probe.requests.size)
    }

    // Root C1 appended proofs: bounded iterative draining, misbound generation and post-control reads.

    @Test fun aLongReplacedIntentChainRunsOneControlAtATimeAndOnlyTheLatestSuccessor() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        probe.holdEach = true
        onSessionMain { session.request(true) }
        val expected = mutableListOf(true)
        for (round in 1..CHAIN_ROUNDS) {
            probe.awaitEntered(round)
            val latest = round % 2 == 0
            onSessionMain {
                repeat(10) { replaced -> session.request(replaced % 2 == 0) }
                session.request(latest)
            }
            assertEquals(latest, session.state.value.desired)
            expected += latest
            probe.releases.send(Unit)
        }
        probe.releases.send(Unit)
        probe.awaitReturned(CHAIN_ROUNDS + 1)
        val final = session.untilAcknowledged(probe, CHAIN_ROUNDS)
        assertEquals("the admitted control plus only each round's latest successor", expected,
            probe.requests.map { it.enabled })
        assertEquals("never more than one control in the store", 1, probe.maxInFlight.get())
        assertEquals(expected.last(), final.current?.enabled)
        assertEquals(expected.last(), fixture.source.state().enabled)
        assertNull(final.desired)
    }

    /** Adapter FAULT INJECTION (labelled): a misbound read, never a production generation replacement. */
    @Test fun aMisboundStateReadIsRefusedByTheRealWriterAsWrongGeneration() = runBlocking {
        val probe = probe()
        probe.misbindGeneration = true
        val session = openSourceSession(owner, probe)
        session.settled()
        onSessionMain { session.request(true) }
        val refused = session.until { it.status is SourceGenreControlStatus.Refused }
        assertEquals(SourceGenreWrite.Reason.WRONG_GENERATION, (refused.status as SourceGenreControlStatus.Refused).reason)
        assertEquals(SourceGenreControlProbe.MISBOUND_GENERATION, probe.requests.single().generation)
        assertEquals(true, refused.desired)
        val state = fixture.source.state()
        assertFalse(state.enabled)
        assertEquals("nothing was activated", 0L, state.sourceEpoch)
        assertEquals("no automatic resend", 1, probe.requests.size)
    }

    @Test fun aPostControlReadFailureLeavesTheCurrentPreferenceUnknown() = runBlocking {
        val probe = probe()
        val session = openSourceSession(owner, probe)
        session.settled()
        probe.failReadsAfterNextControl = true
        onSessionMain { session.request(true) }
        val acknowledged = session.until { it.status is SourceGenreControlStatus.Acknowledged }
        assertEquals((probe.replies.single() as SourceGenreWrite.Durable).revision,
            (acknowledged.status as SourceGenreControlStatus.Acknowledged).revision)
        assertNull("the reply is known; the current preference is not inferred from it", acknowledged.current)
        assertTrue(fixture.source.state().enabled)
        probe.failReads = false
        assertTrue(onSessionMain { session.refresh() })
        val read = session.until { it.status == SourceGenreControlStatus.Idle }
        assertEquals(true, read.current?.enabled)
        assertEquals(true, read.current?.authorized)
    }

    @Test fun aCancelledPostControlReadSettlesTheKnownReplyAndPropagates() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val probe = probe()
        val session = openSourceSession(scope, probe)
        session.settled()
        val hold = CompletableDeferred<Unit>()
        probe.holdReadAfterNextControl = hold
        onSessionMain { session.request(true) }
        withTimeout(20_000) { probe.readHeld.first { it } }
        assertTrue(session.state.value.status is SourceGenreControlStatus.Pending)
        onSessionMain { scope.cancel() }
        val settled = session.until { it.status !is SourceGenreControlStatus.Pending }
        val reply = probe.replies.single() as SourceGenreWrite.Durable
        assertEquals(SourceGenreControlStatus.Acknowledged(probe.requests.single().operationId, reply.revision),
            settled.status)
        assertNull("current is unknown after the cancelled read", settled.current)
        hold.complete(Unit)
        assertTrue("the admitted control committed", fixture.source.state().enabled)
    }

    @Test fun aLostReplyWithACancelledPostControlReadStaysUncertainAndUnknown() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val probe = probe()
        val session = openSourceSession(scope, probe)
        session.settled()
        val hold = CompletableDeferred<Unit>()
        probe.loseNextReply = true
        probe.holdReadAfterNextControl = hold
        onSessionMain { session.request(true) }
        withTimeout(20_000) { probe.readHeld.first { it } }
        onSessionMain { scope.cancel() }
        val settled = session.until { it.status !is SourceGenreControlStatus.Pending }
        assertEquals(SourceGenreControlStatus.Uncertain(probe.requests.single().operationId), settled.status)
        assertNull(settled.current)
        assertEquals(true, settled.desired)
        hold.complete(Unit)
        assertEquals(1, probe.requests.size)
    }

    private companion object {
        const val CHAIN_ROUNDS = 20
    }
}
