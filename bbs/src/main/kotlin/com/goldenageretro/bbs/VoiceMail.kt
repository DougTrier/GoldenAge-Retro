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

import com.goldenageretro.peer.relay.NostrEvent

/**
 * Voice mail (INV-212, INV-270; IMPLEMENTATION-BASELINE-71). The SYSOP records a greeting and turns voice mail on; a
 * caller who is waiting hears it and may leave one message of at most 30 seconds. Both travel only through the relays,
 * inside the call's session, in at most [MAX_PIECES] pieces of [PIECE] bytes, and are checked by [VoiceCheck] before
 * they are kept or offered for playing. Nothing plays by itself.
 *
 * Headers inside the session (the first byte says which); a piece's audio travels beside its header, bound to it by
 * the SHA-256 the header carries, since the session's packets are small (CallFrame.Voice):
 * - [GREETING] index, count, SHA-256 of the audio — BBS to caller.
 * - [MESSAGE] index, count, SHA-256 of the audio — caller to BBS.
 * - [MISSING] a bitmask of the greeting pieces the caller has — caller to BBS, to ask for the rest.
 * - [RESULT] one [Result] code — BBS to caller, sent again when the caller repeats a piece of a decided message.
 */
object VoiceMail {
    const val PIECE = 12_288
    const val MAX_PIECES = 6
    const val GREETING: Byte = 1
    const val MESSAGE: Byte = 2
    const val MISSING: Byte = 3
    const val RESULT: Byte = 4

    enum class Result(val code: Byte) { KEPT(1), OFF(2), REFUSED(3), FULL(4) }

    sealed class Packet {
        class Piece(val kind: Byte, val index: Int, val count: Int, val data: ByteArray) : Packet()
        class Missing(val have: Int) : Packet()
        class Outcome(val result: Result) : Packet()
    }

    /** A piece: the header to seal in the session and the audio that travels beside it. */
    class Out(val header: ByteArray, val data: ByteArray)

    /** The pieces of [audio]: at most [MAX_PIECES] of [PIECE] bytes, each with its header. */
    fun pieces(kind: Byte, audio: ByteArray): List<Out> {
        require(audio.isNotEmpty() && audio.size <= PIECE * MAX_PIECES)
        val count = (audio.size + PIECE - 1) / PIECE
        return (0 until count).map { i ->
            val data = audio.copyOfRange(i * PIECE, minOf(audio.size, (i + 1) * PIECE))
            Out(byteArrayOf(kind, i.toByte(), count.toByte()) + sha256(data), data)
        }
    }

