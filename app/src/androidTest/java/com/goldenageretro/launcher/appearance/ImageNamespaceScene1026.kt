/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Generated proof-only data; credits insertion happened but its URI was not yet journaled. */
internal class ImageNamespaceScene1026 : AutoCloseable {
    val scene = ImageScene1008()
    val context get() = scene.context
    val root get() = File(context.noBackupFilesDir, "image-exports")
    val marker get() = File(root, "active.json.recovery")
    val journal get() = ImageJournal1007(context)
    val maintenance get() = ImageMaintenance1009(context)
    val store = ImageStoreFault1008()
    val record: ImageJournalRecord1007
    val archive: File
    val candidates: Map<String, ImageJournalRecord1007>

    init {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-namespace-restore1026-mode"))
        store.afterInsert = { if (store.rows.size == 2) throw IOException("CUT1026 credits URI") }
        assertTrue(ImagePublisher1008(context, store).confirm(scene.ready()) is ImagePending1008)
        record = (journal.read() as ImageJournalLoaded1007).record
        assertEquals(ImageJournalPhase1007.ImageInserted, record.phase)
        store.afterInsert = null
        val backup = imageRecord1008(scene.ready())
        val older = record.copy(phase = ImageJournalPhase1007.Staged, imageUri = null)
        val newer = record.copy(phase = ImageJournalPhase1007.CreditsInserted, creditsUri = store.rows.keys.last())
        File(root, "active.json.new").writeBytes(ImageJournalCodec1007.encode(older))
        File(root, "active.json.bak").writeBytes(ImageJournalCodec1007.encode(backup))
        check(marker.mkdir())
        File(marker, "ready").writeText("UNKNOWN1026")
        File(marker, "selected").writeBytes(ImageJournalCodec1007.encode(newer))
        File(root, "unknown1026").writeText("KEEP1026")
        assertEquals(ImageRecoveryPreserved1009,
            maintenance.preserveUnready(checkNotNull(maintenance.inspect()).token))
        archive = File(context.noBackupFilesDir, checkNotNull(maintenance.archives()).namespaces.single())
        candidates = linkedMapOf("active.json" to record, "active.json.new" to older,
            "active.json.bak" to backup, "selected" to newer)
    }

    fun restore1026(slot: String = "active.json", available: () -> Long = { Long.MAX_VALUE },
        checkpoint: (String) -> Unit = {}) = ImageNamespaceRestore1026(context, available, checkpoint)
        .restore(archive.name, slot, candidates.getValue(slot))

    fun files1026(directory: File = archive) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }

    fun current1026() = (journal.read() as ImageJournalLoaded1007).record

    fun resumeWithSpace1026(available: () -> Long): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        synchronized(ImageJournal1007.lock1007) {
            val resumed = imageGuard1014(false) {
                ImageNamespaceImport1026(context.noBackupFilesDir, context.packageName, available).resume()
            }
            if (resumed) ImageNamespaceRestored1026 else ImagePending1008(journal.read())
        }
    }

    override fun close() { scene.close() }
}
