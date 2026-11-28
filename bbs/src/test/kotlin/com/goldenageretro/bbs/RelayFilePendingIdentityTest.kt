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

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Pending observability uses the accepted live identity, before any payload read or publication (700; INV-218/264). */
class RelayFilePendingIdentityTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun pendingUploadSnapshotsPublishTheAcceptedTransferBeforeBulkReads() {
        val now = 0L
        val files = FileAreas()
        val directory = tmp.newFolder()
        val area = files.createArea("Owned uploads", false, directory)
        files.relayUploadTarget = { FileAreas.RelayUploadTarget(DirectoryFolder(directory)) { "fixed-generation" } }
        val host = BbsHost("BBS", "hello", TrustStore { now }, BoardStore { now }, { now }, files)
        val normal = ArrayDeque<ByteArray>()
        val selected = ArrayDeque<ByteArray>()
        val channel = object : BbsHost.Channel {
            override val relayFileControlOnly = true
            override val relayFileLimit = 65_536L
            override fun send(message: ByteArray): Boolean { normal.addLast(message); return true }
            override fun sendFileControl(message: ByteArray): Boolean { selected.addLast(message); return true }
            override fun close() {}
        }
        val guest = BbsGuest(elapsed = { now })
        val key = ByteArray(32) { 7 }
        val bytes = byteArrayOf(0, 1, 2, 3, 4, 5, 6)
        var reads = 0
        val source = object : FileAreas.Source {
            override val size = bytes.size.toLong()
            override fun read(offset: Long, into: ByteArray, length: Int): Int {
                reads++
                throw AssertionError("pending identity must be observable before source reads")
            }
        }
        guest.waitForRelayFiles(); guest.relayFileLimit = channel.relayFileLimit
        assertTrue(host.join(key, "friend", channel))
        while (normal.isNotEmpty()) guest.receive(normal.removeFirst())
        assertEquals(BbsGuest.State.IN, guest.state)
        try {
            assertTrue(guest.queueRelayUpload(area.id, "upload.bin", source, MessageDigest.getInstance("SHA-256").digest(bytes)))
            val initial = checkNotNull(guest.relayFileDispositions["upload"])
            assertEquals(RelayFileDisposition.Result.PENDING, initial.result)
            assertNull("the original request has no allocated transfer", initial.transfer)
            val requests = ArrayList<ByteArray>(); guest.pumpRelayControl { requests += it; true }
            assertEquals(1, requests.size)
            host.receiveFileControl(key, channel, requests.single())
            host.pump()
            assertEquals(1, selected.size)
            val readyBytes = selected.removeFirst()
            val ready = SessionProtocol.decode(readyBytes, SessionProtocol.FILE_TYPES) as SessionProtocol.Decoded.Message
            assertEquals(SessionProtocol.UPLOAD_READY, ready.type)
            assertEquals(initial.request, ready.fields["request"])
            val liveTransfer = checkNotNull(SessionProtocol.transferId(ready.fields["transfer"]))
            val hostPending = checkNotNull(host.fileRouteDispositions(key, channel)["upload"])
            guest.receiveFileControl(readyBytes)
            val guestPending = checkNotNull(guest.relayFileDispositions["upload"])
            assertEquals(0, reads)
            assertEquals(0, directory.listFiles()!!.count { !FileInbox.isPartial(it.name) })
            assertEquals(1, directory.listFiles()!!.count { FileInbox.isPartial(it.name) })
            assertTrue(guest.uploaded.isEmpty())
            for (pending in listOf(hostPending, guestPending)) {
                assertEquals(RelayFileDisposition.Result.PENDING, pending.result)
                assertEquals(initial.request, pending.request)
                assertEquals("upload", pending.direction)
                assertNull(pending.reason)
                assertFalse(pending.cleanupError)
            }
            assertNotNull("host pending snapshot must expose accepted transfer", hostPending.transfer)
            assertNotNull("guest pending snapshot must expose accepted transfer", guestPending.transfer)
            assertEquals(liveTransfer, hostPending.transfer)
            assertEquals(liveTransfer, guestPending.transfer)
            assertNull("the earlier immutable snapshot is unchanged", initial.transfer)
        } finally {
            try { guest.fileRouteEnded("owned-test-cleanup") }
            finally { host.fileRouteEnded(key, channel, "owned-test-cleanup") }
        }
    }
}