    private fun sha256(data: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(data)

    fun missing(have: Int): Out = Out(byteArrayOf(MISSING, have.toByte()), ByteArray(0))
    fun result(result: Result): Out = Out(byteArrayOf(RESULT, result.code), ByteArray(0))

    /**
     * Exact parsing of an opened [header] and the [data] beside it: every field bounded, nothing trailing, a piece's
     * audio exactly what its header vouches for and anything else with no audio; otherwise null and dropped.
     */
    fun parse(p: ByteArray, data: ByteArray): Packet? {
        if (p.isEmpty()) return null
        return when (p[0]) {
            GREETING, MESSAGE -> {
                if (p.size != 3 + 32 || data.isEmpty() || data.size > PIECE) return null
                val index = p[1].toInt() and 0xFF
                val count = p[2].toInt() and 0xFF
                if (count == 0 || count > MAX_PIECES || index >= count) return null
                if (!java.security.MessageDigest.isEqual(p.copyOfRange(3, p.size), sha256(data))) return null
                Packet.Piece(p[0], index, count, data)
            }
            MISSING -> if (p.size != 2 || data.isNotEmpty() || (p[1].toInt() and 0xFF) >= (1 shl MAX_PIECES)) null else Packet.Missing(p[1].toInt() and 0xFF)
            RESULT -> if (p.size != 2 || data.isNotEmpty()) null else Result.values().firstOrNull { it.code == p[1] }?.let { Packet.Outcome(it) }
            else -> null
        }
    }

    /**
     * Puts one audio file back together from its pieces. The first piece fixes the count; a piece with another count, an
     * index already filled with different bytes, or a total over [VoiceCheck.MAX_BYTES] ends it as [broken] — relays may
     * repeat a piece, but never change one. Only every piece but the last is a full [PIECE].
     */
    class Assembly {
        private var parts: Array<ByteArray?>? = null
        var broken = false
            private set

        val have: Int get() = parts?.withIndex()?.fold(0) { mask, (i, part) -> if (part != null) mask or (1 shl i) else mask } ?: 0
        val count: Int get() = parts?.size ?: 0

        fun add(piece: Packet.Piece) {
            if (broken) return
            val all = parts ?: arrayOfNulls<ByteArray>(piece.count).also { parts = it }
            val full = piece.index < piece.count - 1
            if (piece.count != all.size || (full && piece.data.size != PIECE)) { broken = true; return }
            val before = all[piece.index]
            if (before != null) { if (!before.contentEquals(piece.data)) broken = true; return }
            all[piece.index] = piece.data
            if (all.sumOf { it?.size ?: 0 } > VoiceCheck.MAX_BYTES) broken = true
        }

        /** The whole file once every piece is in, else null. */
        fun whole(): ByteArray? {
            val all = parts ?: return null
            if (broken) return null
            val present = all.filterNotNull()
            if (present.size != all.size) return null
            return present.fold(ByteArray(0)) { acc, part -> acc + part }
        }
    }
}

/**
 * The SYSOP's voice mail (INV-212): off until a greeting is recorded and voice mail is turned on; one message per
 * caller key (a newer one replaces theirs), at most [MAX_MESSAGES] callers, each kept [KEEP_MS] or until the SYSOP
 * deletes it. When full, a new caller's message is refused rather than silently removing someone else's. The clock is
 * given, so expiry is tested exactly (INV-265); in the app it is the [SteadyClock], so a clock set forward never deletes a
 * message early (baseline 530; INV-322).
 */
class VoiceMailbox(private val clock: () -> Long) {
    class Message(val fingerprint: String, val name: String, val number: String, val at: Long, val durationMs: Long, val audio: ByteArray)

    private val kept = LinkedHashMap<String, Message>()
    var greeting: ByteArray? = null
        private set
    var greetingMs = 0L
        private set
    var on = false
        private set

    /** Keeps [audio] as the greeting if it passes [VoiceCheck]; a refused greeting changes nothing. */
    fun setGreeting(audio: ByteArray): VoiceCheck.Result = VoiceCheck.check(audio).also {
        if (it is VoiceCheck.Result.Accepted) { greeting = audio.copyOf(); greetingMs = it.durationMs }
    }

    /** Removing the greeting also turns voice mail off: there is nothing for a caller to hear. */
    fun clearGreeting() { greeting = null; greetingMs = 0; on = false }

    /** Voice mail turns on only with a greeting (INV-212). */
    fun turnOn(): Boolean { on = greeting != null; return on }
    fun turnOff() { on = false }

    fun leave(fingerprint: ByteArray, name: String, number: String, audio: ByteArray): VoiceMail.Result {
        if (!on) return VoiceMail.Result.OFF
        val checked = VoiceCheck.check(audio) as? VoiceCheck.Result.Accepted ?: return VoiceMail.Result.REFUSED
        prune()
        val key = NostrEvent.hex(fingerprint)
        if (key !in kept && kept.size >= MAX_MESSAGES) return VoiceMail.Result.FULL
        kept.remove(key)
        kept[key] = Message(key, name, number, clock(), checked.durationMs, audio.copyOf())
        return VoiceMail.Result.KEPT
    }

    /** Newest first; expired ones are gone. */
    fun messages(): List<Message> { prune(); return kept.values.toList().asReversed() }

    fun delete(fingerprint: ByteArray) { kept.remove(NostrEvent.hex(fingerprint)) }

    private fun prune() {
        val now = clock()
        kept.values.removeAll { now - it.at >= KEEP_MS }
    }

    /**
     * The mailbox's durable form without its audio (INV-275): the greeting's and each message's SHA-256 name the audio
     * that [BbsState] keeps beside the state. Expired messages are not saved.
     */
    fun save(): Map<String, Any?> {
        prune()
        return mapOf(
            "on" to on,
            "greeting" to greeting?.let { NostrEvent.hex(sha256(it)) },
            "messages" to kept.values.map { mapOf("fingerprint" to it.fingerprint, "name" to it.name, "number" to it.number,
                "at" to it.at, "sha256" to NostrEvent.hex(sha256(it.audio))) },
        )
    }

