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
import android.system.StructStat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageNamespaceRead1025Test {
    private lateinit var scene: ImageScene1008
    private lateinit var record: ImageJournalRecord1007
    private lateinit var other: ImageJournalRecord1007
    private lateinit var archive: File
    private val service get() = ImageService1014(scene.context, ImageStoreFault1008())
    private val input get() = ImageInput1006("Namespace1025", "", "", scene.look,
        LookScope955(setOf("backdrop.BOTH")))
    private val lifecycleOwner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }

    @Before fun ownNamespace1025() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-namespace-review1025-mode"))
        scene = ImageScene1008()
        val prepared = scene.ready()
        record = imageRecord1008(prepared)
        other = imageRecord1008(scene.ready())
        assertTrue(ImageJournal1007(scene.context).create(record))
        ImageFrozen1008(scene.context, record.plan).promote(prepared)
        val root = File(scene.context.noBackupFilesDir, "image-exports")
        File(root, "active.json.bak").writeBytes(ImageJournalCodec1007.encode(other))
        val marker = File(root, "active.json.recovery").apply { check(mkdir()) }
        File(marker, "ready").writeText("UNKNOWN1025")
        File(root, "unknown1025").writeText("KEEP1025")
        val maintenance = ImageMaintenance1009(scene.context)
        assertEquals(ImageRecoveryPreserved1009,
            maintenance.preserveUnready(checkNotNull(maintenance.inspect()).token))
        archive = File(scene.context.noBackupFilesDir, checkNotNull(maintenance.archives()).namespaces.single())
    }
    @After fun releaseNamespace1025() { if (::scene.isInitialized) scene.close() }

    private fun files1025() = archive.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(archive).path to (it.lastModified() to it.readBytes().toList()) }
    private fun leases1025(): Int = File("/proc/self/fd").listFiles()!!.count { fd ->
        val target = try { Os.readlink(fd.path) } catch (_: ErrnoException) { "" }
        target == archive.canonicalPath || target == File(archive, "active.json.recovery").canonicalPath
    }
    private fun work1025(snapshot: ImageOwnerSnapshot1013): ImageWork1013 = ImageWork1013(
        ImageTicket1013(input, inspectOnly = true), ImageOperation1013.ReviewNamespace, snapshot = snapshot,
        archive = checkNotNull(snapshot.archiveDetails).entries.single())

    @Test fun fourBoundedObservationsKeepConflictingRecordsAndEveryUnknownByte1025() {
        val before = files1025()
        val review = ImageNamespaceRead1025(scene.context).read(archive.name)
        assertFalse(review.failed)
        assertTrue(review.conflicting)
        assertEquals(listOf("active.json", "active.json.new", "active.json.bak", "selected"),
            review.slots.map { it.slot })
        assertEquals(listOf(ImageNamespaceState1025.Loaded, ImageNamespaceState1025.Missing,
            ImageNamespaceState1025.Loaded, ImageNamespaceState1025.Missing), review.slots.map { it.state })
        assertEquals(listOf(record, other), review.slots.mapNotNull { it.record })
        assertEquals(before, files1025())
        assertEquals(ImageJournalMissing1007, service.inspect().read)
        assertEquals(0, leases1025())
    }

    @Test fun linksHardlinksMalformedOversizeAndInvalidGroupNamesNeverBecomeReadableStatus1025() {
        val active = File(archive, "active.json")
        val original = active.readBytes()
        val held = File(archive, "held1025")
        for (bytes in listOf(byteArrayOf(0, 1, 2), ByteArray(IMAGE_JOURNAL_BYTES1007 + 1))) {
            active.writeBytes(bytes)
            val before = files1025()
            assertEquals(ImageNamespaceState1025.Unreadable1025,
                ImageNamespaceRead1025(scene.context).read(archive.name).slots.first().state)
            assertEquals(before, files1025())
        }
        active.writeBytes(original)
        val stat = Os.lstat(active.path)
        assertTrue(imageJournalFileSafe1025(stat))
        val multipleLinks = StructStat(stat.st_dev, stat.st_ino, stat.st_mode, 2L, stat.st_uid, stat.st_gid,
            stat.st_rdev, stat.st_size, stat.st_atim, stat.st_mtim, stat.st_ctim, stat.st_blksize, stat.st_blocks)
        assertFalse(imageJournalFileSafe1025(multipleLinks))
        assertTrue(active.renameTo(held))
        Os.symlink(held.path, active.path)
        assertEquals(ImageNamespaceState1025.Unreadable1025,
            ImageNamespaceRead1025(scene.context).read(archive.name).slots.first().state)
        val alias = File(scene.context.noBackupFilesDir, "image-exports.preserved-00000000-0000-0000-0000-000000000001")
        Os.symlink(archive.path, alias.path)
        assertNull(imageGuard1014<ImageNamespaceReview1025?>(null) {
            ImageNamespaceRead1025(scene.context).read(alias.name)
        })
        assertNull(imageGuard1014<ImageNamespaceReview1025?>(null) {
            ImageNamespaceRead1025(scene.context).read("../" + archive.name)
        })
        assertEquals(0, leases1025())
    }

    @Test fun stopDuringHeldReadClosesDescriptorsReleasesLaneAndRejectsLateOwnerCompletion1025() {
        val before = files1025()
        val snapshot = service.inspect()
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val ticket = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(ticket, snapshot))
            work = checkNotNull(owner.operate(owner.view as ImageStatus1013,
                ImageOperation1013.ReviewNamespace, checkNotNull(snapshot.archiveDetails).entries.single()))
        }
        var stopped = false
        try {
            service.inspectWork1022(work) {
                if (leases1025() > 0 && !stopped) {
                    stopped = true
                    instrumentation.runOnMainSync {
                        imageHistoryObserver1022(owner).onStateChanged(lifecycleOwner, Lifecycle.Event.ON_STOP)
                    }
                }
            }
            error("1025 stopped reader returned")
        } catch (_: CancellationException) { assertTrue(stopped) }
        assertEquals(0, leases1025())
        instrumentation.runOnMainSync {
            assertEquals(ImageClosed1013, owner.view)
            assertFalse(owner.finished(work, ImageInspected1015, snapshot))
            owner.close()
        }
        ImageHistoryLane1022.run {
            assertNull(imageGuard1014<ImageNamespaceReview1025?>(null) {
                ImageNamespaceRead1025(scene.context).read(archive.name)
            })
        }
        assertEquals(4, ImageNamespaceRead1025(scene.context).read(archive.name).slots.size)
        assertEquals(before, files1025())
    }

    @Test fun copiedAndStaleSelectionsCannotReadAndCurrentFenceRemainsUnchanged1025() {
        val root = File(scene.context.noBackupFilesDir, "image-exports").apply { check(mkdir()) }
        val fence = File(root, "active.json.recovery").apply { writeText("KEEP1025") }
        val snapshot = service.inspect()
        val work = work1025(snapshot)
        val forged = work.copy(archive = checkNotNull(work.archive).copy())
        assertEquals(ImageFailed1008, service.run(forged))
        val refused = service.inspectWork1022(forged) { assertEquals(0, leases1025()) }
        assertNull(checkNotNull(refused.archiveDetails).entries.single().namespaceReview1025)
        val owner = ImageOwner1013()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val ticket = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(ticket, snapshot))
            val stale = owner.view as ImageStatus1013
            assertNull(owner.operate(stale, ImageOperation1013.ReviewNamespace, forged.archive))
            owner.dismiss()
            val next = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(next, snapshot))
            assertNull(owner.operate(stale, ImageOperation1013.ReviewNamespace, work.archive))
            owner.close()
        }
        assertEquals(ImageInspected1015, service.run(work))
        val fresh = service.inspectWork1022(work)
        assertEquals(ImageJournalBlocked1007, fresh.read)
        assertEquals("KEEP1025", fence.readText())
        assertEquals(listOf(record, other), checkNotNull(checkNotNull(fresh.archiveDetails).entries.single()
            .namespaceReview1025).slots.mapNotNull { it.record })
    }

    @Test fun failedReviewRetainsPriorDetailsAndExplicitRetryDoesNotCreateCurrentStatus1025() {
        val first = service.inspectWork1022(work1025(service.inspect()))
        val prior = checkNotNull(checkNotNull(first.archiveDetails).entries.single().namespaceReview1025)
        val before = files1025()
        val failed = service.inspectWork1022(work1025(first)) {
            if (leases1025() > 0) throw IOException("CUT1025")
        }
        val retained = checkNotNull(checkNotNull(failed.archiveDetails).entries.single().namespaceReview1025)
        assertTrue(retained.failed)
        assertEquals(prior.slots, retained.slots)
        assertEquals(0, leases1025())
        val retry = service.inspectWork1022(work1025(failed))
        val reviewed = checkNotNull(checkNotNull(retry.archiveDetails).entries.single().namespaceReview1025)
        assertFalse(reviewed.failed)
        assertEquals(prior.slots, reviewed.slots)
        assertEquals(ImageJournalMissing1007, retry.read)
        assertEquals(before, files1025())
    }
}
