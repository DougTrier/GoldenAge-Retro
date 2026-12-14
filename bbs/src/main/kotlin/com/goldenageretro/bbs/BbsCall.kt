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

import com.goldenageretro.peer.relay.RelayPool
import com.goldenageretro.peer.relay.Sealed
import com.goldenageretro.peer.HandshakeFailure
import com.goldenageretro.peer.HandshakeOutcome
import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.PeerHandshake
import com.goldenageretro.peer.Session
import com.goldenageretro.peer.VersionRange
import com.goldenageretro.peer.noise.P256Dh
import java.security.SecureRandom

/**
 * The caller's side of a first call (IMPLEMENTATION-BASELINE-65; INV-142, INV-227). Built from a checked [Announcement];
 * the BBS that answers must prove the announced identity in the handshake, or the call ends as IDENTITY_CHANGED.
 * Replies are accepted only for this call, in order: WELCOME while dialing, then answers. No answer in time is
 * UNAVAILABLE — the same for a BBS that is off, busy or has blocked this caller.
 */
class BbsCall(
    identity: IdentityKey,
    private val bbs: Announcement.Check.Valid,
    private val topic: String,
    name: String,
    private val clock: () -> Long,
    versions: VersionRange = VersionRange(1, 1),
    private val dialMs: Long = 20_000,
    private val waitMs: Long = 150_000,
    /** Relays lose messages: the last message is sent again this often while dialing, and while waiting as a poll. */
    private val resendMs: Long = 3_000,
    private val pollMs: Long = 10_000,
) {
    enum class State { DIALING, PROVING, WAITING, APPROVED, DECLINED, UNAVAILABLE, IDENTITY_CHANGED, FAILED }

    val callId = ByteArray(CallFrame.ID_LEN).also(SecureRandom()::nextBytes)
    private val replyKeys = P256Dh.generateKeyPair()
    /** The key this call's replies are sealed to (public: it travels inside the sealed CALL). */
    val replyPublicKey: ByteArray get() = replyKeys.public
    val replyTag = CallFrame.replyTag(callId)
    private val name = CallFrame.cleanName(name)
    private val initiator = PeerHandshake.Initiator(identity, versions, expected = bbs.fingerprint)
    private var session: Session? = null
    private var since = clock()
    private var handedOver: Session? = null
    private val inbox = AfterInbox()
    private var last: BbsDesk.Outgoing? = null
    private var lastAt = 0L
    private var greetingPieces = 0
    private val greetingParts = VoiceMail.Assembly()
    private var greetingAsks = 0
    private var greetingAskedAt = 0L
    private var message: List<VoiceMail.Out> = emptyList()
    private var messageRounds = 0
    private var messageSentAt = 0L

    /** The BBS's answer to this call's message, once it arrives: KEPT, OFF, REFUSED or FULL. */
    var messageResult: VoiceMail.Result? = null
        private set

    var state = State.DIALING
        private set

    /** The first message, sealed to the announced key, to publish on the BBS's topic. */
    fun start(): BbsDesk.Outgoing {
        since = clock()
        return sent(BbsDesk.Outgoing(topic, Sealed.seal(bbs.sealKey, CallFrame.encode(CallFrame.Call(callId, replyKeys.public, initiator.start())), CallFrame.TO_BBS)))
    }

    /** Handles one sealed reply; returns the next message to publish, if any. */
    fun receive(sealed: ByteArray): BbsDesk.Outgoing? {
        val frame = Sealed.open(replyKeys, sealed, CallFrame.TO_CALLER)?.let(CallFrame::decode) ?: return null
        if (!frame.callId.contentEquals(callId)) return null
        when {
            frame is CallFrame.Welcome && state == State.DIALING -> {
                when (val outcome = initiator.receive(frame.noise)) {
                    is HandshakeOutcome.Verified -> {
                        session = outcome.session
                        state = State.PROVING
                        since = clock()
                        val finalMessage = checkNotNull(outcome.finalMessage) {
                            "Verified handshake must include final message"
                        }
                        val encoded = CallFrame.encode(CallFrame.Proof(callId, finalMessage, name))
                        val proof = Sealed.seal(bbs.sealKey, encoded, CallFrame.TO_BBS)
                        return sent(BbsDesk.Outgoing(topic, proof))
                    }
                    is HandshakeOutcome.Failed ->
                        state = if (outcome.reason == HandshakeFailure.IDENTITY_CHANGED) State.IDENTITY_CHANGED else State.FAILED
                }
            }
            frame is CallFrame.After && state == State.APPROVED -> inbox.offerLegacy(frame.packet)
            frame is CallFrame.Voice && state == State.WAITING -> {
                when (val packet = session?.open(frame.header)?.let { VoiceMail.parse(it, frame.data) }) {
                    is VoiceMail.Packet.Piece -> if (packet.kind == VoiceMail.GREETING && packet.count == greetingPieces) greetingParts.add(packet)
                    is VoiceMail.Packet.Outcome -> if (message.isNotEmpty()) messageResult = packet.result
                    else -> {}
                }
            }
            frame is CallFrame.Answer -> {
                // Answers exist only inside the session; it opens with the proof and closes at the final answer.
                val body = session?.open(frame.packet) ?: return null
                val status = body.firstOrNull() ?: return null
                // Only WAITING may say how many greeting pieces follow (INV-212); every other answer is one byte.
                if (body.size > 2 || (body.size == 2 && status != BbsDesk.Status.WAITING.code)) return null
                val pieces = if (body.size == 2) body[1].toInt() and 0xFF else 0
                if (pieces > VoiceMail.MAX_PIECES) return null
                state = when (status) {
                    BbsDesk.Status.WAITING.code -> State.WAITING.also { since = clock(); if (greetingPieces == 0) greetingPieces = pieces }
                    BbsDesk.Status.APPROVED.code -> State.APPROVED
                    BbsDesk.Status.DECLINED.code -> State.DECLINED
                    else -> return null
                }
                // APPROVED hands the session to the connection; any other final answer ends it and wipes its keys (INV-221).
                if (state == State.APPROVED) { handedOver = session; session = null }
                else if (state != State.WAITING) { session?.close(); session = null }
            }
        }
        return null
    }

    private fun sent(out: BbsDesk.Outgoing): BbsDesk.Outgoing { last = out; lastAt = clock(); return out }

    /**
     * While waiting: the BBS's greeting, only once every piece has arrived and it passes [VoiceCheck] — never played by
     * itself; the screen offers it (INV-212, INV-270).
     */
    fun greeting(): ByteArray? = greetingParts.whole()?.takeIf { VoiceCheck.check(it) is VoiceCheck.Result.Accepted }

    /**
     * While waiting: leaves [audio] as this visit's one message. It is checked here first, so a bad recording never
     * leaves the device; the pieces are sent again with each poll until the BBS answers, at most [MESSAGE_ROUNDS] times.
     */
    fun leaveMessage(audio: ByteArray): List<BbsDesk.Outgoing> {
        check(state == State.WAITING) { "only while waiting" }
        check(message.isEmpty()) { "one message per call" }
        require(VoiceCheck.check(audio) is VoiceCheck.Result.Accepted) { "not a voice message Goldenage accepts" }
        message = VoiceMail.pieces(VoiceMail.MESSAGE, audio)
        messageRounds = 1
        messageSentAt = clock()
        return message.map(::voice)
    }

    /**
     * Voice-mail timers while waiting: missing greeting pieces are asked for once a poll interval has passed, at most
     * [GREETING_ASKS] times; an unanswered message is sent again each poll interval, at most [MESSAGE_ROUNDS] times.
     */
    fun voiceTick(): List<BbsDesk.Outgoing> {
        if (state != State.WAITING) return emptyList()
        val now = clock()
        val out = ArrayList<BbsDesk.Outgoing>()
        val complete = greetingPieces > 0 && greetingParts.whole() != null
        if (greetingPieces > 0 && !complete && !greetingParts.broken && greetingAsks < GREETING_ASKS &&
            now - maxOf(since, greetingAskedAt) >= pollMs) {
            greetingAsks++
            greetingAskedAt = now
            out += voice(VoiceMail.missing(greetingParts.have))
        }
        if (message.isNotEmpty() && messageResult == null && messageRounds < MESSAGE_ROUNDS && now - messageSentAt >= pollMs) {
            messageRounds++
            messageSentAt = now
            out += message.map(::voice)
        }
        return out
    }

    private fun voice(out: VoiceMail.Out): BbsDesk.Outgoing {
        val header = checkNotNull(session) { "no session" }.seal(out.header)
        return BbsDesk.Outgoing(topic, Sealed.seal(bbs.sealKey, CallFrame.encode(CallFrame.Voice(callId, header, out.data)), CallFrame.TO_BBS))
    }

    /** After APPROVED: the call's authenticated session, handed over once to the connection layer. */
    fun takeSession(): Session? = handedOver.also { handedOver = null }

    /** After APPROVED: the next AFTER packet from the BBS, if any. */
    fun pollAfter(): ByteArray? = inbox.pollLegacy()
    fun pollSignal(): AfterSignal? = inbox.pollSignal()

    /** Does not manufacture a state transition or close Session ownership already handed to the connection. */
    fun releaseAfter() = inbox.retire()

    /** Explicitly wipes unhanded cryptographic session keys when a caller hangs up before approval. */
    fun close() {
        inbox.retire()
        session?.close()
        session = null
        handedOver?.close()
        handedOver = null
    }

    /** Current actor/pool origin checks are required outside this unopened selected admission seam. */
    fun receiveSelected(sealed: ByteArray, origin: RelayPool.Origin, poolOwner: Any): Boolean {
        if (state != State.APPROVED || !inbox.active) return false
        val frame = Sealed.open(replyKeys, sealed, CallFrame.TO_CALLER)?.let(CallFrame::decode) as? CallFrame.SelectedAfter
            ?: return false
        if (!frame.callId.contentEquals(callId)) return false
        return inbox.offerSelected(frame.packet, origin, poolOwner)
    }

    fun sendSelectedAfter(packet: ByteArray): BbsDesk.SelectedOutgoing {
        check(state == State.APPROVED && inbox.active) { "selected call is no longer active" }
        val frame = CallFrame.encode(CallFrame.SelectedAfter(callId, packet))
        return BbsDesk.SelectedOutgoing(CallFrame.selectedTag(topic), Sealed.seal(bbs.sealKey, frame, CallFrame.TO_BBS))
    }

    /** After APPROVED: an AFTER packet to the BBS, sealed to its announced key, on its topic. */
    fun sendAfter(packet: ByteArray): BbsDesk.Outgoing {
        check(state == State.APPROVED) { "only after approval" }
        return BbsDesk.Outgoing(topic, Sealed.seal(bbs.sealKey, CallFrame.encode(CallFrame.After(callId, packet)), CallFrame.TO_BBS))
    }

    /**
     * Timers: no WELCOME within [dialMs], no answer after the proof, or a wait longer than [waitMs], is UNAVAILABLE.
     * Returns the last message to send again when it is due (the BBS answers a repeat with what it already sent).
     */
    fun tick(): BbsDesk.Outgoing? {
        val now = clock()
        val elapsed = now - since
        when (state) {
            State.DIALING, State.PROVING -> if (elapsed >= dialMs) state = State.UNAVAILABLE
            State.WAITING -> if (elapsed >= waitMs) state = State.UNAVAILABLE
            else -> {}
        }
        if (state != State.DIALING && state != State.PROVING && state != State.WAITING) { session?.close(); session = null; return null }
        val every = if (state == State.WAITING) pollMs else resendMs
        return if (now - lastAt >= every) last?.also { lastAt = now } else null
    }

    companion object {
        const val GREETING_ASKS = 3
        const val MESSAGE_ROUNDS = 3
    }
}
