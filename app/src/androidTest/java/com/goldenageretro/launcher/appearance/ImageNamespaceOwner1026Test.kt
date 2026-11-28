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
class ImageNamespaceOwner1026Test {
    private lateinit var fixture: ImageNamespaceScene1026
    private val service get() = ImageService1014(fixture.context, fixture.store)
    private val input get() = ImageInput1006("NamespaceOwner1026", "", "", fixture.scene.look,
        LookScope955(setOf("backdrop.BOTH")))
    @Before fun ownOwner1026() { fixture = ImageNamespaceScene1026() }
    @After fun releaseOwner1026() { if (::fixture.isInitialized) fixture.close() }

    private fun reviewed1026(): ImageOwnerSnapshot1013 {
        val before = service.inspect()
        val entry = checkNotNull(before.archiveDetails).entries.single()
        return service.inspectWork1022(ImageWork1013(ImageTicket1013(input, true),
            ImageOperation1013.ReviewNamespace, snapshot = before, archive = entry))
    }

    @Test fun copiedEntryOrSlotAndUnrelatedOperationsCannotRestore1026() {
        val snapshot = reviewed1026()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = checkNotNull(entry.namespaceReview1025).slots.first()
        val work = ImageWork1013(ImageTicket1013(input), ImageOperation1013.RestoreNamespace,
            snapshot = snapshot, archive = entry, namespaceSlot1026 = slot)
        assertTrue(snapshot.permits(ImageOperation1013.RestoreNamespace))
        assertEquals(ImageFailed1008, service.run(work.copy(archive = entry.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(namespaceSlot1026 = slot.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(operation = ImageOperation1013.ReviewNamespace)))
        assertEquals(ImageFailed1008, service.run(work.copy(namespaceSlot1026 = null)))
        assertEquals(ImageJournalMissing1007, fixture.journal.read())
    }

    @Test fun acceptedDurableRestoreSurvivesCloseAndStaleCallbacksCannotAcknowledge1026() {
        val snapshot = reviewed1026()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = checkNotNull(entry.namespaceReview1025).slots.first()
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val ticket = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(ticket, snapshot))
            val stale = owner.view as ImageStatus1013
            owner.dismiss()
            val next = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(next, snapshot))
            assertNull(owner.operate(stale, ImageOperation1013.RestoreNamespace, entry, slot))
            val current = owner.view as ImageStatus1013
            work = checkNotNull(owner.operate(current, ImageOperation1013.RestoreNamespace, entry, slot))
            assertNull(owner.operate(current, ImageOperation1013.RestoreNamespace, entry, slot))
            assertFalse(ImageHistoryWindowOps1022.readOnly(work))
            owner.close()
        }
        assertEquals(ImageNamespaceRestored1026, service.run(work))
        val observed = service.inspectWork1022(work)
        assertTrue(observed.read is ImageJournalLoaded1007)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertFalse(owner.finished(work, ImageNamespaceRestored1026, observed))
            assertEquals(ImageClosed1013, owner.view)
        }
        assertTrue(fixture.store.published.isEmpty())
    }

    @Test fun opaqueFailedFencedAndCurrentStatusNeverAdmitAnotherRestore1026() {
        val snapshot = reviewed1026()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = checkNotNull(entry.namespaceReview1025).slots.first()
        val blocked = listOf(snapshot.copy(read = ImageJournalBlocked1007), snapshot.copy(discardFence = true),
            snapshot.copy(read = ImageJournalLoaded1007(fixture.record)),
            snapshot.copy(recovery = checkNotNull(snapshot.recovery).copy(fenced = true)))
        for (state in blocked) {
            assertFalse(state.permits(ImageOperation1013.RestoreNamespace))
            assertFalse(ImageNamespaceRestoreChecks1026.admits(state, entry, slot))
        }
        assertFalse(service.inspect().permits(ImageOperation1013.RestoreNamespace))
        val failedReview = checkNotNull(entry.namespaceReview1025).copy(failed = true)
        val failedEntry = entry.copy(namespaceReview1025 = failedReview)
        val failedDetails = checkNotNull(snapshot.archiveDetails).copy(entries = listOf(failedEntry))
        val failed = snapshot.copy(archiveDetails = failedDetails)
        assertFalse(failed.permits(ImageOperation1013.RestoreNamespace))
        assertFalse(ImageNamespaceRestoreChecks1026.admits(failed, failedEntry, slot))
    }
}
