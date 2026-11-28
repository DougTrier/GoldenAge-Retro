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

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** Actual owner, journal and file data; queued wire stand-in, not an Internet/device test. */
class RelayResumeSessionTest {
    private val data = ByteArray(3 * 1024 * 1024 + 19) { (it * 17 + it / 41).toByte() }
    private val digest get() = MessageDigest.getInstance("SHA-256").digest(data)
    private fun decode(bytes: ByteArray) = SessionProtocol.decode(bytes, SessionProtocol.FILE_TYPES) as SessionProtocol.Decoded.Message
    private val source = object : FileAreas.Source {
        override val size = data.size.toLong()
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            val n = minOf(length, data.size - offset.toInt())
            if (n <= 0) return -1
            data.copyInto(into, 0, offset.toInt(), offset.toInt() + n); return n
        }
    }
    private inner class Link(val root: File, val files: FileAreas, val guestPeer: String = "host-verified", val endReason: String = "call-ended") : AutoCloseable {
        var now = 1000L
        val owner = RelayReceiveOwner(RelayReceiveOwner.Role.CALLER, { now }, true)
        val inbox = checkNotNull(FileInbox.forPublicRelayTarget(DirectoryFolder(root), "fixed-target") { 1000 })
        val saved = arrayListOf<Received>()
        val host = RelayFileSession(files, "caller-verified", { null }, { now }, { now }, { FileInbox.MAX_SIZE })
        val guest = RelayFileSession(null, guestPeer, { inbox }, { now }, { now }, { FileInbox.MAX_SIZE }, onLocalSaved = { saved += it })
        val wire = arrayListOf<Pair<Long, Int>>()
        var ready: ByteArray? = null
        var holdReady = false
        init {
            val lease = checkNotNull(inbox.claimRelayReceivingOwner(owner))
            host.enablePublicStream(); guest.enablePublicStream()
            host.requireAsyncReceiving(null, Any()); guest.requireAsyncReceiving(owner, Any()); guest.attachReceivingTarget(inbox, lease)
            host.waiting(); guest.waiting()
        }
        fun round() {
            now += 10
            guest.pumpControl { bytes ->
                if (decode(bytes).type == SessionProtocol.FILE_RECEIVE_READY) { ready = bytes; if (holdReady) return@pumpControl false }
                host.receive(decode(bytes)); true
            }
            host.pumpControl { guest.receive(decode(it)); true }
            if (owner.canAcceptPublicFrame()) host.pumpBulk { bytes ->
                if (!owner.canAcceptPublicFrame()) false else {
                    val frame = checkNotNull(SessionProtocol.Bulk.decode(bytes)); wire += frame.offset to frame.data.size
                    guest.receiveBulk(bytes); true
                }
            }
            while (true) { val event = owner.poll() ?: break; guest.receiveCompletion(event) }
            guest.advanceReceiving()
            Thread.sleep(1)
        }
        fun until(label: String, condition: () -> Boolean) {
            val end = System.nanoTime() + 8_000_000_000L
            while (!condition() && System.nanoTime() < end) round()
            assertTrue("$label host=${host.dispositions} guest=${guest.dispositions} owner=${owner.retirement()}", condition())
        }
        override fun close() {
            guest.end(endReason); host.end(endReason); owner.detachActor()
            val retired = owner.awaitRetirement(2000)
            assertTrue("owner retired", retired.workerFinalized && retired.workerThreadEnded && retired.cleanupKnown && !retired.quarantined)
        }
    }
    @Test fun interruptedDownloadResumesOnlyRemainingBytesAndVerifiesTheWholeFile() {
        val root = Files.createTempDirectory("resume-wire").toFile()
        try {
            val files = FileAreas(); val area = files.createArea("Downloads", false)
            val entry = files.publish(area.id, "same.bin", source, digest)
            var priorOffset = 0L
            Link(root, files, endReason = "output").use { link ->
                assertTrue(link.guest.queueDownload(entry.id, 0))
                link.until("nonzero saved bytes") { (link.guest.publicProgress("download")?.completed ?: 0) > 1200000 }
                priorOffset = link.guest.publicProgress("download")!!.completed
                assertTrue(link.saved.isEmpty())
            }
            val partials = root.listFiles()!!.filter { FileInbox.isPartial(it.name) }
            assertEquals("transport output loss retains exactly one checkpoint", 1, partials.size)
            val partial = partials.single()
            val checkpoint = partial.length(); assertTrue(checkpoint >= priorOffset && checkpoint < data.size)
            Link(root, files).use { link ->
                assertTrue(link.guest.queueDownload(entry.id, 0))
                link.until("saved after resume") { link.saved.size == 1 }
                assertEquals(checkpoint, link.wire.first().first)
                assertEquals(data.size - checkpoint, link.wire.sumOf { it.second.toLong() })
                assertArrayEquals(data, link.saved.single().readBytes())
                val receipt = checkNotNull(link.guest.dispositions["download"])
                assertEquals(checkpoint, receipt.resumedFrom); assertEquals(checkpoint, receipt.firstPayloadOffset)
                assertEquals(data.size - checkpoint, receipt.payloadBytes)
                assertTrue(root.listFiles()!!.none { FileInbox.isPartial(it.name) || it.name.matches(Regex("\\.bbs-resume-[0-9a-f]{64}")) })
            }
        } finally { root.deleteRecursively() }
    }
    @Test fun downloadSendsNoBulkUntilExactReceiverReadinessArrives() {
        val root = Files.createTempDirectory("resume-ready").toFile()
        try {
            val files = FileAreas(); val area = files.createArea("Downloads", false); val entry = files.publish(area.id, "same.bin", source, digest)
            Link(root, files).use { link ->
                link.holdReady = true; assertTrue(link.guest.queueDownload(entry.id, 0))
                link.until("readiness constructed") { link.ready != null }
                repeat(20) { link.round() }; assertTrue(link.wire.isEmpty()); assertTrue(link.saved.isEmpty())
                val ready = decode(checkNotNull(link.ready))
                link.host.receive(SessionProtocol.Decoded.Message(ready.type, ready.fields + mapOf("transfer" to "old-transfer")))
                repeat(5) { link.round() }; assertTrue(link.wire.isEmpty())
                link.holdReady = false; link.until("normal completion") { link.saved.size == 1 }
                assertEquals(0L, link.wire.first().first); assertArrayEquals(data, link.saved.single().readBytes())
            }
        } finally { root.deleteRecursively() }
    }
    private inner class UploadLink(val root: File, val files: FileAreas, val area: String, val endReason: String = "call-ended") : AutoCloseable {
        var now = 1000L
        val owner = RelayReceiveOwner(RelayReceiveOwner.Role.HOST, { now }, true)
        val saved = arrayListOf<Received>()
        var hostLimit: Long? = FileInbox.MAX_SIZE
        val host = RelayFileSession(files, "caller-verified", { null }, { now }, { now }, { hostLimit }, onLocalSaved = { saved += it })
        val guest = RelayFileSession(null, "host-verified", { null }, { now }, { now }, { FileInbox.MAX_SIZE })
        val wire = arrayListOf<Pair<Long, Int>>()
        var withholdWritten = false
        var heldWritten: RelayReceiveOwner.Completion? = null
        init {
            assertTrue(files.attachRelayReceivingOwner(owner))
            val inbox = checkNotNull(FileInbox.forHostRelayTarget(DirectoryFolder(root), "upload-target", { 1000 }, owner))
            val target = FileAreas.RelayUploadTarget(inbox)
            files.relayUploadTarget = { target }
            host.enablePublicStream(); guest.enablePublicStream(); host.requireAsyncReceiving(owner, Any()); guest.requireAsyncReceiving(null, Any())
            host.waiting(); guest.waiting()
        }
        fun round() {
            now += 10
            guest.pumpControl { host.receive(decode(it)); true }; host.pumpControl { guest.receive(decode(it)); true }
            if (owner.canAcceptPublicFrame()) guest.pumpBulk { bytes ->
                if (!owner.canAcceptPublicFrame()) false else {
                    val frame = checkNotNull(SessionProtocol.Bulk.decode(bytes)); wire += frame.offset to frame.data.size
                    host.receiveBulk(bytes); true
                }
            }
            while (true) {
                val e = owner.poll() ?: break
                if (withholdWritten && e.outcome is RelayReceiveOwner.Outcome.Written) heldWritten = e
                else host.receiveCompletion(e)
            }
            host.advanceReceiving(); Thread.sleep(1)
        }
        fun until(label: String, condition: () -> Boolean) {
            val end = System.nanoTime() + 8_000_000_000L
            while (!condition() && System.nanoTime() < end) round()
            assertTrue("$label host=${host.dispositions} guest=${guest.dispositions}", condition())
        }
        override fun close() {
            guest.end(endReason); host.end(endReason); files.detachRelayReceivingOwner(owner)
            val retired = owner.awaitRetirement(2000)
            assertTrue(retired.workerFinalized && retired.workerThreadEnded && retired.cleanupKnown && !retired.quarantined)
        }
    }
    @Test fun interruptedUploadReusesOnlyItsVerifiedPrefixAndPreservesAnExistingFile() {
        val root = Files.createTempDirectory("resume-upload").toFile()
        try {
            root.resolve("same.bin").writeBytes(byteArrayOf(7, 8))
            val files = FileAreas(); val area = files.createArea("Uploads", false); files.setUploads(area.id, true)
            UploadLink(root, files, area.id, endReason = "expired").use { link ->
                assertTrue(link.guest.queueUpload(area.id, "same.bin", source, digest))
                link.until("nonzero upload checkpoint") { root.listFiles()!!.any { FileInbox.isPartial(it.name) && it.length() > 1200000 } }
                assertTrue(link.saved.isEmpty())
            }
            val partials = root.listFiles()!!.filter { FileInbox.isPartial(it.name) }
            assertEquals("transport silence expiry retains exactly one checkpoint", 1, partials.size)
            val checkpoint = partials.single().length()
            assertTrue(checkpoint in 1 until data.size)
            UploadLink(root, files, area.id).use { link ->
                assertTrue(link.guest.queueUpload(area.id, "same.bin", source, digest))
                link.until("resumed upload receipt") { link.guest.dispositions["upload"]?.result == RelayFileDisposition.Result.SAVED_REMOTE }
                assertEquals(checkpoint, link.wire.first().first)
                assertEquals(data.size - checkpoint, link.wire.sumOf { it.second.toLong() })
                assertArrayEquals(data, link.saved.single().readBytes())
                assertArrayEquals(byteArrayOf(7, 8), root.resolve("same.bin").readBytes())
                val receipt = checkNotNull(link.guest.dispositions["upload"])
                assertEquals(checkpoint, receipt.resumedFrom); assertEquals(checkpoint, receipt.firstPayloadOffset)
                assertEquals(data.size - checkpoint, receipt.payloadBytes)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun protocolFailureDiscardsItsOwnCheckpointWithoutPublishingIt() {
        val root = Files.createTempDirectory("resume-protocol").toFile()
        try {
            val files = FileAreas(); val area = files.createArea("Downloads", false); val entry = files.publish(area.id, "same.bin", source, digest)
            Link(root, files, endReason = "protocol").use { link ->
                assertTrue(link.guest.queueDownload(entry.id, 0))
                link.until("positive progress before protocol failure") { (link.guest.publicProgress("download")?.completed ?: 0) > 1200000 }
                assertTrue(link.saved.isEmpty())
            }
            assertTrue(root.listFiles()!!.none { FileInbox.isPartial(it.name) || it.name.matches(Regex("\\.bbs-resume-[0-9a-f]{64}")) })
            assertFalse(root.resolve("same.bin").exists())
        } finally { root.deleteRecursively() }
    }
    @Test fun anOutOfRangeReceiverOffsetCannotStartBulkOrPublishAnything() {
        val root = Files.createTempDirectory("resume-bad-offset").toFile()
        try {
            val files = FileAreas(); val area = files.createArea("Downloads", false); val entry = files.publish(area.id, "same.bin", source, digest)
            Link(root, files).use { link ->
                link.holdReady = true; assertTrue(link.guest.queueDownload(entry.id, 0))
                link.until("readiness before forged offset") { link.ready != null }
                val ready = decode(checkNotNull(link.ready))
                link.host.receive(SessionProtocol.Decoded.Message(ready.type, ready.fields + mapOf("offset" to data.size.toLong() + 1)))
                repeat(10) { link.round() }
                assertTrue(link.wire.isEmpty()); assertTrue(link.saved.isEmpty())
                assertEquals(RelayFileDisposition.Result.FAILED, link.host.dispositions["download"]?.result)
            }
            assertFalse(root.resolve("same.bin").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun lateWrittenCompletionCannotDiscardCheckpointAfterTransportEnded() {
        val retained = arrayListOf<Int>()
        val partials = arrayListOf<Int>()
        for (order in listOf("ended", "readiness-lost", "target-revoked", "target-revoked-after-end")) {
            val root = Files.createTempDirectory("resume-late-completion").toFile()
            try {
                val files = FileAreas(); val area = files.createArea("Uploads", false); files.setUploads(area.id, true)
                UploadLink(root, files, area.id, endReason = "output").use { link ->
                    link.withholdWritten = true
                    assertTrue(link.guest.queueUpload(area.id, "same.bin", source, digest))
                    link.until("real written completion retained for late actor delivery") {
                        link.heldWritten != null && root.listFiles()!!.any { FileInbox.isPartial(it.name) && it.length() > 1200000 }
                    }
                    // Hold only the worker admission lock to force actor delivery before cleanup can race it.
                    val field = RelayReceiveOwner::class.java.getDeclaredField("gate").also { it.isAccessible = true }
                    val gate = field.get(link.owner) as java.util.concurrent.locks.ReentrantLock
                    gate.lock()
                    try {
                        if (order == "target-revoked-after-end") {
                            link.host.end("output"); files.setUploads(area.id, false)
                        } else if (order == "ended") link.host.end("output") else {
                            if (order == "target-revoked") files.setUploads(area.id, false)
                            link.hostLimit = null
                        }
                        assertTrue(link.host.receiveCompletion(checkNotNull(link.heldWritten)))
                        link.host.advanceReceiving()
                        // A subsequent call-end must not upgrade explicit discard to retained recovery.
                        link.host.end("output")
                    } finally { gate.unlock() }
                }
                retained += root.listFiles()!!.count { it.name.matches(Regex("\\.bbs-resume-[0-9a-f]{64}")) }
                partials += root.listFiles()!!.count { FileInbox.isPartial(it.name) }
            } finally { root.deleteRecursively() }
        }
        assertEquals("ended/readiness-lost retain; explicit revocation before/after end discards", listOf(1, 1, 0, 0), retained)
        assertEquals(listOf(1, 1, 0, 0), partials)
    }

}
