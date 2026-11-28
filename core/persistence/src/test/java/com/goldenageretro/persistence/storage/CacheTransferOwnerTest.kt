/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.OwnerStreams.Companion.abc
import com.goldenageretro.persistence.storage.OwnerStreams.Companion.oneMember
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Admission, retained observation, reuse and late returns on the caller's thread (baseline 235). In-memory streams
 * only: no file, NAS, Android or durability is involved, and Staged is observed staging, never publication or launch.
 */
class CacheTransferOwnerTest {
    @Test fun aWholeSetIsStagedAndItsObservationRetainedImmutably() {
        val owner = CacheTransferOwner()
        val streams = OwnerStreams.twoStreams()
        val outcome = outcomeOf { owner.transfer(OwnerStreams.twoMembers(), streams) }
        val staged = stagedOf(outcome)
        assertNotNull("prerequisite: the whole set is staged ($outcome)", staged)
        assertSame("the success is retained", staged, owner.retained())
        val members = requireNotNull(staged).members
        assertTrue("the retained members cannot be changed",
            runCatching { (members as MutableList<CacheTransferStagedMember>).clear() }.isFailure)
        assertEquals("each underlying stream closes exactly once", listOf(1, 1, 1, 1), streams.closeCounts())
    }

    @Test fun aBusyCallOpensNothingAndLeavesTheAdmittedAttempt() {
        val owner = CacheTransferOwner()
        val other = abc()
        var nested: Any? = null
        val streams = abc()
        streams.onWrite = { if (nested == null) nested = outcomeOf { owner.transfer(oneMember(), other) } }
        val outcome = outcomeOf { owner.transfer(oneMember(), streams) }
        assertNotNull("prerequisite: a second call arrived during the first", nested)
        assertSame("a Busy call is refused", CacheTransferOwnerResult.Busy, nested)
        assertEquals("a Busy call opens nothing", 0, other.opens())
        assertNotNull("a Busy call neither cancels nor clears the admitted attempt ($outcome)", stagedOf(outcome))
    }

    @Test fun aClosedOwnerRefusesPermanentlyAndOpensNothing() {
        val owner = CacheTransferOwner()
        owner.close()
        owner.close()
        val streams = abc()
        assertEquals("prerequisite: nothing has been opened", 0, streams.opens())
        assertSame("a closed owner refuses before any stream", CacheTransferOwnerResult.Closed,
            outcomeOf { owner.transfer(oneMember(), streams) })
        assertEquals("a Closed call opens nothing", 0, streams.opens())
        owner.cancel()
        assertSame("closing is permanent", CacheTransferOwnerResult.Closed,
            outcomeOf { owner.transfer(oneMember(), abc()) })
    }

    @Test fun theOwnerIsReusableAfterSuccessFailureAndCancel() {
        val owner = CacheTransferOwner()
        assertNotNull("prerequisite: a first transfer stages",
            stagedOf(outcomeOf { owner.transfer(oneMember(), abc()) }))
        val mismatch = OwnerStreams(mapOf(TransferFixtures.id(1) to "abd".toByteArray(Charsets.UTF_8)))
        val failed = outcomeOf { owner.transfer(oneMember(), mismatch) }
        assertTrue("the owner is reusable after success ($failed)", failed is CacheTransferRejection)
        assertNull("a failure leaves no retained result", owner.retained())
        val cancelling = abc()
        cancelling.onWrite = { owner.cancel() }
        val cancelled = outcomeOf { owner.transfer(oneMember(), cancelling) }
        assertTrue("the owner is reusable after a failure ($cancelled)", cancelled is CancellationException)
        assertNotNull("the owner is reusable after a cancel",
            stagedOf(outcomeOf { owner.transfer(oneMember(), abc()) }))
        assertNotNull(owner.retained())
    }

    @Test fun cancelClearsTheRetainedObservationButCannotRevokeAReturnedValue() {
        val owner = CacheTransferOwner()
        val staged = stagedOf(outcomeOf { owner.transfer(oneMember(), abc()) })
        assertSame("prerequisite: the success is retained", staged, owner.retained())
        owner.cancel()
        assertNull("cancel clears the retained observation", owner.retained())
        assertEquals("a value already returned is not revoked", TransferFixtures.ABC_SHA,
            requireNotNull(staged).members.single().sha256.hex)
        owner.cancel()
        assertNull(owner.retained())
    }

