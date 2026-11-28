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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Replacement must retire the old channel's transfers before the same peer joins (baseline699; INV-264/311). */
class HostReplacementTransferTest {
    @get:Rule val tmp = TemporaryFolder()
    private val peer = ByteArray(32) { 1 }
    private val other = ByteArray(32) { 2 }
    private val files = FileAreas()
    private val host = BbsHost("BBS", "hello", TrustStore { 1000L }, BoardStore { 1000L }, { 1000L }, files)

    private class Channel(private val acceptBulk: Boolean = true) : BbsHost.Channel {
        val control = ArrayList<ByteArray>()
        val bulk = ArrayList<ByteArray>()
        var closed = false
        override val canSendFiles = true
        override fun send(message: ByteArray): Boolean { control.add(message); return true }
        override fun sendBulk(message: ByteArray): Boolean {
            if (!acceptBulk) return false
            bulk.add(message)
            return true
        }
        override fun close() { closed = true }
        fun messages(type: String) = control.mapNotNull {
            (SessionProtocol.decode(it, setOf(type)) as? SessionProtocol.Decoded.Message)?.fields
        }
    }

    private fun join(key: ByteArray = peer, acceptBulk: Boolean = true): Channel = Channel(acceptBulk).also {
        assertTrue(host.join(key, "friend", it))
    }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun upload(area: FileAreas.Area, key: ByteArray = peer, bytes: ByteArray = byteArrayOf(1, 2, 3)) {
        host.receive(key, SessionProtocol.encode(SessionProtocol.UPLOAD, mapOf(
            "area" to area.id, "name" to "received.bin", "size" to bytes.size.toLong(), "sha256" to SessionProtocol.hex(sha(bytes)))))
    }
    private fun download(entry: FileAreas.Entry) = host.receive(peer,
        SessionProtocol.encode(SessionProtocol.DOWNLOAD, mapOf("file" to entry.id, "offset" to 0L)))
    private fun partials(folder: File) = folder.listFiles()!!.filter { FileInbox.isPartial(it.name) }
    private fun entry(source: FileAreas.Source? = null): FileAreas.Entry {
        val data = byteArrayOf(3, 4, 5)
        val own = source ?: FileAreas.LocalFile(tmp.newFile().also { it.writeBytes(data) })
        return files.publish(files.createArea("Downloads", false).id, "download.bin", own, sha(data))
    }

    @Test fun replacementAbandonsTheOldUploadImmediately() {
        val folder = tmp.newFolder()
        val area = files.createArea("Uploads", false, folder)
        val old = join()
        upload(area)
        assertEquals(1, partials(folder).size)
        join()
        assertTrue(old.closed)
        assertTrue("replacement must remove its old partial before any pump", partials(folder).isEmpty())
    }

    @Test fun replacementDoesNotReceiveOrReadTheOldDownload() {
        var reads = 0
        val file = entry(object : FileAreas.Source {
            override val size = 3L
            override fun read(offset: Long, into: ByteArray, length: Int): Int {
                reads++
                repeat(length) { into[it] = (it + 3).toByte() }
                return length
            }
        })
        join(acceptBulk = false)
        download(file)
        host.pump()
        assertEquals(1, reads)
        val replacement = join()
        host.pump()
        assertTrue("old queued bytes cannot cross to the replacement channel", replacement.bulk.isEmpty())
        assertEquals("old source cannot be read again", 1, reads)
    }

    @Test fun replacementCanStartItsOwnUpload() {
        val area = files.createArea("Uploads", false, tmp.newFolder())
        join()
        upload(area)
        val replacement = join()
        upload(area)
        assertTrue("old upload must not keep the new request busy", replacement.messages(SessionProtocol.REFUSED).isEmpty())
        assertEquals(1, replacement.messages(SessionProtocol.UPLOAD_READY).size)
    }

    @Test fun replacementCanStartItsOwnDownload() {
        val file = entry()
        join(acceptBulk = false)
        download(file)
        val replacement = join()
        download(file)
        assertTrue("old download must not keep the new request busy", replacement.messages(SessionProtocol.REFUSED).isEmpty())
        assertEquals(1, replacement.messages(SessionProtocol.DOWNLOAD_START).size)
    }

    @Test fun replacingOneFriendPreservesTheOtherFriendsPartial() {
        host.limit = 2
        val folder = tmp.newFolder()
        val area = files.createArea("Uploads", false, folder)
        join()
        val otherChannel = join(other)
        upload(area, other)
        val originalPartial = partials(folder).single()
        join()
        assertFalse(otherChannel.closed)
        assertEquals(listOf(originalPartial), partials(folder))
        host.receiveBulk(other, SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD,
            otherChannel.messages(SessionProtocol.UPLOAD_READY).single()["upload"] as String, 0L, byteArrayOf(1, 2, 3), 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), File(folder, "received.bin").readBytes())
    }

    @Test fun replacementPreservesAnAlreadyPublishedFile() {
        val folder = tmp.newFolder()
        val area = files.createArea("Uploads", false, folder)
        val channel = join()
        upload(area)
        host.receiveBulk(peer, SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD,
            channel.messages(SessionProtocol.UPLOAD_READY).single()["upload"] as String, 0L, byteArrayOf(1, 2, 3), 3))
        assertEquals(1, channel.messages(SessionProtocol.UPLOADED).size)
        join()
        assertArrayEquals(byteArrayOf(1, 2, 3), File(folder, "received.bin").readBytes())
        assertTrue(partials(folder).isEmpty())
    }
}
