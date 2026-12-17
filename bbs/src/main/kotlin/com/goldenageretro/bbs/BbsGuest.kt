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

/** Receiving target attachment is distinct from route READY and from a saved file. */
enum class BbsReceivingTargetState { PREPARING, OFFERED, ATTACHED, UNAVAILABLE, REVOKED, UNKNOWN }

/** Actual storage-worker retirement, never inferred from the actor or service ending. */
data class BbsReceivingRetirement(val workerStarted: Boolean, val workerFinalized: Boolean,
    val workerThreadEnded: Boolean, val cleanupKnown: Boolean, val quarantined: Boolean)

internal fun RelayReceiveOwner.Retirement.receivingSnapshot() =
    BbsReceivingRetirement(workerStarted, workerFinalized, workerThreadEnded, cleanupKnown, quarantined)

/**
 * A friend's side of a connected BBS (contract §7; IMPLEMENTATION-BASELINE-67). Everything from the host is display text:
 * cleaned again here, never opened, never used as a path. A malformed message from the host ends the session.
 */
class BbsGuest(
    /** Where downloads are saved; set once the person chooses their Goldenage BBS folder (baseline 90). */
    var downloads: FileInbox? = null,
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    enum class State { CONNECTING, IN, FULL, ENDED }

    data class Board(val id: String, val name: String)
    data class Post(val id: String, val from: String, val text: String, val at: Long)
    data class ChatLine(val from: String, val text: String, val at: Long)
    data class Area(val id: String, val name: String, val uploads: Boolean)
    data class RemoteFile(val id: String, val name: String, val size: Long)

    private class Download(val transfer: String, val file: String, val incoming: FileInbox.Incoming, val sha256: ByteArray)
    private class Upload(
        val area: String,
        val source: FileAreas.Source,
        val expectedSize: Long,
        var id: String? = null,
        var offset: Long = 0,
        var done: Boolean = false,
    )
    private class EarlyChunk(val offset: Long, val data: ByteArray)

    var areas: List<Area> = emptyList()
        private set
    val files = HashMap<String, List<RemoteFile>>()
    /** Downloads that arrived whole with the right SHA-256, as saved (never overwriting). */
    val downloaded = ArrayList<Received>()
    val downloadsFailed = ArrayList<String>()
    var saveFailureRevision = 0
        private set
    val uploaded = ArrayList<String>()
    /** Receipt revisions outlive the bounded display history; only verified completions advance them. */
    var sentRevision = 0L
        private set
    var savedRevision = 0L
        private set
    var uploadFailed = 0
        private set
    /** Refusals from the host: "needs-direct", "busy", "gone", "not-accepted", "bad-offset". */
    val refusals = ArrayList<String>()
    private fun recordFailedDownload(transfer: String) { downloadsFailed += transfer; saveFailureRevision++ }
    private fun recordSent(name: String) { uploaded += name; sentRevision++ }
    private fun recordSaved(file: Received) { downloaded += file; savedRevision++ }

    private var download: Download? = null
    // Bounded buffer for direct bulk download chunks arriving ahead of DOWNLOAD_START control frame (INV-FA-18).
    private var earlyDownloadId: String? = null
    private val earlyChunks = ArrayList<EarlyChunk>()
    private var earlyBytes = 0
    private var earlyOverflow = false
    // Retained upload abort frame when sendBulk experiences backpressure (INV-FA-19).
    private var pendingUploadAbort: ByteArray? = null

    /** The upload under way: into which area, and how much has been sent of how much (baseline 91). */
    data class Sending(val area: String, val sent: Long, val size: Long)
    val sending: Sending? get() = relay.publicProgress(RelayFileSession.UPLOAD)?.let { Sending(it.reference, it.completed, it.size) }
        ?: upload?.let { Sending(it.area, it.offset, it.expectedSize) }

    /** The download under way: which file, its saved-to-be name, and how much has arrived. */
    data class Progress(val file: String, val name: String, val written: Long, val size: Long)
    val downloading: Progress? get() = relay.publicProgress(RelayFileSession.DOWNLOAD)?.let { Progress(it.reference, it.name, it.completed, it.size) }
        ?: download?.let { Progress(it.file, it.incoming.name, it.incoming.written, it.incoming.size) }
    private var upload: Upload? = null

    var state = State.CONNECTING
        private set
    var bbsName = ""
        private set
    var welcome = ""
        private set
    /** Why the host ended the session: "kicked", "time-up" or "closed"; null otherwise. */
    var endReason: String? = null
        private set
    var boards: List<Board> = emptyList()
        private set
    val chat = ArrayList<ChatLine>()
    val posts = HashMap<String, List<Post>>()
    val gone = ArrayList<String>()
    val notices = ArrayList<String>()
    var unknown = 0L
        private set

    /** Latest refused selected metadata refresh; a refusal never masquerades as an empty successful listing. */
    var relayMetadataRefreshRefusal: SessionProtocol.FileMetadataRefusal? = null
        private set

    /** Optional file-control route, latched until explicit initial DIRECT resolution or file-route end. */
    var relayFileLimit: Long? = null
        set(value) {
            val previous = field
            field = value
            if (relay.route == RelayFileRoute.READY && value != previous) relay.end("relay-unavailable")
            if (value != null) relay.waiting()
        }
    val relayFileResumeSupported: Boolean get() = relay.resumeAdvertised
    internal fun bindResumePeer(peer: String) = relay.bindResumePeer(peer)
    private val relay = RelayFileSession(null, "", { downloads }, elapsed, elapsed, { relayFileLimit },
        onLocalSaved = { recordSaved(it) }, onRemoteSaved = { recordSent(it) }, metadata = { message ->
            when (message.type) {
                SessionProtocol.AREAS -> {
                    areas = areaList(message.fields["areas"])
                    if (relayMetadataRefreshRefusal?.operation == "areas") relayMetadataRefreshRefusal = null
                }
                SessionProtocol.FILES -> (message.fields["area"] as? String)?.let { area ->
                    files[area] = (message.fields["files"] as? List<*>).orEmpty().mapNotNull(::remoteFile)
                    if (relayMetadataRefreshRefusal?.let { it.operation == "files" && it.area == area } == true)
                        relayMetadataRefreshRefusal = null
                }
                SessionProtocol.NOT_FOUND -> notices += "not-found"
                SessionProtocol.FILE_METADATA_REFUSED -> relayMetadataRefreshRefusal = SessionProtocol.fileMetadataRefusal(message)
            }
            bound()
        })
    internal fun enablePublicStream() = relay.enablePublicStream()
    internal fun requireAsyncReceiving(owner: RelayReceiveOwner?, channel: Any) = relay.requireAsyncReceiving(owner, channel)
    internal fun attachReceivingTarget(inbox: FileInbox, lease: RelayReceiveOwner.TargetLease) = relay.attachReceivingTarget(inbox, lease)
    internal fun receiveRelayCompletion(event: RelayReceiveOwner.Completion): Boolean = relay.receiveCompletion(event)
    internal fun advanceRelayReceiving(): Boolean = relay.advanceReceiving()

    val relayFileControlOnly: Boolean get() = relay.route != RelayFileRoute.LEGACY
    val relayFileWorkPending: Boolean get() = relay.pending
    val relayFileDispositions: Map<String, RelayFileDisposition> get() = relay.dispositions
    val relayFileRoute: RelayFileRoute get() = relay.route
    val relayFileRefusal: String? get() = relay.lastRefusal
    val relayMetadataRefreshTimeout: RelayFileMetadataTimeout? get() = relay.metadataTimeout
    fun waitForRelayFiles() = relay.waiting()
    fun resolveDirectFiles(): Boolean = relayFileLimit == null && relay.resolveDirect()
    fun queueRelayDownload(file: String, offset: Long = 0): Boolean = state == State.IN && relay.queueDownload(file, offset)
    fun queueRelayUpload(area: String, name: String, source: FileAreas.Source, sha256: ByteArray): Boolean =
        state == State.IN && relay.queueUpload(area, name, source, sha256)
    /** New picked-upload checks do not change the legacy/direct upload API. */
    fun pickedUploadRefusal(area: String, name: String, size: Long): String? {
        if (state != State.IN) return "relay-unavailable"
        relay.pickedUploadRefusal(area, name, size)?.let { return it }
        return if (areas.none { it.id == area && it.uploads }) "area-unavailable" else null
    }
    fun queueRelayListFiles(area: String): Boolean {
        val queued = state == State.IN && relay.queueListing(area)
        if (queued) relayMetadataRefreshRefusal = null
        return queued
    }
    fun queueRelayAreas(): Boolean {
        val queued = state == State.IN && relay.queueAreaRequest()
        if (queued) relayMetadataRefreshRefusal = null
        return queued
    }
    fun pumpRelayControl(sendFileControl: (ByteArray) -> Boolean) { if (state == State.IN) relay.pumpControl(sendFileControl) }
    fun receiveFileControl(bytes: ByteArray) {
        if (state != State.IN || !relayFileControlOnly) return
        when (val message = SessionProtocol.decode(bytes, SessionProtocol.FILE_TYPES + SessionProtocol.NOT_FOUND)) {
            is Decoded.Message -> relay.receive(message)
            is Decoded.Malformed -> relay.end("malformed-file-control")
            is Decoded.Unknown -> unknown++
        }
    }
    fun receiveFileBulk(bytes: ByteArray) { if (state == State.IN) relay.receiveBulk(bytes) }
    fun fileRouteEnded(reason: String): Boolean = relay.end(reason)

    fun receive(bytes: ByteArray) { try { receiveOne(bytes) } finally { bound() } }

    /**
     * What a BBS sends is kept within the BBS's own limits (audit A-21, INV-606): each message is bounded, but a hostile
     * or broken BBS could otherwise send without end and run the caller's launcher out of memory. The oldest go first.
     */
    private fun bound() {
        while (chat.size > BbsHost.MAX_CHAT_LINES) chat.removeAt(0)
        for (board in posts.keys.toList()) posts[board]?.let { if (it.size > BoardStore.MAX_POSTS) posts[board] = it.takeLast(BoardStore.MAX_POSTS) }
        while (posts.size > BoardStore.MAX_BOARDS) posts.remove(posts.keys.first())
        while (files.size > MAX_AREAS) files.remove(files.keys.first())
        for (list in listOf(gone, notices, refusals, downloadsFailed, uploaded)) while (list.size > MAX_NOTES) list.removeAt(0)
    }

    private fun receiveOne(bytes: ByteArray) {
        if (state == State.ENDED || state == State.FULL) return
        val m = when (val d = SessionProtocol.decode(bytes, KNOWN)) {
            is Decoded.Malformed -> { state = State.ENDED; relay.end("call-ended"); return }
            is Decoded.Unknown -> { unknown++; return }
            is Decoded.Message -> d
        }
        if (relayFileControlOnly && m.type in SessionProtocol.FILE_TYPES) { unknown++; return }
        val f = m.fields
        when (m.type) {
            SessionProtocol.WELCOME -> {
                bbsName = CallFrame.cleanName(f["name"] as? String ?: "")
                welcome = SessionProtocol.cleanText(f["text"] as? String ?: "") ?: ""
                boards = boardList(f["boards"])
                areas = if (relayFileControlOnly) emptyList() else areaList(f["areas"])
                state = State.IN
            }
            SessionProtocol.FULL -> { state = State.FULL; relay.end("call-ended") }
            SessionProtocol.BYE -> { endReason = (f["reason"] as? String)?.takeIf { it in REASONS } ?: "closed"; state = State.ENDED; relay.end("call-ended") }
            SessionProtocol.CHAT -> text(f)?.let { chat += ChatLine(CallFrame.cleanName(f["from"] as? String ?: ""), it, f["at"] as? Long ?: 0) }
            SessionProtocol.BOARDS -> boards = boardList(f["boards"])
            SessionProtocol.POSTS -> (f["board"] as? String)?.let { b -> posts[b] = (f["posts"] as? List<*>).orEmpty().mapNotNull(::post) }
            SessionProtocol.POSTED -> (f["board"] as? String)?.let { b -> post(f["post"])?.let { p -> posts[b] = posts[b].orEmpty() + p } }
            SessionProtocol.BOARD_GONE -> (f["board"] as? String)?.let { b -> gone += b; posts.remove(b); boards = boards.filter { it.id != b } }
            SessionProtocol.NOTICE -> (f["text"] as? String)?.let { notices += CallFrame.cleanName(it) }
            SessionProtocol.NOT_FOUND -> { notices += "not-found"; if (upload?.id == null && upload?.area == f["area"]) upload = null }
            SessionProtocol.AREAS -> areas = areaList(f["areas"])
            SessionProtocol.FILES -> (f["area"] as? String)?.let { a -> files[a] = (f["files"] as? List<*>).orEmpty().mapNotNull(::remoteFile) }
            SessionProtocol.DOWNLOAD_START -> {
                val t = SessionProtocol.transferId(f["transfer"]) ?: return
                val sha = SessionProtocol.sha256Of(f["sha256"]) ?: return
                val size = f["size"] as? Long ?: return
                val incoming = downloads?.begin(f["name"] as? String ?: "", size)
                val buffered = takeEarlyChunks(t)
                if (incoming == null) { recordFailedDownload(t); return }
                download?.incoming?.abandon()
                download = Download(t, f["file"] as? String ?: "", incoming, sha)
                if (buffered.overflow) {
                    download?.incoming?.abandon()
                    download = null
                    recordFailedDownload(t)
                    return
                }
                if (size == 0L) {
                    completeDownload()
                } else if (buffered.chunks.isNotEmpty()) {
                    drainEarlyChunks(buffered.chunks)
                }
            }
            SessionProtocol.UPLOAD_READY -> upload?.takeIf { it.id == null }?.id = SessionProtocol.transferId(f["upload"])
            SessionProtocol.UPLOADED -> {
                val u = upload
                if (u?.id != null && u.id == SessionProtocol.transferId(f["upload"]) && u.offset == u.expectedSize) {
                    (f["name"] as? String)?.let { recordSent(SafeName.of(it) ?: "") }
                    upload = null
                }
            }
            SessionProtocol.UPLOAD_FAILED -> {
                val u = upload
                if (u?.id != null && u.id == SessionProtocol.transferId(f["upload"])) { uploadFailed++; upload = null }
            }
            SessionProtocol.REFUSED -> {
                val reason = (f["reason"] as? String)?.let(CallFrame::cleanName)
                reason?.let { refusals += it }
                // A refusal ends only the transfer it names: a pre-start "busy"/"needs-direct"/"bad-offset" refusal
                // for a duplicate request must never cancel an accepted active download (INV-5D-09).
                if (f.containsKey("area")) {
                    if (upload?.id == null && upload?.area == f["area"]) upload = null
                } else {
                    val active = download
                    val refusedTransfer = SessionProtocol.transferId(f["transfer"])
                    val cancelsActive = if (active == null) false else when {
                        reason in PRE_START_REFUSALS -> false
                        refusedTransfer != null -> active.transfer == refusedTransfer
                        else -> active.file == f["file"]
                    }
                    if (cancelsActive) {
                        download?.incoming?.abandon()
                        download = null
                    }
                }
            }
        }
    }

    /** File bytes from the host's bulk channel; buffers bounded early download chunks before DOWNLOAD_START (INV-FA-18). */
    fun receiveBulk(bytes: ByteArray) {
        if (relayFileControlOnly) return
        val frame = SessionProtocol.Bulk.decode(bytes) ?: return
        if (frame.kind != SessionProtocol.Bulk.DOWNLOAD) return
        val d = download
        if (d == null) {
            bufferEarlyChunk(frame.id, frame.offset, frame.data)
            return
        }
        if (frame.id != d.transfer) return
        if (!d.incoming.write(frame.offset, frame.data)) { download = null; recordFailedDownload(d.transfer) }
        else if (d.incoming.written == d.incoming.size) completeDownload()
    }

    private data class BufferedEarly(val chunks: List<EarlyChunk>, val overflow: Boolean)

    private fun bufferEarlyChunk(transferId: String, offset: Long, data: ByteArray) {
        if (earlyDownloadId != null && earlyDownloadId != transferId) {
            clearEarlyChunks()
        }
        earlyDownloadId = transferId
        if (earlyOverflow) return
        if (earlyChunks.size >= MAX_EARLY_CHUNKS || earlyBytes + data.size > MAX_EARLY_BYTES) {
            earlyChunks.clear()
            earlyBytes = 0
            earlyOverflow = true
            return
        }
        earlyChunks.add(EarlyChunk(offset, data))
        earlyBytes += data.size
    }

    private fun takeEarlyChunks(transferId: String): BufferedEarly {
        if (earlyDownloadId != transferId) {
            clearEarlyChunks()
            return BufferedEarly(emptyList(), overflow = false)
        }
        val out = BufferedEarly(earlyChunks.sortedBy { it.offset }, earlyOverflow)
        clearEarlyChunks()
        return out
    }

    private fun clearEarlyChunks() {
        earlyDownloadId = null
        earlyChunks.clear()
        earlyBytes = 0
        earlyOverflow = false
    }

    private fun drainEarlyChunks(chunks: List<EarlyChunk>) {
        val d = download ?: return
        for (chunk in chunks) {
            if (!d.incoming.write(chunk.offset, chunk.data)) {
                download = null
                recordFailedDownload(d.transfer)
                return
            }
            if (d.incoming.written == d.incoming.size) {
                completeDownload()
                return
            }
        }
    }

    /**
     * The call is over (IMPLEMENTATION-BASELINE-541; QA-09.16): a download under way is deleted, never left half-written in
     * the folder, and counts as not saved; an upload the BBS has not confirmed counts as not sent. Nothing is resumed: the
     * contract has no resume, so the person is told instead. True when a transfer was under way.
     */
    fun end(): Boolean {
        val relayActive = relay.end("call-ended")
        clearEarlyChunks()
        pendingUploadAbort = null
        val d = download
        val u = upload
        download = null
        upload = null
        if (d != null) { d.incoming.abandon(); recordFailedDownload(d.transfer) }
        if (u != null) uploadFailed++
        return d != null || u != null || relayActive
    }

    /** The last byte arrived: check the whole file and keep it, or delete it. */
    private fun completeDownload() {
        val d = download ?: return
        download = null
        d.incoming.finish(d.sha256)?.let { recordSaved(it) } ?: run { recordFailedDownload(d.transfer) }
    }

    fun listFiles(area: String) = SessionProtocol.encode(SessionProtocol.FILES_GET, mapOf("area" to area))
    fun download(file: String, offset: Long = 0) = SessionProtocol.encode(SessionProtocol.DOWNLOAD, mapOf("file" to file, "offset" to offset))

    /** Asks to upload [source] as [name] into [area]; freezes [source]'s admitted size before streaming (INV-FA-19, INV-5D-09). */
    fun upload(area: String, name: String, source: FileAreas.Source, sha256: ByteArray): ByteArray {
        val frozenSize = try { source.size } catch (_: Exception) { -1L }
        // Never overwrite an already-accepted active upload on a duplicate request (INV-5D-09).
        if (upload?.id == null) {
            upload = Upload(area, source, frozenSize)
        }
        return SessionProtocol.encode(SessionProtocol.UPLOAD, mapOf("area" to area, "name" to name, "size" to frozenSize,
            "sha256" to SessionProtocol.hex(sha256)))
    }

    /**
     * Sends what fits of the upload through [sendBulk], reading one chunk at a time; the host finishes on the last byte.
     * Compares live source length against the frozen admitted size and aborts deterministically (retaining abort frames
     * across backpressure) if the source shrinks, changes size, or disappears (INV-FA-19).
     */
    fun pump(sendBulk: (ByteArray) -> Boolean) {
        if (relayFileControlOnly) { if (state == State.IN) relay.pumpBulk(sendBulk); return }
        pendingUploadAbort?.let { abortFrame ->
            if (!sendBulk(abortFrame)) return
            pendingUploadAbort = null
        }
        val u = upload ?: return
        val id = u.id ?: return
        if (u.done) return
        val liveSize = try { u.source.size } catch (_: Exception) { -1L }
        if (u.expectedSize < 0L || liveSize != u.expectedSize) {
            abortUpload(u, id, sendBulk)
            return
        }
        val buffer = ByteArray(SessionProtocol.Bulk.CHUNK)
        while (u.offset < u.expectedSize) {
            val currentSize = try { u.source.size } catch (_: Exception) { -1L }
            if (currentSize != u.expectedSize) {
                abortUpload(u, id, sendBulk)
                return
            }
            val want = minOf(SessionProtocol.Bulk.CHUNK.toLong(), u.expectedSize - u.offset).toInt()
            val n = try {
                u.source.read(u.offset, buffer, want)
            } catch (_: Exception) {
                -1
            }
            if (n <= 0) {
                abortUpload(u, id, sendBulk)
                return
            }
            if (!sendBulk(SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD, id, u.offset, buffer, n))) return
            u.offset += n
        }
        u.done = true
    }

    private fun abortUpload(u: Upload, id: String, sendBulk: (ByteArray) -> Boolean) {
        val abortOffset = maxOf(u.expectedSize, 0L) + 1L
        val abortFrame = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD, id, abortOffset, ByteArray(0), 0)
        val delivered = runCatching { sendBulk(abortFrame) }.getOrDefault(false)
        if (!delivered) pendingUploadAbort = abortFrame
        upload = null
        uploadFailed++
    }

    private fun areaList(v: Any?): List<Area> = (v as? List<*>).orEmpty().mapNotNull {
        val m = it as? Map<*, *> ?: return@mapNotNull null
        Area(m["id"] as? String ?: return@mapNotNull null, CallFrame.cleanName(m["name"] as? String ?: return@mapNotNull null), m["uploads"] == true)
    }.take(FileAreas.MAX_AREAS)

    private fun remoteFile(v: Any?): RemoteFile? {
        val m = v as? Map<*, *> ?: return null
        return RemoteFile(m["id"] as? String ?: return null, SafeName.of(m["name"] as? String ?: return null) ?: return null, m["size"] as? Long ?: return null)
    }

    fun chat(text: String) = SessionProtocol.encode(SessionProtocol.CHAT_SEND, mapOf("text" to text))

    /** Hanging up on purpose, so the BBS frees the place at once. */
    fun leave() = SessionProtocol.encode(SessionProtocol.LEAVE)
    fun listBoards() = SessionProtocol.encode(SessionProtocol.BOARDS_GET)
    fun read(board: String) = SessionProtocol.encode(SessionProtocol.POSTS_GET, mapOf("board" to board))
    fun post(board: String, text: String) = SessionProtocol.encode(SessionProtocol.POST, mapOf("board" to board, "text" to text))

    private fun text(f: Map<String, Any?>) = (f["text"] as? String)?.let(SessionProtocol::cleanText)

    private fun boardList(v: Any?): List<Board> = (v as? List<*>).orEmpty().mapNotNull {
        val m = it as? Map<*, *> ?: return@mapNotNull null
        Board(m["id"] as? String ?: return@mapNotNull null, CallFrame.cleanName(m["name"] as? String ?: return@mapNotNull null))
    }.take(BoardStore.MAX_BOARDS)

    private fun post(v: Any?): Post? {
        val m = v as? Map<*, *> ?: return null
        return Post(m["id"] as? String ?: return null, CallFrame.cleanName(m["from"] as? String ?: ""),
            (m["text"] as? String)?.let(SessionProtocol::cleanText) ?: return null, m["at"] as? Long ?: 0)
    }

    companion object {
        /** File areas and session notes a caller keeps (INV-606); the host's own caps bound chat and boards. */
        const val MAX_AREAS = 64
        const val MAX_NOTES = 100
        private const val MAX_EARLY_CHUNKS = 8
        private const val MAX_EARLY_BYTES = MAX_EARLY_CHUNKS * SessionProtocol.Bulk.CHUNK
        private val PRE_START_REFUSALS = setOf("busy", "needs-direct", "bad-offset")
        /** The reasons a BBS gives in BYE ([BbsHost]); anything else is taken as [CLOSED]. Each has its own words on screen. */
        const val KICKED = "kicked"
        const val TIME_UP = "time-up"
        const val CLOSED = "closed"
        val REASONS = setOf(KICKED, TIME_UP, CLOSED)
        val KNOWN = setOf(SessionProtocol.WELCOME, SessionProtocol.FULL, SessionProtocol.BYE, SessionProtocol.CHAT, SessionProtocol.BOARDS,
            SessionProtocol.POSTS, SessionProtocol.POSTED, SessionProtocol.BOARD_GONE, SessionProtocol.NOTICE, SessionProtocol.NOT_FOUND,
            SessionProtocol.AREAS, SessionProtocol.FILES, SessionProtocol.DOWNLOAD_START, SessionProtocol.UPLOAD_READY,
            SessionProtocol.UPLOADED, SessionProtocol.UPLOAD_FAILED, SessionProtocol.REFUSED)
    }
}
