/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-11.05 (baseline 650): a backup is staged and checked whole before anything changes, so this only reads. T36 and
 * T41 (INV-36, INV-41) a coherent backup stages with its sections and counts; T37 (INV-37) a newer, damaged, foreign or
 * truncated one is refused without a change; T39 (INV-39) it is read as a document stream; T48 (INV-48) traversal,
 * absolute, duplicate and oversized entries are refused. Restoring into the app's real stores is the final phase's, on
 * a disposable emulator.
 */
@RunWith(AndroidJUnit4::class)
class BackupStageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
    }.toByteArray()

    private fun backup(schema: Int = 1, format: String = "goldenage-backup", tamper: Boolean = false,
        extra: List<Pair<String, ByteArray>> = emptyList()): ByteArray {
        val favorites = JSONArray().put(JSONObject().put("platform", "gb").put("title", "Tetris").put("file", "Tetris.gb"))
            .toString().toByteArray()
        val picture = byteArrayOf(1, 2, 3)
        val sections = JSONObject().put(BackupSection.FAVORITES.name, JSONObject().put("file", BackupSection.FAVORITES.file)
            .put("sha256", Backups.sha256(favorites)).put("count", 1))
        val manifest = JSONObject().put("format", format).put("schemaVersion", schema).put("minimumFeatureVersion", 1)
            .put("appVersion", "test").put("created", 1L).put("sections", sections)
        val body = if (tamper) favorites.copyOf().also { it[0] = '{'.code.toByte() } else favorites
        return zip(listOf("manifest.json" to manifest.toString().toByteArray(), BackupSection.FAVORITES.file to body,
            "pictures/" + Backups.sha256(picture) to picture, "pictures/" + "0".repeat(64) to picture) + extra)
    }

    private fun stage(bytes: ByteArray) = Backups.stage(ByteArrayInputStream(bytes))

    @Test fun aCoherentBackupStagesWithItsSectionsCountsAndOnlyVerifiedPictures() {
        val (staged, refusal) = stage(backup())
        assertNull(refusal)
        assertNotNull(staged)
        assertEquals(setOf(BackupSection.FAVORITES), staged!!.sections.keys)
        assertEquals(1, staged.counts[BackupSection.FAVORITES])
        assertEquals("a picture whose bytes are not its name is dropped", 1, staged.pictures.size)
    }

    @Test fun aNewerDamagedForeignOrTruncatedBackupIsRefused() {
        assertEquals(BackupRefusal.Newer, stage(backup(schema = 2)).second)
        assertEquals(BackupRefusal.Damaged, stage(backup(tamper = true)).second)
        assertEquals(BackupRefusal.NotABackup, stage(backup(format = "something-else")).second)
        assertEquals(BackupRefusal.NotABackup, stage(zip(listOf("readme.txt" to "hi".toByteArray()))).second)
        val whole = backup()
        // Cut inside the entries' own data, before the zip's index: a cut that removes only the index leaves every entry
        // whole and hash-checked, which is a complete backup (baseline 663; the halfway cut landed there on API 30).
        val index = (0 until whole.size - 3).first { whole[it] == 0x50.toByte() && whole[it + 1] == 0x4b.toByte() &&
            whole[it + 2] == 0x01.toByte() && whole[it + 3] == 0x02.toByte() }
        val cut = File(context.cacheDir, "backup-cut-${UUID.randomUUID()}.zip").apply { writeBytes(whole.copyOf(index / 2)) }
        try {
            assertNotNull("a truncated file never stages", Backups.stage(context, Uri.fromFile(cut)).second)
        } finally { cut.delete() }
    }

    @Test fun traversalAbsoluteDuplicateAndEmptyNamesAreUnsafe() {
        for (name in listOf("../escape.txt", "/absolute.txt", "a/../../b", "folder\\file", "a//b")) {
            assertEquals(name, BackupRefusal.Unsafe, stage(backup(extra = listOf(name to byteArrayOf(1)))).second)
        }
    }

    @Test fun anEntryThatInflatesPastItsBoundIsRefusedWithoutHoldingIt() {
        val bomb = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("manifest.json"))
                val zeros = ByteArray(1024 * 1024)
                repeat(65) { z.write(zeros) }
                z.closeEntry()
            }
        }.toByteArray()
        assertEquals(BackupRefusal.TooLarge, stage(bomb).second)
    }

    @Test fun aBackupIsReadAsADocumentStream() {
        val file = File(context.cacheDir, "backup-${UUID.randomUUID()}.zip").apply { writeBytes(backup()) }
        try {
            assertNull(Backups.stage(context, Uri.fromFile(file)).second)
            assertEquals(BackupRefusal.NotABackup, Backups.stage(context, Uri.parse("content://nobody.here/backup.zip")).second)
        } finally { file.delete() }
    }
}
