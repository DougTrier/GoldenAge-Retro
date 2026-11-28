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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageHistoryPage1019Test {
    private lateinit var scene: ImageScene1008
    private lateinit var encoded: ByteArray
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val service get() = ImageService1014(scene.context, ImageStoreFault1008())
    private val input get() = ImageInput1006("Paging1019", "", "", scene.look,
        LookScope955(setOf("backdrop.BOTH")))

    @Before fun ownPages1019() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-history1019-mode"))
        scene = ImageScene1008()
        encoded = ImageJournalCodec1007.encode(imageRecord1008(scene.ready()))
        check(root.mkdir())
        repeat(17) { create1019(it + 1) }
    }
    @After fun releasePages1019() { if (::scene.isInitialized) scene.close() }

    private fun create1019(index: Int): String {
        val name = "active.json.preserved-00000000-0000-0000-0000-" + index.toString().padStart(12, '0')
        File(root, name).apply { check(mkdir()); File(this, "active.json").writeBytes(encoded) }
        return name
    }
    private fun main1019(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    private fun files1019() = root.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(root).path to (it.lastModified() to it.readBytes().toList()) }

    @Test fun boundedPagesAndFrozenCatalogReachAllListedEntriesWithoutWriting1019() {
        val before = files1019()
        val first = service.inspect()
        val catalog = checkNotNull(first.archives)
        val pages = (0..2).map { checkNotNull(service.inspect(it, catalog).archiveDetails) }
        assertEquals(listOf(8, 8, 1), pages.map { it.entries.size })
        assertEquals(listOf(0, 1, 2), pages.map { it.page })
        assertTrue(pages.all { it.pages == 3 && it.truncated })
        assertEquals(catalog.names, pages.flatMap { it.entries.map { entry -> entry.name } })
        assertEquals(0, checkNotNull(service.inspect(Int.MIN_VALUE, catalog).archiveDetails).page)
        assertEquals(2, checkNotNull(service.inspect(Int.MAX_VALUE, catalog).archiveDetails).page)
        assertEquals(before, files1019())
        val added = create1019(0)
        val withNew = files1019()
        assertEquals(pages[1], service.inspect(1, catalog).archiveDetails)
        assertEquals(added, checkNotNull(service.inspect().archiveDetails).entries.first().name)
        assertEquals(withNew, files1019())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }

    @Test fun stalePageCompletionCannotReplaceNewOccurrenceAndPagingIsReadOnly1019() {
        val before = files1019()
        val first = service.inspect()
        val last = service.inspect(2)
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        main1019 {
            val ticket = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(ticket, first))
            val status = owner.view as ImageStatus1013
            assertNull(owner.operate(status, ImageOperation1013.PreviousHistory))
            work = checkNotNull(owner.operate(status, ImageOperation1013.NextHistory))
            assertNull(owner.operate(status, ImageOperation1013.NextHistory))
            owner.dismiss()
            val next = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(next, last))
        }
        assertEquals(ImageInspected1015, service.run(work))
        val observed = service.inspect(ImageHistoryPage1019.target(work), ImageHistoryPage1019.catalog(work))
        main1019 {
            assertFalse(owner.finished(work, ImageInspected1015, observed))
            val status = owner.view as ImageStatus1013
            assertEquals(2, checkNotNull(status.snapshot.archiveDetails).page)
            assertNull(owner.operate(status, ImageOperation1013.NextHistory))
            owner.close()
        }
        assertEquals(before, files1019())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }

    @Test fun fencedReadOnlyPagingAndRefreshIndicesStayBounded1019() {
        val snapshot = service.inspect(1)
        val details = checkNotNull(snapshot.archiveDetails)
        val fenced = listOf(snapshot.copy(read = ImageJournalBlocked1007), snapshot.copy(discardFence = true))
        for (view in fenced) {
            assertTrue(view.permits(ImageOperation1013.PreviousHistory))
            assertTrue(view.permits(ImageOperation1013.NextHistory))
            assertFalse(view.permits(ImageOperation1013.Reclaim))
        }
        val next = ImageWork1013(ImageTicket1013(input), ImageOperation1013.NextHistory, snapshot = snapshot)
        assertEquals(2, ImageHistoryPage1019.target(next))
        assertSame(snapshot.archives, ImageHistoryPage1019.catalog(next))
        val refresh = next.copy(operation = ImageOperation1013.Refresh)
        assertEquals(1, ImageHistoryPage1019.target(refresh))
        assertNull(ImageHistoryPage1019.catalog(refresh))
        assertFalse(ImageHistoryPage1019.permits(details.copy(page = -1), ImageOperation1013.NextHistory))
        assertFalse(ImageHistoryPage1019.permits(details.copy(pages = 0), ImageOperation1013.PreviousHistory))
        val extreme = snapshot.copy(archiveDetails = details.copy(page = Int.MAX_VALUE, pages = Int.MAX_VALUE))
        assertEquals(Int.MAX_VALUE - 1, ImageHistoryPage1019.target(next.copy(snapshot = extreme)))
    }
}
