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

import com.goldenageretro.peer.meet.RelayFileCapability
import java.net.URI
import java.net.URISyntaxException
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent

/**
 * The BBS's decisions, voice mail, boards and name, loaded once and written after every change (INV-275; BBS-SERVICE.md §3).
 *
 * [open] loads what [BbsStateStore] holds: trust decisions, the voice-mail switch, greeting and messages, the boards and
 * their posts, the BBS's name and welcome. What could not be read is reported in [notices] for the SYSOP, never silently
 * dropped. [persist] writes only when something changed; audio and each board's posts are kept in their own files beside
 * the state (posts would not fit its size), and files no longer named are deleted only after the state that stopped
 * naming them is written. On/off and kicks are never part of it: the BBS is off at every start (INV-140).
 *
 * The state also keeps the highest time its clock has shown, to the minute ([highWater]; baseline 530, INV-222): the app
 * keeps its [SteadyClock] at or above it after a restart, so a clock set back while Goldenage was not running extends no
 * approval, cool-down or age by more than that minute and whatever ran since the last write.
 */
class BbsState private constructor(
    private val store: BbsStateStore,
    private val clock: () -> Long,
    val trust: TrustStore,
    val voice: VoiceMailbox,
    val boards: BoardStore,
    notices: List<Notice>,
    /** The shared files, by reference (IMPLEMENTATION-BASELINE-88; INV-304). */
    val files: FileAreas = FileAreas(),
) {
    /** The high-water mark this state was saved with (0 when it never was, or was saved before the mark was kept). */
    var highWater: Long = 0
        private set
    @Volatile private var openedNotices = notices
    val notices: List<Notice> get() = openedNotices
    private var unreadableRecovery: BbsRecovery.Pending? = null
    private var pendingAcknowledgment: List<Notice>? = null

    /** An accepted dismissal whose independent journal is not durable; ordinary saves never clear it. */
    @Volatile var acknowledgmentProblem: java.io.IOException? = null
        private set

    /** Only this shown occurrence; a failed durable write keeps its notice and throws the actual I/O error. */
    @Synchronized fun acknowledgeUnreadable(shown: List<Notice>): Boolean {
        val pending = unreadableRecovery
        if (shown !== notices || pending == null || !pending.any) return false
        pendingAcknowledgment = shown
        return writeAcknowledgment(pending)
    }

    /** Retry only an explicitly accepted occurrence, never an unseen warning. */
    @Synchronized fun retryUnreadableAcknowledgment(): Boolean {
        val pending = unreadableRecovery
        return if (pending != null && pendingAcknowledgment === notices) writeAcknowledgment(pending) else false
    }

    private fun writeAcknowledgment(pending: BbsRecovery.Pending): Boolean {
        try {
            val acknowledged = store.recovery.acknowledge(pending)
            if (acknowledged) {
                openedNotices = emptyList()
                unreadableRecovery = null
            } else {
                // New damage invalidates the earlier request; show it until the SYSOP accepts it separately.
                publishRecovery(store.recovery.pending())
            }
            pendingAcknowledgment = null
            acknowledgmentProblem = null
            return acknowledged
        } catch (e: java.io.IOException) {
            acknowledgmentProblem = e
            throw e
        }
    }

    private fun publishRecovery(recovery: BbsRecovery.Pending) {
        unreadableRecovery = recovery
        openedNotices = listOfNotNull(
            if (recovery.count > 0) Notice.Unreadable(recovery.count) else null,
            if (recovery.audio > 0) Notice.AudioSkipped(recovery.audio) else null,
            if (recovery.boards > 0) Notice.BoardPostsLost(recovery.boards) else null,
        )
    }

    /** The name callers see, and the welcome they are greeted with; null until the SYSOP chooses them. */
    var name: String? = null
        set(value) { field = value?.let(CallFrame::cleanName)?.ifEmpty { null } }
    var welcome: String? = null
        set(value) { field = value?.let(SessionProtocol::cleanText) }
    /** The Green screen look instead of the 1990s one, the SYSOP's choice in Manage my BBS (the approved drawings; baseline 80). */
    var green: Boolean = false
    /** The call sounds (dial, ring, the dial-up connection, busy), on unless the SYSOP turns them off (INV-213). */
    var sounds: Boolean = true
    /** The Goldenage BBS folder the person picked once (a content address on Android), or null until chosen (baseline 90). */
    var folder: String? = null

    /** Consent is for actors constructed after this exact revision is acknowledged, never a live retarget. */
    enum class RelayConsent { KEEP, PERMIT, DISABLE }
    enum class RelayWrite { DURABLE, PENDING, FAILED }

    /** Opaque process-local identity; neither its identity nor a live session is serialized. */
    class RelayEdit internal constructor(internal val draft: String, internal val permission: String?)
    sealed class RelayEditRequest {
        class Reserved(val edit: RelayEdit) : RelayEditRequest()
        data object TooLarge : RelayEditRequest()
        data object InvalidText : RelayEditRequest()
        data object InvalidPermission : RelayEditRequest()
    }

    /** No endpoint-bearing toString: endpoint text belongs only in the owner's ordinary settings field. */
    class RelayPolicy(val draft: String, val valid: Boolean, val permitted: Boolean,
        val write: RelayWrite, val problem: java.io.IOException?)
    private data class RelayTuple(val draft: String, val permission: String?)
    private class RelaySnapshot(val tuple: RelayTuple, val edit: RelayEdit?)
    private val relayLock = Any()
    private var relayLatest: RelayEdit? = null
    private var relayApplied: RelayEdit? = null
    private var relayAdmitted = RelayTuple("", null)
    private var relayAcknowledged = relayAdmitted
    private var relayAcknowledgedEdit: RelayEdit? = null
    private var relayFailureEdit: RelayEdit? = null
    private var relayFailure: java.io.IOException? = null

    /** Cheap local reservation before delayed actor work; no DNS, storage, facade lock or actor wait. */
    fun reserveRelayEdit(draft: String, consent: RelayConsent = RelayConsent.KEEP): RelayEditRequest {
        if (draft.length > MAX_RELAY_DRAFT_UTF8) return RelayEditRequest.TooLarge
        if (!wellFormedRelayText(draft)) return RelayEditRequest.InvalidText
        if (!boundedRelayDraft(draft)) return RelayEditRequest.TooLarge
        val canonical = canonicalRelay(draft)
        if (consent == RelayConsent.PERMIT && canonical == null) return RelayEditRequest.InvalidPermission
        return synchronized(relayLock) {
            val previous = relayLatest?.permission ?: relayAdmitted.permission.takeIf { relayLatest == null }
            val permission = when (consent) {
                RelayConsent.KEEP -> previous?.takeIf { it == canonical }
                RelayConsent.PERMIT -> canonical
                RelayConsent.DISABLE -> null
            }
            RelayEditRequest.Reserved(RelayEdit(draft, permission).also { relayLatest = it })
        }
    }

    /** Only the state authority (running actor or serialized offline facade) applies and then persists. */
    fun applyRelayEdit(edit: RelayEdit): Boolean = synchronized(relayLock) {
        if (relayLatest !== edit) return@synchronized false
        relayAdmitted = RelayTuple(edit.draft, edit.permission)
        relayApplied = edit
        relayFailureEdit = null
        relayFailure = null
        true
    }

    /** Desired policy is separate from the tuple an earlier actor already captured. */
    fun relayPolicy(): RelayPolicy = synchronized(relayLock) {
        val tuple = relayLatest?.let { RelayTuple(it.draft, it.permission) } ?: relayAdmitted
        val durable = relayDurable(tuple)
        val problem = relayFailure.takeIf { !durable && relayApplied === relayLatest && relayFailureEdit === relayLatest }
        RelayPolicy(tuple.draft, canonicalRelay(tuple.draft) != null, tuple.permission != null,
            if (durable) RelayWrite.DURABLE else if (problem != null) RelayWrite.FAILED else RelayWrite.PENDING, problem)
    }

    /** Called through the existing state authority immediately before constructing a new host/caller. */
    fun relayEndpointForNewActor(): RelayFileCapability.Endpoint? = synchronized(relayLock) {
        val tuple = relayLatest?.let { RelayTuple(it.draft, it.permission) } ?: relayAdmitted
        if (!relayDurable(tuple) || tuple.permission == null || canonicalRelay(tuple.draft) != tuple.permission) null
        else RelayFileCapability.Endpoint.fromLocalPolicy(URI(tuple.permission))
    }

    private fun relayDurable(tuple: RelayTuple): Boolean = relayApplied === relayLatest &&
        relayAcknowledgedEdit === relayLatest && relayAdmitted == tuple && relayAcknowledged == tuple

    private fun relaySnapshot(): RelaySnapshot = synchronized(relayLock) { RelaySnapshot(relayAdmitted, relayApplied) }

    /** How many friends may be on at once (1–10), the SYSOP's choice kept across restarts (INV-275, INV-289). */
    var limit: Int = 1
        set(value) { require(value in 1..BbsHost.MAX_FRIENDS); field = value }

    /**
     * The SYSOP's own name and welcome, kept exactly as callers will read them (INV-283). False, and nothing changed, when
     * the name is empty or longer than [CallFrame.MAX_NAME_CHARS] characters or the welcome is empty or too long: refused,
     * never cut or dropped (found 2026-09-29: a too-long welcome was dropped and the BBS fell back to the default one).
     */
    fun rename(name: String, welcome: String): Boolean {
        val cleanName = CallFrame.stripUnsafe(name).trim()
        if (cleanName.isEmpty() || cleanName.codePointCount(0, cleanName.length) > CallFrame.MAX_NAME_CHARS) return false
        val cleanWelcome = SessionProtocol.cleanText(welcome) ?: return false
        this.name = cleanName
        this.welcome = cleanWelcome
        return true
    }

    val notice: Notice? get() = notices.firstOrNull()
    /** Something about the saved state the SYSOP should be told once. */
    sealed class Notice {
        /** Damaged state copies were retained; another valid state may still be available. */
        class Unreadable(val keptAside: Int) : Notice()
        /** Some voice audio could not be verified and was not loaded. */
        class AudioSkipped(val count: Int) : Notice()
        /** Some boards' posts could not be read; the boards are kept, empty. */
        class BoardPostsLost(val boards: Int) : Notice()
    }

    private var lastSaved: Map<String, Any?>? = null
    private val lastPosts = HashMap<String, String>()

    /** Failed durability belongs to this state, including while its BBS is off; never serialized (INV-90/275). */
    @Volatile var writeProblem: java.io.IOException? = null
        private set

    /** The clock's time to the minute, never below the saved mark: it changes, and so is written, at most once a minute. */
    private fun mark(): Long = maxOf(highWater, clock() / MARK_STEP_MS * MARK_STEP_MS)

    private fun form(relay: RelayTuple = relaySnapshot().tuple): Map<String, Any?> = mapOf("version" to 1L,
        "trust" to trust.save(), "voice" to voice.save(), "boards" to boards.save(), "name" to name,
        "welcome" to welcome, "limit" to limit.toLong(), "green" to green, "sounds" to sounds,
        "files" to files.save(), "folder" to folder, "clock" to mark(),
        "relayEndpoint" to relay.draft, "relayPermission" to relay.permission)

    private fun postTexts(): Map<String, String> = boards.all().associate { it.id to Json.write(mapOf("posts" to boards.postsForm(it.id))) }

    @Synchronized fun persist() {
        val relay = relaySnapshot()
        try {
            persistState(relay.tuple)
            synchronized(relayLock) {
                relayAcknowledged = relay.tuple
                relayAcknowledgedEdit = relay.edit
                if (relayFailureEdit === relay.edit) { relayFailureEdit = null; relayFailure = null }
            }
            writeProblem = null
        } catch (e: java.io.IOException) {
            writeProblem = e
            synchronized(relayLock) {
                // Unrelated later writes never revoke an unchanged acknowledged endpoint revision.
                if (relayAcknowledged != relay.tuple || relayAcknowledgedEdit !== relay.edit) {
                    relayFailureEdit = relay.edit
                    relayFailure = e
                }
            }
            throw e
        }
    }

    /** The original durable sequence; failed writes leave the desired values and prior acknowledgment intact. */
    private fun persistState(relay: RelayTuple) {
        val postTexts = postTexts()
        val state = form(relay)
        if (state == lastSaved && postTexts == lastPosts) return
        val wanted = HashMap<String, ByteArray>()
        voice.greeting?.let { wanted[audioName(it)] = it }
        voice.messages().forEach { wanted[audioName(it.audio)] = it.audio }
        for ((name, bytes) in wanted) if (store.readFile(name)?.contentEquals(bytes) != true) store.writeFile(name, bytes)
        for ((id, text) in postTexts) if (lastPosts[id] != text) {
            store.writeFile(boardFile(id), text.toByteArray(Charsets.UTF_8))
            store.payloadRecovery.verified("b", id)
        }
        voice.audioReferences().forEach { store.payloadRecovery.verified("a", it.recoveryKey) }
        store.save(state)
        highWater = state["clock"] as Long
        lastPosts.keys.filter { it !in postTexts }.forEach { store.deleteFile(boardFile(it)) }
        lastPosts.clear(); lastPosts.putAll(postTexts)
        // Audio no longer named is removed only after the state that stopped naming it is safely written.
        lastSaved?.let { before -> named(before).filter { it !in wanted.keys }.forEach(store::deleteFile) }
        lastSaved = state
    }

    companion object {
        const val MAX_RELAY_DRAFT_UTF8 = 2048

        private fun boundedRelayDraft(draft: String): Boolean = draft.length <= MAX_RELAY_DRAFT_UTF8 &&
            draft.toByteArray(Charsets.UTF_8).size <= MAX_RELAY_DRAFT_UTF8

        private fun wellFormedRelayText(draft: String): Boolean {
            var index = 0
            while (index < draft.length) {
                val character = draft[index++]
                if (character.isHighSurrogate()) {
                    if (index == draft.length || !draft[index].isLowSurrogate()) return false
                    index++
                } else if (character.isLowSurrogate()) return false
            }
            return true
        }

        private fun canonicalRelay(draft: String): String? = try {
            RelayFileCapability.Endpoint.fromLocalPolicy(URI(draft))?.uri?.toASCIIString()
        } catch (_: URISyntaxException) { null }

        private fun admittedRelay(state: Map<String, Any?>): Boolean {
            val draft = state["relayEndpoint"] ?: ""
            val permission = state["relayPermission"]
            return draft is String && boundedRelayDraft(draft) && wellFormedRelayText(draft) &&
                (permission == null || permission is String && permission == canonicalRelay(draft))
        }

        private fun boardFile(id: String) = "board-$id.json"

        private fun audioName(bytes: ByteArray) = "voice-" + NostrEvent.hex(VoiceMailbox.sha256(bytes)) + ".ogg"

        private fun named(state: Map<String, Any?>): Set<String> {
            val voice = state["voice"] as? Map<*, *> ?: return emptySet()
            val shas = listOfNotNull(voice["greeting"] as String?) + (voice["messages"] as List<*>).map { (it as Map<*, *>)["sha256"] as String }
            return shas.map { "voice-$it.ogg" }.toSet()
        }

        /** The high-water mark moves in whole minutes (baseline 530). */
        const val MARK_STEP_MS = 60_000L

        private fun empty(store: BbsStateStore, clock: () -> Long, notices: List<Notice>) =
            BbsState(store, clock, TrustStore(clock), VoiceMailbox(clock), BoardStore(clock), notices)

        private fun postsFile(store: BbsStateStore, id: String): List<*>? = store.readFile(boardFile(id))?.let { bytes ->
            try { (Json.parse(String(bytes, Charsets.UTF_8)) as? Map<*, *>)?.get("posts") as? List<*> } catch (_: Exception) { null }
        }

        /** [resolve] finds a shared file's source again from its reference (none in tests that share no files). */
        fun open(store: BbsStateStore, clock: () -> Long, resolve: (String) -> FileAreas.Source? = { null }): BbsState {
            val state = loadState(store, clock, resolve)
            val recovery = store.recovery.pending()
            state.publishRecovery(recovery)
            return state
        }

        private fun loadState(store: BbsStateStore, clock: () -> Long, resolve: (String) -> FileAreas.Source?): BbsState = when (val loaded = store.load()) {
            is BbsStateStore.Load.Empty -> empty(store, clock, emptyList())
            is BbsStateStore.Load.Unreadable -> empty(store, clock, listOf(Notice.Unreadable(loaded.keptAside.size)))
            // Checksummed but not of a shape this version saves: kept aside before any nested restore or payload
            // incident bookkeeping, never restored as silent defaults (baseline 111).
            is BbsStateStore.Load.Loaded if !admitted(loaded.state) ->
                empty(store, clock, listOf(Notice.Unreadable(store.keepAside().size)))
            is BbsStateStore.Load.Loaded -> {
                val trust = (loaded.state["trust"] as? Map<*, *>)?.let { raw ->
                    val typed = raw.entries.mapNotNull { (k, v) -> (k as? String)?.let { it to v } }.toMap()
                    if (typed.size == raw.size) TrustStore.restore(clock, typed) else null
                }
                val voice = (loaded.state["voice"] as? Map<*, *>)?.let { raw ->
                    val form = raw.entries.mapNotNull { (k, v) -> (k as? String)?.let { it to v } }.toMap()
                    if (form.size != raw.size) null else VoiceMailbox.restore(clock, form) { sha ->
                        if (sha.matches(Regex("[0-9a-f]{64}"))) store.readFile("voice-$sha.ogg") else null
                    }
                }
                val boards = BoardStore.restore(clock, loaded.state["boards"] as? List<*> ?: emptyList<Any?>()) { id -> postsFile(store, id) }
                // Saved before files were kept: none shared.
                val files = when (val form = loaded.state["files"]) { null -> FileAreas(); is Map<*, *> -> FileAreas.restore(form, resolve); else -> null }
                // Checksummed but not understood: kept aside like an unreadable copy, never overwritten by the next saves.
                if (trust == null || voice == null || boards == null || files == null) empty(store, clock, listOf(Notice.Unreadable(store.keepAside().size)))
                else BbsState(store, clock, trust, voice.mailbox, boards.boards, listOfNotNull(
                    if (voice.skipped > 0) Notice.AudioSkipped(voice.skipped) else null,
                    if (boards.lostBoards > 0) Notice.BoardPostsLost(boards.lostBoards) else null,
                ), files).also { state ->
                    restorePayloadEvidence(store, voice, boards)
                    restoreChoices(state, loaded.state)
                    // Saved before the mark was kept: none, and the clock is taken as it reads.
                    state.highWater = loaded.state["clock"] as? Long ?: 0
                    // What was loaded counts as written: nothing is rewritten until it changes.
                    state.lastPosts.putAll(state.postTexts())
                    state.lastSaved = state.form()
                    state.relayAcknowledged = state.relayAdmitted
                }
            }
        }

        /**
         * Each present root value is of the kind [form] saves; absent or null optional values keep their legacy
         * defaults and unknown extra fields stay admissible. The limit's range is checked on the saved Long, before
         * narrowing (a wrapped 2^32+1 must not become 1).
         */
        private fun admitted(state: Map<String, Any?>): Boolean {
            fun present(key: String, kind: (Any) -> Boolean) = state[key]?.let(kind) ?: true
            return state["trust"] is Map<*, *> && state["voice"] is Map<*, *> &&
                present("boards") { it is List<*> } && present("files") { it is Map<*, *> } &&
                listOf("name", "welcome", "folder").all { key -> present(key) { it is String } } &&
                listOf("green", "sounds").all { key -> present(key) { it is Boolean } } &&
                present("limit") { it is Long && it in 1L..BbsHost.MAX_FRIENDS.toLong() } &&
                present("clock") { it is Long && it >= 0 } && admittedRelay(state)
        }

        /** Restore admitted ordinary choices, preserving missing/null legacy defaults without writing new state. */
        private fun restoreChoices(state: BbsState, saved: Map<String, Any?>) {
            state.name = saved["name"] as? String
            state.welcome = saved["welcome"] as? String
            state.green = saved["green"] == true
            // Saved before sounds were kept: on, the default.
            state.sounds = saved["sounds"] != false
            state.folder = saved["folder"] as? String
            state.relayAdmitted = RelayTuple(saved["relayEndpoint"] as? String ?: "", saved["relayPermission"] as? String)
            // Saved before the limit was kept: 1, the default (found 2026-09-29, INV-289). Admitted in range.
            (saved["limit"] as? Long)?.let { state.limit = it.toInt() }
        }

        /** Retain payload incidents before this restored owner can publish replacement audio or posts. */
        private fun restorePayloadEvidence(
            store: BbsStateStore, voice: VoiceMailbox.Restored, boards: BoardStore.Restored,
        ) {
            for (reference in voice.references) {
                if (reference.verified) store.payloadRecovery.verified("a", reference.recoveryKey)
                else store.payloadRecovery.damaged("a", reference.recoveryKey,
                    reference.sha.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
                        ?.let { store.payloadFile("voice-$it.ogg") })
            }
            for (board in boards.boards.all()) {
                if (board.id in boards.lostIds) {
                    store.payloadRecovery.damaged("b", board.id, store.payloadFile(boardFile(board.id)))
                } else store.payloadRecovery.verified("b", board.id)
            }
        }
    }
}
