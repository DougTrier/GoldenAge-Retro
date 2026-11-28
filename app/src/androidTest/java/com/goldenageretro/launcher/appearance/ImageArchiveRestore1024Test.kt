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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageArchiveRestore1024Test {
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var record: ImageJournalRecord1007
    private lateinit var archive: File
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val journal get() = ImageJournal1007(scene.context)
    private val maintenance get() = ImageMaintenance1009(scene.context)
    private val service get() = ImageService1014(scene.context, store)
    private val input get() = ImageInput1006("RestoreOwner1024", "", "", scene.look,
        LookScope955(setOf("backdrop.BOTH")))

    @Before fun ownRestore1024() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-archive-restore1024-mode"))
        scene = ImageScene1008()
        store = ImageStoreFault1008().apply { failImagePublication = true }
        assertFalse(ImagePublisher1008(scene.context, store).confirm(scene.ready()) is ImageSaved1008)
        record = (journal.read() as ImageJournalLoaded1007).record
        assertEquals(ImageJournalPhase1007.CreditsPublished, record.phase)
        assertEquals(ImageRecoveryPreserved1009,
            maintenance.preserveUnresolved(checkNotNull(maintenance.inspect()).token))
        archive = File(root, checkNotNull(maintenance.archives()).names.single())
    }

    @After fun releaseRestore1024() { if (::scene.isInitialized) scene.close() }

    private fun restore1024() = ImageArchiveRestore1024(scene.context).restore(archive.name, record)
    private fun files1024(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }

    @Test fun restoredPartialRequiresSeparateContinueAndReusesExactPublicItems1024() {
        val before = files1024(root)
        val public = store.bytes.mapValues { it.value.toList() }
        val rows = store.rows.toMap()
        val writes = store.writes
        val published = store.published.toList()
        assertEquals(ImageRestored1024, restore1024())
        assertEquals(ImageJournalLoaded1007(record), journal.read())
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertEquals(rows, store.rows)
        assertEquals(writes, store.writes)
        assertEquals(published, store.published)
        for ((path, state) in before) assertEquals(state, files1024(root)[path])
        store.failImagePublication = false
        val saved = ImagePublisher1008(scene.context, store).continueConfirmed(record) as ImageSaved1008
        assertEquals(record.imageUri, saved.record.imageUri)
        assertEquals(record.creditsUri, saved.record.creditsUri)
        assertEquals(rows.keys, store.rows.keys)
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertTrue(store.removed1011.isEmpty())
    }

    @Test fun changedReadyMixedSlotsAndLinksRefuseWithoutChangingCurrentOrSource1024() {
        val ready = File(archive, "ready")
        ready.writeText("restore:" + "0".repeat(64))
        var before = files1024(root)
        assertEquals(ImageFailed1008, restore1024())
        assertEquals(before, files1024(root))
        ready.writeText("retire")
        for (name in listOf("selected", "record", "active.json.new", "active.json.bak",
            "active.json.recovery", "active.json.discard")) {
            val conflict = File(archive, name).apply { writeText("KEEP1024") }
            before = files1024(root)
            assertEquals(ImageFailed1008, restore1024())
            assertEquals(before, files1024(root))
            assertTrue(conflict.delete())
        }
        val active = File(archive, "active.json")
        val original = active.readBytes()
        active.writeBytes(ImageJournalCodec1007.encode(record.copy(phase = ImageJournalPhase1007.CreditsInserted)))
        before = files1024(root)
        assertEquals(ImageFailed1008, restore1024())
        assertEquals(before, files1024(root))
        active.writeBytes(original)
        val held = File(archive, "held1024")
        assertTrue(active.renameTo(held))
        Os.symlink(held.path, active.path)
        before = files1024(root)
        assertEquals(ImageFailed1008, restore1024())
        assertEquals(before, files1024(root))
        assertEquals(ImageJournalMissing1007, journal.read())
    }

    @Test fun currentWorkEveryFenceAndBusyLaneRefuseWithoutClobbering1024() {
        for (name in listOf("active.json", "active.json.new", "active.json.bak",
            "active.json.recovery", "active.json.discard")) {
            val conflict = File(root, name).apply { writeBytes(ImageJournalCodec1007.encode(record)) }
            val before = files1024(root)
            assertEquals(ImageFailed1008, restore1024())
            assertEquals(before, files1024(root))
            assertTrue(conflict.delete())
        }
        val before = files1024(root)
        ImagePublicationLane1008.run(journal) {
            assertEquals(ImageBusy1008, restore1024())
            ImageRestored1024
        }
        assertEquals(before, files1024(root))
    }

    @Test fun copiedPreparedAndInstalledCutsRetainSourceAndRequireExplicitRecovery1024() {
        val before = files1024(archive)
        val public = store.bytes.mapValues { it.value.toList() }
        val published = store.published.toList()
        for (cut in listOf("copied", "prepared", "installed")) {
            val result = ImageArchiveRestore1024(scene.context) { if (it == cut) throw IOException("CUT1024") }
                .restore(archive.name, record)
            assertTrue(result is ImagePending1008)
            assertEquals(ImageJournalBlocked1007, journal.read())
            assertEquals(before, files1024(archive))
            assertEquals(public, store.bytes.mapValues { it.value.toList() })
            assertEquals(published, store.published)
            val view = checkNotNull(maintenance.inspect())
            val recovered = if (view.fenced) maintenance.resume() else maintenance.recover(view.token)
            assertTrue(recovered is ImageRecovered1009)
            assertEquals(ImageJournalLoaded1007(record), journal.read())
            assertEquals(ImageRecoveryPreserved1009,
                maintenance.preserveUnresolved(checkNotNull(maintenance.inspect()).token))
        }
        assertEquals(before, files1024(archive))
        assertTrue(store.removed1011.isEmpty())
    }

    @Test fun exactSelectionIsSingleUseAndStaleCallbacksCannotAcknowledgeAReopenedOwner1024() {
        val snapshot = service.inspect()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        assertTrue(entry.restorable1024)
        val owner = ImageOwner1013()
        lateinit var work: ImageWork1013
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val ticket = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(ticket, snapshot))
            val status = owner.view as ImageStatus1013
            assertNull(owner.operate(status, ImageOperation1013.RestoreArchive))
            assertNull(owner.operate(status, ImageOperation1013.RestoreArchive, entry.copy()))
            work = checkNotNull(owner.operate(status, ImageOperation1013.RestoreArchive, entry))
            assertNull(owner.operate(status, ImageOperation1013.RestoreArchive, entry))
            owner.dismiss()
            val next = checkNotNull(owner.open(input, inspectOnly = true))
            assertFalse(owner.inspected(next, snapshot))
        }
        assertEquals(ImageFailed1008, service.run(work.copy(archive = entry.copy())))
        assertEquals(ImageFailed1008, service.run(work.copy(operation = ImageOperation1013.Refresh)))
        assertEquals(ImageRestored1024, service.run(work))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val current = owner.view
            assertFalse(owner.finished(work, ImageRestored1024, service.inspect()))
            assertTrue(owner.view === current)
            owner.close()
        }
        assertEquals(ImageJournalLoaded1007(record), journal.read())
    }
}
