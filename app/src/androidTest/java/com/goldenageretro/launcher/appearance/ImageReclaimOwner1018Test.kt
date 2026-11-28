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
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageReclaimOwner1018Test {
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var receipt: ImageJournalRecord1007
    private val service get() = ImageService1014(scene.context, store)
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val snapshot get() = File(root, "snapshot-" + receipt.plan.snapshot)
    private val input get() = ImageInput1006("CleanupOwner1018", "", "", scene.look,
        LookScope955(setOf("backdrop.BOTH")))

    @Before fun ownReclaim1018() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-cleanup1018-mode"))
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        receipt = (ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImageSaved1008).record
        assertEquals(ImageRetired1009, ImageMaintenance1009(scene.context).retire(receipt))
    }
    @After fun releaseReclaim1018() { if (::scene.isInitialized) scene.close() }

    private fun entry1018(view: ImageOwnerSnapshot1013) = checkNotNull(view.archiveDetails).entries.single()
    private fun main1018(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    @Test fun exactCurrentSelectionIsSingleUseAndAcceptedCleanupSurvivesClose1018() {
        val before = service.inspect()
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        main1018 {
            val first = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(first, before))
            val stale = owner.view as ImageStatus1013
            assertNull(owner.operate(stale, ImageOperation1013.Reclaim))
            assertNull(owner.operate(stale, ImageOperation1013.Reclaim, entry1018(before).copy()))
            assertNull(owner.operate(stale, ImageOperation1013.Refresh, entry1018(before)))
            owner.dismiss()
            val next = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(next, before))
            val current = owner.view as ImageStatus1013
            assertNull(owner.operate(stale, ImageOperation1013.Reclaim, entry1018(before)))
            work = checkNotNull(owner.operate(current, ImageOperation1013.Reclaim, entry1018(before)))
            assertNull(owner.operate(current, ImageOperation1013.Reclaim, entry1018(before)))
            owner.close()
        }
        val public = store.bytes.mapValues { it.value.toList() }
        assertEquals(ImageReclaimed1010, service.run(work))
        assertFalse(snapshot.exists())
        main1018 { assertFalse(owner.finished(work, ImageReclaimed1010, service.inspect())) }
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertTrue(File(root, entry1018(before).name + "/active.json").isFile)
        assertTrue(store.removed1011.isEmpty())
    }

    @Test fun changedAuthorityAndForgedServiceSelectionCannotDelete1018() {
        val before = service.inspect()
        val entry = entry1018(before)
        assertTrue(entry.reclaimable)
        val payload = File(snapshot, "payload").readBytes()
        val work = ImageWork1013(ImageTicket1013(input), ImageOperation1013.Reclaim,
            snapshot = before, archive = entry)
        assertEquals(ImageFailed1008, service.run(work.copy(archive = entry.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(operation = ImageOperation1013.Refresh)))
        val marker = File(root, entry.name + "/ready").apply { writeText("PRESERVE1018") }
        val fresh = service.inspect()
        assertFalse(entry1018(fresh).reclaimable)
        assertFalse(fresh.permits(ImageOperation1013.Reclaim))
        assertEquals(ImageReclaimUnfinished1018, service.run(work))
        assertArrayEquals(payload, File(snapshot, "payload").readBytes())
        assertEquals("PRESERVE1018", marker.readText())
        assertTrue(store.removed1011.isEmpty())
    }

    @Test fun recoveryDiscardAndSameSnapshotConflictNeverOfferCleanup1018() {
        val before = service.inspect()
        val entry = entry1018(before)
        assertTrue(before.permits(ImageOperation1013.Reclaim))
        val active = receipt.copy(phase = ImageJournalPhase1007.Confirmed, imageUri = null, creditsUri = null)
        val blocked = listOf(before.copy(read = ImageJournalBlocked1007), before.copy(discardFence = true),
            before.copy(recovery = checkNotNull(before.recovery).copy(fenced = true)),
            before.copy(read = ImageJournalLoaded1007(active)))
        for (view in blocked) {
            assertFalse(view.permits(ImageOperation1013.Reclaim))
            assertFalse(ImageReclaimChecks1018.admits(view, entry))
            val work = ImageWork1013(ImageTicket1013(input), ImageOperation1013.Reclaim,
                snapshot = view, archive = entry)
            assertEquals(ImageFailed1008, service.run(work))
        }
        assertTrue(snapshot.isDirectory)
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }
}
