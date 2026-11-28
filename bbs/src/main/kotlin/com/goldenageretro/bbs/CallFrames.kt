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

import com.goldenageretro.peer.Session
import com.goldenageretro.peer.noise.SymmetricState
import com.goldenageretro.peer.relay.NostrEvent
import java.nio.ByteBuffer

/**
 * The first-call messages, each carried sealed through the relays (IMPLEMENTATION-BASELINE-65; INV-227, INV-228).
 * They hold only what the handshake needs — a call id, a key to seal replies to, Noise messages, a display name — and
 * never an address. Parsing is exact: every length is checked and nothing may follow the last field.
 */
sealed interface CallFrame {
    val callId: ByteArray

    /** Caller → BBS: HELLO (Noise message 1) and the key replies are sealed to. */
    class Call(override val callId: ByteArray, val replyKey: ByteArray, val noise: ByteArray) : CallFrame
    /** BBS → caller: WELCOME (Noise message 2, signed by the BBS identity). */
    class Welcome(override val callId: ByteArray, val noise: ByteArray) : CallFrame
    /** Caller → BBS: PROOF (Noise message 3, the caller's signature) and a display name. */
    class Proof(override val callId: ByteArray, val noise: ByteArray, val name: String) : CallFrame
    /** BBS → caller: WAITING, APPROVED or DECLINED, inside the call's authenticated session. */
    class Answer(override val callId: ByteArray, val packet: ByteArray) : CallFrame
    /**
     * Either way, only after APPROVED: a packet sealed by the call's session, opaque here — the approved friends'
     * addresses and the relay slow lane travel in these (package `meet`), never before approval (INV-227).
     */
    class After(override val callId: ByteArray, val packet: ByteArray) : CallFrame
    /** Distinct sealed-route marker; origin/actor checks and inner Session authentication are still required. */
    class SelectedAfter(callId: ByteArray, packet: ByteArray) : CallFrame {
        private val idBytes = callId.also { require(it.size == ID_LEN) }.copyOf()
        private val packetBytes = packet.also { require(it.size in Session.MIN_PACKET..Session.MAX_PACKET) }.copyOf()
        override val callId: ByteArray get() = idBytes.copyOf()
        val packet: ByteArray get() = packetBytes.copyOf()
    }
    /**
     * Either way, only while a caller waits: a voice-mail [header] sealed by the call's session and, for a piece of audio,
     * its [data] (see [VoiceMail]), relays only (INV-227). The session's packets are small, so the audio travels beside
     * the header, bound to it by the SHA-256 the header carries: only the authenticated sender can vouch for a piece.
     */
    class Voice(override val callId: ByteArray, val header: ByteArray, val data: ByteArray) : CallFrame

    companion object {
        const val CALL: Byte = 1
        const val WELCOME: Byte = 2
        const val PROOF: Byte = 3
        const val ANSWER: Byte = 4
        const val AFTER: Byte = 5
        const val VOICE: Byte = 6
        const val SELECTED_AFTER: Byte = 7
        const val ID_LEN = 16
        const val KEY_LEN = 65
        const val MAX_NOISE = 4_096
        const val MAX_NAME_CHARS = 32

        /** Contexts that keep a frame sealed for one direction from being opened as the other. */
        const val TO_BBS = "to-bbs"
        const val TO_CALLER = "to-caller"

        /** The relay tag a caller listens on for this call's replies: unlinkable to the caller and to other calls. */
        fun replyTag(callId: ByteArray): String =
            NostrEvent.hex(SymmetricState.sha256("goldenage-bbs-reply-v1|".toByteArray() + callId))

        /** Separate destination namespace; this hash is routing only, never endpoint or peer permission. */
        fun selectedTag(destination: String): String =
            NostrEvent.hex(SymmetricState.sha256("goldenage-bbs-selected-v1|".toByteArray(Charsets.UTF_8) + destination.toByteArray(Charsets.UTF_8)))

        fun encode(frame: CallFrame): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            fun u16(v: Int) { out.write(v ushr 8); out.write(v) }
            fun bytes(b: ByteArray) { u16(b.size); out.write(b) }
            when (frame) {
                is Call -> { out.write(CALL.toInt()); out.write(frame.callId); out.write(frame.replyKey); bytes(frame.noise) }
                is Welcome -> { out.write(WELCOME.toInt()); out.write(frame.callId); bytes(frame.noise) }
                is Proof -> {
                    out.write(PROOF.toInt()); out.write(frame.callId); bytes(frame.noise)
                    val name = frame.name.toByteArray(Charsets.UTF_8); out.write(name.size); out.write(name)
                }
                is Answer -> { out.write(ANSWER.toInt()); out.write(frame.callId); bytes(frame.packet) }
                is After -> { out.write(AFTER.toInt()); out.write(frame.callId); bytes(frame.packet) }
                is SelectedAfter -> { out.write(SELECTED_AFTER.toInt()); out.write(frame.callId); bytes(frame.packet) }
                is Voice -> { out.write(VOICE.toInt()); out.write(frame.callId); bytes(frame.header); u16(frame.data.size); out.write(frame.data) }
            }
            return out.toByteArray()
        }

