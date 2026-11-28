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
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageDiscard1011Test {
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var record: ImageJournalRecord1007
    private val journal get() = ImageJournal1007(scene.context)
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val marker get() = File(root, "active.json.discard")
    private val action get() = ImageDiscard1011(scene.context, store)

    @Before fun ownDiscard1011() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-discard1011-mode"))
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        store.beforePublish = { throw IOException("HOLD1011") }
        val result = ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImagePending1008
        record = (result.observed as ImageJournalLoaded1007).record
        assertEquals(ImageJournalPhase1007.CreditsInserted, record.phase)
        assertEquals(2, store.rows.size)
        assertTrue(store.rows.values.all { it.pending })
        store.beforePublish = null
    }
    @After fun releaseDiscard1011() { if (::scene.isInitialized) scene.close() }

    @Test fun pendingPairIsRemovedAndReceiptArchiveStaysVisible1011() {
        val outcome = action.discard(record) as ImageDiscarded1011
        assertTrue(store.rows.isEmpty())
        assertEquals(listOf(record.imageUri, record.creditsUri), store.removed1011)
        assertEquals(ImageJournalMissing1007, journal.read())
        val archives = checkNotNull(ImageMaintenance1009(scene.context).archives())
        assertEquals(listOf(outcome.archive), archives.discarded)
        assertArrayEquals(ImageJournalCodec1007.encode(record),
            File(File(root, outcome.archive), "active.json").readBytes())
        assertTrue(File(root, "snapshot-" + record.plan.snapshot).isDirectory)
        assertTrue(ImagePublisher1008(scene.context, store).confirm(scene.ready()) is ImageSaved1008)
    }

    @Test fun cutAfterFirstRemovalResumesFixedIdsWithoutReinsertion1011() {
        val cut = ImageDiscard1011(scene.context, store) { step ->
            if (step == "image-removed") throw IOException("CUT1011")
        }
        assertTrue(cut.discard(record) is ImagePending1008)
        assertEquals(ImageJournalBlocked1007, journal.read())
        assertEquals(listOf(record.imageUri), store.removed1011)
        assertTrue(ImagePublisher1008(scene.context, store).continueConfirmed(record) is ImagePending1008)
        assertEquals(1, store.rows.size)
        assertTrue(action.discard(record) is ImageDiscarded1011)
        assertEquals(listOf(record.imageUri, record.creditsUri), store.removed1011)
    }

    @Test fun insertedBeforeUriReceiptIsBoundInDurableRemovalIntent1011() {
        record = record.copy(phase = ImageJournalPhase1007.ImageInserted, creditsUri = null)
        File(root, "active.json").writeBytes(ImageJournalCodec1007.encode(record))
        assertTrue(action.discard(record) is ImageDiscarded1011)
        assertEquals(2, store.removed1011.size)
        assertTrue(store.rows.isEmpty())
    }

    @Test fun noInsertionIntentNeverAuthorizesAnExistingCollision1011() {
        val credits = checkNotNull(record.creditsUri)
        val original = checkNotNull(store.bytes[credits]).copyOf()
        val snapshot = File(root, "snapshot-" + record.plan.snapshot)
        assertTrue(File(snapshot, "insert-credits").delete())
        record = record.copy(phase = ImageJournalPhase1007.ImageInserted, creditsUri = null)
        File(root, "active.json").writeBytes(ImageJournalCodec1007.encode(record))
        assertTrue(action.discard(record) is ImagePending1008)
        assertFalse(marker.exists())
        assertTrue(store.removed1011.isEmpty())
        assertArrayEquals(original, store.bytes[credits])
        assertEquals(2, store.rows.size)
        store.rows.remove(credits)
        Files.move(snapshot.toPath(), File(root, "kept-snapshot1011").toPath())
        assertTrue(action.discard(record) is ImagePending1008)
        assertFalse(marker.exists())
        assertTrue(store.removed1011.isEmpty())
    }

    @Test fun renamedUnboundInsertRemainsUnresolvedBeforeAnyRemoval1011() {
        val credits = checkNotNull(record.creditsUri)
        store.rows[credits] = checkNotNull(store.rows[credits]).copy(name = "RENAMED1011.json")
        record = record.copy(phase = ImageJournalPhase1007.ImageInserted, creditsUri = null)
        File(root, "active.json").writeBytes(ImageJournalCodec1007.encode(record))
        assertTrue(action.discard(record) is ImagePending1008)
        assertFalse(marker.exists())
        assertTrue(store.removed1011.isEmpty())
        assertEquals(2, store.rows.size)
    }

    @Test fun publishedForeignAndChangedTargetsStopWholePreflight1011() {
        val credits = checkNotNull(record.creditsUri)
        val original = checkNotNull(store.rows[credits])
        val body = checkNotNull(store.bytes[credits]).copyOf()
        for (changed in listOf(original.copy(pending = false), original.copy(owner = "foreign1011"),
            original.copy(name = "CHANGED1011.json"), original.copy(folder = "Download/Other1011/"))) {
            store.rows[credits] = changed
            assertTrue(action.discard(record) is ImagePending1008)
            assertFalse(marker.exists())
            assertTrue(store.removed1011.isEmpty())
            assertArrayEquals(body, store.bytes[credits])
        }
        store.rows[credits] = original
    }

    @Test fun mutationAtDeleteBoundaryIsRefusedAndBytesArePreserved1011() {
        val image = checkNotNull(record.imageUri)
        val original = checkNotNull(store.rows[image])
        val body = checkNotNull(store.bytes[image]).copyOf()
        store.beforeRemove1011 = { uri -> store.rows[uri] = original.copy(pending = false) }
        assertTrue(action.discard(record) is ImagePending1008)
        assertEquals(ImageJournalBlocked1007, journal.read())
        assertTrue(store.removed1011.isEmpty())
        assertArrayEquals(body, store.bytes[image])
        store.beforeRemove1011 = null
        assertTrue(action.discard(record) is ImagePending1008)
        assertTrue(store.removed1011.isEmpty())
    }

    @Test fun staleCompletedAndBusyOperationsCannotStartRemoval1011() {
        val stale = record.copy(plan = record.plan.copy(snapshot = "1".repeat(32)))
        assertTrue(action.discard(stale) is ImagePending1008)
        assertTrue(action.discard(record.copy(phase = ImageJournalPhase1007.Completed)) is ImagePending1008)
        assertEquals(ImageBusy1008, ImagePublicationLane1008.run(journal) { action.discard(record) })
        assertFalse(marker.exists())
        assertTrue(store.removed1011.isEmpty())
    }

    @Test fun unreadyAndCorruptRemovalIntentCanBePreservedIntact1011() {
        val cut = ImageDiscard1011(scene.context, store) { step ->
            if (step == "before-ready") throw IOException("CUT1011")
        }
        assertTrue(cut.discard(record) is ImagePending1008)
        assertFalse(File(marker, "ready").exists())
        assertTrue(action.discard(record) is ImagePending1008)
        File(marker, "ready").writeText("UNKNOWN1011")
        assertTrue(action.discard(record) is ImagePending1008)
        val view = checkNotNull(ImageMaintenance1009(scene.context).inspect())
        assertTrue(view.fenced)
        assertTrue(ImageMaintenance1009(scene.context).recover(view.token) is ImagePending1008)
        assertEquals(ImageRecoveryPreserved1009, action.preserveInterrupted(view.token))
        val namespace = checkNotNull(ImageMaintenance1009(scene.context).archives()).namespaces.single()
        assertEquals("UNKNOWN1011", File(scene.context.noBackupFilesDir,
            "$namespace/active.json.discard/ready").readText())
        assertTrue(store.removed1011.isEmpty())
        assertEquals(2, store.rows.size)
    }

    @Test fun cutAfterReceiptMoveFinishesWithoutAnotherProviderMutation1011() {
        val cut = ImageDiscard1011(scene.context, store) { step ->
            if (step == "receipt-moved") throw IOException("CUT1011")
        }
        assertTrue(cut.discard(record) is ImagePending1008)
        assertEquals(ImageJournalBlocked1007, journal.read())
        assertFalse(File(root, "active.json").exists())
        assertTrue(File(marker, "active.json").isFile)
        assertTrue(action.discard(record) is ImageDiscarded1011)
        assertEquals(2, store.removed1011.size)
        assertEquals(ImageJournalMissing1007, journal.read())
    }
}
