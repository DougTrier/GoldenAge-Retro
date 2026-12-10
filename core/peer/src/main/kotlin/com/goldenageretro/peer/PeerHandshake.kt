/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.noise.CipherState
import com.goldenageretro.peer.noise.Dh
import com.goldenageretro.peer.noise.NnHandshake
import com.goldenageretro.peer.noise.NoiseException
import com.goldenageretro.peer.noise.NonceLimitException
import com.goldenageretro.peer.noise.P256Dh
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Protocol versions a side speaks; the highest both speak is used (BBS-CONNECTION-CONTRACT §4). */
data class VersionRange(val lowest: Int, val highest: Int) {
    init { require(lowest in 1..0xffff && highest in lowest..0xffff) }
}

/** Why a handshake ended without a session. Each is shown plainly to the person (INV-223). */
enum class HandshakeFailure { MALFORMED, VERSION_MISMATCH, BAD_SIGNATURE, IDENTITY_CHANGED, OUT_OF_TURN }

/** The end of a handshake. A [Session] exists only inside [Verified] (INV-229). */
sealed interface HandshakeOutcome {
    class Verified internal constructor(val session: Session, val peer: PeerIdentity, val version: Int,
        /** The initiator's last message, to send; null on the responder. */
        val finalMessage: ByteArray?) : HandshakeOutcome
    data class Failed(val reason: HandshakeFailure) : HandshakeOutcome
}

/**
 * Goldenage's handshake: Noise NN for fresh keys, then each side signs the handshake with its identity key (INV-215 as
 * amended; the TLS 1.3 and IKEv2 method).
 *
 * 1. Initiator → responder: `e`, and the versions it speaks (hashed into the transcript, so a downgrade is detected).
 * 2. Responder → initiator (encrypted): `e, ee`, the chosen version, its public key, and its signature over
 *    ("responder" ‖ chosen version ‖ the handshake hash before this payload), which covers both ephemeral keys.
 * 3. Initiator → responder, the first transport packet: its public key and signature over ("initiator" ‖ the final hash).
 *
 * Both roles end in one place that checks the peer's signature and pinned identity before a [Session] is made; there is
 * no other path to one (INV-229, CVE-2026-44700).
 */
object PeerHandshake {
    private val PROLOGUE = "goldenage-peer-v1".toByteArray(Charsets.US_ASCII)
    private val AUTH = "goldenage-peer-auth-v1".toByteArray(Charsets.US_ASCII)

