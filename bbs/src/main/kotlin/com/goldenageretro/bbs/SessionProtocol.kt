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

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.JsonException
import com.goldenageretro.peer.relay.WebSocket

/**
 * The messages of a BBS session after approval (contract §7; IMPLEMENTATION-BASELINE-67; INV-145, INV-260).
 *
 * Each message is one UTF-8 JSON object of at most [MAX_BYTES] with a `type` and `v`, nested at most [MAX_DEPTH] deep,
 * decoded strictly ([Json]). A message that breaks these rules is [Decoded.Malformed] — the host closes that friend's
 * channel; a well-formed message of a type this side does not know is [Decoded.Unknown] — ignored and counted.
 */
object SessionProtocol {
    const val VERSION = 1L
    const val MAX_BYTES = 16 * 1024
    const val MAX_DEPTH = 8
    /** Chat and post text: at most this many characters, after cleaning. */
    const val MAX_TEXT = 500

    // Friend → host
    const val CHAT_SEND = "chat-send"
    const val BOARDS_GET = "boards-get"
    const val POSTS_GET = "posts-get"
    const val POST = "post"
    /** A friend hanging up on purpose: their place is freed at once, never held for a return (baseline 84). */
    const val LEAVE = "leave"
    // Host → friend
    const val WELCOME = "welcome"
    const val FULL = "full"
    const val BYE = "bye"
    const val CHAT = "chat"
    const val BOARDS = "boards"
    const val POSTS = "posts"
    const val POSTED = "posted"
    const val BOARD_GONE = "board-gone"
    const val NOTICE = "notice"
    const val NOT_FOUND = "not-found"
    // Files (step 6): friend → host
    const val FILES_GET = "files-get"
    const val DOWNLOAD = "download"
    const val UPLOAD = "upload"
    // Files: host → friend
    const val AREAS = "areas"
    const val FILES = "files"
    const val DOWNLOAD_START = "download-start"
    const val UPLOAD_READY = "upload-ready"
    const val UPLOADED = "uploaded"
    const val UPLOAD_FAILED = "upload-failed"
    const val REFUSED = "refused"

    const val FILE_RECEIVE_READY = "file-receive-ready-v1"
    const val FILE_SAVED = "file-saved-v1"
    const val FILE_SAVED_ACK = "file-saved-ack-v1"
    const val FILE_METADATA_REFUSED = "file-metadata-refused"
    const val AREAS_GET = "areas-get"
    const val RELAY_FILE_LIMIT = 65_536L
    val FILE_TYPES = setOf(AREAS_GET, FILES_GET, DOWNLOAD, UPLOAD, AREAS, FILES, DOWNLOAD_START, UPLOAD_READY,
        UPLOADED, UPLOAD_FAILED, REFUSED, FILE_SAVED, FILE_SAVED_ACK, FILE_METADATA_REFUSED, FILE_RECEIVE_READY)

    /** A refused selected refresh, never a transfer outcome or successful empty listing. */
    data class FileMetadataRefusal(val operation: String, val area: String? = null) {
        fun fields(): Map<String, Any?> = linkedMapOf<String, Any?>("operation" to operation,
            "reason" to "metadata-too-large").apply { if (area != null) put("area", area) }
    }

    fun fileMetadataRefusal(message: Decoded.Message): FileMetadataRefusal? {
        if (message.type != FILE_METADATA_REFUSED) return null
        val f = message.fields
        if (f["reason"] != "metadata-too-large") return null
        return when (f["operation"]) {
            "areas" -> if (f.keys == setOf("operation", "reason")) FileMetadataRefusal("areas") else null
            "files" -> if (f.keys == setOf("operation", "reason", "area"))
                transferId(f["area"])?.let { FileMetadataRefusal("files", it) } else null
            else -> null
        }
    }

    /** Exact receipt identity: the authenticated live file-session owner is checked outside this wire object. */
    data class FileReceipt(val request: String, val transfer: String, val direction: String, val size: Long,
        val sha256: String, val name: String? = null) {
        fun fields(): Map<String, Any?> = linkedMapOf<String, Any?>("request" to request, "transfer" to transfer,
            "direction" to direction, "size" to size, "sha256" to sha256).apply { if (name != null) put("name", name) }
        fun sameIdentity(other: FileReceipt) = request == other.request && transfer == other.transfer &&
            direction == other.direction && size == other.size && sha256 == other.sha256
    }

    fun fileReceipt(message: Decoded.Message, limit: Long, maximum: Long = RELAY_FILE_LIMIT): FileReceipt? {
        if (maximum !in 1L..com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES || limit !in 1L..maximum || message.type !in setOf(FILE_SAVED, FILE_SAVED_ACK)) return null
        val f = message.fields
        val keys = setOf("request", "transfer", "direction", "size", "sha256") +
            if (message.type == FILE_SAVED) setOf("name") else emptySet()
        if (f.keys != keys) return null
        val request = transferId(f["request"]) ?: return null
        val transfer = transferId(f["transfer"]) ?: return null
        val direction = (f["direction"] as? String)?.takeIf { it == "upload" || it == "download" } ?: return null
        val size = (f["size"] as? Long)?.takeIf { it in 0L..limit } ?: return null
        val sha = (f["sha256"] as? String)?.takeIf { sha256Of(it) != null } ?: return null
        val name = if (message.type == FILE_SAVED) {
            val raw = f["name"] as? String ?: return null
            val max = SafeName.MAX + FileInbox.MAX_COPIES.toString().length + 3
            if (raw.isEmpty() || raw.length > max) return null
            SafeName.of(raw) ?: return null
        } else null
        return FileReceipt(request, transfer, direction, size, sha, name)
    }


