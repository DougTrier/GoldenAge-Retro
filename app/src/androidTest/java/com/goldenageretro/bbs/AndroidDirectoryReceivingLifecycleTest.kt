/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.bbs

import android.app.Activity
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.OwnedBbsStorage
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.meet.RelayFileCapability
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

/** Ordinary Android constructors and owned Directory storage; never runs against a person's installed app. */
class AndroidDirectoryReceivingLifecycleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun await(ms: Long = 10_000, what: String, condition: () -> Boolean) {
        val end = android.os.SystemClock.elapsedRealtime() + ms
        while (!condition()) {
            assertTrue(what, android.os.SystemClock.elapsedRealtime() < end)
            Thread.sleep(25)
        }
    }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private inner class Fixture(beforeResolve: () -> Unit, beforeStart: () -> Unit, direct: Boolean) : AutoCloseable {
        val hostIdentity = SoftwareIdentity()
        val callerIdentity = SoftwareIdentity()
        val storage: AndroidBbsTestStorage.Lease
        val relay: TestRelay
        val directory: File
        private val restoreRelay: () -> Unit
        private val oldIdentity = BbsService.identity
        private val oldFactory = BbsService.factory
        private val scenario: ActivityScenario<Activity>
        val engine: BbsEngine
        val area: FileAreas.Area
        val callers = mutableListOf<BbsDialer>()
        init {
            val rollback = mutableListOf<() -> Unit>()
            try {
            check(context.packageName == "com.goldenageretro.launcher.proof")
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
            AndroidBbsTestStorage.requireNotHome(context)
            check(BbsService.current == null && AndroidBbs.call == null && !AndroidBbs.inFront)
            storage = AndroidBbsTestStorage.open(context)
            rollback += { storage.close() }
            relay = TestRelay()
            rollback += { relay.close(); assertTrue(relay.awaitOwnedThreads()) }
            val endpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(relay.uri, allowLoopbackTest = true))
            val method = AndroidBbs::class.java.declaredMethods.single { it.name.startsWith("useRelayForTesting") && !it.isSynthetic && it.parameterCount == 5 }
            method.isAccessible = true
            // Reflection gives Any; the member is declared with exactly this type.
            @Suppress("UNCHECKED_CAST")
            restoreRelay = method.invoke(AndroidBbs, listOf(relay.uri), endpoint, beforeResolve, beforeStart, direct) as () -> Unit
            rollback += { restoreRelay() }
            val parent = OwnedBbsStorage.locations(context).single { it.id == "internal" }.directory
            directory = File(parent, "relay718-${UUID.randomUUID()}").also { check(it.mkdir()) }
            rollback += { assertTrue(directory.deleteRecursively()) }
            assertTrue(AndroidBbs.setFolder(context, OwnedBbsStorage.uri(context, "internal", directory.name)))
            val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            scenario = ActivityScenario.launch(intent)
            rollback += { scenario.close(); AndroidBbs.inFront = false }
            rollback += {
                BbsService.turnOff(context)
                await(what = "failed initialization stops service") {
                    BbsService.current == null && !BbsService.finishing
                }
            }
            BbsService.factory = { AndroidBbs.engine(it, hostIdentity) }
            assertTrue(BbsService.turnOn(context))
            await(what = "ordinary service starts") { BbsService.current?.isOn == true }
            engine = checkNotNull(BbsService.current)
            BbsService.identity = { callerIdentity }
            area = engine.sysop { _, host ->
                val created = host.createArea("Incoming718", false)
                host.setAreaUploads(created.id, true)
                checkNotNull(host.files.area(created.id)).also { check(it.acceptsUploads) }
            }
            } catch (failure: Throwable) {
                rollback.asReversed().forEach { action ->
                    try { action() } catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
                }
                BbsService.factory = oldFactory; BbsService.identity = oldIdentity
                throw failure
            }
        }
        fun dial(): BbsDialer {
            assertTrue(AndroidBbs.dial(context, engine.number))
            return checkNotNull(AndroidBbs.call).also { callers += it }
        }
        fun connect(): BbsDialer {
            val call = dial()
            await(what = "ordinary caller awaits approval") { call.view.status == BbsDialer.Status.WAITING }
            engine.approve(PeerIdentity.fingerprintOf(callerIdentity.publicKey), TrustStore.Length.HOUR)
            await(30_000, "ordinary call connects") { call.view.status == BbsDialer.Status.CONNECTED }
            call.listAreas()
            await(what = "published upload area arrives") { call.view.areas.any { it.id == area.id } }
            return call
        }
        fun source(name: String, bytes: ByteArray): FileAreas.Source = FileAreas.LocalFile(
            File(storage.directory, name).also { it.writeBytes(bytes) })
        fun share(name: String, bytes: ByteArray): FileAreas.Entry = engine.sysop { _, host ->
            host.share(area.id, name, source("source-$name", bytes), sha(bytes), "fixture:$name")
        }
        fun upload(call: BbsDialer, name: String, bytes: ByteArray) {
            call.upload(area.id, name, source("upload-$name", bytes), sha(bytes))
            await(100_000, "authenticated receiver saved upload") {
                call.view.relayFileDispositions["upload"]?.result == RelayFileDisposition.Result.SAVED_REMOTE &&
                    call.view.sent.contains(name) && !call.view.relayFileWorkPending
            }
            val saved = File(directory, "${AndroidBbs.UPLOADS_FOLDER}/${area.name}/$name")
            assertArrayEquals(bytes, saved.readBytes()); assertArrayEquals(sha(bytes), sha(saved.readBytes()))
        }
        fun download(call: BbsDialer, entry: FileAreas.Entry, name: String, bytes: ByteArray) {
            call.listFiles(area.id)
            await(what = "shared file arrives") { call.view.files[area.id]?.any { it.id == entry.id } == true }
            call.download(entry.id)
            await(100_000, "caller verified and saved download") {
                call.view.relayFileDispositions["download"]?.result == RelayFileDisposition.Result.SAVED_LOCAL &&
                    call.view.saved.contains(name) && !call.view.relayFileWorkPending
            }
            assertArrayEquals(bytes, File(directory, name).readBytes())
        }
        override fun close() {
            var failure: Throwable? = null
            fun cleanup(block: () -> Unit) {
                try { block() } catch (other: Throwable) {
                    val prior = failure
                    if (prior == null) failure = other else if (prior !== other) prior.addSuppressed(other)
                }
            }
            cleanup { AndroidBbs.hangUp() }
            cleanup {
                BbsService.turnOff(context)
                await(what = "service ends") { BbsService.current == null && !BbsService.finishing }
            }
            cleanup { scenario.close(); AndroidBbs.inFront = false }
            cleanup { await(10_000, "all real receiving workers retire") {
                (callers.map { it.receivingRetirement } + engine.receivingRetirement).all {
                    it.workerFinalized && it.workerThreadEnded && it.cleanupKnown && !it.quarantined
                }
            } }
            cleanup { await(what = "all actor threads end") {
                engine.relaySettingsOwnerEnded && callers.all { (selectedField(it, "worker") as? Thread)?.isAlive != true }
            } }
            cleanup { restoreRelay() }
            cleanup { storage.close() }
            cleanup { relay.close(); assertTrue(relay.awaitOwnedThreads()) }
            BbsService.factory = oldFactory; BbsService.identity = oldIdentity
            // Test-owned proof data only, after its owners retired. Retain it if cleanup failed.
            if (failure == null) {
                assertTrue(directory.walkTopDown().none { FileInbox.isPartial(it.name) })
                assertTrue(directory.deleteRecursively())
            }
            failure?.let { throw it }
        }
    }
    private fun fixture(beforeResolve: () -> Unit = {}, beforeStart: () -> Unit = {}, direct: Boolean = false, body: (Fixture) -> Unit) {
        Fixture(beforeResolve, beforeStart, direct).use(body)
    }

    @Test(timeout = 240_000) fun initialCallerUsesCapturedOwnedDirectory() = fixture { f ->
        val call = f.dial()
        assertEquals(BbsReceivingTargetState.ATTACHED, call.receivingTargetState)
        assertFalse(call.receivingRetirement.workerStarted)
        assertFalse(AndroidBbs.callerReceivingUnavailable(call))
        val next = File(f.directory.parentFile, "next718-${UUID.randomUUID()}").also { assertTrue(it.mkdir()) }
        try {
            assertTrue(AndroidBbs.setFolder(context, OwnedBbsStorage.uri(context, "internal", next.name)))
            assertTrue(AndroidBbs.callerReceivingUnavailable(call))
            assertEquals("no retargeted storage access", emptyList<String>(), next.list()!!.toList())
        } finally { assertTrue(next.deleteRecursively()) }
    }

    @Test(timeout = 240_000) fun hostFactoryHookStartsServiceWithoutResolverIo() {
        val resolutions = AtomicInteger()
        fixture(beforeResolve = { resolutions.incrementAndGet() }) { f ->
            f.engine.sysop { _, _ -> assertNotNull(f.engine.state.files.relayUploadTarget(f.area)) }
            assertEquals(0, resolutions.get()); assertFalse(f.engine.receivingRetirement.workerStarted)
            assertFalse(AndroidBbs.view(context).hostReceivingUnavailable)
            val directFactory = AndroidBbs::class.java.declaredMethods.single { it.name == "directDownloads" }
            directFactory.isAccessible = true
            val missing = directFactory.invoke(AndroidBbs, context,
                OwnedBbsStorage.uri(context, "internal", "missing718-${UUID.randomUUID()}").toString()) as FileInbox
            assertNull("a missing DIRECT folder refuses instead of ending the actor", missing.begin("refused.bin", 3))
        }
    }

    @Test(timeout = 240_000) fun realFacadeHostAndCallerSaveZeroAnd64KiB() = fixture { f ->
        val empty = f.share("empty-download.bin", byteArrayOf())
        val bytes = ByteArray(65_536) { ((it * 17 + 3) % 251).toByte() }
        val entry = f.share("download.bin", bytes)
        val sentinel = File(f.directory, "download.bin").also { it.writeBytes(byteArrayOf(7,8,9)) }
        val call = f.connect()
        f.upload(call, "empty-upload.bin", byteArrayOf())
        f.upload(call, "upload.bin", bytes)
        f.download(call, empty, "empty-download.bin", byteArrayOf())
        f.download(call, entry, "download (2).bin", bytes)
        assertArrayEquals(byteArrayOf(7,8,9), sentinel.readBytes())
        f.engine.sysop { _, host -> host.sysopChat("receiving718-chat") }
        await(what = "chat survives actual file saves") { call.view.chat.any { it.text == "receiving718-chat" } }
    }

    @Test(timeout = 240_000) fun rapidHangupRetainsHeldOldReceiverAndNewChatSurvives() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        try {
            fixture(beforeResolve = { entered.countDown(); check(release.await(60, TimeUnit.SECONDS)) }) { f ->
                val entry = f.share("held.bin", byteArrayOf(1,2,3))
                val old = f.connect(); old.listFiles(f.area.id)
                await(what = "held source metadata") { old.view.files[f.area.id]?.any { it.id == entry.id } == true }
                old.download(entry.id)
                assertTrue("real receiving worker entered resolver", entered.await(10, TimeUnit.SECONDS))
                try {
                    AndroidBbs.hangUp()
                    val next = f.dial()
                    assertTrue("unknown old storage prevents replacement receiving", AndroidBbs.callerReceivingUnavailable(next))
                    assertFalse(next.receivingRetirement.workerStarted)
                    await(30_000, "replacement chat call connects while old storage is held") {
                        next.view.status == BbsDialer.Status.CONNECTED
                    }
                    next.chat("replacement718")
                    await(what = "replacement chat reaches host despite held old receiver") {
                        f.engine.inspect { _, host -> host.chatLog().any { it.text == "replacement718" } }
                    }
                    assertEquals("old resolver remains held through replacement chat", 1L, release.count)
                    assertFalse(old.receivingRetirement.cleanupKnown)
                } finally { release.countDown() }
                await(what = "old actual storage finishes cleanup") { old.receivingRetirement.let {
                    it.workerFinalized && it.workerThreadEnded && it.cleanupKnown && !it.quarantined
                } }
            }
        } finally { release.countDown() }
    }

    @Test(timeout = 240_000) fun startupFailureBeforePublicCallRetainsOwner() {
        val first = AtomicBoolean(true)
        fixture(beforeStart = { if (first.compareAndSet(true, false)) throw IOException("startup718") }) { f ->
            try { AndroidBbs.dial(context, f.engine.number); fail("startup failure must propagate") }
            catch (failure: IOException) { assertEquals("startup718", failure.message) }
            assertNull(AndroidBbs.call)
            val next = f.dial()
            assertFalse("known finalized failed-start owner can retire", AndroidBbs.callerReceivingUnavailable(next))
        }
    }

    @Test(timeout = 240_000) fun effectiveRootAndAreaChangesRevokeWithoutMembershipChurn() = fixture { f ->
        val call = f.connect()
        f.upload(call, "claimed-before-revocation.bin", byteArrayOf(4,2))
        f.engine.sysop { _, host ->
            val target = checkNotNull(f.engine.state.files.relayUploadTarget(f.area))
            assertNotNull(target.permit())
            host.unassignArea(f.area.id, PeerIdentity.fingerprintOf(f.callerIdentity.publicKey))
            assertNotNull("public area membership no-op keeps target", target.permit())
            host.setAreaUploads(f.area.id, false)
            assertNull("upload revocation invalidates exact old target", target.permit())
            host.setAreaUploads(f.area.id, true)
            assertNotNull(f.engine.state.files.relayUploadTarget(f.area)?.permit?.invoke())
        }
        val previous = f.engine.sysop { _, _ -> checkNotNull(f.engine.state.files.relayUploadTarget(f.area)) }
        val next = File(f.directory.parentFile, "host-root718-${UUID.randomUUID()}").also { assertTrue(it.mkdir()) }
        try {
            assertTrue(AndroidBbs.setFolder(context, OwnedBbsStorage.uri(context, "internal", next.name)))
            f.engine.inspect { _, _ ->
                assertNull("host root change revokes exact old target", previous.permit())
                assertNotNull("new root has independent authority", f.engine.state.files.relayUploadTarget(f.area)?.permit?.invoke())
            }
            assertEquals("target lookup performs no folder IO", emptyList<String>(), next.list()!!.toList())
        } finally { assertTrue(next.deleteRecursively()) }
    }

    @Test(timeout = 240_000) fun noOpFolderPreservesCurrentTarget() {
        fixture { f ->
            val target = f.engine.sysop { _, _ -> checkNotNull(f.engine.state.files.relayUploadTarget(f.area)) }
            assertTrue(AndroidBbs.setFolder(context, OwnedBbsStorage.uri(context, "internal", f.directory.name)))
            f.engine.inspect { _, _ -> assertNotNull(target.permit()) }
        }
        fixture(direct = true) { f ->
            val bytes = byteArrayOf(8,4,2)
            val entry = f.share("direct-after-edit.bin", bytes)
            val call = f.connect()
            assertEquals(com.goldenageretro.peer.meet.Rendezvous.State.DIRECT, call.view.effectiveLane)
            val next = File(f.directory.parentFile, "direct718-${UUID.randomUUID()}").also { assertTrue(it.mkdir()) }
            try {
                assertTrue(AndroidBbs.setFolder(context, OwnedBbsStorage.uri(context, "internal", next.name)))
                AndroidBbs.updateCallDownloadFolder(context)
                call.listFiles(f.area.id)
                await(what = "DIRECT file listing") { call.view.files[f.area.id]?.any { it.id == entry.id } == true }
                call.download(entry.id)
                await(what = "DIRECT saves into the newly selected folder") { call.view.saved.contains("direct-after-edit.bin") }
                assertArrayEquals(bytes, File(next, "direct-after-edit.bin").readBytes())
                assertFalse(File(f.directory, "direct-after-edit.bin").exists())
                assertFalse(AndroidBbs.callerReceivingUnavailable(call))
            } finally { assertTrue(next.deleteRecursively()) }
        }
    }

    @Test(timeout = 240_000) fun storageLeaseCannotReleaseActiveOwners() = fixture { f ->
        f.dial()
        try { f.storage.close(); fail("active owner must retain fixture state") }
        catch (failure: IllegalStateException) { assertTrue(failure.message.orEmpty().contains("use")) }
        assertNotNull(AndroidBbs.call)
        assertSame(f.engine, BbsService.current)
    }
}
