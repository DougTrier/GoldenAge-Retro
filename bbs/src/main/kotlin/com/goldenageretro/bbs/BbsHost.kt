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

import com.goldenageretro.bbs.SessionProtocol.Decoded
import com.goldenageretro.peer.relay.NostrEvent

/**
 * The SYSOP's side of connected sessions: the BBS as the hub (contract §6–§7; IMPLEMENTATION-BASELINE-67; INV-140,
 * INV-141, INV-142, INV-144, INV-145, INV-211, INV-260).
 *
 * - **How many:** at most [limit] friends at once (1–10, default 1); over it a friend hears FULL. Lowering the limit drops
 *   nobody. A friend whose connection drops (not kicked) keeps their place for [GRACE_MS].
 * - **The SYSOP's controls act at once** on a connected friend: Pause, Remove trust, Block and Kick each close the channel;
 *   Kick gives no grace and refuses the redial ([TrustStore]). A time-limited approval that ends closes with "time up".
 * - **Chat** goes to every connected friend; **boards** only to friends allowed on them; a private board a friend is not
 *   assigned to is answered exactly as a board that does not exist. Text is cleaned and at most 500 characters; one
 *   message a second per friend. Posts are stored only here.
 * - A malformed message closes that friend's channel; an unknown type is ignored and counted.
 * - **Clocks** (baseline 530; INV-222, INV-322): the grace and the chat rate run on [clock], the monotonic clock; whether an
 *   approval is over is the [TrustStore]'s own (saved-time) clock; chat lines and upload partial-file ages use [stamps], the
 *   app's [SteadyClock]. A clock change never frees a held place early nor holds it for ever.
 *
 * Single-threaded: the owner calls every method from one thread.
 */
