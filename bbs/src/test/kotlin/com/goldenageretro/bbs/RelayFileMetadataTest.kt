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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Small in-memory metadata boundaries, not a library scan, scale run, or encrypted relay test. */
class RelayFileMetadataTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 0L
    private val key = ByteArray(32) { 7 }
    private val files = FileAreas()
    private val host = BbsHost("BBS", "hello", TrustStore { now }, BoardStore { now }, { now }, files)
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private class Source(private val bytes: ByteArray) : FileAreas.Source {
        var reads = 0
        override val size = bytes.size.toLong()
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            reads++
            if (offset >= size) return -1
            val n = minOf(length, bytes.size - offset.toInt()); bytes.copyInto(into, 0, offset.toInt(), offset.toInt() + n); return n
        }
    }
    private class Channel : BbsHost.Channel {
        val normal = ArrayDeque<ByteArray>()
        val control = ArrayDeque<ByteArray>()
        val bulk = ArrayDeque<ByteArray>()
        var acceptBulk = false
        var closed = false
        override val relayFileControlOnly = true
        override val relayFileLimit = 65_536L
        override fun send(message: ByteArray): Boolean { normal.addLast(message); return true }
        override fun sendFileControl(message: ByteArray): Boolean { control.addLast(message); return true }
        override fun sendFileBulk(message: ByteArray): Boolean {
            if (!acceptBulk) return false
            bulk.addLast(message); return true
        }
        override fun close() { closed = true }
    }
    private fun guest(dir: File = tmp.newFolder()) = BbsGuest(
        FileInbox(DirectoryFolder(dir), clock = { now }, relayPermit = { "fixed-generation" }), { now })
    private fun join(c: Channel, g: BbsGuest) {
        g.waitForRelayFiles(); g.relayFileLimit = c.relayFileLimit
        assertTrue(host.join(key, "friend", c))
        while (c.normal.isNotEmpty()) g.receive(c.normal.removeFirst())
    }
    private fun round(c: Channel, g: BbsGuest): List<SessionProtocol.Decoded.Message> {
        val out = ArrayList<ByteArray>(); g.pumpRelayControl { out += it; true }
        out.forEach { host.receiveFileControl(key, c, it) }; host.pump()
        val received = ArrayList<SessionProtocol.Decoded.Message>()
        while (c.control.isNotEmpty()) {
            val bytes = c.control.removeFirst()
            received += SessionProtocol.decode(bytes, SessionProtocol.FILE_TYPES) as SessionProtocol.Decoded.Message
            g.receiveFileControl(bytes)
        }
        while (c.bulk.isNotEmpty()) g.receiveFileBulk(c.bulk.removeFirst())
        while (c.normal.isNotEmpty()) g.receive(c.normal.removeFirst())
        return received
    }
    private fun encodedListing(area: FileAreas.Area): ByteArray = SessionProtocol.encodeUnchecked(SessionProtocol.FILES,
        mapOf("area" to area.id, "files" to files.offered(area.id).map { mapOf("id" to it.id, "name" to it.name, "size" to it.size) }))
    private data class Boundary(val area: FileAreas.Area, val over: FileAreas.Entry, val underBytes: Int,
        val overBytes: Int, val underCount: Int, val source: Source)
    private fun boundary(): Boundary {
        val area = files.createArea("Unicode files", false); val source = Source(byteArrayOf())
        var under = encodedListing(area).size
        repeat(64) { count ->
            val entry = files.publish(area.id, "界".repeat(100), source, sha(byteArrayOf()))
            val encoded = encodedListing(area)
            if (encoded.size > SessionProtocol.MAX_BYTES) {
                assertTrue(under <= SessionProtocol.MAX_BYTES)
                assertTrue("UTF-8, not character count, crosses the boundary", String(encoded, Charsets.UTF_8).length < SessionProtocol.MAX_BYTES)
                return Boundary(area, entry, under, encoded.size, count, source)
            }
            under = encoded.size
        }
        throw AssertionError("bounded64-entry metadata fixture did not cross16KiB")
    }

    @Test fun selectedUtf8ListingJustBelowCapSucceedsAndOneMoreEntryGetsFixedRefusal() {
        val b = boundary(); files.unpublish(b.over.id)
        assertEquals(b.underBytes, encodedListing(b.area).size)
        val c = Channel(); val g = guest(); join(c, g)
        assertTrue(g.queueRelayListFiles(b.area.id))
        val under = round(c, g); assertEquals(SessionProtocol.FILES, under.single().type)
        val previous = g.files[b.area.id]!!.toList(); assertEquals(b.underCount, previous.size)
        assertNull(g.relayMetadataRefreshRefusal)
        files.publish(b.area.id, b.over.name, b.source, sha(byteArrayOf()))
        assertEquals(b.overBytes, encodedListing(b.area).size)
        assertTrue(g.queueRelayListFiles(b.area.id))
        val refused = round(c, g).single()
        assertEquals(SessionProtocol.FILE_METADATA_REFUSED, refused.type)
        assertTrue(SessionProtocol.encode(refused.type, refused.fields).size <= 256)
        assertEquals(SessionProtocol.FileMetadataRefusal("files", b.area.id), g.relayMetadataRefreshRefusal)
        assertEquals(previous, g.files[b.area.id]); assertEquals(0, b.source.reads)
        assertEquals(RelayFileRoute.READY, g.relayFileRoute); assertEquals(BbsGuest.State.IN, g.state); assertFalse(c.closed)
    }
    @Test fun oversizedRefreshPreservesActiveTransferThenSavedAndOrdinaryChat() {
        val b = boundary(); val payload = ByteArray(65_536) { (it * 13).toByte() }; val source = Source(payload)
        val area = files.createArea("Download", false)
        val entry = files.publish(area.id, "download.bin", source, sha(payload))
        val dir = tmp.newFolder(); File(dir, "keep.srm").writeText("saved")
        val c = Channel(); val g = guest(dir); join(c, g)
        assertTrue(g.queueRelayDownload(entry.id)); round(c, g)
        val owner = host.fileRouteDispositions(key, c)["download"]!!
        val receiver = g.relayFileDispositions["download"]!!
        assertEquals(RelayFileDisposition.Result.PENDING, owner.result)
        assertTrue(dir.list()!!.any { FileInbox.isPartial(it) })
        val reads = source.reads; assertEquals(1, reads)
        assertTrue(g.queueRelayListFiles(b.area.id)); val response = round(c, g).single()
        assertEquals(SessionProtocol.FILE_METADATA_REFUSED, response.type)
        assertEquals(owner, host.fileRouteDispositions(key, c)["download"])
        assertEquals(receiver, g.relayFileDispositions["download"])
        assertTrue(host.fileRoutePending(key, c)); assertTrue(g.relayFileWorkPending)
        assertEquals(reads, source.reads); assertEquals(0, b.source.reads)
        host.receive(key, g.chat("metadata refusal preserved chat"))
        assertEquals("metadata refusal preserved chat", host.chatLog().single().text)
        c.acceptBulk = true; repeat(6) { round(c, g) }
        assertArrayEquals(payload, g.downloaded.single().readBytes())
        assertEquals(RelayFileDisposition.Result.SAVED_REMOTE, host.fileRouteDispositions(key, c)["download"]!!.result)
        assertFalse(host.fileRoutePending(key, c)); assertFalse(g.relayFileWorkPending)
        assertEquals("saved", File(dir, "keep.srm").readText()); assertTrue(dir.list()!!.none { FileInbox.isPartial(it) })
        assertEquals(BbsGuest.State.IN, g.state); assertFalse(c.closed)
    }
    @Test fun metadataRefusalCodecRequiresExactOperationReasonAndAreaFields() {
        fun parse(fields: Map<String, Any?>): SessionProtocol.FileMetadataRefusal? {
            val m = SessionProtocol.decode(SessionProtocol.encode(SessionProtocol.FILE_METADATA_REFUSED, fields), SessionProtocol.FILE_TYPES)
            return (m as? SessionProtocol.Decoded.Message)?.let(SessionProtocol::fileMetadataRefusal)
        }
        val areas = mapOf<String, Any?>("operation" to "areas", "reason" to "metadata-too-large")
        val file = areas + mapOf("operation" to "files", "area" to "a".repeat(16))
        assertEquals(SessionProtocol.FileMetadataRefusal("areas"), parse(areas))
        assertEquals(SessionProtocol.FileMetadataRefusal("files", "a".repeat(16)), parse(file))
        for (bad in listOf(areas + ("extra" to true), areas + ("area" to "a".repeat(16)), areas - "reason",
            areas + ("reason" to "other"), areas + ("operation" to "AREAS"), areas + ("operation" to 1L),
            file - "area", file + ("area" to "a".repeat(15)), file + ("area" to "A".repeat(16)), file + ("extra" to false))) {
            assertNull("$bad", parse(bad))
        }
        for (fields in listOf(areas, file)) assertTrue(SessionProtocol.encode(SessionProtocol.FILE_METADATA_REFUSED, fields).size <= 256)
    }
    @Test fun areasRefusalIsExplicitAndSuccessfulRefreshClearsOnlyThatFailure() {
        val area = files.createArea("Games", false); val c = Channel(); val g = guest(); join(c, g)
        g.receiveFileControl(SessionProtocol.encode(SessionProtocol.FILE_METADATA_REFUSED,
            SessionProtocol.FileMetadataRefusal("areas").fields()))
        assertEquals(SessionProtocol.FileMetadataRefusal("areas"), g.relayMetadataRefreshRefusal)
        assertTrue(g.areas.isEmpty()); assertEquals(RelayFileRoute.READY, g.relayFileRoute)
        assertTrue(g.queueRelayAreas()); assertNull(g.relayMetadataRefreshRefusal)
        round(c, g); assertEquals(listOf(area.id), g.areas.map { it.id }); assertNull(g.relayMetadataRefreshRefusal)
    }
    @Test fun oneOutstandingMetadataRequestSurvivesAcceptedEnqueueUntilMatchingResponse() {
        val area = files.createArea("Games", false)
        val relay = RelayFileSession(null, "", { null }, { now }, { now }, { 65_536L }).apply { waiting() }
        fun receive(type: String, fields: Map<String, Any?>) {
            relay.receive(SessionProtocol.decode(SessionProtocol.encode(type, fields), SessionProtocol.FILE_TYPES + SessionProtocol.NOT_FOUND)
                as SessionProtocol.Decoded.Message)
        }
        assertFalse(relay.queueListing("not-an-area-id"))
        assertTrue(relay.queueAreaRequest()); assertFalse(relay.queueListing(area.id))
        var sends = 0; relay.pumpControl { sends++; true }; assertEquals(1, sends)
        assertTrue(relay.pending); assertFalse(relay.queueAreaRequest())
        receive(SessionProtocol.FILES, mapOf("area" to area.id, "files" to emptyList<Any>()))
        assertTrue(relay.pending); assertFalse(relay.queueListing(area.id))
        receive(SessionProtocol.AREAS, mapOf("areas" to emptyList<Any>()))
        assertFalse(relay.pending); assertTrue(relay.queueListing(area.id))
        relay.pumpControl { true }
        val other = if (area.id == "f".repeat(16)) "e".repeat(16) else "f".repeat(16)
        receive(SessionProtocol.NOT_FOUND, mapOf("area" to other))
        assertTrue(relay.pending); assertFalse(relay.queueAreaRequest())
        receive(SessionProtocol.NOT_FOUND, mapOf("area" to area.id))
        assertFalse(relay.pending); assertTrue(relay.queueAreaRequest())
    }
    @Test fun occupiedHostAuxRefusesMetadataOnlyThenCallerTimesOutAndActiveFileStillSaves() {
        val b = boundary(); val c = Channel(); val dir = tmp.newFolder(); val g = guest(dir); join(c, g)
        assertTrue(host.refreshFileAreas(key, c)) // existing single host auxiliary frame is still occupied
        assertTrue(g.queueRelayListFiles(b.area.id))
        val response = round(c, g).single()
        assertEquals(SessionProtocol.AREAS, response.type)
        assertTrue(g.relayFileWorkPending); assertNull(g.relayMetadataRefreshRefusal)
        assertFalse(g.queueRelayAreas()); assertFalse(g.queueRelayListFiles(b.area.id))
        assertEquals(RelayFileRoute.READY, g.relayFileRoute); assertFalse(c.closed)
        now = 1_000
        val payload = ByteArray(65_536) { (it * 19).toByte() }; val source = Source(payload)
        val area = files.createArea("Active download", false)
        val entry = files.publish(area.id, "download.bin", source, sha(payload))
        assertTrue(g.queueRelayDownload(entry.id)); round(c, g)
        val owner = host.fileRouteDispositions(key, c)["download"]!!
        val receiver = g.relayFileDispositions["download"]!!
        assertEquals(RelayFileDisposition.Result.PENDING, owner.result)
        now = 299_999; assertNull(g.relayMetadataRefreshTimeout)
        now = 300_000
        assertEquals(RelayFileMetadataTimeout("files", b.area.id), g.relayMetadataRefreshTimeout)
        assertEquals(owner, host.fileRouteDispositions(key, c)["download"])
        assertEquals(receiver, g.relayFileDispositions["download"])
        assertEquals(RelayFileRoute.READY, g.relayFileRoute); assertTrue(g.relayFileWorkPending)
        assertEquals(0, b.source.reads)
        host.receive(key, g.chat("response timeout preserved chat"))
        assertEquals("response timeout preserved chat", host.chatLog().single().text)
        c.acceptBulk = true; repeat(6) { round(c, g) }
        assertArrayEquals(payload, g.downloaded.single().readBytes())
        assertEquals(RelayFileDisposition.Result.SAVED_REMOTE, host.fileRouteDispositions(key, c)["download"]!!.result)
        assertFalse(g.relayFileWorkPending); assertFalse(host.fileRoutePending(key, c))
        assertFalse(c.closed); assertEquals(BbsGuest.State.IN, g.state)
        assertTrue(g.queueRelayAreas()); assertNull(g.relayMetadataRefreshTimeout)
    }
    @Test fun acceptedMetadataResponseWaitKeepsOriginalCreatedDeadlineAfterBackpressure() {
        now = 10_000
        val relay = RelayFileSession(null, "", { null }, { now }, { now }, { 65_536L }).apply { waiting() }
        assertTrue(relay.queueAreaRequest()); var attempts = 0
        relay.pumpControl { attempts++; false }
        now = 12_000; relay.pumpControl { attempts++; true }; assertEquals(2, attempts)
        assertTrue(relay.pending); assertFalse(relay.queueAreaRequest())
        now = 309_999; assertNull(relay.metadataTimeout)
        now = 310_000; assertEquals(RelayFileMetadataTimeout("areas"), relay.metadataTimeout)
        assertEquals(RelayFileRoute.READY, relay.route); assertFalse(relay.pending)
        assertTrue(relay.queueAreaRequest()); assertNull(relay.metadataTimeout)
    }
}
