/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementState.Settled
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.persistence.DisplayArrangementResult
import com.goldenageretro.persistence.DisplayArrangements
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Arrange your screens owner's waiting choice across owners, and what it admits while a confirm waits
 * (baseline 165; INV-19/21/22/24/90/91/92/96): a choice that is Pending, refused (a real Conflict) or Unconfirmed is
 * carried to other screens' valid read as the withdrawn draft and never becomes their desired layout, their revision or
 * their store; a failed or malformed replacement read neither erases it nor reads as an empty layout, and the old
 * screens' late real write changes nothing; while Pending or Unconfirmed, Keep, Undo, a new proposal and a tick change
 * nothing and send nothing more.
 *
 * Direct-owner tests in Sol's disposable qualification clone: no page, display or Presentation. Each method uses fresh
 * configurations ("165|" plus a random fixture UUID), at most two records each, and deletes nothing. Every read and
 * confirm is the app's real public store; the fixture only holds a write on a barrier (released in finally), writes a
 * real competing confirm, commits the owner's own request then loses its reply, or fails an open. Expected layouts,
 * revisions, texts and statuses are literals; nothing expected is taken from the owner's own output.
 */
@RunWith(AndroidJUnit4::class)
class ScreenSetupAcknowledgementDraftTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = AtomicLong(1_000_000)
    private val confirms = AtomicInteger()
    private val tag = UUID.randomUUID().toString()

    private val panelA = DisplaySignature("Panel 165 A", true, 68 to 120, null, "Upper")
    private val panelB = DisplaySignature("Panel 165 B", false, 69 to 121, null, "Lower")
    private fun arrangement(layout: PhysicalLayout, games: Label, library: Label) =
        Arrangement(mapOf(Label.One to panelA, Label.Two to panelB), layout, ContentRoles(games, library))

    /** One above Two, games on One. */
    private val base = arrangement(PhysicalLayout.Vertical(Label.One, Label.Two), Label.One, Label.Two)
    /** Two above One, games on Two: the user's waiting choice. */
    private val chosen = arrangement(PhysicalLayout.Vertical(Label.Two, Label.One), Label.Two, Label.One)
    /** Side by side: another writer's choice, or the other screens' saved layout. */
    private val other = arrangement(PhysicalLayout.SideBySide(Label.One, Label.Two), Label.One, Label.Two)

    private fun digest(name: String) = DisplayArrangements.configurationDigest("165|$tag|draft|$name")
    private fun lease(digest: String) = SetupLease(UUID.randomUUID(), digest)
    private suspend fun stored(digest: String) = DisplayArrangements.open(context).read(digest)
    private suspend fun store() = DisplayArrangements.open(context)

    private val realOpen: suspend (Context) -> DisplayArrangements = { DisplayArrangements.open(it) }
    private val failingOpen: suspend (Context) -> DisplayArrangements = { error("fixture: this read fails") }

    private fun CoroutineScope.owner(fixture: suspend (ArrangementRequest) -> Unit = {}) =
        ScreenSetupAcknowledgementOwner(this, { now.get() }, { confirms.incrementAndGet(); fixture(it) })

    private suspend fun seed(digest: String, encoded: String, previous: String?, revision: Long) {
        val result = store().confirm(digest, encoded, previous, revision, UUID.randomUUID())
        assertTrue("fixture: the seed is recorded: $result", result is DisplayArrangementResult.Recorded)
    }

    private suspend fun CoroutineScope.loaded(owner: ScreenSetupAcknowledgementOwner, next: SetupLease,
        open: suspend (Context) -> DisplayArrangements = realOpen) =
        launch { owner.leases.load(next, context, open) }.join()

    /** [owner] reads [digest], previews [chosen] and keeps it: its one request goes to the fixture, then the store. */
    private suspend fun CoroutineScope.kept(owner: ScreenSetupAcknowledgementOwner, digest: String) {
        loaded(owner, lease(digest))
        assertTrue("prerequisite: previewing", owner.propose(chosen))
        assertEquals("prerequisite: a timely Keep asks the store", KeepResult.Remembering, owner.keep())
    }

    /** Waits (bounded) until the owner's write has answered. */
    private suspend fun settled(owner: ScreenSetupAcknowledgementOwner) =
        withTimeout(10_000) { while (owner.status == RememberStatus.Remembering) delay(10) }

    /** The fixture writes another writer's real confirm from the same base, so the owner's own gets a Conflict. */
    private val competing: suspend (ArrangementRequest) -> Unit = { request ->
        val result = store().confirm(request.context.configurationDigest, ArrangementCodec.encode(other),
            request.previousEncoded, request.expectedRevision, UUID.randomUUID())
        assertTrue("fixture: the competing write is recorded", result is DisplayArrangementResult.Recorded)
    }

    /** The fixture commits the owner's exact request, then loses the reply. */
    private val committedThenLost: suspend (ArrangementRequest) -> Unit = { request ->
        val result = store().confirm(request.context.configurationDigest, request.encoded, request.previousEncoded,
            request.expectedRevision, request.operationId)
        assertTrue("fixture: the exact request is committed", result is DisplayArrangementResult.Recorded)
        throw CancellationException("fixture: the reply is lost")
    }

    private val lostBeforeWriting: suspend (ArrangementRequest) -> Unit =
        { throw CancellationException("fixture: the reply is lost before any write") }

    /** After a change of owner and a valid read of [digest]: that read in effect, the choice only a draft. */
    private fun assertCarried(owner: ScreenSetupAcknowledgementOwner, next: SetupLease, durableRevision: Long?) {
        val adopted = owner.confirmation
        assertEquals("the new screens are in effect", ArrangementContext(next.epoch, next.digest!!),
            adopted?.acknowledgement?.context)
        assertEquals("the waiting choice is the withdrawn draft", chosen, adopted?.withdrawn)
        assertNull("it is not their desired layout", adopted?.candidate)
        assertNull("nothing is asked of their store", adopted?.acknowledgement?.request)
        assertEquals("their own revision", durableRevision, adopted?.acknowledgement?.durable?.revision)
        assertSame("only their lease can write", next, owner.leases.writable()?.first)
    }

    // ---- 07–14: the waiting choice across a change of owner ------------------------------------------------------

    // 07
    @Test fun aPendingChoiceIsCarriedToOtherScreensWithoutTheirOldRevision() = runBlocking<Unit> {
        val first = digest("07a")
        val second = digest("07b")
        seed(first, ArrangementCodec.encode(base), null, 0)
        val gate = CompletableDeferred<Unit>()
        try {
            val owner = owner { gate.await() }
            kept(owner, first)
            assertEquals("pending", RememberStatus.Remembering, owner.status)
            owner.leases.revoke()
            val next = lease(second)
            loaded(owner, next)
            assertCarried(owner, next, null)
        } finally { gate.complete(Unit) }
    }

    // 08
    @Test fun aRefusedChoiceIsCarriedAsTheDraftNotTheCompetitorsLayout() = runBlocking<Unit> {
        val first = digest("08a")
        val second = digest("08b")
        seed(first, ArrangementCodec.encode(base), null, 0)
        val owner = owner(competing)
        kept(owner, first)
        settled(owner)
        assertEquals("not remembered", RememberStatus.NotRemembered, owner.status)
        assertEquals("prerequisite: the store holds the competitor's layout", other,
            stored(first)?.let { ArrangementCodec.decode(it.encoded) })
        owner.leases.revoke()
        val next = lease(second)
        loaded(owner, next)
        assertCarried(owner, next, null)
        assertFalse("the competitor's layout is not the draft", owner.confirmation?.withdrawn == other)
    }

    // 09
    @Test fun anUnconfirmedChoiceIsCarriedToTheOtherScreensRealSavedPair() = runBlocking<Unit> {
        val first = digest("09a")
        val second = digest("09b")
        seed(second, ArrangementCodec.encode(base), null, 0)
        seed(second, ArrangementCodec.encode(other), ArrangementCodec.encode(base), 1)
        val owner = owner(lostBeforeWriting)
        kept(owner, first)
        settled(owner)
        assertEquals("unconfirmed", RememberStatus.Unconfirmed, owner.status)
        owner.leases.revoke()
        val next = lease(second)
        loaded(owner, next)
        assertCarried(owner, next, 2L)
        assertEquals("their saved pair is what is in effect", Settled(other, base), owner.confirmation?.preview)
        assertEquals("their saved previous text", ArrangementCodec.encode(base),
            owner.confirmation?.acknowledgement?.durable?.previousEncoded)
        assertNull("nothing written for the first screens", stored(first))
    }

    /** [owner] moves to [second], whose first read fails: nothing in effect, nothing writable, not an empty layout. */
    private suspend fun CoroutineScope.failedThenValid(owner: ScreenSetupAcknowledgementOwner, second: String) {
        owner.leases.revoke()
        loaded(owner, lease(second), failingOpen)
        assertNull("nothing of either screens is in effect", owner.confirmation)
        assertTrue("unreadable", owner.unreadable)
        assertNull("nothing can be written", owner.leases.writable())
        val next = lease(second)
        loaded(owner, next)
        assertCarried(owner, next, null)
    }

    // 10
    @Test fun aFailedReadAfterPendingKeepsTheWaitingChoice() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        try {
            val owner = owner { gate.await() }
            kept(owner, digest("10a"))
            failedThenValid(owner, digest("10b"))
        } finally { gate.complete(Unit) }
    }

    // 11
    @Test fun aFailedReadAfterARefusalKeepsTheWaitingChoice() = runBlocking<Unit> {
        val first = digest("11a")
        seed(first, ArrangementCodec.encode(base), null, 0)
        val owner = owner(competing)
        kept(owner, first)
        settled(owner)
        assertEquals("not remembered", RememberStatus.NotRemembered, owner.status)
        failedThenValid(owner, digest("11b"))
    }

    /** As [failedThenValid], but the replacement read finds a malformed saved layout on [bad]. */
    private suspend fun CoroutineScope.malformedThenValid(owner: ScreenSetupAcknowledgementOwner, bad: String,
        good: String) {
        owner.leases.revoke()
        loaded(owner, lease(bad))
        assertNull("the malformed layout is not in effect", owner.confirmation)
        assertTrue("unreadable, not empty", owner.unreadable)
        assertNull("nothing can be written", owner.leases.writable())
        val next = lease(good)
        loaded(owner, next)
        assertCarried(owner, next, null)
    }

    // 12
    @Test fun aMalformedSavedLayoutNeitherErasesTheChoiceNorReadsAsEmpty() = runBlocking<Unit> {
        val bad = digest("12b")
        seed(bad, MALFORMED, null, 0)
        val owner = owner(lostBeforeWriting)
        kept(owner, digest("12a"))
        settled(owner)
        malformedThenValid(owner, bad, digest("12c"))
    }

    // 13
    @Test fun aMalformedSavedUndoNeitherErasesTheChoiceNorReadsAsEmpty() = runBlocking<Unit> {
        val bad = digest("13b")
        seed(bad, ArrangementCodec.encode(base), null, 0)
        seed(bad, ArrangementCodec.encode(other), MALFORMED, 1)
        val owner = owner(lostBeforeWriting)
        kept(owner, digest("13a"))
        settled(owner)
        malformedThenValid(owner, bad, digest("13c"))
    }

    // 14
    @Test fun theOldScreensLateWriteAfterAFailedReadChangesNothing() = runBlocking<Unit> {
        val first = digest("14a")
        val second = digest("14b")
        val gate = CompletableDeferred<Unit>()
        try {
            val owner = owner { gate.await() }
            kept(owner, first)
            owner.leases.revoke()
            val failed = lease(second)
            loaded(owner, failed, failingOpen)
            gate.complete(Unit)
            withTimeout(10_000) { while (stored(first) == null) delay(10) }
            val moved = withTimeoutOrNull(1_000) {
                while (owner.confirmation == null && owner.status == RememberStatus.None) delay(10)
            }
            assertNull("the old write's answer changed nothing", moved)
            assertNull("still nothing in effect", owner.confirmation)
            assertTrue("still unreadable", owner.unreadable)
            assertTrue("the failed lease is still current", owner.leases.isCurrent(failed))
            assertNull("still nothing writable", owner.leases.writable())
            assertEquals("the old write really landed", chosen,
                stored(first)?.let { ArrangementCodec.decode(it.encoded) })
            val next = lease(second)
            loaded(owner, next)
            assertCarried(owner, next, null)
        } finally { gate.complete(Unit) }
    }

    // ---- 15–18: nothing more while a confirm waits --------------------------------------------------------------

    // 15
    @Test fun aRepeatedKeepWhilePendingSendsNothingMore() = runBlocking<Unit> {
        val d = digest("15")
        val gate = CompletableDeferred<Unit>()
        try {
            val owner = owner { gate.await() }
            kept(owner, d)
            val pending = owner.confirmation
            assertEquals("a repeated Keep does nothing", KeepResult.Nothing, owner.keep())
            assertSame("the same composition", pending, owner.confirmation)
            assertEquals("still remembering", RememberStatus.Remembering, owner.status)
            gate.complete(Unit)
            settled(owner)
            assertEquals("remembered on the one receipt", RememberStatus.Remembered, owner.status)
            assertEquals("one confirm", 1, confirms.get())
            assertEquals("one row at revision 1", 1L, stored(d)?.revision)
        } finally { gate.complete(Unit) }
    }

    // 16
    @Test fun undoWhilePendingChangesNothing() = runBlocking<Unit> {
        val d = digest("16")
        val gate = CompletableDeferred<Unit>()
        try {
            val owner = owner { gate.await() }
            kept(owner, d)
            val pending = owner.confirmation
            assertFalse("Undo withdraws nothing", owner.undo())
            assertSame("the same composition", pending, owner.confirmation)
            assertEquals("still remembering", RememberStatus.Remembering, owner.status)
            gate.complete(Unit)
            settled(owner)
            assertEquals("remembered on the one receipt", RememberStatus.Remembered, owner.status)
            assertEquals("the kept layout", chosen, stored(d)?.let { ArrangementCodec.decode(it.encoded) })
        } finally { gate.complete(Unit) }
    }

    // 17
    @Test fun aNewProposalWhilePendingChangesNothing() = runBlocking<Unit> {
        val d = digest("17")
        val gate = CompletableDeferred<Unit>()
        try {
            val owner = owner { gate.await() }
            kept(owner, d)
            val pending = owner.confirmation
            val request = pending?.acknowledgement?.request
            assertFalse("no new preview while remembering", owner.propose(other))
            assertSame("the same composition", pending, owner.confirmation)
            assertSame("the same single request", request, owner.confirmation?.acknowledgement?.request)
            gate.complete(Unit)
            settled(owner)
            assertEquals("one confirm, under the one operation", 1, confirms.get())
            assertEquals("that operation's row", request?.operationId, stored(d)?.operationId)
        } finally { gate.complete(Unit) }
    }

    // 18
    @Test fun nothingIsRetriedWhileUnconfirmed() = runBlocking<Unit> {
        val d = digest("18")
        val owner = owner(committedThenLost)
        kept(owner, d)
        settled(owner)
        assertEquals("unconfirmed", RememberStatus.Unconfirmed, owner.status)
        val unknown = owner.confirmation
        assertEquals("Keep does nothing", KeepResult.Nothing, owner.keep())
        assertFalse("Undo withdraws nothing", owner.undo())
        assertFalse("no new preview", owner.propose(other))
        assertFalse("no tick reverts anything", owner.tick())
        assertSame("the same composition", unknown, owner.confirmation)
        assertEquals("still unconfirmed", RememberStatus.Unconfirmed, owner.status)
        assertEquals("one confirm, no retry", 1, confirms.get())
        assertEquals("the one committed row", 1L, stored(d)?.revision)
    }

    // ---- 20: repeated failed reads, then other screens ----------------------------------------------------------

    // 20
    @Test fun repeatedFailedReadsThenOtherScreensKeepTheChoiceExactly() = runBlocking<Unit> {
        val owner = owner(lostBeforeWriting)
        kept(owner, digest("20a"))
        settled(owner)
        owner.leases.revoke()
        val failing = digest("20b")
        repeat(FAILED_READS) {
            loaded(owner, lease(failing), failingOpen)
            assertNull("failed read ${it + 1}: nothing in effect", owner.confirmation)
            assertTrue("failed read ${it + 1}: unreadable", owner.unreadable)
        }
        val next = lease(digest("20c"))
        loaded(owner, next)
        assertCarried(owner, next, null)
        assertEquals("one confirm only: nothing sent or rebased since", 1, confirms.get())
        assertNull("nothing written for the new screens", stored(next.digest!!))
    }

    private companion object {
        /** Text the codec never produces: the store accepts it, the owner must not read it as nothing saved. */
        const val MALFORMED = "165-not-an-arrangement"
        const val FAILED_READS = 3
    }
}