    class Initiator(private val identity: IdentityKey, private val versions: VersionRange,
        /** The fingerprint remembered for this BBS, if any; a different key is IDENTITY_CHANGED (INV-142). */
        private val expected: ByteArray? = null, dh: Dh = P256Dh, fixedEphemeral: com.goldenageretro.peer.noise.DhKeyPair? = null) {
        private val noise = NnHandshake(dh, initiator = true, prologue = PROLOGUE, fixedEphemeral = fixedEphemeral)
        private var used = false

        fun start(): ByteArray {
            if (used) throw NoiseException("already started")
            used = true
            return noise.writeMessage1(ByteBuffer.allocate(4).putShort(versions.lowest.toShort()).putShort(versions.highest.toShort()).array())
        }

        fun receive(message2: ByteArray): HandshakeOutcome {
            val signedHashPrefix: ByteArray
            val payload = try {
                // The hash the responder signed is the one before its payload: after `e, ee`, before the ciphertext.
                val body = noise.readMessage2Capturing(message2)
                signedHashPrefix = body.first
                body.second
            } catch (_: NoiseException) { return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED) }
            val read = Reader(payload)
            val chosen = read.u16() ?: return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED)
            val key = read.bytes(Signatures.MAX_PUBLIC_KEY) ?: return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED)
            val signature = read.bytes(Signatures.MAX_SIGNATURE) ?: return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED)
            if (!read.done) return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED)
            if (chosen !in versions.lowest..versions.highest) return HandshakeOutcome.Failed(HandshakeFailure.VERSION_MISMATCH)
            if (!Signatures.verify(key, signed(RESPONDER, chosen, signedHashPrefix), signature))
                return HandshakeOutcome.Failed(HandshakeFailure.BAD_SIGNATURE)
            val peer = PeerIdentity(key)
            expected?.let { if (!peer.sameAs(it)) return HandshakeOutcome.Failed(HandshakeFailure.IDENTITY_CHANGED) }
            val finalHash = noise.handshakeHash
            val (send, receive) = noise.split()
            val session = Session(send, receive)
            var succeeded = false
            try {
                val proof = Writer().bytes(identity.publicKey)
                    .bytes(identity.sign(signed(INITIATOR, chosen, finalHash))).array()
                val sealed = session.seal(proof)
                succeeded = true
                return HandshakeOutcome.Verified(session, peer, chosen, sealed)
            } finally {
                if (!succeeded) session.close()
            }
        }
    }

    class Responder(private val identity: IdentityKey, private val versions: VersionRange, dh: Dh = P256Dh,
        fixedEphemeral: com.goldenageretro.peer.noise.DhKeyPair? = null) {
        private val noise = NnHandshake(dh, initiator = false, prologue = PROLOGUE, fixedEphemeral = fixedEphemeral)
        private var chosen = 0
        private var finalHash: ByteArray? = null
        private var session: Session? = null

        /**
         * Answers message 1 with message 2, or null when nothing should be sent: malformed (including an ephemeral key that is
         * not a point on the curve, found by the tests 2026-09-28), or no common version. Never throws on caller input.
         */
        fun receive(message1: ByteArray): ByteArray? = try { answer(message1) } catch (_: NoiseException) { null }

        private fun answer(message1: ByteArray): ByteArray? {
            val payload = noise.readMessage1(message1)
            if (payload.size != 4) return null
            val buffer = ByteBuffer.wrap(payload)
            val lowest = buffer.short.toInt() and 0xffff
            val highest = buffer.short.toInt() and 0xffff
            if (lowest == 0 || highest < lowest) return null
            val common = minOf(highest, versions.highest)
            if (common < maxOf(lowest, versions.lowest)) return null
            chosen = common
            val message2 = noise.writeMessage2Signed { hashBeforePayload ->
                Writer().u16(common).bytes(identity.publicKey).bytes(identity.sign(signed(RESPONDER, common, hashBeforePayload))).array()
            }
            finalHash = noise.handshakeHash
            val (send, receive) = noise.split()
            session = Session(send, receive)
            return message2
        }

        /** Checks the initiator's proof: the only way the responder gets a [Session]. */
        fun finish(message3: ByteArray): HandshakeOutcome {
            val pending = session ?: return HandshakeOutcome.Failed(HandshakeFailure.OUT_OF_TURN)
            val hash = finalHash ?: run {
                pending.close()
                session = null
                return HandshakeOutcome.Failed(HandshakeFailure.OUT_OF_TURN)
            }
            session = null
            var verified = false
            try {
                val proof = pending.open(message3) ?: return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED)
                val read = Reader(proof)
                val key = read.bytes(Signatures.MAX_PUBLIC_KEY)
                    ?: return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED)
                val signature = read.bytes(Signatures.MAX_SIGNATURE)
                    ?: return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED)
                if (!read.done) return HandshakeOutcome.Failed(HandshakeFailure.MALFORMED)
                if (!Signatures.verify(key, signed(INITIATOR, chosen, hash), signature)) {
                    return HandshakeOutcome.Failed(HandshakeFailure.BAD_SIGNATURE)
                }
                verified = true
                return HandshakeOutcome.Verified(pending, PeerIdentity(key), chosen, null)
            } finally {
                if (!verified) pending.close()
            }
        }
    }

    private const val RESPONDER: Byte = 1
    private const val INITIATOR: Byte = 2
    private fun signed(role: Byte, version: Int, hash: ByteArray) =
        AUTH + byteArrayOf(role, (version ushr 8).toByte(), version.toByte()) + hash

    /** Length-prefixed fields: a 16-bit big-endian length, then the bytes. */
    private class Writer {
        private val out = ByteArrayOutputStream()
        fun u16(v: Int) = apply { out.write(v ushr 8); out.write(v) }
        fun bytes(b: ByteArray) = apply { u16(b.size); out.write(b) }
        fun array(): ByteArray = out.toByteArray()
    }

    private class Reader(private val data: ByteArray) {
        private var at = 0
        val done get() = at == data.size
        fun u16(): Int? = if (at + 2 > data.size) null else (((data[at].toInt() and 0xff) shl 8) or (data[at + 1].toInt() and 0xff)).also { at += 2 }
        fun bytes(max: Int): ByteArray? {
            val len = u16() ?: return null
            if (len == 0 || len > max || at + len > data.size) return null
            return data.copyOfRange(at, at + len).also { at += len }
        }
    }
}

