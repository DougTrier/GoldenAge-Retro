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
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImagePublisher1008Test {
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var publisher: ImagePublisher1008
    @Before fun ownPublisher1008() {
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        publisher = ImagePublisher1008(scene.context, store)
    }
    @After fun releasePublisher1008() { if (::scene.isInitialized) scene.close() }

    @Test fun originalAndCreditsPublishOnlyAfterDurableConfirmation1008() {
        val prepared = scene.ready()
        assertEquals(ImageJournalMissing1007, publisher.inspect())
        assertEquals(0, store.rows.size)
        store.afterInsert = { assertTrue(publisher.inspect() is ImageJournalLoaded1007) }
        val saved = publisher.confirm(prepared) as ImageSaved1008
        assertEquals(ImageJournalPhase1007.Completed, saved.record.phase)
        assertArrayEquals(scene.source, store.bytes[saved.record.imageUri])
        assertTrue(String(checkNotNull(store.bytes[saved.record.creditsUri])).contains("Protected1008"))
        assertEquals(listOf(saved.record.creditsUri, saved.record.imageUri), store.published)
        assertEquals(ImageJournalLoaded1007(saved.record), publisher.inspect())
    }

    @Test fun foreignInsertedRowsArePreservedWithoutOpening1008() {
        val prepared = scene.ready()
        store.afterInsert = { uri -> store.rows[uri] = checkNotNull(store.rows[uri]).copy(owner = "foreign") }
        assertTrue(publisher.confirm(prepared) is ImagePending1008)
        assertEquals(0, store.writes)
        assertEquals("foreign", store.rows.values.single().owner)
        assertEquals(0, store.published.size)
    }

    @Test fun collectionUriCannotBeWrittenOrAcknowledged1008() {
        store.insertResult = "content://media/external_primary/downloads"
        assertTrue(publisher.confirm(scene.ready()) is ImagePending1008)
        assertEquals(0, store.writes)
        assertEquals(0, store.published.size)
    }

    @Test fun initialFilenameCollisionNeverOverwrites1008() {
        val prepared = scene.ready()
        val uri = store.insert(ImageJournalArtifact1007(prepared.output.blob.name, prepared.output.blob.mime,
            prepared.output.blob.size, prepared.output.blob.sha256))
        val canary = "PREEXISTING1008".toByteArray()
        store.bytes[uri] = canary
        assertTrue(publisher.confirm(prepared) is ImagePending1008)
        assertArrayEquals(canary, store.bytes[uri])
        assertEquals(0, store.writes)
        assertEquals(1, store.rows.size)
        val pending = (publisher.inspect() as ImageJournalLoaded1007).record
        assertTrue("Existing collision must stay refused on Continue",
            publisher.continueConfirmed(pending) is ImagePending1008)
        assertArrayEquals(canary, store.bytes[uri])
        assertEquals(0, store.writes)
        assertEquals(1, store.rows.size)
    }

    @Test fun deniedAndPartialWritesNeverExposeEitherArtifact1008() {
        store.partialWrite = true
        val result = publisher.confirm(scene.ready()) as ImagePending1008
        assertEquals(0, store.published.size)
        assertEquals(ImageJournalPhase1007.ImageInserted, (result.observed as ImageJournalLoaded1007).record.phase)
        store.partialWrite = false
        store.denyWrite = true
        assertTrue(publisher.continueConfirmed((publisher.inspect() as ImageJournalLoaded1007).record)
            is ImagePending1008)
        assertEquals(0, store.published.size)
    }

    @Test fun dishonestPublicationFlagIsNotSaved1008() {
        store.dishonestPublish = true
        assertTrue(publisher.confirm(scene.ready()) is ImagePending1008)
        assertTrue(store.rows.values.all { it.pending })
        assertEquals(1, store.published.size)
    }

    @Test fun explicitContinueCompletesSameRowsAfterImagePublishFailure1008() {
        store.failImagePublication = true
        assertTrue(publisher.confirm(scene.ready(ImageMode1006.PngCopy)) is ImagePending1008)
        val pending = (publisher.inspect() as ImageJournalLoaded1007).record
        assertEquals(ImageJournalPhase1007.CreditsPublished, pending.phase)
        assertFalse(checkNotNull(store.row(checkNotNull(pending.creditsUri))).pending)
        val writes = store.writes
        store.failImagePublication = false
        assertTrue(publisher.continueConfirmed(pending) is ImageSaved1008)
        assertEquals(2, store.rows.size)
        assertEquals(writes, store.writes)
    }

    @Test fun changedPublishedBytesArePreservedOnContinue1008() {
        val saved = publisher.confirm(scene.ready()) as ImageSaved1008
        val changed = "USER_EDIT1008".toByteArray()
        store.bytes[checkNotNull(saved.record.imageUri)] = changed
        val writes = store.writes
        assertTrue(publisher.continueConfirmed(saved.record) is ImagePending1008)
        assertArrayEquals(changed, store.bytes[saved.record.imageUri])
        assertEquals(writes, store.writes)
    }

    @Test fun recursiveConfirmationIsBusyWithoutAnotherRow1008() {
        val other = scene.ready()
        var busy = 0
        store.afterInsert = { if (publisher.confirm(other) == ImageBusy1008) busy++ }
        assertTrue(publisher.confirm(scene.ready()) is ImageSaved1008)
        assertEquals(2, busy)
        assertEquals(2, store.rows.size)
    }

    @Test fun failedCompletedReceiptStaysPendingEvenWithBothPublic1008() {
        val directory = File(scene.context.noBackupFilesDir, "image-exports")
        store.beforePublish = { uri ->
            if (store.rows[uri]?.mime?.startsWith("image/") == true)
                File(directory, "active.json.new").writeText("RETAIN1008")
        }
        assertTrue(publisher.confirm(scene.ready()) is ImagePending1008)
        assertTrue(store.rows.values.none { it.pending })
        assertEquals(ImageJournalBlocked1007, publisher.inspect())
        assertEquals("RETAIN1008", File(directory, "active.json.new").readText())
    }

    @Test fun unboundPendingInsertResumesOnlyOnExplicitContinue1008() {
        val sidecar = File(scene.context.noBackupFilesDir, "image-exports/active.json.new")
        store.afterInsert = { sidecar.writeText("PRESERVE1008") }
        assertTrue(publisher.confirm(scene.ready()) is ImagePending1008)
        assertEquals(1, store.rows.size)
        assertEquals(0, store.writes)
        assertEquals("PRESERVE1008", sidecar.readText())
        check(sidecar.delete()) // Remove only this exact injected obstruction, not an unknown production journal.
        val pending = (publisher.inspect() as ImageJournalLoaded1007).record
        assertEquals(ImageJournalPhase1007.Staged, pending.phase)
        store.afterInsert = null
        assertEquals(1, store.rows.size)
        assertTrue(publisher.continueConfirmed(pending) is ImageSaved1008)
        assertEquals(2, store.rows.size)
    }

    @Test fun renamedUnboundInsertCannotCreateAnotherRowOnRetry1008() {
        store.afterInsert = { uri -> store.rows[uri] = checkNotNull(store.rows[uri]).copy(name = "RENAMED1008") }
        assertTrue(publisher.confirm(scene.ready()) is ImagePending1008)
        assertEquals(1, store.rows.size)
        val pending = (publisher.inspect() as ImageJournalLoaded1007).record
        assertTrue(publisher.continueConfirmed(pending) is ImagePending1008)
        assertEquals(1, store.rows.size)
        assertEquals("RENAMED1008", store.rows.values.single().name)
        assertEquals(0, store.writes)
    }
}