    @Test fun cancelDuringCopyClosesOutputBeforeInputExactlyOnce() {
        val owner = CacheTransferOwner()
        val streams = abc()
        streams.onWrite = { owner.cancel() }
        val thrown = outcomeOf { owner.transfer(oneMember(), streams) }
        assertTrue("cancel during copy stops the transfer as cancelled ($thrown)", thrown is CancellationException)
        val events = streams.events.toList()
        assertTrue("output closes before input ($events)",
            events.indexOf("close staging m1") in 0 until events.indexOf("close source m1"))
        assertEquals("each underlying stream closes exactly once", listOf(1, 1), streams.closeCounts())
        assertNull("a cancelled transfer retains nothing", owner.retained())
    }

    @Test fun aSourceReturnedAfterCancelIsClosedOnceAndNeverCopied() {
        val owner = CacheTransferOwner()
        val streams = abc()
        streams.beforeSourceReturn = { owner.cancel() }
        val thrown = outcomeOf { owner.transfer(oneMember(), streams) }
        assertEquals("prerequisite: the cancel arrived while the source was opening", 1, streams.sourceOpens.get())
        assertTrue("a late source cancels the transfer ($thrown)", thrown is CancellationException)
        assertEquals("a late source opens no staging", 0, streams.stagingOpens.get())
        assertEquals("the late source is closed exactly once", 1, streams.sources.single().closes.get())
        assertEquals("the late source is never read", 0, streams.sources.single().reads.get())
    }

    @Test fun aStagingReturnedAfterCloseIsClosedOnceAndNeverWritten() {
        val owner = CacheTransferOwner()
        val streams = abc()
        streams.beforeStagingReturn = { owner.close() }
        val thrown = outcomeOf { owner.transfer(oneMember(), streams) }
        assertEquals("prerequisite: the close arrived while the staging was opening", 1, streams.stagingOpens.get())
        assertTrue("a late staging cancels the transfer ($thrown)", thrown is CancellationException)
        assertEquals("the late staging is closed exactly once", 1, streams.outputs.single().closes.get())
        assertEquals("the late staging is never written", 0, streams.outputs.single().written.size())
        assertEquals("its source still closes exactly once", 1, streams.sources.single().closes.get())
        assertSame(CacheTransferOwnerResult.Closed, outcomeOf { owner.transfer(oneMember(), abc()) })
    }

    /**
     * 235 C1: the cancel arrives at the publication checkpoint, i.e. after the unchanged engine returned (its own final
     * cancellation check already passed), so only the owner's publication intent predicate can refuse it.
     */
    @Test fun aCancelAtThePublicationCheckpointIsNeverPublished() {
        val streams = abc()
        var armed = true
        var verified: CacheTransferVerifiedStaging? = null
        var closesAtCheckpoint = emptyList<Int>()
        var retainedAtCheckpoint: CacheTransferVerifiedStaging? = null
        lateinit var owner: CacheTransferOwner
        owner = CacheTransferOwner { staging ->
            if (armed) {
                armed = false
                verified = staging
                closesAtCheckpoint = streams.closeCounts()
                retainedAtCheckpoint = owner.retained()
                owner.cancel()
            }
        }
        val outcome = outcomeOf { owner.transfer(oneMember(), streams) }
        assertEquals("prerequisite: the engine returned the exact verified whole set", TransferFixtures.ABC_SHA,
            verified?.members?.single()?.sha256?.hex)
        assertEquals("prerequisite: every owned stream closed exactly once before the checkpoint", listOf(1, 1),
            closesAtCheckpoint)
        assertNull("prerequisite: nothing was retained before the checkpoint", retainedAtCheckpoint)
        assertTrue("a cancel at the publication checkpoint is never published ($outcome)",
            outcome is CancellationException)
        assertNull("nothing is retained after a checkpoint cancel", owner.retained())
        assertNotNull("admission is reusable after a checkpoint cancel",
            stagedOf(outcomeOf { owner.transfer(oneMember(), abc()) }))
    }
}
