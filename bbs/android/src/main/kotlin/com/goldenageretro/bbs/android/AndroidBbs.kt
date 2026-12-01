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

package com.goldenageretro.bbs.android

import android.content.Context
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.PickedUpload
import com.goldenageretro.bbs.SteadyClock
import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.net.DirectConnection
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.URI

/**
 * Release-mode gate for mutable test hooks (GA-IND-015): ensures test-only factories, fixture relays, and
 * synthetic audio sources are strictly ignored when `ApplicationInfo.FLAG_DEBUGGABLE` is clear (release builds).
 */
internal object DebugHookGuard {
    fun isDebuggable(flags: Int): Boolean = (flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun isDebuggable(context: Context): Boolean = runCatching {
        isDebuggable(context.applicationInfo.flags)
    }.getOrDefault(false)
}

/** The BBS's Android parts that are not the service: its storage folder, this device's addresses, its relays. */
object AndroidBbs {
    /** Goldenage is in front (set by its activity); the in-game notice is posted only when it is not (INV-296). */
    @Volatile var inFront = false

    /** The extra a notice's tap carries so Goldenage opens its BBS page. */
    const val EXTRA_OPEN = "com.goldenageretro.bbs.OPEN"
    const val OPEN_BBS = "bbs"

    /** The public relays the first call travels through (the three proven in the live relay tests, baseline 64). */
    val RELAYS: List<URI> = listOf(URI("wss://relay.damus.io/"), URI("wss://nos.lol/"), URI("wss://relay.primal.net/"))

    /**
     * The clock every BBS timer, wait and rate limit runs on (IMPLEMENTATION-BASELINE-530; INV-222, INV-322): Android's
     * monotonic clock, counting deep sleep, which no one can set. The wall clock is used only for relay event times.
     */
    val elapsed: () -> Long = SystemClock::elapsedRealtime

    /**
     * The clock times kept and shown run on (approvals, declines, missed calls, voice messages, posts, chat, partial-file
     * ages): one per process, never going back, and kept at or above the state's saved mark ([BbsState.highWater]).
     */
    val steady = SteadyClock(System::currentTimeMillis, SystemClock::elapsedRealtime)

