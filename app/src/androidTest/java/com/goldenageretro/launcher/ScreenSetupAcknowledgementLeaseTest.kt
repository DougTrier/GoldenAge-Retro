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
import com.goldenageretro.persistence.DisplayArrangementResult
import com.goldenageretro.persistence.DisplayArrangements
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Arrange your screens owner's lease against reads that survive (baseline 165; INV-21/22/90/91/92/96): an older
 * lease's real public-store read is held open while a newer lease reads and installs, then released and joined in its
 * own coroutine, which is never cancelled. It must change nothing: not the composition, not the writable store, not
 * the unreadable flag and not the status, for other screens, the same screens under a new epoch, a revoked owner or a
 * lease with no screens. A failed read is never an empty layout and never confirms anything.
 *
 * Direct-owner tests in Sol's disposable qualification clone: no page, display or Presentation. Each method uses fresh
 * configurations ("165|" plus a random fixture UUID), at most two records each, and deletes nothing. Every read and
 * confirm is the app's real public store; the fixture only holds an open on a barrier, fails an open, or commits the
 * owner's own request and then loses its reply. This is concurrency the test owns, not Android's own cancellation or
 * process death. Expected layouts, revisions and texts are literals.
 */
@RunWith(AndroidJUnit4::class)
class ScreenSetupAcknowledgementLeaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = AtomicLong(1_000_000)
    private val confirms = AtomicInteger()
    private val tag = UUID.randomUUID().toString()

    private val panelA = DisplaySignature("Panel 165 A", true, 68 to 120, null, "Upper")
    private val panelB = DisplaySignature("Panel 165 B", false, 69 to 121, null, "Lower")
    private fun arrangement(layout: PhysicalLayout, games: Label, library: Label) =
        Arrangement(mapOf(Label.One to panelA, Label.Two to panelB), layout, ContentRoles(games, library))

    /** One above Two, games on One: the saved layout the fixture writes first. */
    private val base = arrangement(PhysicalLayout.Vertical(Label.One, Label.Two), Label.One, Label.Two)
    /** Two above One, games on Two: the user's choice. */
    private val chosen = arrangement(PhysicalLayout.Vertical(Label.Two, Label.One), Label.Two, Label.One)

    private fun digest(name: String) = DisplayArrangements.configurationDigest("165|$tag|lease|$name")
    private fun lease(digest: String?) = SetupLease(UUID.randomUUID(), digest)
    private suspend fun stored(digest: String) = DisplayArrangements.open(context).read(digest)

    private val realOpen: suspend (Context) -> DisplayArrangements = { DisplayArrangements.open(it) }
    private fun heldOpen(gate: CompletableDeferred<Unit>): suspend (Context) -> DisplayArrangements =
        { gate.await(); DisplayArrangements.open(it) }
    private fun heldFailingOpen(gate: CompletableDeferred<Unit>): suspend (Context) -> DisplayArrangements =
        { gate.await(); error("fixture: this read fails") }
    private val failingOpen: suspend (Context) -> DisplayArrangements = { error("fixture: this read fails") }

    private fun CoroutineScope.owner(fixture: suspend (ArrangementRequest) -> Unit = {}) =
        ScreenSetupAcknowledgementOwner(this, { now.get() }, { confirms.incrementAndGet(); fixture(it) })

    private suspend fun seedBase(digest: String) {
        val result = DisplayArrangements.open(context).confirm(digest, ArrangementCodec.encode(base), null, 0,
            UUID.randomUUID())
        assertTrue("fixture: the saved layout is recorded: $result", result is DisplayArrangementResult.Recorded)
    }

    /** Loads [next] in its own coroutine, so a held read survives while the test goes on. */
    private fun CoroutineScope.loading(owner: ScreenSetupAcknowledgementOwner, next: SetupLease,
        open: suspend (Context) -> DisplayArrangements) = launch { owner.leases.load(next, context, open) }

    /** [next] loaded to the end, so its read has installed (or failed) before the test looks. */
    private suspend fun CoroutineScope.loaded(owner: ScreenSetupAcknowledgementOwner, next: SetupLease,
        open: suspend (Context) -> DisplayArrangements = realOpen) = loading(owner, next, open).join()

    /** Releases [gate] and waits for the held read's coroutine to finish: only then can its effect be judged. */
    private suspend fun released(gate: CompletableDeferred<Unit>, held: Job) {
        gate.complete(Unit)
        withTimeout(10_000) { held.join() }
        assertTrue("prerequisite: the held read finished on its own", held.isCompleted && !held.isCancelled)
    }

    // 01
    @Test fun anOldReadOfOtherScreensChangesNothingAfterTheNewReadInstalled() = runBlocking<Unit> {
        val old = lease(digest("01a"))
        val new = lease(digest("01b"))
        seedBase(old.digest!!)
        val owner = owner()
        val gate = CompletableDeferred<Unit>()
        try {
            val held = loading(owner, old, heldOpen(gate))
            yield()
            loaded(owner, new)
            val installed = owner.confirmation
            assertEquals("the new read is in effect", ArrangementContext(new.epoch, new.digest!!),
                installed?.acknowledgement?.context)
            assertNull("nothing saved for the new screens", installed?.acknowledgement?.durable)
            assertSame("the new lease can write", new, owner.leases.writable()?.first)
            released(gate, held)
            assertSame("the old read changes nothing", installed, owner.confirmation)
            assertSame("only the new lease can write", new, owner.leases.writable()?.first)
            assertTrue("the new lease is current", owner.leases.isCurrent(new))
            assertFalse("not unreadable", owner.unreadable)
        } finally { gate.complete(Unit) }
    }

    // 02
    @Test fun anOldReadOfTheSameScreensUnderAnEarlierEpochChangesNothing() = runBlocking<Unit> {
        val d = digest("02")
        seedBase(d)
        val old = lease(d)
        val new = lease(d)
        val owner = owner()
        val gate = CompletableDeferred<Unit>()
        try {
            val held = loading(owner, old, heldOpen(gate))
            yield()
            loaded(owner, new)
            val installed = owner.confirmation
            assertEquals("the new epoch is in effect", ArrangementContext(new.epoch, d),
                installed?.acknowledgement?.context)
            assertEquals("the saved layout", Settled(base, null), installed?.preview)
            released(gate, held)
            assertSame("the old read changes nothing", installed, owner.confirmation)
            assertSame("only the new lease can write", new, owner.leases.writable()?.first)
        } finally { gate.complete(Unit) }
    }

    // 03
    @Test fun anOldFailingReadCannotMakeTheNewOwnerUnreadable() = runBlocking<Unit> {
        val d = digest("03")
        seedBase(d)
        val old = lease(d)
        val new = lease(d)
        val owner = owner()
        val gate = CompletableDeferred<Unit>()
        try {
            val held = loading(owner, old, heldFailingOpen(gate))
            yield()
            loaded(owner, new)
            val installed = owner.confirmation
            assertFalse("prerequisite: the new read succeeded", owner.unreadable)
            released(gate, held)
            assertFalse("the old failure does not make the new owner unreadable", owner.unreadable)
            assertSame("the new composition stays", installed, owner.confirmation)
            assertSame("the new lease can still write", new, owner.leases.writable()?.first)
        } finally { gate.complete(Unit) }
    }

    // 04
    @Test fun aReadForARevokedOwnerResurrectsNothing() = runBlocking<Unit> {
        val old = lease(digest("04"))
        seedBase(old.digest!!)
        val owner = owner()
        val gate = CompletableDeferred<Unit>()
        try {
            val held = loading(owner, old, heldOpen(gate))
            yield()
            owner.leases.revoke()
            released(gate, held)
            assertNull("no composition comes back", owner.confirmation)
            assertNull("no store comes back", owner.leases.writable())
            assertFalse("the revoked lease is not current", owner.leases.isCurrent(old))
            assertEquals("no status", RememberStatus.None, owner.status)
        } finally { gate.complete(Unit) }
    }

    // 05
    @Test fun aLeaseWithNoScreensHasNoStoreAndAnOldReadCannotInstall() = runBlocking<Unit> {
        val old = lease(digest("05"))
        seedBase(old.digest!!)
        val none = lease(null)
        val owner = owner()
        val gate = CompletableDeferred<Unit>()
        try {
            val held = loading(owner, old, heldOpen(gate))
            yield()
            loaded(owner, none)
            assertNull("nothing is in effect without screens", owner.confirmation)
            assertNull("nothing can be written without screens", owner.leases.writable())
            released(gate, held)
            assertNull("the old read installs nothing", owner.confirmation)
            assertNull("still nothing can be written", owner.leases.writable())
            assertTrue("the screenless lease is current", owner.leases.isCurrent(none))
        } finally { gate.complete(Unit) }
    }

    // 06
    @Test fun aFailedReadIsNotAbsenceAndANewReadConfirmsNothing() = runBlocking<Unit> {
        val d = digest("06")
        seedBase(d)
        val owner = owner()
        loaded(owner, lease(d), failingOpen)
        assertTrue("unreadable", owner.unreadable)
        assertNull("nothing is in effect", owner.confirmation)
        assertTrue("a preview can still be shown", owner.propose(chosen))
        assertEquals("a timely Keep only explains", KeepResult.Noted, owner.keep())
        assertEquals("why", KeepNote.SavedUnreadable, owner.note)
        val start = now.get()
        loaded(owner, lease(d))
        val read = owner.confirmation
        assertFalse("readable now", owner.unreadable)
        assertEquals("the saved layout, read for real", base,
            read?.acknowledgement?.durable?.let { ArrangementCodec.decode(it.encoded) })
        assertEquals("its revision", 1L, read?.acknowledgement?.durable?.revision)
        assertEquals("the preview continues with its own deadline, from the real saved layout",
            Previewing(chosen, Settled(base, null), start + 15_000, 0), owner.preview)
        assertEquals("nothing was confirmed", 0, confirms.get())
        assertEquals("no status", RememberStatus.None, owner.status)
        assertEquals("the saved row is unchanged", 1L, stored(d)?.revision)
    }

    // 19
    @Test fun aHeldCheckAgainReadCannotOverrideANewerMatchingRead() = runBlocking<Unit> {
        val d = digest("19")
        val owner = owner { request ->
            val committed = DisplayArrangements.open(context).confirm(request.context.configurationDigest,
                request.encoded, request.previousEncoded, request.expectedRevision, request.operationId)
            assertTrue("fixture: the exact request is committed", committed is DisplayArrangementResult.Recorded)
            throw CancellationException("fixture: the reply is lost")
        }
        loaded(owner, lease(d))
        assertTrue("previewing", owner.propose(chosen))
        assertEquals("a timely Keep asks the store", KeepResult.Remembering, owner.keep())
        withTimeout(10_000) { while (owner.status == RememberStatus.Remembering) delay(10) }
        assertEquals("unconfirmed", RememberStatus.Unconfirmed, owner.status)
        owner.recheck()
        val gate = CompletableDeferred<Unit>()
        try {
            val held = loading(owner, lease(d), heldOpen(gate))
            yield()
            loaded(owner, lease(d))
            val checked = owner.confirmation
            assertEquals("remembered only on the newer, real, matching read", RememberStatus.Remembered, owner.status)
            assertEquals("the waiting choice", chosen, checked?.withdrawn)
            released(gate, held)
            assertSame("the held read changes nothing", checked, owner.confirmation)
            assertEquals("still remembered", RememberStatus.Remembered, owner.status)
            assertEquals("one confirm, no retry", 1, confirms.get())
            assertEquals("the committed row", 1L, stored(d)?.revision)
        } finally { gate.complete(Unit) }
    }
}
