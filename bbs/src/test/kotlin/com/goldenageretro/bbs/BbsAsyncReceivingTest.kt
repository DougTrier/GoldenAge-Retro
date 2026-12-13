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

import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.net.DirectConnection
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real actors/approval/selected route with owned Directory IO. No state setters or fake READY/completions. */
class BbsAsyncReceivingTest {
    @get:Rule val temp = TemporaryFolder()
    private val bytes = ByteArray(1024) { ((it * 13 + 7) % 251).toByte() }
    private enum class Point { NONE, BEGIN, WRITE, HASH, PUBLISH, CLEANUP }
    private class Gate : Closeable {
        val entered = CountDownLatch(1)
        val returned = CountDownLatch(1)
        private val released = CountDownLatch(1)
        fun hold() {
            entered.countDown()
            try { check(released.await(25,TimeUnit.SECONDS)) { "owned receiving gate expired" } }
            finally { returned.countDown() }
        }
        fun await() = assertTrue("actual owned receiving operation entered",entered.await(5,TimeUnit.SECONDS))
        override fun close() = released.countDown()
    }
    private class Folder(val directory: File, val point: Point, private val holdCreated: Boolean = false) : InboxFolder, RelayPublicationFolder, Closeable {
        private val actual = DirectoryFolder(directory)
        val gate = Gate()
        val createdGate = Gate()
        val ioThread = AtomicReference<Thread?>()
        val creates = AtomicInteger()
        val published = AtomicInteger()
        private val outputs = ArrayList<OutputStream>()
        private fun at(here: Point) { ioThread.set(Thread.currentThread()); if (point == here) gate.hold() }
        private inner class Part(val raw: InboxFolder.Partial) : InboxFolder.Partial by raw {
            override fun output(): OutputStream {
                val output = raw.output().also { outputs += it }
                return object : OutputStream() {
                    override fun write(value: Int) { at(Point.WRITE); output.write(value) }
                    override fun write(data: ByteArray, offset: Int, length: Int) { at(Point.WRITE); output.write(data,offset,length) }
                    override fun flush() = output.flush()
                    override fun close() = output.close()
                }
            }
            override fun input() = object : FilterInputStream(raw.input()) {
                override fun read(data: ByteArray): Int = read(data,0,data.size)
                override fun read(data: ByteArray,offset: Int,length: Int): Int {
                    at(Point.HASH); return super.read(data,offset,length)
                }
            }
            override fun delete() { at(Point.CLEANUP); raw.delete() }
        }
        override fun createPartial(name: String): InboxFolder.Partial? {
            at(Point.BEGIN)
            return actual.createPartial(name)?.let { partial ->
                creates.incrementAndGet()
                if (holdCreated) createdGate.hold()
                Part(partial)
            }
        }
        override fun names(): Set<String> = actual.names()
        override fun relayNames(): Set<String>? = actual.relayNames()
        override fun freeBytes(): Long = actual.freeBytes()
        override fun partials(): List<InboxFolder.Partial> = actual.partials()
        override fun publish(partial: InboxFolder.Partial,name: String): Received? = error("async actor must use typed publication")
        override fun publishRelay(partial: InboxFolder.Partial,name: String): RelayPublicationFolder.Result {
            at(Point.PUBLISH); published.incrementAndGet(); return actual.publishRelay((partial as Part).raw,name)
        }
        override fun relayPartialPresence(partial: InboxFolder.Partial): RelayPublicationFolder.PartialPresence =
            actual.relayPartialPresence((partial as Part).raw)
        override fun close() {
            var first: Throwable? = null
            for (output in outputs) try { output.close() } catch (failure: Throwable) {
                val before = first; if (before == null) first = failure else if (before !== failure) before.addSuppressed(failure)
            }
            first?.let { throw it }
        }
    }
    private val setupOffset = AtomicLong()

