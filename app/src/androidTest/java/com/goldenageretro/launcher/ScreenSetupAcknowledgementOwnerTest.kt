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
import com.goldenageretro.hardware.ArrangementState.Previewing
import com.goldenageretro.hardware.ArrangementState.Settled
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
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
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Arrange your screens owner itself against the app's real store (baseline 164 C1; INV-21/22/40/90/91/92/96): a
 * preview started before the store is read keeps exactly its own deadline when the read lands (before, at or after
 * it), and the composition of screens that are no longer current is never dropped: a valid read of the new screens
 * carries its waiting choice as the withdrawn draft, a failed read neither erases it nor reads as an empty layout, and
 * the old screens' late write changes nothing.
 *
 * Runs only in Sol's disposable qualification clone. Each method uses its own fresh configurations ("164|" plus a
 * random fixture UUID), at most one record each, and deletes nothing. Every confirm and read is the real public store;
 * the fixture only holds an open, fails an open, holds a write or loses a reply. Times, layouts and revisions are
 * literals. The owner's state is read directly: no page, display, second screen or real cancellation is involved.
 */
@RunWith(AndroidJUnit4::class)
class ScreenSetupAcknowledgementOwnerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = AtomicLong(1_000_000)
    private val confirms = AtomicInteger()
    private val tag = UUID.randomUUID().toString()
    private val realOpen: suspend (Context) -> DisplayArrangements = { DisplayArrangements.open(it) }

    private fun held(): CompletableDeferred<Unit> = CompletableDeferred()

    private val panelA = DisplaySignature("Panel 164 A", true, 68 to 120, null, "Upper")
    private val panelB = DisplaySignature("Panel 164 B", false, 69 to 121, null, "Lower")

    /** Two above One on two literal screens; the owner needs no real display for its own state. */
    private val chosen = Arrangement(mapOf(Label.One to panelA, Label.Two to panelB),
        PhysicalLayout.Vertical(Label.Two, Label.One), ContentRoles(Label.Two, Label.One))

    private fun ownerDigest(name: String) = DisplayArrangements.configurationDigest("164|$tag|owner|$name")
    private fun lease(digest: String) = SetupLease(UUID.randomUUID(), digest)
    private suspend fun stored(digest: String) = DisplayArrangements.open(context).read(digest)

    private fun CoroutineScope.owner(fixture: suspend (ArrangementRequest) -> Unit = {}) =
        ScreenSetupAcknowledgementOwner(this, { now.get() }, { confirms.incrementAndGet(); fixture(it) })

    /** Waits (bounded) until the owner's write has answered, leaving [waiting]. */
    private suspend fun answered(owner: ScreenSetupAcknowledgementOwner, waiting: RememberStatus) =
        withTimeout(10_000) { while (owner.status == waiting) delay(10) }

    /** [owner] loads [digest] with its open held until [gate], while the test proposes [chosen] at the current time. */
    private suspend fun CoroutineScope.previewWhileReading(owner: ScreenSetupAcknowledgementOwner, digest: String,
        gate: CompletableDeferred<Unit>): Long {
        launch { owner.leases.load(lease(digest), context, { gate.await(); DisplayArrangements.open(it) }) }
        yield()
        val start = now.get()
        assertTrue("a preview before the read", owner.propose(chosen))
        assertEquals("its own deadline", Previewing(chosen, Settled(null, null), start + 15_000, 0), owner.preview)
        return start
    }

    // 26
    @Test fun aPreviewStartedBeforeTheReadKeepsItsOwnDeadline() = runBlocking<Unit> {
        val digest = ownerDigest("26")
        val owner = owner()
        val gate = held()
        val start = previewWhileReading(owner, digest, gate)
        now.addAndGet(10_000)
        gate.complete(Unit)
        withTimeout(10_000) { while (owner.confirmation == null) delay(10) }
        assertEquals("the read gives it no new time", Previewing(chosen, Settled(null, null), start + 15_000, 0),
            owner.preview)
        assertEquals("a timely Keep now asks the store", KeepResult.Remembering, owner.keep())
        answered(owner, RememberStatus.Remembering)
        assertEquals("remembered on the receipt", RememberStatus.Remembered, owner.status)
        val record = stored(digest)
        assertEquals("the saved layout", chosen, record?.let { ArrangementCodec.decode(it.encoded) })
        assertEquals("its revision", 1L, record?.revision)
    }

    // 27
    @Test fun aReadLandingAtTheDeadlineDoesNotReviveThePreview() = runBlocking<Unit> {
        val digest = ownerDigest("27")
        val owner = owner()
        val gate = held()
        val start = previewWhileReading(owner, digest, gate)
        now.addAndGet(15_000)
        gate.complete(Unit)
        withTimeout(10_000) { while (owner.confirmation == null) delay(10) }
        assertEquals("still its own, now reached, deadline", Previewing(chosen, Settled(null, null), start + 15_000, 0),
            owner.preview)
        assertEquals("a Keep at the deadline reverts", KeepResult.Reverted, owner.keep())
        assertEquals("the earlier layout", Settled(null, null), owner.preview)
        assertEquals("no confirm", 0, confirms.get())
        assertNull("nothing written", stored(digest))
    }

    // 28
    @Test fun aReadLandingAfterTheDeadlineRevertsAtTheNextTick() = runBlocking<Unit> {
        val digest = ownerDigest("28")
        val owner = owner()
        val gate = held()
        val start = previewWhileReading(owner, digest, gate)
        now.addAndGet(20_000)
        gate.complete(Unit)
        withTimeout(10_000) { while (owner.confirmation == null) delay(10) }
        assertEquals("its own, passed, deadline", Previewing(chosen, Settled(null, null), start + 15_000, 0),
            owner.preview)
        assertTrue("the next tick reverts", owner.tick())
        assertEquals("the earlier layout", Settled(null, null), owner.preview)
        assertEquals("a later Keep does nothing", KeepResult.Nothing, owner.keep())
        assertEquals("no confirm", 0, confirms.get())
        assertNull("nothing written", stored(digest))
    }

    /** [owner] on [digest]: read, [chosen] previewed and kept, its write sent through [owner]'s fixture. */
    private suspend fun CoroutineScope.keptOn(owner: ScreenSetupAcknowledgementOwner, digest: String) {
        launch { owner.leases.load(lease(digest), context, realOpen) }.join()
        assertTrue("previewing", owner.propose(chosen))
        assertEquals("a timely Keep asks the store", KeepResult.Remembering, owner.keep())
    }

    // 29
    @Test fun otherScreensCarryTheWaitingChoiceAsADraft() = runBlocking<Unit> {
        val first = ownerDigest("29a")
        val second = ownerDigest("29b")
        val owner = owner { throw CancellationException("fixture: the reply is lost before any write") }
        keptOn(owner, first)
        answered(owner, RememberStatus.Remembering)
        assertEquals("unconfirmed", RememberStatus.Unconfirmed, owner.status)
        owner.leases.revoke()
        val next = lease(second)
        launch { owner.leases.load(next, context, realOpen) }.join()
        val adopted = owner.confirmation
        assertTrue("the other screens' read is in effect", adopted != null)
        assertEquals("their configuration", second, adopted?.acknowledgement?.context?.configurationDigest)
        assertNull("nothing saved for them", adopted?.acknowledgement?.durable)
        assertEquals("the waiting choice is the withdrawn draft", chosen, adopted?.withdrawn)
        assertSame("only their own store can be written", next, owner.leases.writable()?.first)
        assertNull("nothing written for the first screens", stored(first))
    }

    // 30
    @Test fun aFailedReadForOtherScreensKeepsTheWaitingChoice() = runBlocking<Unit> {
        val first = ownerDigest("30a")
        val second = ownerDigest("30b")
        val owner = owner { throw CancellationException("fixture: the reply is lost before any write") }
        keptOn(owner, first)
        answered(owner, RememberStatus.Remembering)
        owner.leases.revoke()
        launch { owner.leases.load(lease(second), context, { error("fixture: the store cannot be read now") }) }.join()
        assertNull("nothing from the first screens is in effect", owner.confirmation)
        assertTrue("nothing can be remembered under this read", owner.unreadable)
        assertEquals("the failed read is not an empty layout", Settled(null, null), owner.preview)
        assertTrue("nothing is writable", owner.leases.writable() == null)
        launch { owner.leases.load(lease(second), context, realOpen) }.join()
        assertEquals("a later valid read still carries the waiting choice", chosen, owner.confirmation?.withdrawn)
    }

    // 31
    @Test fun anOldScreensLateWriteChangesNothing() = runBlocking<Unit> {
        val first = ownerDigest("31a")
        val second = ownerDigest("31b")
        val gate = held()
        val owner = owner { gate.await() }
        keptOn(owner, first)
        owner.leases.revoke()
        launch { owner.leases.load(lease(second), context, realOpen) }.join()
        val settled = owner.confirmation
        assertEquals("the waiting choice is the withdrawn draft", chosen, settled?.withdrawn)
        gate.complete(Unit)
        withTimeout(10_000) { while (stored(first) == null) delay(10) }
        val moved = withTimeoutOrNull(1_000) { while (owner.confirmation === settled) delay(10) }
        assertNull("the old write's answer changed nothing", moved)
        assertSame("the same composition", settled, owner.confirmation)
        assertEquals("no status from the old write", RememberStatus.None, owner.status)
        assertEquals("the old write really landed", chosen, stored(first)?.let { ArrangementCodec.decode(it.encoded) })
    }
}
