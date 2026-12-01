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

import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.meet.PublicFileRoute
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A writable public stream must not monopolize the actor that services live call consent. */
class RelayFilePumpFairnessTest {
    @get:Rule val tmp = TemporaryFolder()

    private inner class Transfer {
        var now = 0L
        val bytes = ByteArray(50 * 1024 * 1024) { (it * 31 + 7).toByte() }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        val folder = tmp.newFolder()
        val files = FileAreas()
        val area = files.createArea("Test", false, folder)
        val saved = ArrayList<String>()
        val host = RelayFileSession(files, "friend", { null }, { now }, { now },
            { PublicFileRoute.MAX_FILE_BYTES }).apply { enablePublicStream(); waiting() }
        val guest = RelayFileSession(null, "", { null }, { now }, { now },
            { PublicFileRoute.MAX_FILE_BYTES }, onRemoteSaved = { saved += it })
            .apply { enablePublicStream(); waiting() }

        init {
            files.relayUploadTarget = {
                FileAreas.RelayUploadTarget(DirectoryFolder(folder)) { "unchanged-test-target" }
            }
            val source = object : FileAreas.Source {
                override val size = bytes.size.toLong()
                override fun read(offset: Long, into: ByteArray, length: Int): Int {
                    // Model provider latency without slowing the test's wall clock. The writer stays writable.
                    now += 20
                    val count = minOf(length, bytes.size - offset.toInt())
                    bytes.copyInto(into, 0, offset.toInt(), offset.toInt() + count)
                    return count
                }
            }
            assertTrue(guest.queueUpload(area.id, "test.bin", source, hash))
            controls()
        }

        fun controls() {
            val toHost = ArrayList<ByteArray>()
            guest.pumpControl { toHost += it; true }
            toHost.forEach { host.receive(message(it)) }
            val toGuest = ArrayList<ByteArray>()
            host.pumpControl { toGuest += it; true }
            toGuest.forEach { guest.receive(message(it)) }
        }

        private fun message(bytes: ByteArray) = SessionProtocol.decode(bytes,
            SessionProtocol.FILE_TYPES + SessionProtocol.NOT_FOUND) as SessionProtocol.Decoded.Message
    }

    @Test fun writablePublicStreamReturnsBeforeTheMainCallConsentWindowExpires() {
        val transfer = Transfer()
        transfer.guest.pumpBulk { true }
        assertTrue("Bulk work must return so the owner can service main-call consent",
            transfer.now < ReliableLink.CONSENT_MS)
        assertTrue("Queued bytes are not a receiver save receipt", transfer.saved.isEmpty())
    }

    @Test fun slowProviderAndWritableStreamCompleteFiftyMiBWithMainCallServiceBetweenTurns() {
        val transfer = Transfer()
        var mainServicedAt = 0L
        var turns = 0
        while (transfer.saved.isEmpty() && turns++ < 10_000) {
            val toHost = ArrayList<ByteArray>()
            transfer.guest.pumpBulk { packet ->
                if (transfer.now - mainServicedAt >= ReliableLink.CONSENT_MS) false
                else { toHost += packet; true }
            }
            assertTrue("The actor must return before main-call consent expires",
                transfer.now - mainServicedAt < ReliableLink.CONSENT_MS)
            mainServicedAt = transfer.now
            toHost.forEach(transfer.host::receiveBulk)
            transfer.controls()
        }
        assertEquals(listOf("test.bin"), transfer.saved)
        val received = File(transfer.folder, "test.bin")
        assertEquals(transfer.bytes.size.toLong(), received.length())
        assertArrayEquals(transfer.hash, MessageDigest.getInstance("SHA-256").digest(received.readBytes()))
        assertEquals(RelayFileDisposition.Result.SAVED_REMOTE,
            transfer.guest.dispositions["upload"]?.result)
    }
}
