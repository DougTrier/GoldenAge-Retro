/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Shared files kept by reference (IMPLEMENTATION-BASELINE-88; INV-304, INV-305): through a restart, never offered once gone
 * or changed, at most 256 in all, and a friend sees a cleaned name, never where the file is.
 */
class SharedFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_800_000_000_000L
    private val friendKey = ByteArray(32) { 7 }
    private val resolveLocal: (String) -> FileAreas.Source? = { ref -> File(ref).takeIf { it.isFile }?.let { FileAreas.LocalFile(it) } }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun store(dir: File) = BbsStateStore(dir, syncFolder = {})

    private fun share(state: BbsState, area: FileAreas.Area, name: String, bytes: ByteArray): Pair<FileAreas.Entry, File> {
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        return state.files.publish(area.id, name, FileAreas.LocalFile(f), sha(bytes), f.path) to f
    }

    @Test fun sharedFilesSurviveARestartByReferenceAndAreOfferedAgain() {
        val dir = tmp.newFolder("bbs")
        val first = BbsState.open(store(dir), { now }, resolveLocal)
        val area = first.files.createArea("Homebrew", isPrivate = false)
        val bytes = "a homebrew game".toByteArray()
        val (entry, file) = share(first, area, "Pong.nes", bytes)
        first.persist()

        val again = BbsState.open(store(dir), { now }, resolveLocal)
        assertEquals(listOf("Homebrew"), again.files.all().map { it.name })
        val back = again.files.entries(area.id).single()
        assertEquals(entry.id, back.id)
        assertEquals("Pong.nes", back.name)
        assertEquals(file.path, back.ref)
        assertEquals(bytes.size.toLong(), back.size)
        assertArrayEquals(sha(bytes), back.sha256)
        assertEquals("offered again after the restart", listOf(entry.id), again.files.offered(area.id).map { it.id })
        assertTrue(again.files.entryFor(entry.id, NostrHex.of(friendKey)) != null)
        assertEquals("nothing copied: the only copy is the SYSOP's own file", setOf(file.path), again.files.refs())
    }

    @Test fun aChangedOrMissingFileIsNeverOfferedAndStaysListedForTheSysop() {
        val dir = tmp.newFolder("bbs")
        val first = BbsState.open(store(dir), { now }, resolveLocal)
        val area = first.files.createArea("Saves", isPrivate = false)
        val (changed, changedFile) = share(first, area, "a.sav", ByteArray(100) { 1 })
        val (gone, goneFile) = share(first, area, "b.sav", ByteArray(100) { 2 })
        first.persist()
        changedFile.appendBytes(byteArrayOf(9))
        assertTrue(goneFile.delete())

        val again = BbsState.open(store(dir), { now }, resolveLocal)
        val friend = NostrHex.of(friendKey)
        assertEquals("the SYSOP still sees both", setOf(changed.id, gone.id), again.files.entries(area.id).map { it.id }.toSet())
        assertTrue(again.files.entries(area.id).none { it.available })
        assertTrue("neither is offered", again.files.offered(area.id).isEmpty())
        assertNull(again.files.entryFor(changed.id, friend))
        assertNull(again.files.entryFor(gone.id, friend))
        // What a connected friend is actually sent: an empty list.
        val host = BbsHost("Doug's BBS", "hi", TrustStore { now }, BoardStore { now }, { now }, again.files)
        val sent = ArrayList<ByteArray>()
        assertTrue(host.join(friendKey, "Mike", object : BbsHost.Channel {
            override fun send(message: ByteArray): Boolean { sent += message; return true }
            override fun close() {}
        }))
        val guest = BbsGuest(FileInbox(tmp.newFolder("downloads")))
        host.receive(friendKey, guest.listFiles(area.id))
        sent.forEach { guest.receive(it) }
        assertEquals("a friend is sent no file that is gone or changed", emptyList<String>(), guest.files[area.id].orEmpty().map { it.name })
        // Kept, not dropped: the next save still holds both, so a card put back in brings them back.
        again.persist()
        assertEquals(2, BbsState.open(store(dir), { now }) { null }.files.entries(area.id).size)
    }

    @Test fun atMost256SharedFilesInAll() {
        val state = BbsState.open(store(tmp.newFolder("bbs")), { now })
        val a = state.files.createArea("One", isPrivate = false)
        val b = state.files.createArea("Two", isPrivate = false)
        repeat(FileAreas.MAX_SHARED) { i -> share(state, if (i % 2 == 0) a else b, "f$i.bin", byteArrayOf(i.toByte())) }
        val refused = runCatching { share(state, a, "one-more.bin", byteArrayOf(1)) }
        assertTrue("the 257th is refused", refused.isFailure)
        assertEquals(FileAreas.MAX_SHARED, state.files.entries(a.id).size + state.files.entries(b.id).size)
    }

    @Test fun aFriendSeesACleanedNameAndNeverWhereTheFileIs() {
        val areas = FileAreas()
        val host = BbsHost("Doug's BBS", "hi", TrustStore { now }, BoardStore { now }, { now }, areas)
        val sent = ArrayList<ByteArray>()
        val link = object : BbsHost.Channel {
            override fun send(message: ByteArray): Boolean { sent += message; return true }
            override fun close() {}
            override val canSendFiles get() = true
        }
        val area = areas.createArea("Games", isPrivate = false)
        val f = tmp.newFile("secret-folder-name.bin").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        val ref = "content://com.android.externalstorage.documents/document/primary%3ASecretFolder%2F" + f.name
        // A provider's display name trying path traversal and a right-to-left override (the Dirty Stream pattern).
        areas.publish(area.id, "../../data/evil\u202Egpj.exe", FileAreas.LocalFile(f), sha(f.readBytes()), ref)
        assertTrue(host.join(friendKey, "Mike", link))
        val guest = BbsGuest(FileInbox(tmp.newFolder("downloads")))
        sent.forEach { guest.receive(it) }
        sent.clear()
        host.receive(friendKey, guest.listFiles(area.id))
        sent.forEach { guest.receive(it) }
        val name = guest.files[area.id]!!.single().name
        // Cleaned on the SYSOP's own device, not only by the friend's (INV-305).
        val kept = areas.entries(area.id).single().name
        assertFalse("kept clean on the host", kept.contains('/') || kept.contains('\\') || kept.contains('\u202E'))
        assertFalse("no path separators", name.contains('/') || name.contains('\\'))
        assertFalse("no direction override", name.contains('\u202E'))
        val everything = sent.joinToString("") { String(it, Charsets.UTF_8) }
        assertFalse("the reference never leaves the device", everything.contains("content://") || everything.contains("SecretFolder"))
    }

    @Test fun aConnectedFriendsListOfAreasChangesAtOnce() {
        val host = BbsHost("Doug's BBS", "hi", TrustStore { now }, BoardStore { now }, { now }, FileAreas())
        val guest = BbsGuest(FileInbox(tmp.newFolder("downloads")))
        val sent = ArrayList<ByteArray>()
        val link = object : BbsHost.Channel {
            override fun send(message: ByteArray): Boolean { sent += message; return true }
            override fun close() {}
        }
        assertTrue(host.join(friendKey, "Mike", link))
        fun names(): List<String> { sent.forEach { guest.receive(it) }; sent.clear(); return guest.areas.map { it.name } }
        assertEquals(emptyList<String>(), names())
        val open = host.createArea("Homebrew", isPrivate = false)
        assertEquals(listOf("Homebrew"), names())
        val club = host.createArea("Saves Club", isPrivate = true)
        assertEquals("a private area a friend is not on stays unseen", listOf("Homebrew"), names())
        host.assignArea(club.id, friendKey)
        assertEquals(listOf("Homebrew", "Saves Club"), names())
        host.renameArea(club.id, "Memory Cards")
        assertEquals(listOf("Homebrew", "Memory Cards"), names())
        host.unassignArea(club.id, friendKey)
        assertEquals("access removed takes effect at once", listOf("Homebrew"), names())
        host.removeArea(open.id)
        assertEquals(emptyList<String>(), names())
    }

    private object NostrHex {
        fun of(key: ByteArray) = com.goldenageretro.peer.relay.NostrEvent.hex(key)
    }
}
