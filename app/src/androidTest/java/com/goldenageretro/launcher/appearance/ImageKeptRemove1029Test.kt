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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageKeptRemove1029Test {
    @Before fun operator1029() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-kept-fragment1029-mode"))
    }

    @Test fun allThreeLocationsAndUnreadyArchivedImportRemoveOnlyTheirReviewedPartial1029() {
        for (mode in listOf("root", "nested", "recovery", "early")) ImageKeptScene1029(mode).use { scene ->
            val roles = scene.choice().authority.namespaceIntent.keys
            val copies = roles.map { role -> if (role == "payload") scene.kept else
                File(scene.directory, "kept-$role-" + java.util.UUID.randomUUID()).apply { writeBytes(byteArrayOf()) }
            }
            var expected = scene.files()
            val public = scene.fixture.store.bytes.mapValues { it.value.toList() }
            val rows = scene.fixture.store.rows.toMap()
            val current = scene.fixture.journal.read()
            val choice = scene.choice()
            for (file in copies) {
                val selected = checkNotNull(scene.review().entries.single { it.name == file.name }.choice)
                assertEquals(ImageKeptRemoved1029, ImageKeptRemove1029(scene.context).remove(selected))
                expected = expected - file.relativeTo(scene.context.noBackupFilesDir).path
                assertEquals(expected, scene.files())
            }
            assertEquals(current, scene.fixture.journal.read())
            assertEquals(public, scene.fixture.store.bytes.mapValues { it.value.toList() })
            assertEquals(rows, scene.fixture.store.rows)
            assertTrue(scene.fixture.store.removed1011.isEmpty())
            assertTrue(scene.review().entries.isEmpty())
            assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context).remove(choice))
        }
    }

    @Test fun changedContentSizeAndReplacedFilesInvalidateTheExactObservation1029() =
        ImageKeptScene1029().use { scene ->
        scene.kept.writeBytes(byteArrayOf(1))
        val choice = scene.choice()
        scene.kept.writeBytes(byteArrayOf(2))
        val before = scene.files()
        assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context).remove(choice))
        assertEquals(before, scene.files())
        val newer = scene.choice()
        assertNotEquals(choice.file.hash, newer.file.hash)
        val other = File(scene.directory, "keep1029")
        assertTrue(scene.kept.renameTo(other))
        scene.kept.writeBytes(byteArrayOf(2))
        val replaced = scene.files()
        assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context).remove(newer))
        assertEquals(replaced, scene.files())
    }

    @Test fun malformedAuditMissingSelectedAndWrongReadyNeverAuthorizeRemoval1029() {
        for (mode in listOf("root", "early")) ImageKeptScene1029(mode).use { scene ->
            val choice = scene.choice()
            val binding = File(scene.directory, IMAGE_NAMESPACE_BINDING1026)
            val original = binding.readBytes()
            val malformed = listOf("not-an-integer", "2147483648", "-1", "16").map { mask ->
                original.toString(Charsets.US_ASCII).split('\n').toMutableList().apply { this[4] = mask }
                    .joinToString("\n").toByteArray()
            }
            for (bytes in malformed + listOf("bad".toByteArray())) {
                binding.writeBytes(bytes)
                val before = scene.files()
                assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context).remove(choice))
                assertEquals(before, scene.files())
            }
            binding.writeBytes(original)
            val control = File(scene.directory, if (mode == "early") "selected" else "ready")
            assertTrue(control.delete())
            val before = scene.files()
            assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context).remove(choice))
            assertEquals(before, scene.files())
        }
    }

    @Test fun unsafeNamesLinksDirectoriesAndOversizedCopiesAreNotSelectable1029() = ImageKeptScene1029().use { scene ->
        val choice = scene.choice()
        assertEquals(null, imageKeptRole1029("../" + scene.kept.name))
        val invalid = choice.copy(file = choice.file.copy(name = "namespace-source.json"))
        assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context).remove(invalid))
        val kept = File(scene.directory, "original1029")
        assertTrue(scene.kept.renameTo(kept))
        Os.symlink(kept.path, scene.kept.path)
        assertEquals(null, scene.review().entries.single().choice)
        assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context).remove(choice))
        assertTrue(scene.kept.delete())
        assertTrue(scene.kept.mkdir())
        assertEquals(null, scene.review().entries.single().choice)
        assertTrue(scene.kept.delete())
        scene.kept.writeBytes(ByteArray((choice.authority.namespaceIntent.source.plan.image.bytes + 1).toInt()))
        assertEquals(null, scene.review().entries.single().choice)
        assertEquals(0L, kept.length())
    }

    @Test fun lateDirectoryExchangeMetadataAndCurrentFenceKeepTheCopy1029() {
        for (cut in listOf("directory", "metadata", "fence")) ImageKeptScene1029().use { scene ->
            val choice = scene.choice()
            val remove = ImageKeptRemove1029(scene.context, checkpoint = {
                if (it == "verified") when (cut) {
                    "directory" -> {
                        assertTrue(scene.directory.renameTo(File(scene.directory.parentFile, "held1029")))
                        assertTrue(scene.directory.mkdir())
                    }
                    "metadata" -> File(scene.directory, "ready").writeText("changed1029")
                    else -> assertTrue(scene.fixture.marker.mkdir())
                }
            })
            assertEquals(ImageKeptUnfinished1029, remove.remove(choice))
            assertTrue(scene.files().keys.any { it.endsWith(scene.kept.name) })
        }
    }

    @Test fun failuresBeforeAndAfterUnlinkNeverAcknowledgeUnsyncedRemoval1029() {
        for (cut in listOf("verified", "unlinked")) ImageKeptScene1029().use { scene ->
            val choice = scene.choice()
            val remove = ImageKeptRemove1029(scene.context, checkpoint = {
                if (it == cut) throw IOException("CUT1029 $cut")
            })
            assertEquals(ImageKeptUnfinished1029, remove.remove(choice))
            assertEquals(cut == "verified", scene.kept.exists())
            if (scene.kept.exists()) assertEquals(ImageKeptRemoved1029,
                ImageKeptRemove1029(scene.context).remove(scene.choice()))
            else assertTrue(scene.review().entries.isEmpty())
        }
        ImageKeptScene1029().use { scene ->
            assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context,
                sync = { throw IOException("SYNC1029") }).remove(scene.choice()))
            assertFalse(scene.kept.exists())
            assertTrue(scene.review().entries.isEmpty())
        }
    }

    @Test fun busyLaneDoesNotQueueAndLiveMarkerCannotBecomeASelectedLocation1029() = ImageKeptScene1029().use { scene ->
        val before = scene.files()
        val choice = scene.choice()
        ImagePublicationLane1008.run(scene.fixture.journal) {
            assertEquals(ImageBusy1008, ImageKeptRemove1029(scene.context).remove(choice))
            ImageReclaimed1010
        }
        val live = choice.copy(location = ImageKeptLocation1029(null, "active.json.recovery"))
        assertEquals(ImageKeptUnfinished1029, ImageKeptRemove1029(scene.context).remove(live))
        assertEquals(before, scene.files())
    }
}
