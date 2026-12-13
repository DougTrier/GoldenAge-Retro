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

import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.Session
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.net.NetworkWatch
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.noise.DhKeyPair
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import com.goldenageretro.peer.relay.Sealed
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Read-only observation only; never changes a production state, handle, consent marker or capability. */
internal fun selectedField(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).let {
    it.isAccessible = true
    it.get(owner)
}
internal fun selectedAwait(ms: Long, message: String, condition: () -> Boolean) {
    val deadline = System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(ms)
    while (!condition()) {
        assertTrue(message, System.nanoTime() < deadline)
        Thread.sleep(5)
    }
}
internal fun selectedSha(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
internal fun selectedTagOf(event: Map<*, *>): String? = (event["tags"] as? List<*>)?.asSequence()
    ?.mapNotNull { it as? List<*> }?.firstOrNull { it.size == 2 && it[0] == "t" }?.get(1) as? String

/** Actual Engine/Dialer/Pool/Writer/Session fixture. Nothing here is a substitute Channel or guest transport. */
internal class SelectedActorsFixture(
    val root: File,
    val configured: Boolean = true,
    val direct: Boolean = false,
    initialMode: TestRelay.Mode = TestRelay.Mode.NORMAL,
    hostGate: CountDownLatch? = null,
    callerGate: CountDownLatch? = null,
    private val publicRoutes: Pair<() -> com.goldenageretro.peer.meet.PublicFileRoute, () -> com.goldenageretro.peer.meet.PublicFileRoute>? = null,
    val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
) : AutoCloseable {
    val authorizationNow = AtomicLong(System.currentTimeMillis())
    val ownedRelays = CopyOnWriteArrayList<TestRelay>()
    private val observedPools = CopyOnWriteArrayList<RelayPool>()
    var relay: TestRelay
        private set
    val spy: TestRelay
    val endpoint: RelayFileCapability.Endpoint
    val identity = SoftwareIdentity()
    val friend = SoftwareIdentity()
    val sockets = CopyOnWriteArrayList<DatagramSocket>()
    val candidateFinished = AtomicInteger()
    val calls = CopyOnWriteArrayList<BbsDialer>()
    val hostDirectory = File(root,"host-inbox").also { check(it.mkdirs()) }
    val guestDirectory = File(root,"guest-inbox").also { check(it.mkdirs()) }
    val hostSentinel = File(hostDirectory,"upload.bin").also { it.writeBytes(byteArrayOf(11,22,33)) }
    val guestSentinel = File(guestDirectory,"download.bin").also { it.writeBytes(byteArrayOf(44,55,66)) }
    val downloadBytes = ByteArray(65_536) { ((it*31+7)%251).toByte() }
    val uploadBytes = ByteArray(65_536) { ((it*17+19)%251).toByte() }
    val hostSource = File(root,"source-download.bin").also { it.writeBytes(downloadBytes) }
    val guestSource = File(root,"source-upload.bin").also { it.writeBytes(uploadBytes) }
    val hostReads = AtomicInteger()
    val guestReads = AtomicInteger()
    val sourceTouches = AtomicInteger()
    val firstHostRead = AtomicLong()
    val firstGuestRead = AtomicLong()
    private val hostTargets = CopyOnWriteArrayList<FileAreas.RelayUploadTarget>()
    private val callerTargets = CopyOnWriteArrayList<FileInbox>()
    @Volatile var hostPermit: String? = "owned-host-target-703"
        set(value) { if (field != value) hostTargets.forEach { it.revokeRelayTarget() }; field = value }
    @Volatile var guestPermit: String? = "owned-guest-target-703"
        set(value) { if (field != value) callerTargets.forEach { it.revokeRelayTarget() }; field = value }
    fun retainHostTarget(target: FileAreas.RelayUploadTarget): FileAreas.RelayUploadTarget {
        check(hostTargets.size < FileAreas.MAX_AREAS + 10); hostTargets += target; return target
    }
    private fun callerTarget(folder: InboxFolder): FileInbox =
        checkNotNull(if (publicRoutes != null) FileInbox.forPublicRelayTarget(folder, "owned-public-725", clock = System::currentTimeMillis)
            else FileInbox.forRelayTarget(folder, "owned-caller-711", clock = System::currentTimeMillis)).also {
            check(callerTargets.size < 16); callerTargets += it
        }
    fun receivingTarget(folder: InboxFolder): FileInbox = callerTarget(folder)
    fun installReceivingFolder(folder: InboxFolder): FileAreas.RelayUploadTarget = engine.sysop { _, host ->
        val target = retainHostTarget(checkNotNull(host.prepareRelayReceivingTarget(folder, "owned-host-711")))
        state.files.relayUploadTarget = { target }
        target
    }
    val state = BbsState.open(BbsStateStore(File(root,"state").also { check(it.mkdirs()) }, syncFolder = {}), authorizationNow::get)
    val settings = RelayPool.Settings(baseBackoffMs = 100,maxBackoffMs = 1000,stableMs = 100,
        connectTimeoutMs = 1000,idleTimeoutMs = 60_000,pingEveryMs = 10_000,
        verifyMsPerSecond = 10_000,verifyBurstMs = 10_000)
    private fun socket(): DatagramSocket = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(),0)).also { sockets += it }
    private fun addresses(gate: CountDownLatch?): (DatagramSocket) -> List<InetSocketAddress> = { socket ->
        try {
            if (gate != null) check(gate.await(35,TimeUnit.SECONDS)) { "owned candidate gate did not release" }
            if (direct) listOf(socket.localSocketAddress as InetSocketAddress) else emptyList()
        } finally { candidateFinished.incrementAndGet() }
    }
    private val gates = listOfNotNull(hostGate,callerGate)
    private var engineOwner: BbsEngine? = null
    val engine: BbsEngine get() = checkNotNull(engineOwner)
    val call: BbsDialer
    val area: FileAreas.Area
    val entry: FileAreas.Entry
    val board: BoardStore.Board

    init {
        try {
            relay = TestRelay(initialMode).also { ownedRelays += it }
            spy = TestRelay().also { ownedRelays += it }
            endpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(relay.uri, allowLoopbackTest = true))
            engineOwner = BbsEngine(identity,P256Dh.generateKeyPair(),state,listOf(relay.uri,spy.uri),"Fixture","Welcome",
                monotonic,addresses(hostGate),openSocket = ::socket,allowLoopback = true,poolSettings = settings,
                wall = System::currentTimeMillis,stamps = System::currentTimeMillis,selectedEndpoint = endpoint.takeIf { configured && publicRoutes == null },
                publicFileRoute = publicRoutes?.first)
            engine.start()
            val setup = engine.sysop { _, host ->
                state.files.uploadFolder = { DirectoryFolder(hostDirectory) }
                if (configured || publicRoutes != null) {
                    val target = retainHostTarget(checkNotNull(if (publicRoutes != null)
                        engine.prepareRelayReceivingTarget(DirectoryFolder(hostDirectory), "owned-host-725")
                    else host.prepareRelayReceivingTarget(DirectoryFolder(hostDirectory), "owned-host-711")))
                    state.files.relayUploadTarget = { target }
                } else state.files.relayUploadTarget = { FileAreas.RelayUploadTarget(DirectoryFolder(hostDirectory)) { hostPermit } }
                val area = host.createArea("A",false)
                host.setAreaUploads(area.id,true)
                val entry = host.share(area.id,"download.bin",source(hostSource,hostReads,firstHostRead),selectedSha(downloadBytes),"owned:source")
                Triple(area,entry,host.createBoard("B",false))
            }
            area = setup.first; entry = setup.second; board = setup.third
            call = newCaller(friend,callerGate)
        } catch (failure: Throwable) {
            try { close() } catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            throw failure
        }
    }
    fun source(file: File, reads: AtomicInteger = guestReads, first: AtomicLong = firstGuestRead): FileAreas.Source {
        val local = FileAreas.LocalFile(file)
        return object : FileAreas.Source {
            override val size: Long get() { sourceTouches.incrementAndGet(); return local.size }
            override fun read(offset: Long, into: ByteArray, length: Int): Int {
                reads.incrementAndGet(); first.compareAndSet(0,System.nanoTime())
                return local.read(offset,into,length)
            }
        }
    }
    fun newCaller(who: SoftwareIdentity = SoftwareIdentity(), gate: CountDownLatch? = null,
        pendingReceiving: Boolean = false, receivingFolder: InboxFolder? = null): BbsDialer {
        val folder = File(root,"book-${calls.size}").also { check(it.mkdirs()) }
        val book = PhoneBook.open(BbsStateStore(folder,syncFolder = {}),System::currentTimeMillis)
        return BbsDialer(who,listOf(endpoint.uri,spy.uri),"Friend",book,monotonic,addresses(gate),openSocket = ::socket,
            allowLoopback = true,poolSettings = settings,downloads = if (pendingReceiving) null else if (configured || publicRoutes != null)
                callerTarget(receivingFolder ?: DirectoryFolder(guestDirectory)) else FileInbox(DirectoryFolder(guestDirectory),
                    clock = System::currentTimeMillis,relayPermit = { guestPermit }),wall = System::currentTimeMillis,
            selectedEndpoint = endpoint.takeIf { configured && publicRoutes == null }, publicFileRoute = publicRoutes?.second).also { calls += it }
    }
    fun pool(owner: Any): RelayPool? = (selectedField(owner,"pool") as? RelayPool)?.also { observedPools.addIfAbsent(it) }
    fun rendezvous(owner: BbsDialer = call): Rendezvous? = selectedField(owner,"rendezvous") as? Rendezvous
    fun session(owner: BbsDialer = call): Session? = selectedField(owner,"meetingSession") as? Session
    fun meeting(): Any? = engine.inspect { _, _ -> (selectedField(engine,"meetings") as List<*>).firstOrNull() }
    fun hostRendezvous(): Rendezvous? = meeting()?.let { selectedField(it,"rendezvous") as Rendezvous }
    fun hostSession(): Session? = meeting()?.let { selectedField(it,"admission") as BbsDesk.Admission }?.session
    fun approve(owner: BbsDialer = call, who: SoftwareIdentity = friend, expectLive: Boolean = configured) {
        owner.dial(engine.number)
        selectedAwait(10_000,"real caller waits for approval") { owner.view.status == BbsDialer.Status.WAITING }
        if (expectLive) selectedAwait(5_000,"both real selected pool handles published") {
            pool(engine)?.selectedHandle() != null && pool(owner)?.selectedHandle() != null
        }
        engine.approve(PeerIdentity.fingerprintOf(who.publicKey),TrustStore.Length.HOUR)
    }
    fun connected(owner: BbsDialer = call) {
        selectedAwait(22_000,"actual direct or15s fallback/WELCOME") { owner.view.status == BbsDialer.Status.CONNECTED }
        assertEquals(if (direct) Rendezvous.State.DIRECT else Rendezvous.State.SLOW_LANE,checkNotNull(rendezvous(owner)).state)
    }
    fun metadata(owner: BbsDialer = call) {
        if (configured && !direct) {
            owner.listAreas()
            selectedAwait(5_000,"explicit selected area metadata") { owner.view.areas.any { it.id == area.id } }
        }
        owner.listFiles(area.id)
        selectedAwait(5_000,"explicit file metadata") { owner.view.files[area.id]?.any { it.id == entry.id } == true }
    }
    fun rewrap(event: Map<*, *>, tag: String): NostrEvent = Envelope.event(tag,
        Base64.getDecoder().decode(event["content"] as String),Bip340.newSecretKey(),System.currentTimeMillis()/1000)
    fun selectedEvents(tag: String): List<Map<*, *>> = relay.stored.filter { selectedTagOf(it) == tag }
    val hostTag: String get() = CallFrame.selectedTag(engine.topic)
    val replyTag: String get() = (selectedField(call,"call") as BbsCall).replyTag.let(CallFrame::selectedTag)
    fun replaceBusyRelay() {
        val port = relay.uri.port
        relay.close(); assertTrue("old BUSY relay retires",relay.awaitOwnedThreads())
        relay = TestRelay(port = port).also { ownedRelays += it }
        engine.networkChanged(NetworkWatch.Event.AVAILABLE)
        call.networkChanged(NetworkWatch.Event.AVAILABLE)
    }
    private fun awaitMessageEligibility(owner: BbsDialer) {
        val fingerprint = PeerIdentity.fingerprintOf((selectedField(owner,"identity") as IdentityKey).publicKey)
        selectedAwait(2_000,"exact connected friend is eligible for one rate-limited action") {
            engine.inspect { _, host ->
                host.connected().singleOrNull { it.fingerprint.contentEquals(fingerprint) }?.let {
                    monotonic() - it.lastMessageAt >= BbsHost.RATE_MS
                } == true
            }
        }
    }
    fun chatAndBoard(owner: BbsDialer = call, text: String = "still-live") {
        awaitMessageEligibility(owner)
        owner.chat(text)
        selectedAwait(5_000,"real main chat reaches host") { engine.inspect { _, host -> host.chatLog().any { it.text == text } } }
        engine.sysop { _, host -> host.sysopChat("reply-$text") }
        selectedAwait(5_000,"real main chat reaches caller") { owner.view.chat.any { it.text == "reply-$text" } }
        awaitMessageEligibility(owner)
        owner.post(board.id,text); owner.read(board.id)
        selectedAwait(5_000,"actual board post/read") { owner.view.posts[board.id]?.any { it.text == text } == true }
    }
    fun assertNoPartials() {
        selectedAwait(2000,"actual receiving cleanup precedes original no-partial assertions") {
            val owners: List<Any> = calls.toList() + listOfNotNull(engineOwner)
            owners.all { owner ->
                val snapshot = if (owner is BbsDialer) owner.receivingRetirement else (owner as BbsEngine).receivingRetirement
                val actor = selectedField(owner,"worker") as? Thread
                snapshot.cleanupKnown && !snapshot.quarantined &&
                    (actor?.isAlive == true || (snapshot.workerThreadEnded && (!snapshot.workerStarted || snapshot.workerFinalized)))
            }
        }
        assertTrue(hostDirectory.listFiles()!!.none { FileInbox.isPartial(it.name) })
        assertTrue(guestDirectory.listFiles()!!.none { FileInbox.isPartial(it.name) })
    }
    override fun close() {
        val createdEngine = engineOwner
        val workers = calls.mapNotNull { selectedField(it,"worker") as? Thread } +
            listOfNotNull(createdEngine?.let { selectedField(it,"worker") as Thread })
        val currentPools = calls.mapNotNull { pool(it) }+listOfNotNull(createdEngine?.let { pool(it) })
        val pools = (observedPools.toList()+currentPools).distinct()
        var poolThreads = emptyList<Thread>()
        var failure: Throwable? = null
        fun cleanup(action: () -> Unit) { try { action() } catch (next: Throwable) {
            val before = failure
            if (before == null) failure = next else if (before !== next) before.addSuppressed(next)
        } }
        cleanup { poolThreads = pools.flatMap { pool ->
            (selectedField(pool,"relays") as List<*>).map { selectedField(checkNotNull(it),"thread") as Thread }
        } }
        gates.forEach { it.countDown() }
        calls.forEach { owner -> cleanup { owner.close() } }
        cleanup { createdEngine?.close() }
        // These assertions occur BEFORE emergency fixture closure and remain failures even if that closure later helps.
        cleanup { assertTrue("actual actor workers retired before relay fixture close",workers.none { it.isAlive }) }
        // One shared observation budget for all actual endpoint threads, before any emergency fixture closure.
        cleanup { selectedAwait(2_000,"all owned pool endpoint threads retired and states closed") {
            poolThreads.none { it.isAlive } && pools.all { pool -> pool.status().all { it.state == RelayPool.State.CLOSED } }
        } }
        for (pool in pools) cleanup {
            assertTrue("pool marked every owned endpoint closed",pool.status().all { it.state == RelayPool.State.CLOSED })
            pool.selectedStatus()?.let { status ->
                assertEquals("selected production cleanup known",RelayPool.SelectedLifetime.RETIRED,status.lifetime)
                assertFalse("selected owner not quarantined",status.quarantined)
            }
        }
        cleanup { assertTrue("all recorded UDP sockets closed",sockets.all { it.isClosed }) }
        cleanup { selectedAwait(2000,"all owned candidate callbacks finished after gate release") { candidateFinished.get() == sockets.size } }
        cleanup { assertNoPartials() }
        ownedRelays.forEach { relay -> cleanup { relay.close() }; cleanup { assertTrue("fixture workers retired",relay.awaitOwnedThreads()) } }
        failure?.let { throw it }
    }
}