class BbsHost(
    var name: String,
    var welcome: String,
    val trust: TrustStore,
    val boards: BoardStore,
    private val clock: () -> Long,
    val files: FileAreas = FileAreas(),
    /** Times shown or kept: chat lines and the age of an upload's partial file (the app's [SteadyClock]). */
    private val stamps: () -> Long = clock,
) {
    private var relayReceivingOwner: RelayReceiveOwner? = null
    private var relayReceivingAttached = false
    private var relayReceivingUsed = false

    internal fun attachRelayReceivingOwner(owner: RelayReceiveOwner): Boolean {
        if (relayReceivingAttached || relayReceivingUsed || owner.targetRole != RelayReceiveOwner.Role.HOST ||
            !files.attachRelayReceivingOwner(owner)) return false
        relayReceivingAttached = true
        relayReceivingOwner = owner
        return true
    }

    /** Real actor forwarding, including an explicit disabled guard if its registry cannot be attached. */
    internal fun requireAsyncRelayReceiving(owner: RelayReceiveOwner): Boolean {
        val attached = attachRelayReceivingOwner(owner)
        transfers.requireAsyncReceiving(if (attached) owner else null)
        return attached
    }
    internal fun receiveRelayCompletion(event: RelayReceiveOwner.Completion): Boolean = transfers.receiveCompletion(event)
    internal fun advanceRelayReceiving(): Boolean = transfers.advanceReceiving()
    internal fun detachRelayReceiving() { relayReceivingOwner?.let(files::detachRelayReceivingOwner) }

    /** Fixed backend supplied after preparation; no resolver, permit, stream or directory work here. */
    fun prepareRelayReceivingTarget(folder: InboxFolder, label: String): FileAreas.RelayUploadTarget? {
        relayReceivingUsed = true
        val owner = relayReceivingOwner ?: return null
        if (!files.isRelayReceivingOwnerCurrent(owner)) return null
        return FileInbox.forHostRelayTarget(folder, label, stamps, owner)?.let { FileAreas.RelayUploadTarget(it) }
    }
    /** One connected friend's channel (a Rendezvous in the app; in-memory in tests). */
    interface Channel {
        fun send(message: ByteArray): Boolean
        fun close()
        /** File bytes on the bulk channel; false when there is no room now (the host tries again on the next pump). */
        fun sendBulk(message: ByteArray): Boolean = false
        /** Whether files can move now; selected relay operations also require their separate confirmed context. */
        val canSendFiles: Boolean get() = false
        /** Optional selected file route. Defaults retain the old direct-only protocol. */
        val publicStreamFiles: Boolean get() = false
        val relayFileControlOnly: Boolean get() = false
        val relayFileLimit: Long? get() = null
        fun sendFileControl(message: ByteArray): Boolean = false
        fun sendFileBulk(message: ByteArray): Boolean = false
    }

    class Friend internal constructor(val fingerprint: ByteArray, val name: String, internal val channel: Channel) {
        val key: String = NostrEvent.hex(fingerprint)
        internal var lastMessageAt = Long.MIN_VALUE / 2
    }

    data class ChatLine(val fromName: String, val fromKey: String?, val text: String, val at: Long)

    private val friends = LinkedHashMap<String, Friend>()
    private val held = HashMap<String, Long>()
    private val chat = ArrayDeque<ChatLine>()
    private val transfers = HostTransfers(files, stamps, clock)

    /** How many friends may be connected at once, 1 to 10. Lowering it drops nobody (INV-141). */
    var limit = 1
        set(value) { require(value in 1..MAX_FRIENDS); field = value }

    /** Messages of a type this BBS does not know: ignored and counted (contract §7). */
    var unknown = 0L
        private set

    fun connected(): List<Friend> = friends.values.toList()

    /** This session's live chat, newest last; kept only while the BBS is on. */
    fun chatLog(): List<ChatLine> = chat.toList()

    /** An approved friend's channel opened. False (and FULL sent) when there is no place for them. */
    fun join(fingerprint: ByteArray, friendName: String, channel: Channel): Boolean {
        relayReceivingUsed = true
        val key = NostrEvent.hex(fingerprint)
        pruneHeld()
        friends.remove(key)?.let {
            transfers.end(it)
            it.channel.close() // retire the old transfers before a reconnect owns the same peer key
        }
        val holdingOwnPlace = held.remove(key) != null
        if (!holdingOwnPlace && friends.size + held.size >= limit) {
            channel.send(SessionProtocol.encode(SessionProtocol.FULL))
            channel.close()
            return false
        }
        val friend = Friend(fingerprint, shownName(fingerprint, key, friendName), channel)
        friends[key] = friend
        transfers.joined(friend)
        channel.send(SessionProtocol.encode(SessionProtocol.WELCOME, linkedMapOf(
            "name" to name, "text" to welcome, "caps" to listOf("CHAT", "BOARDS", "BROWSE", "DOWNLOAD", "UPLOAD"),
            "boards" to listing(key), "areas" to if (transfers.relayControlOnly(friend)) emptyList<Any>() else transfers.areas(key))))
        return true
    }

    /** The friend's connection dropped without a kick: their place is held for [GRACE_MS]. */
    fun dropped(fingerprint: ByteArray) {
        val key = NostrEvent.hex(fingerprint)
        friends.remove(key)?.let { transfers.end(it); held[key] = clock() }
    }

    /** File bytes from a friend's bulk channel (uploads). */
    fun receiveBulk(fingerprint: ByteArray, bytes: ByteArray) {
        val friend = friends[NostrEvent.hex(fingerprint)] ?: return
        transfers.receiveBulk(friend, bytes) { type, fields -> send(friend, type, fields) }
    }

    /** Moves file bytes as the channels have room; the owner calls it in its loop. */
    fun pump() {
        val current = friends.values.toList()
        transfers.pumpFiles(current)
        transfers.pump(current) { friend, type, fields -> send(friend, type, fields) }
    }

    private fun fileOwner(fingerprint: ByteArray, owner: Channel): Friend? =
        friends[NostrEvent.hex(fingerprint)]?.takeIf { it.channel === owner }

    fun receiveFileControl(fingerprint: ByteArray, owner: Channel, bytes: ByteArray) {
        val friend = fileOwner(fingerprint, owner) ?: return
        if (!transfers.relayControlOnly(friend)) return
        when (val message = SessionProtocol.decode(bytes, SessionProtocol.FILE_TYPES + SessionProtocol.NOT_FOUND)) {
            is Decoded.Message -> transfers.receiveFileControl(friend, message)
            is Decoded.Malformed -> transfers.fileRouteEnded(friend, "malformed-file-control")
            is Decoded.Unknown -> unknown++
        }
    }
    fun receiveFileBulk(fingerprint: ByteArray, owner: Channel, bytes: ByteArray) {
        fileOwner(fingerprint, owner)?.let { transfers.receiveFileBulk(it, bytes) }
    }
    fun fileRouteEnded(fingerprint: ByteArray, owner: Channel, reason: String) {
        fileOwner(fingerprint, owner)?.let { transfers.fileRouteEnded(it, reason) }
    }
    fun fileRoutePending(fingerprint: ByteArray, owner: Channel): Boolean =
        fileOwner(fingerprint, owner)?.let(transfers::filePending) ?: false
    fun fileRouteDispositions(fingerprint: ByteArray, owner: Channel): Map<String, RelayFileDisposition> =
        fileOwner(fingerprint, owner)?.let(transfers::fileDispositions).orEmpty()
    /** Explicit initial punch outcome only; never used to revive a failed selected route. */
    fun refreshFileAreas(fingerprint: ByteArray, owner: Channel, resolvedDirect: Boolean = false): Boolean =
        fileOwner(fingerprint, owner)?.let { transfers.refreshFileAreas(it, resolvedDirect) } ?: false

    fun receive(fingerprint: ByteArray, bytes: ByteArray) {
        val friend = friends[NostrEvent.hex(fingerprint)] ?: return
        when (val d = SessionProtocol.decode(bytes, KNOWN)) {
            is Decoded.Malformed -> disconnect(friend, null)
            is Decoded.Unknown -> unknown++
            is Decoded.Message -> handle(friend, d)
        }
    }

    private fun handle(friend: Friend, m: Decoded.Message) {
        if (transfers.handle(friend, m, { type, fields -> send(friend, type, fields) }, { disconnect(friend, null) })) return
        when (m.type) {
            // Hung up on purpose: gone now, the place free for someone else (found on the real Odin-Flip call).
            SessionProtocol.LEAVE -> disconnect(friend, null)
            SessionProtocol.BOARDS_GET -> send(friend, SessionProtocol.BOARDS, mapOf("boards" to listing(friend.key)))
            SessionProtocol.POSTS_GET -> {
                val board = m.fields["board"] as? String ?: return disconnect(friend, null)
                if (!boards.open(board, friend.key)) return send(friend, SessionProtocol.NOT_FOUND, mapOf("board" to board))
                // The newest posts that fit one message (baseline 1096): a full board holds far more than one.
                val shown = SessionProtocol.fitting(boards.posts(board).map(::postMap), newest = true) {
                    SessionProtocol.encodeUnchecked(SessionProtocol.POSTS, mapOf("board" to board, "posts" to it))
                }
                send(friend, SessionProtocol.POSTS, mapOf("board" to board, "posts" to shown))
            }
            SessionProtocol.CHAT_SEND, SessionProtocol.POST -> {
                val raw = m.fields["text"] as? String ?: return disconnect(friend, null)
                val now = clock()
                if (now - friend.lastMessageAt < RATE_MS) return send(friend, SessionProtocol.NOTICE, mapOf("text" to "slow-down"))
                val text = SessionProtocol.cleanText(raw) ?: return send(friend, SessionProtocol.NOTICE, mapOf("text" to "too-long-or-empty"))
                friend.lastMessageAt = now
                if (m.type == SessionProtocol.CHAT_SEND) broadcastChat(friend.name, friend.key, text)
                else {
                    val board = m.fields["board"] as? String ?: return disconnect(friend, null)
                    if (!boards.open(board, friend.key)) return send(friend, SessionProtocol.NOT_FOUND, mapOf("board" to board))
                    val post = boards.addPost(board, friend.name, friend.key, text) ?: return
                    tellBoard(board, SessionProtocol.POSTED, mapOf("board" to board, "post" to postMap(post)))
                }
            }
        }
    }

    // ---- the SYSOP ----------------------------------------------------------------------------------------------------

    fun sysopChat(text: String) { SessionProtocol.cleanText(text)?.let { broadcastChat(name, null, it) } }

    fun kick(fingerprint: ByteArray) { trust.kick(fingerprint); friends[NostrEvent.hex(fingerprint)]?.let { disconnect(it, "kicked") } }
    fun pause(fingerprint: ByteArray) { trust.pause(fingerprint); friends[NostrEvent.hex(fingerprint)]?.let { disconnect(it, "closed") } }
    fun revoke(fingerprint: ByteArray) { trust.revoke(fingerprint); friends[NostrEvent.hex(fingerprint)]?.let { disconnect(it, "closed") } }
    fun block(fingerprint: ByteArray) { trust.block(fingerprint); friends[NostrEvent.hex(fingerprint)]?.let { disconnect(it, "closed") } }

    /** Turning the BBS off closes every session (INV-140); kicks last only while it was on. */
    fun turnOff() {
        friends.values.toList().forEach { disconnect(it, "closed") }
        held.clear(); chat.clear()
        trust.bbsTurnedOff()
    }

    fun createBoard(boardName: String, isPrivate: Boolean): BoardStore.Board = boards.create(boardName, isPrivate).also { refreshListings() }

    fun renameBoard(id: String, boardName: String) { boards.rename(id, boardName); refreshListings() }

    fun removeBoard(id: String) {
        val couldSee = friends.values.filter { boards.open(id, it.key) }
        boards.remove(id)
        couldSee.forEach { send(it, SessionProtocol.BOARD_GONE, mapOf("board" to id)) }
        refreshListings()
    }

    fun assign(id: String, fingerprint: ByteArray) { boards.assign(id, NostrEvent.hex(fingerprint)); refreshListings() }

    /** Access removed takes effect at once, mid-session included (INV-211). */
    fun unassign(id: String, fingerprint: ByteArray) {
        val key = NostrEvent.hex(fingerprint)
        val had = boards.open(id, key)
        boards.unassign(id, key)
        if (had && !boards.open(id, key)) friends[key]?.let { send(it, SessionProtocol.BOARD_GONE, mapOf("board" to id)) }
        refreshListings()
    }

    fun deletePost(boardId: String, postId: String) { boards.deletePost(boardId, postId) }

    // ---- the SYSOP's file areas (baseline 88): every change reaches connected friends' lists at once (INV-211) ----------

    fun createArea(areaName: String, isPrivate: Boolean): FileAreas.Area = files.createArea(areaName, isPrivate).also { refreshAreas() }
    fun renameArea(id: String, areaName: String) { files.renameArea(id, areaName); refreshAreas() }
    fun removeArea(id: String) { files.removeArea(id); refreshAreas() }
    fun assignArea(id: String, fingerprint: ByteArray) { files.assign(id, NostrEvent.hex(fingerprint)); refreshAreas() }
    fun unassignArea(id: String, fingerprint: ByteArray) { files.unassign(id, NostrEvent.hex(fingerprint)); refreshAreas() }
    fun setAreaUploads(id: String, on: Boolean) { files.setUploads(id, on); refreshAreas() }
    fun share(areaId: String, fileName: String, source: FileAreas.Source, sha256: ByteArray, ref: String): FileAreas.Entry =
        files.publish(areaId, fileName, source, sha256, ref)
    fun unshare(id: String) { files.unpublish(id) }

    private fun refreshAreas() = friends.values.forEach {
        if (transfers.relayControlOnly(it)) transfers.refreshFileAreas(it, false)
        else send(it, SessionProtocol.AREAS, mapOf("areas" to transfers.areas(it.key)))
    }

    /** Timers: approvals that end close their friend's channel with "time up"; held places expire. */
    fun tick() {
        friends.values.toList().forEach { f -> if (trust.approvalOver(f.fingerprint)) disconnect(f, "time-up") }
        pruneHeld()
    }

    // ---- internals ----------------------------------------------------------------------------------------------------

    private fun pruneHeld() { val now = clock(); held.values.removeAll { now - it >= GRACE_MS } }

    private fun disconnect(friend: Friend, reason: String?) {
        friends.remove(friend.key)
        transfers.end(friend)
        if (reason != null) friend.channel.send(SessionProtocol.encode(SessionProtocol.BYE, mapOf("reason" to reason)))
        friend.channel.close()
    }

    /**
     * The name other friends see (audit A-20, INV-605): the one kept when the SYSOP approved this device, not whatever the
     * caller sends this time, so an approved friend cannot appear as the SYSOP or as another friend. A name that still
     * matches the BBS's own or a connected friend's is marked with the end of this device's BBS number.
     */
    private fun shownName(fingerprint: ByteArray, key: String, offered: String): String {
        val chosen = trust.nameOf(fingerprint) ?: CallFrame.cleanName(offered)
        val taken = friends.values.filter { it.key != key }.map { it.name.lowercase() } + name.lowercase()
        val base = chosen.ifEmpty { "Friend" }
        return if (base.lowercase() in taken) base + " (" + BbsNumber.of(fingerprint).takeLast(4) + ")" else base
    }

    private fun listing(key: String) = boards.visibleTo(key).map { mapOf("id" to it.id, "name" to it.name) }

    private fun refreshListings() = friends.values.forEach { send(it, SessionProtocol.BOARDS, mapOf("boards" to listing(it.key))) }

    private fun postMap(p: BoardStore.Post) = linkedMapOf<String, Any?>("id" to p.id, "from" to p.fromName, "text" to p.text, "at" to p.at)

    private fun broadcastChat(fromName: String, fromKey: String?, text: String) {
        val line = ChatLine(fromName, fromKey, text, stamps())
        chat.addLast(line)
        while (chat.size > MAX_CHAT_LINES) chat.removeFirst()
        friends.values.forEach { send(it, SessionProtocol.CHAT, mapOf("from" to fromName, "text" to text, "at" to line.at)) }
    }

    private fun tellBoard(board: String, type: String, fields: Map<String, Any?>) =
        friends.values.filter { boards.open(board, it.key) }.forEach { send(it, type, fields) }

    /**
     * A reply too large for one message goes as a notice instead (baseline 1096, INV-722): the size check used to throw
     * on the BBS's own thread, which has no handler, and end the app for everyone on the call.
     */
    private fun send(friend: Friend, type: String, fields: Map<String, Any?> = emptyMap()) {
        val bytes = SessionProtocol.encodeUnchecked(type, fields)
        friend.channel.send(if (bytes.size <= SessionProtocol.MAX_BYTES) bytes
            else SessionProtocol.encode(SessionProtocol.NOTICE, mapOf("text" to TOO_LARGE)))
    }

    companion object {
        const val TOO_LARGE = "too-large"
        const val MAX_FRIENDS = 10
        const val GRACE_MS = 10L * 60_000
        const val RATE_MS = 1_000L
        const val MAX_CHAT_LINES = 500
        val KNOWN = setOf(SessionProtocol.CHAT_SEND, SessionProtocol.BOARDS_GET, SessionProtocol.POSTS_GET, SessionProtocol.POST, SessionProtocol.LEAVE,
            SessionProtocol.FILES_GET, SessionProtocol.DOWNLOAD, SessionProtocol.UPLOAD)
    }
}
