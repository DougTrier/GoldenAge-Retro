/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryChangeStamp
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Synthetic stamp and lease tests supplement real native source-withdrawal cases; no database or pixel substitute. */
class ThemeWallProofTest {
    private val base = LibraryChangeStamp("synthetic-generation", "synthetic-head", 1, 0, 0, 0)
    private val ready = LaunchSource.Ready("synthetic-tree", "synthetic-document", null, null)

    @Before fun isolatedPackage() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName ==
            "com.goldenageretro.launcher.themeproof")
    }

    @Test fun sourceAdmissionIsBoundedAndPerFrameProofDoesNotReadTheGameListAgain() = runBlocking {
        val reads = mutableListOf<String>()
        var stamps = 0
        val proof = checkNotNull(wallThemeProof(listOf("one", "two"), { reads += it; ready }) {
            stamps++; LibraryChangeRead.Current(base)
        })
        assertEquals(listOf("one", "two"), reads)
        assertEquals(2, stamps)
        assertTrue(proof())
        assertEquals(3, stamps)
        assertEquals(listOf("one", "two"), reads)
        val legacy = ThemeViewPrivacy()
        val producer = legacy.producer()
        producer.publish(true)
        assertTrue("Existing Boolean privacy needs no new store authority", legacy.verify(legacy.revision))
        producer.close()
        assertFalse(legacy.verify(legacy.revision))
    }

    @Test fun changingOrUnavailableAdmissionStampsNeverPublishAProof() = runBlocking {
        var count = 0
        assertNull(wallThemeProof(listOf("one"), { ready }) {
            LibraryChangeRead.Current(if (count++ == 0) base else base.copy(roots = 1))
        })
        assertNull(wallThemeProof(listOf("one"), { error("Unavailable stamp cannot read games") }) {
            LibraryChangeRead.Unavailable
        })
        assertNull(wallThemeProof(listOf("one"), { LaunchSource.NotInLibrary }) {
            LibraryChangeRead.Current(base)
        })
    }

    @Test fun proofFencesCommittedChangesWithoutInventingAChangeFromStagingOrOrdinaryWrites() = runBlocking {
        var current = base
        val proof = checkNotNull(wallThemeProof(listOf("one"), { ready }) { LibraryChangeRead.Current(current) })
        current = base.copy(membership = 1, storeRevision = 99, browseClock = 10)
        assertTrue("Staging alone is not a published source change", proof())
        for (changed in listOf(base.copy(generation = "new"), base.copy(browseId = "new"),
            base.copy(browseHeadRevision = 2), base.copy(roots = 1), base.copy(gameState = 1),
            base.copy(folderChoices = 1), base.copy(aliasClock = 1))) {
            current = changed
            assertFalse("Changed committed stamp must retire its proof: $changed", proof())
        }
    }

    @Test fun aLateProofCannotApproveANewerLeaseOrBeRevivedByItsOldProducer() = runBlocking {
        val privacy = ThemeViewPrivacy()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Boolean>()
        val old = privacy.producer()
        old.publishVerified { entered.complete(Unit); release.await() }
        val epoch = privacy.revision
        val checking = async { privacy.verify(epoch) }
        entered.await()
        val current = privacy.producer()
        current.publishVerified { true }
        release.complete(true)
        assertFalse(checking.await())
        old.close()
        old.publishVerified { true }
        assertTrue(privacy.verify(privacy.revision))
        assertFalse(privacy.verify(epoch))
        current.close()
    }

    @Test fun proofFailuresDenyOutputAndCancellationRemainsCancellation() = runBlocking {
        assertNull(wallThemeProof(listOf("one"), { ready }) { throw IOException("synthetic") })
        val privacy = ThemeViewPrivacy()
        val producer = privacy.producer()
        producer.publishVerified { throw IOException("synthetic") }
        assertFalse(privacy.verify(privacy.revision))
        producer.publishVerified { throw CancellationException("synthetic") }
        var cancelled = false
        try { privacy.verify(privacy.revision) } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
        producer.close()
    }

    @Test fun stoppingTheEditorCancelsObservationWithoutWaitingForCompositionDisposal() = runBlocking {
        val active = MutableStateFlow(true)
        val privacy = ThemeViewPrivacy()
        val producer = privacy.producer()
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        var starts = 0
        val observing = launch {
            observeWallProofWhileActive(active, producer) {
                starts++
                producer.publish(true)
                entered.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        try {
            withTimeout(2_000) {
                entered.await()
                val epoch = privacy.revision
                assertTrue(privacy.permits(epoch))
                active.value = false
                stopped.await()
                while (privacy.permits(epoch)) yield()
                assertFalse(privacy.permits(epoch))
                assertFalse("A stopped editor cannot start another observer", privacy.permits(privacy.revision))
                assertEquals("Stop must not restart observation", 1, starts)
            }
        } finally { observing.cancelAndJoin(); producer.close() }
    }
}
