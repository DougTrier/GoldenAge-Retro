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
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Behavioral regression tests for unified audit remediations in Private BBS:
 * - ASTRA-BBS-04: PhoneBook.answered() rolls back/reconciles cleanly on failed save (never throws or desyncs pins).
 * - ASTRA-BBS-06: Direct upload authorization withdrawal mid-transfer abandons partial & publishes nothing.
 * - DEEPSEEK-040 / ASTRA-BBS-05: HostTransfers.pump() isolates IOException & early EOF; BbsGuest clears failed uploads.
 * - DEEPSEEK-041: SafeName.of() strips FAT-illegal trailing dots before and after truncation.
 */
class BbsRemediationRegressionTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_800_000_000_000L
    private val friendKey = ByteArray(32) { 9 }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    @Test fun phoneBookAnsweredRollsBackMemoryWhenDataFlushFails() {
        val dir = tmp.newFolder("book")
        var failData = false
        val store = BbsStateStore(
            dir,
            syncFolder = {},
            syncData = { stream -> if (failData) throw IOException("disk full"); stream.fd.sync() },
        )
        val book = PhoneBook.open(store, { now })
        val firstKey = ByteArray(32) { 1 }
        assertTrue(book.answered("555-010-0001", firstKey, "Alpha"))

        failData = true
        val secondKey = ByteArray(32) { 2 }
        // Must NOT throw IOException; must roll back memory to match durable disk state (ASTRA-BBS-04)
        assertFalse(book.answered("555-010-0002", secondKey, "Beta"))
        assertNull("Unsaved pin must not remain in memory", book.pinned("555-010-0002"))
        assertNotNull("Prior durable pin must remain intact", book.pinned("555-010-0001"))

        val reopened = PhoneBook.open(BbsStateStore(dir, syncFolder = {}), { now })
        assertNull(reopened.pinned("555-010-0002"))
        assertTrue(reopened.pinned("555-010-0001")!!.contentEquals(firstKey))
    }

    @Test fun directUploadWithdrawalMidTransferPublishesNothingAndFailsUpload() {
        val drop = tmp.newFolder("drop")
        val files = FileAreas().apply { uploadFolder = { DirectoryFolder(drop) } }
        val host = BbsHost("Test BBS", "hi", TrustStore { now }, BoardStore { now }, { now }, files)
        val control = ArrayDeque<ByteArray>()
        val guest = BbsGuest(FileInbox(tmp.newFolder("dl")))
        assertTrue(host.join(friendKey, "Peer", object : BbsHost.Channel {
            override fun send(message: ByteArray): Boolean { control.addLast(message); return true }
            override fun sendBulk(message: ByteArray): Boolean = true
            override val canSendFiles get() = true
            override fun close() {}
        }))
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        val area = host.createArea("Saves", isPrivate = false)
        host.setAreaUploads(area.id, true)
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        val payload = ByteArray(SessionProtocol.Bulk.CHUNK * 2) { (it % 251).toByte() }
        val src = FileAreas.LocalFile(tmp.newFile().apply { writeBytes(payload) })
        host.receive(friendKey, guest.upload(area.id, "zelda.srm", src, sha(payload)))
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        // Send only first chunk, then SYSOP withdraws upload permission BEFORE second chunk arrives (ASTRA-BBS-06)
        var sentOne = false
        guest.pump { chunk ->
            if (sentOne) false else {
                sentOne = true
                host.receiveBulk(friendKey, chunk)
                true
            }
        }
        host.setAreaUploads(area.id, false)

        // Finish pumping remaining bytes -> host must reject and abandon partial!
        guest.pump { chunk -> host.receiveBulk(friendKey, chunk); true }
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        assertTrue("Withdrawn direct upload must never publish any file", drop.list()!!.isEmpty())
        assertTrue(guest.uploaded.isEmpty())
        assertEquals(1, guest.uploadFailed)
    }

    @Test fun directUploadAreaRenameMidTransferPublishesNothing() {
        val drop = tmp.newFolder("drop-rename")
        val files = FileAreas().apply { uploadFolder = { DirectoryFolder(drop) } }
        val host = BbsHost("Test BBS", "hi", TrustStore { now }, BoardStore { now }, { now }, files)
        val control = ArrayDeque<ByteArray>()
        val guest = BbsGuest(FileInbox(tmp.newFolder("dl-rename")))
        assertTrue(host.join(friendKey, "Peer", object : BbsHost.Channel {
            override fun send(message: ByteArray): Boolean { control.addLast(message); return true }
            override fun sendBulk(message: ByteArray): Boolean = true
            override val canSendFiles get() = true
            override fun close() {}
        }))
        while (control.isNotEmpty()) guest.receive(control.removeFirst())
        val area = host.createArea("Saves", isPrivate = false)
        host.setAreaUploads(area.id, true)
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        val payload = ByteArray(SessionProtocol.Bulk.CHUNK * 2) { (it % 251).toByte() }
        val src = FileAreas.LocalFile(tmp.newFile().apply { writeBytes(payload) })
        host.receive(friendKey, guest.upload(area.id, "metroid.srm", src, sha(payload)))
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        var sentOne = false
        guest.pump { chunk ->
            if (sentOne) false else { sentOne = true; host.receiveBulk(friendKey, chunk); true }
        }
        host.renameArea(area.id, "RenamedSaves")
        guest.pump { chunk -> host.receiveBulk(friendKey, chunk); true }
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        assertTrue("Renamed area mid-upload must not publish into stale folder", drop.list()!!.isEmpty())
        assertEquals(1, guest.uploadFailed)
    }

    @Test fun hostDownloadIoExceptionAndEarlyEofDoNotCrashAndRefuseCleanly() {
        val files = FileAreas()
        val host = BbsHost("Test BBS", "hi", TrustStore { now }, BoardStore { now }, { now }, files)
        val control = ArrayDeque<ByteArray>()
        val guest = BbsGuest(FileInbox(tmp.newFolder("dl")))
        assertTrue(host.join(friendKey, "Peer", object : BbsHost.Channel {
            override fun send(message: ByteArray): Boolean { control.addLast(message); return true }
            override fun sendBulk(message: ByteArray): Boolean = true
            override val canSendFiles get() = true
            override fun close() {}
        }))
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        val area = host.createArea("ROMs", isPrivate = false)
        val throwingSource = object : FileAreas.Source {
            override val size: Long = 1024L
            override fun read(offset: Long, into: ByteArray, length: Int): Int {
                throw IOException("SD card ejected")
            }
        }
        val entry = files.publish(area.id, "broken.bin", throwingSource, sha(ByteArray(1024)))
        host.receive(friendKey, guest.download(entry.id))
        while (control.isNotEmpty()) guest.receive(control.removeFirst())

        // pump() must NOT throw IOException (DEEPSEEK-040) and must refuse the guest cleanly (ASTRA-BBS-05)
        host.pump()
        while (control.isNotEmpty()) guest.receive(control.removeFirst())
        assertTrue("Expected unreadable refusal, got: ${guest.refusals}", "unreadable" in guest.refusals)
        assertNull("Guest download must clear on unreadable refusal", guest.downloading)
    }

    @Test fun guestUploadEarlyEofClearsTransferAndIncrementsFailureCount() {
        val guest = BbsGuest(FileInbox(tmp.newFolder("dl")))
        val truncatedSource = object : FileAreas.Source {
            override val size: Long = 2048L
            override fun read(offset: Long, into: ByteArray, length: Int): Int = 0
        }
        guest.upload("a1", "short.bin", truncatedSource, sha(ByteArray(2048)))
        val readyMsg = SessionProtocol.encode(
            SessionProtocol.UPLOAD_READY,
            mapOf("area" to "a1", "upload" to "0123456789abcdef"),
        )
        guest.receive(readyMsg)
        guest.pump { true }
        assertNull("Early EOF upload must clear instead of sticking transferActive", guest.sending)
        assertEquals(1, guest.uploadFailed)
    }

    @Test fun safeNameStripsFatIllegalTrailingDotsBeforeAndAfterTruncation() {
        assertEquals("save", SafeName.of("save."))
        assertEquals("save", SafeName.of("save. . "))
        assertNull(SafeName.of("..."))
        val longWithDots = "a".repeat(SafeName.MAX - 2) + "...txt"
        val truncated = SafeName.of(longWithDots)
        assertNotNull(truncated)
        assertFalse("Truncated SafeName must never end with a dot: $truncated", truncated!!.endsWith("."))
        assertTrue(truncated.length <= SafeName.MAX)
    }
}
