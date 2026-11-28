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
import java.io.FilterInputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Owned actual directory/streams and bounded gates, not an actor/Android/provider qualification. */
class RelayReceiveOwnerTest {
    @get:Rule val temp = TemporaryFolder()
    private val ids = AtomicInteger()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private class Gate : Closeable {
        val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)
        fun hold() { entered.countDown(); check(released.await(3, TimeUnit.SECONDS)) { "owned storage gate expired" } }
        fun await() = assertTrue("actual owned storage operation entered", entered.await(2, TimeUnit.SECONDS))
        override fun close() = released.countDown()
    }
    private class Folder(val directory: File) : InboxFolder, RelayPublicationFolder, Closeable {
        val real = DirectoryFolder(directory)
        val threads: MutableSet<Thread> = ConcurrentHashMap.newKeySet()
        val creates = AtomicInteger(); val writes = AtomicInteger(); val closes = AtomicInteger()
        val reads = AtomicInteger(); val listings = AtomicInteger(); val publications = AtomicInteger(); val deletes = AtomicInteger()
        var createGate: Gate? = null; var writeGate: Gate? = null; var hashGate: Gate? = null
        var publishGate: Gate? = null; var cleanupGate: Gate? = null
        var nullCreate = false
        var createFailure: IOException? = null
        var writeFailure: IOException? = null
        var deleteFailure: IOException? = null
        var unknownPresence = false
        var unknownAfterMove = false
        var collideOnce = false
        private val outputs = ArrayList<OutputStream>()
        private fun touch() { threads += Thread.currentThread() }
        private inner class Part(val actual: InboxFolder.Partial) : InboxFolder.Partial by actual {
            override fun output(): OutputStream {
                touch()
                val output = actual.output().also { outputs += it }
                return object : OutputStream() {
                    override fun write(value: Int) { touch(); output.write(value) }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        touch(); writes.incrementAndGet(); writeGate?.hold(); writeFailure?.let { throw it }; output.write(bytes, offset, length)
                    }
                    override fun flush() { touch(); output.flush() }
                    override fun close() { touch(); closes.incrementAndGet(); output.close() }
                }
            }
            override fun input() = object : FilterInputStream(actual.input()) {
                override fun read(bytes: ByteArray): Int = read(bytes, 0, bytes.size)
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    touch(); reads.incrementAndGet(); hashGate?.hold(); return super.read(bytes, offset, length)
                }
            }
            override fun delete() { touch(); deletes.incrementAndGet(); cleanupGate?.hold(); deleteFailure?.let { throw it }; actual.delete() }
        }
        override fun names(): Set<String> = real.names()
        override fun relayNames(): Set<String>? { touch(); listings.incrementAndGet(); return real.relayNames() }
        override fun createPartial(name: String): InboxFolder.Partial? {
            touch(); creates.incrementAndGet(); createGate?.hold()
            createFailure?.let { throw it }
            if (nullCreate) return null
            return real.createPartial(name)?.let { Part(it) }
        }
        override fun publish(partial: InboxFolder.Partial, name: String): Received? = error("worker must not use legacy publication")
        override fun publishRelay(partial: InboxFolder.Partial, name: String): RelayPublicationFolder.Result {
            touch(); publications.incrementAndGet(); publishGate?.hold()
            if (collideOnce) { collideOnce = false; File(directory, name).writeText("raced sentinel") }
            val result = real.publishRelay((partial as Part).actual, name)
            return if (unknownAfterMove && result is RelayPublicationFolder.Result.Published) RelayPublicationFolder.Result.Unknown else result
        }
        override fun relayPartialPresence(partial: InboxFolder.Partial): RelayPublicationFolder.PartialPresence {
            touch(); return if (unknownPresence) RelayPublicationFolder.PartialPresence.UNKNOWN else real.relayPartialPresence((partial as Part).actual)
        }
        override fun freeBytes(): Long { touch(); return real.freeBytes() }
        override fun partials(): List<InboxFolder.Partial> { touch(); return real.partials() }
        fun releaseGates() { listOf(createGate, writeGate, hashGate, publishGate, cleanupGate).forEach { it?.close() } }
        override fun close() {
            var failure: Throwable? = null
            outputs.forEach { output ->
                try { output.close() } catch (problem: Throwable) {
                    val first = failure
                    if (first == null) failure = problem else if (first !== problem) first.addSuppressed(problem)
                }
            }
            failure?.let { throw it }
        }
    }

    private fun owned(role: RelayReceiveOwner.Role = RelayReceiveOwner.Role.CALLER, publicStreamFiles: Boolean = false,
        body: (RelayReceiveOwner, Folder, AtomicLong) -> Unit) {
        val clock = AtomicLong()
        val owner = RelayReceiveOwner(role, clock::get, publicStreamFiles)
        val folder = Folder(temp.newFolder())
        var primary: Throwable? = null
        try { body(owner, folder, clock) }
        catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            folder.releaseGates()
            try {
                owner.detachActor()
                val retired = owner.awaitRetirement(2000)
                assertTrue("actual owned worker thread exited before fixture stream retirement", retired.workerThreadEnded)
                assertTrue("actual owned worker finalization observed", retired.workerFinalized)
                folder.close()
            } catch (cleanup: Throwable) {
                val first = primary
                if (first == null) throw cleanup else if (first !== cleanup) first.addSuppressed(cleanup)
            }
        }
    }
    @Test fun publicStorageAdmissionAndOpenRecordShareTheLargeImmutableBudget() {
        for (lateBegin in listOf(false,true)) owned(publicStreamFiles=true) { owner,folder,clock ->
            val inbox=checkNotNull(FileInbox.forPublicRelayTarget(folder,"public-owner-budget",clock=clock::get))
            val target=checkNotNull(inbox.claimRelayReceivingOwner(owner))
            if(lateBegin) clock.set(300_000)
            val offered=owner.offerBegin(target,Any(),Any(),Any(),"public-budget","public-transfer",RelayReceiveOwner.Direction.UPLOAD,
                0,"large.bin",100_000_000L,ByteArray(32){1})
            assertTrue("late public begin remains inside its size budget",offered is RelayReceiveOwner.BeginOffer.Accepted)
            val handle=(offered as RelayReceiveOwner.BeginOffer.Accepted).handle
            assertSame(RelayReceiveOwner.Outcome.Begun,completion(owner).outcome)
            clock.set(300_000);owner.expire();assertTrue("open public record survives classic cutoff",owner.isCurrent(handle))
            assertSame(RelayReceiveOwner.Offer.ACCEPTED,owner.offerWrite(handle,0,byteArrayOf(1)))
            assertTrue(completion(owner).outcome is RelayReceiveOwner.Outcome.Written)
            clock.set(1_646_000);owner.expire();assertFalse(owner.isCurrent(handle))
            await("expired owned storage retires with known cleanup") {owner.terminal(handle)?.cleanupKnown==true}
            assertEquals(RelayReceiveOwner.End.REFUSED,checkNotNull(owner.terminal(handle)).end)
            assertTrue(folder.directory.listFiles()!!.none {it.name.startsWith(".part-") || it.name=="large.bin"})
        }
    }
    private fun await(message: String, condition: () -> Boolean) {
        val until = System.nanoTime() + 2_000_000_000L
        while (!condition() && System.nanoTime() < until) Thread.sleep(2)
        assertTrue(message, condition())
    }
    private fun completion(owner: RelayReceiveOwner): RelayReceiveOwner.Completion {
        val result = AtomicReference<RelayReceiveOwner.Completion?>()
        await("actual bounded worker completion observed") {
            if (result.get() == null) result.set(owner.poll())
            result.get() != null
        }
        return checkNotNull(result.get())
    }
    private fun lease(owner: RelayReceiveOwner, folder: Folder): RelayReceiveOwner.TargetLease =
        checkNotNull(owner.bindTarget(FileInbox(folder), Any(), Any()))
    private fun begin(owner: RelayReceiveOwner, lease: RelayReceiveOwner.TargetLease, bytes: ByteArray,
        name: String = "received.bin", slot: Any = Any(), generation: Any = Any(), channel: Any = Any()): RelayReceiveOwner.Handle {
        val id = ids.incrementAndGet().toString()
        val result = owner.offerBegin(lease, channel, slot, generation, id, id, RelayReceiveOwner.Direction.UPLOAD,
            0, name, bytes.size.toLong(), sha(bytes))
        assertTrue("begin offer is admitted but is not READY", result is RelayReceiveOwner.BeginOffer.Accepted)
        return (result as RelayReceiveOwner.BeginOffer.Accepted).handle
    }
    private fun prepared(owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle, bytes: ByteArray) {
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, bytes))
        val written = completion(owner)
        assertSame(handle, written.handle)
        assertTrue(written.outcome is RelayReceiveOwner.Outcome.Written)
        assertEquals(bytes.size.toLong(), (written.outcome as RelayReceiveOwner.Outcome.Written).actualWritten)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerFinish(handle))
        assertSame(RelayReceiveOwner.Outcome.Prepared, completion(owner).outcome)
    }
    private fun candidate(owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle): RelayReceiveOwner.Candidate {
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerCandidate(handle))
        val event = completion(owner)
        assertSame(handle, event.handle)
        assertTrue(event.outcome is RelayReceiveOwner.Outcome.CandidateReady)
        return checkNotNull((event.outcome as RelayReceiveOwner.Outcome.CandidateReady).candidate)
    }
    private fun published(owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle): RelayReceiveOwner.Outcome.Published {
        val exact = candidate(owner, handle)
        val grant = checkNotNull(owner.authorize(handle, exact))
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(handle, grant))
        val result = completion(owner)
        assertSame(handle, result.handle)
        assertTrue("actual verified publication is required", result.outcome is RelayReceiveOwner.Outcome.Published)
        return result.outcome as RelayReceiveOwner.Outcome.Published
    }
    private fun responsive(gate: Gate, action: () -> Unit) {
        gate.await()
        val completed = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val observer = Thread({ try { action() } catch (problem: Throwable) { failure.set(problem) } finally { completed.countDown() } }, "owned-authority-observer")
        var primary: Throwable? = null
        try {
            observer.start()
            assertTrue("independent authority observation completes while actual IO stays held", completed.await(500, TimeUnit.MILLISECONDS))
            failure.get()?.let { throw it }
        } catch (problem: Throwable) { primary = problem; throw problem }
        finally {
            gate.close()
            try { observer.join(2000); assertFalse("owned observer retired before fixture cleanup", observer.isAlive) }
            catch (cleanup: Throwable) { val first = primary; if (first == null) throw cleanup else if (first !== cleanup) first.addSuppressed(cleanup) }
        }
    }

    @Test(timeout = 15_000) fun heldCreateAllowsIndependentAuthorityAndCancellation() = owned { owner, folder, _ ->
        val gate = Gate().also { folder.createGate = it }
        val handle = begin(owner, lease(owner, folder), byteArrayOf(7))
        responsive(gate) {
            assertEquals(1, owner.retirement().handles)
            owner.cancel(handle)
            assertFalse(owner.retirement().cleanupKnown)
        }
        val result = completion(owner)
        assertSame(handle, result.handle); assertSame(RelayReceiveOwner.Outcome.Skipped, result.outcome)
        assertTrue(checkNotNull(owner.terminal(handle)).cleanupKnown)
        assertEquals(0, folder.publications.get()); assertEquals(1, folder.closes.get())
    }

    @Test(timeout = 15_000) fun heldWriteRetainsItsByteReservationAndCopiesCallerPayload() = owned { owner, folder, _ ->
        val bytes = ByteArray(65_536) { (it % 251).toByte() }; val expected = bytes.copyOf()
        val handle = begin(owner, lease(owner, folder), bytes)
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
        val gate = Gate().also { folder.writeGate = it }
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, bytes))
        responsive(gate) { assertEquals(65_536, owner.retirement().queuedActiveBytes); bytes.fill(0) }
        assertEquals(65_536L, (completion(owner).outcome as RelayReceiveOwner.Outcome.Written).actualWritten)
        assertEquals(0, owner.retirement().queuedActiveBytes)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerFinish(handle))
        assertSame(RelayReceiveOwner.Outcome.Prepared, completion(owner).outcome)
        val result = published(owner, handle)
        assertTrue(result.current)
        assertArrayEquals(expected, checkNotNull(owner.takePublished(handle, result.publication)).readBytes())
        assertNull(owner.takePublished(handle, result.publication))
        assertEquals(1, folder.threads.size)
    }

    @Test(timeout = 15_000) fun heldHashCannotRenewTheOriginalTransferDeadline() = owned { owner, folder, clock ->
        val bytes = byteArrayOf(7); val handle = begin(owner, lease(owner, folder), bytes)
        completion(owner); owner.offerWrite(handle, 0, bytes); completion(owner)
        val gate = Gate().also { folder.hashGate = it }
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerFinish(handle))
        responsive(gate) { clock.set(300_000); owner.expire(); assertFalse(owner.isCurrent(handle)) }
        assertSame(RelayReceiveOwner.Outcome.Skipped, completion(owner).outcome)
        assertTrue(checkNotNull(owner.terminal(handle)).cleanupKnown)
        assertEquals(0, folder.publications.get()); assertTrue(folder.directory.list()!!.isEmpty())
    }

    @Test(timeout = 15_000) fun alreadyIssuedPublishMayFinishLateWithoutCurrentReceiptOrDeletion() = owned { owner, folder, _ ->
        val bytes = byteArrayOf(7); val target = lease(owner, folder); val handle = begin(owner, target, bytes)
        prepared(owner, handle, bytes)
        val exact = candidate(owner, handle); val grant = checkNotNull(owner.authorize(handle, exact))
        val gate = Gate().also { folder.publishGate = it }
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(handle, grant))
        responsive(gate) { owner.revokeTarget(target); assertFalse(owner.isCurrent(handle)) }
        val result = completion(owner).outcome as RelayReceiveOwner.Outcome.Published
        assertFalse("late old-owner publication never reports current authority", result.current)
        assertNull(owner.takePublished(handle, result.publication))
        assertArrayEquals(bytes, File(folder.directory, "received.bin").readBytes())
        assertEquals(0, folder.deletes.get())
        assertTrue(checkNotNull(owner.terminal(handle)).cleanupKnown)
    }

    @Test(timeout = 15_000) fun heldCleanupNeverHoldsAuthorityAndNeedsNoCommandCredit() = owned { owner, folder, _ ->
        val handle = begin(owner, lease(owner, folder), byteArrayOf(7)); completion(owner)
        val gate = Gate().also { folder.cleanupGate = it }
        owner.cancel(handle)
        responsive(gate) { assertFalse(owner.retirement().cleanupKnown); owner.cancel(handle) }
        await("actual exact-partial cleanup completed") { owner.terminal(handle)?.cleanupKnown == true }
        assertEquals(1, folder.closes.get()); assertEquals(1, folder.deletes.get())
    }

    @Test(timeout = 15_000) fun eightCompletedUnconsumedCreditsRemainChargedUntilPoll() = owned { owner, folder, _ ->
        val gate = Gate().also { folder.createGate = it }
        val handle = begin(owner, lease(owner, folder), byteArrayOf())
        gate.await()
        repeat(7) { assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, byteArrayOf())) }
        assertSame(RelayReceiveOwner.Offer.BUSY, owner.offerFinish(handle))
        gate.close()
        await("all eight actual commands completed without actor consumption") { owner.retirement().unconsumedCompletions == 8 }
        assertEquals("completed but unconsumed commands still hold all credits", 8, owner.retirement().credits)
        assertEquals(0, owner.retirement().queuedCommands); assertEquals(7, folder.writes.get())
        repeat(8) { completion(owner); assertEquals(7 - it, owner.retirement().credits) }
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerFinish(handle))
        assertSame(RelayReceiveOwner.Outcome.Prepared, completion(owner).outcome)
    }

    @Test(timeout = 15_000) fun queuedAndActiveWriteBytesShareOne65536Reservation() = owned(RelayReceiveOwner.Role.HOST) { owner, folder, _ ->
        val target = lease(owner, folder); val bytes = ByteArray(65_536)
        val first = begin(owner, target, bytes, "first.bin"); completion(owner)
        val second = begin(owner, target, bytes, "second.bin"); completion(owner)
        val gate = Gate().also { folder.writeGate = it }
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(first, 0, bytes, 60_000)); gate.await()
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(second, 0, bytes, 5_536))
        assertEquals(65_536, owner.retirement().queuedActiveBytes)
        assertSame("no queued payload copy beyond reservation", RelayReceiveOwner.Offer.BUSY, owner.offerWrite(second, 5_536, byteArrayOf(7)))
        assertEquals(65_536, owner.retirement().queuedActiveBytes)
        gate.close(); completion(owner); completion(owner)
        assertEquals(2, folder.writes.get()); assertEquals(0, owner.retirement().queuedActiveBytes)
    }

    @Test(timeout = 15_000) fun invalidArrayRangeIsRefusedBeforeCopyOrStreamAdmission() = owned { owner, folder, _ ->
        val handle = begin(owner, lease(owner, folder), byteArrayOf(7)); completion(owner)
        var thrown: Exception? = null
        var result: RelayReceiveOwner.Offer? = null
        try { result = owner.offerWrite(handle, 0, byteArrayOf(7), Int.MAX_VALUE) } catch (failure: Exception) { thrown = failure }
        assertNull("hostile range never reaches payload copy", thrown)
        assertSame(RelayReceiveOwner.Offer.REFUSED, result)
        assertEquals(0, owner.retirement().credits); assertEquals(0, owner.retirement().queuedActiveBytes)
        assertEquals(0, folder.writes.get())
    }

    @Test(timeout = 15_000) fun zeroAnd65536UseActualBeginWriteHashCandidateAndPublication() {
        for (size in listOf(0, 65_536)) owned { owner, folder, _ ->
            val bytes = ByteArray(size) { (it % 251).toByte() }
            val handle = begin(owner, lease(owner, folder), bytes)
            prepared(owner, handle, bytes)
            assertEquals(0, folder.publications.get())
            val result = published(owner, handle)
            assertTrue(result.current)
            assertArrayEquals(bytes, checkNotNull(owner.takePublished(handle, result.publication)).readBytes())
            assertEquals(1, folder.listings.get()); assertEquals(1, folder.publications.get())
            assertTrue(owner.release(handle)); assertEquals(0, owner.retirement().handles)
        }
    }

    @Test(timeout = 15_000) fun foreignHandlesCandidatesAndGrantsCannotIssueStorage() = owned { owner, folder, _ ->
        val bytes = byteArrayOf(7); val handle = begin(owner, lease(owner, folder), bytes)
        prepared(owner, handle, bytes)
        val exact = candidate(owner, handle)
        assertNull(owner.authorize(handle, RelayReceiveOwner.Candidate(exact.name)))
        assertSame(RelayReceiveOwner.Offer.REFUSED, owner.offerPublish(handle, RelayReceiveOwner.Grant()))
        val forged = RelayReceiveOwner.Handle(handle.key)
        assertSame(RelayReceiveOwner.Offer.REFUSED, owner.offerWrite(forged, 0, bytes))
        assertNull(owner.authorize(forged, exact)); assertFalse(owner.release(forged))
        val other = RelayReceiveOwner(RelayReceiveOwner.Role.CALLER, { 0L })
        try {
            assertSame(RelayReceiveOwner.Offer.REFUSED, other.offerWrite(handle, 0, bytes))
            assertNull(other.authorize(handle, exact))
        } finally { other.detachActor(); assertTrue(other.awaitRetirement(2000).workerThreadEnded) }
        val grant = checkNotNull(owner.authorize(handle, exact))
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(handle, grant))
        assertSame("same grant can be submitted only once", RelayReceiveOwner.Offer.REFUSED, owner.offerPublish(handle, grant))
        assertTrue(completion(owner).outcome is RelayReceiveOwner.Outcome.Published)
        assertEquals(1, folder.publications.get())
    }

    @Test(timeout = 15_000) fun publishDeadlineIsSampledAtActualIssueAfterQueueWait() = owned(RelayReceiveOwner.Role.HOST) { owner, folder, clock ->
        val target = lease(owner, folder); val bytes = byteArrayOf(7)
        val first = begin(owner, target, bytes, "expiry.bin"); prepared(owner, first, bytes)
        val exact = candidate(owner, first); val grant = checkNotNull(owner.authorize(first, exact))
        val second = begin(owner, target, bytes, "held.bin"); completion(owner)
        val gate = Gate().also { folder.writeGate = it }
        owner.offerWrite(second, 0, bytes); gate.await()
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(first, grant))
        clock.set(300_000) // No expire tick: worker's issue sample must reject the previously accepted grant.
        gate.close()
        completion(owner); assertSame(RelayReceiveOwner.Outcome.Skipped, completion(owner).outcome)
        assertEquals("expired queued publication never reaches backend", 0, folder.publications.get())
        assertFalse(File(folder.directory, "expiry.bin").exists())
    }

    @Test(timeout = 15_000) fun collisionNeedsANewExactCandidateAndFreshGrantWithoutRelisting() = owned { owner, folder, _ ->
        val bytes = byteArrayOf(7); val handle = begin(owner, lease(owner, folder), bytes)
        prepared(owner, handle, bytes)
        val first = candidate(owner, handle); val grant = checkNotNull(owner.authorize(handle, first))
        folder.collideOnce = true
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(handle, grant))
        assertSame(RelayReceiveOwner.Outcome.Collision, completion(owner).outcome)
        assertNull(owner.authorize(handle, first)); assertSame(RelayReceiveOwner.Offer.REFUSED, owner.offerPublish(handle, grant))
        val second = candidate(owner, handle)
        assertNotSame(first, second); assertEquals("received (2).bin", second.name)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(handle, checkNotNull(owner.authorize(handle, second))))
        val result = completion(owner).outcome as RelayReceiveOwner.Outcome.Published
        assertArrayEquals(bytes, checkNotNull(owner.takePublished(handle, result.publication)).readBytes())
        assertEquals("raced sentinel", File(folder.directory, first.name).readText())
        assertEquals(1, folder.listings.get()); assertEquals(2, folder.publications.get())
    }

    @Test(timeout = 15_000) fun unknownPublicationRetainsCallerCapacityAfterActualDetachedExit() = owned { owner, folder, _ ->
        val target = lease(owner, folder); val bytes = byteArrayOf(7); val handle = begin(owner, target, bytes)
        prepared(owner, handle, bytes); folder.unknownAfterMove = true
        val exact = candidate(owner, handle)
        owner.offerPublish(handle, checkNotNull(owner.authorize(handle, exact)))
        assertTrue(completion(owner).outcome is RelayReceiveOwner.Outcome.Unknown)
        assertFalse(owner.release(handle))
        assertEquals("actual uncertain prepared resource remains strongly retained", 1, owner.retirement().retainedPrepared)
        assertSame(RelayReceiveOwner.BeginOffer.Busy, owner.offerBegin(target, Any(), Any(), Any(), "next", "next",
            RelayReceiveOwner.Direction.DOWNLOAD, 0, "next.bin", 0, sha(byteArrayOf())))
        owner.detachActor()
        val state = owner.awaitRetirement(2000)
        assertTrue(state.workerFinalized && state.workerThreadEnded)
        assertFalse("thread exit cannot erase uncertain publication", state.cleanupKnown)
        assertTrue(state.quarantined); assertEquals(1, state.handles)
        assertEquals(0, folder.deletes.get()); assertArrayEquals(bytes, File(folder.directory, "received.bin").readBytes())
    }

    @Test(timeout = 15_000) fun hostTenUnknownRecordsCannotBeEvictedForAnEleventh() = owned(RelayReceiveOwner.Role.HOST) { owner, folder, _ ->
        val target = lease(owner, folder); val bytes = byteArrayOf(7)
        repeat(10) {
            val handle = begin(owner, target, bytes, "unknown-" + it + ".bin")
            prepared(owner, handle, bytes); folder.unknownAfterMove = true
            val exact = candidate(owner, handle)
            owner.offerPublish(handle, checkNotNull(owner.authorize(handle, exact)))
            assertTrue(completion(owner).outcome is RelayReceiveOwner.Outcome.Unknown)
            assertFalse(owner.release(handle))
        }
        assertEquals(10, owner.retirement().handles)
        assertSame(RelayReceiveOwner.BeginOffer.Busy, owner.offerBegin(target, Any(), Any(), Any(), "eleven", "eleven",
            RelayReceiveOwner.Direction.UPLOAD, 0, "eleven.bin", 0, sha(byteArrayOf())))
        assertEquals(10, folder.creates.get()); assertEquals(0, folder.deletes.get())
    }

    @Test(timeout = 15_000) fun detachedOwnerDrainsFullQueueAndTerminalRecordsWithoutActorPolling() = owned { owner, folder, _ ->
        val gate = Gate().also { folder.createGate = it }
        val handle = begin(owner, lease(owner, folder), byteArrayOf()); gate.await()
        repeat(7) { assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, byteArrayOf())) }
        owner.detachActor()
        val held = owner.awaitRetirement(20)
        assertFalse(held.workerThreadEnded); assertFalse(held.workerFinalized); assertFalse(held.cleanupKnown)
        gate.close()
        val retired = owner.awaitRetirement(2000)
        assertTrue(retired.workerThreadEnded && retired.workerFinalized && retired.cleanupKnown)
        assertEquals(0, retired.credits); assertEquals(0, retired.handles); assertEquals(0, retired.queuedActiveBytes)
        assertNull(owner.poll()); assertEquals(0, folder.writes.get()); assertEquals(1, folder.closes.get())
    }

    @Test(timeout = 15_000) fun callerPreparationRunsOnceOnSameWorkerAndSharesDirectOfferAttempt() = owned { owner, folder, _ ->
        val calls = AtomicInteger(); val preparedInbox = FileInbox(folder)
        val preparingThread = AtomicReference<Thread?>()
        assertTrue(owner.prepareTargetOnce { calls.incrementAndGet(); preparingThread.set(Thread.currentThread()); preparedInbox })
        assertFalse(owner.offerTargetOnce(FileInbox(folder))); assertFalse(owner.prepareTargetOnce { error("second callback must not run") })
        val event = completion(owner).outcome as RelayReceiveOwner.Outcome.TargetPrepared
        val inbox = checkNotNull(owner.takeTarget(event.offer)); assertSame(preparedInbox, inbox)
        assertNull(owner.takeTarget(event.offer))
        val target = checkNotNull(owner.bindTarget(inbox, Any(), Any())); val handle = begin(owner, target, byteArrayOf())
        prepared(owner, handle, byteArrayOf()); published(owner, handle)
        assertEquals(1, calls.get()); assertEquals(1, folder.threads.size)
        assertSame("preparation and actual storage use the same retained thread", preparingThread.get(), folder.threads.single())
    }

    @Test(timeout = 15_000) fun heldPreparationRetainsOwnerUntilReturnThenDiscardsWithoutDeadActorPoll() = owned { owner, folder, _ ->
        val gate = Gate()
        try {
            assertTrue(owner.prepareTargetOnce { gate.hold(); FileInbox(folder) })
            responsive(gate) {
                assertNull("unresolved preparation cannot install a caller target", owner.bindTarget(FileInbox(folder), Any(), Any()))
                owner.detachActor()
                val held = owner.awaitRetirement(20)
                assertFalse(held.workerFinalized); assertFalse(held.workerThreadEnded); assertFalse(held.cleanupKnown)
            }
            val retired = owner.awaitRetirement(2000)
            assertTrue(retired.cleanupKnown && retired.workerThreadEnded && retired.workerFinalized)
            assertEquals(0, retired.credits); assertNull(owner.poll())
        } finally { gate.close() }
    }

    @Test(timeout = 15_000) fun preparationExceptionQuarantinesButNullIsOnlyCertifiedUnavailable() {
        owned { owner, _, _ ->
            val cause = IOException("owned preparation cleanup uncertainty")
            assertTrue(owner.prepareTargetOnce { throw cause })
            val event = completion(owner).outcome as RelayReceiveOwner.Outcome.TargetUnknown
            assertSame(cause, event.cause)
            owner.detachActor(); val retired = owner.awaitRetirement(2000)
            assertTrue(retired.workerThreadEnded); assertTrue(retired.quarantined); assertFalse(retired.cleanupKnown)
            assertSame("preparation uncertainty retains its original cause after actor consumption", cause, retired.problem)
            assertEquals(1, retired.handles)
        }
        owned { owner, _, _ ->
            assertTrue(owner.prepareTargetOnce { null })
            assertSame(RelayReceiveOwner.Outcome.TargetUnavailable, completion(owner).outcome)
            assertFalse(owner.prepareTargetOnce { null })
            owner.detachActor(); val retired = owner.awaitRetirement(2000)
            assertTrue(retired.cleanupKnown && retired.workerThreadEnded)
        }
    }

    @Test(timeout = 15_000) fun callerTargetCannotBeReplacedAfterRevocationAndKnownCleanup() = owned { owner, folder, _ ->
        val target = lease(owner, folder); val handle = begin(owner, target, byteArrayOf())
        completion(owner); owner.revokeTarget(target)
        await("actual revoked target settles") { owner.terminal(handle)?.cleanupKnown == true && !owner.retirement().operationActive }
        assertTrue(owner.release(handle))
        assertNull("same caller never retargets after revocation", owner.bindTarget(FileInbox(folder), Any(), Any()))
        assertSame(RelayReceiveOwner.BeginOffer.Refused, owner.offerBegin(target, Any(), Any(), Any(), "old", "old",
            RelayReceiveOwner.Direction.UPLOAD, 0, "old.bin", 0, sha(byteArrayOf())))
    }

    @Test(timeout = 15_000) fun nullOrThrowingCreateKeepsActualAttemptUncertaintyAndOriginalCause() {
        for (throws in listOf(false, true)) owned { owner, folder, _ ->
            val cause = IOException("owned create failure")
            folder.nullCreate = !throws; if (throws) folder.createFailure = cause
            val handle = begin(owner, lease(owner, folder), byteArrayOf(7))
            val result = completion(owner).outcome as RelayReceiveOwner.Outcome.Unknown
            if (throws) assertSame(cause, result.cause) else assertNull(result.cause)
            assertFalse(owner.release(handle)); assertEquals(0, folder.deletes.get())
            assertEquals("actual failed begin attempt remains strongly retained", 1, owner.retirement().retainedBeginAttempts)
            owner.detachActor(); val retired = owner.awaitRetirement(2000)
            assertTrue(retired.workerThreadEnded); assertTrue(retired.quarantined); assertFalse(retired.cleanupKnown)
            assertEquals(1, retired.handles)
        }
    }
    @Test(timeout = 15_000) fun directTargetOfferConsumesTheAttemptWithoutStartingAWorker() = owned { owner, folder, _ ->
        val inbox = FileInbox(folder)
        assertTrue(owner.offerTargetOnce(inbox))
        assertFalse(owner.prepareTargetOnce { error("direct offer already consumed preparation attempt") })
        val event = completion(owner).outcome as RelayReceiveOwner.Outcome.TargetPrepared
        assertSame(inbox, owner.takeTarget(event.offer))
        assertFalse(owner.retirement().workerStarted)
        assertTrue(owner.retirement().workerThreadEnded)
        assertEquals(0, folder.creates.get()); assertTrue(folder.threads.isEmpty())
    }

    @Test(timeout = 15_000) fun preparationAndDirectOfferRaceForExactlyOneAttempt() = owned { owner, folder, _ ->
        val beginRace = CountDownLatch(1)
        val winners = AtomicInteger(); val callbacks = AtomicInteger()
        val failure = AtomicReference<Throwable?>()
        val direct = Thread({ try { beginRace.await(); if (owner.offerTargetOnce(FileInbox(folder))) winners.incrementAndGet() }
            catch (problem: Throwable) { failure.compareAndSet(null, problem) } }, "owned-direct-offer")
        val preparing = Thread({ try {
            beginRace.await()
            if (owner.prepareTargetOnce { callbacks.incrementAndGet(); FileInbox(folder) }) winners.incrementAndGet()
        } catch (problem: Throwable) { failure.compareAndSet(null, problem) } }, "owned-preparing-offer")
        var primary: Throwable? = null
        try {
            direct.start(); preparing.start(); beginRace.countDown()
            direct.join(2000); preparing.join(2000)
            assertFalse("direct offering thread retired", direct.isAlive)
            assertFalse("preparation offering thread retired", preparing.isAlive)
            failure.get()?.let { throw it }
            assertEquals("one shared offer attempt has exactly one winner", 1, winners.get())
            val event = completion(owner).outcome as RelayReceiveOwner.Outcome.TargetPrepared
            assertTrue(callbacks.get() in 0..1); assertTrue(owner.takeTarget(event.offer) != null)
            assertEquals(0, owner.retirement().credits); assertNull(owner.poll())
        } catch (problem: Throwable) { primary = problem; throw problem }
        finally {
            beginRace.countDown()
            try {
                direct.join(2000); preparing.join(2000)
                assertFalse("both owned offering threads retired", direct.isAlive || preparing.isAlive)
            } catch (cleanup: Throwable) {
                val first = primary
                if (first == null) throw cleanup else if (first !== cleanup) first.addSuppressed(cleanup)
            }
        }
    }

    @Test(timeout = 15_000) fun lateCancelledCompletionKeepsOldIdentityWhenIdentifiersAreReused() = owned(RelayReceiveOwner.Role.HOST) { owner, folder, _ ->
        val target = lease(owner, folder); val channel = Any(); val slot = Any(); val oldGeneration = Any(); val newerGeneration = Any()
        val gate = Gate().also { folder.createGate = it }
        val first = owner.offerBegin(target, channel, slot, oldGeneration, "same", "same", RelayReceiveOwner.Direction.UPLOAD,
            0, "old.bin", 0, sha(byteArrayOf())) as RelayReceiveOwner.BeginOffer.Accepted
        gate.await(); owner.cancel(first.handle); gate.close()
        val late = completion(owner)
        assertSame(first.handle, late.handle); assertSame(RelayReceiveOwner.Outcome.Skipped, late.outcome)
        await("old cancellation settled before releasing handle") { owner.terminal(first.handle)?.cleanupKnown == true && !owner.retirement().operationActive }
        assertTrue(owner.release(first.handle))
        val second = owner.offerBegin(target, channel, slot, newerGeneration, "same", "same", RelayReceiveOwner.Direction.UPLOAD,
            0, "new.bin", 0, sha(byteArrayOf())) as RelayReceiveOwner.BeginOffer.Accepted
        val current = completion(owner)
        assertSame(second.handle, current.handle); assertSame(RelayReceiveOwner.Outcome.Begun, current.outcome)
        assertNotSame(late.handle, current.handle)
        assertSame(oldGeneration, checkNotNull(late.handle).key.generation)
        assertSame(newerGeneration, checkNotNull(current.handle).key.generation)
        assertSame(channel, second.handle.key.channel); assertSame(slot, second.handle.key.slot)
        assertSame(RelayReceiveOwner.Offer.REFUSED, owner.offerWrite(first.handle, 0, byteArrayOf()))
    }


    private fun adapterFailure(owner: RelayReceiveOwner, folder: Folder, handle: RelayReceiveOwner.Handle,
        known: Boolean, partialRemains: Boolean) {
        val event = completion(owner)
        assertSame(handle, event.handle)
        assertTrue("actual operation failure maps to Refused, never success", event.outcome is RelayReceiveOwner.Outcome.Refused)
        assertEquals("worker preserves actual cleanup certainty", known, (event.outcome as RelayReceiveOwner.Outcome.Refused).cleanupKnown)
        val terminal = checkNotNull(owner.terminal(handle))
        assertEquals(if (known) RelayReceiveOwner.End.REFUSED else RelayReceiveOwner.End.UNKNOWN, terminal.end)
        assertEquals(known, terminal.cleanupKnown)
        assertEquals(1, folder.closes.get()); assertEquals(1, folder.deletes.get())
        assertEquals(if (partialRemains) 1 else 0, checkNotNull(folder.directory.list()).size)
        assertEquals(0, folder.publications.get()); assertEquals(0, folder.listings.get())
        if (known) {
            assertTrue(owner.release(handle)); assertEquals(0, owner.retirement().handles)
        } else {
            assertFalse(owner.release(handle))
            assertEquals("uncertain failure retains actual Incoming", 1, owner.retirement().retainedIncoming)
        }
        owner.detachActor()
        val retired = owner.awaitRetirement(2000)
        assertTrue(retired.workerFinalized && retired.workerThreadEnded)
        assertEquals("thread exit does not change cleanup certainty", known, retired.cleanupKnown)
        assertEquals(!known, retired.quarantined)
        assertEquals(if (known) 0 else 1, retired.handles)
        assertEquals(if (known) 0 else 1, retired.retainedIncoming)
    }

    @Test(timeout = 15_000) fun attachedCancellationKeepsEightCompletedCreditsUntilPoll() = owned { owner, folder, _ ->
        val gate = Gate().also { folder.createGate = it }
        val handle = begin(owner, lease(owner, folder), byteArrayOf()); gate.await()
        repeat(7) { assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, byteArrayOf())) }
        gate.close()
        await("eight actual completions exist before attached cancellation") { owner.retirement().unconsumedCompletions == 8 }
        assertTrue(owner.isCurrent(handle)); assertEquals(8, owner.retirement().credits)
        owner.cancel(handle)
        await("attached cancellation performs exact cleanup with no free credit") {
            owner.terminal(handle)?.cleanupKnown == true && !owner.retirement().operationActive
        }
        assertFalse(owner.isCurrent(handle))
        assertEquals("cancel adds no ninth completion", 8, owner.retirement().unconsumedCompletions)
        assertEquals("attached cancel cannot refund unconsumed credits", 8, owner.retirement().credits)
        assertEquals(1, folder.closes.get()); assertEquals(1, folder.deletes.get())
        assertTrue(checkNotNull(folder.directory.list()).isEmpty())
        assertFalse("terminal handle cannot release before its completions are consumed", owner.release(handle))
        repeat(8) { index ->
            val event = completion(owner); assertSame(handle, event.handle)
            if (index == 0) assertSame(RelayReceiveOwner.Outcome.Begun, event.outcome)
            else assertTrue(event.outcome is RelayReceiveOwner.Outcome.Written)
            assertEquals(7 - index, owner.retirement().credits)
        }
        assertNull(owner.poll()); assertEquals(7, folder.writes.get())
        assertTrue(owner.release(handle)); assertEquals(0, owner.retirement().handles)
    }

    @Test(timeout = 15_000) fun writeIOExceptionMapsKnownAndUncertainCleanupWithoutLosingIncoming() {
        for (failureKind in 0..2) owned { owner, folder, _ ->
            val bytes = byteArrayOf(7); val handle = begin(owner, lease(owner, folder), bytes)
            assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
            folder.writeFailure = IOException("owned actual output write failed")
            if (failureKind == 1) folder.deleteFailure = IOException("owned exact partial delete failed")
            folder.unknownPresence = failureKind == 2
            assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, bytes))
            adapterFailure(owner, folder, handle, failureKind == 0, failureKind == 1)
            assertEquals(1, folder.writes.get()); assertEquals(0, folder.reads.get())
        }
    }

    @Test(timeout = 15_000) fun finishWrongShaMapsKnownAndUncertainCleanupWithoutLosingIncoming() {
        for (failureKind in 0..2) owned { owner, folder, _ ->
            val bytes = byteArrayOf(7); val target = lease(owner, folder)
            val offered = owner.offerBegin(target, Any(), Any(), Any(), "wrong-sha", "wrong-sha",
                RelayReceiveOwner.Direction.UPLOAD, 0, "wrong-sha.bin", 1, ByteArray(32))
            assertTrue(offered is RelayReceiveOwner.BeginOffer.Accepted)
            val handle = (offered as RelayReceiveOwner.BeginOffer.Accepted).handle
            assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
            assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, bytes))
            assertEquals(1L, (completion(owner).outcome as RelayReceiveOwner.Outcome.Written).actualWritten)
            if (failureKind == 1) folder.deleteFailure = IOException("owned exact partial delete failed")
            folder.unknownPresence = failureKind == 2
            assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerFinish(handle))
            adapterFailure(owner, folder, handle, failureKind == 0, failureKind == 1)
            assertEquals(1, folder.writes.get()); assertTrue("actual whole-file hash was read", folder.reads.get() > 0)
        }
    }

    @Test(timeout = 15_000) fun queuedGrantRevocationBeforeIssueNeverCallsPublicationBackend() = owned(RelayReceiveOwner.Role.HOST) { owner, folder, clock ->
        val target = lease(owner, folder); val bytes = byteArrayOf(7)
        val first = begin(owner, target, bytes, "revoked.bin"); prepared(owner, first, bytes)
        val exact = candidate(owner, first); val grant = checkNotNull(owner.authorize(first, exact))
        val second = begin(owner, target, bytes, "held.bin"); completion(owner)
        val gate = Gate().also { folder.writeGate = it }
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(second, 0, bytes)); gate.await()
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(first, grant))
        responsive(gate) {
            owner.revokeTarget(target)
            assertEquals("revocation witness does not advance time", 0L, clock.get())
            assertFalse(owner.isCurrent(first)); assertFalse(owner.isCurrent(second))
            assertSame(RelayReceiveOwner.Offer.REFUSED, owner.offerPublish(first, grant))
        }
        val oldWrite = completion(owner)
        assertSame(second, oldWrite.handle); assertTrue(oldWrite.outcome is RelayReceiveOwner.Outcome.Written)
        val skipped = completion(owner)
        assertSame(first, skipped.handle); assertSame(RelayReceiveOwner.Outcome.Skipped, skipped.outcome)
        await("both revoked owned partials are actually settled") {
            owner.terminal(first)?.cleanupKnown == true && owner.terminal(second)?.cleanupKnown == true && !owner.retirement().operationActive
        }
        assertEquals("revoked queued grant must never call publication backend", 0, folder.publications.get())
        assertEquals(2, folder.closes.get()); assertEquals(2, folder.deletes.get())
        assertTrue(checkNotNull(folder.directory.list()).isEmpty()); assertEquals(0L, clock.get())
        assertTrue(owner.release(first)); assertTrue(owner.release(second)); assertNull(owner.poll())
    }

    @Test(timeout = 15_000) fun consumedTargetCannotBindDifferentInbox() = owned { owner, folder, _ ->
        val exact = FileInbox(folder)
        val other = FileInbox(folder)
        assertTrue(owner.offerTargetOnce(exact))
        val prepared = completion(owner).outcome as RelayReceiveOwner.Outcome.TargetPrepared
        assertSame(exact, owner.takeTarget(prepared.offer))
        assertNull("only the exact consumed offered inbox can be bound", owner.bindTarget(other, Any(), Any()))
        assertEquals(0, folder.creates.get())
        val target = checkNotNull(owner.bindTarget(exact, Any(), Any()))
        assertNull(owner.takeTarget(prepared.offer))
        val handle = begin(owner, target, byteArrayOf())
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
        owner.cancel(handle)
        await("exact claimed incoming is settled") { owner.terminal(handle)?.cleanupKnown == true }
        assertTrue(owner.release(handle))
    }
}
