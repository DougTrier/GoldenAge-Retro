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
class ImageNamespaceCleanupOwner1028Test {
    private lateinit var fixture: ImageNamespaceCleanupScene1028
    private val service get() = ImageService1014(fixture.context, fixture.store)
    private val input get() = ImageInput1006("NamespaceOwner1028", "", "", fixture.scene.look,
        LookScope955(setOf("backdrop.BOTH")))
    @Before fun ownOwner1028() { fixture = ImageNamespaceCleanupScene1028() }
    @After fun releaseOwner1028() { if (::fixture.isInitialized) fixture.close() }

    private fun reviewed1028(): ImageOwnerSnapshot1013 {
        val before = service.inspect()
        val entry = checkNotNull(before.archiveDetails).entries.single()
        return service.inspectWork1022(ImageWork1013(ImageTicket1013(input, true),
            ImageOperation1013.BrowseNestedHistory, snapshot = before, archive = entry))
    }

    @Test fun copiedEntryOrSlotAndUnrelatedOperationsCannotClean1028() {
        val snapshot = reviewed1028()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = checkNotNull(entry.nestedHistory1027).entries.single().slots.first()
        val work = ImageWork1013(ImageTicket1013(input), ImageOperation1013.ReclaimNamespace,
            snapshot = snapshot, archive = entry, namespaceSlot1026 = slot)
        assertTrue(snapshot.permits(ImageOperation1013.ReclaimNamespace))
        assertEquals(ImageFailed1008, service.run(work.copy(archive = entry.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(namespaceSlot1026 = slot.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(operation = ImageOperation1013.ReviewNamespace)))
        assertEquals(ImageFailed1008, service.run(work.copy(namespaceSlot1026 = null)))
        assertEquals(ImageJournalMissing1007, fixture.journal.read())
    }

    @Test fun acceptedCleanupSurvivesCloseAndStaleCallbacksCannotAcknowledge1028() {
        val snapshot = reviewed1028()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = checkNotNull(entry.nestedHistory1027).entries.single().slots.first()
        val public = fixture.store.bytes.mapValues { it.value.toList() }
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val ticket = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(ticket, snapshot))
            val stale = owner.view as ImageStatus1013
            owner.dismiss()
            val next = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(next, snapshot))
            assertNull(owner.operate(stale, ImageOperation1013.ReclaimNamespace, entry, slot))
            val current = owner.view as ImageStatus1013
            work = checkNotNull(owner.operate(current, ImageOperation1013.ReclaimNamespace, entry, slot))
            assertNull(owner.operate(current, ImageOperation1013.ReclaimNamespace, entry, slot))
            assertFalse(ImageHistoryWindowOps1022.readOnly(work))
            owner.close()
        }
        assertEquals(ImageReclaimed1010, service.run(work))
        val observed = service.inspectWork1022(work)
        assertEquals(ImageJournalMissing1007, observed.read)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertFalse(owner.finished(work, ImageReclaimed1010, observed))
            assertEquals(ImageClosed1013, owner.view)
        }
        assertEquals(public, fixture.store.bytes.mapValues { it.value.toList() })
    }

    @Test fun opaqueFailedFencedAndCurrentStatusNeverAdmitCleanup1028() {
        val snapshot = reviewed1028()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = checkNotNull(entry.nestedHistory1027).entries.single().slots.first()
        val blocked = listOf(snapshot.copy(read = ImageJournalBlocked1007), snapshot.copy(discardFence = true),
            snapshot.copy(read = ImageJournalLoaded1007(fixture.record)),
            snapshot.copy(recovery = checkNotNull(snapshot.recovery).copy(fenced = true)))
        for (state in blocked) {
            assertFalse(state.permits(ImageOperation1013.ReclaimNamespace))
            assertFalse(ImageNamespaceCleanupChecks1028.admits(state, entry, slot))
        }
        assertFalse(service.inspect().permits(ImageOperation1013.ReclaimNamespace))
        val failedReview = checkNotNull(entry.nestedHistory1027).copy(failed = true)
        val failedEntry = entry.copy(nestedHistory1027 = failedReview)
        val failedDetails = checkNotNull(snapshot.archiveDetails).copy(entries = listOf(failedEntry))
        val failed = snapshot.copy(archiveDetails = failedDetails)
        assertFalse(failed.permits(ImageOperation1013.ReclaimNamespace))
        assertFalse(ImageNamespaceCleanupChecks1028.admits(failed, failedEntry, slot))
    }
}