    companion object {
        const val MAX_MESSAGES = 20
        const val KEEP_MS = 7L * 24 * 60 * 60 * 1000

        internal fun sha256(b: ByteArray): ByteArray = java.security.MessageDigest.getInstance("SHA-256").digest(b)

        /**
         * A mailbox from [save]'s form, with each audio file read through [audio] by its SHA-256. Audio that is missing,
         * does not match its SHA-256 or fails [VoiceCheck] is not loaded, and is counted in [Restored.skipped] so the SYSOP
         * can be told; a greeting that cannot be loaded leaves voice mail off (INV-212). Null if the form itself is wrong,
         * decided for every message before any audio is read (baseline 113).
         */
        fun restore(clock: () -> Long, saved: Map<String, Any?>, audio: (String) -> ByteArray?): Restored? = try {
            val messages = admit(saved) ?: return null
            var skipped = 0
            val references = mutableListOf<AudioReference>()
            fun verified(reference: String, sha: String): Pair<ByteArray, Long>? {
                val bytes = audio(sha)
                val ms = bytes?.let { (VoiceCheck.check(it) as? VoiceCheck.Result.Accepted)?.durationMs }
                val good = bytes != null && ms != null && NostrEvent.hex(sha256(bytes)) == sha
                references += AudioReference(reference, sha, good)
                return if (good) bytes to ms else null
            }
            val box = VoiceMailbox(clock)
            (saved["greeting"] as String?)?.let { sha ->
                val g = verified("greeting", sha)
                if (g == null) skipped++ else {
                    // A verified greeting still needs its saved on/off: absent or null is not understood.
                    box.greeting = g.first; box.greetingMs = g.second; box.on = saved["on"] as Boolean
                }
            }
            for (m in messages) {
                val v = verified("message:${m.fingerprint}", m.sha256)
                if (v == null) skipped++
                else box.kept[m.fingerprint] = Message(
                    m.fingerprint, CallFrame.cleanName(m.name), m.number, m.at, v.second, v.first,
                )
            }
            box.prune()
            Restored(box, skipped, references)
        } catch (_: RuntimeException) {
            null
        }

        private val FINGERPRINT = Regex("[0-9a-f]{64}")

        /** One admitted saved message, before its audio is looked up. */
        private class SavedMessage(
            val fingerprint: String,
            val name: String,
            val number: String,
            val at: Long,
            val sha256: String,
        )

        /**
         * Every present value of the kind [save] writes, at most [MAX_MESSAGES] messages and one per
         * caller; null otherwise. Never hide malformed metadata behind missing audio or replace a
         * repeated caller. A digest needs only text here: invalid audio stays a separate occurrence.
         */
        private fun admit(saved: Map<String, Any?>): List<SavedMessage>? {
            if (saved["greeting"].let { it != null && it !is String }) return null
            if (saved["on"].let { it != null && it !is Boolean }) return null
            val forms = saved["messages"] as? List<*> ?: return null
            if (forms.size > MAX_MESSAGES) return null
            val callers = HashSet<String>()
            return forms.map { form ->
                val message = (form as? Map<*, *>)?.let(::admitMessage) ?: return null
                if (!callers.add(message.fingerprint)) return null
                message
            }
        }

        /** Exact saved fields, without resolving or validating the referenced audio. */
        private fun admitMessage(form: Map<*, *>): SavedMessage? {
            val fingerprint = (form["fingerprint"] as? String)?.takeIf { it.matches(FINGERPRINT) } ?: return null
            val name = form["name"] as? String ?: return null
            val number = form["number"] as? String ?: return null
            val at = form["at"] as? Long ?: return null
            val sha = form["sha256"] as? String ?: return null
            return SavedMessage(fingerprint, name, number, at, sha)
        }
    }

    internal data class AudioReference(val reference: String, val sha: String, val verified: Boolean) {
        val recoveryKey: String get() = NostrEvent.hex(sha256("$reference:$sha".toByteArray(Charsets.UTF_8)))
    }

    internal fun audioReferences(): List<AudioReference> =
        listOfNotNull(greeting?.let { AudioReference("greeting", NostrEvent.hex(sha256(it)), true) }) +
            kept.values.map { AudioReference("message:${it.fingerprint}", NostrEvent.hex(sha256(it.audio)), true) }

    class Restored internal constructor(val mailbox: VoiceMailbox, val skipped: Int, internal val references: List<AudioReference> = emptyList())
}
