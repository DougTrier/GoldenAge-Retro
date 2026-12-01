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

/** Actual Host/Guest entry points over owned queued file-only channels, not a real relay qualification. */
class RelayFileDispatchTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 0L
    private val key = ByteArray(32) { 7 }
    private val files = FileAreas()
    private val boards = BoardStore { now }
    private val host = BbsHost("BBS", "hello", TrustStore { now }, boards, { now }, files)
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun source(bytes: ByteArray) = object : FileAreas.Source {
        override val size = bytes.size.toLong()
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            if (offset >= size) return -1
            val n = minOf(length, bytes.size - offset.toInt()); bytes.copyInto(into, 0, offset.toInt(), offset.toInt() + n); return n
        }
    }
    private class Channel : BbsHost.Channel {
        var opted = true
        var cap: Long? = 65_536L
        var direct = false
        var closed = false
        val normal = ArrayDeque<ByteArray>()
        val legacyBulk = ArrayList<ByteArray>()
        val control = ArrayDeque<ByteArray>()
        val bulk = ArrayDeque<ByteArray>()
        override val relayFileControlOnly get() = opted
        override val relayFileLimit get() = cap
        override val canSendFiles get() = direct
        override fun send(message: ByteArray): Boolean { normal.addLast(message); return true }
        override fun sendBulk(message: ByteArray): Boolean { legacyBulk += message; return true }
        override fun sendFileControl(message: ByteArray): Boolean { control.addLast(message); return true }
        override fun sendFileBulk(message: ByteArray): Boolean { bulk.addLast(message); return true }
        override fun close() { closed = true }
    }
    private fun join(channel: Channel, guest: BbsGuest) {
        guest.waitForRelayFiles(); guest.relayFileLimit = channel.cap
        assertTrue(host.join(key, "friend", channel))
        while (channel.normal.isNotEmpty()) guest.receive(channel.normal.removeFirst())
        assertEquals(BbsGuest.State.IN, guest.state)
    }
    private fun round(channel: Channel, guest: BbsGuest) {
        val controls = ArrayList<ByteArray>(); guest.pumpRelayControl { controls += it; true }
        controls.forEach { host.receiveFileControl(key, channel, it) }
        host.pump()
        while (channel.control.isNotEmpty()) guest.receiveFileControl(channel.control.removeFirst())
        while (channel.bulk.isNotEmpty()) guest.receiveFileBulk(channel.bulk.removeFirst())
        val bulk = ArrayList<ByteArray>(); guest.pump { bulk += it; true }
        bulk.forEach { host.receiveFileBulk(key, channel, it) }
        while (channel.normal.isNotEmpty()) guest.receive(channel.normal.removeFirst())
    }
    private fun guest(folder: File = tmp.newFolder()) = BbsGuest(
        FileInbox(DirectoryFolder(folder), clock = { now }, relayPermit = { "fixed-guest-generation" }), { now })

    @Test fun actualHostGuestControlledSixtyFourKiBBothWaysAndSelectedMetadata() {
        val receiving = tmp.newFolder(); val area = files.createArea("Games", false, receiving)
        files.relayUploadTarget = { FileAreas.RelayUploadTarget(DirectoryFolder(receiving)) { "fixed-host-generation" } }
        val bytes = ByteArray(65_536) { (it * 17).toByte() }
        val entry = files.publish(area.id, "download.bin", source(bytes), sha(bytes))
        val c = Channel(); val g = guest(); join(c, g)
        assertTrue(g.areas.isEmpty()); assertTrue(c.control.isEmpty()); assertTrue(g.queueRelayAreas())
        round(c, g); assertEquals(listOf(area.id), g.areas.map { it.id })
        assertTrue(g.queueRelayListFiles(area.id)); round(c, g)
        assertEquals(entry.id, g.files[area.id]!!.single().id)
        assertTrue(g.queueRelayDownload(entry.id)); assertTrue(g.queueRelayUpload(area.id, "upload.bin", source(bytes), sha(bytes)))
        repeat(6) { round(c, g) }
        assertArrayEquals(bytes, g.downloaded.single().readBytes())
        assertArrayEquals(bytes, File(receiving, "upload.bin").readBytes())
        assertEquals(listOf("upload.bin"), g.uploaded)
        assertEquals(1L, g.sentRevision); assertEquals(1L, g.savedRevision)
        assertFalse(g.relayFileWorkPending); assertFalse(host.fileRoutePending(key, c))
        assertTrue(c.legacyBulk.isEmpty()); assertFalse(c.closed)
    }
    @Test fun mainChatCannotExecuteRelayFileRequestOrRelayStart() {
        val receiving = tmp.newFolder(); val area = files.createArea("Uploads", false, receiving)
        files.relayUploadTarget = { error("main CHAT must not resolve relay storage") }
        val c = Channel(); val g = guest(); join(c, g)
        host.receive(key, SessionProtocol.encode(SessionProtocol.UPLOAD, mapOf("area" to area.id, "name" to "x.bin",
            "size" to 0L, "sha256" to SessionProtocol.hex(sha(byteArrayOf())), "request" to "1".repeat(16))))
        g.receive(SessionProtocol.encode(SessionProtocol.DOWNLOAD_START, mapOf("transfer" to "2".repeat(16), "file" to "x",
            "name" to "x.bin", "size" to 0L, "sha256" to SessionProtocol.hex(sha(byteArrayOf())))))
        assertTrue(receiving.list()!!.isEmpty()); assertTrue(g.downloaded.isEmpty()); assertFalse(c.closed)
        assertTrue(c.control.isEmpty()); assertTrue(c.normal.isEmpty())
    }
    @Test fun fileDispatcherCannotChatPostLeaveOrCloseMainCall() {
        val board = boards.create("Messages", false); val c = Channel(); val g = guest(); join(c, g)
        for (type in listOf(SessionProtocol.CHAT_SEND, SessionProtocol.POST, SessionProtocol.LEAVE)) {
            host.receiveFileControl(key, c, SessionProtocol.encode(type, mapOf("board" to board.id, "text" to "injected")))
        }
        assertTrue(host.chatLog().isEmpty()); assertTrue(boards.posts(board.id).isEmpty())
        assertEquals(1, host.connected().size); assertFalse(c.closed)
        assertEquals(3L, host.unknown)
    }
    @Test fun fileRouteEndedCleansOwnPartialAndSameFriendStillChatsAndPosts() {
        val receiving = tmp.newFolder(); val sentinel = File(receiving, "keep.srm").apply { writeText("saved") }
        val area = files.createArea("Uploads", false, receiving)
        files.relayUploadTarget = { FileAreas.RelayUploadTarget(DirectoryFolder(receiving)) { "generation" } }
        val board = boards.create("Messages", false); val c = Channel(); val g = guest(); join(c, g)
        assertTrue(g.queueRelayUpload(area.id, "x.bin", source(byteArrayOf(1)), sha(byteArrayOf(1))))
        val requests = ArrayList<ByteArray>(); g.pumpRelayControl { requests += it; true }
        requests.forEach { host.receiveFileControl(key, c, it) }
        assertTrue(receiving.list()!!.any { FileInbox.isPartial(it) })
        host.fileRouteEnded(key, c, "endpoint-lost"); g.fileRouteEnded("endpoint-lost")
        assertTrue(receiving.list()!!.none { FileInbox.isPartial(it) }); assertEquals("saved", sentinel.readText())
        host.receive(key, g.chat("chat survives")); now += 1_000; host.receive(key, g.post(board.id, "post survives"))
        while (c.normal.isNotEmpty()) g.receive(c.normal.removeFirst())
        assertEquals("chat survives", host.chatLog().single().text)
        assertEquals("post survives", boards.posts(board.id).single().text)
        assertEquals(BbsGuest.State.IN, g.state); assertFalse(c.closed); assertEquals(1, host.connected().size)
    }
    @Test fun replacementAndStaleChannelCannotOperateNewOwnersFiles() {
        val receiving = tmp.newFolder(); val area = files.createArea("Uploads", false, receiving)
        files.relayUploadTarget = { FileAreas.RelayUploadTarget(DirectoryFolder(receiving)) { "generation" } }
        val old = Channel(); val oldGuest = guest(); join(old, oldGuest)
        assertTrue(oldGuest.queueRelayUpload(area.id, "old.bin", source(byteArrayOf(1)), sha(byteArrayOf(1))))
        val request = ArrayList<ByteArray>(); oldGuest.pumpRelayControl { request += it; true }
        host.receiveFileControl(key, old, request.single()); assertTrue(receiving.list()!!.any { FileInbox.isPartial(it) })
        val current = Channel(); val currentGuest = guest(); join(current, currentGuest)
        assertTrue(old.closed); assertTrue(receiving.list()!!.none { FileInbox.isPartial(it) })
        host.receiveFileControl(key, old, request.single()); host.fileRouteEnded(key, old, "stale-end")
        assertTrue(receiving.list()!!.isEmpty()); assertTrue(host.refreshFileAreas(key, current)); assertFalse(current.closed)
        assertEquals(1, host.connected().size)
    }
    @Test fun optedPendingContextIsLatchedAndNullCapabilityNeverFallsBack() {
        val area = files.createArea("Games", false); val c = Channel().apply { cap = null; direct = true }
        val g = guest(); join(c, g); c.opted = false
        host.receive(key, g.listFiles(area.id)); host.pump()
        assertTrue(c.normal.isEmpty()); assertTrue(c.control.isEmpty()); assertTrue(g.areas.isEmpty())
        assertFalse(g.queueRelayDownload("anything")); assertEquals(RelayFileRoute.WAITING, g.relayFileRoute)
        host.fileRouteEnded(key, c, "selected-failed"); g.fileRouteEnded("selected-failed")
        assertFalse(host.refreshFileAreas(key, c, resolvedDirect = true)); assertFalse(g.resolveDirectFiles())
    }
    @Test fun explicitUnusedInitialDirectResolutionRefreshesLegacyAreas() {
        val area = files.createArea("Games", false); val c = Channel().apply { cap = null; direct = true }
        val g = guest(); join(c, g)
        assertTrue(g.areas.isEmpty()); assertTrue(g.resolveDirectFiles())
        assertTrue(host.refreshFileAreas(key, c, resolvedDirect = true))
        while (c.normal.isNotEmpty()) g.receive(c.normal.removeFirst())
        assertEquals(listOf(area.id), g.areas.map { it.id }); assertFalse(g.relayFileControlOnly)
    }
    @Test fun malformedFileOnlyControlEndsFilesButPreservesOrdinarySession() {
        val c = Channel(); val g = guest(); join(c, g)
        host.receiveFileControl(key, c, byteArrayOf(0)); g.receiveFileControl(byteArrayOf(0))
        assertEquals(RelayFileRoute.ENDED, g.relayFileRoute)
        assertFalse(host.refreshFileAreas(key, c)); assertFalse(c.closed)
        host.receive(key, g.chat("still connected")); assertEquals("still connected", host.chatLog().single().text)
        assertEquals(BbsGuest.State.IN, g.state)
    }
    @Test fun capabilityRevocationBetweenPumpsCannotReviveSameGuestFileRoute() {
        val c = Channel(); val g = guest(); join(c, g)
        assertTrue(g.queueRelayAreas()); assertEquals(RelayFileRoute.READY, g.relayFileRoute)
        g.relayFileLimit = null; g.relayFileLimit = 65_536L
        assertEquals(RelayFileRoute.ENDED, g.relayFileRoute)
        assertFalse(g.queueRelayAreas()); assertEquals(BbsGuest.State.IN, g.state)
        assertFalse(c.closed)
    }
    @Test fun parentTerminationRetiresGuestFileWorkAndConnectingCannotQueue() {
        for (terminal in listOf(SessionProtocol.BYE, SessionProtocol.FULL, "malformed")) {
            val dir = tmp.newFolder(); File(dir, "keep.srm").writeText("saved")
            val g = guest(dir); g.waitForRelayFiles(); g.relayFileLimit = 65_536L
            assertFalse(g.queueRelayAreas())
            val area = files.createArea("Games", false)
            val entry = files.publish(area.id, "download.bin", source(byteArrayOf(1)), sha(byteArrayOf(1)))
            val c = Channel(); join(c, g); assertTrue(g.queueRelayDownload(entry.id))
            val requests = ArrayList<ByteArray>(); g.pumpRelayControl { requests += it; true }
            requests.forEach { host.receiveFileControl(key, c, it) }; host.pump()
            while (c.control.isNotEmpty()) g.receiveFileControl(c.control.removeFirst())
            assertTrue(dir.list()!!.any { FileInbox.isPartial(it) })
            g.receive(if (terminal == "malformed") byteArrayOf(0) else SessionProtocol.encode(terminal))
            assertEquals(if (terminal == SessionProtocol.FULL) BbsGuest.State.FULL else BbsGuest.State.ENDED, g.state)
            assertEquals(RelayFileRoute.ENDED, g.relayFileRoute)
            while (c.bulk.isNotEmpty()) g.receiveFileBulk(c.bulk.removeFirst())
            var writes = 0; g.pumpRelayControl { writes++; true }; g.pump { writes++; true }
            assertEquals(0, writes); assertFalse(g.queueRelayAreas()); assertTrue(g.downloaded.isEmpty())
            assertEquals(setOf("keep.srm"), dir.list()!!.toSet()); assertEquals("saved", File(dir, "keep.srm").readText())
        }
    }
}