        fun decode(data: ByteArray): CallFrame? {
            val b = ByteBuffer.wrap(data)
            fun take(n: Int): ByteArray? = if (n < 0 || b.remaining() < n) null else ByteArray(n).also { b.get(it) }
            fun sized(max: Int): ByteArray? {
                if (b.remaining() < 2) return null
                val n = b.short.toInt() and 0xffff
                return if (n == 0 || n > max) null else take(n)
            }
            if (!b.hasRemaining()) return null
            val type = b.get()
            val id = take(ID_LEN) ?: return null
            val frame = when (type) {
                CALL -> Call(id, take(KEY_LEN) ?: return null, sized(MAX_NOISE) ?: return null)
                WELCOME -> Welcome(id, sized(MAX_NOISE) ?: return null)
                PROOF -> {
                    val noise = sized(MAX_NOISE) ?: return null
                    if (!b.hasRemaining()) return null
                    val nameBytes = take(b.get().toInt() and 0xff) ?: return null
                    val name = runCatching { com.goldenageretro.peer.relay.WebSocket.strictUtf8(nameBytes) }.getOrNull() ?: return null
                    if (name != cleanName(name)) return null
                    Proof(id, noise, name)
                }
                ANSWER -> Answer(id, sized(MAX_NOISE) ?: return null)
                AFTER -> After(id, sized(MAX_NOISE) ?: return null)
                SELECTED_AFTER -> {
                    val packet = sized(Session.MAX_PACKET) ?: return null
                    if (packet.size < Session.MIN_PACKET) return null
                    SelectedAfter(id, packet)
                }
                VOICE -> {
                    val header = sized(MAX_NOISE) ?: return null
                    if (b.remaining() < 2) return null
                    val n = b.short.toInt() and 0xffff
                    if (n > VoiceMail.PIECE) return null
                    Voice(id, header, take(n) ?: return null)
                }
                else -> return null
            }
            return if (b.hasRemaining()) null else frame
        }

        /**
         * A display name is text only: control and format characters (including bidirectional overrides, the Trojan Source
         * trick) removed, trimmed, at most 32 characters. It is a hint, never an identity (contract §1).
         */
        fun cleanName(raw: String): String {
            val trimmed = stripUnsafe(raw).trim()
            val end = if (trimmed.codePointCount(0, trimmed.length) > MAX_NAME_CHARS) trimmed.offsetByCodePoints(0, MAX_NAME_CHARS) else trimmed.length
            return trimmed.substring(0, end).trim()
        }

        /** Control, format (bidirectional overrides included), separator and unassigned characters removed; no length limit. */
        fun stripUnsafe(raw: String): String {
            val kept = StringBuilder()
            var i = 0
            var marks = 0
            while (i < raw.length) {
                val cp = raw.codePointAt(i)
                val type = Character.getType(cp)
                if (type != Character.CONTROL.toInt() && type != Character.FORMAT.toInt() && type != Character.SURROGATE.toInt() &&
                    type != Character.PRIVATE_USE.toInt() && type != Character.UNASSIGNED.toInt() &&
                    type != Character.LINE_SEPARATOR.toInt() && type != Character.PARAGRAPH_SEPARATOR.toInt()) {
                    // Stacked combining marks ("zalgo") beyond MAX_MARKS on one character are dropped (INV-300).
                    marks = if (isMark(type)) marks + 1 else 0
                    if (marks <= MAX_MARKS) kept.appendCodePoint(cp)
                }
                i += Character.charCount(cp)
            }
            return kept.toString()
        }

        /** At most this many combining marks on one character: enough for any written language (INV-300). */
        const val MAX_MARKS = 4

        fun isMark(type: Int) = type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
    }
}
