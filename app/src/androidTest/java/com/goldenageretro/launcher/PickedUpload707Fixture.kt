/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Instrumentation
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.DirectoryFolder
import com.goldenageretro.bbs.FileAreas
import com.goldenageretro.bbs.PhoneBook
import com.goldenageretro.bbs.RelayFileRoute
import com.goldenageretro.bbs.TrustStore
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.BbsCallService
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue

/** A separate native fixture using public production APIs; no Kotlin friend/internal test fixture access. */
internal class PickedUpload707Fixture(private val context: Context, parent: File, private val direct: Boolean = false) : AutoCloseable {
    private val sockets = CopyOnWriteArrayList<DatagramSocket>()
    private val oldFactory = AndroidBbs.callFactory
    private var factoryOwned = false
    private var relayOwner: TestRelay? = null
    private var engineOwner: BbsEngine? = null
    private var callOwner: BbsDialer? = null
    private var closed = false
    private var replacementAuthority: BbsDialer? = null
    private data class Publication(val name: String, val size: Long, val sha256: ByteArray)
    private var publication: Publication? = null
    private val authorizationObservation = Any()
    private val authorizationAreas = linkedSetOf<String>()
    private var authorizationOverflow = false
    private val identity = SoftwareIdentity()
    private val friend = SoftwareIdentity()
    private val root: File
    val inbox: File
    lateinit var area: FileAreas.Area
        private set
    private val sentinel: File
    private val sentinelBytes = byteArrayOf(19, 70, 7)
    private val monotonic = { SystemClock.elapsedRealtime() }
    val call: BbsDialer get() = checkNotNull(callOwner)
    private val engine: BbsEngine get() = checkNotNull(engineOwner)

    init {
        root = newDirectory(parent, "picked-upload707-${UUID.randomUUID()}")
        inbox = newDirectory(root, "host-inbox")
        sentinel = File(inbox, "existing.bin")
        check(sentinel.createNewFile())
        sentinel.writeBytes(sentinelBytes)
    }

    /** The caller retains this owner BEFORE any actor/relay starts, including exceptional setup. */
    fun start() {
        startOwned(null)
    }

    /** Explicit public replacement only while the exact original caller's foreground service is still live. */
    fun startReplacing(expectedOldCall: BbsDialer) {
        check(AndroidBbs.call === expectedOldCall && BbsCallService.running) { "707 exact live replacement authority required" }
        replacementAuthority = expectedOldCall
        startOwned(expectedOldCall)
    }

