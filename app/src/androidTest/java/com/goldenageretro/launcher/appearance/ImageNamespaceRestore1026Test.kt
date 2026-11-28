/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageNamespaceRestore1026Test {
    private lateinit var fixture: ImageNamespaceScene1026
    @Before fun ownRestore1026() { fixture = ImageNamespaceScene1026() }
    @After fun releaseRestore1026() { if (::fixture.isInitialized) fixture.close() }

    @Test fun copiedIntentReusesUnjournaledCreditRowAndSeparateContinueRepairsPendingBytes1026() {
        val before = fixture.files1026()
        val rows = fixture.store.rows.toMap()
        val bodies = fixture.store.bytes.mapValues { it.value.toList() }
        val published = fixture.store.published.toList()
        assertEquals(ImageNamespaceRestored1026, fixture.restore1026())
        val restored = fixture.current1026()
        assertFalse(restored.plan.snapshot == fixture.record.plan.snapshot)
        assertEquals(fixture.record.copy(plan = fixture.record.plan.copy(snapshot = restored.plan.snapshot)), restored)
        assertEquals(rows, fixture.store.rows)
        assertEquals(bodies, fixture.store.bytes.mapValues { it.value.toList() })
        assertEquals(published, fixture.store.published)
        val original = File(fixture.archive, "snapshot-" + fixture.record.plan.snapshot)
        val copied = File(fixture.root, "snapshot-" + restored.plan.snapshot)
        assertEquals(fixture.files1026(original).mapValues { it.value.second },
            fixture.files1026(copied).mapValues { it.value.second })
        val frozen = ImageFrozen1008(fixture.context, restored.plan)
        assertTrue(frozen.hasInsertionIntent(restored.plan.credits))
        val bytes = ByteArrayOutputStream().also { frozen.image().copyVerifiedTo(it) }.toByteArray()
        assertEquals(fixture.record.plan.image.bytes, bytes.size.toLong())
        fixture.store.bytes[checkNotNull(restored.imageUri)] = ByteArray(0)
        val saved = ImagePublisher1008(fixture.context, fixture.store).continueConfirmed(restored) as ImageSaved1008
        assertEquals(rows.keys, fixture.store.rows.keys)
        assertEquals(rows.keys.last(), saved.record.creditsUri)
        assertEquals(restored.imageUri, saved.record.imageUri)
        assertEquals(before, fixture.files1026())
        assertTrue(fixture.store.removed1011.isEmpty())
    }

    @Test fun everyExplicitSlotRestoresItsOwnRecordWithoutChoosingTheNewestPlan1026() {
        val before = fixture.files1026()
        val rows = fixture.store.rows.toMap()
        for ((slot, expected) in fixture.candidates) {
            assertEquals(ImageNamespaceRestored1026, fixture.restore1026(slot))
            val restored = fixture.current1026()
            assertEquals(expected.copy(plan = expected.plan.copy(snapshot = restored.plan.snapshot)), restored)
            assertFalse(expected.plan.snapshot == restored.plan.snapshot)
            assertEquals(ImageRecoveryPreserved1009,
                fixture.maintenance.preserveUnresolved(checkNotNull(fixture.maintenance.inspect()).token))
        }
        assertEquals(rows, fixture.store.rows)
        assertEquals(before, fixture.files1026())
    }

    @Test fun changedSourceLinksAndCorruptInsertionEvidenceRefuseWithoutCreatingCurrentWork1026() {
        val file = File(fixture.archive, "active.json")
        val bytes = file.readBytes()
        file.writeBytes(ImageJournalCodec1007.encode(fixture.candidates.getValue("active.json.new")))
        var before = fixture.files1026()
        assertEquals(ImageFailed1008, fixture.restore1026())
        assertEquals(before, fixture.files1026())
        file.writeBytes(bytes)
        val intent = File(fixture.archive, "snapshot-" + fixture.record.plan.snapshot + "/insert-credits")
        val valid = intent.readBytes()
        intent.writeText("UNCERTAIN1026")
        before = fixture.files1026()
        assertEquals(ImageFailed1008, fixture.restore1026())
        assertEquals(before, fixture.files1026())
        intent.writeBytes(valid)
        val held = File(fixture.archive, "held1026")
        assertTrue(file.renameTo(held))
        Os.symlink(held.path, file.path)
        before = fixture.files1026()
        assertEquals(ImageFailed1008, fixture.restore1026())
        assertEquals(before, fixture.files1026())
        assertEquals(ImageJournalMissing1007, fixture.journal.read())
        assertFalse(fixture.root.exists())
    }

    @Test fun headroomCurrentWorkAllFencesAndBusyLaneNeverOverwriteOrQueue1026() {
        val before = fixture.files1026()
        assertEquals(ImageFailed1008, fixture.restore1026(available = { 0L }))
        assertFalse(fixture.root.exists())
        check(fixture.root.mkdir())
        for (slot in listOf("active.json", "active.json.new", "active.json.bak",
            "active.json.recovery", "active.json.discard")) {
            val conflict = File(fixture.root, slot).apply { writeBytes(ImageJournalCodec1007.encode(fixture.record)) }
            val current = fixture.files1026(fixture.root)
            assertEquals(ImageFailed1008, fixture.restore1026())
            assertEquals(current, fixture.files1026(fixture.root))
            assertTrue(conflict.delete())
        }
        ImagePublicationLane1008.run(fixture.journal) {
            assertEquals(ImageBusy1008, fixture.restore1026())
            ImageInspected1015
        }
        assertEquals(before, fixture.files1026())
    }
}
