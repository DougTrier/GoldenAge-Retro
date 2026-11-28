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

/** Baseline700 file-layer proof only: queued, authenticated-owner stand-ins; no WebSocket, crypto or public relay. */
class RelayFileSessionTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun message(bytes: ByteArray) = SessionProtocol.decode(bytes, SessionProtocol.FILE_TYPES + SessionProtocol.NOT_FOUND) as SessionProtocol.Decoded.Message
    private fun source(bytes: ByteArray) = object : FileAreas.Source {
        override val size = bytes.size.toLong()
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            if (offset >= size) return -1
            val n = minOf(length, bytes.size - offset.toInt())
            bytes.copyInto(into, 0, offset.toInt(), offset.toInt() + n)
            return n
        }
    }
    private inner class Pair(public: Boolean = false, reportedHostSpace: Long? = null) {
        var now = 0L
        var cap: Long? = if(public) com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES else 65_536L
        var hostPermit: String? = "host-generation-1"
        var guestPermit: String? = "guest-generation-1"
        val hostDir = tmp.newFolder()
        val guestDir = tmp.newFolder()
        val files = FileAreas()
        val area = files.createArea("Test", false, hostDir)
        val local = ArrayList<Received>()
        val remote = ArrayList<String>()
        val guestInbox = FileInbox(DirectoryFolder(guestDir), clock = { now }, relayPermit = { guestPermit })
        val host = RelayFileSession(files, "friend", { null }, { now }, { now }, { cap }).apply { if(public) enablePublicStream(); waiting() }
        val guest = RelayFileSession(null, "", { guestInbox }, { now }, { now }, { cap },
            onLocalSaved = { local += it }, onRemoteSaved = { remote += it }).apply { if(public) enablePublicStream(); waiting() }
        init {
            val real = DirectoryFolder(hostDir)
            val folder = if (reportedHostSpace == null) real else object : InboxFolder by real {
                override fun freeBytes() = reportedHostSpace
            }
            files.relayUploadTarget = { FileAreas.RelayUploadTarget(folder) { hostPermit } }
        }
        fun publish(bytes: ByteArray, hash: ByteArray = sha(bytes), selected: FileAreas.Source = source(bytes)) =
            files.publish(area.id, "test.bin", selected, hash)
        fun guestControls(): List<ByteArray> = ArrayList<ByteArray>().also { out -> guest.pumpControl { out += it; true } }
        fun hostControls(): List<ByteArray> = ArrayList<ByteArray>().also { out -> host.pumpControl { out += it; true } }
        fun deliverHost(bytes: ByteArray) { host.receive(message(bytes)) }
        fun deliverGuest(bytes: ByteArray) { guest.receive(message(bytes)) }
        fun round() {
            guestControls().forEach(::deliverHost)
            hostControls().forEach(::deliverGuest)
            val toGuest = ArrayList<ByteArray>(); host.pumpBulk { toGuest += it; true }; toGuest.forEach(guest::receiveBulk)
            val toHost = ArrayList<ByteArray>(); guest.pumpBulk { toHost += it; true }; toHost.forEach(host::receiveBulk)
        }
        fun settle() { repeat(6) { round() } }
        fun startDownload(bytes: ByteArray = ByteArray(100) { it.toByte() }): FileAreas.Entry {
            val entry = publish(bytes)
            assertTrue(guest.queueDownload(entry.id, 0))
            guestControls().forEach(::deliverHost)
            hostControls().forEach(::deliverGuest)
            return entry
        }
        fun downloadBytes() { val out = ArrayList<ByteArray>(); host.pumpBulk { out += it; true }; out.forEach(guest::receiveBulk) }
        fun saved(): ByteArray = guestControls().single().also { assertEquals(SessionProtocol.FILE_SAVED, message(it).type) }
        fun assertNoPartials() {
            assertTrue(hostDir.listFiles()!!.none { it.name.startsWith(".part-") })
            assertTrue(guestDir.listFiles()!!.none { it.name.startsWith(".part-") })
        }
    }

    @Test fun publicLargeFileBudgetSurvivesFiveMinutesButEndsAtItsImmutableBound() {
        for ((total,budget) in listOf(100_000_000L to 1_646_000L,com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES to 3_600_000L)) {
            // This test sends no bulk: capacity is a separate boundary, not a prerequisite of deadline arithmetic.
            val p=Pair(public=true, reportedHostSpace=Long.MAX_VALUE)
            val source=object: FileAreas.Source {
                override val size=total
                override fun read(offset: Long,into: ByteArray,length: Int): Int=error("no bulk in deadline test")
            }
            assertTrue(p.guest.queueUpload(p.area.id,"budget.bin",source,ByteArray(32){1}))
            p.guestControls().forEach(p::deliverHost);p.hostControls().forEach(p::deliverGuest)
            assertEquals("guest admitted before virtual time advances", RelayFileDisposition.Result.PENDING,
                p.guest.dispositions["upload"]!!.result)
            assertEquals("host admitted before virtual time advances", RelayFileDisposition.Result.PENDING,
                p.host.dispositions["upload"]!!.result)
            p.now=300_000;p.guest.maintain();p.host.maintain()
            assertEquals(RelayFileDisposition.Result.PENDING,p.guest.dispositions["upload"]!!.result)
            assertEquals(RelayFileDisposition.Result.PENDING,p.host.dispositions["upload"]!!.result)
            p.now=budget;p.guest.maintain();p.host.maintain()
            assertEquals(RelayFileDisposition.Result.UNCONFIRMED,p.guest.dispositions["upload"]!!.result)
            assertEquals(RelayFileDisposition.Result.FAILED,p.host.dispositions["upload"]!!.result)
            assertTrue(p.local.isEmpty());assertTrue(p.remote.isEmpty());p.assertNoPartials()
        }
    }
    @Test fun controlledSixtyFourKiBEachWayNeedsSavedNotJustQueuedBytes() {
        val p = Pair(); val bytes = ByteArray(65_536) { (it * 31).toByte() }
        val entry = p.publish(bytes)
        assertTrue(p.guest.queueDownload(entry.id, 0))
        assertTrue(p.guest.queueUpload(p.area.id, "upload.bin", source(bytes), sha(bytes)))
        p.round()
        assertEquals(1, p.local.size)
        assertTrue("upload sender has no saved receipt yet", p.remote.isEmpty())
        assertEquals(RelayFileDisposition.Result.PENDING, p.host.dispositions["download"]!!.result)
        p.settle()
        assertArrayEquals(bytes, p.local.single().readBytes())
        assertArrayEquals(bytes, File(p.hostDir, "upload.bin").readBytes())
        assertEquals(listOf("upload.bin"), p.remote)
        assertFalse(p.host.pending); assertFalse(p.guest.pending)
        assertEquals(2, p.host.slotCount); assertEquals(2, p.guest.slotCount)
        p.assertNoPartials()
    }
    @Test fun zeroByteBothWaysStillPublishesAndExchangesSaved() {
        val p = Pair(); val entry = p.publish(byteArrayOf())
        assertTrue(p.guest.queueDownload(entry.id, 0))
        assertTrue(p.guest.queueUpload(p.area.id, "zero.bin", source(byteArrayOf()), sha(byteArrayOf())))
        p.settle()
        assertEquals(0, p.local.single().readBytes().size)
        assertEquals(0L, File(p.hostDir, "zero.bin").length())
        assertEquals(1, p.remote.size); assertFalse(p.guest.pending); p.assertNoPartials()
    }
    @Test fun lastByteQueuedDoesNotConfirmSenderAndMissingSavedIsUnconfirmed() {
        val p = Pair(); p.startDownload(); p.downloadBytes()
        assertEquals(RelayFileDisposition.Result.PENDING, p.host.dispositions["download"]!!.result)
        p.now = 300_000; p.host.maintain(); p.guest.maintain()
        assertEquals(RelayFileDisposition.Result.UNCONFIRMED, p.host.dispositions["download"]!!.result)
        assertEquals(RelayFileDisposition.Result.SAVED_LOCAL, p.guest.dispositions["download"]!!.result)
        assertEquals(1, p.local.size); assertFalse(p.host.pending); assertFalse(p.guest.pending)
    }
    @Test fun savedRetriesAtTwoSecondsWithEightAcceptedCreditsAndNoCatchup() {
        val p = Pair(); p.startDownload(); p.downloadBytes()
        val first = p.saved()
        assertTrue(p.guestControls().isEmpty())
        p.now = 1_999; assertTrue(p.guestControls().isEmpty())
        p.now = 2_000; assertArrayEquals(first, p.saved())
        p.now = 100_000; assertArrayEquals(first, p.saved()); assertTrue(p.guestControls().isEmpty())
        repeat(5) { p.now += 2_000; assertArrayEquals(first, p.saved()) }
        p.now += 2_000; assertTrue(p.guestControls().isEmpty())
        assertTrue(p.guest.pending)
        p.now = 300_000; assertFalse(p.guest.pending)
        assertEquals(RelayFileDisposition.Result.SAVED_LOCAL, p.guest.dispositions["download"]!!.result)
    }
    @Test fun falseSavedEnqueueSpacesAttemptButDoesNotSpendAcceptedCredit() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); var attempts = 0
        p.guest.pumpControl { attempts++; false }
        p.guest.pumpControl { attempts++; false }; assertEquals(1, attempts)
        p.now = 2_000; p.guest.pumpControl { attempts++; false }; assertEquals(2, attempts)
        repeat(8) { p.now += 2_000; p.saved() }
        p.now += 2_000; assertTrue(p.guestControls().isEmpty())
    }
    @Test fun duplicateSavedIsCountedOnceAndAckIsSpacedAndCreditBounded() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); val saved = p.saved()
        p.deliverHost(saved)
        val ack = p.hostControls().single()
        assertEquals(SessionProtocol.FILE_SAVED_ACK, message(ack).type)
        repeat(20) { p.deliverHost(saved) }
        assertTrue(p.hostControls().isEmpty())
        repeat(7) { p.now += 2_000; p.deliverHost(saved); assertArrayEquals(ack, p.hostControls().single()) }
        p.now += 2_000; p.deliverHost(saved); assertTrue(p.hostControls().isEmpty())
        assertEquals(RelayFileDisposition.Result.SAVED_REMOTE, p.host.dispositions["download"]!!.result)
        assertEquals(1, p.local.size)
        p.deliverGuest(ack); assertFalse(p.guest.pending)
    }
    @Test fun falseAckEnqueueHoldsSlotUntilAcceptedThenFreesIt() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); p.deliverHost(p.saved())
        var attempts = 0; p.host.pumpControl { attempts++; false }
        assertTrue(p.host.pending)
        p.host.pumpControl { attempts++; true }; assertEquals(1, attempts)
        p.now = 2_000; val ack = p.hostControls().single(); assertFalse(p.host.pending)
        p.deliverGuest(ack); assertFalse(p.guest.pending)
    }
    @Test fun everyWrongSavedTupleFieldLeavesCurrentSenderPending() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); val saved = message(p.saved())
        val replacements = mapOf("request" to "1".repeat(16), "transfer" to "2".repeat(16), "direction" to "upload",
            "size" to 99L, "sha256" to "0".repeat(64))
        for ((key, value) in replacements) {
            p.deliverHost(SessionProtocol.encode(saved.type, saved.fields + (key to value)))
            assertEquals("wrong $key", RelayFileDisposition.Result.PENDING, p.host.dispositions["download"]!!.result)
            assertTrue(p.hostControls().isEmpty())
        }
    }
    @Test fun earlySavedBeforeBulkAcceptanceCannotConfirmSender() {
        val p = Pair(); p.startDownload()
        val s = p.host.dispositions["download"]!!
        val entry = p.files.entries(p.area.id).single()
        val forged = SessionProtocol.FileReceipt(s.request, s.transfer!!, "download", entry.size,
            SessionProtocol.hex(entry.sha256), "test.bin")
        p.deliverHost(SessionProtocol.encode(SessionProtocol.FILE_SAVED, forged.fields()))
        assertEquals(RelayFileDisposition.Result.PENDING, p.host.dispositions["download"]!!.result)
        assertTrue(p.hostControls().isEmpty())
    }
    @Test fun lateSavedCannotResurrectExpiredSender() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); val saved = p.saved()
        p.now = 300_000; p.deliverHost(saved)
        assertEquals(RelayFileDisposition.Result.UNCONFIRMED, p.host.dispositions["download"]!!.result)
        assertTrue(p.hostControls().isEmpty())
    }
    @Test fun wrongAckDoesNotReleaseReceiverAndExactAckDoes() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); val saved = p.saved(); p.deliverHost(saved)
        val ack = message(p.hostControls().single())
        p.deliverGuest(SessionProtocol.encode(ack.type, ack.fields + ("sha256" to "0".repeat(64))))
        assertTrue(p.guest.pending)
        p.deliverGuest(SessionProtocol.encode(ack.type, ack.fields)); assertFalse(p.guest.pending)
        p.deliverGuest(SessionProtocol.encode(ack.type, ack.fields)); assertEquals(1, p.local.size)
    }
    @Test fun secondSameDirectionIsBusyWhileOppositeDirectionRemainsAvailable() {
        val p = Pair(); val entry = p.publish(byteArrayOf(1))
        assertTrue(p.guest.queueDownload(entry.id, 0)); assertFalse(p.guest.queueDownload(entry.id, 0))
        assertEquals("busy", p.guest.lastRefusal)
        assertTrue(p.guest.queueUpload(p.area.id, "other.bin", source(byteArrayOf(2)), sha(byteArrayOf(2))))
        assertFalse(p.guest.queueUpload(p.area.id, "third.bin", source(byteArrayOf(3)), sha(byteArrayOf(3))))
        assertEquals(2, p.guest.slotCount)
    }
    @Test fun duplicateRequestCannotAllocateSecondPartialOrReplaceTransfer() {
        val p = Pair(); assertTrue(p.guest.queueUpload(p.area.id, "u.bin", source(byteArrayOf(1)), sha(byteArrayOf(1))))
        val request = p.guestControls().single(); p.deliverHost(request)
        val first = p.host.dispositions["upload"]!!; val names = p.hostDir.list()!!.toSet()
        repeat(10) { p.deliverHost(request) }
        assertEquals(first, p.host.dispositions["upload"]); assertEquals(names, p.hostDir.list()!!.toSet())
        assertEquals(1, p.host.slotCount)
    }
    @Test fun staleReadyAndRefusalCannotAcquireOrCancelNewRequest() {
        val p = Pair(); assertTrue(p.guest.queueUpload(p.area.id, "u.bin", source(byteArrayOf(1)), sha(byteArrayOf(1))))
        val request = message(p.guestControls().single()); val id = request.fields["request"]
        p.guest.receive(message(SessionProtocol.encode(SessionProtocol.REFUSED,
            mapOf("request" to "f".repeat(16), "direction" to "upload", "reason" to "busy"))))
        assertEquals(RelayFileDisposition.Result.PENDING, p.guest.dispositions["upload"]!!.result)
        p.deliverHost(SessionProtocol.encode(request.type, request.fields)); val ready = message(p.hostControls().single())
        p.deliverGuest(SessionProtocol.encode(ready.type, ready.fields + ("request" to "f".repeat(16))))
        assertNull(p.guest.dispositions["upload"]!!.transfer)
        p.deliverGuest(SessionProtocol.encode(ready.type, ready.fields)); assertEquals(id, p.guest.dispositions["upload"]!!.request)
        assertNotNull(p.guest.dispositions["upload"]!!.transfer)
    }
    @Test fun oversizeAndNegativeUploadAreRefusedBeforeTargetResolution() {
        val p = Pair(); var resolutions = 0
        p.files.relayUploadTarget = { resolutions++; error("must not resolve") }
        for (size in listOf(-1L, 65_537L)) {
            p.deliverHost(SessionProtocol.encode(SessionProtocol.UPLOAD, mapOf("request" to "a".repeat(16), "area" to p.area.id,
                "name" to "a.bin", "size" to size, "sha256" to "0".repeat(64))))
            assertEquals("relay-too-large", message(p.hostControls().single()).fields["reason"])
        }
        assertEquals(0, resolutions); assertTrue(p.hostDir.list()!!.isEmpty())
    }
    @Test fun oversizeDownloadAndUploadNeverReadSourceAndNonzeroOffsetIsRefused() {
        val p = Pair(); var reads = 0
        val huge = object : FileAreas.Source {
            override val size = 65_537L
            override fun read(offset: Long, into: ByteArray, length: Int): Int { reads++; error("must not read") }
        }
        val entry = p.publish(byteArrayOf(), ByteArray(32), huge)
        assertFalse(p.guest.queueUpload(p.area.id, "huge.bin", huge, ByteArray(32)))
        assertEquals("relay-too-large", p.guest.lastRefusal)
        assertFalse(p.guest.queueDownload(entry.id, 1)); assertEquals("relay-resume-unsupported", p.guest.lastRefusal)
        assertTrue(p.guest.queueDownload(entry.id, 0)); p.round()
        assertEquals(0, reads); assertEquals(RelayFileDisposition.Result.FAILED, p.guest.dispositions["download"]!!.result)
        assertTrue(p.guestDir.list()!!.isEmpty())
    }
    @Test fun defaultAbsentTargetNeverCallsDynamicUploadResolver() {
        val p = Pair(); var dynamic = 0; p.files.relayUploadTarget = { null }
        p.files.uploadFolder = { dynamic++; error("dynamic SAF is not relay-qualified") }
        assertTrue(p.guest.queueUpload(p.area.id, "u.bin", source(byteArrayOf(1)), sha(byteArrayOf(1))))
        p.settle(); assertEquals(0, dynamic)
        assertEquals("target-unqualified", p.guest.dispositions["upload"]!!.reason)
        assertTrue(p.hostDir.list()!!.isEmpty())
        val noPermit = RelayFileSession(null, "", { FileInbox(p.guestDir) }, { 0 }, { 0 }, { 65_536 }).apply { waiting() }
        assertFalse(noPermit.queueDownload("x", 0)); assertEquals("target-unqualified", noPermit.lastRefusal)
    }
    @Test fun targetGenerationRevocationCleansOnlyOwnedPartialAndNeverRedirects() {
        val p = Pair(); val sentinel = File(p.guestDir, "keep.srm").apply { writeText("saved") }
        p.startDownload(); assertTrue(p.guestDir.list()!!.any { it.startsWith(".part-") })
        p.guestPermit = "new-generation"; p.downloadBytes(); p.guest.maintain()
        assertTrue(p.local.isEmpty()); assertEquals("saved", sentinel.readText())
        assertEquals(RelayFileDisposition.Result.FAILED, p.guest.dispositions["download"]!!.result)
        p.assertNoPartials()
    }
    @Test fun unshareBeforeReadAndAreaRevocationBeforeWriteStopOnlyFiles() {
        val p = Pair(); var reads = 0; val bytes = byteArrayOf(1)
        val entry = p.publish(bytes, sha(bytes), object : FileAreas.Source {
            override val size = 1L
            override fun read(offset: Long, into: ByteArray, length: Int): Int { reads++; into[0] = 1; return 1 }
        })
        assertTrue(p.guest.queueDownload(entry.id, 0)); p.guestControls().forEach(p::deliverHost)
        p.hostControls().forEach(p::deliverGuest); p.files.unpublish(entry.id)
        p.downloadBytes(); assertEquals(0, reads); assertTrue(p.local.isEmpty())
        assertTrue(p.guest.queueUpload(p.area.id, "u.bin", source(bytes), sha(bytes)))
        p.guestControls().forEach(p::deliverHost); p.hostControls().forEach(p::deliverGuest)
        p.files.setUploads(p.area.id, false)
        p.guest.pumpBulk { p.host.receiveBulk(it); true }; p.host.maintain(); p.assertNoPartials()
        assertFalse(File(p.hostDir, "u.bin").exists())
    }
    @Test fun wrongHashLeavesNoPublicationAndReportsSpecificReceiverFailure() {
        val p = Pair(); val entry = p.publish(byteArrayOf(1, 2, 3), ByteArray(32))
        assertTrue(p.guest.queueDownload(entry.id, 0)); p.settle()
        assertTrue(p.local.isEmpty()); p.assertNoPartials(); assertTrue(p.guestDir.list()!!.isEmpty())
        assertEquals(RelayFileDisposition.Result.FAILED, p.host.dispositions["download"]!!.result)
        assertEquals("not-saved", p.host.dispositions["download"]!!.reason)
    }
    @Test fun publicationNeverOverwritesAndDuplicateBulkCannotPublishTwice() {
        val p = Pair(); File(p.guestDir, "test.bin").writeText("old")
        p.startDownload(byteArrayOf(5)); val bulk = ArrayList<ByteArray>()
        p.host.pumpBulk { bulk += it; true }; bulk.forEach { p.guest.receiveBulk(it); p.guest.receiveBulk(it) }
        assertEquals("old", File(p.guestDir, "test.bin").readText())
        assertArrayEquals(byteArrayOf(5), p.local.single().readBytes())
        assertEquals("test (2).bin", p.local.single().name); p.assertNoPartials()
    }
    @Test fun deadlineChecksAfterSourceReadAndBackwardElapsedDoesNotExtendIt() {
        val p = Pair(); var reads = 0
        val timed = object : FileAreas.Source {
            override val size = 1L
            override fun read(offset: Long, into: ByteArray, length: Int): Int { reads++; into[0] = 1; p.now = 300_000; return 1 }
        }
        val entry = p.publish(byteArrayOf(1), sha(byteArrayOf(1)), timed)
        assertTrue(p.guest.queueDownload(entry.id, 0)); p.guestControls().forEach(p::deliverHost); p.hostControls().forEach(p::deliverGuest)
        var enqueues = 0; p.host.pumpBulk { enqueues++; true }; assertEquals(1, reads); assertEquals(0, enqueues)
        assertEquals(RelayFileDisposition.Result.UNCONFIRMED, p.host.dispositions["download"]!!.result)
        p.now = 0; p.host.maintain(); assertFalse(p.host.pending)
    }
    @Test fun fileRouteLossPreservesPublishedFileAndNeverRevivesAsDirect() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); p.guest.end("selected-relay-lost"); p.host.end("selected-relay-lost")
        assertEquals(1, p.local.size); assertEquals(RelayFileDisposition.Result.SAVED_LOCAL, p.guest.dispositions["download"]!!.result)
        p.cap = null; assertFalse(p.guest.resolveDirect()); assertFalse(p.guest.queueDownload("any", 0))
        p.cap = 65_536; p.guest.waiting(); assertEquals(RelayFileRoute.ENDED, p.guest.route)
        assertTrue(p.guestControls().isEmpty()); p.assertNoPartials()
    }
    @Test fun nullCapabilityCannotMakeWaitingReadyAndOnlyUnusedInitialRouteCanResolveDirect() {
        val p = Pair(); p.cap = null
        assertFalse(p.guest.queueDownload("any", 0)); assertEquals(RelayFileRoute.WAITING, p.guest.route)
        assertTrue(p.guest.resolveDirect()); assertEquals(RelayFileRoute.LEGACY, p.guest.route)
        p.host.waiting(); p.cap = 65_537; p.host.maintain(); assertEquals(RelayFileRoute.ENDED, p.host.route)
        assertFalse(p.host.resolveDirect())
    }
    @Test fun enqueueExceptionEndsFileRouteAndKeepsPublishedBytes() {
        val p = Pair(); p.startDownload(); p.downloadBytes()
        p.guest.pumpControl { throw IllegalStateException("owned fake queue failed") }
        assertEquals(RelayFileRoute.ENDED, p.guest.route); assertEquals(1, p.local.size)
        assertEquals(RelayFileDisposition.Result.SAVED_LOCAL, p.guest.dispositions["download"]!!.result)
    }
    @Test fun unsentMetadataIsBoundedByOriginalDeadlineWithoutCatchup() {
        val p = Pair(); assertTrue(p.guest.queueListing(p.area.id)); var tries = 0
        p.guest.pumpControl { tries++; false }; p.guest.pumpControl { tries++; false }; assertEquals(1, tries)
        p.now = 300_000; p.guest.pumpControl { tries++; false }
        assertEquals(1, tries); assertEquals(RelayFileRoute.ENDED, p.guest.route); assertFalse(p.guest.pending)
    }
    @Test fun eofAndChangedSourceFailBeforeAnyBulkIsAccepted() {
        for (changed in listOf(false, true)) {
            val p = Pair(); var sourceSize = 1L; var reads = 0
            val unavailable = object : FileAreas.Source {
                override val size get() = sourceSize
                override fun read(offset: Long, into: ByteArray, length: Int): Int { reads++; return -1 }
            }
            val entry = p.publish(byteArrayOf(1), sha(byteArrayOf(1)), unavailable)
            assertTrue(p.guest.queueDownload(entry.id, 0)); p.guestControls().forEach(p::deliverHost)
            p.hostControls().forEach(p::deliverGuest)
            if (changed) sourceSize = 2
            var sent = 0; p.host.pumpBulk { sent++; true }
            assertEquals(0, sent); assertEquals(if (changed) 0 else 1, reads)
            assertEquals(RelayFileDisposition.Result.FAILED, p.host.dispositions["download"]!!.result)
            p.hostControls().forEach(p::deliverGuest); assertTrue(p.local.isEmpty()); p.assertNoPartials()
        }
    }
    @Test fun falseBulkEnqueueRetainsOneChunkWithoutReadingItAgain() {
        val p = Pair(); var reads = 0; val data = byteArrayOf(1, 2, 3)
        val original = source(data)
        val entry = p.publish(data, sha(data), object : FileAreas.Source {
            override val size = original.size
            override fun read(offset: Long, into: ByteArray, length: Int): Int { reads++; return original.read(offset, into, length) }
        })
        assertTrue(p.guest.queueDownload(entry.id, 0)); p.guestControls().forEach(p::deliverHost); p.hostControls().forEach(p::deliverGuest)
        var first: ByteArray? = null
        p.host.pumpBulk { first = it.copyOf(); false }; repeat(10) { p.host.pumpBulk { assertArrayEquals(first, it); false } }
        assertEquals(1, reads)
        val accepted = ArrayList<ByteArray>(); p.host.pumpBulk { accepted += it; true }
        assertEquals(1, reads); accepted.forEach(p.guest::receiveBulk); assertArrayEquals(data, p.local.single().readBytes())
    }
    @Test fun backwardElapsedCannotMakeReceiptRetryEarly() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); p.saved()
        p.now = 1_900; assertTrue(p.guestControls().isEmpty())
        p.now = -10_000; assertTrue(p.guestControls().isEmpty())
        p.now = 1_999; assertTrue(p.guestControls().isEmpty())
        p.now = 2_000; p.saved()
    }
    @Test fun staleSavedAndCorrelatedFailureCannotTouchNewDirectionOwner() {
        val p = Pair(); p.startDownload(); p.downloadBytes(); val oldSaved = p.saved(); p.deliverHost(oldSaved)
        p.hostControls().forEach(p::deliverGuest)
        assertTrue(p.guest.queueDownload(p.files.entries(p.area.id).single().id, 0))
        p.guestControls().forEach(p::deliverHost); p.hostControls().forEach(p::deliverGuest)
        val current = p.host.dispositions["download"]!!
        p.deliverHost(oldSaved)
        val old = message(oldSaved)
        p.deliverHost(SessionProtocol.encode(SessionProtocol.REFUSED, old.fields - "name" + ("reason" to "not-saved")))
        assertEquals(current, p.host.dispositions["download"]); assertEquals(1, p.host.slotCount)
    }
    @Test fun validCorrelatedFailureCanFailSenderButWrongTransferCannot() {
        val p = Pair(); p.startDownload(); val s = p.host.dispositions["download"]!!
        val entry = p.files.entries(p.area.id).single()
        val tuple = SessionProtocol.FileReceipt(s.request, s.transfer!!, "download", entry.size, SessionProtocol.hex(entry.sha256))
        p.deliverHost(SessionProtocol.encode(SessionProtocol.REFUSED, tuple.copy(transfer = "f".repeat(16)).fields() + ("reason" to "not-saved")))
        assertEquals(RelayFileDisposition.Result.PENDING, p.host.dispositions["download"]!!.result)
        p.deliverHost(SessionProtocol.encode(SessionProtocol.REFUSED, tuple.fields() + ("reason" to "not-saved")))
        assertEquals(RelayFileDisposition.Result.FAILED, p.host.dispositions["download"]!!.result)
        assertFalse(p.host.pending)
    }
    @Test fun accessRevocationAfterAllBytesQueuedCannotClaimRemoteAbsence() {
        val p = Pair(); val entry = p.startDownload(); p.downloadBytes()
        p.files.unpublish(entry.id); p.host.maintain()
        assertEquals(RelayFileDisposition.Result.UNCONFIRMED, p.host.dispositions["download"]!!.result)
        assertEquals(1, p.local.size)
    }
}
