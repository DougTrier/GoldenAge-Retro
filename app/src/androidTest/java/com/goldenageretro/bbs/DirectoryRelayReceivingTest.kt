/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.SoftwareIdentity
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real loopback actors and selected receiving. Resolver holds are synthetic delay, not storage-latency evidence. */
class DirectoryRelayReceivingTest {
    @get:Rule val temp = TemporaryFolder()

    /** Shared app instrumentation is a different module; reflect only the admitted internal Android constructor. */
    private fun lazyFolder(resolve: () -> DirectoryFolder?, current: () -> Boolean): InboxFolder {
        val type = Class.forName("com.goldenageretro.bbs.android.DirectoryRelayInboxFolder")
        val constructor = type.declaredConstructors.single { it.parameterTypes.size == 2 }
        assertTrue("exact two Function0 constructor parameters", constructor.parameterTypes.all {
            it.name == "kotlin.jvm.functions.Function0"
        })
        constructor.isAccessible = true
        return (constructor.newInstance(resolve, current) as InboxFolder).also {
            assertTrue("selected publication backend is explicit", it is RelayPublicationFolder)
        }
    }

    private fun hostTarget(f: SelectedActorsFixture, folder: InboxFolder): FileAreas.RelayUploadTarget =
        f.engine.sysop { _, _ ->
            val target = f.retainHostTarget(checkNotNull(f.engine.prepareRelayReceivingTarget(folder, "directory717")))
            f.state.files.relayUploadTarget = { target }
            target
        }

    private fun source(f: SelectedActorsFixture, name: String, bytes: ByteArray): FileAreas.Source =
        f.source(File(f.root, name).also { it.writeBytes(bytes) })

    private fun savedUpload(f: SelectedActorsFixture, name: String, bytes: ByteArray, millis: Long = 100_000) {
        selectedAwait(millis, "actual remote SAVED receipt and exact saved name") {
            val result = f.call.view.relayFileDispositions["upload"]
            result?.result == RelayFileDisposition.Result.SAVED_REMOTE && result.transfer != null &&
                f.call.view.sent.contains(name) && !f.call.view.relayFileWorkPending
        }
        val file = File(f.hostDirectory, name)
        assertArrayEquals(bytes, file.readBytes())
        assertArrayEquals(selectedSha(bytes), selectedSha(file.readBytes()))
    }

    private fun savedDownload(call: BbsDialer, directory: File, name: String, bytes: ByteArray) {
        selectedAwait(100_000, "actual caller SAVED_LOCAL receipt and exact saved name") {
            val result = call.view.relayFileDispositions["download"]
            result?.result == RelayFileDisposition.Result.SAVED_LOCAL && result.transfer != null &&
                call.view.saved.contains(name) && !call.view.relayFileWorkPending
        }
        val file = File(directory, name)
        assertArrayEquals(bytes, file.readBytes())
        assertArrayEquals(selectedSha(bytes), selectedSha(file.readBytes()))
    }

    private fun assertSentinels(f: SelectedActorsFixture) {
        assertArrayEquals(byteArrayOf(11,22,33), f.hostSentinel.readBytes())
        assertArrayEquals(byteArrayOf(44,55,66), f.guestSentinel.readBytes())
    }

