/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LibraryTitleEvidenceTest {
    @Test fun onlyTheTitleCheckLeavesTheOwnerThread() = runBlocking {
        val owner = Thread.currentThread()
        var checks = 0
        val evidence = libraryTitleEvidence({
            assertSame(owner, Thread.currentThread())
            checks++
            true
        }) {
            assertNotSame(owner, Thread.currentThread())
            false
        }
        assertEquals(2, checks)
        assertEquals(TitleEvidence.NOT_A_TITLE, evidence)
    }

    @Test fun replacingTheReadBeforeTheOwnerResumesDiscardsANegativeAnswer() = runBlocking {
        val original = Any()
        var live = original
        val release = CountDownLatch(1)
        val owner = Thread.currentThread()
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            libraryTitleEvidence({ live === original }) {
                assertNotSame(owner, Thread.currentThread())
                assertTrue(release.await(5, TimeUnit.SECONDS))
                false
            }
        }
        live = Any()
        release.countDown()
        assertEquals(TitleEvidence.MAYBE_A_TITLE, pending.await())
    }

    @Test fun unavailableOrMatchingTitlesProtectTheGameAndCancellationPropagates() = runBlocking {
        val blocked = TitleEvidence.MAYBE_A_TITLE
        assertEquals(blocked, libraryTitleEvidence({ false }) { throw AssertionError("Stale read") })
        assertEquals(blocked, libraryTitleEvidence({ true }) { true })
        assertEquals(blocked, libraryTitleEvidence({ true }) { error("Unavailable") })
        try {
            libraryTitleEvidence({ true }) { throw CancellationException() }
            fail("Cancelled evidence must not return an answer")
        } catch (_: CancellationException) {
            // The occurrence owner handles cancellation.
        }
    }
}
