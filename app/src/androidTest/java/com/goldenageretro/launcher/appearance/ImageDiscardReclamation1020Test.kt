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
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageDiscardReclamation1020Test {
    private lateinit var scene: ImageScene1008
    private lateinit var receipt: ImageJournalRecord1007
    private lateinit var archive: String
    private lateinit var store: ImageStoreFault1008
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val snapshot get() = File(root, "snapshot-" + receipt.plan.snapshot)
    private val action get() = ImageReclamation1010(scene.context)

    @Before fun ownReclamation1020() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-cleanup1020-mode"))
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        store.beforePublish = { throw IOException("HOLD1020") }
        val pending = ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImagePending1008
        receipt = (pending.observed as ImageJournalLoaded1007).record
        store.beforePublish = null
        assertTrue(ImageDiscard1011(scene.context, store).discard(receipt) is ImageDiscarded1011)
        archive = checkNotNull(ImageMaintenance1009(scene.context).archives()).discarded.single()
    }
    @After fun releaseReclamation1020() { if (::scene.isInitialized) scene.close() }

    @Test fun discardedCleanupKeepsPublicBytesAndArchiveAndIsIdempotent1020() {
        val other = (ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImageSaved1008).record
        assertEquals(ImageRetired1009, ImageMaintenance1009(scene.context).retire(other))
        val otherSnapshot = File(root, "snapshot-" + other.plan.snapshot)
        val otherBytes = File(otherSnapshot, "payload").readBytes()
        val publicBytes = store.bytes.mapValues { it.value.copyOf() }
        val archived = File(root, "$archive/active.json").readBytes()
        assertTrue(snapshot.isDirectory)
        assertEquals(ImageReclaimed1010, action.reclaimDiscarded1020(archive, receipt))
        assertFalse(snapshot.exists())
        assertEquals(ImageReclaimed1010, action.reclaimDiscarded1020(archive, receipt))
        for ((uri, bytes) in publicBytes) assertArrayEquals(bytes, store.bytes[uri])
        assertArrayEquals(otherBytes, File(otherSnapshot, "payload").readBytes())
        assertArrayEquals(archived, File(root, "$archive/active.json").readBytes())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }

    @Test fun staleAndNonretiredAndPathAuthorityCannotDelete1020() {
        val bytes = File(snapshot, "payload").readBytes()
        assertTrue(action.reclaimDiscarded1020("../$archive", receipt) == ImageFailed1008)
        val unfinished = receipt.copy(phase = ImageJournalPhase1007.Completed)
        assertTrue(action.reclaimDiscarded1020(archive, unfinished) == ImageFailed1008)
        val ready = File(root, "$archive/ready")
        val readyBytes = ready.readBytes()
        ready.writeText("restore:" + "0".repeat(64))
        assertTrue(action.reclaimDiscarded1020(archive, receipt) == ImageFailed1008)
        ready.writeBytes(readyBytes)
        val other = receipt.copy(plan = receipt.plan.copy(snapshot = "1".repeat(32)))
        assertTrue(action.reclaimDiscarded1020(archive, other) == ImageFailed1008)
        assertArrayEquals(bytes, File(snapshot, "payload").readBytes())
    }

    @Test fun activeSnapshotAndBlockedJournalStopReclamation1020() {
        val journal = ImageJournal1007(scene.context)
        val active = receipt.copy(phase = ImageJournalPhase1007.Confirmed, imageUri = null, creditsUri = null)
        assertTrue(journal.create(active))
        assertTrue(action.reclaimDiscarded1020(archive, receipt) is ImagePending1008)
        File(root, "active.json.new").writeText("UNKNOWN1020")
        assertTrue(action.reclaimDiscarded1020(archive, receipt) is ImagePending1008)
        assertTrue(File(snapshot, "payload").isFile)
        assertEquals("UNKNOWN1020", File(root, "active.json.new").readText())
    }

    @Test fun changedLastSlotPreservesEveryEarlierFile1020() {
        val payload = File(snapshot, "payload").readBytes()
        File(snapshot, "insert-credits").appendText("CHANGED1020")
        assertTrue(action.reclaimDiscarded1020(archive, receipt) == ImageFailed1008)
        assertArrayEquals(payload, File(snapshot, "payload").readBytes())
        assertTrue(File(snapshot, "credits.json").isFile)
        assertTrue(File(snapshot, "insert-image").isFile)
    }

    @Test fun unknownEntryStopsAllDeletion1020() {
        File(snapshot, "unrelated1020").writeText("KEEP1020")
        assertTrue(action.reclaimDiscarded1020(archive, receipt) == ImageFailed1008)
        assertEquals("KEEP1020", File(snapshot, "unrelated1020").readText())
        assertTrue(File(snapshot, "payload").isFile)
        assertTrue(File(snapshot, "insert-credits").isFile)
    }

    @Test fun symlinkPayloadNeverTouchesItsTarget1020() {
        val outside = File(root, "canary1020")
        outside.writeText("TARGET1020")
        assertTrue(File(snapshot, "payload").delete())
        Os.symlink(outside.path, File(snapshot, "payload").path)
        assertTrue(action.reclaimDiscarded1020(archive, receipt) == ImageFailed1008)
        assertEquals("TARGET1020", outside.readText())
        assertTrue(File(snapshot, "credits.json").isFile)
    }

    @Test fun interruptedUnlinkIsExplicitlyRetryable1020() {
        val interrupted = ImageReclamation1010(scene.context) { step ->
            if (step == "payload") throw IOException("CUT1020")
        }
        assertTrue(interrupted.reclaimDiscarded1020(archive, receipt) == ImageFailed1008)
        assertFalse(File(snapshot, "payload").exists())
        assertTrue(File(snapshot, "credits.json").isFile)
        assertTrue(File(root, "$archive/active.json").isFile)
        assertEquals(ImageReclaimed1010, action.reclaimDiscarded1020(archive, receipt))
        assertFalse(snapshot.exists())
    }

    @Test fun changeAfterPreflightIsRecheckedBeforeUnlink1020() {
        val changed = ImageReclamation1010(scene.context) { step ->
            if (step == "verified") File(snapshot, "payload").writeText("NEW1020")
        }
        assertTrue(changed.reclaimDiscarded1020(archive, receipt) == ImageFailed1008)
        assertEquals("NEW1020", File(snapshot, "payload").readText())
        assertTrue(File(snapshot, "credits.json").isFile)
    }

    @Test fun archivedAuthorityCopiesAndReadyMustMatchWithoutInspectionWrites1020() {
        val group = File(root, archive)
        val files = listOf("record", "active.json", "ready").map { File(group, it) }
        val originals = files.associateWith { it.readBytes() }
        val dates = files.associateWith { it.lastModified() }
        assertTrue(ImageService1014(scene.context, store).inspect().archiveDetails!!.entries.single().reclaimable)
        for (file in files) {
            assertArrayEquals(originals[file], file.readBytes())
            assertEquals(dates[file], file.lastModified())
            file.appendText("CHANGED1020")
            assertFalse(ImageService1014(scene.context, store).inspect().archiveDetails!!.entries.single().reclaimable)
            assertEquals(ImageFailed1008, action.reclaimDiscarded1020(archive, receipt))
            assertTrue(File(snapshot, "payload").isFile)
            file.writeBytes(checkNotNull(originals[file]))
        }
        assertEquals(ImageFailed1008, action.reclaim(archive, receipt))
        assertTrue(snapshot.isDirectory)
    }

    @Test fun linkedArchiveReadyAndLiveIntentAndBusyCannotAuthorizeCleanup1020() {
        val ready = File(root, "$archive/ready")
        val original = ready.readBytes()
        val outside = File(root, "outside1020").apply { writeBytes(original) }
        check(ready.delete())
        Os.symlink(outside.path, ready.path)
        try {
            assertEquals(ImageFailed1008, action.reclaimDiscarded1020(archive, receipt))
            assertArrayEquals(original, outside.readBytes())
        } finally { java.nio.file.Files.delete(ready.toPath()) }
        ready.writeBytes(original)
        assertEquals(ImageFailed1008, action.reclaimDiscarded1020("active.json.discard", receipt))
        ImagePublicationLane1008.run(ImageJournal1007(scene.context)) {
            assertEquals(ImageBusy1008, action.reclaimDiscarded1020(archive, receipt))
            ImageReclaimed1010
        }
        assertTrue(File(snapshot, "payload").isFile)
    }
}