/**
 * An authenticated, encrypted session over packets that may be lost, reordered or repeated. Each packet is
 * `counter (8 bytes) ‖ AES-GCM(ciphertext)` with the counter as nonce and associated data; a 2048-packet replay window
 * refuses repeats and anything older (INV-216). Only [PeerHandshake] creates one (INV-229).
 */
class Session internal constructor(private val sendKey: CipherState, private val receiveKey: CipherState) {
    private val sessionLock = Any()
    private var sent = 0L
    private var highest = -1L
    private val window = java.util.BitSet(WINDOW)
    @Volatile var rejected = 0L
        private set
    @Volatile var closed = false
        private set

    /** A packet carrying [plaintext]. Throws [NonceLimitException] at the limit: renegotiate (INV-216). */
    fun seal(plaintext: ByteArray): ByteArray = synchronized(sessionLock) {
        if (closed) throw NoiseException("session closed")
        if (plaintext.size > MAX_PLAINTEXT) throw NoiseException("packet too large")
        val n = sent
        val header = ByteBuffer.allocate(8).putLong(n).array()
        val body = sendKey.encryptAt(n, header, plaintext)
        sent++
        header + body
    }

    /** The plaintext, or null for a packet that is malformed, forged, repeated or too old — dropped unread (INV-216). */
    fun open(packet: ByteArray): ByteArray? = synchronized(sessionLock) {
        if (closed) return null
        if (packet.size < MIN_PACKET || packet.size > MAX_PACKET) return reject()
        val n = ByteBuffer.wrap(packet, 0, 8).long
        if (n < 0 || n >= CipherState.NONCE_LIMIT) return reject()
        if (highest >= 0 && n <= highest - WINDOW) return reject()
        if (n <= highest && window.get((n % WINDOW).toInt())) return reject()
        val plain = try { receiveKey.decryptAt(n, packet.copyOfRange(0, 8), packet.copyOfRange(8, packet.size)) }
            catch (_: NoiseException) { return reject() }
        // Only an authentic packet moves the window.
        if (n > highest) {
            for (i in (highest + 1).coerceAtLeast(n - WINDOW + 1)..n) window.clear((i % WINDOW).toInt())
            highest = n
        }
        window.set((n % WINDOW).toInt())
        plain
    }

    /**
     * Counted, never fatal: over UDP anyone who knows the address can send forged packets, so letting them end the session
     * would let a stranger hang up a call they cannot read (INV-216, amended 2026-09-28).
     */
    private fun reject(): ByteArray? {
        rejected++
        return null
    }

    /** Ends the session and overwrites its keys. */
    fun close() = synchronized(sessionLock) {
        closed = true
        sendKey.destroy()
        receiveKey.destroy()
    }

    companion object {
        const val WINDOW = 2048
        const val MAX_PLAINTEXT = 1200
        const val MIN_PACKET = 8 + CipherState.TAG_LEN
        const val MAX_PACKET = MIN_PACKET + MAX_PLAINTEXT
    }
}
