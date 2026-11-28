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
class ImageReclamation1010Test {
    private lateinit var scene: ImageScene1008
    private lateinit var receipt: ImageJournalRecord1007
    private lateinit var archive: String
    private lateinit var store: ImageStoreFault1008
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val snapshot get() = File(root, "snapshot-" + receipt.plan.snapshot)
    private val action get() = ImageReclamation1010(scene.context)

    @Before fun ownReclamation1010() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-reclamation1010-mode"))
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        receipt = (ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImageSaved1008).record
        val maintenance = ImageMaintenance1009(scene.context)
        assertEquals(ImageRetired1009, maintenance.retire(receipt))
        archive = checkNotNull(maintenance.archives()).names.single()
    }
    @After fun releaseReclamation1010() { if (::scene.isInitialized) scene.close() }

    @Test fun completedCleanupKeepsPublicBytesAndArchiveAndIsIdempotent1010() {
        val publicBytes = store.bytes.mapValues { it.value.copyOf() }
        val archived = File(root, "$archive/active.json").readBytes()
        assertTrue(snapshot.isDirectory)
        assertEquals(ImageReclaimed1010, action.reclaim(archive, receipt))
        assertFalse(snapshot.exists())
        assertEquals(ImageReclaimed1010, action.reclaim(archive, receipt))
        for ((uri, bytes) in publicBytes) assertArrayEquals(bytes, store.bytes[uri])
        assertArrayEquals(archived, File(root, "$archive/active.json").readBytes())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }

    @Test fun staleAndNonretiredAndPathAuthorityCannotDelete1010() {
        val bytes = File(snapshot, "payload").readBytes()
        assertTrue(action.reclaim("../$archive", receipt) == ImageFailed1008)
        val unfinished = receipt.copy(phase = ImageJournalPhase1007.CreditsPublished)
        assertTrue(action.reclaim(archive, unfinished) == ImageFailed1008)
        val ready = File(root, "$archive/ready")
        ready.writeText("restore:" + "0".repeat(64))
        assertTrue(action.reclaim(archive, receipt) == ImageFailed1008)
        ready.writeText("retire")
        val other = receipt.copy(plan = receipt.plan.copy(snapshot = "1".repeat(32)))
        assertTrue(action.reclaim(archive, other) == ImageFailed1008)
        assertArrayEquals(bytes, File(snapshot, "payload").readBytes())
    }

    @Test fun activeSnapshotAndBlockedJournalStopReclamation1010() {
        val journal = ImageJournal1007(scene.context)
        val active = receipt.copy(phase = ImageJournalPhase1007.Confirmed, imageUri = null, creditsUri = null)
        assertTrue(journal.create(active))
        assertTrue(action.reclaim(archive, receipt) is ImagePending1008)
        File(root, "active.json.new").writeText("UNKNOWN1010")
        assertTrue(action.reclaim(archive, receipt) is ImagePending1008)
        assertTrue(File(snapshot, "payload").isFile)
        assertEquals("UNKNOWN1010", File(root, "active.json.new").readText())
    }

    @Test fun changedLastSlotPreservesEveryEarlierFile1010() {
        val payload = File(snapshot, "payload").readBytes()
        File(snapshot, "insert-credits").appendText("CHANGED1010")
        assertTrue(action.reclaim(archive, receipt) == ImageFailed1008)
        assertArrayEquals(payload, File(snapshot, "payload").readBytes())
        assertTrue(File(snapshot, "credits.json").isFile)
        assertTrue(File(snapshot, "insert-image").isFile)
    }

    @Test fun unknownEntryStopsAllDeletion1010() {
        File(snapshot, "unrelated1010").writeText("KEEP1010")
        assertTrue(action.reclaim(archive, receipt) == ImageFailed1008)
        assertEquals("KEEP1010", File(snapshot, "unrelated1010").readText())
        assertTrue(File(snapshot, "payload").isFile)
        assertTrue(File(snapshot, "insert-credits").isFile)
    }

    @Test fun symlinkPayloadNeverTouchesItsTarget1010() {
        val outside = File(root, "canary1010")
        outside.writeText("TARGET1010")
        assertTrue(File(snapshot, "payload").delete())
        Os.symlink(outside.path, File(snapshot, "payload").path)
        assertTrue(action.reclaim(archive, receipt) == ImageFailed1008)
        assertEquals("TARGET1010", outside.readText())
        assertTrue(File(snapshot, "credits.json").isFile)
    }

    @Test fun interruptedUnlinkIsExplicitlyRetryable1010() {
        val interrupted = ImageReclamation1010(scene.context) { step ->
            if (step == "payload") throw IOException("CUT1010")
        }
        assertTrue(interrupted.reclaim(archive, receipt) == ImageFailed1008)
        assertFalse(File(snapshot, "payload").exists())
        assertTrue(File(snapshot, "credits.json").isFile)
        assertTrue(File(root, "$archive/active.json").isFile)
        assertEquals(ImageReclaimed1010, action.reclaim(archive, receipt))
        assertFalse(snapshot.exists())
    }

    @Test fun changeAfterPreflightIsRecheckedBeforeUnlink1010() {
        val changed = ImageReclamation1010(scene.context) { step ->
            if (step == "verified") File(snapshot, "payload").writeText("NEW1010")
        }
        assertTrue(changed.reclaim(archive, receipt) == ImageFailed1008)
        assertEquals("NEW1010", File(snapshot, "payload").readText())
        assertTrue(File(snapshot, "credits.json").isFile)
    }
}
