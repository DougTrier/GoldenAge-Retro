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
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageNamespaceCleanup1028Test {
    private val extra = "active.json.preserved-00000000-0000-0000-0000-000000000028"

    private fun refuse(f: ImageNamespaceCleanupScene1028, action: () -> ImagePublication1008 = { f.reclaim1028() }) {
        val before = f.files1028()
        assertFalse(action() == ImageReclaimed1010)
        assertEquals(before, f.files1028())
        assertEquals(0, f.leases1028())
    }

    @Test fun completedSourceCleanupKeepsMetadataOtherSnapshotsSourceAndPublicBytes1028() {
        ImageNamespaceCleanupScene1028().use { f ->
            File(f.namespace, "unknown-note").writeText("KEEP1028")
            val before = f.files1028(f.namespace)
            val source = f.files1028(f.scene.root).filterKeys { !it.startsWith("no-backup") }
            val public = f.store.bytes.mapValues { it.value.toList() }
            assertEquals(ImageReclaimed1010, f.reclaim1028())
            assertEquals(ImageReclaimed1010, f.reclaim1028())
            val prefix = "snapshot-" + f.record.plan.snapshot + File.separator
            assertEquals(before.filterKeys { !it.startsWith(prefix) }, f.files1028(f.namespace))
            assertFalse(f.snapshot.exists())
            assertEquals(source, f.files1028(f.scene.root).filterKeys { !it.startsWith("no-backup") })
            assertEquals(public, f.store.bytes.mapValues { it.value.toList() })
            assertTrue(f.store.removed1011.isEmpty())
            assertEquals(ImageJournalMissing1007, f.journal.read())
            assertEquals(0, f.leases1028())
        }
    }

    @Test fun wrongSelectorsExpectedRecordsRetirementAndLinkedAuthorityRefuse1028() {
        ImageNamespaceCleanupScene1028().use { f ->
            val action = ImageNamespaceCleanup1028(f.context)
            for (selector in listOf("../" + f.selector, f.selector + "/extra", "active.json",
                f.receipt + "/active.json.bak", f.receipt + "/record")) {
                refuse(f) { action.reclaim(f.namespace.name, selector, f.record) }
            }
            refuse(f) { action.reclaim("../" + f.namespace.name, f.selector, f.record) }
            refuse(f) { action.reclaim(f.namespace.name, f.selector,
                f.record.copy(phase = ImageJournalPhase1007.CreditsInserted)) }
            val ready = File(f.namespace, f.receipt + "/ready")
            ready.writeText("restore:untrusted")
            refuse(f)
            assertTrue(ready.delete())
            Os.symlink(File(f.namespace, "active.json").path, ready.path)
            refuse(f)
        }
    }

    @Test fun rootAndEveryKnownUnfinishedSourceReferenceProtectTheirSnapshot1028() {
        val locations = listOf("active.json", "active.json.new", "active.json.bak",
            "active.json.recovery/selected", "active.json.recovery/namespace-source.json",
            "active.json.discard/record", extra + "/active.json", extra + "/selected")
        for (location in locations) ImageNamespaceCleanupScene1028().use { f ->
            val file = File(f.namespace, location)
            file.parentFile!!.mkdirs()
            file.writeBytes(ImageJournalCodec1007.encode(f.record.copy(phase = ImageJournalPhase1007.CreditsInserted)))
            refuse(f)
        }
        ImageNamespaceCleanupScene1028().use { f ->
            assertTrue(f.journal.create(f.record.copy(phase = ImageJournalPhase1007.Confirmed,
                imageUri = null, creditsUri = null)))
            refuse(f)
        }
        ImageNamespaceCleanupScene1028().use { f ->
            f.root.mkdir()
            File(f.root, "active.json.recovery").mkdir()
            refuse(f)
        }
    }

    @Test fun malformedEmptyLinkedGroupsAndUnreadableMetadataCannotClearReferences1028() {
        for (variant in 0..3) ImageNamespaceCleanupScene1028().use { f ->
            val child = File(f.namespace, extra)
            if (variant == 2) Os.symlink(f.snapshot.path, child.path) else {
                child.mkdir()
                if (variant == 1) File(child, "active.json").writeText("BROKEN1028")
                if (variant == 3) File(child, "selected").writeText("BROKEN1028")
            }
            refuse(f)
        }
        ImageNamespaceCleanupScene1028().use { f ->
            File(f.namespace, "active.json.preserved-invalid").mkdir()
            refuse(f)
        }
    }

    @Test fun changedUnknownLinkedAndDirectoryPayloadsArePreserved1028() {
        for (variant in 0..4) ImageNamespaceCleanupScene1028().use { f ->
            val payload = File(f.snapshot, "payload")
            when (variant) {
                0 -> payload.appendText("CHANGED1028")
                1 -> File(f.snapshot, "credits.json").writeText("CHANGED1028")
                2 -> File(f.snapshot, "unknown").writeText("KEEP1028")
                3 -> { assertTrue(payload.delete()); Os.symlink(File(f.snapshot, "credits.json").path, payload.path) }
                else -> { assertTrue(payload.delete()); assertTrue(payload.mkdir()) }
            }
            refuse(f)
        }
    }

    @Test fun exchangedTargetAndOuterNamespaceCannotRedirectRemoval1028() {
        for (outer in listOf(false, true)) ImageNamespaceCleanupScene1028().use { f ->
            var afterMutation = f.files1028()
            val result = f.reclaim1028 { stage -> if (stage == "verified") {
                val target = if (outer) f.namespace else f.snapshot
                assertTrue(target.renameTo(File(target.parentFile, "kept1028")))
                assertTrue(target.mkdir())
                File(target, "unknown").writeText("KEEP1028")
                afterMutation = f.files1028()
            } }
            assertFalse(result == ImageReclaimed1010)
            assertEquals(afterMutation, f.files1028())
            assertEquals(0, f.leases1028())
        }
    }

    @Test fun everyUnlinkCutRetainsReceiptAndResumesWithoutPublicOperations1028() {
        for (cut in listOf("verified", "payload", "credits.json", "insert-image", "insert-credits")) {
            ImageNamespaceCleanupScene1028().use { f ->
                val metadata = f.files1028(File(f.namespace, f.receipt))
                val public = f.store.bytes.mapValues { it.value.toList() }
                assertFalse(f.reclaim1028 { if (it == cut) throw IOException("Injected1028:" + cut) } ==
                    ImageReclaimed1010)
                assertEquals(metadata, f.files1028(File(f.namespace, f.receipt)))
                assertEquals(ImageReclaimed1010, f.reclaim1028())
                assertEquals(public, f.store.bytes.mapValues { it.value.toList() })
                assertTrue(f.store.removed1011.isEmpty())
                assertEquals(0, f.leases1028())
            }
        }
    }

    @Test fun lateMetadataPayloadAndReferenceChangesRefuseAndBusyLaneNeverQueues1028() {
        for (variant in 0..2) ImageNamespaceCleanupScene1028().use { f ->
            var afterMutation = f.files1028()
            assertFalse(f.reclaim1028 { if (it == "before:payload") {
                when (variant) {
                    0 -> File(f.namespace, f.receipt + "/ready").writeText("CHANGED1028")
                    1 -> File(f.snapshot, "credits.json").writeText("CHANGED1028")
                    else -> { check(f.journal.create(f.record.copy(phase = ImageJournalPhase1007.Confirmed,
                imageUri = null, creditsUri = null))) }
                }
                afterMutation = f.files1028()
            } } == ImageReclaimed1010)
            assertEquals(afterMutation, f.files1028())
            assertEquals(0, f.leases1028())
        }
        ImageNamespaceCleanupScene1028().use { f ->
            val before = f.files1028()
            ImagePublicationLane1008.run(f.journal) {
                assertEquals(ImageBusy1008, f.reclaim1028())
                ImageReclaimed1010
            }
            assertEquals(before, f.files1028())
            assertEquals(ImageReclaimed1010, f.reclaim1028())
        }
    }
}
