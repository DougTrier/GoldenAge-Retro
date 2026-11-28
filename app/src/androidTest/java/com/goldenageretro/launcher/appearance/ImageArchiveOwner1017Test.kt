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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual private journal/provider abstraction plus main-thread result handoff; generated fixtures only. */
@RunWith(AndroidJUnit4::class)
class ImageArchiveOwner1017Test {
    private lateinit var scene: ImageScene1008

    @Before fun ownArchiveOwner1017() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-archive-owner1017-mode"))
        scene = ImageScene1008()
    }
    @After fun releaseArchiveOwner1017() { if (::scene.isInitialized) scene.close() }

    @Test fun successfulExportAndExplicitContinuationRetainInspectedHistory1017() {
        val store = ImageStoreFault1008()
        val publisher = ImagePublisher1008(scene.context, store)
        val service = ImageService1014(scene.context, store)
        val old = publisher.confirm(scene.ready()) as ImageSaved1008
        assertEquals(ImageRetired1009, ImageMaintenance1009(scene.context).retire(old.record))
        val initial = service.inspect()
        val entry = checkNotNull(initial.archiveDetails).entries.single()
        val file = File(scene.context.noBackupFilesDir, "image-exports/" + entry.name + "/active.json")
        val bytes = file.readBytes()
        val ready = scene.ready()
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        main1017 {
            val ticket = checkNotNull(owner.open(ImageInput1006("Owner1017", "", "", scene.look,
                LookScope955(setOf("backdrop.BOTH")))))
            assertTrue(owner.inspected(ticket, initial))
            assertTrue(owner.prepared(ticket, ImageReady1006(ready)))
            work = checkNotNull(owner.confirm(owner.view as ImageReview1013))
        }
        val saved = publisher.confirm(ready) as ImageSaved1008
        val observed = service.inspect()
        val public = store.bytes.mapValues { it.value.toList() }
        main1017 {
            assertTrue(owner.finished(work, saved, observed))
            val shown = owner.view as ImageStatus1013
            assertEquals(saved, shown.outcome)
            assertEquals(ImageJournalLoaded1007(saved.record), shown.snapshot.read)
            assertSame("Successful export must retain inspected private history", observed.archiveDetails,
                shown.snapshot.archiveDetails)
            work = checkNotNull(owner.operate(shown, ImageOperation1013.Continue))
        }
        val continued = publisher.continueConfirmed(saved.record)
        val refreshed = service.inspect()
        main1017 {
            assertTrue(owner.finished(work, continued, refreshed))
            val shown = owner.view as ImageStatus1013
            assertEquals(saved, shown.outcome)
            assertSame("Explicit continuation must retain inspected private history", refreshed.archiveDetails,
                shown.snapshot.archiveDetails)
            owner.close()
        }
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(old.record, checkNotNull(refreshed.archiveDetails).entries.single().record)
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertEquals(4, store.rows.size)
        assertTrue(store.removed1011.isEmpty())
        assertEquals(ImageJournalLoaded1007(saved.record), ImageJournal1007(scene.context).read())
    }

    private fun main1017(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
}
