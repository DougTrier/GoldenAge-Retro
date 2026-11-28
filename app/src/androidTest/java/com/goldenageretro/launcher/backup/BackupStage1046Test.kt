/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1046 (Doug, Oct 25: "Make sure it does not break and stress tested.. no happy path"): hostile and oversized
 * archives are refused by name before anything changes, and a very large valid backup still stages whole and quickly.
 * Staging only reads; nothing here writes any store.
 */
@RunWith(AndroidJUnit4::class)
class BackupStage1046Test {
    private fun zip(entries: Sequence<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
    }.toByteArray()

    private fun manifest(sections: JSONObject) = JSONObject().put("format", "goldenage-backup").put("schemaVersion", 1)
        .put("minimumFeatureVersion", 1).put("appVersion", "stress").put("created", 1L).put("sections", sections)
        .toString().toByteArray()

    private fun section(kind: BackupSection, bytes: ByteArray, count: Int) =
        JSONObject().put(kind.name, JSONObject().put("file", kind.file).put("sha256", Backups.sha256(bytes)).put("count", count))

    private fun ref(index: Int) = JSONObject().put("platform", "gb").put("title", "Stress Game $index").put("file", "Stress $index.gb")

    @Test fun moreEntriesThanTheLimitAreRefusedAsTooLargeWithoutReadingThemAll() {
        val tiny = byteArrayOf(1)
        val archive = zip(sequenceOf("manifest.json" to manifest(JSONObject())) +
            (0..10_000).asSequence().map { "pictures/p$it" to tiny })
        val started = System.nanoTime()
        assertEquals(BackupRefusal.TooLarge, Backups.stage(ByteArrayInputStream(archive)).second)
        assertTrue("refused promptly", (System.nanoTime() - started) / 1_000_000 < 20_000)
    }

    @Test fun manySmallEntriesPastTheTotalAreRefusedEvenThoughEachFits() {
        val megabyte = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val archive = zip(sequenceOf("manifest.json" to manifest(JSONObject())) +
            (0 until 12).asSequence().map { "pictures/m$it" to megabyte })
        assertEquals(BackupRefusal.TooLarge, Backups.stage(ByteArrayInputStream(archive), limit = 8L * 1024 * 1024).second)
    }

    @Test fun invalidTextInsideASectionIsDamagedNeverACrash() {
        // Bytes that are not UTF-8, outside any JSON string, under a hash and count that match them.
        val broken = "[".toByteArray() + byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte(), 0xFE.toByte()) + "]".toByteArray()
        val archive = zip(sequenceOf("manifest.json" to manifest(section(BackupSection.FAVORITES, broken, 1)),
            BackupSection.FAVORITES.file to broken))
        val (staged, refusal) = Backups.stage(ByteArrayInputStream(archive))
        assertNull(staged)
        assertEquals(BackupRefusal.Damaged, refusal)
    }

    @Test fun aManifestWithAByteOrderMarkOrCutShortIsRefusedNeverACrash() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + manifest(JSONObject())
        val (bomStaged, bomRefusal) = Backups.stage(ByteArrayInputStream(zip(sequenceOf("manifest.json" to bom))))
        assertTrue("staged or refused by name, never thrown", (bomStaged == null) != (bomRefusal == null))
        val whole = manifest(JSONObject())
        val cut = whole.copyOf(whole.size / 2)
        assertEquals(BackupRefusal.NotABackup, Backups.stage(ByteArrayInputStream(zip(sequenceOf("manifest.json" to cut)))).second)
    }

    @Test fun aSectionCountThatDisagreesWithItsContentIsDamaged() {
        val favorites = JSONArray().put(ref(1)).put(ref(2)).toString().toByteArray()
        val archive = zip(sequenceOf("manifest.json" to manifest(section(BackupSection.FAVORITES, favorites, 3)),
            BackupSection.FAVORITES.file to favorites))
        assertEquals(BackupRefusal.Damaged, Backups.stage(ByteArrayInputStream(archive)).second)
    }

    @Test fun aVeryLargeValidBackupStagesWholeAndQuickly() {
        val favorites = JSONArray().apply { repeat(20_000) { put(ref(it)) } }.toString().toByteArray()
        val collections = JSONArray().apply {
            repeat(2_000) { c -> put(JSONObject().put("name", "Stress $c").put("position", c)
                .put("members", JSONArray().apply { repeat(10) { put(ref(c * 10 + it)) } })) }
        }.toString().toByteArray()
        val sections = section(BackupSection.FAVORITES, favorites, 20_000)
            .put(BackupSection.COLLECTIONS.name, section(BackupSection.COLLECTIONS, collections, 2_000)
                .getJSONObject(BackupSection.COLLECTIONS.name))
        val archive = zip(sequenceOf("manifest.json" to manifest(sections), BackupSection.FAVORITES.file to favorites,
            BackupSection.COLLECTIONS.file to collections))
        val started = System.nanoTime()
        val (staged, refusal) = Backups.stage(ByteArrayInputStream(archive))
        val millis = (System.nanoTime() - started) / 1_000_000
        assertNull(refusal)
        assertEquals(20_000, staged!!.counts[BackupSection.FAVORITES])
        assertEquals(2_000, staged.counts[BackupSection.COLLECTIONS])
        assertTrue("20,000 favorites and 2,000 collections staged in $millis ms", millis < 30_000)
    }

    /** Retained ZIP names consume staging memory even when their entry bodies are empty. */
    @Test fun entryNamesCountAgainstTheStagingMemoryBudget() {
        val archive = zip(sequenceOf("manifest.json" to manifest(JSONObject()), "n".repeat(600) to byteArrayOf()))
        val (tooLarge, refusal) = Backups.stage(ByteArrayInputStream(archive), limit = 1024)
        assertNull("entry names exceed the small staging budget", tooLarge)
        assertEquals(BackupRefusal.TooLarge, refusal)
        val (accepted, largerRefusal) = Backups.stage(ByteArrayInputStream(archive), limit = 4096)
        assertNotNull("a valid long ZIP name is accepted when it fits", accepted)
        assertNull(largerRefusal)
    }

}
