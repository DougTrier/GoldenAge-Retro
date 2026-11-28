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
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * INV-311 and INV-312 (IMPLEMENTATION-BASELINE-90): partial files never linger and nothing else is touched; the saved name
 * is chosen against one listing of the folder and never overwrites. The folders are real directories; the wrapper below
 * only counts listings or makes a write fail, as a full card or a pulled card does.
 */
class InboxTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    /** Audit A-10 (INV-596): a received file is on storage before it is hashed and shown, its folder after the move. */
    @Test fun aReceivedFileIsSyncedBeforeItIsPublishedAndItsFolderAfter() {
        val dir = tmp.newFolder("synced")
        val events = mutableListOf<String>()
        val recorder = object : DirectoryFolder.FileSync {
            override fun file(file: File) { events += "file:" + (if (file.name.startsWith(FileInbox.PART_PREFIX)) "partial" else file.name) }
            override fun directory(dir: File) { events += "dir:" + (dir.list()?.filterNot { FileInbox.isPartial(it) }?.sorted()?.joinToString(",") ?: "") }
        }
        val inbox = FileInbox(DirectoryFolder(dir, recorder), clock = { now })
        val bytes = "a whole game".toByteArray()
        val incoming = inbox.begin("Game.sfc", bytes.size.toLong())
        assertNotNull(incoming)
        assertTrue(incoming!!.write(0, bytes))
        assertEquals("Game.sfc", incoming.finish(sha(bytes))?.name)
        assertEquals(listOf("file:partial", "dir:Game.sfc"), events)
    }

    /** Audit A-10 (INV-596): a file that cannot be synced is never published. */
    @Test fun aFileThatCannotBeSyncedIsNotPublished() {
        val dir = tmp.newFolder("unsynced")
        val failing = object : DirectoryFolder.FileSync {
            override fun file(file: File) { throw IOException("sync refused") }
            override fun directory(dir: File) {}
        }
        val inbox = FileInbox(DirectoryFolder(dir, failing), clock = { now })
        val bytes = "a whole game".toByteArray()
        val incoming = inbox.begin("Game.sfc", bytes.size.toLong())!!
        assertTrue(incoming.write(0, bytes))
        assertEquals(null, incoming.finish(sha(bytes)))
        assertFalse(File(dir, "Game.sfc").exists())
    }

    @Test fun sweptRegistrySnapshotToleratesTheLastWeakOwnerDisappearing() {
        val collectedSingleton = object : AbstractCollection<String>() {
            override val size: Int get() = 1
            override fun iterator(): Iterator<String> = emptyList<String>().iterator()
        }
        val result = runCatching { FileInbox.snapshotWritingPartials(collectedSingleton) }
        assertTrue("a collected singleton is an empty snapshot, not an upload exception: $result", result.isSuccess)
        assertEquals(emptySet<String>(), result.getOrThrow())
    }

    @Test fun sweptRegistrySnapshotKeepsEveryLivePartialName() {
        assertEquals(setOf("live-first", "live-second"),
            FileInbox.snapshotWritingPartials(listOf("live-first", "live-second", "live-first")))
    }

    /** A real directory whose listings are counted and whose writes can be made to fail after some bytes. */
    private class Watched(dir: File, private val failAfter: Long = Long.MAX_VALUE) : InboxFolder {
        private val real = DirectoryFolder(dir)
        var listings = 0
        override fun names(): Set<String> { listings++; return real.names() }
        private class Failing(val inner: InboxFolder.Partial, val out: () -> OutputStream) : InboxFolder.Partial by inner {
            override fun output(): OutputStream = out()
        }
        override fun createPartial(name: String): InboxFolder.Partial? = real.createPartial(name)?.let { p ->
            Failing(p) {
                    val out = p.output()
                    object : OutputStream() {
                        var n = 0L
                        override fun write(b: Int) { if (++n > failAfter) throw IOException("no space left"); out.write(b) }
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (n + len > failAfter) throw IOException("no space left")
                            n += len; out.write(b, off, len)
                        }
                        override fun close() = out.close()
                    }
            }
        }
        override fun publish(partial: InboxFolder.Partial, name: String) = real.publish((partial as Failing).inner, name)
        override fun freeBytes() = real.freeBytes()
        override fun partials() = real.partials()
    }

    @Test fun leftoversFromTransfersThatNeverEndedAreSweptAndNothingElseIsTouched() {
        val dir = tmp.newFolder("Goldenage BBS")
        val old = File(dir, ".part-0123456789abcdef").apply { writeBytes(ByteArray(10)); setLastModified(now - 2 * FileInbox.STALE_MS) }
        val young = File(dir, ".part-fedcba9876543210").apply { writeBytes(ByteArray(10)); setLastModified(now - 1_000) }
        val mine = File(dir, "save.srm").apply { writeBytes(ByteArray(10)); setLastModified(now - 10 * FileInbox.STALE_MS) }
        val lookalike = File(dir, ".part-notours").apply { writeBytes(ByteArray(10)); setLastModified(now - 10 * FileInbox.STALE_MS) }
        assertNotNull(FileInbox(DirectoryFolder(dir), clock = { now }).begin("new.bin", 5))
        assertFalse("an old partial is swept", old.exists())
        assertTrue("a partial still being written is kept", young.exists())
        assertTrue("the person's own file is never touched", mine.exists())
        assertTrue("a name only like ours is never touched", lookalike.exists())
    }

    /** A real directory that records which partial files a sweep asked it to delete. */
    private class Recording(dir: File, val deleted: MutableList<String>) : InboxFolder by DirectoryFolder(dir) {
        private val real = DirectoryFolder(dir)
        override fun partials(): List<InboxFolder.Partial> = real.partials().map { p ->
            object : InboxFolder.Partial by p { override fun delete() { deleted += p.name; p.delete() } }
        }
    }

    /**
     * INV-322 (IMPLEMENTATION-BASELINE-530): a partial file still being written is never swept, however far the clock moves:
     * here the clock is set forward two days mid-transfer and another inbox on the same folder (the host opens one per
     * upload, so two friends sending at once) sweeps before its own transfer. The first transfer still finishes whole.
     */
    @Test fun aPartialStillBeingWrittenIsNeverSweptHoweverTheClockMoves() {
        val dir = tmp.newFolder("Goldenage BBS")
        var clock = now
        val bytes = ByteArray(2_000) { it.toByte() }
        val sending = checkNotNull(FileInbox(DirectoryFolder(dir), clock = { clock }).begin("game.zip", bytes.size.toLong()))
        assertTrue(sending.write(0, bytes, 1_000))
        dir.listFiles()!!.single { FileInbox.isPartial(it.name) }.setLastModified(clock)
        clock += 2 * FileInbox.STALE_MS
        val deleted = mutableListOf<String>()
        val other = FileInbox(Recording(dir, deleted), clock = { clock })
        assertNotNull("another upload begins, sweeping first", other.begin("save.srm", 5))
        other.sweep()
        assertTrue("the partial being written was never swept: $deleted", deleted.isEmpty())
        assertTrue(sending.write(1_000, bytes.copyOfRange(1_000, 2_000)))
        assertEquals("game.zip", checkNotNull(sending.finish(sha(bytes))).name)
        assertTrue("received whole", File(dir, "game.zip").readBytes().contentEquals(bytes))
    }

    @Test fun aWriteThatFailsDeletesItsPartialFile() {
        val dir = tmp.newFolder("Goldenage BBS")
        val inbox = FileInbox(Watched(dir, failAfter = 1_000), clock = { now })
        val incoming = checkNotNull(inbox.begin("game.zip", 4_000))
        assertTrue(incoming.write(0, ByteArray(1_000)))
        assertFalse("the card filled up", incoming.write(1_000, ByteArray(1_000)))
        assertTrue("nothing half-written is left", dir.listFiles()!!.isEmpty())
    }

    @Test fun theNameIsChosenAgainstOneListingAndNeverOverwrites() {
        val dir = tmp.newFolder("Goldenage BBS")
        listOf("save.srm", "save (2).srm", "save (3).srm").forEach { File(dir, it).writeText("theirs") }
        val watched = Watched(dir)
        val bytes = "mine".toByteArray()
        val incoming = checkNotNull(FileInbox(watched, clock = { now }).begin("save.srm", bytes.size.toLong()))
        assertTrue(incoming.write(0, bytes))
        val kept = checkNotNull(incoming.finish(sha(bytes)))
        assertEquals("save (4).srm", kept.name)
        assertEquals("one listing, not a lookup per name", 1, watched.listings)
        listOf("save.srm", "save (2).srm", "save (3).srm").forEach { assertEquals("theirs", File(dir, it).readText()) }
        assertEquals("mine", File(dir, "save (4).srm").readText())
    }
}
