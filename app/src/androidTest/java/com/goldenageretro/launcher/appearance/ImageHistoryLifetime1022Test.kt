/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageHistoryLifetime1022Test {
    private lateinit var scene: ImageScene1008
    private lateinit var record: ImageJournalRecord1007
    private val store = ImageStoreFault1008()
    private val service get() = ImageService1014(scene.context, store)
    private val input get() = ImageInput1006("Lifetime1022", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
    private val lifecycleOwner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }

    @Before fun ownLifetime1022() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-full-history1022-mode"))
        scene = ImageScene1008()
        val prepared = scene.ready()
        record = imageRecord1008(prepared)
        assertTrue(ImageJournal1007(scene.context).create(record))
        ImageFrozen1008(scene.context, record.plan).promote(prepared)
    }
    @After fun releaseLifetime1022() { if (::scene.isInitialized) scene.close() }
    private fun main1022(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    private fun open1022(owner: ImageOwner1013, snapshot: ImageOwnerSnapshot1013): ImageStatus1013 {
        val ticket = checkNotNull(owner.open(input, inspectOnly = true))
        assertFalse(owner.inspected(ticket, snapshot))
        return owner.view as ImageStatus1013
    }

    @Test fun hiddenReadRetiresItsOccurrenceCancelsTraversalAndRejectsLateCompletion1022() {
        val owner = ImageOwner1013()
        val snapshot = service.inspect().let { it.copy(archives = checkNotNull(it.archives).copy(truncated = true)) }
        lateinit var work: ImageWork1013
        main1022 {
            work = checkNotNull(owner.operate(open1022(owner, snapshot), ImageOperation1013.BrowseHistory))
            imageHistoryObserver1022(owner).onStateChanged(lifecycleOwner, Lifecycle.Event.ON_STOP)
            assertEquals(ImageClosed1013, owner.view)
            assertTrue(work.historyStop1022.get())
            open1022(owner, snapshot)
            assertFalse(owner.finished(work, ImageInspected1015, snapshot))
        }
        try { service.inspectWork1022(work); error("1022 stopped read returned") }
        catch (_: CancellationException) { assertEquals(ImageJournalLoaded1007(record), service.inspect().read) }
        assertTrue(store.rows.isEmpty())
    }

    @Test fun backAndDisposalStopOnlyTheirOwnDiscoveryWork1022() {
        val snapshot = service.inspect().let { it.copy(archives = checkNotNull(it.archives).copy(truncated = true)) }
        for (dispose in listOf(false, true)) main1022 {
            val owner = ImageOwner1013()
            val work = checkNotNull(owner.operate(open1022(owner, snapshot), ImageOperation1013.BrowseHistory))
            if (dispose) owner.close() else owner.dismiss()
            assertTrue(work.historyStop1022.get())
            assertEquals(ImageClosed1013, owner.view)
            assertEquals(dispose, owner.open(input, inspectOnly = true) == null)
            assertFalse(owner.finished(work, ImageInspected1015, snapshot))
        }
        assertEquals(ImageJournalLoaded1007(record), service.inspect().read)
    }

    @Test fun hiddenDurableJobFinishesWithoutStartingFullHistoryDiscovery1022() {
        val catalog = ImageHistoryScan1022(scene.context).read(ImageArchiveRequest1022())
        val snapshot = service.inspect(catalog = catalog)
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        main1022 {
            work = checkNotNull(owner.operate(open1022(owner, snapshot), ImageOperation1013.Continue))
            imageHistoryObserver1022(owner).onStateChanged(lifecycleOwner, Lifecycle.Event.ON_STOP)
            assertTrue(owner.view is ImageWorking1013)
            assertTrue(work.historyStop1022.get())
        }
        val saved = service.run(work)
        assertTrue(saved is ImageSaved1008)
        val inspected = service.inspectWork1022(work) { error("1022 hidden full scan started") }
        assertFalse(checkNotNull(inspected.archives?.window).failed)
        main1022 { assertTrue(owner.finished(work, saved, inspected)) }
        assertEquals(2, store.rows.size)
        assertTrue(store.removed1011.isEmpty())
        assertEquals(ImageJournalPhase1007.Completed, (inspected.read as ImageJournalLoaded1007).record.phase)
    }
    @Test fun hidingDuringAnOpenTraversalStopsBeforeAnotherEntryAndReleasesTheLane1022() {
        val owner = ImageOwner1013()
        val snapshot = service.inspect().let { it.copy(archives = checkNotNull(it.archives).copy(truncated = true)) }
        lateinit var work: ImageWork1013
        main1022 { work = checkNotNull(owner.operate(open1022(owner, snapshot), ImageOperation1013.BrowseHistory)) }
        var held = false
        var afterStop = 0
        try {
            service.inspectWork1022(work) {
                if (held) afterStop++
                else if (imageHistoryDescriptors1022(scene.context) > 0) {
                    held = true
                    main1022 { imageHistoryObserver1022(owner).onStateChanged(lifecycleOwner, Lifecycle.Event.ON_STOP) }
                }
            }
            error("1022 in-flight stop ignored")
        } catch (_: CancellationException) { assertTrue(held) }
        assertEquals(0, afterStop)
        assertEquals(0, imageHistoryDescriptors1022(scene.context))
        main1022 { assertEquals(ImageClosed1013, owner.view) }
        assertTrue(ImageHistoryScan1022(scene.context).read(ImageArchiveRequest1022()).names.isEmpty())
        assertEquals(ImageJournalLoaded1007(record), service.inspect().read)
        assertTrue(store.rows.isEmpty())
    }

}