    private fun startOwned(expectedOldCall: BbsDialer?) {
        check(relayOwner == null && !closed) { "707 fixture can start once" }
        if (expectedOldCall == null) check(AndroidBbs.call == null) { "707 needs a fresh own caller" }
        else check(AndroidBbs.call === expectedOldCall && BbsCallService.running) { "707 original replacement owner changed" }
        val relay = TestRelay().also { relayOwner = it }
        val endpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(relay.uri, allowLoopbackTest = true))
        val state = BbsState.open(BbsStateStore(newDirectory(root, "host-state"), syncFolder = {}), System::currentTimeMillis)
        val settings = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 1000, stableMs = 100,
            connectTimeoutMs = 1000, idleTimeoutMs = 60_000, pingEveryMs = 10_000,
            verifyMsPerSecond = 10_000, verifyBurstMs = 10_000)
        val host = BbsEngine(identity, P256Dh.generateKeyPair(), state, listOf(relay.uri), "707 fixture", "Welcome",
            monotonic, candidates = ::addresses, openSocket = ::socket, allowLoopback = true,
            poolSettings = settings, wall = System::currentTimeMillis, stamps = System::currentTimeMillis,
            selectedEndpoint = endpoint).also { engineOwner = it }
        host.start()
        area = host.sysop { _, actual ->
            if (direct) state.files.uploadFolder = { DirectoryFolder(inbox) }
            val fixedTarget = checkNotNull(host.prepareRelayReceivingTarget(DirectoryFolder(inbox), "owned-fixed-target-707"))
            state.files.relayUploadTarget = { authorizedArea ->
                recordAuthorizationArea(authorizedArea.id)
                fixedTarget
            }
            actual.createArea("707 uploads", false).also { actual.setAreaUploads(it.id, true) }
        }
        val book = PhoneBook.open(BbsStateStore(newDirectory(root, "caller-book"), syncFolder = {}), System::currentTimeMillis)
        val caller = BbsDialer(friend, listOf(relay.uri), "707 friend", book, monotonic,
            candidates = ::addresses, openSocket = ::socket, allowLoopback = true,
            poolSettings = settings, wall = System::currentTimeMillis, selectedEndpoint = endpoint)
        callOwner = caller
        AndroidBbs.callFactory = {
            check(callOwner === caller) { "707 caller was retired" }
            caller
        }
        factoryOwned = true
    }

    private fun socket(): DatagramSocket = DatagramSocket(
        InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0)).also { sockets += it }

    private fun addresses(socket: DatagramSocket): List<InetSocketAddress> =
        if (direct) listOf(socket.localSocketAddress as InetSocketAddress) else emptyList()

    fun connect(instrumentation: Instrumentation, requestAreas: Boolean = true) {
        instrumentation.runOnMainSync {
            replacementAuthority?.let { expected ->
                check(AndroidBbs.call === expected && BbsCallService.running) { "707 replacement foreground-service authority changed before dial" }
            }
            assertTrue("707 actual Android dial", AndroidBbs.dial(context, engine.number))
        }
        assertSame("707 exact caller published", call, AndroidBbs.call)
        replacementAuthority?.let { old ->
            check(old !== call) { "707 replacement must be a distinct real caller" }
            await(10_000, "707 original caller actually ended after public replacement") { old.view.status == BbsDialer.Status.ENDED }
        }
        await(10_000, "707 actual call foreground service") { BbsCallService.running }
        await(10_000, "707 real caller waiting for approval") { call.view.status == BbsDialer.Status.WAITING }
        engine.approve(PeerIdentity.fingerprintOf(friend.publicKey), TrustStore.Length.HOUR)
        await(25_000, "707 real 15-second fallback and connected") { call.view.status == BbsDialer.Status.CONNECTED }
        if (direct) await(10_000, "707 actual DIRECT legacy resolution") {
            val view = call.view
            view.effectiveLane == Rendezvous.State.DIRECT && view.relayFileRoute == RelayFileRoute.LEGACY && view.relayFileLimit == null
        }
        if (!direct) await(10_000, "707 genuine bilateral READY") {
            val view = call.view
            view.effectiveLane == Rendezvous.State.SLOW_LANE && view.relayFileRoute == RelayFileRoute.READY &&
                view.relayFileLimit == 65_536L
        }
        if (requestAreas) {
            call.listAreas() // Explicit fixture action for existing upload cases.
            await(10_000, "707 real uploads area response") { call.view.areas.any { it.id == area.id && it.uploads } }
            assertReady()
        } else assertTrue("721 READY did not fetch optional directory", call.view.areas.isEmpty())
    }

    fun assertReady() {
        assertSame("707 current Android call", call, AndroidBbs.call)
        val view = call.view
        assertEquals(BbsDialer.Status.CONNECTED, view.status)
        if (direct) {
            assertEquals(Rendezvous.State.DIRECT, view.effectiveLane)
            assertEquals(RelayFileRoute.LEGACY, view.relayFileRoute)
            assertEquals(null, view.relayFileLimit)
        } else {
            assertEquals(Rendezvous.State.SLOW_LANE, view.effectiveLane)
            assertEquals(RelayFileRoute.READY, view.relayFileRoute)
            assertEquals(65_536L, view.relayFileLimit)
        }
        assertTrue("707 shown area accepts uploads", view.areas.any { it.id == area.id && it.uploads })
        assertTrue("707 actual foreground service survived picker", BbsCallService.running)
    }

    fun assertInboxUntouched() {
        assertTrue("707 original sentinel bytes", sentinel.readBytes().contentEquals(sentinelBytes))
        assertEquals("707 no published or partial upload", listOf(sentinel.name), inbox.listFiles()!!.map { it.name }.sorted())
    }

    /** Observe actual authorization callback arguments only; never changes target, permit or area membership. */
    fun observedAuthorizationAreas(): Set<String> = synchronized(authorizationObservation) {
        check(!authorizationOverflow) { "707 authorization-area observation overflow: prerequisite unknown" }
        authorizationAreas.toSet()
    }

    private fun recordAuthorizationArea(id: String) = synchronized(authorizationObservation) {
        check(!authorizationOverflow) { "707 authorization-area observation overflow: prerequisite unknown" }
        if (id !in authorizationAreas) {
            if (authorizationAreas.size >= 2) {
                authorizationOverflow = true
                error("707 authorization-area observation overflow: prerequisite unknown")
            }
            authorizationAreas += id
        }
    }

    /** Declare only an already verified, single expected publication; defaults keep the original sentinel-only check. */
    fun acceptPublication(name: String, size: Long, sha256: ByteArray) {
        check(publication == null && sha256.size == 32 && name.isNotEmpty())
        val expected = Publication(name, size, sha256.copyOf())
        verifyPublication(expected)
        publication = expected
    }

    private fun verifyPublication(expected: Publication) {
        val file = File(inbox, expected.name)
        check(file.canonicalFile == file.absoluteFile && file.canonicalFile.parentFile == inbox.canonicalFile)
        assertTrue("707 publication is a regular file", file.isFile)
        assertEquals("707 exact publication size", expected.size, file.length())
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val scratch = ByteArray(8192)
            while (true) { val count = input.read(scratch); if (count < 0) break; digest.update(scratch, 0, count) }
        }
        assertTrue("707 exact publication SHA", digest.digest().contentEquals(expected.sha256))
        assertTrue("707 original sentinel bytes", sentinel.readBytes().contentEquals(sentinelBytes))
        assertEquals("707 only the exact owned introduced file", listOf(sentinel.name, expected.name).sorted(),
            inbox.listFiles()!!.map { it.name }.sorted())
    }

    override fun close() {
        if (closed) return
        closed = true
        var failure: Throwable? = null
        fun cleanup(action: () -> Unit) {
            try { action() } catch (next: Throwable) {
                val before = failure
                if (before == null) failure = next else if (before !== next) before.addSuppressed(next)
            }
        }
        // Read-only observation of ONLY these retained owners; no fields are assigned and no internal API is called.
        val workers = mutableListOf<Thread>()
        val pools = mutableListOf<RelayPool>()
        val endpointThreads = mutableListOf<Thread>()
        var observationsKnown = true
        fun observe(action: () -> Unit) = cleanup {
            try { action() } catch (problem: Throwable) { observationsKnown = false; throw problem }
        }
        listOfNotNull(callOwner, engineOwner).forEach { owner ->
            observe { (field(owner, "worker") as? Thread)?.let(workers::add) }
            observe { (field(owner, "pool") as? RelayPool)?.let(pools::add) }
        }
        pools.forEach { pool -> observe {
            (field(pool, "relays") as List<*>).forEach { row ->
                endpointThreads += field(checkNotNull(row), "thread") as Thread
            }
        } }
        if (AndroidBbs.call === callOwner) cleanup { AndroidBbs.hangUp() }
        cleanup { callOwner?.close() }
        cleanup { engineOwner?.close() }
        cleanup { assertTrue("707 actors actually retired", workers.none { it.isAlive }) }
        cleanup { await(2000, "707 actual endpoint retirement") {
            endpointThreads.none { it.isAlive } && pools.all { pool -> pool.status().all { it.state == RelayPool.State.CLOSED } }
        } }
        pools.forEach { pool -> cleanup {
            pool.selectedStatus()?.let { selected ->
                assertEquals("707 selected lifetime retired", RelayPool.SelectedLifetime.RETIRED, selected.lifetime)
                assertFalse("707 selected owner not quarantined", selected.quarantined)
            }
        } }
        cleanup { assertTrue("707 owned sockets closed", sockets.all { it.isClosed }) }
        cleanup { await(5000, "707 actual caller service gone") { !BbsCallService.running && AndroidBbs.call == null } }
        cleanup { publication?.let(::verifyPublication) ?: assertInboxUntouched() }
        relayOwner?.let { relay ->
            cleanup { relay.close() }
            cleanup { assertTrue("707 fixture threads retired", relay.awaitOwnedThreads()) }
        }
        // Do not restore global factory while known caller work is still alive; outer host retirement is mandatory.
        if (factoryOwned) cleanup {
            check(observationsKnown && workers.none { it.isAlive } && AndroidBbs.call == null && !BbsCallService.running) {
                "707 cannot restore factory under live work"
            }
            AndroidBbs.callFactory = oldFactory
            factoryOwned = false
        }
        failure?.let { throw it }
    }

    companion object {
        fun await(milliseconds: Long, message: String, condition: () -> Boolean) {
            val start = SystemClock.elapsedRealtime()
            while (!condition()) {
                check(SystemClock.elapsedRealtime()-start < milliseconds) { "$message (prerequisite/cleanup not established)" }
                Thread.sleep(20)
            }
        }
        private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).let {
            it.isAccessible = true
            it.get(owner)
        }
        private fun newDirectory(parent: File, name: String): File {
            val canonical = parent.canonicalFile
            return File(canonical, name).also {
                check(it.mkdir() && it.canonicalFile == it.absoluteFile && it.canonicalFile.parentFile == canonical) {
                    "707 new contained fixture directory required"
                }
            }
        }
    }
}
