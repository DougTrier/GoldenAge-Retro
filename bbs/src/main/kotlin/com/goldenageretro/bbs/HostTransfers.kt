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

import com.goldenageretro.bbs.SessionProtocol.Bulk
import java.security.SecureRandom

/**
 * The host's side of files (contract §7; INV-143, INV-231, INV-233, INV-263): listings of the areas a friend may see,
 * downloads read from storage one chunk at a time as the channel has room, uploads written by [FileInbox] into an area's
 * upload folder. One download and one upload per friend at a time. The default legacy protocol needs the direct connection:
 * its slow-lane requests remain "needs-direct"; an opted-in file route uses its isolated RelayFileSession instead.
 * Anything a friend is not allowed is answered exactly as something that
 * does not exist. [clock] ages an upload folder's leftover partial files (the app's [SteadyClock]; baseline 530, INV-322).
 */
internal class HostTransfers(private val files: FileAreas, private val clock: () -> Long, private val elapsed: () -> Long = clock) {
    private class Download(val id: String, val entry: FileAreas.Entry, var offset: Long, var pending: ByteArray? = null)
    private class Upload(
        val id: String,
        val areaId: String,
        val areaName: String,
        val incoming: FileInbox.Incoming,
        val sha256: ByteArray,
    )

    private fun uploadMetadataAllowed(friendKey: String, areaId: String, areaName: String): Boolean =
        files.area(areaId)?.let {
            it.name == areaName && files.open(areaId, friendKey) && it.acceptsUploads
        } == true

    private fun uploadPublishAllowed(friendKey: String, areaId: String, areaName: String): Boolean =
        files.area(areaId)?.let { area ->
            area.name == areaName &&
                files.open(areaId, friendKey) &&
                area.acceptsUploads &&
                runCatching { files.uploadFolderFor(area) != null }.getOrDefault(false)
        } == true

    private val downloads = HashMap<String, Download>()
    private val uploads = HashMap<String, Upload>()
    private val random = SecureRandom()

    private val relaySessions = HashMap<BbsHost.Friend, RelayFileSession>()
    private val directResolved = HashSet<BbsHost.Friend>()
    private var asyncRequired = false
    private var receivingOwner: RelayReceiveOwner? = null
    private val retiring = ArrayList<RelayFileSession>()

