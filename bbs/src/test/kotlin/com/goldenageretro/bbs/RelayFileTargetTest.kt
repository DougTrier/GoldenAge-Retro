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
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Exact owned folder fault witnesses: never personal data, SAF grants, or a provider/security qualification. */
class RelayFileTargetTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 0L
    private var permit: String? = "selected-generation"
    private val bytes = byteArrayOf(7)
    private val hash get() = MessageDigest.getInstance("SHA-256").digest(bytes)
    private val transfer = "b".repeat(16)
    private val kept = ArrayList<Received>()
    private fun message(bytes: ByteArray) = SessionProtocol.decode(bytes, SessionProtocol.FILE_TYPES) as SessionProtocol.Decoded.Message
    private fun receiver(folder: InboxFolder, size: Long = 1, digest: ByteArray = hash): RelayFileSession {
        val inbox = FileInbox(folder, clock = { now }, relayPermit = { permit })
        val relay = RelayFileSession(null, "", { inbox }, { now }, { now }, { 65_536L }, onLocalSaved = { kept += it }).apply { waiting() }
        assertTrue(relay.queueDownload("fixture", 0))
        val request = ArrayList<ByteArray>(); relay.pumpControl { request += it; true }
        relay.receive(message(SessionProtocol.encode(SessionProtocol.DOWNLOAD_START, mapOf("request" to message(request.single()).fields["request"],
            "transfer" to transfer, "direction" to "download", "file" to "fixture", "offset" to 0L,
            "name" to "received.bin", "size" to size, "sha256" to SessionProtocol.hex(digest)))))
        return relay
    }
    private fun deliver(relay: RelayFileSession) = relay.receiveBulk(
        SessionProtocol.Bulk.encode(SessionProtocol.Bulk.DOWNLOAD, transfer, 0, bytes, bytes.size))
    private fun result(relay: RelayFileSession) = checkNotNull(relay.dispositions["download"])

    @Test fun permissionRevokedWhileHashingPreventsPublication() {
        val dir = tmp.newFolder(); val base = DirectoryFolder(dir)
        val folder = object : InboxFolder by base {
            override fun createPartial(name: String): InboxFolder.Partial? = base.createPartial(name)?.let { own ->
                object : InboxFolder.Partial by own {
                    override fun input(): InputStream = object : FilterInputStream(own.input()) {
                        override fun close() { super.close(); permit = null }
                    }
                }
            }
        }
        val relay = receiver(folder); deliver(relay)
        assertTrue(kept.isEmpty()); assertTrue(dir.list()!!.isEmpty())
        assertEquals(RelayFileDisposition.Result.FAILED, result(relay).result)
    }
    @Test fun targetGenerationChangedByFinalListingIsCheckedAgainBeforePublish() {
        val dir = tmp.newFolder(); val base = DirectoryFolder(dir); var publishes = 0
        val folder = object : InboxFolder by base {
            override fun names(): Set<String> { val names = base.names(); permit = "replacement-generation"; return names }
            override fun publish(partial: InboxFolder.Partial, name: String): Received? { publishes++; return base.publish(partial, name) }
        }
        val relay = receiver(folder); deliver(relay)
        assertEquals(0, publishes); assertTrue(kept.isEmpty()); assertTrue(dir.list()!!.isEmpty())
    }
    @Test fun elapsedDeadlineReachedWhileHashingPreventsPublication() {
        val dir = tmp.newFolder(); val base = DirectoryFolder(dir)
        val folder = object : InboxFolder by base {
            override fun createPartial(name: String): InboxFolder.Partial? = base.createPartial(name)?.let { own ->
                object : InboxFolder.Partial by own {
                    override fun input(): InputStream = object : FilterInputStream(own.input()) {
                        override fun close() { super.close(); now = 300_000 }
                    }
                }
            }
        }
        val relay = receiver(folder); deliver(relay)
        assertTrue(kept.isEmpty()); assertTrue(dir.list()!!.isEmpty()); assertEquals("deadline", result(relay).reason)
    }
    @Test fun writeFailureDeletesOnlyOwnedPartialAndLeavesSentinel() {
        val dir = tmp.newFolder(); File(dir, "keep.srm").writeText("saved"); val base = DirectoryFolder(dir)
        val folder = object : InboxFolder by base {
            override fun createPartial(name: String): InboxFolder.Partial? = base.createPartial(name)?.let { own ->
                object : InboxFolder.Partial by own {
                    override fun output(): OutputStream = object : FilterOutputStream(own.output()) {
                        override fun write(b: ByteArray, off: Int, len: Int) { throw java.io.IOException("owned injected write failure") }
                    }
                }
            }
        }
        val relay = receiver(folder); deliver(relay)
        assertEquals(setOf("keep.srm"), dir.list()!!.toSet()); assertEquals("saved", File(dir, "keep.srm").readText())
        assertEquals(RelayFileDisposition.Result.FAILED, result(relay).result); assertFalse(result(relay).cleanupError)
    }
    @Test fun deletionFailureIsReportedAsCleanupErrorRatherThanHiddenSuccess() {
        val dir = tmp.newFolder(); File(dir, "keep.srm").writeText("saved"); val base = DirectoryFolder(dir)
        val folder = object : InboxFolder by base {
            override fun createPartial(name: String): InboxFolder.Partial? = base.createPartial(name)?.let { own ->
                object : InboxFolder.Partial by own {
                    override fun delete() { throw java.io.IOException("owned injected deletion failure") }
                }
            }
        }
        val relay = receiver(folder); relay.end("stopped")
        assertEquals(RelayFileDisposition.Result.FAILED, result(relay).result); assertTrue(result(relay).cleanupError)
        assertTrue(dir.list()!!.any { FileInbox.isPartial(it) }); assertEquals("saved", File(dir, "keep.srm").readText())
        assertTrue(kept.isEmpty())
    }
    @Test fun outputSetupFailureReportsUnremovedOwnedPartial() {
        val dir = tmp.newFolder(); val base = DirectoryFolder(dir)
        val folder = object : InboxFolder by base {
            override fun createPartial(name: String): InboxFolder.Partial? = base.createPartial(name)?.let { own ->
                object : InboxFolder.Partial by own {
                    override fun output(): OutputStream = throw java.io.IOException("owned injected open failure")
                    override fun delete() { throw java.io.IOException("owned injected deletion failure") }
                }
            }
        }
        val relay = receiver(folder)
        assertTrue(result(relay).cleanupError); assertEquals(RelayFileDisposition.Result.FAILED, result(relay).result)
        assertTrue(dir.list()!!.any { FileInbox.isPartial(it) }); assertTrue(kept.isEmpty())
    }
    @Test fun zeroByteTargetRevocationBeforeReadyCannotCreateOrPublish() {
        val dir = tmp.newFolder(); val base = DirectoryFolder(dir); var created = 0
        val folder = object : InboxFolder by base {
            override fun createPartial(name: String): InboxFolder.Partial? { created++; return base.createPartial(name) }
        }
        val inbox = FileInbox(folder, clock = { now }, relayPermit = { permit })
        val relay = RelayFileSession(null, "", { inbox }, { now }, { now }, { 65_536L }).apply { waiting() }
        assertTrue(relay.queueDownload("fixture", 0)); val out = ArrayList<ByteArray>(); relay.pumpControl { out += it; true }
        permit = null
        relay.receive(message(SessionProtocol.encode(SessionProtocol.DOWNLOAD_START, mapOf("request" to message(out.single()).fields["request"],
            "transfer" to transfer, "direction" to "download", "file" to "fixture", "offset" to 0L,
            "name" to "empty.bin", "size" to 0L, "sha256" to SessionProtocol.hex(MessageDigest.getInstance("SHA-256").digest(byteArrayOf()))))))
        assertEquals(0, created); assertTrue(dir.list()!!.isEmpty()); assertEquals(RelayFileDisposition.Result.FAILED, result(relay).result)
    }
    @Test fun oldDirectBeginAndFinishStillUseDefaultNoPermitContract() {
        val dir = tmp.newFolder(); val inbox = FileInbox(dir)
        assertNull(inbox.relayTargetIdentity())
        val incoming = checkNotNull(inbox.begin("direct.bin", 1)); assertTrue(incoming.write(0, bytes))
        assertArrayEquals(bytes, checkNotNull(incoming.finish(hash)).readBytes())
        assertEquals(setOf("direct.bin"), dir.list()!!.toSet())
    }
}
