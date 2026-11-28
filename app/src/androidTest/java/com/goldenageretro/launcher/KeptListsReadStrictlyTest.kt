/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.AndroidGameChoices
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.catalog.CatalogFavorites
import com.goldenageretro.launcher.controls.KitNotes
import com.goldenageretro.launcher.keys.PendingKeyRemovals
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.scrape.ArtSources
import com.goldenageretro.launcher.shortcuts.GameStreamCheck
import com.goldenageretro.launcher.shortcuts.GameStreamHost
import com.goldenageretro.launcher.shortcuts.GameStreamHosts
import com.goldenageretro.launcher.smb.SmbShare
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.launcher.transfer.RememberedComputers
import com.goldenageretro.security.CredentialResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64
import java.util.UUID

/**
 * INV-854 (the pre-audit sweep before Codex release re-audit 14, after its findings 13-03 and 13-04): a kept list that
 * is there but cannot all be read is shown as nothing and never written over, so one change never forgets everything
 * else it held; a list never keeps more than its bound by cutting the newest off after saying it was kept; and a
 * second dismissed controls note stays dismissed. The proof app's own files, each put back as it was.
 */
@RunWith(AndroidJUnit4::class)
class KeptListsReadStrictlyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val owned = listOf("gamestream-hosts.json", "android-games-added", "mapping-kit-notes",
        "transfer-remembered.json", "pending-key-removals.json")
    private val before = HashMap<String, ByteArray?>()
    private val folder = File(context.cacheDir, "kept-lists-${UUID.randomUUID()}")

    @Before fun keepTheProofAppsOwn() {
        for (name in owned) {
            val file = File(context.filesDir, name)
            before[name] = if (file.isFile) file.readBytes() else null
            file.delete()
            File(file.path + ".bak").delete()
            File(file.path + ".new").delete()
        }
        check(folder.mkdirs())
    }

    @After fun putThemBack() {
        for (name in owned) {
            val file = File(context.filesDir, name)
            file.delete()
            before[name]?.let(file::writeBytes)
        }
        folder.deleteRecursively()
    }

    private fun host(n: Int) = JSONObject().put("id", UUID(0, n.toLong()).toString()).put("address", "192.0.2.${n + 1}")
        .put("name", "Host $n").put("certificate", Base64.getEncoder().encodeToString(byteArrayOf(n.toByte())))

    @Test fun aHostsFileThatCannotAllBeReadIsNeverWrittenOver() {
        val file = File(context.filesDir, "gamestream-hosts.json")
        val damaged = JSONArray().put(host(1)).put(JSONObject().put("id", "not a uuid")).toString().toByteArray()
        file.writeBytes(damaged)
        assertTrue("shown as no hosts", GameStreamHosts.all(context).isEmpty())
        assertEquals(GameStreamHosts.Room.UNREADABLE, GameStreamHosts.room(context, "192.0.2.99"))
        val one = GameStreamHost(UUID(0, 1), "192.0.2.2", "Host 1", byteArrayOf(1))
        assertEquals("Forget is refused", GameStreamHosts.Forgetting.NOT_SAVED, GameStreamHosts.forget(context, one))
        assertArrayEquals("the file is exactly as it was", damaged, file.readBytes())
        // Two rows with one ID (Codex release re-audit 14, finding 14-03): ambiguous, so unreadable and never changed.
        val twins = JSONArray().put(host(1)).put(host(2).put("id", UUID(0, 1).toString())).toString().toByteArray()
        file.writeBytes(twins)
        assertTrue(GameStreamHosts.all(context).isEmpty())
        assertEquals(GameStreamHosts.Forgetting.NOT_SAVED, GameStreamHosts.forget(context, one))
        assertArrayEquals(twins, file.readBytes())
        // Text after the JSON (15-07): unreadable and never changed.
        val trailing = (JSONArray().put(host(1)).toString() + " trailing").toByteArray()
        file.writeBytes(trailing)
        assertTrue(GameStreamHosts.all(context).isEmpty())
        assertEquals(GameStreamHosts.Forgetting.NOT_SAVED, GameStreamHosts.forget(context, one))
        assertArrayEquals(trailing, file.readBytes())
        // A field that names the host must be text, never a number read as text.
        val numbered = JSONArray().put(host(1).put("name", 5)).toString().toByteArray()
        file.writeBytes(numbered)
        assertTrue(GameStreamHosts.all(context).isEmpty())
        assertArrayEquals(numbered, file.readBytes())
    }

    /**
     * 14-03: Forget on a row the page showed before the address was paired again removes nothing and asks nothing of
     * the newer pairing; the newer row stays.
     */
    @Test fun aStaleRowsForgetLeavesTheNewerPairingAlone() {
        val file = File(context.filesDir, "gamestream-hosts.json")
        val stale = GameStreamHost(UUID(0, 1), "192.0.2.2", "Host 1", byteArrayOf(1))
        val newer = host(1).put("id", UUID(0, 77).toString())
        file.writeText(JSONArray().put(newer).toString())
        val before = file.readBytes()
        assertEquals(GameStreamHosts.Forgetting.CHANGED, GameStreamHosts.forget(context, stale))
        assertArrayEquals("the newer pairing is kept", before, file.readBytes())
        assertEquals(listOf(UUID(0, 77)), GameStreamHosts.all(context).map { it.id })
    }

    @Test fun pairingAgainKeepsTheLibraryBindingAndRejectsTheStaleForget() {
        val file = File(context.filesDir, "gamestream-hosts.json")
        val entry = host(1)
        val pc = UUID(5, 17).toString()
        file.writeText(JSONArray().put(entry.put("uniqueid", pc)).toString())
        val older = GameStreamHosts.all(context).single()
        val address = java.net.InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 2))
        val checked = GameStreamCheck.Ready(address, older.name, pc)
        val otherAddress = java.net.InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 5))
        val alias = GameStreamCheck.Ready(otherAddress, "Alias", pc)
        val moved = requireNotNull(GameStreamHosts.pairedRow(context, null, alias, older.certificate, listOf(older)))
        assertEquals(older.libraryId, moved.libraryId)
        val paired = requireNotNull(GameStreamHosts.pairedRow(context, older, checked, older.certificate))
        assertEquals(older.id, paired.libraryId)
        assertTrue(older.id != paired.id)
        file.writeText(JSONArray().put(entry.put("id", paired.id.toString())
            .put("libraryId", paired.libraryId.toString())).toString())
        assertEquals(GameStreamHosts.Forgetting.CHANGED, GameStreamHosts.forget(context, older))
        assertEquals(GameStreamHosts.Forgetting.FORGOTTEN, GameStreamHosts.forget(context, paired))
        val recovered = requireNotNull(GameStreamHosts.pairedRow(context, null, checked, older.certificate))
        assertEquals(older.id, recovered.libraryId)
        val replacement = requireNotNull(GameStreamHosts.pairedRow(context, null, checked, byteArrayOf(9)))
        assertTrue(replacement.libraryId != older.id)
        val otherPc = requireNotNull(GameStreamHosts.pairedRow(context, null,
            GameStreamCheck.Ready(address, older.name, UUID(5, 18).toString()), older.certificate))
        assertTrue(otherPc.libraryId != older.id)
    }

    @Test fun aSeventeenthHostIsRefusedBeforePairingAndAHostAlreadyKeptIsNot() {
        val file = File(context.filesDir, "gamestream-hosts.json")
        file.writeText(JSONArray().apply { repeat(16) { put(host(it)) } }.toString())
        assertEquals(16, GameStreamHosts.all(context).size)
        assertEquals(GameStreamHosts.Room.FULL, GameStreamHosts.room(context, "192.0.2.200"))
        assertEquals("pairing again with one kept replaces it", GameStreamHosts.Room.OPEN,
            GameStreamHosts.room(context, "192.0.2.5"))
        // More than are kept is unreadable, never the first sixteen.
        file.writeText(JSONArray().apply { repeat(17) { put(host(it)) } }.toString())
        assertTrue(GameStreamHosts.all(context).isEmpty())
        assertEquals(GameStreamHosts.Room.UNREADABLE, GameStreamHosts.room(context, "192.0.2.200"))
        // A Forget that is saved removes only that host and is read back.
        file.writeText(JSONArray().put(host(1)).put(host(2)).toString())
        assertEquals(GameStreamHosts.Forgetting.FORGOTTEN,
            GameStreamHosts.forget(context, GameStreamHosts.all(context).first()))
        assertEquals(listOf("Host 2"), GameStreamHosts.all(context).map { it.name })
    }

    @Test fun aShareListThatCannotAllBeReadIsNeverWrittenOver() = runBlocking<Unit> {
        val file = File(folder, "network-shares.json")
        val ok = SmbShare("abcd0123", "192.168.1.50", 445, "games", "", "tester")
        val shares = SmbShares.forForgetTest(context, AtomicFile(file)) { true }
        for (damaged in listOf(
            JSONArray().put(ok.json()).put(JSONObject().put("id", "bad")).toString(),
            // A null user and a fractional port (14-06): never read as "null" and 445, never rewritten so.
            JSONArray().put(ok.json()).put(SmbShare("abcd0124", "192.168.1.50", 445, "roms", "", "t").json()
                .put("user", JSONObject.NULL)).toString(),
            JSONArray().put(ok.json()).put(SmbShare("abcd0124", "192.168.1.50", 445, "roms", "", "t").json()
                .put("port", 445.9)).toString(),
            // Text after the JSON (15-07).
            JSONArray().put(ok.json()).toString() + " trailing",
            JSONArray().apply {
                repeat(33) { put(SmbShare("%08x".format(it), "192.168.1.50", 445, "s$it", "", "t").json()) }
            }.toString(),
        )) {
            file.writeText(damaged)
            assertTrue("shown as no shares", shares.all().isEmpty())
            assertFalse("Forget is refused", shares.forget(ok.id))
            assertEquals("the list is exactly as it was", damaged, file.readText())
        }
        file.writeText(JSONArray().put(ok.json()).toString())
        assertTrue(shares.known(ok.id))
        assertTrue(shares.forget(ok.id))
        assertEquals(0, JSONArray(file.readText()).length())
    }

    @Test fun appsAddedByHandAndCatalogFavoritesThatCannotBeReadAreNeverWrittenOver() {
        val added = File(context.filesDir, "android-games-added")
        added.writeText("com.example.one|0\nnot an added app")
        val choices = AndroidGameChoices(context)
        assertTrue(choices.added().isEmpty())
        assertFalse(choices.set("com.example.two", 0, true))
        assertEquals("com.example.one|0\nnot an added app", added.readText())
        added.writeText("com.example.one|0")
        assertTrue(choices.set("com.example.two", 0, true))
        assertEquals(setOf("com.example.one" to 0L, "com.example.two" to 0L), choices.added())

        val kept = File(folder, "catalog-favorites")
        kept.writeText("Q100\nnot an item")
        val favorites = CatalogFavorites(context, kept)
        assertTrue(favorites.read().isEmpty())
        assertFalse(favorites.set("Q200", true))
        assertEquals("Q100\nnot an item", kept.readText())
        kept.writeText("Q100")
        assertTrue(favorites.set("Q200", true))
        assertEquals(setOf("Q100", "Q200"), favorites.read())
        // A change past what the list's reader takes (14-04) is refused before anything is written.
        val full = (1..87_381).joinToString("\n") { "Q${1_000_000_000L + it}" }
        check(full.length in (1 shl 20) - 12..(1 shl 20))
        kept.writeText(full)
        assertEquals(87_381, favorites.read().size)
        assertFalse(favorites.set("Q9999999999", true))
        assertEquals("the list is exactly as it was", full, kept.readText())
        assertEquals(87_381, favorites.read().size)
        kept.writeText("Q100\nQ200")
        assertFalse("not a catalog item: never written", favorites.set("not an item", true))
        assertEquals(setOf("Q100", "Q200"), favorites.read())
        // A first write that never finished leaves only ".new": nothing was kept, and the next write is kept.
        check(kept.delete())
        File(kept.path + ".new").writeText("Q1")
        assertTrue(favorites.read().isEmpty())
        assertTrue(favorites.set("Q300", true))
        assertEquals(setOf("Q300"), favorites.read())
    }

    /** Remembered transfer computers: a file that cannot be read is never written over by Remember or Forget. */
    @Test fun rememberedComputersThatCannotBeReadAreNeverWrittenOver() {
        val file = File(context.filesDir, "transfer-remembered.json")
        file.writeText("{not json")
        val remembered = RememberedComputers(context)
        assertFalse(remembered.add("synthetic-token", "PC"))
        assertFalse(remembered.forget("PC"))
        assertEquals("{not json", file.readText())
        file.delete()
        assertTrue(remembered.add("synthetic-token", "PC"))
        assertEquals(listOf("PC"), remembered.labels())
        // Text after the JSON (Codex release re-audit 15, finding 15-07): unreadable, never rewritten without it.
        val trailing = file.readText() + " trailing"
        file.writeText(trailing)
        assertFalse(remembered.add("synthetic-token-2", "Other"))
        assertEquals(trailing, file.readText())
    }

    /**
     * 15-06: a read that fails for a moment is never kept as the list's, so the next Remember, once the file reads
     * again, keeps every computer already remembered.
     */
    @Test fun aMomentaryReadFailureNeverLosesARememberedComputer() {
        val file = File(context.filesDir, "transfer-remembered.json")
        val remembered = RememberedComputers(context)
        // One computer remembered by an earlier start: the file alone, nothing of it read yet this start.
        file.writeText(JSONObject().put("First", "a1b2c3|${System.currentTimeMillis()}").toString())
        try {
            check(file.setReadable(false, false))
            org.junit.Assume.assumeTrue("the device refuses the app its own unreadable file", !file.canRead())
            assertTrue("nothing reads while it cannot", remembered.labels().isEmpty())
        } finally {
            check(file.setReadable(true, true))
        }
        assertTrue(remembered.add("synthetic-token-2", "Second"))
        assertEquals(setOf("First", "Second"), remembered.labels().toSet())
    }

    /**
     * 15-02: a key whose row was not kept and that could not be forgotten at once is recorded and forgotten by the next
     * retry, so nothing is left in the vault that no row names. A synthetic key in the proof app's vault, left as none.
     */
    @Test fun aRecordedKeyIsForgottenByTheNextRetry() = runBlocking<Unit> {
        val entry = PendingKeyRemovals.Entry(UUID.randomUUID(), "Pending",
            "https://pending.example.org", false)
        val login = UserKeyLogin(context, entry.provider, entry.name, entry.origin)
        try {
            val observed = (login.observe() as CredentialResult.Success).value
            assertTrue(login.save(observed, "user", "synthetic-key") is CredentialResult.Success)
            val pending = PendingKeyRemovals(context)
            assertTrue(pending.remember(entry))
            assertEquals(listOf(entry), pending.waiting())
            pending.retry(emptySet(), privateLan = false)
            assertTrue("no longer recorded", pending.waiting().isEmpty())
            val after = (login.observe() as CredentialResult.Success).value
            assertFalse("the key is forgotten", after.snapshot.hasCredential)
        } finally {
            (login.observe() as? CredentialResult.Success)?.value?.let {
                if (it.snapshot.hasCredential) login.forget(it)
            }
        }
    }

    /**
     * The sweep before Codex release re-audit 16: a game's details file that cannot be read whole is never written over
     * by a title change alone, and an art-source record holding a line this version does not know is never rewritten
     * by a choice. A synthetic game ID and a test-owned folder; both removed afterwards.
     */
    @Test fun gameDetailsAndArtRecordsThatCannotBeReadAreNeverWrittenOver() {
        val id = "kept-lists-" + UUID.randomUUID()
        val edits = GameEdits(context)
        val gameFolder = File(File(context.filesDir, GameEdits.ROOT),
            GameEdits.folderName(id))
        try {
            check(gameFolder.mkdirs())
            val details = File(gameFolder, "details.json")
            for (damaged in listOf("""{"schema":1,"description":"Kept"} trailing""",
                """{"schema":1,"description":5}""")) {
                details.writeText(damaged)
                assertFalse("a title alone never writes over it", edits.saveTitle(id, "New title"))
                assertEquals(damaged, details.readText())
            }
            details.writeText("""{"schema":1,"description":"Kept"}""")
            assertTrue(edits.saveTitle(id, "New title"))
            assertEquals("Kept", edits.media(id)?.description)
        } finally {
            gameFolder.deleteRecursively()
        }
        val art = File(folder, "art").apply { check(mkdirs()) }
        File(art, "box").writeText("shown")
        File(art, "box.libretro").writeText("beside")
        val record = File(art, ArtSources.FILE)
        record.writeText("BOX=screenscraper,chosen\nFUTURE=newer\n")
        assertFalse(ArtSources.choose(art,
            MediaKind.BOX, ArtSource.LIBRETRO))
        assertEquals("BOX=screenscraper,chosen\nFUTURE=newer\n", record.readText())
        assertEquals("shown", File(art, "box").readText())
    }

    @Test fun everyDismissedControlsNoteStaysDismissed() {
        val notes = KitNotes(context)
        assertTrue(notes.dismiss("org.example.first"))
        assertTrue(notes.dismiss("org.example.second"))
        assertTrue(notes.dismiss("org.example.third"))
        assertEquals(setOf("org.example.first", "org.example.second", "org.example.third"),
            KitNotes(context).dismissed())
    }
}