/** The actor admission/ownership boundary; defaults and existing test bodies are unchanged. */
class BbsSelectedActorTest {
    @get:Rule val temp = TemporaryFolder()

    /** Actual authorized selected UPLOAD begin; the test owns and always releases the slow folder. */
    @Test(timeout = 45_000) fun ordinaryActorInspectionProgressesWhileSelectedReceivingBeginIsHeld() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val beginReturned = CountDownLatch(1)
            val actionDone = CountDownLatch(1)
            val inspected = AtomicInteger()
            var actionFailure: Throwable? = null
            var primary: Throwable? = null
            var observer: Thread? = null
            try {
                f.approve(); f.connected(); f.metadata()
                val actual = DirectoryFolder(f.hostDirectory)
                val held = object : InboxFolder by actual, RelayPublicationFolder by actual {
                    override fun createPartial(name: String): InboxFolder.Partial? {
                        entered.countDown()
                        try {
                            check(release.await(10,TimeUnit.SECONDS)) { "owned receiving begin gate did not release" }
                        } finally { beginReturned.countDown() }
                        return actual.createPartial(name)
                    }
                }
                f.engine.sysop { _, host ->
                    val target = f.retainHostTarget(checkNotNull(host.prepareRelayReceivingTarget(held, "held-begin-711")))
                    f.state.files.relayUploadTarget = { target }
                }
                f.call.upload(f.area.id,"held-begin.bin",f.source(f.guestSource),selectedSha(f.uploadBytes))
                assertTrue("actual selected receiving folder begin entered",entered.await(5,TimeUnit.SECONDS))
                observer = Thread({
                    try { f.engine.inspect { _, _ -> inspected.incrementAndGet() } }
                    catch (failure: Throwable) { actionFailure = failure }
                    finally { actionDone.countDown() }
                },"bbs-held-receive-inspection").also { it.start() }
                // Accept either successful execution or actual queued admission, never mere thread creation.
                val actions = selectedField(f.engine,"actions") as ConcurrentLinkedQueue<*>
                selectedAwait(1000,"ordinary inspection actually admitted or completed") {
                    actionDone.count == 0L || actions.isNotEmpty()
                }
                val progressed = actionDone.await(750,TimeUnit.MILLISECONDS)
                assertEquals("receiving operation still held at response observation",1L,beginReturned.count)
                actionFailure?.let { throw it }
                assertTrue("ordinary actor inspection must progress while selected receiving begin is held",progressed)
                assertEquals("exact ordinary actor callback executed once",1,inspected.get())
            } catch (failure: Throwable) { primary = failure }
            finally {
                // Release before joining/closing: an intended responsiveness red cannot strand the actor.
                release.countDown()
                try {
                    observer?.join(3000)
                    assertFalse("owned inspection caller retired after receiving gate release",observer?.isAlive == true)
                    actionFailure?.let { throw it }
                } catch (cleanup: Throwable) {
                    val before = primary
                    if (before == null) primary = cleanup else if (before !== cleanup) before.addSuppressed(cleanup)
                }
            }
            primary?.let { throw it }
        }
    }

    @Test(timeout = 20_000) fun capabilityProgressesWhileBothCandidateLookupsAreHeld() {
        val host = CountDownLatch(1); val caller = CountDownLatch(1)
        SelectedActorsFixture(temp.newFolder(),hostGate = host,callerGate = caller).use { f ->
            try {
                val touches = f.sourceTouches.get()
                f.approve()
                selectedAwait(5_000,"capability exchange while both own candidate callbacks held") {
                    f.selectedEvents(f.hostTag).size >= 2 && f.selectedEvents(f.replyTag).size >= 2
                }
                assertEquals(0,f.candidateFinished.get())
                assertEquals(BbsDialer.Status.CONNECTING,f.call.view.status)
                assertTrue(f.call.view.areas.isEmpty())
                assertEquals(0,f.hostReads.get()); assertEquals(0,f.guestReads.get())
                assertEquals("no eager file source attribute access",touches,f.sourceTouches.get())
                assertFalse(selectedField(checkNotNull(f.rendezvous()),"fileChildCreated") as Boolean)
            } finally { host.countDown(); caller.countDown() }
        }
    }

    @Test(timeout = 45_000) fun configuredWithoutLiveHandleAtApprovalCannotRebindLater() {
        SelectedActorsFixture(temp.newFolder(),initialMode = TestRelay.Mode.BUSY).use { f ->
            f.approve(expectLive = false); f.connected()
            assertNull(f.call.view.relayFileLimit)
            assertEquals(RelayFileRoute.ENDED,f.call.view.relayFileRoute)
            f.replaceBusyRelay()
            selectedAwait(5_000,"new real connection comes live but old meeting cannot rebind") {
                f.pool(f.engine)?.selectedHandle() != null && f.pool(f.call)?.selectedHandle() != null
            }
            f.call.listAreas()
            selectedAwait(5_000,"explicit unavailable refusal visible") { f.call.view.relayFileRefusal == "relay-unavailable" }
            assertEquals(RelayFileRoute.ENDED,f.call.view.relayFileRoute)
            assertTrue(f.call.view.areas.isEmpty())
            assertEquals(0,f.hostReads.get()); assertEquals(0,f.guestReads.get())
            f.chatAndBoard()
        }
    }

    @Test(timeout = 20_000) fun selectedHandoffHasOneGlobal64BudgetAndOrdinaryActionsProgress() {
        val candidates = CountDownLatch(1)
        SelectedActorsFixture(temp.newFolder(),hostGate = candidates,callerGate = candidates).use { f ->
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            var actionFailure: Throwable? = null
            var blocker: Thread? = null
            try {
                f.approve()
                selectedAwait(5_000,"real selected offer recorded") { f.selectedEvents(f.hostTag).isNotEmpty() }
                val captured = f.selectedEvents(f.hostTag).first()
                blocker = Thread {
                    try { f.engine.sysop { _, _ -> entered.countDown(); check(release.await(4,TimeUnit.SECONDS)); Unit } }
                    catch (failure: Throwable) { actionFailure = failure }
                }.also { it.start() }
                assertTrue(entered.await(2,TimeUnit.SECONDS))
                repeat(80) { f.relay.unsolicited("bbs-selected-in",f.rewrap(captured,f.hostTag).toMap()) }
                val count = selectedField(f.engine,"selectedCount") as AtomicInteger
                val dropped = selectedField(f.engine,"selectedDropped") as AtomicLong
                selectedAwait(3000,"bounded selected admission saturates") { dropped.get() > 0 }
                assertEquals(64,count.get())
                assertTrue((selectedField(f.engine,"selectedInbox") as ConcurrentLinkedQueue<*>).size <= 64)
                release.countDown(); blocker.join(3000)
                assertFalse("test blocker retired",blocker.isAlive)
                actionFailure?.let { throw it }
                assertTrue(f.engine.inspect { _, _ -> true })
                selectedAwait(3000,"bounded actor drains unopened selected work") { count.get() == 0 }
                assertTrue("actor-wide inner allowance never exceeds8 even after retained work",f.engine.inspect { _, _ ->
                    (selectedField(f.engine,"selectedRemaining") as Int) in 0..8
                })
            } finally { release.countDown(); candidates.countDown(); blocker?.join(3000) }
        }
    }

    @Test(timeout = 40_000) fun stalePoolGenerationOrCallCannotReachReplacementFiles() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected(); f.metadata()
            val old = checkNotNull(f.hostRendezvous())
            val cipher = f.selectedEvents(f.hostTag).first()
            f.relay.dropAll()
            f.engine.networkChanged(NetworkWatch.Event.AVAILABLE); f.call.networkChanged(NetworkWatch.Event.AVAILABLE)
            selectedAwait(5000,"old exact handle retires optional route") { f.call.view.relayFileRoute == RelayFileRoute.ENDED }
            selectedAwait(5000,"new generation live") { f.pool(f.engine)?.selectedHandle() != null }
            val beforeRefused = old.selectedRefused
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            var blockerFailure: Throwable? = null
            val blocker = Thread {
                try { f.engine.sysop { _, _ -> entered.countDown(); check(release.await(3,TimeUnit.SECONDS)); Unit } }
                catch (failure: Throwable) { blockerFailure = failure }
            }.also { it.start() }
            try {
                assertTrue(entered.await(2,TimeUnit.SECONDS))
                f.relay.unsolicited("bbs-selected-in",f.rewrap(cipher,f.hostTag).toMap())
                val count = selectedField(f.engine,"selectedCount") as AtomicInteger
                selectedAwait(2000,"stale genuine ciphertext actually queued at actor") { count.get() > 0 }
                release.countDown(); blocker.join(2000)
                blockerFailure?.let { throw it }
                selectedAwait(2000,"stale actor record consumed unopened") { count.get() == 0 }
                assertTrue(f.engine.inspect { _, _ -> true })
            } finally { release.countDown(); blocker.join(2000) }
            assertSame(old,f.hostRendezvous())
            assertEquals("new-origin ciphertext never dispatched to retired pinned Rv",beforeRefused,old.selectedRefused)
            assertEquals(0,f.hostReads.get())
            f.chatAndBoard()
        }
    }

    @Test(timeout = 60_000) fun replacementMeetingRetiresOnlyOldSelectedFileWork() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected(); f.metadata()
            f.call.download(f.entry.id)
            selectedAwait(5000,"old selected download in progress") { f.hostReads.get() > 0 }
            val oldMeeting = checkNotNull(f.meeting())
            val oldSession = (selectedField(oldMeeting,"admission") as BbsDesk.Admission).session
            val oldRendezvous = selectedField(oldMeeting,"rendezvous") as Rendezvous
            val oldSocket = selectedField(oldMeeting,"socket") as DatagramSocket
            val oldChannel = selectedField(oldMeeting,"channel") as BbsHost.Channel
            val replacement = f.newCaller(f.friend)
            replacement.dial(f.engine.number)
            selectedAwait(25_000,"approved same key meets through its real replacement call") { replacement.view.status == BbsDialer.Status.CONNECTED }
            f.engine.sysop { _, host ->
                val before = host.fileRouteDispositions(PeerIdentity.fingerprintOf(f.friend.publicKey),oldChannel)
                host.receiveFileControl(PeerIdentity.fingerprintOf(f.friend.publicKey),oldChannel,
                    SessionProtocol.encode(SessionProtocol.AREAS_GET))
                assertEquals(before,host.fileRouteDispositions(PeerIdentity.fingerprintOf(f.friend.publicKey),oldChannel))
            }
            f.chatAndBoard(replacement,"replacement-live")
            selectedAwait(5000,"exact old host meeting and owned session/socket retire without replacing new owner") {
                f.engine.inspect { _, _ ->
                    (selectedField(f.engine,"meetings") as List<*>).none { it === oldMeeting } &&
                        oldSession.closed && oldRendezvous.state == Rendezvous.State.ENDED && oldSocket.isClosed
                }
            }
            assertEquals(1,f.engine.inspect { _, host -> host.connected().size })
            // Fixture cleanup only: reconnect closes the old host Channel without promising an immediate remote BYE.
            f.call.hangUp()
            assertEquals(BbsDialer.Status.ENDED,f.call.view.status)
            f.assertNoPartials()
            assertEquals(BbsDialer.Status.CONNECTED,replacement.view.status)
            assertEquals(1,f.engine.inspect { _, host -> host.connected().size })
        }
    }

    @Test(timeout = 20_000) fun selectedAndOrdinaryEnvelopesCannotCrossActorDispatch() {
        val gate = CountDownLatch(1)
        SelectedActorsFixture(temp.newFolder(),hostGate = gate,callerGate = gate).use { f ->
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            var blocker: Thread? = null
            var blockerFailure: Throwable? = null
            try {
                f.approve()
                selectedAwait(5000,"actual capability exchange complete before adversarial route copies") {
                    f.selectedEvents(f.hostTag).size >= 2 && f.selectedEvents(f.replyTag).size >= 2
                }
                val session = checkNotNull(f.hostSession())
                val before = session.rejected
                val selected = f.selectedEvents(f.hostTag).first()
                val hostKeys = selectedField(f.engine,"sealKeys") as DhKeyPair
                val selectedFrame = CallFrame.decode(checkNotNull(Sealed.open(hostKeys,
                    Base64.getDecoder().decode(selected["content"] as String),CallFrame.TO_BBS))) as CallFrame.SelectedAfter
                // Genuine Session bytes, different authenticated outer route; never open/modify Session on this test thread.
                val legacySealed = Sealed.seal(hostKeys.public,CallFrame.encode(CallFrame.After(selectedFrame.callId,selectedFrame.packet)),CallFrame.TO_BBS)
                val legacyAsSelected = Envelope.event(f.hostTag,legacySealed,Bip340.newSecretKey(),System.currentTimeMillis()/1000)
                blocker = Thread {
                    try { f.engine.sysop { _, _ -> entered.countDown(); check(release.await(3,TimeUnit.SECONDS)); Unit } }
                    catch (failure: Throwable) { blockerFailure = failure }
                }.also { it.start() }
                assertTrue(entered.await(2,TimeUnit.SECONDS))
                f.relay.unsolicited(BbsEngine.SUBSCRIPTION,f.rewrap(selected,f.engine.topic).toMap())
                f.relay.unsolicited("bbs-selected-in",legacyAsSelected.toMap())
                val count = selectedField(f.engine,"selectedCount") as AtomicInteger
                val ordinary = selectedField(f.engine,"inbox") as ConcurrentLinkedQueue<*>
                selectedAwait(2000,"both valid signed wrong-route packets really reached the actor") { count.get() > 0 && ordinary.isNotEmpty() }
                release.countDown(); blocker.join(2000)
                blockerFailure?.let { throw it }
                selectedAwait(2000,"actor actually consumed both wrong routes") { count.get() == 0 && ordinary.isEmpty() }
                assertTrue(f.engine.inspect { _, _ -> true })
                assertEquals(before,session.rejected)
                assertFalse(selectedField(checkNotNull(f.hostRendezvous()),"fileChildCreated") as Boolean)
                assertEquals(0,f.hostReads.get())
            } finally { release.countDown(); gate.countDown(); blocker?.join(2000) }
        }
    }

    @Test(timeout = 45_000) fun slowModeIsLatchedBeforeWelcomeAndMetadataIsExplicit() {
        val callerGate = CountDownLatch(1)
        SelectedActorsFixture(temp.newFolder(),callerGate = callerGate).use { f ->
            try {
                f.approve()
                selectedAwait(22_000,"host actual15s SLOW and caller genuinely rejects early WELCOME before lane exists") {
                    f.hostRendezvous()?.state == Rendezvous.State.SLOW_LANE &&
                        f.engine.inspect { _, host -> host.connected().size == 1 } &&
                        f.rendezvous()?.let { it.state == Rendezvous.State.EXCHANGING && it.refused > 0 } == true
                }
                assertNull("caller main lane not constructed",selectedField(checkNotNull(f.rendezvous()),"lane"))
                val hostSession = checkNotNull(f.hostSession())
                val sentField = Session::class.java.getDeclaredField("sent").also { it.isAccessible = true }
                val before = sentField.getLong(hostSession)
                assertEquals(BbsDialer.Status.CONNECTING,f.call.view.status)
                callerGate.countDown()
                f.connected()
                assertTrue("fresh sealed WELCOME/ACK traffic followed early consumed packet",sentField.getLong(hostSession) > before)
                assertTrue("SLOW latched before WELCOME area parsing",f.call.view.areas.isEmpty())
                assertEquals(RelayFileRoute.READY,f.call.view.relayFileRoute)
                assertEquals(65_536L,f.call.view.relayFileLimit)
                assertEquals(0,f.hostReads.get()); assertEquals(0,f.guestReads.get())
                f.metadata()
                assertEquals(RelayFileRoute.READY,f.call.view.relayFileRoute)
            } finally { callerGate.countDown() }
        }
    }

    @Test(timeout = 50_000) fun operationalSelectedFailureKeepsMainAndOtherFriendsAlive() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.engine.setLimit(2)
            f.approve(); f.connected(); f.metadata()
            val secondId = SoftwareIdentity(); val second = f.newCaller(secondId)
            f.approve(second,secondId); f.connected(second)
            f.call.download(f.entry.id)
            selectedAwait(5000,"actual selected work active") { f.hostReads.get() > 0 }
            f.relay.dropAll()
            f.engine.networkChanged(NetworkWatch.Event.AVAILABLE); f.call.networkChanged(NetworkWatch.Event.AVAILABLE)
            selectedAwait(5000,"file failure is terminal and visible") { f.call.view.relayFileRoute == RelayFileRoute.ENDED }
            assertEquals(BbsDialer.Status.CONNECTED,f.call.view.status)
            assertEquals(2,f.engine.inspect { _, host -> host.connected().size })
            f.chatAndBoard(f.call,"same-live"); f.chatAndBoard(second,"other-live")
            selectedAwait(5000,"own partial cleaned") { f.guestDirectory.listFiles()!!.none { FileInbox.isPartial(it.name) } }
            assertTrue(f.call.view.saved.isEmpty())
        }
    }

    @Test(timeout = 65_000) fun mainChatCannotReviveExpiredSelectedChild() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected(); f.metadata()
            val until = System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(31_500)
            var count = 0
            while (System.nanoTime() < until) {
                f.call.chat("main-${count++}")
                Thread.sleep(250)
            }
            selectedAwait(5000,"selected child expires despite genuine main receives") { f.call.view.relayFileRoute == RelayFileRoute.ENDED }
            f.call.download(f.entry.id)
            selectedAwait(5000,"new selected request honestly refused") { f.call.view.relayFileRefusal != null }
            assertEquals(0,f.hostReads.get())
            f.chatAndBoard()
        }
    }

    @Test(timeout = 20_000) fun shutdownClearsSelectedWorkAndEveryOwnedResourceRetires() {
        val gate = CountDownLatch(1)
        SelectedActorsFixture(temp.newFolder(),hostGate = gate,callerGate = gate).use { f ->
            try {
                f.approve()
                selectedAwait(5000,"capability queued before close") { f.selectedEvents(f.hostTag).isNotEmpty() }
                val pools = listOfNotNull(f.pool(f.call),f.pool(f.engine))
                f.call.close(); f.engine.close()
                val retirementDeadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(2)
                pools.forEach { pool ->
                    val remaining = TimeUnit.NANOSECONDS.toMillis(retirementDeadline-System.nanoTime()).coerceIn(0,2000)
                    val retirement = checkNotNull(pool.awaitSelectedRetirement(remaining))
                    assertEquals(RelayPool.SelectedLifetime.RETIRED,retirement.lifetime)
                    assertFalse("selected owner not quarantined",retirement.quarantined)
                }
                assertNull(selectedField(f.call,"poolOwner")); assertNull(selectedField(f.engine,"poolOwner"))
                assertEquals(0,(selectedField(f.call,"selectedCount") as AtomicInteger).get())
                assertEquals(0,(selectedField(f.engine,"selectedCount") as AtomicInteger).get())
                assertTrue(checkNotNull(f.session()).closed)
                assertTrue(f.sockets.all { it.isClosed })
            } finally { gate.countDown() }
        }
    }

    @Test(timeout = 40_000) fun permissionAndApprovalRevocationPrecedeLaterSelectedWork() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected(); f.metadata()
            f.hostPermit = null
            f.call.upload(f.area.id,"refused.bin",f.source(f.guestSource),selectedSha(f.uploadBytes))
            selectedAwait(5000,"revoked controlled target refuses without source IO") {
                f.call.view.relayFileDispositions.values.any { it.result == RelayFileDisposition.Result.FAILED }
            }
            assertEquals(0,f.guestReads.get())
            assertFalse(File(f.hostDirectory,"refused.bin").exists())
            f.chatAndBoard()
            f.engine.revoke(PeerIdentity.fingerprintOf(f.friend.publicKey))
            selectedAwait(5000,"ordinary revoke still closes main call") { f.call.view.status == BbsDialer.Status.ENDED }
            f.assertNoPartials()
        }
    }

    @Test(timeout = 40_000) fun terminalFileStatusRemainsHonestAcrossCallEnd() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected(); f.metadata()
            f.call.download(f.entry.id)
            selectedAwait(5000,"download not merely metadata") { f.hostReads.get() > 0 }
            f.call.hangUp()
            assertEquals(BbsDialer.Status.ENDED,f.call.view.status)
            assertTrue(f.call.view.saved.isEmpty())
            assertTrue(f.call.view.relayFileDispositions.values.any {
                it.result == RelayFileDisposition.Result.FAILED || it.result == RelayFileDisposition.Result.UNCONFIRMED
            })
            assertFalse(f.call.view.relayFileDispositions.values.any {
                it.result == RelayFileDisposition.Result.SAVED_LOCAL || it.result == RelayFileDisposition.Result.SAVED_REMOTE
            })
            f.assertNoPartials()
        }
    }

    @Test(timeout = 40_000) fun selectedApprovalObservationDoesNotEraseMainTimeUp() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected(); f.metadata()
            assertTrue(f.engine.inspect { _, _ -> !f.state.trust.approvalOver(PeerIdentity.fingerprintOf(f.friend.publicKey)) })
            f.authorizationNow.addAndGet(TrustStore.Length.HOUR.ms)
            selectedAwait(5000,"original time-up BYE rather than erased approval or30s link death") {
                f.call.view.status == BbsDialer.Status.ENDED
            }
            assertEquals(BbsDialer.Ending.TIME_UP,f.call.view.ending)
            assertTrue("selected observation did not erase authority before Host.tick",f.engine.inspect { _, _ -> f.state.trust.devices().any {
                it.fingerprint == NostrEvent.hex(PeerIdentity.fingerprintOf(f.friend.publicKey)) && it.length == TrustStore.Length.HOUR
            } })
        }
    }
}