    internal fun requireAsyncReceiving(owner: RelayReceiveOwner?) {
        check(!asyncRequired && relaySessions.isEmpty())
        asyncRequired = true; receivingOwner = owner
    }
    internal fun receiveCompletion(event: RelayReceiveOwner.Completion): Boolean {
        val handle = event.handle ?: return false
        val session = relaySessions.values.firstOrNull { it.ownsReceiving(handle) }
            ?: retiring.firstOrNull { it.ownsReceiving(handle) } ?: return false
        return session.receiveCompletion(event)
    }
    internal fun advanceReceiving(): Boolean {
        var advanced = false
        for (session in relaySessions.values) if (session.advanceReceiving()) advanced = true
        val iterator = retiring.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next()
            if (session.advanceReceiving()) advanced = true
            if (!session.retainsReceiving) iterator.remove()
        }
        return advanced
    }


    fun relayControlOnly(friend: BbsHost.Friend): Boolean = friend !in directResolved &&
        (friend.channel.relayFileControlOnly || relaySessions.containsKey(friend))

    private fun relay(friend: BbsHost.Friend): RelayFileSession? {
        if (!relayControlOnly(friend)) return null
        return relaySessions.getOrPut(friend) {
            RelayFileSession(files, friend.key, { null }, elapsed, clock, { friend.channel.relayFileLimit }).apply {
                if (friend.channel.publicStreamFiles) enablePublicStream()
                if (this@HostTransfers.asyncRequired) requireAsyncReceiving(this@HostTransfers.receivingOwner, friend.channel)
                waiting()
            }
        }
    }
    fun joined(friend: BbsHost.Friend) { relay(friend) }

    fun receiveFileControl(friend: BbsHost.Friend, message: SessionProtocol.Decoded.Message) { relay(friend)?.receive(message) }
    fun receiveFileBulk(friend: BbsHost.Friend, bytes: ByteArray) { relay(friend)?.receiveBulk(bytes) }
    fun fileRouteEnded(friend: BbsHost.Friend, reason: String) { relay(friend)?.end(reason) }
    fun filePending(friend: BbsHost.Friend): Boolean = relay(friend)?.pending ?: false
    fun fileDispositions(friend: BbsHost.Friend): Map<String, RelayFileDisposition> = relaySessions[friend]?.dispositions.orEmpty()
    fun refreshFileAreas(friend: BbsHost.Friend, resolvedDirect: Boolean): Boolean {
        val session = relay(friend) ?: return false
        if (!resolvedDirect) return session.queueAreas()
        if (!friend.channel.canSendFiles || friend.channel.relayFileLimit != null || !session.resolveDirect()) return false
        relaySessions.remove(friend)
        directResolved += friend
        return friend.channel.send(SessionProtocol.encode(SessionProtocol.AREAS, mapOf("areas" to areas(friend.key))))
    }
    fun pumpFiles(friends: Collection<BbsHost.Friend>) {
        for (friend in friends) relay(friend)?.let { session ->
            session.pumpControl(friend.channel::sendFileControl)
            session.pumpBulk(friend.channel::sendFileBulk)
        }
    }


    fun areas(key: String) = files.visibleTo(key).map { mapOf("id" to it.id, "name" to it.name, "uploads" to it.acceptsUploads) }

    /** Handles a file request; returns false for a message it does not know, true otherwise. */
    fun handle(friend: BbsHost.Friend, m: SessionProtocol.Decoded.Message, send: (String, Map<String, Any?>) -> Unit, malformed: () -> Unit): Boolean {
        if (relayControlOnly(friend)) return m.type in SessionProtocol.FILE_TYPES
        val f = m.fields
        when (m.type) {
            SessionProtocol.FILES_GET -> {
                val area = f["area"] as? String ?: return true.also { malformed() }
                if (!files.open(area, friend.key)) return true.also { send(SessionProtocol.NOT_FOUND, mapOf("area" to area)) }
                // As many of the area's files as fit one message (baseline 1096).
                val listed = SessionProtocol.fitting(files.offered(area).map {
                    mapOf("id" to it.id, "name" to it.name, "size" to it.size) }, newest = false) {
                    SessionProtocol.encodeUnchecked(SessionProtocol.FILES, mapOf("area" to area, "files" to it))
                }
                send(SessionProtocol.FILES, mapOf("area" to area, "files" to listed))
            }
            SessionProtocol.DOWNLOAD -> {
                val id = f["file"] as? String ?: return true.also { malformed() }
                val offset = f["offset"] as? Long ?: 0L
                val entry = files.entryFor(id, friend.key) ?: return true.also { send(SessionProtocol.NOT_FOUND, mapOf("file" to id)) }
                if (!friend.channel.canSendFiles) return true.also { send(SessionProtocol.REFUSED, mapOf("file" to id, "reason" to "needs-direct")) }
                if (friend.key in downloads) return true.also { send(SessionProtocol.REFUSED, mapOf("file" to id, "reason" to "busy")) }
                if (offset < 0 || offset > entry.size) return true.also { send(SessionProtocol.REFUSED, mapOf("file" to id, "reason" to "bad-offset")) }
                val t = newId()
                downloads[friend.key] = Download(t, entry, offset)
                send(SessionProtocol.DOWNLOAD_START, mapOf("file" to id, "transfer" to t, "name" to entry.name, "size" to entry.size,
                    "sha256" to SessionProtocol.hex(entry.sha256), "offset" to offset))
            }
            SessionProtocol.UPLOAD -> {
                val area = f["area"] as? String ?: return true.also { malformed() }
                val name = f["name"] as? String ?: return true.also { malformed() }
                val size = f["size"] as? Long ?: return true.also { malformed() }
                val sha = SessionProtocol.sha256Of(f["sha256"]) ?: return true.also { malformed() }
                val open = files.area(area)?.takeIf { files.open(area, friend.key) && it.acceptsUploads }
                    ?: return true.also { send(SessionProtocol.NOT_FOUND, mapOf("area" to area)) }
                // Taking uploads but nowhere to put them now (the SYSOP's folder not chosen or gone): not accepted.
                val folder = files.uploadFolderFor(open)
                    ?: return true.also { send(SessionProtocol.REFUSED, mapOf("area" to area, "reason" to "not-accepted")) }
                if (!friend.channel.canSendFiles) return true.also { send(SessionProtocol.REFUSED, mapOf("area" to area, "reason" to "needs-direct")) }
                if (friend.key in uploads) return true.also { send(SessionProtocol.REFUSED, mapOf("area" to area, "reason" to "busy")) }
                val incoming = FileInbox(folder, clock = clock).begin(name, size)
                    ?: return true.also { send(SessionProtocol.REFUSED, mapOf("area" to area, "reason" to "not-accepted")) }
                val t = newId()
                uploads[friend.key] = Upload(t, area, open.name, incoming, sha)
                send(SessionProtocol.UPLOAD_READY, mapOf("area" to area, "upload" to t))
                if (size == 0L) complete(friend, send)
            }
            else -> return false
        }
        return true
    }

    /** Upload bytes from a friend; anything out of order, unknown, revoked, or past the size ends that upload. */
    fun receiveBulk(friend: BbsHost.Friend, bytes: ByteArray, send: (String, Map<String, Any?>) -> Unit) {
        if (relayControlOnly(friend)) return
        val frame = Bulk.decode(bytes) ?: return
        val up = uploads[friend.key]
        if (frame.kind != Bulk.UPLOAD || up == null || up.id != frame.id) return
        if (!uploadMetadataAllowed(friend.key, up.areaId, up.areaName)) {
            uploads.remove(friend.key)
            up.incoming.abandon()
            send(SessionProtocol.UPLOAD_FAILED, mapOf("upload" to up.id))
            return
        }
        if (!up.incoming.write(frame.offset, frame.data)) {
            uploads.remove(friend.key)
            send(SessionProtocol.UPLOAD_FAILED, mapOf("upload" to up.id))
        } else if (up.incoming.written == up.incoming.size) complete(friend, send)
    }

    /** The last byte arrived: re-check live authorization, check hash, and keep or delete it (ASTRA-BBS-06). */
    private fun complete(friend: BbsHost.Friend, send: (String, Map<String, Any?>) -> Unit) {
        val up = uploads.remove(friend.key) ?: return
        val saved = up.incoming.finish(up.sha256) { uploadPublishAllowed(friend.key, up.areaId, up.areaName) }
        if (saved == null) send(SessionProtocol.UPLOAD_FAILED, mapOf("upload" to up.id))
        else send(SessionProtocol.UPLOADED, mapOf("upload" to up.id, "name" to saved.name))
    }

    /** Sends what fits of each download, a chunk at a time, reading storage only as the channel takes it (INV-231). */
    fun pump(friends: Collection<BbsHost.Friend>, send: (BbsHost.Friend, String, Map<String, Any?>) -> Unit) {
        val buffer = ByteArray(Bulk.CHUNK)
        for (friend in friends) {
            if (relayControlOnly(friend)) continue
            val d = downloads[friend.key] ?: continue
            if (files.entryFor(d.entry.id, friend.key) == null) {
                downloads.remove(friend.key)
                send(friend, SessionProtocol.REFUSED, mapOf("file" to d.entry.id, "transfer" to d.id, "reason" to "gone"))
                continue
            }
            while (true) {
                var readFailed = false
                val chunk = d.pending ?: run {
                    if (d.offset >= d.entry.size) null
                    else {
                        val want = minOf(Bulk.CHUNK.toLong(), d.entry.size - d.offset).toInt()
                        val n = try {
                            d.entry.source.read(d.offset, buffer, want)
                        } catch (_: Exception) {
                            -1
                        }
                        if (n <= 0) {
                            readFailed = true
                            null
                        } else {
                            Bulk.encode(Bulk.DOWNLOAD, d.id, d.offset, buffer, n).also { d.offset += n }
                        }
                    }
                }
                if (chunk == null) {
                    downloads.remove(friend.key)
                    if (readFailed) {
                        send(friend, SessionProtocol.REFUSED, mapOf("file" to d.entry.id, "transfer" to d.id, "reason" to "unreadable"))
                    }
                    break
                }
                if (!friend.channel.sendBulk(chunk)) { d.pending = chunk; break }
                d.pending = null
            }
        }
    }

    /** A friend left: their transfers end and partial uploads are deleted. */
    fun end(friend: BbsHost.Friend) {
        relaySessions.remove(friend)?.let { session ->
            session.end("call-ended")
            if (session.retainsReceiving) {
                check(retiring.size < 10) { "receiving handle bound must include retired sessions" }
                retiring += session
            }
        }
        directResolved.remove(friend)
        downloads.remove(friend.key)
        uploads.remove(friend.key)?.incoming?.abandon()
    }

    private fun newId(): String = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }
}
