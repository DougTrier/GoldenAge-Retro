/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameEdits
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Baseline 1074, on real files in the app's own storage: a game's hand edits travel in a backup with the cover's bytes
 * and come back on another device's copy of the game (INV-688); a restore sets only what it names; nothing from a backup
 * is trusted as it is, and what could not come back is counted, never dropped silently (INV-689); staging refuses an
 * edits section of any other shape.
 */
@RunWith(AndroidJUnit4::class)
class GameEditsBackup1074Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val ids = mutableListOf<String>()
    private fun game(): String = UUID.randomUUID().toString().also { ids += it }
    private val ref = GameRef("gc", "Edit Backup Game", "Edit Backup Game (USA).iso")

    @After fun clean() { ids.forEach { GameEdits.folder(app, it).deleteRecursively() } }

    /**
     * Codex release re-audit 19, finding 19-01: a picture used by two games is counted once whatever order the games
     * come in, so a backup that fits is never refused because of where the repeat falls; one genuinely too large still
     * is, before it is written.
     */
    @Test fun aRepeatedPictureIsCountedOnceInEitherOrder() = runBlocking {
        val edits = GameEdits(app)
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
        // Games read in name order: each run's IDs sort as listed, the repeat first or last.
        fun capture(order: List<Int>, limit: Long): Int {
            val run = UUID.randomUUID().toString()
            val games = order.mapIndexed { i, color ->
                "0-19-$i-$run".also { id -> ids += id; assertNull(edits.storeCover(id, png(240, 320, colors[color]))) }
            }
            val refs = games.mapIndexed { i, id -> id to GameRef("gc", "Repeat $i", null) }.toMap()
            val pictures = LinkedHashMap<String, ByteArray>()
            return try {
                runBlocking {
                    GameEditsBackup.capture(edits, { refs[it] }, pictures, Backups.CaptureBudget(limit)).length()
                }.also { assertEquals("each picture held once", order.toSet().size, pictures.size) }
            } catch (_: Backups.TooLarge) {
                -1
            } finally {
                games.forEach { GameEdits.folder(app, it).deleteRecursively() }
            }
        }
        // What the three pictures take, as stored.
        val probe = (0..3).map { color ->
            game().also { assertNull(edits.storeCover(it, png(240, 320, colors[color]))) }
        }
        val sizes = probe.map { edits.coverBytes(it)!!.size.toLong() }
        probe.forEach { GameEdits.folder(app, it).deleteRecursively() }
        val three = sizes[0] + sizes[1] + sizes[2]
        assertEquals("A, A, B, C fits", 4, capture(listOf(0, 0, 1, 2), three))
        assertEquals("A, B, C, A fits too", 4, capture(listOf(0, 1, 2, 0), three))
        assertEquals("four different pictures past the limit are refused", -1, capture(listOf(0, 1, 2, 3), three))
    }

    private fun png(width: Int, height: Int, color: Int = Color.BLUE): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); bitmap.recycle() }.toByteArray()
    }

    @Test fun editsTravelWithTheirCoverAndComeBackOnAnotherCopy() = runBlocking {
        val edits = GameEdits(app)
        val here = game()
        val gone = game()
        assertTrue(edits.saveText(here, "My own name", "My own words"))
        assertNull(edits.storeCover(here, png(300, 420)))
        assertTrue(edits.saveText(gone, "A game no longer in the library", null))
        val pictures = LinkedHashMap<String, ByteArray>()
        val list = GameEditsBackup.capture(edits, { id -> if (id == here) ref else null }, pictures)
        val ours = (0 until list.length()).map { list.getJSONObject(it) }.filter { it.getJSONObject("game").getString("title") == ref.title }
        assertEquals("only the game the library can name", 1, ours.size)
        val hash = ours.single().getString("cover")
        assertArrayEquals("the cover's bytes travel, by their hash", edits.coverBytes(here), pictures[hash])
        assertEquals(1, GameEditsBackup.count(JSONArray().put(ours.single())))

        // Another device: the same game has another ID there.
        val there = game()
        val told = mutableListOf<String>()
        val result = GameEditsBackup.restore(edits, JSONArray().put(ours.single()), pictures,
            { found -> if (found == ref) there else null }) { told += it }
        assertEquals(SectionResult(BackupSection.GAME_EDITS, 1, 0, 0), result)
        assertEquals("My own name", edits.media(there)?.title)
        assertEquals("My own words", edits.media(there)?.description)
        assertNotNull(edits.media(there)?.ownCover)
        assertEquals(listOf(there), told)
    }

    @Test fun aRestoreSetsWhatItNamesAndKeepsTheRest() = runBlocking {
        val edits = GameEdits(app)
        val there = game()
        assertTrue(edits.saveText(there, "Old name", "Words kept on this device"))
        assertNull(edits.storeCover(there, png(200, 280, Color.RED)))
        val coverBefore = edits.coverBytes(there)
        val entry = JSONObject().put("game", ref.toJson()).put("title", "Name from the backup")
        val result = GameEditsBackup.restore(edits, JSONArray().put(entry), emptyMap(), { there }) { }
        assertEquals(SectionResult(BackupSection.GAME_EDITS, 1, 0, 0), result)
        assertEquals("Name from the backup", edits.media(there)?.title)
        assertEquals("Words kept on this device", edits.media(there)?.description)
        assertArrayEquals("the cover it did not name stays", coverBefore, edits.coverBytes(there))
    }

    @Test fun nothingFromABackupIsTrustedAndWhatCannotComeBackIsCounted() = runBlocking {
        val edits = GameEdits(app)
        val wide = game()
        val missing = game()
        val huge = png(9_000, 10)
        val hugeHash = Backups.sha256(huge)
        val hostile = JSONObject().put("game", ref.toJson()).put("title", "Mario\u202E Kart\n64\u0000").put("cover", hugeHash)
        val absent = JSONObject().put("game", GameRef("gc", "Second", null).toJson())
            .put("description", "Words").put("cover", "0".repeat(64))
        val unknown = JSONObject().put("game", GameRef("gc", "Not on this device", null).toJson()).put("title", "x")
        val result = GameEditsBackup.restore(edits, JSONArray().put(hostile).put(absent).put(unknown), mapOf(hugeHash to huge),
            { found -> when (found.title) { ref.title -> wide; "Second" -> missing; else -> null } }) { }
        assertEquals("a refused cover and a missing cover each count as failed; an unknown game as not found",
            SectionResult(BackupSection.GAME_EDITS, 0, 1, 2), result)
        assertEquals("text is cleaned again", "Mario Kart 64", edits.media(wide)?.title)
        assertNull("a picture past the limits is never kept", edits.media(wide)?.ownCover)
        assertEquals("the text of an entry whose cover is missing still comes back", "Words", edits.media(missing)?.description)
        assertNull(edits.media(missing)?.ownCover)

        // A kept cover is always within the limits, even from a backup's large but valid picture.
        val big = png(2_400, 3_200)
        val ok = GameEditsBackup.restore(edits, JSONArray().put(JSONObject().put("game", ref.toJson()).put("cover", Backups.sha256(big))),
            mapOf(Backups.sha256(big) to big), { wide }) { }
        assertEquals(SectionResult(BackupSection.GAME_EDITS, 1, 0, 0), ok)
        val cover = File(GameEdits.folder(app, wide), "cover")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(cover.path, bounds)
        assertEquals(GameEdits.COVER_SIDE, bounds.outHeight)
    }

    @Test fun stagingKeepsAWellFormedEditsSectionAndRefusesAnyOther() {
        val cover = png(30, 40)
        val hash = Backups.sha256(cover)
        val good = JSONArray()
            .put(JSONObject().put("game", ref.toJson()).put("title", "T").put("description", "D").put("cover", hash))
            .put(JSONObject().put("game", GameRef("nes", "Only text", null).toJson()).put("title", "Kept"))
        val (staged, refusal) = Backups.stage(ByteArrayInputStream(archive(good, mapOf(hash to cover))))
        assertNull(refusal)
        assertEquals(2, staged!!.counts[BackupSection.GAME_EDITS])
        assertArrayEquals(cover, staged.pictures[hash])

        val misshapen = listOf(
            JSONObject().put("game", ref.toJson()).put("title", "T").put("extra", 1),
            JSONObject().put("game", ref.toJson()).put("cover", "not-a-hash"),
            JSONObject().put("game", ref.toJson()).put("title", 7),
            JSONObject().put("title", "No game"),
            JSONObject().put("game", JSONObject().put("title", "No platform")).put("title", "T"),
            JSONObject().put("game", ref.toJson()),
        )
        for (item in misshapen) {
            assertEquals("$item", BackupRefusal.Damaged, Backups.stage(ByteArrayInputStream(archive(JSONArray().put(item), emptyMap()))).second)
        }
    }

    private fun archive(section: JSONArray, pictures: Map<String, ByteArray>): ByteArray {
        val bytes = section.toString().toByteArray(Charsets.UTF_8)
        val manifest = JSONObject().put("format", "goldenage-backup").put("schemaVersion", 1).put("minimumFeatureVersion", 1)
            .put("appVersion", "1074").put("created", 1L).put("sections", JSONObject().put(BackupSection.GAME_EDITS.name,
                JSONObject().put("file", BackupSection.GAME_EDITS.file).put("sha256", Backups.sha256(bytes)).put("count", section.length())))
        return ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                fun entry(name: String, value: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry() }
                entry("manifest.json", manifest.toString().toByteArray(Charsets.UTF_8))
                entry(BackupSection.GAME_EDITS.file, bytes)
                pictures.forEach { (name, value) -> entry("pictures/$name", value) }
            }
        }.toByteArray()
    }
}