    private fun <T> fixture(body: (SelectedActorsFixture) -> T): T {
        val f = SelectedActorsFixture(temp.newFolder())
        var primary: Throwable? = null
        try { return body(f) } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            try {
                f.close()
                val ended = listOf(f.engine.receivingRetirement) + f.calls.map { it.receivingRetirement }
                assertTrue("all actual receiving workers finalized, exited and cleaned", ended.all {
                    it.workerFinalized && it.workerThreadEnded && it.cleanupKnown && !it.quarantined
                })
            } catch (cleanup: Throwable) {
                val before = primary
                if (before == null) throw cleanup else if (before !== cleanup) before.addSuppressed(cleanup)
            }
        }
    }

    @Test(timeout = 180_000) fun lazyHostZeroAnd64KiBArriveWhole() = fixture { f ->
        val resolutions = AtomicInteger()
        val actual = AtomicReference<Thread?>()
        val target = AtomicReference<FileAreas.RelayUploadTarget?>()
        val folder = lazyFolder({
            resolutions.incrementAndGet(); actual.set(Thread.currentThread()); DirectoryFolder(f.hostDirectory)
        }, { target.get()?.permit?.invoke() != null })
        target.set(hostTarget(f, folder))
        assertEquals("pure constructor and actor factory", 0, resolutions.get())
        assertFalse("no storage worker before receiving", f.engine.receivingRetirement.workerStarted)
        f.approve(); f.connected(); f.metadata()
        f.call.upload(f.area.id, "empty.bin", source(f, "empty-source", byteArrayOf()), selectedSha(byteArrayOf()))
        savedUpload(f, "empty.bin", byteArrayOf(), 8_000)
        f.call.upload(f.area.id, "upload.bin", f.source(f.guestSource), selectedSha(f.uploadBytes))
        savedUpload(f, "upload (2).bin", f.uploadBytes)
        assertEquals("fixed backend resolves once across both transfers", 1, resolutions.get())
        assertFalse("resolver is not the host actor", actual.get() === selectedField(f.engine, "worker"))
        assertTrue(checkNotNull(actual.get()).name.startsWith("bbs-selected-receive-"))
        assertSentinels(f); f.assertNoPartials()
    }

    @Test(timeout = 180_000) fun lazyCallerZeroAnd64KiBArriveWhole() = fixture { f ->
        val resolutions = AtomicInteger()
        val actual = AtomicReference<Thread?>()
        val permitted = AtomicBoolean(true)
        val folder = lazyFolder({
            resolutions.incrementAndGet(); actual.set(Thread.currentThread()); DirectoryFolder(f.guestDirectory)
        }, permitted::get)
        val who = SoftwareIdentity()
        val call = f.newCaller(who, receivingFolder = folder)
        assertEquals("initial inbox/owner/Guest attachment performs no resolution", 0, resolutions.get())
        assertEquals(BbsReceivingTargetState.ATTACHED, call.receivingTargetState)
        assertFalse("initial offer/poll/claim starts no worker", call.receivingRetirement.workerStarted)
        val empty = File(f.root, "empty-host-source").also { it.writeBytes(byteArrayOf()) }
        val entry = f.engine.sysop { _, host ->
            host.share(f.area.id, "empty.bin", f.source(empty), selectedSha(byteArrayOf()), "owned:empty717")
        }
        f.approve(call, who); f.connected(call); f.metadata(call)
        call.download(entry.id); savedDownload(call, f.guestDirectory, "empty.bin", byteArrayOf())
        call.download(f.entry.id); savedDownload(call, f.guestDirectory, "download (2).bin", f.downloadBytes)
        assertEquals("one caller fixed backend", 1, resolutions.get())
        assertFalse("resolver is not the caller actor", actual.get() === selectedField(call, "worker"))
        assertTrue(checkNotNull(actual.get()).name.startsWith("bbs-selected-receive-"))
        assertSentinels(f); f.assertNoPartials()
    }
    @Test(timeout = 180_000) fun heldResolutionLeavesActorResponsiveAndRevocationCleansExactOldTarget() = fixture { f ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val observed = AtomicReference<Thread?>()
        val target = AtomicReference<FileAreas.RelayUploadTarget?>()
        val first = lazyFolder({
            observed.set(Thread.currentThread()); entered.countDown()
            try { check(release.await(25, TimeUnit.SECONDS)) { "synthetic resolver gate expired" } }
            finally { returned.countDown() }
            DirectoryFolder(f.hostDirectory)
        }, { target.get()?.permit?.invoke() != null })
        target.set(hostTarget(f, first))
        f.approve(); f.connected(); f.metadata()
        val small = byteArrayOf(1,2,3)
        var observer: Thread? = null
        var primary: Throwable? = null
        try {
            f.call.upload(f.area.id, "revoked-before-create.bin", source(f, "held-source", small), selectedSha(small))
            assertTrue("real resolver entered inside retained BEGIN", entered.await(5, TimeUnit.SECONDS))
            assertFalse(observed.get() === selectedField(f.engine, "worker"))
            val inspected = CountDownLatch(1)
            val problem = AtomicReference<Throwable?>()
            observer = Thread({
                try { assertTrue(f.engine.inspect { _, _ -> true }) }
                catch (failure: Throwable) { problem.set(failure) }
                finally { inspected.countDown() }
            }, "directory717-observer").also { it.start() }
            assertTrue("ordinary host actor progresses while actual resolver is held", inspected.await(750, TimeUnit.MILLISECONDS))
            problem.get()?.let { throw it }
            assertEquals("resolver still held", 1L, returned.count)
            checkNotNull(target.get()).revokeRelayTarget()
            assertEquals("owned cap revocation is immediately visible", null, checkNotNull(target.get()).permit())
            assertFalse("held resolution is not cleanup success", f.engine.receivingRetirement.cleanupKnown)
        } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            release.countDown()
            try {
                observer?.join(3000)
                assertFalse("observer retired", observer?.isAlive == true)
            } catch (cleanup: Throwable) {
                val before = primary
                if (before == null) throw cleanup else if (before !== cleanup) before.addSuppressed(cleanup)
            }
        }
        selectedAwait(5000, "revoked held BEGIN settles without a stale saved receipt") {
            val result = f.call.view.relayFileDispositions["upload"]
            f.engine.receivingRetirement.cleanupKnown && result?.result == RelayFileDisposition.Result.FAILED &&
                result.reason in setOf("access-or-target-revoked", "not-saved") && result.transfer == null &&
                "revoked-before-create.bin" !in f.call.view.sent
        }
        assertFalse(File(f.hostDirectory, "revoked-before-create.bin").exists())
        f.assertNoPartials()

        // A separate real partial proves cleanup remains usable after authority ends on its fixed backend.
        val resolutions = AtomicInteger()
        val next = AtomicReference<FileAreas.RelayUploadTarget?>()
        val fixed = lazyFolder({ resolutions.incrementAndGet(); DirectoryFolder(f.hostDirectory) }, {
            next.get()?.permit?.invoke() != null
        })
        next.set(hostTarget(f, fixed))
        f.call.upload(f.area.id, "revoked-after-create.bin", f.source(f.guestSource), selectedSha(f.uploadBytes))
        selectedAwait(5000, "actual old-target partial exists before revocation") {
            f.hostDirectory.listFiles()!!.any { FileInbox.isPartial(it.name) }
        }
        checkNotNull(next.get()).revokeRelayTarget()
        selectedAwait(5000, "revoked raw partial cleanup is known on original backend") {
            f.engine.receivingRetirement.cleanupKnown &&
                f.hostDirectory.listFiles()!!.none { FileInbox.isPartial(it.name) }
        }
        assertEquals("cleanup never resolves a new backend", 1, resolutions.get())
        assertFalse(File(f.hostDirectory, "revoked-after-create.bin").exists())
        assertSentinels(f); f.assertNoPartials()
    }

    @Test(timeout = 180_000) fun constructorAndLookupArePureAndBackendResolvesOnce() = fixture { f ->
        val count = AtomicInteger()
        val target = AtomicReference<FileAreas.RelayUploadTarget?>()
        val other = File(f.root, "must-not-retarget").also { check(it.mkdir()) }
        val sentinel = File(other, "sentinel").also { it.writeBytes(byteArrayOf(9,8,7)) }
        val folder = lazyFolder({
            if (count.incrementAndGet() == 1) DirectoryFolder(f.hostDirectory) else DirectoryFolder(other)
        }, { target.get()?.permit?.invoke() != null })
        target.set(hostTarget(f, folder))
        assertNotNull(checkNotNull(target.get()).permit())
        assertEquals("capability/permit lookup is pure", 0, count.get())
        f.engine.inspect { _, _ -> assertNotNull(checkNotNull(target.get()).permit()) }
        assertEquals("repeated actor lookup remains pure", 0, count.get())
        f.approve(); f.connected(); f.metadata()
        val bytes = byteArrayOf(4,5,6)
        f.call.upload(f.area.id, "twice.bin", source(f, "twice-source", bytes), selectedSha(bytes))
        savedUpload(f, "twice.bin", bytes, 8000)
        f.call.upload(f.area.id, "twice.bin", source(f, "twice-source-2", bytes), selectedSha(bytes))
        savedUpload(f, "twice (2).bin", bytes, 8000)
        assertEquals("same raw backend across operations/transfers", 1, count.get())
        assertArrayEquals(bytes, File(f.hostDirectory, "twice.bin").readBytes())
        assertEquals(listOf("sentinel"), other.list()!!.toList())
        assertArrayEquals(byteArrayOf(9,8,7), sentinel.readBytes())

        val unavailable = AtomicInteger()
        val refusedTarget = AtomicReference<FileAreas.RelayUploadTarget?>()
        val missing = lazyFolder({
            if (unavailable.incrementAndGet() == 1) null else DirectoryFolder(other)
        }, { refusedTarget.get()?.permit?.invoke() != null })
        refusedTarget.set(hostTarget(f, missing))
        for (index in 0..1) {
            val before = f.call.view.relayFileDispositions["upload"]?.request
            f.call.upload(f.area.id, "unavailable-$index.bin", source(f, "unavailable-source-$index", bytes), selectedSha(bytes))
            selectedAwait(5000, "actual known unavailable receiving refusal") {
                val result = f.call.view.relayFileDispositions["upload"]
                result != null && result.request != before && result.result == RelayFileDisposition.Result.FAILED &&
                    result.reason == "not-saved" && result.transfer == null &&
                    "unavailable-$index.bin" !in f.call.view.sent
            }
            assertTrue("known pre-partial refusal has known cleanup", f.engine.receivingRetirement.cleanupKnown)
        }
        assertEquals("unavailable resolution is sticky, never retargeted", 1, unavailable.get())
        assertEquals(listOf("sentinel"), other.list()!!.toList())
        assertSentinels(f); f.assertNoPartials()
    }
}