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
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Files between the SYSOP and a friend, attacked (IMPLEMENTATION-BASELINE-68; contract §7, T143; INV-143, INV-211, INV-231,
 * INV-233, INV-263). The channel is modelled as the real one behaves: control messages go before file bytes, and file bytes
 * have limited room each round.
 */
class FileTransferTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_800_000_000_000L
    private val trust = TrustStore { now }
    private val areas = FileAreas()
    private val host = BbsHost("Doug's BBS", "hi", trust, BoardStore { now }, { now }, areas)
    private val friendKey = ByteArray(32) { 7 }

    private inner class Link(val canFiles: Boolean = true, val bulkRoom: Int = 3) : BbsHost.Channel {
        val control = ArrayDeque<ByteArray>()
        val bulk = ArrayDeque<ByteArray>()
        var closed = false
        override fun send(message: ByteArray): Boolean { control.addLast(message); return true }
        override fun sendBulk(message: ByteArray): Boolean = if (bulk.size >= bulkRoom) false else { bulk.addLast(message); true }
        override val canSendFiles get() = canFiles
        override fun close() { closed = true }
    }

    private val downloads by lazy { tmp.newFolder("Goldenage BBS", "downloads") }
    private val guest by lazy { BbsGuest(FileInbox(downloads)) }
    private lateinit var link: Link

    private fun connect(canFiles: Boolean = true, bulkRoom: Int = 3) {
        link = Link(canFiles, bulkRoom)
        assertTrue(host.join(friendKey, "Mike", link))
        run()
    }

    /** One exchange round after another until quiet: control first, then file bytes, both ways. */
    private fun run(rounds: Int = 10_000) {
        repeat(rounds) {
            host.pump()
            var moved = false
            while (link.control.isNotEmpty()) { guest.receive(link.control.removeFirst()); moved = true }
            while (link.bulk.isNotEmpty()) { guest.receiveBulk(link.bulk.removeFirst()); moved = true }
            var room = 3
            guest.pump { b -> if (room-- > 0) { host.receiveBulk(friendKey, b); moved = true; true } else false }
            if (!moved && link.bulk.isEmpty()) return
        }
    }

    private fun say(bytes: ByteArray) { host.receive(friendKey, bytes); run() }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    private fun publish(area: FileAreas.Area, name: String, bytes: ByteArray, claimedSha: ByteArray = sha(bytes)): FileAreas.Entry {
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        return areas.publish(area.id, name, FileAreas.LocalFile(f), claimedSha)
    }

    private fun memorySource(bytes: ByteArray) = object : FileAreas.Source {
        override val size = bytes.size.toLong()
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            if (offset >= bytes.size) return -1
            val n = minOf(length, bytes.size - offset.toInt())
            bytes.copyInto(into, 0, offset.toInt(), offset.toInt() + n)
            return n
        }
    }

    private fun leftovers(folder: File) = folder.listFiles()!!.filter { it.name.startsWith(".part-") }

    // ---- downloads ---------------------------------------------------------------------------------------------------

    @Test fun aDownloadArrivesWholeAndChecked() {
        val area = areas.createArea("Games", isPrivate = false)
        val bytes = Random(1).nextBytes(1_000_000 + 12_345)
        val entry = publish(area, "Tiger Woods PGA Tour 06.iso", bytes)
        connect()
        assertEquals(listOf("Games"), guest.areas.map { it.name })
        say(guest.listFiles(area.id))
        assertEquals(listOf(entry.id to bytes.size.toLong()), guest.files[area.id]!!.map { it.id to it.size })
        say(guest.download(entry.id))
        assertEquals(1L, guest.savedRevision)
        val got = guest.downloaded.single()
        assertEquals("Tiger Woods PGA Tour 06.iso", got.name)
        assertArrayEquals(bytes, got.readBytes())
        assertTrue(leftovers(downloads).isEmpty())
    }

    @Test fun aDownloadWithTheWrongHashIsNotKept() {
        val area = areas.createArea("Games", isPrivate = false)
        val entry = publish(area, "a.bin", Random(2).nextBytes(200_000), claimedSha = ByteArray(32))
        connect()
        say(guest.download(entry.id))
        assertTrue(guest.downloaded.isEmpty())
        assertEquals(0L, guest.savedRevision)
        assertEquals(1, guest.downloadsFailed.size)
        assertTrue("nothing left behind", downloads.listFiles()!!.isEmpty())
    }

    @Test fun downloadsNeverOverwrite() {
        val area = areas.createArea("Games", isPrivate = false)
        val entry = publish(area, "save.srm", Random(3).nextBytes(1_000))
        connect()
        say(guest.download(entry.id))
        say(guest.download(entry.id))
        assertEquals(listOf("save.srm", "save (2).srm"), guest.downloaded.map { it.name })
    }

    @Test fun filesNeedTheDirectConnection() {
        val area = areas.createArea("Games", isPrivate = false, uploads = tmp.newFolder("up1"))
        val entry = publish(area, "a.bin", ByteArray(10))
        connect(canFiles = false)
        say(guest.download(entry.id))
        say(guest.upload(area.id, "b.bin", memorySource(ByteArray(10)), sha(ByteArray(10))))
        assertEquals(listOf("needs-direct", "needs-direct"), guest.refusals)
    }

    @Test fun oneDownloadAtATime() {
        val area = areas.createArea("Games", isPrivate = false)
        val big = publish(area, "big.bin", Random(4).nextBytes(2_000_000))
        val small = publish(area, "small.bin", ByteArray(5))
        connect(bulkRoom = 1)
        host.receive(friendKey, guest.download(big.id))
        host.receive(friendKey, guest.download(small.id))
        run()
        assertEquals(listOf("busy"), guest.refusals)
        assertEquals(listOf("big.bin"), guest.downloaded.map { it.name })
    }

    @Test fun aFileUnpublishedMidDownloadStopsAndLeavesNothing() {
        val area = areas.createArea("Games", isPrivate = false)
        val entry = publish(area, "big.bin", Random(5).nextBytes(1_000_000))
        connect(bulkRoom = 1)
        host.receive(friendKey, guest.download(entry.id))
        run(rounds = 3)
        areas.unpublish(entry.id)
        run()
        assertEquals(listOf("gone"), guest.refusals)
        assertTrue(guest.downloaded.isEmpty())
        assertTrue("the partial file is deleted", downloads.listFiles()!!.isEmpty())
    }

    @Test fun whatAFriendMayNotSeeLooksLikeNothingAtAll() {
        val secret = areas.createArea("Secret", isPrivate = true)
        val entry = publish(secret, "secret.bin", ByteArray(5))
        connect()
        assertTrue("not even listed", guest.areas.isEmpty())
        say(guest.listFiles(secret.id))
        say(guest.download(entry.id))
        say(guest.download("0123456789abcdef"))
        assertEquals(listOf("not-found", "not-found", "not-found"), guest.notices)
        areas.assign(secret.id, com.goldenageretro.peer.relay.NostrEvent.hex(friendKey))
        say(guest.download(entry.id))
        assertEquals("once assigned it downloads", listOf("secret.bin"), guest.downloaded.map { it.name })
    }

    /** Storage is read one chunk at a time as the channel takes it, never the whole file (INV-231). */
    @Test fun aDownloadReadsStorageOnlyAsTheChannelTakesIt() {
        val area = areas.createArea("Games", isPrivate = false)
        val bytes = Random(6).nextBytes(3_000_000)
        var reads = 0
        var largest = 0
        val counting = object : FileAreas.Source {
            val inner = memorySource(bytes)
            override val size = inner.size
            override fun read(offset: Long, into: ByteArray, length: Int): Int { reads++; largest = maxOf(largest, length); return inner.read(offset, into, length) }
        }
        val entry = areas.publish(area.id, "big.bin", counting, sha(bytes))
        connect(bulkRoom = 2)
        host.receive(friendKey, guest.download(entry.id))
        host.pump()
        assertTrue("reads only what fits: $reads", reads <= 3)
        run()
        assertTrue("never more than a chunk at a time: $largest", largest <= SessionProtocol.Bulk.CHUNK)
        assertArrayEquals(bytes, guest.downloaded.single().readBytes())
    }

    // ---- uploads -----------------------------------------------------------------------------------------------------

    @Test fun anUploadLandsInItsFolderCheckedAndNeverOverwrites() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        val bytes = Random(7).nextBytes(500_000)
        connect()
        say(guest.upload(area.id, "my save.srm", memorySource(bytes), sha(bytes)))
        say(guest.upload(area.id, "my save.srm", memorySource(bytes), sha(bytes)))
        assertEquals(listOf("my save.srm", "my save (2).srm"), guest.uploaded)
        assertArrayEquals(bytes, File(folder, "my save (2).srm").readBytes())
        assertTrue(leftovers(folder).isEmpty())
    }

    @Test fun anUploadWithTheWrongHashIsDeleted() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        connect()
        say(guest.upload(area.id, "x.bin", memorySource(ByteArray(70_000) { 1 }), ByteArray(32)))
        assertEquals(1, guest.uploadFailed)
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    /** Dirty Stream and Zip Slip: a friend's name can only ever name one file inside the upload folder. */
    @Test fun hostileNamesStayInsideTheFolder() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        connect()
        val rlo = String(Character.toChars(0x202E))
        val names = listOf("../../evil.sh", "..\\..\\win.ini", "/data/data/app/shared_prefs/x.xml", "a/b/c.txt", "photo" + rlo + "gpj.exe",
            ".hidden", "CON", "x".repeat(300) + ".bin")
        for ((i, name) in names.withIndex()) {
            val data = byteArrayOf(i.toByte())
            now += 1_000
            say(guest.upload(area.id, name, memorySource(data), sha(data)))
        }
        val saved = folder.listFiles()!!
        assertEquals(names.size, saved.size)
        for (f in saved) {
            assertEquals("inside the folder: ${f.name}", folder.canonicalFile, f.canonicalFile.parentFile)
            assertTrue("no separator: ${f.name}", '/' !in f.name && '\\' !in f.name)
            assertTrue("no hidden name: ${f.name}", !f.name.startsWith("."))
            assertTrue("no invisible character: ${f.name}", f.name.none { Character.getType(it) == Character.FORMAT.toInt() })
            assertTrue("at most 100 characters", f.name.length <= SafeName.MAX)
        }
        assertTrue("the extension survives the length cut", saved.any { it.name.endsWith(".bin") && it.name.length == SafeName.MAX })
        for (bad in listOf("", ".", "..", "   ")) assertEquals("\"$bad\" refused", null, SafeName.of(bad))
    }

    @Test fun uploadsGoOnlyWhereTheSysopAllowed() {
        val noUploads = areas.createArea("Games", isPrivate = false)
        val secret = areas.createArea("Secret uploads", isPrivate = true, uploads = tmp.newFolder("secret"))
        connect()
        say(guest.upload(noUploads.id, "a.bin", memorySource(ByteArray(3)), sha(ByteArray(3))))
        say(guest.upload(secret.id, "a.bin", memorySource(ByteArray(3)), sha(ByteArray(3))))
        assertEquals(listOf("not-found", "not-found"), guest.notices)
    }

    @Test fun anUploadTooLargeIsRefusedBeforeAnyByteMoves() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        connect()
        val huge = object : FileAreas.Source {
            override val size = FileInbox.MAX_SIZE + 1
            override fun read(offset: Long, into: ByteArray, length: Int): Int = throw AssertionError("read before acceptance")
        }
        say(guest.upload(area.id, "huge.iso", huge, ByteArray(32)))
        assertEquals(listOf("not-accepted"), guest.refusals)
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    @Test fun uploadBytesOutOfOrderOrUnknownEndTheUpload() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        connect()
        host.receive(friendKey, guest.upload(area.id, "x.bin", memorySource(ByteArray(100_000)), sha(ByteArray(100_000))))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        host.receiveBulk(friendKey, SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD, "ffffffffffffffff", 0, ByteArray(10), 10))
        run()
        assertTrue("an unknown transfer id is ignored; the real upload completes", guest.uploaded.isNotEmpty())
        // Now a real upload whose bytes arrive out of order.
        host.receive(friendKey, guest.upload(area.id, "y.bin", memorySource(ByteArray(10)), sha(ByteArray(10))))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        val upId = guestUploadId()
        host.receiveBulk(friendKey, SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD, upId, 5, ByteArray(5), 5))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        assertEquals(1, guest.uploadFailed)
        assertTrue(leftovers(folder).isEmpty())
    }

    private fun guestUploadId(): String {
        val f = BbsGuest::class.java.getDeclaredField("upload").apply { isAccessible = true }.get(guest)!!
        return f.javaClass.getDeclaredField("id").apply { isAccessible = true }.get(f) as String
    }

    @Test fun aFriendLeavingMidUploadLeavesNothingBehind() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        connect()
        host.receive(friendKey, guest.upload(area.id, "x.bin", memorySource(ByteArray(300_000)), sha(ByteArray(300_000))))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        guest.pump { b -> host.receiveBulk(friendKey, b); false } // one chunk only
        host.kick(friendKey)
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    /** A refusal or not-found ends only the request it names (found by the tests: "busy" cancelled a running download). */
    @Test fun anAnswerAboutOneRequestNeverCancelsAnother() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Both", isPrivate = false, uploads = folder)
        val data = Random(9).nextBytes(400_000)
        connect()
        val request = guest.upload(area.id, "keep.bin", memorySource(data), sha(data)) // pending: not yet accepted
        host.receive(friendKey, guest.download("0123456789abcdef")) // answered first: not found, about a download
        host.receive(friendKey, request)
        run()
        assertEquals("the upload still completed", listOf("keep.bin"), guest.uploaded)
    }

    /** A refusal of an older upload request never cancels the newer one (deterministic order of events). */
    @Test fun aRefusalOfAnOlderUploadNeverCancelsTheNewerOne() {
        val tight = areas.createArea("Tiny", isPrivate = false, uploads = tmp.newFolder("tiny"))
        val roomy = areas.createArea("Roomy", isPrivate = false, uploads = tmp.newFolder("roomy"))
        val huge = object : FileAreas.Source {
            override val size = FileInbox.MAX_SIZE + 1
            override fun read(offset: Long, into: ByteArray, length: Int): Int = -1
        }
        val data = Random(10).nextBytes(100_000)
        connect()
        val older = guest.upload(tight.id, "too big.iso", huge, ByteArray(32))
        val newer = guest.upload(roomy.id, "fits.bin", memorySource(data), sha(data)) // replaces the pending request
        host.receive(friendKey, older) // refused: not accepted, about the Tiny area
        host.receive(friendKey, newer)
        run()
        assertEquals(listOf("not-accepted"), guest.refusals)
        assertEquals("the newer upload still completed", listOf("fits.bin"), guest.uploaded)
    }

    @Test fun charactersNoFileSystemAcceptsBecomeUnderscores() {
        val hostile = "a:b*c?d<e>f|g" + '\"' + "h/i" + '\\' + "j.txt"
        assertEquals("a_b_c_d_e_f_g_h_i_j.txt", SafeName.of(hostile))
    }

    @Test fun oneUploadAtATime() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        connect()
        host.receive(friendKey, guest.upload(area.id, "first.bin", memorySource(ByteArray(300_000)), sha(ByteArray(300_000))))
        host.receive(friendKey, SessionProtocol.encode(SessionProtocol.UPLOAD, mapOf("area" to area.id, "name" to "second.bin", "size" to 5L,
            "sha256" to SessionProtocol.hex(sha(ByteArray(5))))))
        run()
        assertEquals(listOf("busy"), guest.refusals)
        assertEquals(listOf("first.bin"), guest.uploaded)
    }

    @Test fun downloadOffsetsMustLieInsideTheFile() {
        val area = areas.createArea("Games", isPrivate = false)
        val entry = publish(area, "a.bin", ByteArray(100))
        connect()
        say(guest.download(entry.id, offset = 101))
        say(guest.download(entry.id, offset = -1))
        assertEquals(listOf("bad-offset", "bad-offset"), guest.refusals)
    }

    /** A chunk from another transfer, even at exactly the right offset, is never written into this download. */
    @Test fun strayBytesFromAnotherTransferAreIgnored() {
        val area = areas.createArea("Games", isPrivate = false)
        val bytes = Random(11).nextBytes(200_000)
        val entry = publish(area, "a.bin", bytes)
        connect(bulkRoom = 1)
        host.receive(friendKey, guest.download(entry.id))
        run(rounds = 1)
        val written = guestDownloadWritten()
        guest.receiveBulk(SessionProtocol.Bulk.encode(SessionProtocol.Bulk.DOWNLOAD, "0000000000000000", written, ByteArray(10) { 9 }, 10))
        run()
        assertArrayEquals(bytes, guest.downloaded.single().readBytes())
    }

    private fun guestDownloadWritten(): Long {
        val d = BbsGuest::class.java.getDeclaredField("download").apply { isAccessible = true }.get(guest)!!
        val incoming = d.javaClass.getDeclaredField("incoming").apply { isAccessible = true }.get(d) as FileInbox.Incoming
        return incoming.written
    }

    /** A name in the host's listing is cleaned before the friend sees it. */
    @Test fun namesInListingsAreCleaned() {
        connect()
        val rlo = String(Character.toChars(0x202E))
        guest.receive(SessionProtocol.encode(SessionProtocol.FILES, mapOf("area" to "x", "files" to listOf(
            mapOf("id" to "1", "name" to "../../photo" + rlo + "gpj.exe", "size" to 1L)))))
        val name = guest.files["x"]!!.single().name
        assertTrue("no separator or override: $name", '/' !in name && name.none { Character.getType(it) == Character.FORMAT.toInt() })
    }

    @Test fun zeroByteFilesWorkBothWays() {
        val folder = tmp.newFolder("uploads")
        val area = areas.createArea("Both", isPrivate = false, uploads = folder)
        val empty = publish(area, "empty.txt", ByteArray(0))
        connect()
        say(guest.download(empty.id))
        say(guest.upload(area.id, "nothing.txt", memorySource(ByteArray(0)), sha(ByteArray(0))))
        assertEquals(listOf("empty.txt"), guest.downloaded.map { it.name })
        assertEquals(listOf("nothing.txt"), guest.uploaded)
    }

    /** A delayed terminal reply must not take ownership from a newer accepted upload (695, INV-264). */
    @Test fun anOldUploadSuccessNeverCompletesANewerUpload() {
        val folder = tmp.newFolder("reply-success")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        val bytes = Random(695).nextBytes(65_536)
        connect()
        host.receive(friendKey, guest.upload(area.id, "first.bin", memorySource(bytes), sha(bytes)))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        val oldId = guestUploadId()
        run()
        host.receive(friendKey, guest.upload(area.id, "second.bin", memorySource(bytes), sha(bytes)))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        val activeId = guestUploadId()
        guest.receive(SessionProtocol.encode(SessionProtocol.UPLOADED, mapOf("upload" to oldId, "name" to "stale.bin")))
        assertEquals("695 stale success is not a new completion", listOf("first.bin"), guest.uploaded)
        assertEquals(1L, guest.sentRevision)
        assertEquals(activeId, guestUploadId())
        run()
        assertEquals(listOf("first.bin", "second.bin"), guest.uploaded)
        assertArrayEquals(bytes, File(folder, "second.bin").readBytes())
    }

    @Test fun anOldUploadFailureNeverCancelsANewerUpload() {
        val folder = tmp.newFolder("reply-failure")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        val bytes = Random(696).nextBytes(65_536)
        connect()
        host.receive(friendKey, guest.upload(area.id, "first.bin", memorySource(bytes), sha(bytes)))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        val oldId = guestUploadId()
        run()
        host.receive(friendKey, guest.upload(area.id, "second.bin", memorySource(bytes), sha(bytes)))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        val activeId = guestUploadId()
        guest.receive(SessionProtocol.encode(SessionProtocol.UPLOAD_FAILED, mapOf("upload" to oldId)))
        assertEquals("695 stale failure is not current failure", 0, guest.uploadFailed)
        assertEquals(activeId, guestUploadId())
        run()
        assertEquals(listOf("first.bin", "second.bin"), guest.uploaded)
        assertArrayEquals(bytes, File(folder, "second.bin").readBytes())
    }

    @Test fun aSuccessWithoutAnUploadIdNeverCompletesAPendingRequest() {
        val folder = tmp.newFolder("missing-success-id")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        val bytes = byteArrayOf(3, 4, 5)
        connect()
        val request = guest.upload(area.id, "pending.bin", memorySource(bytes), sha(bytes))
        guest.receive(SessionProtocol.encode(SessionProtocol.UPLOADED, mapOf("name" to "not-saved.bin")))
        assertTrue("695 missing success id is not a receipt", guest.uploaded.isEmpty())
        assertEquals(area.id, guest.sending?.area)
        say(request)
        assertArrayEquals(bytes, File(folder, "pending.bin").readBytes())
    }

    @Test fun aFailureWithoutAnUploadIdNeverCancelsAPendingRequest() {
        val folder = tmp.newFolder("missing-failure-id")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        val bytes = byteArrayOf(6, 7, 8)
        connect()
        val request = guest.upload(area.id, "pending.bin", memorySource(bytes), sha(bytes))
        guest.receive(SessionProtocol.encode(SessionProtocol.UPLOAD_FAILED))
        assertEquals("695 missing failure id is not this request", 0, guest.uploadFailed)
        assertEquals(area.id, guest.sending?.area)
        say(request)
        assertArrayEquals(bytes, File(folder, "pending.bin").readBytes())
    }

    @Test fun aMatchingSuccessBeforeItsBytesNeverReportsASavedUpload() {
        val folder = tmp.newFolder("premature-success")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        val bytes = Random(697).nextBytes(65_536)
        connect()
        host.receive(friendKey, guest.upload(area.id, "actual.bin", memorySource(bytes), sha(bytes)))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        val activeId = guestUploadId()
        guest.receive(SessionProtocol.encode(SessionProtocol.UPLOADED, mapOf("upload" to activeId, "name" to "premature.bin")))
        assertTrue("695 receipt cannot precede sent bytes", guest.uploaded.isEmpty())
        assertEquals(activeId, guestUploadId())
        run()
        assertEquals(listOf("actual.bin"), guest.uploaded)
        assertArrayEquals(bytes, File(folder, "actual.bin").readBytes())
    }

    @Test fun duplicateTerminalRepliesNeverAddAnotherUploadResult() {
        val folder = tmp.newFolder("duplicate-receipts")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        val bytes = byteArrayOf(9, 10)
        connect()
        host.receive(friendKey, guest.upload(area.id, "once.bin", memorySource(bytes), sha(bytes)))
        while (link.control.isNotEmpty()) guest.receive(link.control.removeFirst())
        val id = guestUploadId()
        run()
        guest.receive(SessionProtocol.encode(SessionProtocol.UPLOADED, mapOf("upload" to id, "name" to "duplicate.bin")))
        guest.receive(SessionProtocol.encode(SessionProtocol.UPLOAD_FAILED, mapOf("upload" to id)))
        assertEquals("695 terminal receipt is counted once", listOf("once.bin"), guest.uploaded)
        assertEquals(1L, guest.sentRevision)
        assertEquals(0, guest.uploadFailed)
        assertEquals(listOf("once.bin"), folder.listFiles()!!.map { it.name })
        assertArrayEquals(bytes, File(folder, "once.bin").readBytes())
    }

    @Test fun randomBulkFramesNeverCrash() {
        val r = Random(68)
        connect()
        repeat(5_000) {
            val junk = ByteArray(r.nextInt(0, 200)).also(r::nextBytes)
            host.receiveBulk(friendKey, junk); guest.receiveBulk(junk)
            SessionProtocol.Bulk.decode(junk)
        }
    }
    @Test fun receiptRevisionsContinueAfterTheDisplayHistoryIsFull() {
        val folder = tmp.newFolder("receipt-history")
        val area = areas.createArea("Uploads", isPrivate = false, uploads = folder)
        val empty = ByteArray(0)
        connect()
        repeat(BbsGuest.MAX_NOTES + 1) {
            say(guest.upload(area.id, "file-$it.zip", memorySource(empty), sha(empty)))
        }
        assertEquals(BbsGuest.MAX_NOTES, guest.uploaded.size)
        assertEquals(BbsGuest.MAX_NOTES.toLong() + 1, guest.sentRevision)
    }

    @Test fun failedDownloadCountOutlivesItsBoundedHistoryWithoutCreatingSuccess() {
        val area = areas.createArea("Downloads", isPrivate = false)
        val entry = publish(area, "bad.bin", ByteArray(0), claimedSha = ByteArray(32))
        connect()
        repeat(BbsGuest.MAX_NOTES + 1) { say(guest.download(entry.id)) }
        assertEquals(BbsGuest.MAX_NOTES, guest.downloadsFailed.size)
        assertEquals(BbsGuest.MAX_NOTES + 1, guest.saveFailureRevision)
        assertEquals(0L, guest.savedRevision)
    }

}
