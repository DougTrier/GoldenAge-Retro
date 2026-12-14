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
import com.goldenageretro.peer.HandshakeOutcome
import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.PeerHandshake
import com.goldenageretro.peer.Session
import com.goldenageretro.peer.VersionRange
import com.goldenageretro.peer.noise.DhKeyPair
import java.security.MessageDigest

/**
 * The SYSOP's side of first calls (IMPLEMENTATION-BASELINE-65; INV-142, INV-217, INV-227, INV-228, INV-253).
 *
 * Everything arrives sealed through the relays; everything sent is sealed to the caller's reply key. The only things a
 * caller's message can do are start a handshake (CALL) or finish one (PROOF); **nothing a caller sends can approve,
 * decline or connect** — only the SYSOP's [approve], [decline] and [block], and this desk's own timers ([tick]).
 *
 * | State of a call id | Accepted | Everything else |
 * | --- | --- | --- |
 * | unknown | CALL, within the handshake budget | dropped |
 * | handshaking | PROOF; a repeated CALL gets the same WELCOME | dropped |
 * | waiting, answered, finished | the identical PROOF again gets the same last answer (relays lose messages) | dropped |
 * | waiting | VOICE: message pieces and requests for missing greeting pieces, bounded ([VoiceMail]) | dropped |
 * | approved (admitted) | AFTER, passed unread to the connection that owns the call's session | dropped |
 *
 * A blocked caller, a caller over the waiting limit and a BBS that is off all look the same to the caller: no answer
 * (contract §5). Before approval the caller gets only WAITING, APPROVED or DECLINED, and never an address (INV-227).
 */