    /**
     * The engine as the BBS runs it for real: this device's [identity], a fresh sealing key for this time on (callers
     * seal to the announced one), the durable state, the public relays and this device's addresses.
     */
    fun engine(context: Context, identity: IdentityKey): BbsEngine = synchronized(lock) {
        val saved = state(context)
        val fixture = fixtureRelay.takeIf { DebugHookGuard.isDebuggable(context) }
        val endpoint = fixture?.endpoint ?: if (relaySettingsWaiting()) null else saved.relayEndpointForNewActor()
        refreshReceiving()
        val automatic = fixture == null && endpoint == null && saved.relayPolicy().draft.isEmpty()
        val lease = if (endpoint != null || automatic) hostReceivingSlot.reserve() else null
        // A construction failure retains its reservation: absence of an owner reference is not cleanup proof.
        val made = BbsEngine(identity, P256Dh.generateKeyPair(), saved, fixture?.relays ?: RELAYS, context.getString(R.string.bbs_default_name),
            context.getString(R.string.bbs_default_welcome), elapsed,
            candidates = { socket -> if (fixture != null) {
                if (fixture.direct) listOf(InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), socket.localPort)) else emptyList()
            } else candidates(socket, LocalNetworkAccess.allowed(context)) },
            allowLoopback = fixture != null,
            wall = System::currentTimeMillis, stamps = steady, selectedEndpoint = endpoint,
            publicFileRoute = if (automatic) ({ PublicBbsFileRoute(host = true) }) else null,
                onTransportHealth = { health, relays ->
                    android.util.Log.i("GoldenAgeBbsLink", "host $health relays=$relays")
                })
        if (endpoint != null || automatic) {
            if (lease != null) {
                val receiving = HostReceiving(context.applicationContext, made, saved)
                hostReceivingSlot.bind(lease, made, { made.receivingRetirement }, receiving::revoke)
                hostReceiving = receiving
                saved.files.relayUploadTarget = receiving.lookup
            } else saved.files.relayUploadTarget = { null }
        }
        made
    }

    private class FixtureRelay(val relays: List<URI>, val endpoint: com.goldenageretro.peer.meet.RelayFileCapability.Endpoint,
        val beforeResolve: () -> Unit, val beforeCallStart: () -> Unit, val direct: Boolean)
    @Volatile private var fixtureRelay: FixtureRelay? = null

    /** Only an existing isolated storage lease may redirect the real constructors to a local test relay. */
    internal fun useRelayForTesting(relays: List<URI>, endpoint: com.goldenageretro.peer.meet.RelayFileCapability.Endpoint,
        beforeResolve: () -> Unit, beforeCallStart: () -> Unit, direct: Boolean): () -> Unit = synchronized(lock) {
        check(testingStorageOwner != null && BbsService.current == null && call == null && noReceivingOwners())
        check(fixtureRelay == null && relays.isNotEmpty() && relays.all { it == endpoint.uri })
        val fixture = FixtureRelay(relays.toList(), endpoint, beforeResolve, beforeCallStart, direct)
        fixtureRelay = fixture
        return@synchronized {
            synchronized(lock) {
                check(fixtureRelay === fixture && BbsService.current == null && call == null && noReceivingOwners())
                fixtureRelay = null
            }
        }
    }

    private val hostReceivingSlot = BbsReceivingSlot()
    private val callerReceivingSlot = BbsReceivingSlot()
    private var hostReceiving: HostReceiving? = null
    private class CallerReceiving(val owner: BbsDialer, val inbox: com.goldenageretro.bbs.FileInbox?,
        val selected: Boolean, val unavailable: Boolean, var revoked: Boolean = false)
    @Volatile private var callerReceiving: CallerReceiving? = null

    private class HostReceiving(context: Context, val engine: BbsEngine, val saved: BbsState) {
        private val resolve: (android.net.Uri, String) -> com.goldenageretro.bbs.DirectoryFolder? =
            context.applicationContext.let { app -> { uri, name -> ownedUploadFolder(app, uri, name) as? com.goldenageretro.bbs.DirectoryFolder } }
        var root: String? = saved.folder
        private val beforeResolve = fixtureRelay.takeIf { DebugHookGuard.isDebuggable(context) }?.beforeResolve
        @Volatile private var retired = false
        private val targets = linkedMapOf<String, Pair<String, com.goldenageretro.bbs.FileAreas.RelayUploadTarget>>()
        val lookup: (com.goldenageretro.bbs.FileAreas.Area) -> com.goldenageretro.bbs.FileAreas.RelayUploadTarget? = lookup@ { area ->
            if (retired) return@lookup null
            val fixedRoot = root ?: return@lookup null
            val uri = fixedRoot.toUri()
            if (!area.acceptsUploads || !OwnedBbsStorage.isOwned(uri)) return@lookup null
            val previous = targets[area.id]
            if (previous != null && previous.first == area.name && previous.second.permit() != null)
                return@lookup previous.second
            previous?.second?.revokeRelayTarget()
            targets.remove(area.id)
            // The cache is bounded even if areas are repeatedly removed and created during a call.
            val valid = saved.files.all().map { it.id }.toSet()
            targets.keys.filter { it !in valid }.forEach { targets.remove(it)?.second?.revokeRelayTarget() }
            if (targets.size >= com.goldenageretro.bbs.FileAreas.MAX_AREAS) return@lookup null
            var target: com.goldenageretro.bbs.FileAreas.RelayUploadTarget? = null
            val name = area.name
            val folder = DirectoryRelayInboxFolder(
                { beforeResolve?.invoke(); resolve(uri, name) },
                { !retired && target?.permit?.invoke() != null })
            target = engine.prepareRelayReceivingTarget(folder, "Goldenage BBS uploads")
            target?.also { targets[area.id] = name to it }
        }
        fun revoke() { retired = true }
        fun changeRoot(next: String?) {
            if (root == next) return
            targets.values.forEach { it.second.revokeRelayTarget() }
            targets.clear()
            // Setter revokes exact old registry authority before the new root is exposed.
            saved.files.relayUploadTarget = { null }
            root = next
            saved.files.relayUploadTarget = lookup
        }
    }

    /** Called under existing Android state authority, never from the BBS actor. */
    private fun refreshReceiving() {
        hostReceivingSlot.retireFinalizedOtherThan(BbsService.current)
        callerReceivingSlot.refresh()
        val old = hostReceiving
        if (old != null && old.engine !== BbsService.current && old.engine.relaySettingsOwnerEnded && hostReceivingSlot.isEmpty()) {
            if (old.saved.files.relayUploadTarget === old.lookup) old.saved.files.relayUploadTarget = { null }
            hostReceiving = null
        }
    }

    private fun noReceivingOwners(): Boolean {
        refreshReceiving()
        return hostReceivingSlot.isEmpty() && callerReceivingSlot.isEmpty()
    }

    /** Selected calls never acquire a second target after a folder change. */
    fun callerReceivingUnavailable(owner: BbsDialer): Boolean =
        callerReceiving?.takeIf { it.owner === owner }?.let { it.selected && owner.view.effectiveLane != com.goldenageretro.peer.meet.Rendezvous.State.DIRECT &&
            (it.unavailable || it.revoked) } == true

    /**
     * Held while the BBS turns on and while Settings changes the saved state with the BBS off, so the running engine
     * and Settings never write the state at the same time and an older copy never overwrites a newer one (INV-283).
     * Turning off and a refused turn-on never take it: a screen may hold it while it waits for the BBS's worker, and
     * Android's main thread never waits for that (INV-885).
     */
    val lock = Any()
    @Volatile private var shared: BbsState? = null
    enum class RelayEditResult { ACCEPTED, TOO_LARGE, INVALID_TEXT, INVALID_PERMISSION, UNAVAILABLE }
    private class PendingRelayEdit(val owner: BbsState, val edit: BbsState.RelayEdit, val at: Long)
    private class SubmittedRelayEdit(val pending: PendingRelayEdit, val engine: BbsEngine,
        val receipt: BbsEngine.RelaySaveReceipt)
    private val relaySaves = Any()
    private var pendingRelayEdit: PendingRelayEdit? = null
    private var submittedRelayEdit: SubmittedRelayEdit? = null
    private const val RELAY_EDIT_PAUSE_MS = 600L

    /** Real UI event, before delay: cached state only, bounded local reservation, never storage or an actor wait. */
    fun editRelayPolicy(draft: String, consent: BbsState.RelayConsent): RelayEditResult = synchronized(relaySaves) {
        val owner = BbsService.current?.state ?: shared ?: return@synchronized RelayEditResult.UNAVAILABLE
        when (val reserved = owner.reserveRelayEdit(draft, consent)) {
            is BbsState.RelayEditRequest.Reserved -> {
                pendingRelayEdit = PendingRelayEdit(owner, reserved.edit, elapsed())
                RelayEditResult.ACCEPTED
            }
            BbsState.RelayEditRequest.TooLarge -> RelayEditResult.TOO_LARGE
            BbsState.RelayEditRequest.InvalidText -> RelayEditResult.INVALID_TEXT
            BbsState.RelayEditRequest.InvalidPermission -> RelayEditResult.INVALID_PERMISSION
        }
    }

    /** Persistence status of the latest process-local name/welcome reservation. */
    enum class NameEditWrite { PENDING, SAVED, NOT_SAVED, FAILED }
    /** Raw latest text bound to exactly the BBS state that received the edit. */
    class NameEdit internal constructor(internal val owner: BbsState, val name: String, val welcome: String) {
        internal var ready = false
    }
    /** UI snapshot; an old completion cannot report a newer edit as saved. */
    data class NameEditView(val edit: NameEdit, val write: NameEditWrite)
    private var nameEdit: NameEditView? = null
    // An actor that already claimed a timed-out rename may still be writing this shared state.
    private var uncertainNameOwner: BbsEngine? = null

    /** Capture typing before any cancellable delay; the existing foreground retry owns its eventual write. */
    fun editName(name: String, welcome: String): NameEdit? = synchronized(relaySaves) {
        val owner = BbsService.current?.state ?: shared ?: return@synchronized null
        NameEdit(owner, name, welcome).also { nameEdit = NameEditView(it, NameEditWrite.PENDING) }
    }

    /** Debounce completion or editor disposal only releases the exact latest reservation; neither does I/O. */
    fun readyNameEdit(edit: NameEdit) = synchronized(relaySaves) {
        if (nameEdit?.edit === edit) edit.ready = true
    }

    /** Pending and refused raw text belongs to its original state, never to a replacement storage lease. */
    fun nameEditForUi(): NameEditView? = synchronized(relaySaves) {
        nameEdit?.takeIf { it.edit.owner === (BbsService.current?.state ?: shared) }
    }

    private fun noNameSaves() = synchronized(relaySaves) {
        uncertainNameOwner == null && nameEdit?.write !in setOf(NameEditWrite.PENDING, NameEditWrite.FAILED)
    }

    /** Called with the existing state lock, on the existing foreground IO retry; no parallel writer is created. */
    private fun drainNameEdit(engine: BbsEngine?, state: BbsState): Boolean {
        val uncertain = uncertainNameOwner
        if (uncertain != null) {
            if (uncertain !== engine) {
                if (!uncertain.stopped) return false
            } else try {
                // This FIFO read passes a rename still claimed by this same actor before another write is admitted.
                uncertain.inspect { _, _ -> Unit }
            } catch (_: IllegalStateException) { return false }
                catch (_: java.util.concurrent.TimeoutException) { return false }
            uncertainNameOwner = null
        }
        val pending = synchronized(relaySaves) {
            nameEdit?.takeIf { it.edit.ready && it.write in setOf(NameEditWrite.PENDING, NameEditWrite.FAILED) }
        } ?: return true
        val edit = pending.edit
        if (edit.owner !== state) return false
        val result = try {
            val saved = if (engine != null) engine.rename(edit.name, edit.welcome)
                else state.rename(edit.name, edit.welcome).also { if (it) state.persist() }
            if (saved) NameEditWrite.SAVED else NameEditWrite.NOT_SAVED
        } catch (_: BbsEngine.ActionStillRunning) {
            uncertainNameOwner = engine
            return false
        } catch (_: BbsEngine.BbsOff) { NameEditWrite.FAILED }
            catch (_: java.util.concurrent.TimeoutException) { NameEditWrite.FAILED }
            catch (_: java.io.IOException) { NameEditWrite.FAILED }
            catch (failed: java.util.concurrent.ExecutionException) {
                if (failed.cause is java.io.IOException) NameEditWrite.FAILED else throw failed
            }
        synchronized(relaySaves) {
            if (nameEdit?.edit === edit) nameEdit = NameEditView(edit, result)
        }
        return true
    }

    /** Ordinary editor read of only the tiny synchronized policy snapshot; no I/O or actor wait on the UI thread. */
    fun relayPolicyForUi(): BbsState.RelayPolicy? = (BbsService.current?.state ?: shared)?.relayPolicy()

    /** No owner can be replaced by a test lease while a real settings write still belongs to it. */
    private fun noRelaySaves() = synchronized(relaySaves) { pendingRelayEdit == null && submittedRelayEdit == null }

    private fun relaySettingsWaiting(): Boolean = synchronized(relaySaves) {
        submittedRelayEdit?.let { !it.receipt.isDone ||
            (BbsService.current !== it.engine || !it.engine.isOn || it.engine.relaySettingsOwnerFinalized) && !it.engine.relaySettingsOwnerEnded } == true
    }

    private enum class RelayDrain { IDLE, ATTEMPTED, UNKNOWN }

    /** Called by the existing foreground retry loop. One accepted receipt plus one coalesced newer edit at most. */
    private fun drainRelayEdit(engine: BbsEngine?, state: BbsState): RelayDrain {
        val submitted = synchronized(relaySaves) { submittedRelayEdit }
        if (submitted != null) {
            if (!submitted.receipt.isDone ||
                (engine !== submitted.engine || !submitted.engine.isOn || submitted.engine.relaySettingsOwnerFinalized) && !submitted.engine.relaySettingsOwnerEnded)
                return RelayDrain.UNKNOWN
            var retry = false
            try { submitted.receipt.result() }
            catch (failure: java.util.concurrent.ExecutionException) {
                when (val cause = failure.cause) {
                    is java.io.IOException, is BbsEngine.RelaySaveRejected -> retry = true
                    is Error -> throw cause
                    is RuntimeException -> throw cause
                    else -> throw failure
                }
            }
            synchronized(relaySaves) {
                if (submittedRelayEdit === submitted) {
                    submittedRelayEdit = null
                    if (retry && pendingRelayEdit == null) pendingRelayEdit = PendingRelayEdit(
                        submitted.pending.owner, submitted.pending.edit, elapsed())
                }
            }
        }
        val pending = synchronized(relaySaves) {
            val next = pendingRelayEdit ?: return@synchronized null
            if (elapsed() - next.at < RELAY_EDIT_PAUSE_MS) null else next
        } ?: return RelayDrain.IDLE
        // A changed storage owner is never silently rebound. Its explicit pending result requires owned retirement.
        if (pending.owner !== state) return RelayDrain.UNKNOWN
        if (engine != null) {
            synchronized(relaySaves) {
                if (pendingRelayEdit !== pending || submittedRelayEdit != null) return RelayDrain.IDLE
                val receipt = engine.saveRelayEdit(pending.edit)
                submittedRelayEdit = SubmittedRelayEdit(pending, engine, receipt)
                pendingRelayEdit = null
            }
        } else {
            try {
                if (state.applyRelayEdit(pending.edit)) state.persist()
                synchronized(relaySaves) { if (pendingRelayEdit === pending) pendingRelayEdit = null }
            } catch (_: java.io.IOException) { /* The exact state revision keeps its error for foreground retry. */ }
        }
        return RelayDrain.ATTEMPTED
    }

    private var acknowledgedNotices: List<BbsState.Notice>? = null
    private var testingStorageRoot: File? = null
    private var testingStorageOwner: Any? = null

    /** A debug fixture acquires this lease before any activity; originals never become scratch data. */
    internal fun useStorageForTesting(directory: File): () -> Unit = synchronized(lock) {
        check(!inFront && BbsService.current == null && call == null &&
            noRelaySaves() && noNameSaves() && noReceivingOwners()) { "BBS storage is in use" }
        check(testingStorageOwner == null && fixtureRelay == null) { "BBS storage already has a fixture owner" }
        val previousState = shared
        val previousNotices = acknowledgedNotices
        val previousBook = book
        val previousAdmission = noticeAdmissionFailed
        val previousNoticeAck = noticeAcknowledgmentFailed
        val previousNameEdit = synchronized(relaySaves) { nameEdit.also { nameEdit = null } }
        val owner = Any()
        testingStorageRoot = directory
        testingStorageOwner = owner
        shared = null
        acknowledgedNotices = null
        book = null
        noticeAdmissionFailed = false
        noticeAcknowledgmentFailed = false
        return@synchronized {
            synchronized(lock) {
                // Repeated disposal of an old lease cannot restore its objects over a newer fixture.
                if (testingStorageOwner === owner) {
                    check(fixtureRelay == null) { "BBS relay fixture is still in use" }
                    check(!inFront && BbsService.current == null && call == null &&
                        noRelaySaves() && noNameSaves() && noReceivingOwners()) { "BBS storage is in use" }
                    shared = previousState
                    acknowledgedNotices = previousNotices
                    book = previousBook
                    noticeAdmissionFailed = previousAdmission
                    noticeAcknowledgmentFailed = previousNoticeAck
                    synchronized(relaySaves) { nameEdit = previousNameEdit }
                    testingStorageRoot = null
                    testingStorageOwner = null
                }
            }
        }
    }

    /** The last notice admission failed (I/O or a runtime fault): no notice was posted; shown on the BBS page. */
    @Volatile private var noticeAdmissionFailed = false
    /** The last explicit notice-history acknowledgment could not be saved; its warning stays. */
    @Volatile private var noticeAcknowledgmentFailed = false

    /** The separate notice journal (never the actor's user state), under the private or test-leased root. */
    private fun noticeHistory(context: Context) = com.goldenageretro.bbs.BbsNoticeHistory(
        BbsStateStore(storageFolder(context, "bbs-notices"), syncFolder = ::syncFolder))

    /**
     * INV-296: a durable reservation belongs to the storage root, never a particular service watcher. Any I/O or runtime
     * failure suppresses the notice and is reported, never thrown into the watcher (a fatal Error still propagates).
     */
    internal fun reserveNotice(context: Context, key: String, now: Long): Boolean = synchronized(lock) {
        try {
            noticeHistory(context).reserve(key, now).also { noticeAdmissionFailed = false }
        } catch (_: java.io.IOException) {
            // No durable reservation means no publication; never log a friend's identity or retry a notice unseen.
            noticeAdmissionFailed = true
            false
        } catch (_: RuntimeException) {
            noticeAdmissionFailed = true
            false
        }
    }

    /** What the BBS page says about in-game notices; unavailable is distinct from no recovery. */
    sealed interface NoticeHistory {
        object Clear : NoticeHistory
        object Paused : NoticeHistory
        object Unavailable : NoticeHistory
        class Damaged(val recovery: com.goldenageretro.bbs.BbsNoticeHistory.Recovery) : NoticeHistory
    }

    private fun noticeHistoryView(context: Context): NoticeHistory = try {
        when (val status = noticeHistory(context).status(System.currentTimeMillis())) {
            is com.goldenageretro.bbs.BbsNoticeHistory.Status.Clear -> NoticeHistory.Clear
            is com.goldenageretro.bbs.BbsNoticeHistory.Status.Paused -> NoticeHistory.Paused
            is com.goldenageretro.bbs.BbsNoticeHistory.Status.Damaged -> NoticeHistory.Damaged(status.recovery)
        }
    } catch (_: java.io.IOException) { NoticeHistory.Unavailable } catch (_: RuntimeException) { NoticeHistory.Unavailable }

    /**
     * The SYSOP's explicit acknowledgment of exactly the notice-history occurrence [shown] on the page; never automatic,
     * never the BBS state's own notices. Notices stay paused for five minutes afterwards. False keeps the warning.
     */
    fun acknowledgeNoticeHistory(context: Context, shown: com.goldenageretro.bbs.BbsNoticeHistory.Recovery): Boolean =
        synchronized(lock) {
            try {
                // Only a durable acknowledgment clears the failure; a stale or refused one leaves the warning as it was.
                noticeHistory(context).acknowledge(shown, System.currentTimeMillis()).also { if (it) noticeAcknowledgmentFailed = false }
            } catch (_: java.io.IOException) {
                noticeAcknowledgmentFailed = true
                false
            } catch (_: RuntimeException) {
                // An ordinary fault keeps the warning and says so; a fatal Error is never caught here.
                noticeAcknowledgmentFailed = true
                false
            }
        }

    private fun storageFolder(context: Context, name: String): File =
        File(testingStorageRoot ?: context.noBackupFilesDir, name)

    /**
     * The BBS's durable state in Goldenage's private no-backup folder (never shared storage, never a backup or export;
     * INV-275), written with Android's own folder flush. One per process: the engine and Settings share it.
     */
    fun state(context: Context): BbsState = synchronized(lock) {
        shared ?: BbsState.open(BbsStateStore(storageFolder(context, "bbs"), syncFolder = ::syncFolder),
            steady, sourceFor(context)).also { s ->
            // A clock set back while Goldenage was not running extends nothing kept (INV-222): never below the saved mark.
            steady.keepAtLeast(s.highWater)
            val app = context.applicationContext
            // Called on the BBS's own thread while it handles a friend's upload: it reads the folder from this state directly and
            // never takes the lock, which a screen may hold while it waits for that same thread.
            s.files.uploadFolder = { area -> usableFolder(app, s.folder)?.let { root ->
                if (OwnedBbsStorage.isOwned(root)) ownedUploadFolder(app, root, area.name)
                else DocumentFolder(app.contentResolver, root).subfolder(UPLOADS_FOLDER)?.subfolder(area.name) } }
            shared = s
        }
    }

    /** A shared file found again from its reference: read where it is, through Android's content resolver (baseline 88). */
    fun sourceFor(context: Context): (String) -> com.goldenageretro.bbs.FileAreas.Source? {
        val resolver = context.applicationContext.contentResolver
        return { ref -> UriSource(resolver, ref.toUri()) }
    }

    /** The name callers see: the SYSOP's own, or "GoldenAge Retro BBS" until they choose one (Doug, 2026-09-29). */
    fun name(context: Context): String = synchronized(lock) {
        BbsService.current?.host?.name ?: state(context).name ?: context.getString(R.string.bbs_default_name)
    }

    /** What the BBS page shows, read at one moment (IMPLEMENTATION-BASELINE-77). */
    data class View(val on: Boolean, val name: String, val welcome: String, val number: String?, val friendsOn: Int, val limit: Int,
        val waiting: List<com.goldenageretro.bbs.BbsDesk.Waiting>, val missed: List<com.goldenageretro.bbs.TrustStore.MissedCall>,
        val connected: List<String>, val devices: List<com.goldenageretro.bbs.TrustStore.Device> = emptyList(),
        val connectedKeys: Set<String> = emptySet(), val chat: List<com.goldenageretro.bbs.BbsHost.ChatLine> = emptyList(),
        val green: Boolean = false, val greeting: ByteArray? = null, val greetingMs: Long = 0, val voiceOn: Boolean = false,
        val messages: List<com.goldenageretro.bbs.VoiceMailbox.Message> = emptyList(),
        val boards: List<com.goldenageretro.bbs.BoardStore.Board> = emptyList(),
        val posts: Map<String, List<com.goldenageretro.bbs.BoardStore.Post>> = emptyMap(), val sounds: Boolean = true,
        val areas: List<com.goldenageretro.bbs.FileAreas.Area> = emptyList(), val shared: Map<String, List<Shared>> = emptyMap(),
        val notices: List<BbsState.Notice> = emptyList(), val writeFailed: Boolean = false,
        val startProblem: BbsService.Problem? = null, val acknowledgmentFailed: Boolean = false,
        val storageProblem: java.io.IOException? = null, val noticeHistory: NoticeHistory = NoticeHistory.Clear,
        val noticeAdmissionFailed: Boolean = false, val noticeAcknowledgmentFailed: Boolean = false,
        /** False while the BBS is on and this device has no network (QA-09.16). */
        val network: Boolean = true,
        val relayPolicy: BbsState.RelayPolicy? = null, val hostRelay: BbsEngine.RelayStatus? = null,
        val relaySaveWaiting: Boolean = false, val hostReceivingUnavailable: Boolean = false,
        val nameEdit: NameEditView? = null)

    /** Acknowledge only the exact load shown by this button; never clear a later load or erase kept-aside files. */
    fun acknowledgeNotices(shown: List<BbsState.Notice>) = synchronized(lock) {
        val engine = BbsService.current
        val current = engine?.state ?: shared ?: return@synchronized
        if (shown !== current.notices) return@synchronized
        if (shown.isNotEmpty()) {
            val done = if (engine != null) actorAcknowledgment { engine.acknowledgeUnreadable(shown) }
                else acknowledgment { current.acknowledgeUnreadable(shown) }
            if (!done) return@synchronized
        }
        acknowledgeRemaining(current, shown)
    }

    private fun acknowledgeRemaining(state: BbsState, shown: List<BbsState.Notice>) {
        if (state.notices.all { it in shown }) acknowledgedNotices = state.notices
    }

    private fun acknowledgment(action: () -> Boolean): Boolean = try { action() }
    catch (_: java.io.IOException) { false /* The state retains the failed exact intent. */ }
    catch (e: java.util.concurrent.ExecutionException) {
        if (e.cause !is java.io.IOException) throw e
        false
    }

    private fun actorAcknowledgment(action: () -> Boolean): Boolean = try { acknowledgment(action) }
    catch (_: IllegalStateException) { false /* Stopped before admission; warning remains. */ }
    catch (_: java.util.concurrent.TimeoutException) { false /* Busy; only a durable receipt may dismiss. */ }

    private fun notices(state: BbsState): List<BbsState.Notice> =
        if (acknowledgedNotices === state.notices) emptyList() else state.notices

    /** Foreground retries use the current owner and never start a BBS or automatically accept an unseen notice. */
    fun retryPendingWrite() {
        if (!inFront) return
        synchronized(lock) {
            val engine = BbsService.current
            val state = engine?.state ?: shared
            if (!inFront || state == null) return
            if (!drainNameEdit(engine, state)) return
            val relay = drainRelayEdit(engine, state)
            if (relay == RelayDrain.UNKNOWN) return
            if (engine == null && state.writeProblem != null && relay != RelayDrain.ATTEMPTED) {
                try { state.persist() } catch (_: java.io.IOException) { /* Still pending; no durable success. */ }
            }
            retryAcknowledgment(state, engine)
        }
    }

    /** This receipt has its own desired intent/error; a successful ordinary save cannot resolve it. */
    private fun retryAcknowledgment(state: BbsState, engine: BbsEngine?) {
        if (state.acknowledgmentProblem == null) return
        val shown = state.notices
        val done = if (engine != null) actorAcknowledgment { engine.retryUnreadableAcknowledgment() }
            else acknowledgment { state.retryUnreadableAcknowledgment() }
        if (done) acknowledgeRemaining(state, shown)
    }

    /** A shared file as the SYSOP sees it: [available] false when it is gone or changed and so not offered (INV-304). */
    data class Shared(val id: String, val name: String, val size: Long, val available: Boolean)

    private fun shared(files: com.goldenageretro.bbs.FileAreas): Map<String, List<Shared>> =
        files.all().associate { a -> a.id to files.entries(a.id).map { Shared(it.id, it.name, it.size, it.available) } }

    @Volatile private var ownNumber: String? = null

    /** This device's BBS number, from its identity; null when there is no usable identity. Blocking (the Keystore). */
    fun number(context: Context): String? = ownNumber ?: BbsService.identity?.invoke(context.applicationContext)
        ?.let { com.goldenageretro.bbs.BbsNumber.of(com.goldenageretro.peer.PeerIdentity.fingerprintOf(it.publicKey)) }
        ?.also { ownNumber = it }

    /**
     * The page's view: through the running engine when the BBS is on, from the saved state when it is off. Blocking; call
     * off the main thread.
     */
    fun view(context: Context): View = synchronized(lock) {
        val history = noticeHistoryView(context)
        val admissionFailed = noticeAdmissionFailed
        val noticeAckFailed = noticeAcknowledgmentFailed
        val engine = BbsService.current
        val relayWaiting = relaySettingsWaiting()
        if (engine != null) try {
            return@synchronized engine.inspectRelay { desk, host, relay ->
                View(true, host.name, host.welcome, engine.number, host.connected().size, host.limit, desk.waiting(),
                    engine.state.trust.missedCalls(), host.connected().map { it.name }, engine.state.trust.devices(),
                    host.connected().map { com.goldenageretro.peer.relay.NostrEvent.hex(it.fingerprint) }.toSet(), host.chatLog(),
                    engine.state.green, engine.state.voice.greeting, engine.state.voice.greetingMs, engine.state.voice.on,
                    engine.state.voice.messages(), engine.state.boards.all(),
                    engine.state.boards.all().associate { it.id to engine.state.boards.posts(it.id) }, engine.state.sounds,
                    host.files.all(), shared(host.files), notices(engine.state),
                    engine.writeProblem != null, BbsService.problem, engine.state.acknowledgmentProblem != null,
                    noticeHistory = history, noticeAdmissionFailed = admissionFailed, noticeAcknowledgmentFailed = noticeAckFailed,
                    network = engine.online, relayPolicy = engine.state.relayPolicy(), hostRelay = relay, relaySaveWaiting = relayWaiting,
                    hostReceivingUnavailable = relay.configured && hostReceiving?.takeIf { it.engine === engine }?.root
                        ?.let { !OwnedBbsStorage.isOwned(it.toUri()) } != false,
                    nameEdit = nameEditForUi())
            }
        } catch (_: IllegalStateException) {
            // Turned off between the check and the read: shown as off.
        } catch (_: java.util.concurrent.TimeoutException) {
            // The BBS's own thread is busy: shown as off for this moment, never a frozen page.
        }
        val state = try { state(context) } catch (e: java.io.IOException) {
            // Unavailable is not an empty/default state owner; the page must hide ordinary data and actions.
            return@synchronized View(false, "", "", null, 0, 1, emptyList(), emptyList(), emptyList(),
                startProblem = BbsService.problem, storageProblem = e, noticeHistory = history,
                noticeAdmissionFailed = admissionFailed, noticeAcknowledgmentFailed = noticeAckFailed)
        }
        View(false, state.name ?: context.getString(R.string.bbs_default_name), state.welcome ?: context.getString(R.string.bbs_default_welcome),
            number(context), 0, state.limit, emptyList(), state.trust.missedCalls(), emptyList(), state.trust.devices(),
            green = state.green, greeting = state.voice.greeting, greetingMs = state.voice.greetingMs, voiceOn = state.voice.on,
            messages = state.voice.messages(), boards = state.boards.all(),
            posts = state.boards.all().associate { it.id to state.boards.posts(it.id) }, sounds = state.sounds,
            areas = state.files.all(), shared = shared(state.files), notices = notices(state),
            writeFailed = state.writeProblem != null, startProblem = BbsService.problem,
            acknowledgmentFailed = state.acknowledgmentProblem != null, relayPolicy = state.relayPolicy(),
            relaySaveWaiting = relayWaiting, noticeHistory = history,
            noticeAdmissionFailed = admissionFailed, noticeAcknowledgmentFailed = noticeAckFailed,
            nameEdit = nameEditForUi())
    }

    /** What the SYSOP can do to a device on Trusted Devices (baseline 78). */
    enum class Decision { PAUSE, RESUME, REMOVE, BLOCK, UNBLOCK, KICK, HOUR, DAY, ALWAYS }

    /**
     * The SYSOP decides about a device, on or off: through the running engine when on (a connected friend is affected at
     * once), otherwise to the saved state, written before this returns (INV-275, INV-289). Kick needs the BBS on.
     */
    fun decide(context: Context, fingerprint: String, decision: Decision): Unit = synchronized(lock) {
        val key = ByteArray(32) { fingerprint.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val engine = BbsService.current
        if (engine != null) {
            when (decision) {
                Decision.PAUSE -> engine.pause(key); Decision.RESUME -> engine.resume(key); Decision.REMOVE -> engine.revoke(key)
                Decision.BLOCK -> engine.block(key); Decision.UNBLOCK -> engine.unblock(key); Decision.KICK -> engine.kick(key)
                Decision.HOUR -> engine.approve(key, com.goldenageretro.bbs.TrustStore.Length.HOUR)
                Decision.DAY -> engine.approve(key, com.goldenageretro.bbs.TrustStore.Length.DAY)
                Decision.ALWAYS -> engine.approve(key, com.goldenageretro.bbs.TrustStore.Length.ALWAYS)
            }
            return@synchronized
        }
        val trust = state(context).trust
        when (decision) {
            Decision.PAUSE -> trust.pause(key); Decision.RESUME -> trust.unpause(key); Decision.REMOVE -> trust.revoke(key)
            Decision.BLOCK -> trust.block(key); Decision.UNBLOCK -> trust.unblock(key); Decision.KICK -> return@synchronized
            Decision.HOUR -> trust.approve(key, com.goldenageretro.bbs.TrustStore.Length.HOUR)
            Decision.DAY -> trust.approve(key, com.goldenageretro.bbs.TrustStore.Length.DAY)
            Decision.ALWAYS -> trust.approve(key, com.goldenageretro.bbs.TrustStore.Length.ALWAYS)
        }
        state(context).persist()
    }

    /** The SYSOP's line in the BBS chat, to every connected friend; false when the BBS is off. */
    fun sysopChat(text: String): Boolean {
        val engine = BbsService.current ?: return false
        return try { engine.sysop { _, host -> host.sysopChat(text) }; true } catch (_: IllegalStateException) { false }
    }

    /** A change to voice mail, on or off: through the engine's thread when on, to the saved state when off (INV-212, INV-275). */
    private fun <T> voice(context: Context, change: (com.goldenageretro.bbs.VoiceMailbox) -> T): T = synchronized(lock) {
        val engine = BbsService.current
        if (engine != null) engine.sysop { _, _ -> change(engine.state.voice) }
        else state(context).let { s -> change(s.voice).also { s.persist() } }
    }

    /** Tests only: where recordings come from instead of the microphone (a generated tone; no test opens a microphone). */
    @Volatile var pcmForTesting: (() -> PcmSource)? = null

    /** The microphone, or the test's tone; null when Android refuses the microphone. */
    fun pcm(): PcmSource? = pcmForTesting?.invoke() ?: MicrophoneSource.open()

    /** Keeps [audio] as the greeting; false, nothing changed, when the check refuses it (INV-270). */
    fun setGreeting(context: Context, audio: ByteArray): Boolean =
        voice(context) { it.setGreeting(audio) is com.goldenageretro.bbs.VoiceCheck.Result.Accepted }

    /** Removes the greeting, which also turns voice mail off (INV-212). */
    fun clearGreeting(context: Context) = voice(context) { it.clearGreeting() }

    /** Voice mail on (only with a greeting; false otherwise) or off. */
    fun setVoiceOn(context: Context, on: Boolean): Boolean = voice(context) { if (on) it.turnOn() else { it.turnOff(); false } }

    /** Deletes one caller's message. */
    fun deleteMessage(context: Context, fingerprint: String) = voice(context) {
        it.delete(ByteArray(32) { i -> fingerprint.substring(i * 2, i * 2 + 2).toInt(16).toByte() })
    }

    /**
     * A change to the message boards, on or off (baseline 86): through the host when on, so connected friends see it at
     * once (a removed board or lost access included, INV-211); to the saved state when off.
     */
    private fun boards(context: Context, on: (com.goldenageretro.bbs.BbsHost) -> Unit, off: (com.goldenageretro.bbs.BoardStore) -> Unit) =
        synchronized(lock) {
            val engine = BbsService.current
            if (engine != null) engine.sysop { _, host -> on(host) } else state(context).let { s -> off(s.boards); s.persist() }
        }

    private fun key(hex: String) = ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun createBoard(context: Context, name: String, private: Boolean) =
        boards(context, { it.createBoard(name, private) }, { it.create(name, private) })
    fun renameBoard(context: Context, id: String, name: String) = boards(context, { it.renameBoard(id, name) }, { it.rename(id, name) })
    fun removeBoard(context: Context, id: String) = boards(context, { it.removeBoard(id) }, { it.remove(id) })
    fun setMember(context: Context, id: String, friend: String, member: Boolean) = boards(context,
        { if (member) it.assign(id, key(friend)) else it.unassign(id, key(friend)) },
        { if (member) it.assign(id, friend) else it.unassign(id, friend) })
    fun deletePost(context: Context, board: String, post: String) = boards(context, { it.deletePost(board, post) }, { it.deletePost(board, post) })

    // ---- shared files (baseline 88; INV-211, INV-304, INV-305) ---------------------------------------------------------

    /** A change to the file areas, on or off: through the host when on (friends' lists change at once), else the saved state. */
    private fun <T> files(context: Context, on: (com.goldenageretro.bbs.BbsHost) -> T, off: (com.goldenageretro.bbs.FileAreas) -> T): T =
        synchronized(lock) {
            val engine = BbsService.current
            val before = (engine?.state ?: state(context)).files.refs()
            val result = if (engine != null) engine.sysop { _, host -> on(host) } else state(context).let { s -> off(s.files).also { s.persist() } }
            // Only the permissions of files no longer shared anywhere are let go; game folders' permissions are never touched.
            release(context, before - (engine?.state ?: state(context)).files.refs())
            result
        }

    private fun release(context: Context, refs: Set<String>) = refs.forEach { ref ->
        runCatching {
            context.contentResolver.releasePersistableUriPermission(ref.toUri(), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun createArea(context: Context, name: String, private: Boolean) {
        files(context, { it.createArea(name, private) }, { it.createArea(name, private) })
    }
    fun renameArea(context: Context, id: String, name: String) = files(context, { it.renameArea(id, name) }, { it.renameArea(id, name) })
    fun removeArea(context: Context, id: String) = files(context, { it.removeArea(id) }, { it.removeArea(id) })
    fun setAreaMember(context: Context, id: String, friend: String, member: Boolean) = files(context,
        { if (member) it.assignArea(id, key(friend)) else it.unassignArea(id, key(friend)) },
        { if (member) it.assign(id, friend) else it.unassign(id, friend) })
    fun unshare(context: Context, id: String) = files(context, { it.unshare(id) }, { it.unpublish(id) })

    /** What happened to each file the SYSOP chose: shared, or why not. */
    sealed interface ShareResult {
        data class Shared(val name: String) : ShareResult
        data class NotShared(val name: String, val reason: Reason) : ShareResult
    }
    enum class Reason { UNREADABLE, FULL, ALREADY_SHARED, BAD_NAME }

    /**
     * Shares the files the SYSOP picked in [areaId]: keeps the permission to read each one where it is (never a copy),
     * measures and hashes it, and adds it under its cleaned display name (INV-305). Blocking and slow for big files: call off
     * the main thread. A file that could not be shared gives its permission back.
     */
    fun share(context: Context, areaId: String, uris: List<android.net.Uri>): List<ShareResult> = uris.map { uri ->
        val resolver = context.contentResolver
        val display = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "file"
        val kept = runCatching { resolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
        val source = UriSource(resolver, uri)
        val sha = hash(source) ?: return@map ShareResult.NotShared(display, Reason.UNREADABLE).also { if (kept) release(context, setOf(uri.toString())) }
        try {
            files(context, { it.share(areaId, display, source, sha, uri.toString()) }, { it.publish(areaId, display, source, sha, uri.toString()) })
            ShareResult.Shared(com.goldenageretro.bbs.SafeName.of(display) ?: display)
        } catch (e: Exception) {
            if (kept && uri.toString() !in (BbsService.current?.state ?: state(context)).files.refs()) release(context, setOf(uri.toString()))
            val message = (e.cause ?: e).message.orEmpty()
            ShareResult.NotShared(display, when {
                "already shared" in message -> Reason.ALREADY_SHARED
                "shared files" in message -> Reason.FULL
                else -> Reason.BAD_NAME
            })
        }
    }

    /** The file's SHA-256, read through once a chunk at a time; null when it cannot be read whole. */
    private fun hash(source: UriSource): ByteArray? {
        val size = source.size.takeIf { it >= 0 } ?: return null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        var offset = 0L
        while (offset < size) {
            val n = source.read(offset, buffer, minOf(buffer.size.toLong(), size - offset).toInt())
            if (n <= 0) return null
            digest.update(buffer, 0, n)
            offset += n
        }
        return digest.digest()
    }

    /** The look, 1990s or Green screen, on or off; kept for next time. */
    fun setGreen(context: Context, green: Boolean): Unit = synchronized(lock) {
        val engine = BbsService.current
        if (engine != null) engine.sysop { _, _ -> engine.state.green = green } else state(context).apply { this.green = green; persist() }
    }

    // ---- the Goldenage BBS folder (baseline 90) ------------------------------------------------------------------------

    /**
     * The folder picked once, while it is still there and Android still lets Goldenage write to it; null until chosen, or
     * once it is gone or access was taken back, so the person is asked again instead of a save failing (INV-314).
     */
    fun folder(context: Context): android.net.Uri? =
        usableFolder(context, synchronized(lock) { (BbsService.current?.state ?: state(context)).folder })

    /** [saved] as a folder Goldenage may use now, or null; takes no lock (the engine's own thread calls it, see [uploadFolder]). */
    private fun usableFolder(context: Context, saved: String?): android.net.Uri? {
        if (saved == null) return null
        val uri = saved.toUri()
        if (OwnedBbsStorage.isOwned(uri)) return uri.takeIf { OwnedBbsStorage.directory(context, it) != null }
        val allowed = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
        if (!allowed) return null
        val there = runCatching {
            val doc = android.provider.DocumentsContract.buildDocumentUriUsingTree(uri, android.provider.DocumentsContract.getTreeDocumentId(uri))
            context.contentResolver.query(doc, arrayOf(android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
                ?.use { c -> c.moveToFirst() && c.getString(0) == android.provider.DocumentsContract.Document.MIME_TYPE_DIR } == true
        }.getOrDefault(false)
        return uri.takeIf { there }
    }

    /** Keeps a proven writable folder. Android grants may also belong to Library; never revoke them here. */
    fun setFolder(context: Context, uri: android.net.Uri): Boolean {
        val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (OwnedBbsStorage.isOwned(uri)) {
            if (OwnedBbsStorage.directory(context, uri) == null) return false
        } else {
            if (uri.scheme != "content" || !android.provider.DocumentsContract.isTreeUri(uri)) return false
            if (runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }.isFailure) return false
            if (usableFolder(context, uri.toString()) == null) return false
        }
        synchronized(lock) {
            val engine = BbsService.current
            val next = uri.toString()
            val old = (engine?.state ?: state(context)).folder
            if (old != next) {
                val receiving = callerReceiving
                if (receiving?.selected == true) {
                    receiving.inbox?.revokeRelayTarget()
                    receiving.revoked = true
                }
            }
            if (engine != null) engine.sysop { _, _ ->
                hostReceiving?.takeIf { it.engine === engine }?.changeRoot(next)
                engine.state.folder = next
            } else state(context).apply { folder = next; persist() }
        }
        return true
    }

    /** The SYSOP lets friends send files into an area, or stops it; connected friends see it at once. */
    fun setAreaUploads(context: Context, id: String, on: Boolean) = files(context, { it.setAreaUploads(id, on) }, { it.setUploads(id, on) })

    /**
     * Sends the file the person picked into [area] of the BBS this device is calling: read where it is, hashed, then sent;
     * the BBS checks it whole (INV-315). Blocking: call off the main thread, outside the Android lock.
     * True means asynchronous dispatch was requested; false is a local refusal. Use [uploadPicked] for its reason.
     */
    fun upload(context: Context, area: String, uri: android.net.Uri): Boolean =
        uploadPicked(context, call, area, uri) is PickedUploadResult.Submitted

    /** Dispatch was requested, not an upload acceptance, transmitted byte or receiver-SAVED receipt. */
    sealed interface PickedUploadResult {
        object Submitted : PickedUploadResult
        data class Refused(val reason: String) : PickedUploadResult
    }

    // UI cancellation cannot retire a blocking provider call. Hold this lease until the actual work returns.
    private val pickedUploadPreparing = java.util.concurrent.atomic.AtomicBoolean()

    /** Blocking provider/actor queries: call off the main thread and never under [lock] (baseline707). */
    fun uploadPicked(context: Context, expectedCall: BbsDialer?, area: String, uri: android.net.Uri): PickedUploadResult {
        if (expectedCall == null || call !== expectedCall) return PickedUploadResult.Refused("call-changed")
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "Picked upload preparation must run off the main thread" }
        check(!Thread.holdsLock(lock)) { "Picked upload preparation must not hold AndroidBbs.lock" }
        if (!pickedUploadPreparing.compareAndSet(false, true)) return PickedUploadResult.Refused("preparation-busy")
        try {
            if (call !== expectedCall) return PickedUploadResult.Refused("call-changed")
            val resolver = context.contentResolver
            val name = try {
                resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (_: Exception) { null } ?: uri.lastPathSegment ?: "file"
            if (call !== expectedCall) return PickedUploadResult.Refused("call-changed")
            val source = UriSource(resolver, uri)
            val size = source.freshSize()
            if (call !== expectedCall) return PickedUploadResult.Refused("call-changed")
            when (val checked = expectedCall.checkPickedUpload(area, name, size)) {
                BbsDialer.PickedUploadCheck.Direct -> {
                    // Preserve the existing unrestricted direct hash and streaming source path.
                    val sha = hash(source) ?: return PickedUploadResult.Refused("unreadable")
                    if (call !== expectedCall) return PickedUploadResult.Refused("call-changed")
                    expectedCall.upload(area, name, source, sha)
                    return PickedUploadResult.Submitted
                }
                is BbsDialer.PickedUploadCheck.Refused -> return PickedUploadResult.Refused(checked.reason)
                is BbsDialer.PickedUploadCheck.Selected -> {
                    val ticket = checked.ticket
                    val prepared = PickedUpload.hash(source, size, source::freshSize, {
                        call === expectedCall && expectedCall.checkPickedUploadCurrent(ticket)
                    }, checked.maxFileBytes)
                    when (prepared) {
                        is PickedUpload.Result.Refused -> return PickedUploadResult.Refused(prepared.reason)
                        is PickedUpload.Result.Hashed -> {
                            if (call !== expectedCall || !expectedCall.checkPickedUploadCurrent(ticket))
                                return PickedUploadResult.Refused("call-changed")
                            val finalSize = source.freshSize()
                            if (finalSize < 0) return PickedUploadResult.Refused("unreadable")
                            if (finalSize != size) return PickedUploadResult.Refused("source-changed")
                            if (call !== expectedCall) return PickedUploadResult.Refused("call-changed")
                            return if (expectedCall.submitPickedUpload(ticket, PickedUpload.bounded(source, size, checked.maxFileBytes), prepared.sha256))
                                PickedUploadResult.Submitted else PickedUploadResult.Refused("call-changed")
                        }
                    }
                }
            }
        } finally { pickedUploadPreparing.set(false) }
    }

    /** Where a call's downloads are saved: the Goldenage BBS folder, or none until it is chosen. */
    fun downloads(context: Context): com.goldenageretro.bbs.FileInbox? =
        folder(context)?.let { tree ->
            val owned = OwnedBbsStorage.directory(context, tree)
            // Leftover partial files are aged on the steady clock (INV-322).
            if (OwnedBbsStorage.isOwned(tree)) owned?.let {
                com.goldenageretro.bbs.FileInbox(com.goldenageretro.bbs.DirectoryFolder(it), clock = steady)
            } else com.goldenageretro.bbs.FileInbox(DocumentFolder(context.contentResolver, tree), clock = steady)
        }

    /** Inert legacy fallback: never grants relay authority or resolves a folder during selected construction. */
    private fun directDownloads(context: Context, root: String?): com.goldenageretro.bbs.FileInbox? {
        if (root == null) return null
        val app = context.applicationContext
        val folder = object : com.goldenageretro.bbs.InboxFolder {
            private val fixed: com.goldenageretro.bbs.InboxFolder? by lazy(LazyThreadSafetyMode.NONE) {
                usableFolder(app, root)?.let { uri ->
                    if (OwnedBbsStorage.isOwned(uri)) OwnedBbsStorage.directory(app, uri)?.let {
                        com.goldenageretro.bbs.DirectoryFolder(it)
                    } else DocumentFolder(app.contentResolver, uri)
                }
            }
            // Legacy begin refuses at createPartial if unavailable; none of these values advertises relay READY.
            override fun names(): Set<String> = fixed?.names().orEmpty()
            override fun partials(): List<com.goldenageretro.bbs.InboxFolder.Partial> = fixed?.partials().orEmpty()
            override fun freeBytes(): Long = fixed?.freeBytes() ?: -1L
            override fun createPartial(name: String): com.goldenageretro.bbs.InboxFolder.Partial? = fixed?.createPartial(name)
            override fun publish(partial: com.goldenageretro.bbs.InboxFolder.Partial, name: String): com.goldenageretro.bbs.Received? =
                fixed?.publish(partial, name)
        }
        return com.goldenageretro.bbs.FileInbox(folder, clock = steady)
    }

    fun updateCallDownloadFolder(context: Context) {
        val current = call ?: return
        if (callerReceiving?.takeIf { it.owner === current }?.selected == true &&
            current.view.effectiveLane != com.goldenageretro.peer.meet.Rendezvous.State.DIRECT) return
        downloads(context)?.let { if (call === current) current.saveTo(it) }
    }

    /** The folder's name as the person knows it. */
    fun folderName(context: Context, uri: android.net.Uri): String = runCatching {
        if (OwnedBbsStorage.isOwned(uri)) return@runCatching OwnedBbsStorage.directory(context, uri)?.name
        val doc = android.provider.DocumentsContract.buildDocumentUriUsingTree(uri, android.provider.DocumentsContract.getTreeDocumentId(uri))
        context.contentResolver.query(doc, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    /** Existing InboxFolder adapter, inside dedicated BBS storage; no symlink or arbitrary directory admission. */
    private fun ownedUploadFolder(context: Context, root: android.net.Uri, area: String): com.goldenageretro.bbs.InboxFolder? {
        val selected = OwnedBbsStorage.directory(context, root) ?: return null
        val name = com.goldenageretro.bbs.SafeName.of(area) ?: return null
        var current = selected
        for (part in listOf(UPLOADS_FOLDER, name)) {
            val child = java.io.File(current, part)
            if (child.absoluteFile != child.canonicalFile || child.canonicalFile.parentFile != current.canonicalFile) return null
            if (!child.isDirectory && !child.mkdir()) return null
            if (!child.canRead() || !child.canWrite()) return null
            current = child
        }
        return com.goldenageretro.bbs.DirectoryFolder(current)
    }

    /** Whether this run has looked at Keep my BBS on yet: it turns the BBS on once a run, never again (INV-45 as amended). */
    @Volatile private var keptOnTried = false

    private fun keepOnFile(context: Context) = KeptAtomicFile(storageFolder(context, "bbs-keep-on"))

    /** Keep my BBS on (baseline 653; INV-45 as amended): off by default and when unreadable; kept for next time. */
    fun keptOn(context: Context): Boolean = try {
        String(keepOnFile(context).readFully(), Charsets.UTF_8).trim() == "on"
    } catch (_: java.io.IOException) { false }

    /** Saves Keep my BBS on before it returns; false when it could not be written, and then nothing changed. */
    fun setKeptOn(context: Context, on: Boolean): Boolean = synchronized(lock) {
        val file = keepOnFile(context)
        file.baseFile.parentFile?.mkdirs()
        val stream = try { file.startWrite() } catch (_: java.io.IOException) { return@synchronized false }
        try {
            stream.write((if (on) "on" else "off").toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
            true
        } catch (_: java.io.IOException) {
            file.failWrite(stream)
            false
        }
    }

    /**
     * Called as Goldenage's screen comes to the front: with Keep my BBS on, turns the BBS on once a run, so friends can call
     * without the person opening the BBS first. Goldenage starts with the device when it is Home. Android refusing the start
     * leaves it off, as Turn on does, never retried unseen; turned off during the run, it stays off until the next start.
     */
    fun turnOnIfKept(context: Context): Boolean = synchronized(keepOnLock) {
        val tried = keptOnTried
        keptOnTried = true
        // The setting is read only the first time; every later resume this run is nothing.
        val go = com.goldenageretro.bbs.CallNoticeRule.turnOnAtStart(!tried && keptOn(context), BbsService.current != null, tried)
        go && BbsService.turnOn(context)
    }

    private val keepOnLock = Any()

    /** The call sounds on or off, on or off; kept for next time (INV-213). */
    fun setSounds(context: Context, on: Boolean): Unit = synchronized(lock) {
        val engine = BbsService.current
        if (engine != null) engine.sysop { _, _ -> engine.state.sounds = on } else state(context).apply { sounds = on; persist() }
    }

    /** How many friends may be on at once (1–10), on or off; kept for next time (INV-289). */
    fun setLimit(context: Context, limit: Int): Unit = synchronized(lock) {
        val engine = BbsService.current
        if (engine != null) engine.setLimit(limit) else state(context).apply { this.limit = limit; persist() }
    }

    private var book: com.goldenageretro.bbs.PhoneBook? = null

    /** The BBSes this device has called, pinned to the key that first answered (INV-290); one list per process. */
    fun book(context: Context): com.goldenageretro.bbs.PhoneBook = synchronized(lock) {
        book ?: com.goldenageretro.bbs.PhoneBook.open(BbsStateStore(storageFolder(context, "bbs-calls"),
            syncFolder = ::syncFolder), steady).also { book = it }
    }

    enum class RelayChoice { AUTOMATIC, PERMITTED, DISABLED, INVALID, NOT_PERMITTED, PENDING, FAILED, WAITING, UNAVAILABLE }
    private class RelayCapture(val endpoint: com.goldenageretro.peer.meet.RelayFileCapability.Endpoint?, val choice: RelayChoice)
    private class CallerRelayCapture(val owner: BbsDialer, val choice: RelayChoice?)
    @Volatile private var callerRelayCapture: CallerRelayCapture? = null

    /** A choice belongs to this actual caller only; test factories/concurrent publication can truthfully be unreported. */
    fun callerRelayChoice(owner: BbsDialer): RelayChoice? = callerRelayCapture?.takeIf { it.owner === owner }?.choice

    /** The call this device is making, or null; one at a time (IMPLEMENTATION-BASELINE-79). */
    @Volatile var call: com.goldenageretro.bbs.BbsDialer? = null
        private set

    /** Tests only: a whole dialer (a local relay), used instead of the real one. */
    @Volatile var callFactory: ((Context) -> com.goldenageretro.bbs.BbsDialer)? = null

    /** The folder inside the Goldenage BBS folder that friends' uploads land in, one sub-folder per area. */
    const val UPLOADS_FOLDER = "Uploads from friends"

    /**
     * Calls [number] (the previous call, if any, is hung up first). False when this device has no usable identity. The
     * caller's name is this device's BBS name, the one its own callers see.
     */
    fun dial(context: Context, number: String): Boolean {
        hangUp()
        var relayCapture: RelayCapture? = null
        var receivingLease: BbsReceivingSlot.Lease? = null
        var receivingInbox: com.goldenageretro.bbs.FileInbox? = null
        val debuggable = DebugHookGuard.isDebuggable(context)
        val dialer = callFactory.takeIf { debuggable }?.invoke(context) ?: run {
            val identity = BbsService.identity?.invoke(context.applicationContext) ?: return false
            val name = callerName(context)
            val numbers = book(context)
            val fixture = fixtureRelay.takeIf { debuggable }
            val capture = (fixture?.let { RelayCapture(it.endpoint, RelayChoice.PERMITTED) }
                ?: captureRelayPolicy(context)).also { relayCapture = it }
            val automatic = fixture == null && capture.choice == RelayChoice.DISABLED
            if (automatic) relayCapture = RelayCapture(null, RelayChoice.AUTOMATIC)
            val selected = capture.endpoint != null || automatic
            val fixedRoot = synchronized(lock) {
                refreshReceiving()
                if (selected) receivingLease = callerReceivingSlot.reserve()
                (BbsService.current?.state ?: state(context)).folder
            }
            val target = if (!selected) downloads(context) else {
                if (receivingLease == null || fixedRoot == null || !OwnedBbsStorage.isOwned(fixedRoot.toUri())) null
                else {
                    val app = context.applicationContext
                    val uri = fixedRoot.toUri()
                    var inbox: com.goldenageretro.bbs.FileInbox? = null
                    val folder = DirectoryRelayInboxFolder(
                        { fixture?.beforeResolve?.invoke(); OwnedBbsStorage.directory(app, uri)?.let { com.goldenageretro.bbs.DirectoryFolder(it) } },
                        { inbox?.relayTargetIdentity() != null })
                    inbox = if (automatic) com.goldenageretro.bbs.FileInbox.forPublicRelayTarget(folder, "Goldenage BBS downloads", clock = steady)
                        else com.goldenageretro.bbs.FileInbox.forRelayTarget(folder, "Goldenage BBS downloads", clock = steady)
                    inbox
                }
            }
            receivingInbox = target
            BbsDialer(identity, fixture?.relays ?: RELAYS, name, numbers, elapsed,
                candidates = { socket -> if (fixture != null) {
                if (fixture.direct) listOf(InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), socket.localPort)) else emptyList()
            } else candidates(socket, LocalNetworkAccess.allowed(context)) },
                allowLoopback = fixture != null, downloads = target,
                wall = System::currentTimeMillis, selectedEndpoint = capture.endpoint,
                directDownloads = if (selected) directDownloads(context, fixedRoot) else target,
                publicFileRoute = if (automatic) ({ PublicBbsFileRoute(host = false) }) else null,
                onTransportHealth = { health, relays ->
                    android.util.Log.i("GoldenAgeBbsLink", "caller $health relays=$relays")
                })
        }
        receivingLease?.let { lease -> callerReceivingSlot.bind(lease, dialer,
            { dialer.receivingRetirement }, { receivingInbox?.revokeRelayTarget() }) }
        val receiving = CallerReceiving(dialer, receivingInbox, relayCapture?.let { it.endpoint != null || it.choice == RelayChoice.AUTOMATIC } == true,
            receivingLease == null || receivingInbox == null)
        callerReceiving = receiving
        var subscribed: AutoCloseable? = null
        try {
            fixtureRelay.takeIf { debuggable }?.beforeCallStart?.invoke()
            subscribed = AndroidNetworkWatch.subscribe(context, dialer::networkChanged)
            callNetwork = subscribed
            call = dialer
            callerRelayCapture = CallerRelayCapture(dialer, relayCapture?.choice)
            dialer.dial(number)
            BbsCallService.start(context.applicationContext)
            return true
        } catch (failure: Throwable) {
            fun cleanup(action: () -> Unit) {
                try { action() } catch (other: Throwable) { if (other !== failure) failure.addSuppressed(other) }
            }
            cleanup { callerReceivingSlot.retire(dialer) }
            cleanup { dialer.close() }
            cleanup { subscribed?.close() }
            if (call === dialer) call = null
            if (callNetwork === subscribed) callNetwork = null
            if (callerRelayCapture?.owner === dialer) callerRelayCapture = null
            if (callerReceiving === receiving) callerReceiving = null
            callerReceivingSlot.refresh()
            throw failure
        }
    }

    /** Capture through the current state authority; unavailable policy never prevents ordinary chat. */
    private fun captureRelayPolicy(context: Context): RelayCapture = synchronized(lock) {
        if (relaySettingsWaiting()) return@synchronized RelayCapture(null, RelayChoice.WAITING)
        val engine = BbsService.current
        if (engine == null) relayCapture(state(context))
        else try { engine.inspect { _, _ -> relayCapture(engine.state) } }
        catch (_: IllegalStateException) { RelayCapture(null, RelayChoice.UNAVAILABLE) }
        catch (_: java.util.concurrent.TimeoutException) { RelayCapture(null, RelayChoice.UNAVAILABLE) }
    }

    private fun relayCapture(state: BbsState): RelayCapture {
        val policy = state.relayPolicy()
        val endpoint = state.relayEndpointForNewActor()
        val reason = when {
            endpoint != null -> RelayChoice.PERMITTED
            policy.write == BbsState.RelayWrite.FAILED -> RelayChoice.FAILED
            policy.write == BbsState.RelayWrite.PENDING -> RelayChoice.PENDING
            policy.draft.isEmpty() -> RelayChoice.DISABLED
            !policy.valid -> RelayChoice.INVALID
            !policy.permitted -> RelayChoice.NOT_PERMITTED
            else -> RelayChoice.PENDING // A newer reservation arrived between the two tiny observations.
        }
        return RelayCapture(endpoint, reason)
    }

    /**
     * The name a SYSOP sees when this device calls: its own BBS's name once the owner has chosen one, otherwise the
     * device's model ("Retroid Pocket Flip 2"), never the default every Goldenage shares (found on the real Odin-Flip
     * call: both devices showed "GoldenAge Retro BBS"). Only a BBS the person chose to dial ever sees it.
     */
    fun callerName(context: Context): String =
        synchronized(lock) { state(context).name } ?: android.os.Build.MODEL.trim().ifEmpty { context.getString(R.string.bbs_default_name) }

    /** The current call's subscription to the network watch; closed with the call. */
    @Volatile private var callNetwork: AutoCloseable? = null

    /** Hangs up the current call at once, if any. */
    fun hangUp() {
        val ended = call
        val network = callNetwork
        var failure: Throwable? = null
        fun cleanup(action: () -> Unit) {
            try { action() } catch (other: Throwable) {
                val prior = failure
                if (prior == null) failure = other else if (prior !== other) prior.addSuppressed(other)
            }
        }
        if (ended != null) {
            cleanup { callerReceivingSlot.retire(ended) }
            cleanup { ended.hangUp() }
        }
        cleanup { network?.close() }
        if (call === ended) call = null
        if (callNetwork === network) callNetwork = null
        if (callerRelayCapture?.owner === ended) callerRelayCapture = null
        if (callerReceiving?.owner === ended) callerReceiving = null
        callerReceivingSlot.refresh()
        failure?.let { throw it }
    }

    /** The welcome callers are greeted with: the SYSOP's own, or the default until they word one. */
    fun welcome(context: Context): String = synchronized(lock) {
        BbsService.current?.host?.welcome ?: state(context).welcome ?: context.getString(R.string.bbs_default_welcome)
    }

    /**
     * Settings renames the BBS: through the running engine when it is on (callers see it at once), otherwise straight to
     * the saved state, written before this returns. False, nothing changed, when the name or welcome is refused (INV-283).
     */
    fun rename(context: Context, name: String, welcome: String): Boolean = synchronized(lock) {
        BbsService.current?.let { return@synchronized it.rename(name, welcome) }
        val state = state(context)
        state.rename(name, welcome).also { if (it) state.persist() }
    }

    /**
     * Flushes a folder's entries to the disk, so a rename in it survives a power cut. A failing flush is reported to the
     * write that needed it, never replaced by a failure to close (p2pKit #256; BBS-SERVICE.md §5).
     */
    fun syncFolder(dir: File) {
        try {
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                try { Os.close(fd) } catch (_: android.system.ErrnoException) { /* the fsync's own outcome stands */ }
            }
        } catch (e: android.system.ErrnoException) {
            throw java.io.IOException("BBS folder flush failed", e)
        }
    }

    /** The STUN servers that tell this device its public address (BBS-DEPENDENCY-REVIEW: Google, Cloudflare). */
    val STUN: List<Pair<String, Int>> = listOf("stun.l.google.com" to 19302, "stun.cloudflare.com" to 3478)

    /**
     * A meeting socket's candidates: this device's own addresses (same Wi-Fi) and, from the first STUN server that
     * answers, the public one (other networks). Uses the peer core's tested helpers; each server is given 1.5 seconds.
     */
    fun candidates(socket: DatagramSocket, localAllowed: Boolean = true): List<InetSocketAddress> {
        val host = if (!localAllowed) emptyList() else
            try { DirectConnection.hostCandidates(socket) } catch (_: java.net.SocketException) { emptyList() }
        val public = STUN.asSequence().mapNotNull { (name, port) ->
            // A name that does not resolve gives an unresolved address, which Android refuses to send to.
            try { DirectConnection.reflexiveCandidate(socket, InetSocketAddress(name, port), STUN_WAIT_MS, elapsed) }
            catch (_: java.io.IOException) { null } catch (_: IllegalArgumentException) { null }
        }.firstOrNull()
        return host + listOfNotNull(public)
    }

    private const val STUN_WAIT_MS = 1_500
}
