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
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Throwing closes, Error and primary/suppressed evidence (baseline 235; research: the Java Closeable contract and
 * CWE-459). Identity, never type, proves a throwable was kept; no failure or Error ever becomes a staged result.
 */
class CacheTransferOwnerFailureTest {
    /** A transfer cancelled from inside its own write; the cancel's own outcome is kept, not thrown. */
    private class CancelInWrite(streams: OwnerStreams) {
        val owner = CacheTransferOwner()
        var cancelThrown: Throwable? = null
        val thrown: Any

        init {
            streams.onWrite = {
                if (cancelThrown == null) cancelThrown = runCatching { owner.cancel() }.exceptionOrNull()
            }
            thrown = outcomeOf { owner.transfer(oneMember(), streams) }
        }
    }

    private fun suppressed(thrown: Any): List<Throwable> = (thrown as? Throwable)?.suppressed?.toList().orEmpty()

    @Test fun aThrowingOutputCloseOnCancelIsSuppressedOntoThePrimary() {
        val failure = IOException("output close")
        val streams = abc()
        streams.outputCloseFailure = failure
        val run = CancelInWrite(streams)
        assertTrue("prerequisite: the transfer is cancelled (${run.thrown})", run.thrown is CancellationException)
        assertNull("cancel itself reports nothing while the attempt can", run.cancelThrown)
        assertTrue("the cancel-path close failure is suppressed onto the primary",
            suppressed(run.thrown).count { it === failure } == 1)
        assertEquals("the input is still closed after the output close threw", 1, streams.sources.single().closes.get())
    }

    @Test fun bothThrowingClosesAreAttemptedAndSuppressedInOrder() {
        val output = IOException("output close")
        val input = IOException("input close")
        val streams = abc()
        streams.outputCloseFailure = output
        streams.sourceCloseFailure = input
        val run = CancelInWrite(streams)
        assertTrue("prerequisite: the transfer is cancelled (${run.thrown})", run.thrown is CancellationException)
        assertEquals("every owner is attempted even when another close throws", listOf(1, 1), streams.closeCounts())
        assertEquals("both cleanup failures are suppressed, output first", listOf(output, input),
            suppressed(run.thrown).filter { it === output || it === input })
    }

    @Test fun oneFailureThrownByBothClosesIsSuppressedOnce() {
        val shared = IOException("shared close failure")
        val streams = abc()
        streams.outputCloseFailure = shared
        streams.sourceCloseFailure = shared
        val run = CancelInWrite(streams)
        assertTrue("prerequisite: the transfer is cancelled (${run.thrown})", run.thrown is CancellationException)
        assertEquals("prerequisite: both closes ran", listOf(1, 1), streams.closeCounts())
        assertEquals("a cleanup failure is suppressed once", 1, suppressed(run.thrown).count { it === shared })
    }

    @Test fun anErrorFromAStreamKeepsItsIdentityAndRetiresAdmission() {
        val error = OwnerInjectedError()
        val owner = CacheTransferOwner()
        val streams = abc()
        streams.readFailure = error
        assertSame("an Error keeps its identity", error, outcomeOf { owner.transfer(oneMember(), streams) })
        assertNull("an Error retains nothing", owner.retained())
        assertEquals("both streams still close exactly once", listOf(1, 1), streams.closeCounts())
        assertNotNull("admission is retired after an Error", stagedOf(outcomeOf { owner.transfer(oneMember(), abc()) }))
    }

    @Test fun anErrorFromACleanupCloseIsKeptAndNeverSuccess() {
        val error = OwnerInjectedError()
        val streams = abc()
        streams.outputCloseFailure = error
        val run = CancelInWrite(streams)
        assertTrue("prerequisite: the transfer is cancelled (${run.thrown})", run.thrown is CancellationException)
        assertTrue("an Error from a cleanup close is kept on the primary", suppressed(run.thrown).any { it === error })
        assertNull(run.owner.retained())
    }

    @Test fun anEngineCloseFailureIsThePrimaryAndNeverSuppressedOntoItself() {
        val failure = IOException("engine-path output close")
        val owner = CacheTransferOwner()
        val streams = abc()
        streams.outputCloseFailure = failure
        val thrown = outcomeOf { owner.transfer(oneMember(), streams) }
        assertSame("an engine close failure is the primary", failure, thrown)
        assertTrue("it is never suppressed onto itself", failure.suppressed.isEmpty())
        assertNull("a failed close retains nothing", owner.retained())
        assertEquals("the source still closes exactly once", 1, streams.sources.single().closes.get())
    }

