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
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageService1014Test {
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private val service get() = ImageService1014(scene.context, store)
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")

    @Before fun ownService1014() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-service1014-mode"))
        scene = ImageScene1008()
        store = ImageStoreFault1008()
    }
    @After fun releaseService1014() { if (::scene.isInitialized) scene.close() }

    private fun ticket1014() = ImageTicket1013(ImageInput1006("Service1014", "", "", scene.look,
        LookScope955(setOf("backdrop.BOTH"))))

    @Test fun inspectionDoesNotCreateAnOperationOrTouchOriginal1014() {
        assertFalse(root.exists())
        repeat(2) { assertEquals(ImageJournalMissing1007, service.inspect().read) }
        assertFalse(root.exists())
        assertTrue(store.rows.isEmpty())
        assertArrayEquals(scene.source, AppearancePictures.original(scene.context,
            checkNotNull(scene.look.backdrops[ScreenScope.BOTH])))
    }

    @Test fun explicitConfirmationAndRetirementPreservePublishedFiles1014() {
        val ready = scene.ready()
        val work = ImageWork1013(ticket1014(), ImageOperation1013.Publish, ready)
        val saved = service.run(work) as ImageSaved1008
        val snapshot = service.inspect()
        assertEquals(ImageJournalLoaded1007(saved.record), snapshot.read)
        assertEquals(2, store.rows.size)
        assertArrayEquals(scene.source, store.bytes[saved.record.imageUri])
        assertTrue(snapshot.permits(ImageOperation1013.Retire))
        assertEquals(ImageRetired1009, service.run(ImageWork1013(ticket1014(), ImageOperation1013.Retire,
            snapshot = snapshot)))
        assertEquals(ImageJournalMissing1007, service.inspect().read)
        assertEquals(2, store.rows.size)
        assertTrue(store.removed1011.isEmpty())
        assertEquals(1, checkNotNull(service.inspect().archives).names.size)
    }

    @Test fun recreatedServiceOnlyInspectsUntilExplicitContinue1014() {
        store.beforePublish = { throw IOException("HOLD1014") }
        val pending = service.run(ImageWork1013(ticket1014(), ImageOperation1013.Publish,
            scene.ready())) as ImagePending1008
        val record = (pending.observed as ImageJournalLoaded1007).record
        val before = File(root, "active.json").readBytes()
        store.beforePublish = null
        repeat(2) { assertEquals(ImageJournalLoaded1007(record), service.inspect().read) }
        assertTrue(store.published.isEmpty())
        assertArrayEquals(before, File(root, "active.json").readBytes())
        val result = service.run(ImageWork1013(ticket1014(), ImageOperation1013.Continue,
            snapshot = service.inspect())) as ImageSaved1008
        assertEquals(record.imageUri, result.record.imageUri)
        assertEquals(record.creditsUri, result.record.creditsUri)
        assertEquals(2, store.rows.size)
    }

    @Test fun movedDiscardReceiptIsInspectedWithoutResealingOrPublication1014() {
        store.beforePublish = { throw IOException("HOLD1014") }
        val pending = service.run(ImageWork1013(ticket1014(), ImageOperation1013.Publish,
            scene.ready())) as ImagePending1008
        val record = (pending.observed as ImageJournalLoaded1007).record
        store.beforePublish = null
        ImageDiscard1011(scene.context, store) { if (it == "receipt-moved") throw IOException("CUT1014") }
            .discard(record)
        val marker = File(root, "active.json.discard")
        assertTrue(marker.isDirectory)
        assertFalse(File(root, "active.json").exists())
        fun files() = marker.listFiles()!!.associate { it.name to (it.lastModified() to it.readBytes().toList()) }
        val before = files()
        val snapshot = service.inspect()
        assertEquals(before, files())
        assertTrue(snapshot.discardFence)
        assertEquals(record, snapshot.discardRecord)
        assertFalse(snapshot.permits(ImageOperation1013.Continue))
        assertTrue(snapshot.permits(ImageOperation1013.ResumeRemoval))
        assertNotNull(snapshot.recovery)
        assertTrue(store.rows.isEmpty())
        assertTrue(service.run(ImageWork1013(ticket1014(), ImageOperation1013.ResumeRemoval,
            snapshot = snapshot)) is ImageDiscarded1011)
        assertEquals(ImageJournalMissing1007, service.inspect().read)
        assertTrue(store.published.isEmpty())
        // A damaged removal record must retain the visible fence and preservation route.
        assertTrue(marker.mkdir())
        val damaged = File(marker, "record").apply { writeText("DAMAGED1014") }
        val corrupt = service.inspect()
        assertTrue(corrupt.discardFence)
        assertEquals(null, corrupt.discardRecord)
        assertFalse(corrupt.permits(ImageOperation1013.Continue))
        assertFalse(corrupt.permits(ImageOperation1013.ResumeRemoval))
        assertTrue(corrupt.permits(ImageOperation1013.Preserve))
        assertEquals("DAMAGED1014", damaged.readText())
    }
}
