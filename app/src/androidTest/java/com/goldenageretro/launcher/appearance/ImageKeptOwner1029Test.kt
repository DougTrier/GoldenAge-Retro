/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageKeptOwner1029Test {
    private lateinit var scene: ImageKeptScene1029
    private val service get() = ImageService1014(scene.context, scene.fixture.store)
    private val input get() = ImageInput1006("KeptOwner1029", "", "", scene.fixture.scene.look,
        LookScope955(setOf("backdrop.BOTH")))
    @Before fun ownKeptOwner1029() { scene = ImageKeptScene1029() }
    @After fun releaseKeptOwner1029() { if (::scene.isInitialized) scene.close() }

    private fun reviewed(): ImageOwnerSnapshot1013 {
        val initial = service.inspect()
        val entry = checkNotNull(initial.archiveDetails).entries.single { it.kept1029 != null }
        val work = ImageWork1013(ImageTicket1013(input, true), ImageOperation1013.BrowseKept,
            snapshot = initial, archive = entry, keptLocation1029 = entry.kept1029)
        assertTrue(ImageHistoryWindowOps1022.readOnly(work))
        assertEquals(ImageInspected1015, service.run(work))
        assertEquals(ImageFailed1008, service.run(work.copy(archive = entry.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(keptLocation1029 = entry.kept1029?.copy())))
        return service.inspectWork1022(work)
    }

    private fun discard(snapshot: ImageOwnerSnapshot1013): ImageWork1013 {
        val review = checkNotNull(snapshot.keptReview1029)
        return ImageWork1013(ImageTicket1013(input, true), ImageOperation1013.DiscardKept, snapshot = snapshot,
            keptLocation1029 = review.location, keptChoice1029 = checkNotNull(review.entries.single().choice))
    }

    @Test fun copiedObservationsAndUnrelatedOperationsNeverAuthorizePrivateRemoval1029() {
        val snapshot = reviewed()
        val work = discard(snapshot)
        val before = scene.files()
        assertTrue(snapshot.permits(ImageOperation1013.DiscardKept))
        assertEquals(ImageFailed1008, service.run(work.copy(keptChoice1029 = work.keptChoice1029?.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(keptLocation1029 = work.keptLocation1029?.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(operation = ImageOperation1013.Continue)))
        assertEquals(ImageFailed1008, service.run(work.copy(keptChoice1029 = null)))
        assertEquals(before, scene.files())
    }

    @Test fun acceptedDiscardDrainsAfterCloseButOldCallbacksCannotAcknowledge1029() {
        val snapshot = reviewed()
        val review = checkNotNull(snapshot.keptReview1029)
        val choice = checkNotNull(review.entries.single().choice)
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val ticket = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(ticket, snapshot))
            val old = owner.view as ImageStatus1013
            owner.dismiss()
            val next = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(next, snapshot))
            assertNull(owner.operate(old, ImageOperation1013.DiscardKept,
                keptLocation1029 = review.location, keptChoice1029 = choice))
            work = checkNotNull(owner.operate(owner.view as ImageStatus1013, ImageOperation1013.DiscardKept,
                keptLocation1029 = review.location, keptChoice1029 = choice))
            assertFalse(ImageHistoryWindowOps1022.readOnly(work))
            owner.close()
        }
        assertEquals(ImageKeptRemoved1029, service.run(work))
        val observed = service.inspectWork1022(work)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertFalse(owner.finished(work, ImageKeptRemoved1029, observed))
            assertEquals(ImageClosed1013, owner.view)
        }
        assertFalse(scene.kept.exists())
    }

    @Test fun blockedFailedAndFencedSnapshotsRefuseDiscardAndFailedReviewCanOnlyRefresh1029() {
        val snapshot = reviewed()
        val failed = checkNotNull(snapshot.keptReview1029).copy(failed = true)
        for (state in listOf(snapshot.copy(read = ImageJournalBlocked1007), snapshot.copy(discardFence = true),
            snapshot.copy(recovery = checkNotNull(snapshot.recovery).copy(fenced = true)),
            snapshot.copy(keptReview1029 = failed))) {
            assertFalse(state.permits(ImageOperation1013.DiscardKept))
            assertEquals(ImageFailed1008, service.run(discard(state)))
        }
        assertTrue(snapshot.copy(keptReview1029 = failed).permits(ImageOperation1013.RefreshKept))
        assertTrue(scene.kept.exists())
    }
}