    @Test fun theEnginesSuppressedCloseFailureIsNotDuplicated() {
        val primary = IOException("write")
        val close = IOException("output close")
        val owner = CacheTransferOwner()
        val streams = abc()
        streams.writeFailure = primary
        streams.outputCloseFailure = close
        assertSame("prerequisite: the write failure is the primary", primary,
            outcomeOf { owner.transfer(oneMember(), streams) })
        assertEquals("the engine's suppressed close failure is not duplicated", listOf<Throwable>(close),
            primary.suppressed.toList())
    }

    @Test fun aPrimaryThatIsAlsoACleanupFailureIsNeverSelfSuppressed() {
        val shared = IOException("source close and write")
        val streams = abc()
        streams.sourceCloseFailure = shared
        streams.writeFailure = shared
        val run = CancelInWrite(streams)
        assertNull("prerequisite: cancel delivered its failure to the attempt", run.cancelThrown)
        assertSame("the primary keeps its identity without self-suppression", shared, run.thrown)
        assertTrue(shared.suppressed.isEmpty())
    }

    /** 235 C1: an Error at the publication checkpoint unwinds through the owner's finally retirement unchanged. */
    @Test fun aCheckpointErrorKeepsItsIdentityAndRetiresAdmission() {
        val error = OwnerInjectedError()
        val streams = abc()
        var armed = true
        var verified: CacheTransferVerifiedStaging? = null
        var closesAtCheckpoint = emptyList<Int>()
        val owner = CacheTransferOwner { staging ->
            if (armed) {
                armed = false
                verified = staging
                closesAtCheckpoint = streams.closeCounts()
                throw error
            }
        }
        val thrown = outcomeOf { owner.transfer(oneMember(), streams) }
        assertNotNull("prerequisite: the engine verified the whole set before the checkpoint", verified)
        assertEquals("prerequisite: the owners closed cleanly before the checkpoint", listOf(1, 1), closesAtCheckpoint)
        assertSame("a checkpoint Error keeps its identity", error, thrown)
        assertTrue("a checkpoint Error carries no cleanup noise", error.suppressed.isEmpty())
        assertNull("a checkpoint Error retains nothing", owner.retained())
        assertEquals("the owners still closed exactly once", listOf(1, 1), streams.closeCounts())
        assertNotNull("the next attempt is admitted after a checkpoint Error",
            stagedOf(outcomeOf { owner.transfer(oneMember(), abc()) }))
    }

    /**
     * 235 C2, DIRECT scope, NON-QUALIFYING: documents why the self-suppression guard is masked. Kotlin source resolves
     * `addSuppressed` to the stdlib extension (@HidesMembers) that ignores `this === exception`, so no Kotlin-source
     * omission of `other !== target` is observable. The owner-path test above keeps its own assertions.
     */
    @Test fun kotlinAddSuppressedIgnoresSelfSoTheSelfGuardIsMasked() {
        val failure = IOException("self")
        failure.addSuppressed(failure)
        assertTrue("premise: Kotlin's addSuppressed itself ignores self-suppression", failure.suppressed.isEmpty())
        suppressDistinct(failure, listOf(failure))
        assertTrue("direct helper: no self-suppression", failure.suppressed.isEmpty())
    }

    /** 235 C2, DIRECT-HELPER scope: the duplicate guard, independent of the owner path's two-close premise. */
    @Test fun suppressDistinctAddsEachDistinctFailureOnceInOrder() {
        val target = IOException("primary")
        val carried = IOException("carried")
        val first = IOException("first")
        val second = IOException("second")
        target.addSuppressed(carried)
        assertEquals("prerequisite: the target carries one failure", listOf<Throwable>(carried),
            target.suppressed.toList())
        suppressDistinct(target, listOf(first, first, carried, second, target, second))
        assertEquals("direct helper: each distinct failure is suppressed once, in order",
            listOf<Throwable>(carried, first, second), target.suppressed.toList())
    }
}