    /**
     * File bytes travel on the bulk channel as `kind ‖ transfer id (8) ‖ offset (8) ‖ data`, at most [CHUNK] bytes of data,
     * interleaved with and yielding to chat (INV-231). The legacy receiver finishes when its last byte arrives: a "done"
     * message on the control channel would overtake the last chunks, since control goes first (found while writing the
     * tests), and the receiver would check an unfinished file. Selected relay senders additionally await the exact saved receipt.
     */
    object Bulk {
        const val DOWNLOAD: Byte = 1
        const val UPLOAD: Byte = 2
        const val HEADER = 1 + 8 + 8
        const val CHUNK = 60 * 1024

        class Frame(val kind: Byte, val id: String, val offset: Long, val data: ByteArray)

        fun encode(kind: Byte, id: String, offset: Long, data: ByteArray, length: Int): ByteArray {
            require(length <= CHUNK)
            val b = java.nio.ByteBuffer.allocate(HEADER + length).put(kind).put(unhex(id)).putLong(offset)
            b.put(data, 0, length)
            return b.array()
        }

        internal class HeaderRange(val kind: Byte, val id: String, val offset: Long, val dataStart: Int, val dataLength: Int)

        internal fun headerRange(bytes: ByteArray): HeaderRange? {
            if (bytes.size < HEADER || bytes.size > HEADER + CHUNK) return null
            val kind = bytes[0]
            if (kind != DOWNLOAD && kind != UPLOAD) return null
            val id = bytes.copyOfRange(1, 9).joinToString("") { "%02x".format(it) }
            val offset = java.nio.ByteBuffer.wrap(bytes, 9, 8).long
            if (offset < 0) return null
            return HeaderRange(kind, id, offset, HEADER, bytes.size - HEADER)
        }

        fun decode(bytes: ByteArray): Frame? {
            val header = headerRange(bytes) ?: return null
            return Frame(header.kind, header.id, header.offset, bytes.copyOfRange(header.dataStart, header.dataStart + header.dataLength))
        }

        private fun unhex(s: String) = ByteArray(8) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /** A 64-character lowercase hex SHA-256, or null. */
    fun sha256Of(v: Any?): ByteArray? {
        val s = v as? String ?: return null
        if (s.length != 64 || !s.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return ByteArray(32) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    /** An 8-byte transfer id as 16 lowercase hex characters, or null. */
    fun transferId(v: Any?): String? = (v as? String)?.takeIf { it.length == 16 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }

    sealed interface Decoded {
        data class Message(val type: String, val fields: Map<String, Any?>) : Decoded
        data class Unknown(val type: String) : Decoded
        object Malformed : Decoded
    }

    fun encode(type: String, fields: Map<String, Any?> = emptyMap()): ByteArray =
        encodeUnchecked(type, fields).also { require(it.size <= MAX_BYTES) { "message too large" } }

    /**
     * The most of [items] whose reply, as [encoded], fits one message: the newest when [newest], else the first
     * (baseline 1096). A board or file area can outgrow one message; its reply carries what fits, never a too-large one.
     */
    fun <T> fitting(items: List<T>, newest: Boolean, encoded: (List<T>) -> ByteArray): List<T> {
        fun part(n: Int) = if (newest) items.subList(items.size - n, items.size) else items.subList(0, n)
        var low = 0
        var high = items.size
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (encoded(part(mid)).size <= MAX_BYTES) low = mid else high = mid - 1
        }
        return part(low)
    }

    /** The same without the size check, so tests can build the oversized messages a hostile peer would send. */
    fun encodeUnchecked(type: String, fields: Map<String, Any?> = emptyMap()): ByteArray =
        Json.write(linkedMapOf<String, Any?>("type" to type, "v" to VERSION) + fields).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray, known: Set<String>): Decoded {
        if (bytes.size > MAX_BYTES) return Decoded.Malformed
        val text = runCatching { WebSocket.strictUtf8(bytes) }.getOrNull() ?: return Decoded.Malformed
        val m = try { Json.parse(text, MAX_DEPTH) as? Map<*, *> } catch (_: JsonException) { null } ?: return Decoded.Malformed
        val type = m["type"] as? String ?: return Decoded.Malformed
        if (m["v"] != VERSION) return Decoded.Malformed
        if (type !in known) return Decoded.Unknown(type)
        val body = buildMap<String, Any?> {
            for ((k, v) in m) {
                val key = k as? String ?: return Decoded.Malformed
                if (key != "type" && key != "v") put(key, v)
            }
        }
        return Decoded.Message(type, body)
    }

    /**
     * Chat and post text: control and format characters (bidirectional overrides included) removed except line breaks,
     * trimmed; null when empty or longer than [MAX_TEXT] characters — too long is refused, never silently cut.
     */
    fun cleanText(raw: String): String? {
        val kept = StringBuilder()
        var i = 0
        var marks = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val type = Character.getType(cp)
            val keep = cp == '\n'.code || (type != Character.CONTROL.toInt() && type != Character.FORMAT.toInt() &&
                type != Character.SURROGATE.toInt() && type != Character.PRIVATE_USE.toInt() && type != Character.UNASSIGNED.toInt() &&
                type != Character.LINE_SEPARATOR.toInt() && type != Character.PARAGRAPH_SEPARATOR.toInt())
            if (keep) {
                // Stacked combining marks beyond CallFrame.MAX_MARKS on one character are dropped (INV-300).
                marks = if (CallFrame.isMark(type)) marks + 1 else 0
                if (marks <= CallFrame.MAX_MARKS) kept.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        val text = kept.toString().trim()
        return if (text.isEmpty() || text.codePointCount(0, text.length) > MAX_TEXT) null else text
    }
}