    private fun fixture(body: (SelectedActorsFixture,MutableList<Folder>) -> Unit) {
        val f = SelectedActorsFixture(temp.newFolder(), monotonic = {
            System.nanoTime() / 1_000_000 + setupOffset.get()
        })
        val folders = ArrayList<Folder>()
        var primary: Throwable? = null
        try { body(f,folders) } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            folders.forEach { it.createdGate.close(); it.gate.close() }
            var cleanup: Throwable? = null
            fun retire(action: () -> Unit) { try { action() } catch (failure: Throwable) {
                val before = cleanup; if (before == null) cleanup = failure else if (before !== failure) before.addSuppressed(failure)
            } }
            retire { f.close() }
            val ended = f.engine.receivingRetirement.workerThreadEnded && f.calls.all { it.receivingRetirement.workerThreadEnded }
            if (ended) folders.forEach { folder -> retire { folder.close() } }
            else retire { throw AssertionError("actual receiving workers must exit before retained delegate retirement") }
            cleanup?.let { val before = primary; if (before == null) throw it else if (before !== it) before.addSuppressed(it) }
        }
    }
    private fun folder(folders: MutableList<Folder>,directory: File,point: Point,holdCreated: Boolean = false): Folder =
        Folder(directory,point,holdCreated).also { folders += it }

    /**
     * This fixture supplies no direct addresses. Advance only the initial idle UDP wait, after both actual
     * actors exchanged credentials and negotiated the selected route. The receive, inspection, replacement
     * meeting and cleanup run on elapsed time. All assertion deadlines use the unmodified system clock.
     */
    private fun SelectedActorsFixture.prepareReceiving(owner: BbsDialer = call, who: SoftwareIdentity = friend) {
        approve(owner, who)
        fun negotiated(meeting: Rendezvous?): Boolean {
            if (meeting == null || meeting.state != Rendezvous.State.PUNCHING) return false
            val capability = selectedField(meeting, "capability") as? RelayFileCapability
            return capability?.state == RelayFileCapability.State.READY
        }
        selectedAwait(5_000, "both actors complete a real capability exchange before direct fallback") {
            negotiated(rendezvous(owner)) && negotiated(hostRendezvous())
        }
        check(setupOffset.compareAndSet(0L, DirectConnection.PUNCH_LIMIT_MS))
        connected(owner)
        metadata(owner)
    }

    /** Positive independent ordinary callback, while actual IO remains held; release/join covers every error. */
    private fun held(gate: Gate,ordinary: () -> Unit,during: () -> Unit = {}) {
        gate.await()
        val ready = CountDownLatch(1)
        val begin = CountDownLatch(1)
        val done = CountDownLatch(1)
        val failed = AtomicReference<Throwable?>()
        val observer = Thread({
            try {
                ready.countDown()
                begin.await()
                ordinary()
            } catch (failure: Throwable) {
                failed.set(failure)
            } finally {
                done.countDown()
            }
        }, "bbs-owned-receiving-observer")
        var primary: Throwable? = null
        try {
            observer.start()
            // The latency budget starts at dispatch, once the observer exists and the IO is still held.
            assertTrue("observation caller started", ready.await(5, TimeUnit.SECONDS))
            assertEquals("receiving operation held at dispatch", 1L, gate.returned.count)
            begin.countDown()
            assertTrue("ordinary actor callback completes while receiving IO stays held",done.await(750,TimeUnit.MILLISECONDS))
            failed.get()?.let { throw it }
            assertEquals("actual receiving operation is still held",1L,gate.returned.count)
            during()
            assertEquals("ordinary work preceded release of actual receiving IO",1L,gate.returned.count)
        } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            begin.countDown()
            gate.close()
            try {
                observer.join(3000); assertFalse("owned observation caller retired",observer.isAlive)
            } catch (failure: Throwable) { val before = primary; if (before == null) throw failure else if (before !== failure) before.addSuppressed(failure) }
        }
    }
    private fun inspectCaller(f: SelectedActorsFixture,call: BbsDialer) {
        assertTrue("real caller source-free actor admission remains responsive",
            call.checkPickedUpload(f.area.id,"inspection.bin",0) is BbsDialer.PickedUploadCheck.Selected)
    }
    private fun smallEntry(f: SelectedActorsFixture,name: String): FileAreas.Entry {
        val source = File(f.root,"source-$name").also { it.writeBytes(bytes) }
        return f.engine.sysop { _,host -> host.share(f.area.id,name,f.source(source,f.hostReads,f.firstHostRead),selectedSha(bytes),"owned:small") }
    }
    private fun upload(f: SelectedActorsFixture,name: String) {
        val source = File(f.root,"source-$name").also { it.writeBytes(bytes) }
        f.call.upload(f.area.id,name,f.source(source),selectedSha(bytes))
    }
    private fun savedUpload(f: SelectedActorsFixture,name: String) {
        selectedAwait(8000,"exact actual remote saved receipt after receiving IO returned") {
            val d = f.call.view.relayFileDispositions["upload"]
            d?.result == RelayFileDisposition.Result.SAVED_REMOTE && d.transfer != null && f.call.view.sent.contains(name)
        }
        val saved = File(f.hostDirectory,name)
        assertArrayEquals(bytes,saved.readBytes()); assertArrayEquals(selectedSha(bytes),selectedSha(saved.readBytes()))
        assertArrayEquals(byteArrayOf(11,22,33),f.hostSentinel.readBytes())
    }
    private fun savedDownload(call: BbsDialer,directory: File,name: String) {
        selectedAwait(8000,"exact caller local publication and saved name") {
            val d = call.view.relayFileDispositions["download"]
            d?.result == RelayFileDisposition.Result.SAVED_LOCAL && d.transfer != null && call.view.saved.contains(name)
        }
        val saved = File(directory,name)
        assertArrayEquals(bytes,saved.readBytes()); assertArrayEquals(selectedSha(bytes),selectedSha(saved.readBytes()))
    }

    @Test(timeout = 45_000) fun callerInspectionProgressesWhileSelectedDownloadBeginIsHeld() = fixture { f,folders ->
        val target = folder(folders,f.guestDirectory,Point.BEGIN)
        val call = f.newCaller(f.friend,receivingFolder = target)
        val entry = smallEntry(f,"caller-begin.bin")
        f.prepareReceiving(call, f.friend)
        call.download(entry.id)
        held(target.gate,{ inspectCaller(f,call) }) {
            assertFalse("receiving IO is not running on the caller actor",target.ioThread.get() === selectedField(call,"worker"))
            assertTrue(call.view.saved.isEmpty())
        }
        savedDownload(call,f.guestDirectory,"caller-begin.bin")
    }

    @Test(timeout = 45_000) fun ordinaryActorAndChatProgressWhileSelectedWriteIsHeld() = fixture { f,folders ->
        val target = folder(folders,f.hostDirectory,Point.WRITE)
        f.installReceivingFolder(target)
        f.prepareReceiving()
        upload(f,"held-write.bin")
        held(target.gate,{ assertTrue(f.engine.inspect { _,_ -> true }) }) {
            assertFalse(target.ioThread.get() === selectedField(f.engine,"worker"))
            f.chatAndBoard(text = "during-held-write")
            assertFalse(f.call.view.relayFileDispositions["upload"]?.result == RelayFileDisposition.Result.SAVED_REMOTE)
        }
        savedUpload(f,"held-write.bin")
    }

    @Test(timeout = 45_000) fun ordinaryActorProgressesWhileSelectedHashIsHeld() = fixture { f,folders ->
        val target = folder(folders,f.hostDirectory,Point.HASH)
        f.installReceivingFolder(target)
        f.prepareReceiving()
        upload(f,"held-hash.bin")
        held(target.gate,{ assertTrue(f.engine.inspect { _,_ -> true }) }) {
            assertFalse(target.ioThread.get() === selectedField(f.engine,"worker"))
            assertEquals(0,target.published.get())
            assertFalse(f.call.view.relayFileDispositions["upload"]?.result == RelayFileDisposition.Result.SAVED_REMOTE)
        }
        savedUpload(f,"held-hash.bin")
    }

    @Test(timeout = 45_000) fun ordinaryActorProgressesWhileSelectedPublishIsHeld() = fixture { f,folders ->
        val target = folder(folders,f.hostDirectory,Point.PUBLISH)
        f.installReceivingFolder(target)
        f.prepareReceiving()
        upload(f,"held-publish.bin")
        held(target.gate,{ assertTrue(f.engine.inspect { _,_ -> true }) }) {
            assertFalse(target.ioThread.get() === selectedField(f.engine,"worker"))
            assertFalse(File(f.hostDirectory,"held-publish.bin").exists())
            assertFalse(f.call.view.relayFileDispositions["upload"]?.result == RelayFileDisposition.Result.SAVED_REMOTE)
        }
        savedUpload(f,"held-publish.bin")
    }

    @Test(timeout = 45_000) fun callerChatProgressesWhileReceivingPreparationIsHeld() = fixture { f,folders ->
        val who = SoftwareIdentity()
        val call = f.newCaller(who,pendingReceiving = true)
        f.prepareReceiving(call, who)
        val target = folder(folders,File(f.root,"prepared-caller").also { check(it.mkdir()) },Point.NONE)
        val gate = Gate()
        val preparationThread = AtomicReference<Thread?>()
        try {
            assertTrue(call.prepareRelayReceivingTargetOnce {
                preparationThread.set(Thread.currentThread())
                File(target.directory,"preparation-proof").outputStream().use { output -> gate.hold(); output.write(7) }
                f.receivingTarget(target)
            })
            held(gate,{ inspectCaller(f,call) }) { f.chatAndBoard(call,"during-preparation") }
            selectedAwait(2000,"exact prepared target attached once to existing caller") { call.receivingTargetState == BbsReceivingTargetState.ATTACHED }
            val entry = smallEntry(f,"prepared.bin")
            call.download(entry.id); savedDownload(call,target.directory,"prepared.bin")
            assertSame("preparation and receiving use same actual worker",preparationThread.get(),target.ioThread.get())
            assertArrayEquals(byteArrayOf(7),File(target.directory,"preparation-proof").readBytes())
        } finally { gate.close() }
    }

    @Test(timeout = 45_000) fun detachedReceivingOwnerCleansWithoutActorPolling() = fixture { f,folders ->
        val target = folder(folders,f.hostDirectory,Point.CLEANUP,holdCreated = true)
        f.installReceivingFolder(target)
        f.prepareReceiving()
        upload(f,"detached.bin")
        target.createdGate.await()
        assertEquals("one actual partial created and retained before detach",1,target.creates.get())
        f.engine.close()
        target.createdGate.close()
        target.gate.await()
        assertFalse("actual host actor ended before receiving cleanup release",(selectedField(f.engine,"worker") as Thread).isAlive)
        val held = f.engine.receivingRetirement
        assertFalse(held.workerFinalized); assertFalse(held.workerThreadEnded); assertFalse(held.cleanupKnown)
        target.gate.close()
        selectedAwait(2000,"same worker retires without dead actor result polling") {
            val r = f.engine.receivingRetirement
            r.workerFinalized && r.workerThreadEnded && r.cleanupKnown && !r.quarantined
        }
        assertFalse(File(f.hostDirectory,"detached.bin").exists())
        assertTrue(f.hostDirectory.listFiles()!!.none { FileInbox.isPartial(it.name) })
    }

    @Test(timeout = 45_000) fun lateOwnedTargetAttachesOnceWithoutRetargeting() = fixture { f,folders ->
        val who = SoftwareIdentity(); val call = f.newCaller(who,pendingReceiving = true)
        f.prepareReceiving(call, who)
        val chosen = folder(folders,f.guestDirectory,Point.NONE)
        val other = folder(folders,File(f.root,"other-caller").also { check(it.mkdir()) },Point.NONE)
        val sentinel = File(other.directory,"keep.bin").also { it.writeBytes(byteArrayOf(9,8,7)) }
        val first = f.receivingTarget(chosen); val second = f.receivingTarget(other)
        val entry = smallEntry(f,"late-target.bin")
        call.download(entry.id)
        selectedAwait(2000,"receiving is explicitly unavailable before target attachment") { call.view.relayFileRefusal == "target-unqualified" }
        assertTrue(call.view.relayFileDispositions.isEmpty()); assertEquals(0,chosen.creates.get()); assertEquals(0,f.hostReads.get())
        assertTrue(call.offerRelayReceivingTarget(first))
        assertFalse(call.offerRelayReceivingTarget(second))
        assertFalse(call.prepareRelayReceivingTargetOnce { throw AssertionError("second preparation must not run") })
        selectedAwait(2000,"first real target attached to original caller") { call.receivingTargetState == BbsReceivingTargetState.ATTACHED }
        call.download(entry.id); savedDownload(call,chosen.directory,"late-target.bin")
        assertEquals(0,other.creates.get()); assertArrayEquals(byteArrayOf(9,8,7),sentinel.readBytes())
        first.revokeRelayTarget()
        selectedAwait(2000,"revocation is truthful and cannot retarget same caller") { call.receivingTargetState == BbsReceivingTargetState.REVOKED }
        assertFalse(call.offerRelayReceivingTarget(second))
    }

    @Test(timeout = 45_000) fun staleReceivingCompletionCannotReachReplacementMeeting() = fixture { f,folders ->
        val target = folder(folders,f.hostDirectory,Point.WRITE)
        f.installReceivingFolder(target)
        f.prepareReceiving()
        upload(f,"old-reconnect.bin"); target.gate.await()
        val oldChannel = f.engine.inspect { _,host -> host.connected().single().channel }
        val replacement = f.newCaller(f.friend)
        try {
            replacement.dial(f.engine.number); f.connected(replacement)
            assertEquals("old actual write is still held across real replacement",1L,target.gate.returned.count)
            assertTrue(f.engine.inspect { _,host -> host.connected().single().channel !== oldChannel })
            assertTrue(replacement.view.saved.isEmpty()); assertTrue(replacement.view.sent.isEmpty())
        } finally { target.gate.close() }
        selectedAwait(2000,"old exact receiving partial is cleaned after late write returns") {
            f.engine.receivingRetirement.cleanupKnown && f.hostDirectory.listFiles()!!.none { FileInbox.isPartial(it.name) }
        }
        assertFalse(File(f.hostDirectory,"old-reconnect.bin").exists())
        assertTrue(replacement.view.relayFileDispositions.isEmpty())
        f.chatAndBoard(replacement,"after-late-receiving")
    }
}
