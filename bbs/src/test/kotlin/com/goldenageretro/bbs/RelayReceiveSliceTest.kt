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

import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Raw selected-wire range admission; actual owned storage, not actor/Android qualification. */
class RelayReceiveSliceTest {
    @get:Rule val temp = TemporaryFolder()
    private val id = "01fe80aa55cc0099"
    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
    private class Gate : Closeable {
        val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)
        fun hold() { entered.countDown(); check(released.await(3, TimeUnit.SECONDS)) { "owned slice gate expired" } }
        fun await() = assertTrue("actual payload write entered", entered.await(2, TimeUnit.SECONDS))
        override fun close() { released.countDown() }
    }
    private class Folder(val directory: File) : InboxFolder, RelayPublicationFolder, Closeable {
        private val real = DirectoryFolder(directory)
        var writeGate: Gate? = null
        var writes = 0
        private val outputs = ArrayList<OutputStream>()
        private inner class Part(val actual: InboxFolder.Partial) : InboxFolder.Partial by actual {
            override fun output(): OutputStream {
                val stream = actual.output().also { outputs += it }
                return object : OutputStream() {
                    override fun write(value: Int) { stream.write(value) }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        writes++; writeGate?.hold(); stream.write(bytes, offset, length)
                    }
                    override fun flush() { stream.flush() }
                    override fun close() { stream.close() }
                }
            }
        }
        override fun names(): Set<String> = real.names()
        override fun relayNames(): Set<String>? = real.relayNames()
        override fun freeBytes(): Long = real.freeBytes()
        override fun partials(): List<InboxFolder.Partial> = real.partials()
        override fun createPartial(name: String): InboxFolder.Partial? = real.createPartial(name)?.let { Part(it) }
        override fun publish(partial: InboxFolder.Partial, name: String): Received? = error("no legacy publication")
        override fun publishRelay(partial: InboxFolder.Partial, name: String): RelayPublicationFolder.Result =
            real.publishRelay((partial as Part).actual, name)
        override fun relayPartialPresence(partial: InboxFolder.Partial): RelayPublicationFolder.PartialPresence =
            real.relayPartialPresence((partial as Part).actual)
        override fun close() {
            var failure: Throwable? = null
            outputs.forEach { stream ->
                try { stream.close() } catch (problem: Throwable) {
                    val first = failure
                    if (first == null) failure = problem else if (first !== problem) first.addSuppressed(problem)
                }
            }
            failure?.let { throw it }
        }
    }
    private fun owned(body: (RelayReceiveOwner, Folder) -> Unit) {
        val owner = RelayReceiveOwner(RelayReceiveOwner.Role.CALLER) { 0 }
        val folder = Folder(temp.newFolder())
        var primary: Throwable? = null
        try { body(owner, folder) } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            folder.writeGate?.close()
            var cleanup: Throwable? = null
            try {
                owner.detachActor()
                val retired = owner.awaitRetirement(2000)
                assertTrue("actual slice worker finalized", retired.workerFinalized)
                assertTrue("actual slice worker thread retired", retired.workerThreadEnded)
                assertTrue("slice cleanup is known", retired.cleanupKnown)
                assertFalse("no slice fixture quarantine", retired.quarantined)
            } catch (problem: Throwable) { cleanup = problem }
            try { folder.close() } catch (problem: Throwable) {
                val first = cleanup
                if (first == null) cleanup = problem else if (first !== problem) first.addSuppressed(problem)
            }
            cleanup?.let { problem ->
                val first = primary
                if (first == null) throw problem else if (first !== problem) first.addSuppressed(problem)
            }
        }
    }
    private fun completion(owner: RelayReceiveOwner): RelayReceiveOwner.Completion {
        val result = AtomicReference<RelayReceiveOwner.Completion?>()
        val until = System.nanoTime() + 2_000_000_000L
        while (result.get() == null && System.nanoTime() < until) {
            result.set(owner.poll())
            if (result.get() == null) Thread.sleep(2)
        }
        assertTrue("actual slice completion", result.get() != null)
        return checkNotNull(result.get())
    }
    private fun begin(owner: RelayReceiveOwner, folder: Folder, payload: ByteArray): RelayReceiveOwner.Handle {
        val lease = checkNotNull(owner.bindTarget(FileInbox(folder), Any(), Any()))
        val offered = owner.offerBegin(lease, Any(), Any(), Any(), "r", id, RelayReceiveOwner.Direction.UPLOAD,
            0, "received.bin", payload.size.toLong(), sha(payload))
        assertTrue(offered is RelayReceiveOwner.BeginOffer.Accepted)
        val handle = (offered as RelayReceiveOwner.BeginOffer.Accepted).handle
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
        return handle
    }
    private fun finish(owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle, folder: Folder, expected: ByteArray) {
        val written = completion(owner)
        assertSame(handle, written.handle)
        assertTrue("payload reaches actual stream", written.outcome is RelayReceiveOwner.Outcome.Written)
        assertEquals(expected.size.toLong(), (written.outcome as RelayReceiveOwner.Outcome.Written).actualWritten)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerFinish(handle))
        assertSame("actual whole payload hash passes", RelayReceiveOwner.Outcome.Prepared, completion(owner).outcome)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerCandidate(handle))
        val candidate = completion(owner).outcome
        assertTrue(candidate is RelayReceiveOwner.Outcome.CandidateReady)
        val grant = checkNotNull(owner.authorize(handle, checkNotNull((candidate as RelayReceiveOwner.Outcome.CandidateReady).candidate)))
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(handle, grant))
        val published = completion(owner).outcome
        assertTrue("actual publication", published is RelayReceiveOwner.Outcome.Published)
        assertTrue((published as RelayReceiveOwner.Outcome.Published).current)
        assertArrayEquals("published bytes are exactly payload", expected, File(folder.directory, published.publication.name).readBytes())
        assertTrue(owner.release(handle))
    }

    /** Frozen old decoder oracle; deliberately independent of the new shared header helper. */
    private class Legacy(val kind: Byte, val id: String, val offset: Long, val data: ByteArray)
    private fun oldDecode(bytes: ByteArray): Legacy? {
        if (bytes.size < 17 || bytes.size > 17 + 60 * 1024) return null
        val kind = bytes[0]
        if (kind != 1.toByte() && kind != 2.toByte()) return null
        val id = bytes.copyOfRange(1, 9).joinToString("") { "%02x".format(it) }
        val offset = ByteBuffer.wrap(bytes, 9, 8).long
        if (offset < 0) return null
        return Legacy(kind, id, offset, bytes.copyOfRange(17, bytes.size))
    }
    private fun compare(bytes: ByteArray) {
        val old = oldDecode(bytes)
        val range = SessionProtocol.Bulk.headerRange(bytes)
        val decoded = SessionProtocol.Bulk.decode(bytes)
        if (old == null) { assertNull(range); assertNull(decoded); return }
        val actual = checkNotNull(range); val frame = checkNotNull(decoded)
        assertEquals(old.kind, actual.kind); assertEquals(old.id, actual.id); assertEquals(old.offset, actual.offset)
        assertEquals(17, actual.dataStart); assertEquals(bytes.size - 17, actual.dataLength)
        assertEquals(old.kind, frame.kind); assertEquals(old.id, frame.id); assertEquals(old.offset, frame.offset)
        assertArrayEquals(old.data, frame.data)
        assertArrayEquals(old.data, bytes.copyOfRange(actual.dataStart, actual.dataStart + actual.dataLength))
    }

    @Test(timeout = 15_000) fun headerRangeAndLegacyDecodeAgreeOnBounds() {
        val bulk = SessionProtocol.Bulk
        compare(ByteArray(bulk.HEADER - 1))
        val empty = ByteArray(0)
        assertNull("historical zero-length frame refuses", oldDecode(empty))
        compare(empty)
        for (length in 1 until bulk.HEADER) {
            for (kind in listOf(bulk.DOWNLOAD, bulk.UPLOAD)) {
                val short = ByteArray(length).also { it[0] = kind }
                assertNull("historical valid-kind short frame refuses", oldDecode(short))
                compare(short)
            }
        }
        for (length in listOf(0, bulk.CHUNK)) {
            val wire = bulk.encode(bulk.UPLOAD, id, Long.MAX_VALUE, ByteArray(length) { it.toByte() }, length)
            compare(wire)
            assertEquals(id, checkNotNull(bulk.headerRange(wire)).id)
            assertEquals(Long.MAX_VALUE, checkNotNull(bulk.headerRange(wire)).offset)
        }
        compare(ByteArray(bulk.HEADER + bulk.CHUNK + 1) { 2 })
        val badKind = bulk.encode(bulk.UPLOAD, id, 0, byteArrayOf(), 0).also { it[0] = 3 }
        compare(badKind)
        compare(bulk.encode(bulk.DOWNLOAD, id, -1, byteArrayOf(), 0))
        val random = Random(711)
        repeat(64) {
            val rawId = ByteArray(8).also(random::nextBytes)
            val offset = random.nextLong().ushr(1)
            val wire = ByteBuffer.allocate(20).put(if (it % 2 == 0) bulk.UPLOAD else bulk.DOWNLOAD)
                .put(rawId).putLong(offset).put(byteArrayOf(7, -128, 127)).array()
            compare(wire)
            assertEquals(rawId.joinToString("") { byte -> "%02x".format(byte) }, checkNotNull(bulk.headerRange(wire)).id)
        }
    }

    @Test(timeout = 15_000) fun wireSliceWritesOnlyPayload() = owned { owner, folder ->
        val payload = ByteArray(SessionProtocol.Bulk.CHUNK) { (it * 31).toByte() }
        val handle = begin(owner, folder, payload)
        val wire = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD, id, 0, payload, payload.size)
        val header = checkNotNull(SessionProtocol.Bulk.headerRange(wire))
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, header.offset, wire, header.dataStart, header.dataLength))
        finish(owner, handle, folder, payload)
    }

    @Test(timeout = 15_000) fun wireSliceRejectsOverflowWithoutByteCredit() = owned { owner, folder ->
        val handle = begin(owner, folder, byteArrayOf(7))
        val wire = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD, id, 0, byteArrayOf(7), 1)
        for ((start, length) in listOf(-1 to 1, Int.MAX_VALUE to 1, wire.size + 1 to 0,
            0 to -1, 1 to Int.MAX_VALUE, wire.size to 1, wire.size - 1 to 2)) {
            assertSame("invalid wire range refuses before reservation", RelayReceiveOwner.Offer.REFUSED,
                owner.offerWrite(handle, 0, wire, start, length))
            assertEquals(0, owner.retirement().credits); assertEquals(0, owner.retirement().queuedActiveBytes)
        }
        for (offset in listOf(-1L, Long.MAX_VALUE, 1L)) {
            assertSame("file offset refuses before reservation", RelayReceiveOwner.Offer.REFUSED,
                owner.offerWrite(handle, offset, wire, SessionProtocol.Bulk.HEADER, 1))
        }
        assertEquals(0, folder.writes)
        assertEquals(0, owner.retirement().credits); assertEquals(0, owner.retirement().queuedActiveBytes)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, wire, SessionProtocol.Bulk.HEADER, 1))
        finish(owner, handle, folder, byteArrayOf(7))
    }

    @Test(timeout = 15_000) fun acceptedWireRangeIsCopiedBeforeCallerMutation() = owned { owner, folder ->
        val payload = ByteArray(128) { (it xor 0x5a).toByte() }
        val handle = begin(owner, folder, payload)
        val gate = Gate().also { folder.writeGate = it }
        val wire = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD, id, 0, payload, payload.size)
        val header = checkNotNull(SessionProtocol.Bulk.headerRange(wire))
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, wire, header.dataStart, header.dataLength))
        gate.await()
        assertEquals(payload.size, owner.retirement().queuedActiveBytes)
        assertEquals(1, owner.retirement().credits)
        wire.fill(0)
        gate.close()
        finish(owner, handle, folder, payload)
        assertEquals(0, owner.retirement().queuedActiveBytes); assertEquals(0, owner.retirement().credits)
    }
}
