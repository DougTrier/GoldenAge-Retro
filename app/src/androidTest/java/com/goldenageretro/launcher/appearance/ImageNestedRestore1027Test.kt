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
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageNestedRestore1027Test {
    private lateinit var fixture: ImageNestedScene1027
    @Before fun ownRestore1027() { fixture = ImageNestedScene1027() }
    @After fun releaseRestore1027() { if (::fixture.isInitialized) fixture.close() }

    @Test fun nestedReceiptCopiesTheOuterSnapshotAndIntentThenReusesExistingPublicIds1027() {
        fixture.group1027(1)
        val before = fixture.base.files1026()
        val snapshot = fixture.browse1027()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = fixture.history1027(snapshot).entries.single().slots.first()
        val rows = fixture.base.store.rows.toMap()
        val work = ImageWork1013(ImageTicket1013(fixture.input), ImageOperation1013.RestoreNamespace,
            snapshot = snapshot, archive = entry, namespaceSlot1026 = slot)
        assertTrue(ImageNamespaceRestoreChecks1026.admits(snapshot, entry, slot))
        assertEquals(ImageNamespaceRestored1026, fixture.service.run(work))
        val restored = fixture.base.current1026()
        assertFalse(restored.plan.snapshot == fixture.base.record.plan.snapshot)
        assertEquals(fixture.base.record.copy(plan = fixture.base.record.plan.copy(snapshot = restored.plan.snapshot)),
            restored)
        assertEquals(rows, fixture.base.store.rows)
        assertTrue(ImageFrozen1008(fixture.context, restored.plan).hasInsertionIntent(restored.plan.credits))
        val saved = ImagePublisher1008(fixture.context, fixture.base.store)
            .continueConfirmed(restored) as ImageSaved1008
        assertEquals(rows.keys, fixture.base.store.rows.keys)
        assertEquals(rows.keys.last(), saved.record.creditsUri)
        assertEquals(before, fixture.base.files1026())
    }

    @Test fun changedChildRecordAndCopiedNestedSelectionsCannotCreateCurrentWork1027() {
        val group = fixture.group1027(1)
        val snapshot = fixture.browse1027()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = fixture.history1027(snapshot).entries.single().slots.first()
        val work = ImageWork1013(ImageTicket1013(fixture.input), ImageOperation1013.RestoreNamespace,
            snapshot = snapshot, archive = entry, namespaceSlot1026 = slot)
        assertEquals(ImageFailed1008, fixture.service.run(work.copy(namespaceSlot1026 = slot.copy())))
        assertEquals(ImageFailed1008, fixture.service.run(work.copy(archive = entry.copy())))
        File(group, "active.json").writeBytes(ImageJournalCodec1007.encode(
            fixture.base.candidates.getValue("active.json.new")))
        val before = fixture.base.files1026()
        assertEquals(ImageFailed1008, fixture.service.run(work))
        assertEquals(ImageJournalMissing1007, fixture.base.journal.read())
        assertEquals(before, fixture.base.files1026())
    }

    @Test fun discardedHistoryIsReadableButNeverBecomesResumeAuthority1027() {
        fixture.group1027(1, discarded = true)
        val before = fixture.base.files1026()
        val snapshot = fixture.browse1027()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val slot = fixture.history1027(snapshot).entries.single().slots.single()
        assertEquals(fixture.base.record, slot.record)
        assertFalse(ImageNamespaceRestoreChecks1026.admits(snapshot, entry, slot))
        val work = ImageWork1013(ImageTicket1013(fixture.input), ImageOperation1013.RestoreNamespace,
            snapshot = snapshot, archive = entry, namespaceSlot1026 = slot)
        assertEquals(ImageFailed1008, fixture.service.run(work))
        assertEquals(ImageFailed1008, ImageNamespaceRestore1026(fixture.context)
            .restore(fixture.namespace.name, slot.slot, fixture.base.record))
        assertEquals(before, fixture.base.files1026())
        assertEquals(ImageJournalMissing1007, fixture.base.journal.read())
    }
}
