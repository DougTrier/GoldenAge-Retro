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
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageNamespaceResume1026Test {
    private lateinit var fixture: ImageNamespaceScene1026
    @Before fun ownResume1026() { fixture = ImageNamespaceScene1026() }
    @After fun releaseResume1026() { if (::fixture.isInitialized) fixture.close() }

    @Test fun durableCutsResumeExactStatusAndKeepAnEmptyInterruptedPayload1026() {
        val before = fixture.files1026()
        val rows = fixture.store.rows.toMap()
        var partialTime = 0L
        for (cut in listOf("namespace-prepared", "namespace-created:payload", "namespace-copied:credits.json",
            "namespace-snapshot-installed", "namespace-ready", "namespace-journal:installed")) {
            val result = fixture.restore1026 { point ->
                if (point == cut) {
                    if (point == "namespace-created:payload")
                        partialTime = File(fixture.marker, "namespace-snapshot/payload").lastModified()
                    throw IOException("CUT1026 " + cut)
                }
            }
            assertTrue(result is ImagePending1008)
            assertEquals(ImageJournalBlocked1007, fixture.journal.read())
            assertTrue(fixture.maintenance.resume() is ImageRecovered1009)
            val restored = fixture.current1026()
            assertEquals(fixture.record.copy(plan = fixture.record.plan.copy(snapshot = restored.plan.snapshot)),
                restored)
            assertEquals(ImageRecoveryPreserved1009,
                fixture.maintenance.preserveUnresolved(checkNotNull(fixture.maintenance.inspect()).token))
        }
        assertTrue(fixture.restore1026 { if (it == "namespace-snapshot-installed") throw IOException("CUT1026") }
            is ImagePending1008)
        val spaceBlocked = fixture.files1026(fixture.root)
        assertTrue(fixture.resumeWithSpace1026 { 0L } is ImagePending1008)
        assertEquals(spaceBlocked, fixture.files1026(fixture.root))
        assertFalse(File(fixture.marker, "ready").exists())
        assertTrue(fixture.maintenance.resume() is ImageRecovered1009)
        val kept = fixture.root.walkTopDown().filter { it.isFile && it.name.startsWith("kept-payload-") }.toList()
        assertEquals(1, kept.size)
        assertEquals(0, kept.single().readBytes().size)
        assertEquals(partialTime, kept.single().lastModified())
        assertEquals(before, fixture.files1026())
        assertEquals(rows, fixture.store.rows)
        assertTrue(fixture.store.published.isEmpty())
    }

    @Test fun targetCollisionIsKeptAndExplicitPreservationAllowsFreshSelection1026() {
        val before = fixture.files1026()
        lateinit var collision: File
        val result = fixture.restore1026 { point ->
            if (point == "namespace-before-snapshot-install") {
                val intent = imageNamespaceIntent1026(fixture.context.noBackupFilesDir, fixture.marker)
                collision = File(fixture.root, "snapshot-" + intent.target).apply { check(mkdir()) }
                File(collision, "unknown1026").writeText("KEEP1026 collision")
            }
        }
        assertTrue(result is ImagePending1008)
        val conflicted = fixture.files1026(collision)
        assertTrue(fixture.maintenance.resume() is ImagePending1008)
        assertEquals(conflicted, fixture.files1026(collision))
        assertEquals(ImageRecoveryPreserved1009,
            fixture.maintenance.preserveUnready(checkNotNull(fixture.maintenance.inspect()).token))
        assertEquals(ImageJournalMissing1007, fixture.journal.read())
        assertEquals(ImageNamespaceRestored1026, fixture.restore1026())
        assertEquals(conflicted, fixture.files1026(collision))
        assertEquals(before, fixture.files1026())
    }

    @Test fun changedSourceAndMalformedImportControlNeverFallBackToLegacyReady1026() {
        assertTrue(fixture.restore1026 { if (it == "namespace-prepared") throw IOException("CUT1026") }
            is ImagePending1008)
        val source = File(fixture.archive, "active.json")
        val original = source.readBytes()
        source.writeBytes(ImageJournalCodec1007.encode(fixture.candidates.getValue("active.json.new")))
        val changed = fixture.files1026()
        assertTrue(fixture.maintenance.resume() is ImagePending1008)
        assertEquals(changed, fixture.files1026())
        source.writeBytes(original)
        val intent = imageNamespaceIntent1026(fixture.context.noBackupFilesDir, fixture.marker)
        File(fixture.marker, "ready").writeText("restore:" +
            imageRecoveryHash1009(ImageJournalCodec1007.encode(intent.derived)))
        File(fixture.marker, IMAGE_NAMESPACE_BINDING1026).writeText("BROKEN1026")
        val before = fixture.files1026(fixture.root)
        assertTrue(fixture.maintenance.resume() is ImagePending1008)
        assertEquals(before, fixture.files1026(fixture.root))
        assertFalse(File(fixture.root, "active.json").exists())
        assertEquals(ImageJournalBlocked1007, fixture.journal.read())
    }

    @Test fun missingSnapshotWithUnboundUrisRefusesButConfirmedBackupCanRegenerateLater1026() {
        val snapshot = File(fixture.archive, "snapshot-" + fixture.record.plan.snapshot)
        val held = File(fixture.archive, "held-snapshot1026")
        assertTrue(snapshot.renameTo(held))
        val before = fixture.files1026()
        assertEquals(ImageFailed1008, fixture.restore1026())
        assertFalse(fixture.root.exists())
        assertEquals(ImageNamespaceRestored1026, fixture.restore1026("active.json.bak"))
        val expected = fixture.candidates.getValue("active.json.bak")
        val restored = fixture.current1026()
        assertEquals(expected.copy(plan = expected.plan.copy(snapshot = restored.plan.snapshot)), restored)
        assertTrue(File(fixture.root, "snapshot-" + restored.plan.snapshot).isDirectory)
        assertEquals(before, fixture.files1026())
    }
}