class BbsDesk(
    private val identity: IdentityKey,
    /** The key callers seal to, as announced. */
    private val sealKeys: DhKeyPair,
    val trust: TrustStore,
    /**
     * The monotonic clock, in milliseconds, that the handshake limit, the start rate and each caller's wait run on
     * (baseline 530; INV-222, INV-322): a clock change never drops a waiting caller early nor keeps one waiting for ever.
     */
    private val clock: () -> Long,
    private val versions: VersionRange = VersionRange(1, 1),
    private val limits: Limits = Limits(),
    /** The SYSOP's greeting and the messages callers leave (INV-212). */
    val voice: VoiceMailbox = VoiceMailbox(clock),
) {
    data class Limits(
        val maxHandshakes: Int = 8,
        val handshakeMs: Long = 30_000,
        val handshakesPerMinute: Int = 30,
        val maxWaiting: Int = 3,
        val liveWaitMs: Long = 120_000,
        val declineCoolDownMs: Long = 600_000,
    )

    enum class Status(val code: Byte) { WAITING(1), APPROVED(2), DECLINED(3) }

    /** A sealed reply to publish on [tag]. */
    class Outgoing(val tag: String, val sealed: ByteArray)

    /** Cannot enter an ordinary publish API accepting Outgoing. */
    class SelectedOutgoing internal constructor(val tag: String, sealed: ByteArray) {
        private val bytes = sealed.copyOf()
        val sealed: ByteArray get() = bytes.copyOf()
    }

    /** A caller waiting right now for the SYSOP; [since] is on the desk's monotonic clock, never a time of day. */
    class Waiting(val fingerprint: ByteArray, val name: String, val number: String, val since: Long)

    /**
     * An approved call handed to the connection layer with its authenticated [session]; AFTER packets from the caller
     * queue in it (at most [MAX_INBOX]; more are dropped) until the connection polls them.
     */
    class Admission internal constructor(val callId: ByteArray, val fingerprint: ByteArray, val name: String, val session: Session,
                                         internal val replyKey: ByteArray) {
        private val inbox = AfterInbox()
        internal val active: Boolean get() = inbox.active
        internal fun offer(packet: ByteArray): Boolean = inbox.offerLegacy(packet)
        internal fun offerSelected(packet: ByteArray, origin: RelayPool.Origin, poolOwner: Any): Boolean =
            inbox.offerSelected(packet, origin, poolOwner)
        internal fun retire() = inbox.retire()
        fun poll(): ByteArray? = inbox.pollLegacy()
        fun pollSignal(): AfterSignal? = inbox.pollSignal()
        companion object { const val MAX_INBOX = AfterInbox.CAPACITY }
    }

    private class Handshaking(val replyKey: ByteArray, val responder: PeerHandshake.Responder, val welcome: ByteArray, val startedAt: Long)
    private class Live(val callId: ByteArray, val replyKey: ByteArray, val session: Session, val caller: Waiting) {
        /** The greeting as it was when this caller began waiting, if voice mail was on. */
        var greeting: ByteArray? = null
        var greetingResends = 0
        val message = VoiceMail.Assembly()
        /** One message per visit: once decided, repeats of its pieces get the same result, a few times. */
        var result: VoiceMail.Result? = null
        var resultSends = 0
        var voicePackets = 0
    }

    private val handshaking = LinkedHashMap<String, Handshaking>()
    private val live = LinkedHashMap<String, Live>()
    private val finished = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 256
    }
    /** The PROOF that finished each recent call, by hash: only that exact message counts as a repeat. */
    private val proofs = object : LinkedHashMap<String, ByteArray>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 256
    }
    /** The last answer sent for each recent call, sent again unchanged when the caller repeats its exact PROOF. */
    private val lastAnswer = object : LinkedHashMap<String, Outgoing>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Outgoing>?) = size > 256
    }
    private val recentStarts = ArrayDeque<Long>()
    private val admissions = LinkedHashMap<String, Admission>()
    private val newlyAdmitted = ArrayList<Admission>()

    /** Messages dropped: undecryptable, malformed, wrong direction, wrong state, over budget, blocked or over the limit. */
    var dropped = 0L
        private set

    fun waiting(): List<Waiting> = live.values.map { it.caller }

    fun receive(sealed: ByteArray): List<Outgoing> {
        val frame = Sealed.open(sealKeys, sealed, CallFrame.TO_BBS)?.let(CallFrame::decode) ?: return drop()
        val id = key(frame.callId)
        return when (frame) {
            is CallFrame.Call -> when {
                id in handshaking -> listOf(reply(handshaking.getValue(id).replyKey, frame.callId, handshaking.getValue(id).welcome))
                id in live || id in finished -> drop()
                else -> startHandshake(id, frame)
            }
            is CallFrame.Proof -> handshaking.remove(id)?.let { proofs[id] = digest(frame); finishHandshake(frame, it) }
                ?: lastAnswer[id]?.takeIf { MessageDigest.isEqual(proofs[id], digest(frame)) }?.let { listOf(it) } // an exact repeat
                ?: drop()
            is CallFrame.Welcome, is CallFrame.Answer -> drop() // the caller's side of the conversation, never the BBS's
            is CallFrame.After -> admissions[id]?.let { if (it.offer(frame.packet)) emptyList() else drop() } ?: drop()
            is CallFrame.SelectedAfter -> drop() // never strip the selected route before inner Session.open
            is CallFrame.Voice -> live[id]?.let { voiceFrom(it, frame) } ?: drop()
        }
    }

    /** Actor must establish current pool/endpoint/handle before this seam and again before Session.open. */
    fun receiveSelected(sealed: ByteArray, origin: RelayPool.Origin, poolOwner: Any): Boolean {
        val frame = Sealed.open(sealKeys, sealed, CallFrame.TO_BBS)?.let(CallFrame::decode) as? CallFrame.SelectedAfter
            ?: return false
        return admissions[key(frame.callId)]?.offerSelected(frame.packet, origin, poolOwner) ?: false
    }

    private fun startHandshake(id: String, call: CallFrame.Call): List<Outgoing> {
        expire()
        val now = clock()
        while (recentStarts.isNotEmpty() && now - recentStarts.first() >= 60_000) recentStarts.removeFirst()
        // Each handshake costs a Keystore signature: bounded in number and rate before anyone is authenticated (INV-217).
        if (handshaking.size >= limits.maxHandshakes || recentStarts.size >= limits.handshakesPerMinute) return drop()
        if (runCatching { com.goldenageretro.peer.noise.P256Dh.decode(call.replyKey) }.isFailure) return drop()
        val responder = PeerHandshake.Responder(identity, versions)
        val welcomeNoise = responder.receive(call.noise) ?: return drop()
        recentStarts.addLast(now)
        val welcome = CallFrame.encode(CallFrame.Welcome(call.callId, welcomeNoise))
        handshaking[id] = Handshaking(call.replyKey, responder, welcome, now)
        return listOf(reply(call.replyKey, call.callId, welcome))
    }

    private fun finishHandshake(proof: CallFrame.Proof, h: Handshaking): List<Outgoing> {
        val id = key(proof.callId)
        finished[id] = Unit
        val verified = h.responder.finish(proof.noise) as? HandshakeOutcome.Verified ?: return drop()
        val fp = verified.peer.fingerprint
        val caller = Waiting(fp, proof.name, BbsNumber.of(fp), clock())
        return when {
            trust.isBlocked(fp) || trust.refusesRedial(fp) -> { verified.session.close(); drop() }
            trust.admit(fp) -> listOf(answer(proof.callId, h.replyKey, verified.session, Status.APPROVED))
                .also { admitted(proof.callId, fp, caller.name, verified.session, h.replyKey) }
            trust.recentlyDeclined(fp, limits.declineCoolDownMs) ->
                listOf(answer(proof.callId, h.replyKey, verified.session, Status.DECLINED))
                    .also { verified.session.close() }
            else -> {
                trust.recordMissed(fp, caller.name, caller.number)
                // One live wait per caller: close and replace any older waiting session for the same peer.
                live.entries.removeAll {
                    val same = MessageDigest.isEqual(it.value.caller.fingerprint, fp)
                    if (same) { it.value.session.close(); lastAnswer.remove(it.key) }
                    same
                }
                if (live.size >= limits.maxWaiting) { verified.session.close(); return drop() }
                val waiting = Live(proof.callId, h.replyKey, verified.session, caller)
                live[id] = waiting
                // With voice mail on, the caller hears the greeting instead of silence (INV-212); WAITING says how many pieces.
                waiting.greeting = voice.greeting?.takeIf { voice.on }
                val pieces = waiting.greeting?.let { VoiceMail.pieces(VoiceMail.GREETING, it) }.orEmpty()
                listOf(answer(proof.callId, h.replyKey, verified.session, Status.WAITING, pieces.size)) + pieces.map { voiceTo(waiting, it) }
            }
        }
    }

    /** The SYSOP approves: a waiting call is answered now; otherwise the approval starts when the friend next calls. */
    fun approve(fingerprint: ByteArray, length: TrustStore.Length): List<Outgoing> {
        trust.approve(fingerprint, length, waitingName(fingerprint))
        val call = takeLive(fingerprint) ?: return emptyList()
        trust.admit(fingerprint)
        return listOf(answer(call.callId, call.replyKey, call.session, Status.APPROVED))
            .also { admitted(call.callId, fingerprint, call.caller.name, call.session, call.replyKey) }
    }

    fun decline(fingerprint: ByteArray): List<Outgoing> {
        trust.decline(fingerprint)
        val call = takeLive(fingerprint) ?: return emptyList()
        return listOf(answer(call.callId, call.replyKey, call.session, Status.DECLINED)).also { call.session.close() }
    }

    /**
     * A call notice's answer (IMPLEMENTATION-BASELINE-653; INV-286 as amended): 1 hour or Decline, carried out only for a
     * caller waiting now. A late tap after they left is nothing, never an approval waiting for their next call. Null when
     * nobody with that key is waiting.
     */
    fun answerWaiting(fingerprint: ByteArray, letIn: Boolean): List<Outgoing>? {
        if (waitingName(fingerprint) == null) return null
        return if (letIn) approve(fingerprint, TrustStore.Length.HOUR) else decline(fingerprint)
    }

    /** Blocked callers hear nothing, now or later: to them the BBS is simply unavailable. */
    fun block(fingerprint: ByteArray): List<Outgoing> {
        trust.block(fingerprint, waitingName(fingerprint))
        voice.delete(fingerprint)
        takeLive(fingerprint)?.let { it.session.close(); lastAnswer.remove(key(it.callId)) }
        return emptyList()
    }

    private fun waitingName(fingerprint: ByteArray): String? =
        live.values.firstOrNull { MessageDigest.isEqual(it.caller.fingerprint, fingerprint) }?.caller?.name

    /** Timers: unfinished handshakes end after [Limits.handshakeMs]; an unanswered wait ends after [Limits.liveWaitMs]. */
    fun tick(): List<Outgoing> { expire(); return emptyList() }

    private fun expire() {
        val now = clock()
        handshaking.entries.removeAll { (id, h) -> (now - h.startedAt >= limits.handshakeMs).also { if (it) finished[id] = Unit } }
        live.values.removeAll { (now - it.caller.since >= limits.liveWaitMs).also { gone -> if (gone) { it.session.close(); lastAnswer.remove(key(it.callId)) } } }
    }

    /**
     * The BBS is turned off (INV-140): every waiting caller's session is closed and its keys wiped (INV-221), handshakes
     * in progress are forgotten, and no AFTER packet is accepted any more. Trust decisions are kept.
     */
    fun turnOff() {
        live.values.forEach { it.session.close() }
        admissions.values.forEach { it.retire() }
        live.clear(); handshaking.clear(); admissions.clear(); newlyAdmitted.clear(); lastAnswer.clear()
    }

    /** Calls approved since the last look, each with its session, for the connection layer to take over. */
    fun takeAdmitted(): List<Admission> = newlyAdmitted.toList().also { newlyAdmitted.clear() }

    /** An AFTER packet to the admitted caller, sealed to its reply key, on its reply tag. */
    fun sendAfter(to: Admission, packet: ByteArray): Outgoing =
        reply(to.replyKey, to.callId, CallFrame.encode(CallFrame.After(to.callId, packet)))

    /** Selected publication requires this exact still-active admission, never a stale value with the same call id. */
    fun sendSelectedAfter(to: Admission, packet: ByteArray): SelectedOutgoing {
        check(to.active && admissions[key(to.callId)] === to) { "selected admission is no longer active" }
        val frame = CallFrame.encode(CallFrame.SelectedAfter(to.callId, packet))
        return SelectedOutgoing(CallFrame.selectedTag(CallFrame.replyTag(to.callId)), Sealed.seal(to.replyKey, frame, CallFrame.TO_CALLER))
    }

    /** The connection is over: retire this exact inbox without releasing a replacement owner. */
    fun release(admission: Admission) {
        admission.retire()
        val id = key(admission.callId)
        if (admissions[id] === admission) admissions.remove(id)
        newlyAdmitted.removeAll { it === admission }
    }

    private fun admitted(callId: ByteArray, fingerprint: ByteArray, name: String, session: Session, replyKey: ByteArray) {
        val a = Admission(callId, fingerprint, name, session, replyKey)
        admissions.put(key(callId), a)?.let { previous -> previous.retire(); newlyAdmitted.removeAll { it === previous } }
        while (admissions.size > MAX_ADMISSIONS) {
            val removed = admissions.remove(admissions.keys.first()) ?: break
            removed.retire()
            newlyAdmitted.removeAll { it === removed }
        }
        newlyAdmitted += a
    }

    private fun takeLive(fingerprint: ByteArray): Live? {
        val entry = live.entries.firstOrNull { MessageDigest.isEqual(it.value.caller.fingerprint, fingerprint) } ?: return null
        live.remove(entry.key)
        return entry.value
    }

    private fun answer(callId: ByteArray, replyKey: ByteArray, session: Session, status: Status, greetingPieces: Int = 0): Outgoing {
        val body = if (greetingPieces > 0) byteArrayOf(status.code, greetingPieces.toByte()) else byteArrayOf(status.code)
        return reply(replyKey, callId, CallFrame.encode(CallFrame.Answer(callId, session.seal(body)))).also { lastAnswer[key(callId)] = it }
    }

    /**
     * A waiting caller's voice packet. Only message pieces and requests for missing greeting pieces are accepted; each
     * waiting call may send at most [MAX_VOICE_PACKETS], ask for the greeting again [MAX_GREETING_RESENDS] times, and
     * hear one message's result at most [MAX_RESULT_SENDS] times. The message is checked before it is kept (INV-270).
     */
    private fun voiceFrom(call: Live, frame: CallFrame.Voice): List<Outgoing> {
        if (++call.voicePackets > MAX_VOICE_PACKETS) return drop()
        val packet = call.session.open(frame.header)?.let { VoiceMail.parse(it, frame.data) } ?: return drop()
        return when (packet) {
            is VoiceMail.Packet.Piece -> {
                if (packet.kind != VoiceMail.MESSAGE) return drop()
                call.result?.let { decided ->
                    return if (call.resultSends++ < MAX_RESULT_SENDS) listOf(voiceTo(call, VoiceMail.result(decided))) else drop()
                }
                call.message.add(packet)
                val decided = when {
                    call.message.broken -> VoiceMail.Result.REFUSED
                    else -> call.message.whole()?.let { voice.leave(call.caller.fingerprint, call.caller.name, call.caller.number, it) }
                        ?: return emptyList()
                }
                call.result = decided
                call.resultSends = 1
                listOf(voiceTo(call, VoiceMail.result(decided)))
            }
            is VoiceMail.Packet.Missing -> {
                val greeting = call.greeting ?: return drop()
                if (call.greetingResends++ >= MAX_GREETING_RESENDS) return drop()
                VoiceMail.pieces(VoiceMail.GREETING, greeting).filterIndexed { i, _ -> packet.have and (1 shl i) == 0 }.map { voiceTo(call, it) }
            }
            is VoiceMail.Packet.Outcome -> drop()
        }
    }

    private fun voiceTo(call: Live, out: VoiceMail.Out): Outgoing =
        reply(call.replyKey, call.callId, CallFrame.encode(CallFrame.Voice(call.callId, call.session.seal(out.header), out.data)))

    private fun reply(replyKey: ByteArray, callId: ByteArray, frame: ByteArray) =
        Outgoing(CallFrame.replyTag(callId), Sealed.seal(replyKey, frame, CallFrame.TO_CALLER))

    private fun drop(): List<Outgoing> { dropped++; return emptyList() }

    private fun digest(proof: CallFrame.Proof): ByteArray = MessageDigest.getInstance("SHA-256").digest(CallFrame.encode(proof))

    private fun key(callId: ByteArray) = com.goldenageretro.peer.relay.NostrEvent.hex(callId)

    companion object {
        /** Approved calls whose AFTER packets are accepted at once: ten friends, with room for reconnects. */
        const val MAX_ADMISSIONS = 32
        /** A 30-second message is at most 6 pieces; three full resends of it, a few greeting requests and a margin. */
        const val MAX_VOICE_PACKETS = 32
        const val MAX_GREETING_RESENDS = 3
        const val MAX_RESULT_SENDS = 4
    }
}
