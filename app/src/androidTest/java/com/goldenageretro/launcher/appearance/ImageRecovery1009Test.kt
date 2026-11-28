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
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageRecovery1009Test {
    private lateinit var scene: ImageScene1008
    private lateinit var journal: ImageJournal1007
    private lateinit var maintenance: ImageMaintenance1009
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val base get() = File(root, "active.json")
    private val pending get() = File(root, "active.json.new")

    @Before fun ownRecovery1009() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-recovery1009-mode"))
        scene = ImageScene1008()
        journal = ImageJournal1007(scene.context)
        maintenance = ImageMaintenance1009(scene.context)
    }
    @After fun releaseRecovery1009() { if (::scene.isInitialized) scene.close() }

    @Test fun inspectionNeverCreatesARecoveryOrStartsPublication1009() {
        val before = checkNotNull(maintenance.inspect())
        assertEquals(before, maintenance.inspect())
        assertTrue(before.entries.isEmpty())
        assertFalse(before.fenced)
        assertFalse(root.exists())
        assertTrue(checkNotNull(maintenance.archives()).names.isEmpty())
        assertFalse(root.exists())
    }

    @Test fun recoverChoosesMostAdvancedCompatibleAndKeepsBothOriginals1009() {
        val first = create1009()
        val next = first.copy(phase = ImageJournalPhase1007.Staged)
        val original = base.readBytes()
        val newer = ImageJournalCodec1007.encode(next)
        pending.writeBytes(newer)
        assertEquals(ImageJournalBlocked1007, journal.read())
        val view = checkNotNull(maintenance.inspect())
        assertEquals(next, view.candidate())
        assertEquals(ImageRecovered1009(ImageJournalLoaded1007(next)), maintenance.recover(view.token))
        assertArrayEquals(ImageJournalCodec1007.encode(next), base.readBytes())
        val archive = archive1009()
        assertArrayEquals(original, File(archive, "active.json").readBytes())
        assertArrayEquals(newer, File(archive, "active.json.new").readBytes())
    }

    @Test fun staleSnapshotCannotMoveNewerEntries1009() {
        create1009()
        pending.writeText("BEFORE1009")
        val before = checkNotNull(maintenance.inspect())
        pending.writeText("AFTER1009")
        val bytes = base.readBytes()
        assertTrue(maintenance.recover(before.token) is ImagePending1008)
        assertArrayEquals(bytes, base.readBytes())
        assertEquals("AFTER1009", pending.readText())
        assertTrue(checkNotNull(maintenance.archives()).names.isEmpty())
    }

    @Test fun conflictingOperationsAndBindingsRemainBlocked1009() {
        val first = create1009()
        val other = imageRecord1008(scene.ready()).copy(phase = ImageJournalPhase1007.Staged)
        pending.writeBytes(ImageJournalCodec1007.encode(other))
        assertEquals(null, checkNotNull(maintenance.inspect()).candidate())
        val bytes = base.readBytes()
        assertTrue(maintenance.recover(checkNotNull(maintenance.inspect()).token) is ImagePending1008)
        assertArrayEquals(bytes, base.readBytes())
        val bound = first.copy(phase = ImageJournalPhase1007.ImageInserted, imageUri = item1009(1))
        base.writeBytes(ImageJournalCodec1007.encode(bound))
        pending.writeBytes(ImageJournalCodec1007.encode(bound.copy(imageUri = item1009(2))))
        assertEquals(null, checkNotNull(maintenance.inspect()).candidate())
        assertTrue(maintenance.recover(checkNotNull(maintenance.inspect()).token) is ImagePending1008)
        assertTrue(checkNotNull(maintenance.archives()).names.isEmpty())
    }

    @Test fun unknownSidecarIsPreservedBesideKnownRecoveredState1009() {
        val record = create1009()
        val unknown = byteArrayOf(0xc3.toByte(), 0x28, 0, 10)
        pending.writeBytes(unknown)
        assertEquals(ImageRecovered1009(ImageJournalLoaded1007(record)),
            maintenance.recover(checkNotNull(maintenance.inspect()).token))
        assertArrayEquals(unknown, File(archive1009(), "active.json.new").readBytes())
        assertEquals(ImageJournalLoaded1007(record), journal.read())
    }

    @Test fun interruptionAfterFirstMoveFencesUntilExplicitResume1009() {
        val record = create1009()
        val next = record.copy(phase = ImageJournalPhase1007.Staged)
        pending.writeBytes(ImageJournalCodec1007.encode(next))
        cut1009("active.json")
        assertEquals(ImageJournalBlocked1007, journal.read())
        assertFalse(journal.create(imageRecord1008(scene.ready())))
        assertEquals(ImageRecovered1009(ImageJournalLoaded1007(next)), maintenance.resume())
        assertEquals(1, checkNotNull(maintenance.archives()).names.size)
    }

    @Test fun interruptionAfterInstallResumesWithoutReplacingCurrentBytes1009() {
        val record = create1009()
        pending.writeBytes(ImageJournalCodec1007.encode(record.copy(phase = ImageJournalPhase1007.Staged)))
        cut1009("installed")
        val installed = base.readBytes()
        assertEquals(ImageJournalBlocked1007, journal.read())
        assertTrue(maintenance.resume() is ImageRecovered1009)
        assertArrayEquals(installed, base.readBytes())
        assertFalse(File(root, "active.json.recovery").exists())
    }

    @Test fun unreadyOrOpaqueFenceCanBePreservedWithoutFollowingIt1009() {
        val record = create1009()
        val target = File(scene.root, "outside-recovery-target").apply { writeText("KEEP1009") }
        val marker = File(root, "active.json.recovery")
        Os.symlink(target.path, marker.path)
        assertEquals(ImageJournalBlocked1007, journal.read())
        assertEquals(ImageRecoveryPreserved1009, maintenance.preserveUnready(checkNotNull(maintenance.inspect()).token))
        assertEquals("KEEP1009", target.readText())
        assertTrue(Files.isSymbolicLink(archive1009().toPath()))
        assertEquals(ImageJournalLoaded1007(record), journal.read())
    }

    @Test fun completedRetirementPreservesExportsAndAllowsAnotherConfirmation1009() {
        val store = ImageStoreFault1008()
        val publisher = ImagePublisher1008(scene.context, store)
        val saved = publisher.confirm(scene.ready()) as ImageSaved1008
        val original = store.bytes.mapValues { it.value.copyOf() }
        assertEquals(ImageRetired1009, maintenance.retire(saved.record))
        assertEquals(ImageJournalMissing1007, journal.read())
        original.forEach { (uri, bytes) -> assertArrayEquals(bytes, store.bytes[uri]) }
        assertEquals(2, store.rows.size)
        assertTrue(store.rows.values.none { it.pending })
        assertTrue(ImagePublisher1008(scene.context, store).confirm(scene.ready()) is ImageSaved1008)
        assertEquals(4, store.rows.size)
    }

    @Test fun unfinishedOrStaleRetirementNeverClearsAReceipt1009() {
        val record = create1009()
        val bytes = base.readBytes()
        assertTrue(maintenance.retire(record) is ImagePending1008)
        val completed = record.copy(phase = ImageJournalPhase1007.Completed,
            imageUri = item1009(1), creditsUri = item1009(2))
        assertTrue(maintenance.retire(completed) is ImagePending1008)
        assertArrayEquals(bytes, base.readBytes())
        assertEquals(ImageJournalLoaded1007(record), journal.read())
    }

    @Test fun maintenanceSharesThePublisherBusyLane1009() {
        create1009()
        val before = checkNotNull(maintenance.inspect())
        assertEquals(ImageBusy1008, ImagePublicationLane1008.run(journal) { maintenance.recover(before.token) })
        assertEquals(before, maintenance.inspect())
        assertTrue(checkNotNull(maintenance.archives()).names.isEmpty())
    }

    @Test fun whollyUnreadableStateIsKeptOnExplicitPreserve1009() {
        check(root.mkdir())
        val unknown = "UNREADABLE1009".toByteArray()
        base.writeBytes(unknown)
        pending.writeBytes(byteArrayOf(0, 1, 2))
        val view = checkNotNull(maintenance.inspect())
        assertEquals(null, view.candidate())
        assertTrue(maintenance.recover(view.token) is ImagePending1008)
        assertEquals(ImageRecoveryPreserved1009, maintenance.preserveUnresolved(view.token))
        assertEquals(ImageJournalMissing1007, journal.read())
        val archive = archive1009()
        assertArrayEquals(unknown, File(archive, "active.json").readBytes())
        assertArrayEquals(byteArrayOf(0, 1, 2), File(archive, "active.json.new").readBytes())
    }

    @Test fun interruptionBeforeResumeSyncPreservesOriginalSlots1009() {
        val record = create1009()
        pending.writeBytes(ImageJournalCodec1007.encode(record.copy(phase = ImageJournalPhase1007.Staged)))
        val original = base.readBytes()
        val newer = pending.readBytes()
        cut1009("before-resume-seal")
        assertEquals(ImageJournalBlocked1007, journal.read())
        assertArrayEquals(original, base.readBytes())
        assertArrayEquals(newer, pending.readBytes())
        assertTrue(checkNotNull(maintenance.archives()).names.isEmpty())
        assertTrue(maintenance.resume() is ImageRecovered1009)
    }

    @Test fun damagedReadyKeepsWholeNamespaceVisibleWithoutInterpretingIt1009() {
        create1009()
        val original = base.readBytes()
        val marker = File(root, "active.json.recovery").apply { check(mkdir()) }
        File(marker, "ready").writeText("UNKNOWN1009")
        assertEquals(ImageJournalBlocked1007, journal.read())
        val view = checkNotNull(maintenance.inspect())
        assertEquals(ImageRecoveryPreserved1009, maintenance.preserveUnready(view.token))
        assertEquals(ImageJournalMissing1007, journal.read())
        val kept = File(scene.context.noBackupFilesDir, checkNotNull(maintenance.archives()).namespaces.single())
        assertArrayEquals(original, File(kept, "active.json").readBytes())
        assertEquals("UNKNOWN1009", File(kept, "active.json.recovery/ready").readText())
        assertTrue(checkNotNull(maintenance.archives()).names.isEmpty())
    }

    private fun create1009(): ImageJournalRecord1007 = imageRecord1008(scene.ready()).also {
        assertTrue(journal.create(it))
    }
    private fun cut1009(point: String) {
        val token = checkNotNull(maintenance.inspect()).token
        val protocol = ImageRecovery1009(scene.context.noBackupFilesDir) {
            if (it == point) throw IOException("cut1009")
        }
        try { protocol.recover(token); fail("interruption1009 not raised") }
        catch (expected: IOException) { assertEquals("cut1009", expected.message) }
    }
    private fun archive1009(): File {
        val archives = checkNotNull(maintenance.archives())
        assertFalse(archives.truncated)
        return File(root, archives.names.single())
    }
    private fun item1009(id: Long) = "content://media/external_primary/downloads/$id"
}
