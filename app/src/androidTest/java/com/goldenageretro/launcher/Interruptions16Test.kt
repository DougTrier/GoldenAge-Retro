/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.backup.BackupSection
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.launcher.backup.GameEditsBackup
import com.goldenageretro.launcher.backup.GameRef
import com.goldenageretro.launcher.capture.StreamDestination
import com.goldenageretro.launcher.capture.StreamDestinations
import com.goldenageretro.launcher.capture.StreamService
import com.goldenageretro.launcher.custom.CustomCheck
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.launcher.keys.PendingKeyRemovals
import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.scrape.ArtSources
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Codex release re-audit 16, on the device: a key a stopped process left in the vault is forgotten by the next change
 * and a kept row's key is not (16-01); a backup never writes a custom source staging would refuse, or a game's edits it
 * could not read, as none (16-03, 16-04); and an artwork swap whose recovery could not finish keeps its journal until
 * the chosen picture is shown again (16-06). The proof app's own files and synthetic vault entries, each put back.
 */
@RunWith(AndroidJUnit4::class)
class Interruptions16Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val owned = listOf("stream-destinations.json", "pending-key-removals.json", "custom-provider.json")
    private val before = HashMap<String, ByteArray?>()
    private val folder = File(context.cacheDir, "interruptions16-${UUID.randomUUID()}")

    @Before fun keepTheProofAppsOwn() {
        for (name in owned) {
            val file = File(context.filesDir, name)
            before[name] = if (file.isFile) file.readBytes() else null
            for (path in listOf(file, File(file.path + ".bak"), File(file.path + ".new"))) path.delete()
        }
        check(folder.mkdirs())
    }

    @After fun putThemBack() {
        for (name in owned) {
            val file = File(context.filesDir, name)
            for (path in listOf(file, File(file.path + ".bak"), File(file.path + ".new"))) path.delete()
            before[name]?.let(file::writeBytes)
        }
        folder.deleteRecursively()
    }

    private fun destination() =
        StreamDestination(UUID.randomUUID(), StreamService.Twitch, "rtmps://live.twitch.tv/app", selected = false)

    private fun entry(destination: StreamDestination) =
        PendingKeyRemovals.Entry(destination.id, destination.service.label, "https://live.twitch.tv", false)

    /**
     * 16-01: what a process stopped between the vault and the list leaves, a key with its record and no row, is
     * forgotten by the next change; a record whose row was kept (stopped before the record was taken away) is only
     * stopped being recorded, its key kept with its row.
     */
    @Test fun aKeyAStoppedProcessLeftIsForgottenAndAKeptRowsKeyIsNot() = runBlocking<Unit> {
        val store = StreamDestinations(context)
        val stranded = destination()
        val kept = destination()
        try {
            File(context.filesDir, "stream-destinations.json").writeText(JSONArray().put(JSONObject()
                .put("id", kept.id.toString()).put("service", kept.service.name).put("server", kept.server)
                .put("selected", false)).toString())
            assertTrue(store.saveKey(kept, "synthetic-kept-key"))
            assertTrue(store.saveKey(stranded, "synthetic-stranded-key"))
            val pending = PendingKeyRemovals(context)
            assertTrue(pending.remember(entry(stranded)))
            assertTrue(pending.remember(entry(kept)))
            // The next change: removing a destination that is not there changes nothing else.
            store.remove(destination())
            assertFalse("the stranded key is forgotten", store.hasKey(stranded))
            assertTrue("the kept row's key stays", store.hasKey(kept))
            assertTrue("nothing is recorded any more", pending.waiting().isEmpty())
            assertEquals(listOf(kept.id), store.read().map { it.id })
        } finally {
            store.forget(stranded)
            store.forget(kept)
        }
    }

    private fun definition() =
        "{\"endpoint\":{\"version\":1,\"origin\":\"https://en.wikipedia.org\"," +
            "\"mediaOrigins\":[\"https://upload.wikimedia.org\"]," +
            "\"lookup\":{\"path\":\"/w/rest.php/v1/search/page\"," +
            "\"query\":{\"q\":\"{title}\",\"limit\":\"1\"}},\"maxPages\":1," +
            "\"timeoutSeconds\":15,\"maxResponseBytes\":65536,\"maxMediaBytes\":1048576,\"imageRoles\":[\"box\"]}," +
            "\"response\":{\"results\":\"pages\",\"title\":\"title\",\"images\":{\"box\":\"thumbnail.url\"}}}"

    /**
     * 16-03: a custom source that is there but that staging would refuse (text after it, or a definition of the wrong
     * kind) fails the backup, never written as none or as a section that makes the whole backup damaged; a healthy one
     * travels byte for byte and stages with its count.
     */
    @Test fun aCustomSourceStagingWouldRefuseFailsTheBackup() = runBlocking<Unit> {
        assumeTrue("the proof app has no custom source of its own", before["custom-provider.json"] == null)
        val file = File(context.filesDir, "custom-provider.json")
        val healthy = JSONObject().put("name", "Wikipedia").put("keyHeader", "").put("definition", definition())
            .toString()
        assertTrue(CustomProviders.check("Wikipedia", "", definition()) is CustomCheck.Ready)
        for (damaged in listOf("$healthy trailing",
            JSONObject().put("name", "Wikipedia").put("keyHeader", "").put("definition", JSONObject()).toString())) {
            file.writeText(damaged)
            try {
                Backups.write(context, ByteArrayOutputStream())
                fail("a backup is never written over a custom source it cannot carry: $damaged")
            } catch (_: IOException) {
                // Refused before any byte, as it should be.
            }
            assertEquals("the source is left as it is", damaged, file.readText())
        }
        file.writeText(healthy)
        val bytes = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
        val (staged, refusal) = Backups.stage(ByteArrayInputStream(bytes))
        assertNull(refusal)
        assertEquals(1, staged!!.counts[BackupSection.CUSTOM_SOURCE])
        assertArrayEquals(healthy.toByteArray(), staged.sections[BackupSection.CUSTOM_SOURCE])
    }

    /**
     * 16-04: a game's details that are there but cannot be read (damaged, or refused for a moment) fail the capture
     * rather than recording the game as having no edits; readable again, they travel as they are.
     */
    @Test fun aGamesEditsThatCannotBeReadAreNeverBackedUpAsNone() = runBlocking<Unit> {
        val id = "interruptions16-" + UUID.randomUUID()
        val edits = GameEdits(context)
        val gameFolder = GameEdits.folder(context, id)
        val ref = GameRef("gb", "Interrupted", null)
        suspend fun capture() = GameEditsBackup.capture(edits, { if (it == GameEdits.folderName(id)) ref else null },
            HashMap())
        try {
            assertTrue(edits.saveText(id, "Kept title", "Kept notes"))
            val details = File(gameFolder, "details.json")
            val healthy = details.readText()
            details.writeText("$healthy trailing")
            try {
                capture()
                fail("damaged details are never backed up as none")
            } catch (_: IOException) {
                // The backup fails, as it should.
            }
            details.writeText(healthy)
            try {
                check(details.setReadable(false, false))
                if (!details.canRead()) {
                    try {
                        capture()
                        fail("details refused for a moment are never backed up as none")
                    } catch (_: IOException) {
                        // The backup fails, as it should.
                    }
                }
            } finally {
                check(details.setReadable(true, true))
            }
            val list = capture()
            assertEquals(1, list.length())
            assertEquals("Kept title", list.getJSONObject(0).getString("title"))
            assertEquals("Kept notes", list.getJSONObject(0).getString("description"))
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    /**
     * 16-06: a swap stopped after its first move, whose recovery move then fails, keeps its journal; once the folder
     * can be written again the next showing puts the chosen picture back where it is shown, with its chosen mark, and
     * only then removes the journal.
     */
    @Test fun anArtworkRecoveryThatCannotFinishKeepsItsJournal() {
        val art = File(folder, "art").apply { check(mkdirs()) }
        val chosen = "chosen cover".toByteArray()
        File(art, "box.swap").writeBytes(chosen)
        File(art, "box.libretro").writeText("incoming")
        File(art, ArtSources.FILE).writeText("BOX=screenscraper,chosen\n")
        val journal = File(art, "box.swapping").apply { writeText("screenscraper,libretro,screenscraper,true") }
        // A folder standing where the picture goes: the recovery move is refused, as a denied write is.
        val blocker = File(art, "box").apply { check(mkdirs()) }
        File(blocker, "in-the-way").writeText("x")
        ArtSources.heal(art)
        assertTrue("the journal stays while the picture is not back", journal.isFile)
        assertArrayEquals("the chosen picture is still kept aside", chosen, File(art, "box.swap").readBytes())
        assertFalse("no choice runs over a swap not yet put back", ArtSources.choose(art, MediaKind.BOX,
            ArtSource.LIBRETRO))
        assertArrayEquals(chosen, File(art, "box.swap").readBytes())
        assertTrue(journal.isFile)
        blocker.deleteRecursively()
        ArtSources.heal(art)
        assertArrayEquals("the chosen picture is shown again", chosen, File(art, "box").readBytes())
        assertFalse(File(art, "box.swap").exists())
        assertFalse("the journal goes once it is done", journal.exists())
        assertEquals("incoming", File(art, "box.libretro").readText())
        assertEquals(ArtSource.SCREENSCRAPER, ArtSources.readStrict(art)?.get(MediaKind.BOX)?.source)
        assertEquals(true, ArtSources.readStrict(art)?.get(MediaKind.BOX)?.chosen)
    }

    /**
     * 16-06, putting a swap back: stopped part way (the incoming picture standing aside under its own name, the chosen
     * one beside), the next showing finishes it the right way round, never taking the incoming picture for the chosen
     * one; and a chosen picture an earlier version left aside with no journal is shown again when nothing is shown.
     */
    @Test fun aSwapStoppedWhileBeingPutBackIsFinishedTheRightWayRound() {
        val art = File(folder, "back").apply { check(mkdirs()) }
        val chosen = "chosen cover".toByteArray()
        File(art, "box.unswap").writeText("incoming")
        File(art, "box.screenscraper").writeBytes(chosen)
        File(art, ArtSources.FILE).writeText("BOX=libretro,chosen\n")
        val journal = File(art, "box.swapping").apply { writeText("screenscraper,libretro,screenscraper,true") }
        ArtSources.heal(art)
        assertArrayEquals("the chosen picture is shown", chosen, File(art, "box").readBytes())
        assertEquals("the incoming one is beside, under its own source", "incoming",
            File(art, "box.libretro").readText())
        assertFalse(File(art, "box.unswap").exists())
        assertFalse(File(art, "box.screenscraper").exists())
        assertFalse(journal.exists())
        assertEquals(ArtSource.SCREENSCRAPER, ArtSources.readStrict(art)?.get(MediaKind.BOX)?.source)
        assertEquals(true, ArtSources.readStrict(art)?.get(MediaKind.BOX)?.chosen)

        val lone = File(folder, "lone").apply { check(mkdirs()) }
        File(lone, "box.swap").writeBytes(chosen)
        ArtSources.heal(lone)
        assertArrayEquals("a picture left aside is shown again", chosen, File(lone, "box").readBytes())
        assertFalse(File(lone, "box.swap").exists())

        // An earlier version's leftover: the chosen picture aside, another shown in its place, no journal. Both kept.
        val left = File(folder, "left").apply { check(mkdirs()) }
        File(left, "box.swap").writeBytes(chosen)
        File(left, "box").writeText("shown instead")
        ArtSources.heal(left)
        assertArrayEquals(chosen, File(left, "box").readBytes())
        assertEquals("the other is kept beside", "shown instead", File(left, "box.earlier").readText())
        assertFalse(File(left, "box.swap").exists())
    }

    /**
     * 16-06's other side: a choice whose swap went through and whose record was written, stopped before its journal
     * went, is kept by the next showing, never put back.
     */
    @Test fun aChoiceRecordedBeforeItsJournalWentIsKept() {
        val art = File(folder, "recorded").apply { check(mkdirs()) }
        File(art, "box").writeText("libretro picture")
        File(art, "box.screenscraper").writeText("screenscraper picture")
        File(art, ArtSources.FILE).writeText("BOX=libretro,chosen\n")
        val journal = File(art, "box.swapping")
            .apply { writeText("screenscraper,libretro,screenscraper,false,libretro,true") }
        ArtSources.heal(art)
        assertFalse("the journal goes", journal.exists())
        assertEquals("the chosen picture stays shown", "libretro picture", File(art, "box").readText())
        assertEquals("screenscraper picture", File(art, "box.screenscraper").readText())
        assertEquals(ArtSource.LIBRETRO, ArtSources.readStrict(art)?.get(MediaKind.BOX)?.source)
    }
}
