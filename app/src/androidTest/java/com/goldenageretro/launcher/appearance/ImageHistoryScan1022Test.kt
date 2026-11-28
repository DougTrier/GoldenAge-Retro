/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.ErrnoException
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageHistoryScan1022Test {
    private lateinit var scene: ImageScene1008
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val service get() = ImageService1014(scene.context, ImageStoreFault1008())
    private val input get() = ImageInput1006("Full1022", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))

    @Before fun ownScan1022() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-full-history1022-mode"))
        scene = ImageScene1008()
        check(root.mkdir())
    }
    @After fun releaseScan1022() { if (::scene.isInitialized) scene.close() }

    private fun group1022(kind: Int, index: Int): String {
        val prefix = listOf("active.json.preserved-", "active.json.discarded-", "image-exports.preserved-")[kind]
        val name = prefix + "00000000-0000-0000-0000-" + index.toString().padStart(12, '0')
        val parent = if (kind == 2) scene.context.noBackupFilesDir else root
        File(parent, name).apply { check(mkdir()); File(this, "note").writeText("KEEP1022") }
        return kind.toString() + ":" + name
    }
    private fun keys1022(archives: ImageRecoveryArchives1009) = archives.names.map { "0:" + it } +
        archives.discarded.map { "1:" + it } + archives.namespaces.map { "2:" + it }
    private fun files1022() = scene.context.noBackupFilesDir.walkTopDown().filter { it.isFile }
        .associate { file ->
            file.relativeTo(scene.context.noBackupFilesDir).path to (file.lastModified() to file.readBytes().toList())
        }
    private fun descriptors1022(): Int = imageHistoryDescriptors1022(scene.context)

    @Test fun fullForwardAndReverseCoverageExceedsBothInitialLimitsWithBoundedRetention1022() {
        val expected = (1..257).map { group1022(0, it) } + (1..129).map { group1022(1, it) } +
            (1..3).map { group1022(2, it) }
        repeat(1_100) { File(root, "unrelated1022-" + it).writeText("KEEP1022") }
        val before = files1022()
        assertTrue(checkNotNull(service.inspect().archives).truncated)
        val scan = ImageHistoryScan1022(scene.context)
        val forward = mutableListOf<String>()
        var batch = scan.read(ImageArchiveRequest1022())
        do {
            forward += keys1022(batch)
            assertTrue(keys1022(batch).size <= 128)
            assertTrue(scan.peakRetained <= 129)
            val window = checkNotNull(batch.window)
            if (!window.later) break
            batch = scan.read(ImageArchiveRequest1022(after = window.last))
        } while (true)
        assertEquals(expected.sorted(), forward)
        assertEquals(389, forward.toSet().size)
        val reverse = keys1022(batch).toMutableList()
        while (checkNotNull(batch.window).earlier) {
            batch = scan.read(ImageArchiveRequest1022(before = checkNotNull(batch.window).first))
            reverse.addAll(0, keys1022(batch))
            assertTrue(scan.peakRetained <= 129)
        }
        assertEquals(forward, reverse)
        assertEquals(before, files1022())
        assertEquals(0, descriptors1022())
    }

    @Test fun deletedWindowsCanReturnInclusivelyAndRestartFindsEarlierAdditions1022() {
        val names = (1..129).map { group1022(0, it) }
        val first = ImageHistoryScan1022(scene.context).read(ImageArchiveRequest1022())
        check(File(root, names.last().drop(2)).deleteRecursively())
        val work = ImageWork1013(ImageTicket1013(input), ImageOperation1013.LaterHistory,
            snapshot = service.inspect(catalog = first))
        val empty = service.inspectWork1022(work)
        assertTrue(checkNotNull(empty.archives?.window).empty)
        assertTrue(empty.permits(ImageOperation1013.EarlierHistory))
        val returned = service.inspectWork1022(ImageWork1013(work.ticket, ImageOperation1013.EarlierHistory,
            snapshot = empty))
        assertEquals(names.dropLast(1), keys1022(checkNotNull(returned.archives)))
        val added = group1022(0, 0)
        val frozen = service.inspect(1, returned.archives)
        assertFalse(keys1022(checkNotNull(frozen.archives)).contains(added))
        val restarted = service.inspectWork1022(ImageWork1013(work.ticket, ImageOperation1013.BrowseHistory,
            snapshot = frozen))
        assertEquals(added, keys1022(checkNotNull(restarted.archives)).first())
        assertEquals(0, checkNotNull(restarted.archiveDetails).page)
    }

    @Test fun malformedAndLinkedGroupsStayOpaqueAndEscapingCursorsAreRejected1022() {
        val malformed = "active.json.preserved-" + "-".repeat(36)
        File(root, malformed).apply { check(mkdir()); File(this, "note").writeText("OPAQUE1022") }
        val outside = File(scene.root, "outside1022").apply { check(mkdir()) }
        File(outside, "note").writeText("OUTSIDE1022")
        val linked = "active.json.preserved-00000000-0000-0000-0000-000000000001"
        Os.symlink(outside.path, File(root, linked).path)
        try {
            val batch = ImageHistoryScan1022(scene.context).read(ImageArchiveRequest1022())
            assertEquals(setOf(malformed, linked), batch.names.toSet())
            val details = checkNotNull(service.inspect(catalog = batch).archiveDetails)
            assertTrue(details.entries.all { it.record == null && !it.reclaimable })
            assertEquals("OUTSIDE1022", File(outside, "note").readText())
            try { ImageArchiveRequest1022(after = "0:../outside1022"); error("1022 cursor accepted") }
            catch (_: IllegalArgumentException) { /* Expected before any scan. */ }
        } finally { Files.delete(File(root, linked).toPath()) }
    }

    @Test fun descriptorLeasesCloseOnSuccessCancellationErrorAndNonqueuedBusy1022() {
        repeat(5) { group1022(0, it) }
        var peak = 0
        val scan = ImageHistoryScan1022(scene.context) { peak = maxOf(peak, descriptors1022()) }
        scan.read(ImageArchiveRequest1022())
        assertTrue("1022 bounded directory descriptors", peak in 3..4)
        assertEquals(0, descriptors1022())
        repeat(8) {
            for (failure in listOf(CancellationException("CUT1022"), IOException("CUT1022"))) {
                try {
                    ImageHistoryScan1022(scene.context) { if (descriptors1022() > 0) throw failure }
                        .read(ImageArchiveRequest1022())
                    error("1022 descriptor cut not reached")
                } catch (caught: Exception) { assertTrue(caught === failure) }
                assertEquals(0, descriptors1022())
            }
        }
        ImageHistoryLane1022.run {
            try { scan.read(ImageArchiveRequest1022()); error("1022 queued read") }
            catch (expected: IOException) { assertEquals("1022 history read busy", expected.message) }
        }
        assertEquals(5, scan.read(ImageArchiveRequest1022()).names.size)
    }

    @Test fun directoryReplacementAtOpenCannotFollowAnotherNamespace1022() {
        group1022(0, 1)
        val kept = File(scene.context.noBackupFilesDir, "kept1022")
        val outside = File(scene.root, "outside1022").apply { check(mkdir()) }
        File(outside, "note").writeText("OUTSIDE1022")
        var sawLease = false
        var closedChecks = 0
        val scan = ImageHistoryScan1022(scene.context) {
            if (descriptors1022() > 0) sawLease = true
            else if (sawLease && ++closedChecks == 2) {
                check(root.renameTo(kept))
                Os.symlink(outside.path, root.path)
            }
        }
        try {
            try { scan.read(ImageArchiveRequest1022()); error("1022 replacement followed") }
            catch (_: ErrnoException) { assertEquals("OUTSIDE1022", File(outside, "note").readText()) }
            assertEquals(2, closedChecks)
        } finally {
            if (kept.exists()) { Files.delete(root.toPath()); check(kept.renameTo(root)) }
        }
        assertEquals(0, descriptors1022())
    }

    @Test fun failedDiscoveryRetainsTheBatchDisablesMutationAndExplicitRetryRecovers1022() {
        repeat(129) { group1022(0, it) }
        val record = imageRecord1008(scene.ready())
        assertTrue(ImageJournal1007(scene.context).create(record))
        val old = service.inspect()
        assertTrue(old.permits(ImageOperation1013.Continue))
        val before = files1022()
        val work = ImageWork1013(ImageTicket1013(input), ImageOperation1013.BrowseHistory, snapshot = old)
        for (failure in listOf(IOException("CUT1022"), DirectoryIteratorException(IOException("CUT1022")))) {
            val failed = service.inspectWork1022(work) { throw failure }
            assertEquals(old.archiveDetails, failed.archiveDetails)
            assertTrue(checkNotNull(failed.archives?.window).failed)
            assertEquals(old.archives?.names, failed.archives.names)
            for (operation in listOf(ImageOperation1013.Continue, ImageOperation1013.Remove,
                ImageOperation1013.Reclaim, ImageOperation1013.Retire, ImageOperation1013.Preserve)) {
                assertFalse(failed.permits(operation))
            }
            val retry = service.inspectWork1022(ImageWork1013(work.ticket, ImageOperation1013.Refresh,
                snapshot = failed))
            assertFalse(checkNotNull(retry.archives?.window).failed)
            assertEquals(ImageJournalLoaded1007(record), retry.read)
        }
        assertEquals(before, files1022())
    }
}
