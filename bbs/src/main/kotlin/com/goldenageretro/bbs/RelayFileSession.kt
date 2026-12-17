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

import java.security.SecureRandom

/** Live file-route state, deliberately separate from the BBS call and ordinary chat. */
enum class RelayFileRoute { LEGACY, WAITING, READY, ENDED }

/** Local response-wait expiry, never a wire refusal or transfer outcome. */
data class RelayFileMetadataTimeout(val operation: String, val area: String? = null)

/** At most the latest result in each direction is retained, never a second unbounded history. */
data class RelayFileDisposition(val request: String, val transfer: String?, val direction: String,
    val result: Result, val reason: String? = null, val cleanupError: Boolean = false,
    val resumedFrom: Long = 0, val payloadBytes: Long = 0, val firstPayloadOffset: Long? = null) {
    enum class Result { PENDING, SAVED_LOCAL, SAVED_REMOTE, FAILED, UNCONFIRMED }
}

/**
 * The BBS's optional, session-local upload/download slots (700), not a transport. Its owner has already authenticated
 * file-control/data on the exact permitted file route. A null host is the caller; nonnull is the SYSOP. All callbacks
 * are single-owner-thread and enqueue only: they must not deliver a peer reply synchronously inside send.
 */
internal class RelayFileSession(
    private val files: FileAreas?,
    private var friendKey: String,
    private val downloads: () -> FileInbox?,
    private val elapsed: () -> Long,
    private val stamps: () -> Long,
    private val limit: () -> Long?,
    private val onLocalSaved: (Received) -> Unit = {},
    private val onRemoteSaved: (String) -> Unit = {},
    private val metadata: (SessionProtocol.Decoded.Message) -> Unit = {},
) {
    private class MetadataRequest(val operation: String, val area: String?, val created: Long, var accepted: Boolean = false)
    private class Slot(val request: String, val direction: String, val reference: String, val created: Long,
        var size: Long = 0, var sha: String = "", var name: String = "", var source: FileAreas.Source? = null) {
        var resumedFrom = 0L
        var payloadBytes = 0L
        var firstPayloadOffset: Long? = null
        var resumable = false
        var waitingReceiver = false
        var transfer: String? = null
        var inbox: FileInbox? = null
        var incoming: FileInbox.Incoming? = null
        val receivingIdentity = Any()
        val receivingGeneration = Any()
        var receiveHandle: RelayReceiveOwner.Handle? = null
        var receiveLease: RelayReceiveOwner.TargetLease? = null
        var receiveTarget: FileAreas.RelayUploadTarget? = null
        var registered = false
        var reservedTransfer: String? = null
        var admittedOffset = 0L
        var actualWritten = 0L
        var receiveStage = ReceiveStage.NONE
        var candidate: RelayReceiveOwner.Candidate? = null
        var grant: RelayReceiveOwner.Grant? = null
        var permit: String? = null
        var offset = 0L
        var pending: ByteArray? = null
        var allQueued = false
        var startSent = false
        var requestSent = false
        var terminal = false
        var localSaved = false
        var remoteSaved = false
        var receipt: SessionProtocol.FileReceipt? = null
        var control: ByteArray? = null
        var controlKind = ""
        var lastAttempt: Long? = null
        var savedSends = 0
        var ackSends = 0
    }

    private enum class ReceiveStage { NONE, BEGIN_PENDING, OPEN, FINISH_WANTED, FINISH_PENDING,
        CANDIDATE_WANTED, CANDIDATE_PENDING, PUBLISH_WANTED, PUBLISH_PENDING, CLEANING, UNKNOWN, RELEASED }
    private var asyncRequired = false
    private var receivingOwner: RelayReceiveOwner? = null
    private var receivingChannel: Any? = null
    private var receivingInbox: FileInbox? = null
    private var receivingLease: RelayReceiveOwner.TargetLease? = null

    /** Real actors set this once even when receiving is unavailable: null never selects the synchronous path. */
    internal fun requireAsyncReceiving(owner: RelayReceiveOwner?, channel: Any) {
        check(!asyncRequired && !worked)
        asyncRequired = true; receivingOwner = owner; receivingChannel = channel
    }
    internal fun attachReceivingTarget(inbox: FileInbox, lease: RelayReceiveOwner.TargetLease) {
        check(asyncRequired && files == null && receivingInbox == null)
        receivingInbox = inbox; receivingLease = lease
    }
    internal fun ownsReceiving(handle: RelayReceiveOwner.Handle) = slots.values.any { it.receiveHandle === handle }
    internal val retainsReceiving: Boolean get() = slots.values.any { it.receiveHandle != null }

    private val random = SecureRandom()
    private val slots = LinkedHashMap<String, Slot>()
    private val results = LinkedHashMap<String, RelayFileDisposition>()
    private var lastNow = elapsed()
    private var confirmed: Long? = null
    private var maximum = SessionProtocol.RELAY_FILE_LIMIT
    internal fun enablePublicStream() {
        check(!worked && route == RelayFileRoute.LEGACY)
        maximum = com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES
    }
    internal fun bindResumePeer(peer: String) { check(!worked && friendKey.isEmpty()); friendKey = peer }
    private fun resumeCapable() = asyncRequired && maximum > SessionProtocol.RELAY_FILE_LIMIT && friendKey.isNotEmpty()
    var resumeAdvertised = false
        private set
    private var worked = false
    private var auxiliary: ByteArray? = null
    private var auxiliaryLastAttempt: Long? = null
    private var auxiliaryCreated = lastNow
    private var metadataRequest: MetadataRequest? = null
    private var lastMetadataTimeout: RelayFileMetadataTimeout? = null
    var route = RelayFileRoute.LEGACY
        private set
    var routeReason: String? = null
        private set
    var lastRefusal: String? = null
        private set
    val dispositions: Map<String, RelayFileDisposition> get() = results.toMap()
    val pending: Boolean get() { maintain(); return auxiliary != null || metadataRequest != null || slots.values.any { !it.terminal || it.control != null } }
    val metadataTimeout: RelayFileMetadataTimeout? get() { maintain(); return lastMetadataTimeout }
    internal data class Progress(val reference: String, val name: String, val completed: Long, val size: Long)
    /** Pure public-file snapshot: no worker drain, source metadata, deadline renewal or saved claim. */
    internal fun publicProgress(direction: String): Progress? {
        if (maximum <= SessionProtocol.RELAY_FILE_LIMIT || files != null || route != RelayFileRoute.READY) return null
        val s = slots[direction]?.takeUnless { it.terminal || it.localSaved || it.remoteSaved } ?: return null
        if (direction == DOWNLOAD && s.transfer == null) return null
        val completed = if (sender(s)) s.offset else if (asyncRequired) s.actualWritten else s.incoming?.written ?: 0L
        return Progress(s.reference, s.name, completed.coerceIn(0L, s.size), s.size)
    }
    /** Fixed from admitted size; independent I/O/silence and live-consent limits still apply. */
    private fun deadline(s: Slot): Long = RelayReceiveOwner.lifetimeFor(s.size, maximum)

    val slotCount: Int get() = slots.size

    fun waiting() { if (route == RelayFileRoute.LEGACY) route = RelayFileRoute.WAITING }

    /** Only an explicitly resolved initial punch may become legacy DIRECT, before any file work. */
    fun resolveDirect(): Boolean {
        if (route != RelayFileRoute.WAITING || limit() != null || worked || slots.isNotEmpty() || auxiliary != null) return false
        route = RelayFileRoute.LEGACY
        return true
    }

    private fun ready(): Boolean {
        if (route == RelayFileRoute.LEGACY || route == RelayFileRoute.ENDED) return false
        val cap = limit()
        if (route == RelayFileRoute.WAITING) {
            if (cap == null) return false
            if (cap !in 1L..maximum) { end("invalid-limit"); return false }
            confirmed = cap
            route = RelayFileRoute.READY
        } else if (cap != confirmed) { end("relay-unavailable"); return false }
        return true
    }

    fun queueDownload(file: String, offset: Long): Boolean {
        if (files != null || !ready()) return localRefusal("relay-unavailable")
        if (busy(DOWNLOAD)) return localRefusal("busy")
        if (file.isEmpty() || offset != 0L) return localRefusal("relay-resume-unsupported")
        val inbox = (if (asyncRequired) receivingInbox else downloads()) ?: return localRefusal("target-unqualified")
        if (asyncRequired && (receivingOwner?.acceptsRelayTargets() != true || receivingLease == null)) return localRefusal("target-unqualified")
        val permit = inbox.relayTargetIdentity() ?: return localRefusal("target-unqualified")
        val s = Slot(id(), DOWNLOAD, file, now())
        s.resumable = resumeCapable()
        s.inbox = inbox
        s.permit = permit
        if (asyncRequired) s.receiveLease = receivingLease
        install(s)
        control(s, SessionProtocol.DOWNLOAD, mapOf("file" to file, "offset" to 0L, "request" to s.request) +
            if (s.resumable) mapOf("resume" to 1L) else emptyMap(), "request")
        return true
    }

    fun queueUpload(area: String, name: String, source: FileAreas.Source, sha: ByteArray): Boolean {
        uploadRequestRefusal(area, name, sha.size == 32)?.let { return localRefusal(it) }
        val size = runCatching { source.size }.getOrDefault(-1)
        uploadSizeRefusal(size)?.let { return localRefusal(it) }
        val s = Slot(id(), UPLOAD, area, now(), size, SessionProtocol.hex(sha.copyOf()), name, source)
        s.resumable = resumeCapable()
        install(s)
        control(s, SessionProtocol.UPLOAD, mapOf("area" to area, "name" to name, "size" to size,
            "sha256" to s.sha, "request" to s.request) + if (s.resumable) mapOf("resume" to 1L) else emptyMap(), "request")
        return true
    }

    /** Actor-only and source-free; does not reserve a slot or produce a request. */
    fun pickedUploadRefusal(area: String, name: String, size: Long): String? =
        uploadRequestRefusal(area, name, true) ?: if (size < 0) "unknown-size" else uploadSizeRefusal(size)

    private fun uploadRequestRefusal(area: String, name: String, validSha: Boolean): String? {
        if (files != null || !ready()) return "relay-unavailable"
        if (busy(UPLOAD)) return "busy"
        if (area.isEmpty() || !validSha || SafeName.of(name) == null) return "malformed-request"
        return null
    }
    private fun uploadSizeRefusal(size: Long): String? =
        if (size !in 0L..checkNotNull(confirmed)) "relay-too-large" else null

    fun queueAreas(): Boolean {
        if (files == null || !ready()) return false
        maintain()
        return metadataResponse(SessionProtocol.AREAS, mapOf("areas" to files.visibleTo(friendKey).map {
            mapOf("id" to it.id, "name" to it.name, "uploads" to it.acceptsUploads)
        }) + if (resumeCapable()) mapOf("resume" to 1L) else emptyMap(), "areas")
    }

    fun queueListing(area: String): Boolean = queueMetadata("files", area, SessionProtocol.FILES_GET, mapOf("area" to area))
    fun queueAreaRequest(): Boolean = queueMetadata("areas", null, SessionProtocol.AREAS_GET, emptyMap())

    private fun queueMetadata(operation: String, area: String?, type: String, fields: Map<String, Any?>): Boolean {
        if (files != null || !ready()) return false
        if (operation == "files" && SessionProtocol.transferId(area) == null) return false
        maintain()
        if (metadataRequest != null) return false
        val created = now()
        if (!aux(type, fields)) return false
        metadataRequest = MetadataRequest(operation, area, created)
        lastMetadataTimeout = null
        return true
    }

    /** Unknown and misplaced application types never execute on this route. Malformed file fields end files only. */
    fun receive(message: SessionProtocol.Decoded.Message) {
        if (!ready()) return
        maintain()
        if (route != RelayFileRoute.READY) return
        val f = message.fields
        when (message.type) {
            SessionProtocol.FILE_RECEIVE_READY -> receiverReady(message)
            SessionProtocol.FILE_SAVED, SessionProtocol.FILE_SAVED_ACK -> receipt(message)
            SessionProtocol.DOWNLOAD, SessionProtocol.UPLOAD -> if (files != null) request(message)
            SessionProtocol.DOWNLOAD_START, SessionProtocol.UPLOAD_READY -> if (files == null) started(message)
            SessionProtocol.REFUSED -> refused(message)
            SessionProtocol.FILE_METADATA_REFUSED -> if (files == null) {
                val refusal = SessionProtocol.fileMetadataRefusal(message)
                if (refusal == null) end("malformed-metadata-refusal")
                else { matchMetadata(refusal.operation, refusal.area); metadata(message) }
            }
            SessionProtocol.AREAS_GET -> if (files != null) {
                if (f.isNotEmpty()) end("malformed-file-control") else queueAreas()
            }
            SessionProtocol.FILES_GET -> if (files != null) {
                val area = SessionProtocol.transferId(f["area"]) ?: return end("malformed-file-control").let { }
                if (!files.open(area, friendKey)) metadataResponse(SessionProtocol.NOT_FOUND, mapOf("area" to area), "files", area)
                else metadataResponse(SessionProtocol.FILES, mapOf("area" to area, "files" to files.offered(area).map {
                    mapOf("id" to it.id, "name" to it.name, "size" to it.size)
                }), "files", area)
            }
            SessionProtocol.AREAS, SessionProtocol.FILES, SessionProtocol.NOT_FOUND -> if (files == null) {
                if (message.type == SessionProtocol.AREAS) {
                    resumeAdvertised = resumeCapable() && f["resume"] == 1L
                    matchMetadata("areas", null)
                }
                else (f["area"] as? String)?.let { matchMetadata("files", it) }
                metadata(message)
            }
        }
    }

    private fun receiverReady(m: SessionProtocol.Decoded.Message) {
        val s = slots[DOWNLOAD] ?: return
        if (!sender(s) || !s.resumable || !s.waitingReceiver || s.terminal) return
        val f = m.fields
        if (f["request"] != s.request || f["transfer"] != s.transfer || f["direction"] != DOWNLOAD ||
            f["size"] != s.size || f["sha256"] != s.sha) return
        val offset = (f["offset"] as? Long)?.takeIf { it in 0..s.size } ?: return fail(s, "bad-offset")
        s.resumedFrom = offset; s.offset = offset; s.allQueued = offset == s.size; s.waitingReceiver = false
    }

    private fun request(m: SessionProtocol.Decoded.Message) {
        val acceptedAt = now()
        val areaFiles = checkNotNull(files)
        val f = m.fields
        val request = SessionProtocol.transferId(f["request"]) ?: return end("malformed-file-control").let { }
        val direction = if (m.type == SessionProtocol.DOWNLOAD) DOWNLOAD else UPLOAD
        val old = slots[direction]
        if (old?.request == request) return // the reliable control stream already owns the first answer
        if (busy(direction)) { reject(request, direction, "busy"); return }
        val reference = f[if (direction == DOWNLOAD) "file" else "area"] as? String ?: return end("malformed-file-control").let { }
        if (direction == DOWNLOAD) {
            val entry = areaFiles.entryFor(reference, friendKey) ?: return reject(request, direction, "not-found")
            val offset = f["offset"] as? Long ?: return reject(request, direction, "bad-offset")
            if (offset != 0L) return reject(request, direction, "relay-resume-unsupported")
            if (entry.size !in 0L..checkNotNull(confirmed)) return reject(request, direction, "relay-too-large")
            val s = Slot(request, direction, reference, acceptedAt, entry.size, SessionProtocol.hex(entry.sha256), entry.name, entry.source)
            s.transfer = id()
            s.resumable = resumeCapable() && f["resume"] == 1L
            s.waitingReceiver = s.resumable
            install(s)
            control(s, SessionProtocol.DOWNLOAD_START, tuple(s).fields() + mapOf("file" to reference, "offset" to 0L, "name" to s.name) + if (s.resumable) mapOf("resume" to 1L) else emptyMap(), "start")
        } else {
            val name = f["name"] as? String ?: return end("malformed-file-control").let { }
            val size = f["size"] as? Long ?: return end("malformed-file-control").let { }
            val sha = SessionProtocol.sha256Of(f["sha256"]) ?: return end("malformed-file-control").let { }
            val area = areaFiles.area(reference)?.takeIf { areaFiles.open(reference, friendKey) && it.acceptsUploads }
                ?: return reject(request, direction, "not-found")
            if (size !in 0L..checkNotNull(confirmed)) return reject(request, direction, "relay-too-large")
            if (asyncRequired && receivingOwner == null) return reject(request, direction, "target-unqualified")
            val target = runCatching { areaFiles.relayUploadTarget(area) }.getOrNull()
                ?: return reject(request, direction, "target-unqualified")
            if (asyncRequired) {
                val owner = receivingOwner ?: return reject(request, direction, "target-unqualified")
                val inbox = target.ownedRelayInbox() ?: return reject(request, direction, "target-unqualified")
                val lease = areaFiles.claimRelayUploadTarget(reference, friendKey, target, owner)
                    ?: return reject(request, direction, "target-unqualified")
                val s = Slot(request, direction, reference, acceptedAt, size, SessionProtocol.hex(sha), name)
                s.inbox = inbox; s.receiveLease = lease; s.receiveTarget = target; s.reservedTransfer = id()
                s.resumable = resumeCapable() && f["resume"] == 1L
                install(s)
                beginReceiving(s)
                return
            }
            val inbox = FileInbox(target.folder, clock = stamps, relayPermit = target.permit)
            val permit = inbox.relayTargetIdentity() ?: return reject(request, direction, "target-unqualified")
            val s = Slot(request, direction, reference, acceptedAt, size, SessionProtocol.hex(sha), name)
            s.inbox = inbox; s.permit = permit
            install(s)
            val begun = inbox.beginRelay(name, size)
            if (begun.incoming == null) {
                if (begun.cleanupError) result(s, RelayFileDisposition.Result.FAILED, "cleanup-error", true)
                return fail(s, "not-accepted")
            }
            s.transfer = id(); s.incoming = begun.incoming
            result(s, RelayFileDisposition.Result.PENDING)
            control(s, SessionProtocol.UPLOAD_READY, tuple(s).fields() + mapOf("area" to reference), "start")
        }
    }

    private fun started(m: SessionProtocol.Decoded.Message) {
        val direction = if (m.type == SessionProtocol.DOWNLOAD_START) DOWNLOAD else UPLOAD
        val s = slots[direction] ?: return
        val f = m.fields
        if (SessionProtocol.transferId(f["request"]) != s.request || s.transfer != null || s.terminal) return
        val transfer = SessionProtocol.transferId(f["transfer"]) ?: return end("malformed-file-control").let { }
        val size = (f["size"] as? Long)?.takeIf { it in 0L..checkNotNull(confirmed) }
            ?: return fail(s, "relay-too-large")
        val sha = (f["sha256"] as? String)?.takeIf { SessionProtocol.sha256Of(it) != null }
            ?: return end("malformed-file-control").let { }
        if (f["direction"] != direction) return
        if (direction == UPLOAD && (size != s.size || sha != s.sha || f["area"] != s.reference)) return
        if (direction == DOWNLOAD && (f["file"] != s.reference || f["offset"] != 0L)) return
        s.resumable = s.resumable && f["resume"] == 1L
        if (direction == UPLOAD && s.resumable) {
            val offset = (f["offset"] as? Long)?.takeIf { it in 0..size } ?: return fail(s, "bad-offset")
            s.resumedFrom = offset; s.offset = offset
        }
        s.transfer = transfer; s.size = size; s.sha = sha
        if (direction == DOWNLOAD) {
            val name = f["name"] as? String ?: return fail(s, "not-accepted")
            if (!permitted(s)) return fail(s, "target-revoked")
            s.name = name
            if (asyncRequired) { s.reservedTransfer = transfer; beginReceiving(s); return }
            val begun = checkNotNull(s.inbox).beginRelay(name, size)
            s.incoming = begun.incoming
            if (s.incoming == null) {
                if (begun.cleanupError) result(s, RelayFileDisposition.Result.FAILED, "cleanup-error", true)
                return fail(s, "not-accepted")
            }
        }
        result(s, RelayFileDisposition.Result.PENDING)
        s.startSent = true
        if (sender(s)) s.allQueued = s.offset == size
        else if (size == 0L) complete(s)
    }

    fun receiveBulk(bytes: ByteArray) {
        if (!ready()) return
        maintain()
        if (asyncRequired) { receiveAsyncBulk(bytes); return }
        val frame = SessionProtocol.Bulk.decode(bytes) ?: return
        val direction = if (frame.kind == SessionProtocol.Bulk.UPLOAD) UPLOAD else DOWNLOAD
        val s = slots[direction] ?: return
        if (s.terminal || sender(s) || s.localSaved || frame.id != s.transfer) return
        if (!valid(s)) return fail(s, "access-or-target-revoked")
        val incoming = s.incoming ?: return
        if (!runCatching { incoming.write(frame.offset, frame.data) }.getOrDefault(false)) return fail(s, "not-saved")
        if (incoming.written == s.size) complete(s)
    }

    fun pumpBulk(send: (ByteArray) -> Boolean) {
        if (!ready()) return
        maintain()
        val senders = slots.values.filter { sender(it) && !it.terminal && it.startSent && !it.waitingReceiver && !it.remoteSaved && !it.allQueued }
        if (senders.isEmpty()) return
        val buffer = ByteArray(if (maximum > SessionProtocol.RELAY_FILE_LIMIT)
            minOf(SessionProtocol.Bulk.CHUNK, com.goldenageretro.peer.meet.PublicFileRoute.MAX_FRAME_BYTES - SessionProtocol.Bulk.HEADER)
            else SessionProtocol.Bulk.CHUNK)
        // A fast writer may never fill its queue. Yield even then so the owner services chat and live consent.
        var turnsLeft = if (maximum > SessionProtocol.RELAY_FILE_LIMIT) PUBLIC_BULK_TURN_CHUNKS else Int.MAX_VALUE
        for (s in senders) {
            while (route == RelayFileRoute.READY && !s.allQueued && turnsLeft-- > 0) {
                if (age(now(), s.created) >= deadline(s)) { terminate(s, "deadline", false); break }
                if (!valid(s)) { fail(s, "access-or-target-revoked"); break }
                val source = s.source ?: break
                if (runCatching { source.size }.getOrDefault(-1) != s.size) { fail(s, "source-changed"); break }
                val chunk = s.pending ?: run {
                    val n = runCatching { source.read(s.offset, buffer, minOf(buffer.size.toLong(), s.size - s.offset).toInt()) }.getOrDefault(-1)
                    if (n <= 0 || n > minOf(buffer.size.toLong(), s.size - s.offset)) { fail(s, "source-failed"); null }
                    else SessionProtocol.Bulk.encode(if (s.direction == UPLOAD) SessionProtocol.Bulk.UPLOAD else SessionProtocol.Bulk.DOWNLOAD,
                        checkNotNull(s.transfer), s.offset, buffer, n)
                } ?: break
                if (age(now(), s.created) >= deadline(s)) { terminate(s, "deadline", false); break }
                if (route != RelayFileRoute.READY) break
                if (!valid(s)) { fail(s, "access-or-target-revoked"); break }
                if (!enqueue(send, chunk)) { if (route == RelayFileRoute.READY) s.pending = chunk; break }
                if (s.resumable) {
                    if (s.firstPayloadOffset == null) s.firstPayloadOffset = s.offset
                    s.payloadBytes += chunk.size - SessionProtocol.Bulk.HEADER
                }
                s.offset += chunk.size - SessionProtocol.Bulk.HEADER
                s.pending = null
                s.allQueued = s.offset == s.size
            }
        }
    }

    fun pumpControl(send: (ByteArray) -> Boolean) {
        if (!ready()) return
        maintain()
        val now = now()
        auxiliary?.let { if (eligible(now, auxiliaryLastAttempt)) {
            auxiliaryLastAttempt = now
            if (enqueue(send, it)) { auxiliary = null; metadataRequest?.accepted = true }
        } }
        for (s in slots.values.toList()) {
            val bytes = s.control ?: continue
            if (!eligible(now, s.lastAttempt)) continue
            val count = when (s.controlKind) { "saved" -> s.savedSends; "ack" -> s.ackSends; else -> 0 }
            if (count >= MAX_SENDS) continue
            s.lastAttempt = now
            if (!enqueue(send, bytes)) continue
            when (s.controlKind) {
                "saved" -> s.savedSends++
                "ack" -> { s.ackSends++; s.control = null; s.terminal = true }
                "request" -> { s.requestSent = true; s.control = null }
                "ready" -> {
                    s.control = null; s.startSent = true
                    if (s.actualWritten == s.size) s.receiveStage = ReceiveStage.FINISH_WANTED
                }
                "start" -> {
                    s.startSent = true; s.control = null
                    if (sender(s)) s.allQueued = s.size == 0L
                    else if (s.size == 0L || (asyncRequired && s.actualWritten == s.size)) complete(s)
                }
                else -> { s.control = null; s.terminal = true }
            }
        }
    }

    private fun complete(s: Slot) {
        if (age(now(), s.created) >= deadline(s)) { terminate(s, "deadline", false); return }
        if (!valid(s)) return fail(s, "access-or-target-revoked")
        if (asyncRequired) { if (s.receiveStage == ReceiveStage.OPEN) s.receiveStage = ReceiveStage.FINISH_WANTED; return }
        val incoming = s.incoming ?: return
        val saved = runCatching { incoming.finish(checkNotNull(SessionProtocol.sha256Of(s.sha))) {
            valid(s) && age(now(), s.created) < deadline(s)
        } }.getOrNull()
        if (saved == null) {
            if (age(now(), s.created) >= deadline(s)) terminate(s, "deadline", false) else fail(s, "not-saved")
            return
        }
        s.incoming = null
        s.localSaved = true
        s.receipt = tuple(s).copy(name = saved.name)
        result(s, RelayFileDisposition.Result.SAVED_LOCAL)
        onLocalSaved(saved)
        control(s, SessionProtocol.FILE_SAVED, checkNotNull(s.receipt).fields(), "saved")
    }

    private fun beginReceiving(s: Slot) {
        val owner = receivingOwner ?: return fail(s, "target-unqualified")
        val lease = s.receiveLease ?: return fail(s, "target-unqualified")
        val transfer = s.reservedTransfer ?: return fail(s, "not-accepted")
        val offered = owner.offerBegin(lease, checkNotNull(receivingChannel), s.receivingIdentity, s.receivingGeneration,
            s.request, transfer, if (s.direction == UPLOAD) RelayReceiveOwner.Direction.UPLOAD else RelayReceiveOwner.Direction.DOWNLOAD,
            s.created, s.name, s.size, checkNotNull(SessionProtocol.sha256Of(s.sha)),
            if (s.resumable) friendKey + "\u0000" + s.direction + "\u0000" + s.reference else null)
        when (offered) {
            is RelayReceiveOwner.BeginOffer.Accepted -> {
                s.receiveHandle = offered.handle // Keep even an unregistered/failed BEGIN until exact consumption/release.
                s.receiveStage = ReceiveStage.BEGIN_PENDING
                if (files != null) {
                    s.registered = files.registerRelayReceiveHandle(s.reference, friendKey, checkNotNull(s.receiveTarget), owner, offered.handle)
                    if (!s.registered) fail(s, "access-or-target-revoked")
                }
            }
            RelayReceiveOwner.BeginOffer.Busy -> fail(s, "busy")
            RelayReceiveOwner.BeginOffer.Refused -> fail(s, "not-accepted")
        }
    }

    private fun receiveAsyncBulk(bytes: ByteArray) {
        val frame = SessionProtocol.Bulk.headerRange(bytes) ?: return
        val direction = if (frame.kind == SessionProtocol.Bulk.UPLOAD) UPLOAD else DOWNLOAD
        val s = slots[direction] ?: return
        if (s.terminal || sender(s) || s.localSaved || frame.id != s.transfer) return
        if (!valid(s)) return fail(s, "access-or-target-revoked")
        val handle = s.receiveHandle ?: return
        if (frame.offset != s.admittedOffset || frame.offset > s.size || frame.dataLength.toLong() > s.size - frame.offset)
            return fail(s, "not-saved")
        when (receivingOwner?.offerWrite(handle, frame.offset, bytes, frame.dataStart, frame.dataLength)) {
            RelayReceiveOwner.Offer.ACCEPTED -> {
                if (s.resumable) {
                    if (s.firstPayloadOffset == null) s.firstPayloadOffset = frame.offset
                    s.payloadBytes += frame.dataLength
                }
                s.admittedOffset += frame.dataLength
            }
            RelayReceiveOwner.Offer.BUSY -> fail(s, "busy")
            else -> fail(s, "not-saved")
        }
    }

    /** Called only by the actor's single central drain; polling never hides in getters or per-friend pumps. */
    internal fun receiveCompletion(event: RelayReceiveOwner.Completion): Boolean {
        val handle = event.handle ?: return false
        val s = slots.values.firstOrNull { it.receiveHandle === handle } ?: return false
        val owner = checkNotNull(receivingOwner)
        val key = handle.key
        check(key.channel === receivingChannel && key.slot === s.receivingIdentity && key.generation === s.receivingGeneration &&
            key.request == s.request && key.transfer == s.reservedTransfer && key.size == s.size &&
            key.direction == (if (s.direction == UPLOAD) RelayReceiveOwner.Direction.UPLOAD else RelayReceiveOwner.Direction.DOWNLOAD))
        reconcileReceivingInterruption(s)
        val current = !s.terminal && valid(s) && age(now(), s.created) < deadline(s)
        when (val outcome = event.outcome) {
            is RelayReceiveOwner.Outcome.Published -> {
                val saved = if (current && outcome.current) owner.takePublished(handle, outcome.publication) else null
                if (saved != null) {
                    s.localSaved = true; s.receipt = tuple(s).copy(name = saved.name)
                    result(s, RelayFileDisposition.Result.SAVED_LOCAL); onLocalSaved(saved)
                    control(s, SessionProtocol.FILE_SAVED, checkNotNull(s.receipt).fields(), "saved")
                } else {
                    // Actual old publication is preserved, but cannot become a live saved receipt on another call.
                    result(s, RelayFileDisposition.Result.UNCONFIRMED, "publication-after-end")
                    s.control = null; s.terminal = true
                }
            }
            is RelayReceiveOwner.Outcome.Refused -> {
                if (!s.terminal) fail(s, "not-saved")
                if (!outcome.cleanupKnown) result(s, RelayFileDisposition.Result.FAILED, "cleanup-error", true)
            }
            is RelayReceiveOwner.Outcome.Unknown -> {
                if (!s.terminal) fail(s, "not-saved")
                result(s, RelayFileDisposition.Result.FAILED, "cleanup-error", true)
            }
            RelayReceiveOwner.Outcome.Skipped -> { if (!s.terminal) fail(s, "access-or-target-revoked") }
            // Terminal cleanup already chose checkpoint retention or discard. A late completion cannot change it.
            else -> if (!current) { if (!s.terminal) owner.cancel(handle) } else when (outcome) {
                RelayReceiveOwner.Outcome.Begun, is RelayReceiveOwner.Outcome.Resumed -> {
                    val offset = (outcome as? RelayReceiveOwner.Outcome.Resumed)?.offset ?: 0L
                    s.resumedFrom = offset; s.admittedOffset = offset; s.actualWritten = offset
                    s.receiveStage = ReceiveStage.OPEN; s.startSent = files == null
                    if (files != null) {
                        s.transfer = key.transfer; result(s, RelayFileDisposition.Result.PENDING)
                        control(s, SessionProtocol.UPLOAD_READY, tuple(s).fields() + mapOf("area" to s.reference) +
                            if (s.resumable) mapOf("resume" to 1L, "offset" to offset) else emptyMap(), "start")
                    }
                    if (files == null && s.resumable)
                        control(s, SessionProtocol.FILE_RECEIVE_READY, tuple(s).fields() + mapOf("offset" to offset), "ready")
                    if (offset == s.size && files == null && !s.resumable) s.receiveStage = ReceiveStage.FINISH_WANTED
                }
                is RelayReceiveOwner.Outcome.Written -> {
                    check(outcome.actualWritten in s.actualWritten..s.size)
                    s.actualWritten = outcome.actualWritten
                    if (s.actualWritten == s.size && (files == null || s.startSent)) s.receiveStage = ReceiveStage.FINISH_WANTED
                }
                RelayReceiveOwner.Outcome.Prepared -> s.receiveStage = ReceiveStage.CANDIDATE_WANTED
                is RelayReceiveOwner.Outcome.CandidateReady -> {
                    val exact = outcome.candidate
                    if (exact == null) fail(s, "not-saved") else {
                        s.candidate = exact
                        s.grant = if (files == null) owner.authorize(handle, exact) else
                            files.authorizeRelayPublication(s.reference, friendKey, checkNotNull(s.receiveTarget), owner, handle, exact)
                        if (s.grant == null) fail(s, "access-or-target-revoked") else s.receiveStage = ReceiveStage.PUBLISH_WANTED
                    }
                }
                RelayReceiveOwner.Outcome.Collision -> {
                    s.candidate = null; s.grant = null; s.receiveStage = ReceiveStage.CANDIDATE_WANTED
                }
                else -> error("target preparation completion cannot belong to a transfer")
            }
        }
        return true
    }

    /** Bounded non-payload flags only; credit refusal never spins, copies another frame or renews a deadline. */
    internal fun advanceReceiving(): Boolean {
        val owner = receivingOwner ?: return false
        var advanced = false
        for (s in slots.values) {
            val handle = s.receiveHandle ?: continue
            reconcileReceivingInterruption(s)
            val terminal = owner.terminal(handle)
            if (terminal != null && (s.terminal || terminal.end != RelayReceiveOwner.End.PUBLISHED)) {
                if (!terminal.cleanupKnown) {
                    if (!s.terminal) fail(s, "not-saved")
                    s.receiveStage = ReceiveStage.UNKNOWN
                    result(s, RelayFileDisposition.Result.FAILED, "cleanup-error", true)
                } else {
                    val released = if (s.registered) checkNotNull(files).releaseRelayReceiveHandle(owner, handle) else owner.release(handle)
                    if (released) { s.receiveHandle = null; s.receiveStage = ReceiveStage.RELEASED; advanced = true }
                }
                continue
            }
            if (s.terminal || s.localSaved) {
                if (s.localSaved && terminal?.cleanupKnown == true) {
                    val released = if (s.registered) checkNotNull(files).releaseRelayReceiveHandle(owner, handle) else owner.release(handle)
                    if (released) { s.receiveHandle = null; s.receiveStage = ReceiveStage.RELEASED; advanced = true }
                }
                continue
            }
            if (!valid(s) || age(now(), s.created) >= deadline(s)) { fail(s, "access-or-target-revoked"); continue }
            val next = when (s.receiveStage) {
                ReceiveStage.FINISH_WANTED -> owner.offerFinish(handle)
                ReceiveStage.CANDIDATE_WANTED -> owner.offerCandidate(handle)
                ReceiveStage.PUBLISH_WANTED -> owner.offerPublish(handle, checkNotNull(s.grant))
                else -> null
            }
            if (next == RelayReceiveOwner.Offer.ACCEPTED) {
                s.receiveStage = when (s.receiveStage) {
                    ReceiveStage.FINISH_WANTED -> ReceiveStage.FINISH_PENDING
                    ReceiveStage.CANDIDATE_WANTED -> ReceiveStage.CANDIDATE_PENDING
                    else -> ReceiveStage.PUBLISH_PENDING
                }
                advanced = true
            } else if (next == RelayReceiveOwner.Offer.REFUSED) fail(s, "not-saved")
        }
        return advanced
    }

    private fun receipt(m: SessionProtocol.Decoded.Message) {
        val r = SessionProtocol.fileReceipt(m, checkNotNull(confirmed), maximum) ?: return end("malformed-receipt").let { }
        val s = slots[r.direction] ?: return
        if (age(now(), s.created) >= deadline(s)) return
        if (s.transfer == null || !tuple(s).sameIdentity(r)) return
        if (m.type == SessionProtocol.FILE_SAVED) {
            if (!sender(s) || !s.allQueued) return
            val firstSaved = !s.remoteSaved
            if (!s.remoteSaved) {
                if (s.terminal) return
                s.remoteSaved = true; s.receipt = r
                result(s, RelayFileDisposition.Result.SAVED_REMOTE)
                onRemoteSaved(checkNotNull(r.name))
            }
            if (s.ackSends < MAX_SENDS && s.control == null) {
                s.control = encoded(SessionProtocol.FILE_SAVED_ACK, r.copy(name = null).fields())
                s.controlKind = "ack"
                if (firstSaved) s.lastAttempt = null
            }
        } else if (s.localSaved && !sender(s)) {
            s.control = null; s.terminal = true
        }
    }

    private fun refused(m: SessionProtocol.Decoded.Message) {
        val f = m.fields
        val direction = f["direction"] as? String ?: return
        val s = slots[direction] ?: return
        if (s.terminal || f["request"] != s.request) return
        if (s.transfer != null && (f["transfer"] != s.transfer || f["size"] != s.size || f["sha256"] != s.sha)) return
        val reason = (f["reason"] as? String)?.let(CallFrame::cleanName) ?: return
        terminate(s, reason, true)
    }

    private fun fail(s: Slot, why: String) {
        if (s.localSaved || s.remoteSaved) { terminate(s, why, false); return }
        cleanup(s)
        result(s, if (sender(s) && s.allQueued) RelayFileDisposition.Result.UNCONFIRMED else RelayFileDisposition.Result.FAILED, why)
        val fields = if (s.transfer == null) mapOf("request" to s.request, "direction" to s.direction, "reason" to why)
            else tuple(s).fields() + mapOf("reason" to why)
        control(s, SessionProtocol.REFUSED, fields, "failure")
        s.terminal = true
    }

    fun maintain() {
        if (!ready()) return
        val now = now()
        if (auxiliary != null && age(now, auxiliaryCreated) >= DEADLINE) { end("file-control-deadline"); return }
        metadataRequest?.let { request ->
            if (request.accepted && age(now, request.created) >= DEADLINE) {
                lastMetadataTimeout = RelayFileMetadataTimeout(request.operation, request.area)
                metadataRequest = null
            }
        }
        for (s in slots.values.toList()) {
            if (s.terminal && s.control == null) continue
            if (age(now, s.created) >= deadline(s)) terminate(s, "deadline", false)
            else if (!s.terminal && !valid(s)) fail(s, "access-or-target-revoked")
        }
    }

    /** Files only: never closes the Friend, ordinary chat channel or authenticated parent Session. */
    fun end(reason: String): Boolean {
        if (route == RelayFileRoute.LEGACY || route == RelayFileRoute.ENDED) return false
        route = RelayFileRoute.ENDED; routeReason = reason
        auxiliary = null
        metadataRequest = null
        val active = slots.values.any { !it.terminal || it.control != null }
        slots.values.toList().forEach { terminate(it, reason, false, preserve = it.resumable && reason in setOf("call-ended", "approval-ended", "relay-unavailable",
            "file-route-write-failed", "file-route-ended", "network", "public-file-route-ended", "public-file-route-failed",
            "output", "expired", "call_ended", "owner_lost")) }
        return active
    }

    private fun reconcileReceivingInterruption(s: Slot) {
        // The network worker may lose readiness before the actor receives its end event.
        // Preserve only an otherwise authorized recovery; target/area revocation still follows discard.
        if (!s.terminal && s.resumable && route == RelayFileRoute.READY && targetAuthorized(s) && limit() != confirmed) ready()
    }

    private fun valid(s: Slot): Boolean = route == RelayFileRoute.READY && limit() == confirmed && targetAuthorized(s)

    private fun targetAuthorized(s: Slot): Boolean {
        if (files != null) {
            if (s.direction == DOWNLOAD && files.entryFor(s.reference, friendKey) == null) return false
            if (s.direction == UPLOAD && (files.area(s.reference)?.acceptsUploads != true || !files.open(s.reference, friendKey))) return false
        }
        return s.localSaved || s.remoteSaved || s.inbox == null || permitted(s)
    }

    private fun permitted(s: Slot): Boolean {
        if (asyncRequired && !sender(s)) {
            val owner = receivingOwner ?: return false
            if (!owner.acceptsRelayTargets() || s.receiveLease == null || s.inbox == null) return false
            // Only a claimed factory inbox reaches here; its permit is the binding's pure state lookup.
            if (s.inbox?.relayTargetIdentity() == null) return false
            return s.receiveHandle?.let { s.inbox?.relayHandleMatches(owner, it) == true } ?: true
        }
        return s.permit != null && s.inbox?.relayTargetIdentity() == s.permit
    }
    private fun busy(direction: String) = slots[direction]?.let { !it.terminal || it.control != null || it.receiveHandle != null } ?: false
    private fun sender(s: Slot) = if (files == null) s.direction == UPLOAD else s.direction == DOWNLOAD
    private fun install(s: Slot) { worked = true; lastRefusal = null; slots[s.direction] = s; result(s, RelayFileDisposition.Result.PENDING) }
    private fun localRefusal(reason: String): Boolean { lastRefusal = reason; return false }
    private fun tuple(s: Slot) = SessionProtocol.FileReceipt(s.request, checkNotNull(s.transfer), s.direction, s.size, s.sha)
    private fun control(s: Slot, type: String, fields: Map<String, Any?>, kind: String) {
        s.control = encoded(type, fields); s.controlKind = kind; s.lastAttempt = null
    }
    private fun encoded(type: String, fields: Map<String, Any?>): ByteArray? = runCatching { SessionProtocol.encode(type, fields) }
        .getOrElse { end("file-control-too-large"); null }
    private fun matchMetadata(operation: String, area: String?) {
        metadataRequest?.takeIf { it.accepted && it.operation == operation && it.area == area }?.let { metadataRequest = null }
    }
    private fun metadataResponse(type: String, fields: Map<String, Any?>, operation: String, area: String? = null): Boolean {
        if (route != RelayFileRoute.READY || auxiliary != null) return false
        val bytes = runCatching { SessionProtocol.encodeUnchecked(type, fields) }
            .getOrElse { end("file-control-encoding-failed"); return false }
        if (bytes.size > SessionProtocol.MAX_BYTES) {
            return aux(SessionProtocol.FILE_METADATA_REFUSED, SessionProtocol.FileMetadataRefusal(operation, area).fields())
        }
        return queueAuxiliary(type, bytes)
    }
    private fun aux(type: String, fields: Map<String, Any?>): Boolean {
        if (route != RelayFileRoute.READY) return false
        val bytes = encoded(type, fields) ?: return false
        return queueAuxiliary(type, bytes)
    }
    private fun queueAuxiliary(type: String, bytes: ByteArray): Boolean {
        if (route != RelayFileRoute.READY) return false
        if (auxiliary != null && type != SessionProtocol.AREAS) { end("file-control-backpressure"); return false }
        if (auxiliary == null) auxiliaryCreated = now()
        auxiliary = bytes; auxiliaryLastAttempt = null; return true
    }
    private fun reject(request: String, direction: String, reason: String) {
        // Never tear down an active relay route because a duplicate "busy" rejection collided with pending auxiliary control.
        if (reason == "busy" && auxiliary != null) return
        aux(SessionProtocol.REFUSED, mapOf("request" to request, "direction" to direction, "reason" to reason))
    }
    private fun enqueue(send: (ByteArray) -> Boolean, bytes: ByteArray): Boolean =
        try { send(bytes) } catch (_: Exception) { end("file-route-write-failed"); false }
    private fun cleanup(s: Slot, preserve: Boolean = false): Boolean {
        if (asyncRequired) {
            val handle = s.receiveHandle ?: return true
            receivingOwner?.cancel(handle, preserve)
            s.receiveStage = ReceiveStage.CLEANING
            val terminal = receivingOwner?.terminal(handle)
            // Pending cancellation is not proof of absence; the public retirement snapshot remains pending.
            if (terminal != null && !terminal.cleanupKnown) {
                result(s, RelayFileDisposition.Result.FAILED, "cleanup-error", true)
                return false
            }
            return true // No observed cleanup failure yet, NOT a cleanup-complete certificate.
        }
        val incoming = s.incoming ?: return true
        val okay = runCatching { incoming.abandon(); incoming.relayCleanupComplete() }.getOrDefault(false)
        s.incoming = null
        if (!okay) result(s, RelayFileDisposition.Result.FAILED, "cleanup-error", true)
        return okay
    }
    private fun terminate(s: Slot, reason: String, definite: Boolean, preserve: Boolean = false) {
        val clean = cleanup(s, preserve)
        if (!s.localSaved && !s.remoteSaved) result(s,
            if (!definite && sender(s) && (s.requestSent || s.startSent || s.offset > 0)) RelayFileDisposition.Result.UNCONFIRMED
            else RelayFileDisposition.Result.FAILED, reason, !clean)
        s.control = null; s.pending = null; s.terminal = true
    }
    private fun result(s: Slot, outcome: RelayFileDisposition.Result, reason: String? = null, cleanupError: Boolean = false) {
        results[s.direction] = RelayFileDisposition(s.request, s.transfer, s.direction, outcome, reason,
            cleanupError || results[s.direction]?.takeIf { it.request == s.request }?.cleanupError == true,
            s.resumedFrom, s.payloadBytes, s.firstPayloadOffset)
    }
    private fun now(): Long { lastNow = maxOf(lastNow, elapsed()); return lastNow }
    private fun id() = SessionProtocol.hex(ByteArray(8).also(random::nextBytes))

    companion object {
        const val UPLOAD = "upload"
        const val DOWNLOAD = "download"
        const val RETRY = 2_000L
        const val MAX_SENDS = 8
        const val DEADLINE = 300_000L
        private const val PUBLIC_BULK_TURN_CHUNKS = 4
        private fun age(now: Long, before: Long) = (now - before).let { if (it < 0) Long.MAX_VALUE else it }
        private fun eligible(now: Long, lastAttempt: Long?) = lastAttempt == null || age(now, lastAttempt) >= RETRY
    }
}
