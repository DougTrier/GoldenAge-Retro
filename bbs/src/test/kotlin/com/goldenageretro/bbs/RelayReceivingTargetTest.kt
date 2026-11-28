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
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Controlled core storage/authority, not Android/provider/actor qualification. */
class RelayReceivingTargetTest {
    @get:Rule val temp = TemporaryFolder()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private class Gate : Closeable {
        val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)
        fun hold() { entered.countDown(); check(released.await(3, TimeUnit.SECONDS)) { "owned target gate expired" } }
        fun await() { assertTrue("actual owned IO entered", entered.await(2, TimeUnit.SECONDS)) }
        override fun close() { released.countDown() }
    }
    private class Folder(directory: File) : InboxFolder, RelayPublicationFolder, Closeable {
        val real = DirectoryFolder(directory)
        var creates = 0
        var publications = 0
        var nullCreate = false
        var createGate: Gate? = null
        var writeGate: Gate? = null
        private val outputs = ArrayList<OutputStream>()
        private inner class Part(val actual: InboxFolder.Partial) : InboxFolder.Partial by actual {
            override fun output(): OutputStream {
                val stream = actual.output().also { outputs += it }
                return object : OutputStream() {
                    override fun write(value: Int) { stream.write(value) }
                    override fun write(data: ByteArray, offset: Int, length: Int) {
                        writeGate?.hold(); stream.write(data, offset, length)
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
        override fun createPartial(name: String): InboxFolder.Partial? {
            creates++; createGate?.hold()
            return if (nullCreate) null else real.createPartial(name)?.let { Part(it) }
        }
        override fun publish(partial: InboxFolder.Partial, name: String): Received? = error("no legacy publication")
        override fun publishRelay(partial: InboxFolder.Partial, name: String): RelayPublicationFolder.Result {
            publications++
            return real.publishRelay((partial as Part).actual, name)
        }
        override fun relayPartialPresence(partial: InboxFolder.Partial): RelayPublicationFolder.PartialPresence =
            real.relayPartialPresence((partial as Part).actual)
        fun release() { createGate?.close(); writeGate?.close() }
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
    private inner class Room : Closeable {
        val files = FileAreas()
        private val owners = ArrayList<RelayReceiveOwner>()
        private val folders = ArrayList<Folder>()
        fun owner(role: RelayReceiveOwner.Role = RelayReceiveOwner.Role.HOST) = RelayReceiveOwner(role) { 0 }.also { owners += it }
        fun folder() = Folder(temp.newFolder()).also { folders += it }
        fun host(owner: RelayReceiveOwner, files: FileAreas = this.files): BbsHost =
            BbsHost("Host", "Welcome", TrustStore { 0 }, BoardStore { 0 }, { 0 }, files, { 0 }).also {
                assertTrue("actual host owner attached once", it.attachRelayReceivingOwner(owner))
            }
        override fun close() {
            folders.forEach { it.release() }
            var failure: Throwable? = null
            fun attempt(action: () -> Unit) {
                try { action() } catch (problem: Throwable) {
                    val first = failure
                    if (first == null) failure = problem else if (first !== problem) first.addSuppressed(problem)
                }
            }
            owners.forEach { owner -> attempt {
                owner.detachActor()
                val retired = owner.awaitRetirement(2000)
                assertTrue("owned storage worker really exited", retired.workerThreadEnded)
                assertTrue("owned storage worker finalized", retired.workerFinalized)
            } }
            folders.forEach { folder -> attempt { folder.close() } }
            failure?.let { throw it }
        }
    }
    private fun owned(body: (Room) -> Unit) {
        val room = Room()
        var primary: Throwable? = null
        try { body(room) } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            try { room.close() } catch (cleanup: Throwable) {
                val first = primary
                if (first == null) throw cleanup else if (first !== cleanup) first.addSuppressed(cleanup)
            }
        }
    }
    private fun await(message: String, condition: () -> Boolean) {
        val until = System.nanoTime() + 2_000_000_000L
        while (!condition() && System.nanoTime() < until) Thread.sleep(2)
        assertTrue(message, condition())
    }
    private fun completion(owner: RelayReceiveOwner): RelayReceiveOwner.Completion {
        val found = AtomicReference<RelayReceiveOwner.Completion?>()
        await("actual storage completion") { if (found.get() == null) found.set(owner.poll()); found.get() != null }
        return checkNotNull(found.get())
    }
    private fun offer(owner: RelayReceiveOwner, files: FileAreas, area: FileAreas.Area, friend: String,
        target: FileAreas.RelayUploadTarget, lease: RelayReceiveOwner.TargetLease, bytes: ByteArray,
        folder: Folder, holdCreate: Boolean = false): RelayReceiveOwner.Handle {
        val result = owner.offerBegin(lease, Any(), Any(), Any(), "request", "transfer", RelayReceiveOwner.Direction.UPLOAD,
            0, "received.bin", bytes.size.toLong(), sha(bytes))
        assertTrue(result is RelayReceiveOwner.BeginOffer.Accepted)
        val handle = (result as RelayReceiveOwner.BeginOffer.Accepted).handle
        folder.createGate?.await()
        assertTrue("exact actor handle is registered", files.registerRelayReceiveHandle(area.id, friend, target, owner, handle))
        if (!holdCreate) folder.createGate?.close()
        return handle
    }
    private fun prepared(owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle, bytes: ByteArray): RelayReceiveOwner.Candidate {
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(handle, 0, bytes))
        assertTrue(completion(owner).outcome is RelayReceiveOwner.Outcome.Written)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerFinish(handle))
        assertSame(RelayReceiveOwner.Outcome.Prepared, completion(owner).outcome)
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerCandidate(handle))
        return checkNotNull((completion(owner).outcome as RelayReceiveOwner.Outcome.CandidateReady).candidate)
    }
    private fun target(host: BbsHost, folder: InboxFolder) = checkNotNull(host.prepareRelayReceivingTarget(folder, "fixed target"))
    private fun lease(room: Room, area: FileAreas.Area, friend: String, target: FileAreas.RelayUploadTarget,
        owner: RelayReceiveOwner) = checkNotNull(room.files.claimRelayUploadTarget(area.id, friend, target, owner))
    private fun argumentRefused(action: () -> Unit) {
        var refused = false
        try { action() } catch (_: IllegalArgumentException) { refused = true }
        assertTrue("invalid local argument is refused", refused)
    }

    @Test(timeout = 15_000) fun factoryIsPureAndUnsupportedBackendStaysUnclaimed() = owned { room ->
        val trap = object : InboxFolder {
            override fun names(): Set<String> = throw AssertionError("factory IO")
            override fun createPartial(name: String): InboxFolder.Partial? = throw AssertionError("factory IO")
            override fun publish(partial: InboxFolder.Partial, name: String): Received? = throw AssertionError("factory IO")
            override fun freeBytes(): Long = throw AssertionError("factory IO")
            override fun partials(): List<InboxFolder.Partial> = throw AssertionError("factory IO")
        }
        val standalone = BbsHost("Standalone", "Welcome", TrustStore { 0 }, BoardStore { 0 }, { 0 })
        assertNull("standalone host has no receiving owner", standalone.prepareRelayReceivingTarget(trap, "target"))
        assertFalse("attach must precede factory use", standalone.attachRelayReceivingOwner(room.owner()))
        assertNull(FileInbox.forRelayTarget(trap, "unsupported"))
        argumentRefused { FileInbox.forRelayTarget(trap, "") }
        argumentRefused { FileInbox.forRelayTarget(trap, "x".repeat(1025)) }
        argumentRefused { FileInbox.forRelayTarget(trap, "valid", -1) }
        val folder = room.folder()
        val inbox = checkNotNull(FileInbox.forRelayTarget(folder, "x".repeat(1024), 0) { throw AssertionError("factory clock") })
        assertEquals(0, folder.creates)
        val caller = room.owner(RelayReceiveOwner.Role.CALLER)
        assertNotNull(inbox.claimRelayReceivingOwner(caller))
        assertFalse(caller.retirement().workerStarted)
        assertEquals(0, folder.creates)
    }

    @Test(timeout = 15_000) fun callerClaimIsOneShotAndForeignClaimLeavesOriginalOwnerLive() = owned { room ->
        val folder = room.folder()
        val inbox = checkNotNull(FileInbox.forRelayTarget(folder, "caller"))
        val first = room.owner(RelayReceiveOwner.Role.CALLER)
        val other = room.owner(RelayReceiveOwner.Role.CALLER)
        val exact = checkNotNull(inbox.claimRelayReceivingOwner(first))
        assertNull(inbox.claimRelayReceivingOwner(first))
        assertNull(inbox.claimRelayReceivingOwner(other))
        val result = first.offerBegin(exact, Any(), Any(), Any(), "r", "t", RelayReceiveOwner.Direction.DOWNLOAD, 0, "safe.bin", 0, sha(byteArrayOf()))
        assertTrue("foreign claim never revokes the original", result is RelayReceiveOwner.BeginOffer.Accepted)
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(first).outcome)
        first.cancel((result as RelayReceiveOwner.BeginOffer.Accepted).handle)
        assertFalse(other.retirement().workerStarted)
    }

    @Test(timeout = 15_000) fun copiedHostTargetAndCrossRoleOrAreaClaimHaveNoAuthority() = owned { room ->
        val owner = room.owner(); val host = room.host(owner); val folder = room.folder()
        val a = room.files.createArea("A", false); val b = room.files.createArea("B", false)
        room.files.setUploads(a.id, true); room.files.setUploads(b.id, true)
        val exact = target(host, folder); val copy = exact.copy()
        val (sameFolder, samePermit) = exact
        assertSame(folder, sameFolder); assertSame(exact.permit, samePermit); assertEquals(exact, copy)
        assertNull(room.files.claimRelayUploadTarget(a.id, "friend", copy, owner))
        val bound = lease(room, a, "friend", exact, owner)
        assertNull(room.files.claimRelayUploadTarget(b.id, "friend", exact, owner))
        assertNull(room.files.claimRelayUploadTarget(a.id, "friend", exact, room.owner()))
        assertSame(bound, lease(room, a, "friend", exact, owner))
        val foreignRegistry = FileAreas()
        assertFalse("one owner cannot claim two host registries", foreignRegistry.attachRelayReceivingOwner(owner))
        assertSame("foreign claim leaves original binding intact", bound, lease(room, a, "friend", exact, owner))
        assertTrue("failed foreign claim does not poison the other registry", foreignRegistry.attachRelayReceivingOwner(room.owner()))
        val callerInbox = checkNotNull(FileInbox.forRelayTarget(folder, "caller"))
        assertNull(callerInbox.claimRelayReceivingOwner(owner))
        assertNotNull(callerInbox.claimRelayReceivingOwner(room.owner(RelayReceiveOwner.Role.CALLER)))
        var calls = 0
        val legacy = FileAreas.RelayUploadTarget(folder) { calls++; "legacy" }
        legacy.revokeRelayTarget()
        assertEquals("legacy", legacy.permit())
        assertNull(room.files.claimRelayUploadTarget(b.id, "friend", legacy, owner))
        assertEquals("async never invokes an arbitrary legacy permit", 1, calls)
    }

    @Test(timeout = 15_000) fun revokedClaimCannotReachBeginAndDoesNotCallLegacyPermit() = owned { room ->
        val owner = room.owner(); val host = room.host(owner); val folder = room.folder()
        val area = room.files.createArea("A", false); room.files.setUploads(area.id, true)
        val exact = target(host, folder); val bound = lease(room, area, "friend", exact, owner)
        exact.revokeRelayTarget()
        assertNull(room.files.claimRelayUploadTarget(area.id, "friend", exact, owner))
        assertSame(RelayReceiveOwner.BeginOffer.Refused, owner.offerBegin(bound, Any(), Any(), Any(), "r", "t",
            RelayReceiveOwner.Direction.UPLOAD, 0, "safe.bin", 0, sha(byteArrayOf())))
        assertEquals(0, folder.creates)
        val unclaimed = checkNotNull(FileInbox.forRelayTarget(folder, "inert"))
        unclaimed.revokeRelayTarget()
        assertNull(unclaimed.claimRelayReceivingOwner(room.owner(RelayReceiveOwner.Role.CALLER)))
    }

    @Test(timeout = 15_000) fun uploadsDisableRemoveAndNoopMutationsRevokeOnlyEffectiveArea() = owned { room ->
        val owner = room.owner(); val host = room.host(owner); val folder = room.folder()
        for (remove in listOf(false, true)) {
            val area = room.files.createArea("Area", false); room.files.setUploads(area.id, true)
            val exact = target(host, folder); val bound = lease(room, area, "friend", exact, owner)
            val handle = offer(owner, room.files, area, "friend", exact, bound, byteArrayOf(), folder)
            assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
            room.files.setUploads(area.id, true); room.files.setUploads("unknown", false); room.files.removeArea("unknown")
            assertTrue("no-op and unknown mutations preserve live transfer", owner.isCurrent(handle))
            if (remove) room.files.removeArea(area.id) else room.files.setUploads(area.id, false)
            assertFalse("effective area withdrawal revokes before return", owner.isCurrent(handle))
            await("withdrawn partial settled") { owner.terminal(handle)?.cleanupKnown == true }
            assertTrue(room.files.releaseRelayReceiveHandle(owner, handle))
            if (!remove) {
                room.files.setUploads(area.id, true)
                assertNull("reenable cannot revive old binding", room.files.claimRelayUploadTarget(area.id, "friend", exact, owner))
            }
        }
    }

    @Test(timeout = 15_000) fun privateUnassignCancelsOnlyMatchingFriendAndPublicUnassignPreservesLease() = owned { room ->
        val owner = room.owner(); val host = room.host(owner); val folder = room.folder()
        for (privateArea in listOf(false, true)) {
            val area = room.files.createArea("Area", privateArea); room.files.setUploads(area.id, true)
            room.files.assign(area.id, "a"); room.files.assign(area.id, "b")
            val exact = target(host, folder); val bound = lease(room, area, "a", exact, owner)
            val a = offer(owner, room.files, area, "a", exact, bound, byteArrayOf(), folder)
            assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
            val b = offer(owner, room.files, area, "b", exact, bound, byteArrayOf(), folder)
            assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
            room.files.unassign(area.id, "missing"); assertTrue(owner.isCurrent(a))
            room.files.unassign(area.id, "a")
            assertEquals("only private membership withdrawal cancels a", !privateArea, owner.isCurrent(a))
            assertTrue("other friend's same-area transfer survives", owner.isCurrent(b))
            owner.cancel(a); owner.cancel(b)
            await("both owned partials settled") { owner.terminal(a)?.cleanupKnown == true && owner.terminal(b)?.cleanupKnown == true }
            assertTrue(room.files.releaseRelayReceiveHandle(owner, a)); assertTrue(room.files.releaseRelayReceiveHandle(owner, b))
        }
    }

    @Test(timeout = 15_000) fun resolverIdentityChangeRevokesBeforeEffectiveSwapWithoutInvokingResolver() = owned { room ->
        val owner = room.owner(); val host = room.host(owner); val folder = room.folder()
        val area = room.files.createArea("A", false); room.files.setUploads(area.id, true)
        val exact = target(host, folder); var calls = 0
        val resolver: (FileAreas.Area) -> FileAreas.RelayUploadTarget? = { calls++; exact }
        room.files.relayUploadTarget = resolver
        val bound = lease(room, area, "friend", exact, owner)
        val handle = offer(owner, room.files, area, "friend", exact, bound, byteArrayOf(), folder)
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
        room.files.relayUploadTarget = resolver
        assertTrue(owner.isCurrent(handle))
        room.files.relayUploadTarget = { calls++; exact }
        assertFalse("different resolver revokes old authority before return", owner.isCurrent(handle))
        assertEquals("mutation never calls resolver", 0, calls)
    }

    @Test(timeout = 15_000) fun renamedAreaRevokesOnlyActualChangedPreparedGeneration() = owned { room ->
        val owner = room.owner(); val host = room.host(owner); val folder = room.folder()
        val area = room.files.createArea("A", false); room.files.setUploads(area.id, true)
        val exact = target(host, folder); val bound = lease(room, area, "friend", exact, owner)
        val handle = offer(owner, room.files, area, "friend", exact, bound, byteArrayOf(), folder)
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
        room.files.renameArea(area.id, "A"); room.files.renameArea(area.id, ""); room.files.renameArea("unknown", "B")
        assertTrue(owner.isCurrent(handle))
        room.files.renameArea(area.id, "B")
        assertFalse("effective area rename revokes old prepared generation", owner.isCurrent(handle))
    }

    @Test(timeout = 15_000) fun registryRetainsThirtyTwoCurrentTargetsAndTenUnknownRecordsWithoutEviction() = owned { room ->
        val owner = room.owner(); val host = room.host(owner); val folder = room.folder()
        val areas = List(32) { room.files.createArea("Area $it", false).also { area -> room.files.setUploads(area.id, true) } }
        val targets = areas.map { target(host, folder) }
        val leases = areas.indices.map { lease(room, areas[it], "friend", targets[it], owner) }
        folder.nullCreate = true
        repeat(10) { index ->
            val gate = Gate(); folder.createGate = gate
            val handle = offer(owner, room.files, areas[index], "friend", targets[index], leases[index], byteArrayOf(), folder)
            assertTrue(completion(owner).outcome is RelayReceiveOwner.Outcome.Unknown)
            assertFalse(checkNotNull(owner.terminal(handle)).cleanupKnown)
            room.files.setUploads(areas[index].id, false); room.files.setUploads(areas[index].id, true)
            assertNotNull(lease(room, areas[index], "friend", target(host, folder), owner))
        }
        assertEquals(32, room.files.all().size)
        assertEquals("ten Unknown records remain strongly owned", 10, owner.retirement().handles)
        assertSame("an eleventh record cannot evict Unknown", RelayReceiveOwner.BeginOffer.Busy,
            owner.offerBegin(leases.last(), Any(), Any(), Any(), "next", "next", RelayReceiveOwner.Direction.UPLOAD,
                0, "next.bin", 0, sha(byteArrayOf())))
        assertEquals("no extra create on Busy", 10, folder.creates)
    }

    @Test(timeout = 15_000) fun newHostOwnerCannotReplaceHeldOrQuarantinedOwnerButCanFollowKnownRetirement() = owned { room ->
        val first = room.owner(); val host = room.host(first); val folder = room.folder()
        val area = room.files.createArea("A", false); room.files.setUploads(area.id, true)
        val exact = target(host, folder); val bound = lease(room, area, "friend", exact, first)
        val gate = Gate(); folder.createGate = gate
        offer(first, room.files, area, "friend", exact, bound, byteArrayOf(), folder, holdCreate = true)
        room.files.detachRelayReceivingOwner(first)
        val next = room.owner()
        assertFalse("held owner blocks replacement", room.files.attachRelayReceivingOwner(next))
        gate.close()
        val retired = first.awaitRetirement(2000)
        assertTrue(retired.workerThreadEnded && retired.workerFinalized && retired.cleanupKnown)
        assertTrue("known actual retirement permits new owner", room.files.attachRelayReceivingOwner(next))
        assertNull("old host cannot prepare for replacement owner", host.prepareRelayReceivingTarget(folder, "stale"))
        val nextHost = BbsHost("New", "Welcome", TrustStore { 0 }, BoardStore { 0 }, { 0 }, room.files, { 0 })
        assertFalse("one actual FileAreas owner cannot attach twice", nextHost.attachRelayReceivingOwner(next))
        room.files.detachRelayReceivingOwner(next)
        assertTrue(next.awaitRetirement(2000).cleanupKnown)
        val unknown = room.owner(); val thirdHost = room.host(unknown)
        folder.nullCreate = true; folder.createGate = Gate()
        val thirdTarget = target(thirdHost, folder); val thirdLease = lease(room, area, "friend", thirdTarget, unknown)
        offer(unknown, room.files, area, "friend", thirdTarget, thirdLease, byteArrayOf(), folder)
        assertTrue(completion(unknown).outcome is RelayReceiveOwner.Outcome.Unknown)
        room.files.detachRelayReceivingOwner(unknown)
        val uncertain = unknown.awaitRetirement(2000)
        assertTrue(uncertain.workerThreadEnded); assertFalse(uncertain.cleanupKnown); assertTrue(uncertain.quarantined)
        assertFalse("thread-ended Unknown cannot be replaced", room.files.attachRelayReceivingOwner(room.owner()))
    }

    @Test(timeout = 15_000) fun registryRevocationBeforeQueuedIssueKeepsPublicationBackendAtZero() = owned { room ->
        val owner = room.owner(); val host = room.host(owner); val folder = room.folder()
        val area = room.files.createArea("A", false); room.files.setUploads(area.id, true)
        val exact = target(host, folder); val bound = lease(room, area, "a", exact, owner)
        val bytes = byteArrayOf(7)
        val first = offer(owner, room.files, area, "a", exact, bound, bytes, folder)
        val candidate = prepared(owner, first, bytes)
        val second = offer(owner, room.files, area, "b", exact, bound, bytes, folder)
        assertSame(RelayReceiveOwner.Outcome.Begun, completion(owner).outcome)
        val gate = Gate(); folder.writeGate = gate
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerWrite(second, 0, bytes)); gate.await()
        val grant = checkNotNull(room.files.authorizeRelayPublication(area.id, "a", exact, owner, first, candidate))
        assertSame(RelayReceiveOwner.Offer.ACCEPTED, owner.offerPublish(first, grant))
        room.files.setUploads(area.id, false)
        assertFalse(owner.isCurrent(first)); assertFalse(owner.isCurrent(second))
        gate.close()
        completion(owner); completion(owner)
        await("both canceled records settled") { owner.terminal(first)?.cleanupKnown == true && owner.terminal(second)?.cleanupKnown == true }
        assertEquals("revoke-before-issue never invokes publication", 0, folder.publications)
    }

    @Test(timeout = 15_000) fun revokeDuringPureClaimNeverPublishesAStaleLeaseOrClosesForeignBinding() = owned { room ->
        val owner = room.owner(RelayReceiveOwner.Role.CALLER); val folder = room.folder()
        val inbox = checkNotNull(FileInbox.forRelayTarget(folder, "race"))
        val start = CountDownLatch(1)
        val claimed = AtomicReference<RelayReceiveOwner.TargetLease?>()
        val failure = AtomicReference<Throwable?>()
        fun action(body: () -> Unit) = Thread({
            try { check(start.await(2, TimeUnit.SECONDS)); body() } catch (problem: Throwable) { failure.compareAndSet(null, problem) }
        }, "owned-target-claim-race")
        var primary: Throwable? = null
        val claimant = action { claimed.set(inbox.claimRelayReceivingOwner(owner)) }
        val revoker = action { inbox.revokeRelayTarget() }
        try {
            claimant.start(); revoker.start(); start.countDown()
            claimant.join(2000); revoker.join(2000)
            assertFalse(claimant.isAlive); assertFalse(revoker.isAlive)
            failure.get()?.let { throw it }
            claimed.get()?.let { exact ->
                assertSame("revoke return fences any winning claim", RelayReceiveOwner.BeginOffer.Refused,
                    owner.offerBegin(exact, Any(), Any(), Any(), "r", "t", RelayReceiveOwner.Direction.DOWNLOAD,
                        0, "safe.bin", 0, sha(byteArrayOf())))
            }
            assertNull(inbox.claimRelayReceivingOwner(room.owner(RelayReceiveOwner.Role.CALLER)))
            assertEquals(0, folder.creates)
        } catch (problem: Throwable) { primary = problem; throw problem }
        finally {
            start.countDown()
            try {
                claimant.join(2000); revoker.join(2000)
                assertFalse("owned claimant retired", claimant.isAlive); assertFalse("owned revoker retired", revoker.isAlive)
            } catch (cleanup: Throwable) {
                val first = primary
                if (first == null) throw cleanup else if (first !== cleanup) first.addSuppressed(cleanup)
            }
        }
    }
}
