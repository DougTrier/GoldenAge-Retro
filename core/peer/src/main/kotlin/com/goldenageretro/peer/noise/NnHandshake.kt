/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.noise

/**
 * Noise's NN pattern (Noise §7.4): `-> e`, `<- e, ee`. Fresh ephemeral keys on both sides give forward secrecy; identity is
 * proven afterwards by signatures over [SymmetricState.h] (INV-215 as amended). A strict two-step state machine: each call
 * is valid in exactly one state, and anything else throws, so a message can never be processed out of turn (INV-228's
 * spirit at the transport level).
 */
class NnHandshake(
    private val dh: Dh,
    val initiator: Boolean,
    prologue: ByteArray,
    // Tests supply the official vectors' fixed ephemeral key; production always generates a fresh one.
    private val fixedEphemeral: DhKeyPair? = null,
    protocolName: String = "Noise_NN_${dh.name}_AESGCM_SHA256",
) {
    private enum class Step { WRITE_1, READ_1, WRITE_2, READ_2, DONE }

    private val symmetric = SymmetricState(protocolName)
    private var step = if (initiator) Step.WRITE_1 else Step.READ_1
    private var ephemeral: DhKeyPair? = null
    private var remoteEphemeral: ByteArray? = null

    init { symmetric.mixHash(prologue) }

    /** The handshake hash so far; after the last message it is the value both sides sign. */
    val handshakeHash: ByteArray get() = symmetric.h.copyOf()

    val complete: Boolean get() = step == Step.DONE

    /** Initiator, message 1: `e` then the payload (unencrypted: no key exists yet, but hashed into the transcript). */
    fun writeMessage1(payload: ByteArray): ByteArray {
        expect(Step.WRITE_1)
        checkPayload(payload)
        val e = fixedEphemeral ?: dh.generateKeyPair()
        ephemeral = e
        symmetric.mixHash(e.public)
        val body = symmetric.encryptAndHash(payload)
        step = Step.READ_2
        return e.public + body
    }

    /** Responder, message 1. */
    fun readMessage1(message: ByteArray): ByteArray {
        expect(Step.READ_1)
        checkMessage(message)
        val re = message.copyOfRange(0, dh.publicLen)
        remoteEphemeral = re
        symmetric.mixHash(re)
        val payload = symmetric.decryptAndHash(message.copyOfRange(dh.publicLen, message.size))
        step = Step.WRITE_2
        return payload
    }

    /** Responder, message 2: `e, ee` then the payload, encrypted. */
    fun writeMessage2(payload: ByteArray): ByteArray {
        expect(Step.WRITE_2)
        checkPayload(payload)
        val e = fixedEphemeral ?: dh.generateKeyPair()
        ephemeral = e
        symmetric.mixHash(e.public)
        val remote = checkNotNull(remoteEphemeral) { "Remote ephemeral key missing at WRITE_2" }
        symmetric.mixKey(dh.agree(e, remote))
        val body = symmetric.encryptAndHash(payload)
        step = Step.DONE
        return e.public + body
    }

    /** Initiator, message 2. */
    fun readMessage2(message: ByteArray): ByteArray {
        expect(Step.READ_2)
        checkMessage(message)
        val re = message.copyOfRange(0, dh.publicLen)
        remoteEphemeral = re
        symmetric.mixHash(re)
        val local = checkNotNull(ephemeral) { "Local ephemeral key missing at READ_2" }
        symmetric.mixKey(dh.agree(local, re))
        val payload = symmetric.decryptAndHash(message.copyOfRange(dh.publicLen, message.size))
        step = Step.DONE
        return payload
    }

    /**
     * Responder, message 2, when its payload must sign the transcript: [payload] receives the handshake hash after `e, ee`
     * (it covers both ephemeral keys and message 1) and returns the payload to encrypt.
     */
    fun writeMessage2Signed(payload: (ByteArray) -> ByteArray): ByteArray {
        expect(Step.WRITE_2)
        val e = fixedEphemeral ?: dh.generateKeyPair()
        ephemeral = e
        symmetric.mixHash(e.public)
        val remote = checkNotNull(remoteEphemeral) { "Remote ephemeral key missing at WRITE_2" }
        symmetric.mixKey(dh.agree(e, remote))
        val body = payload(symmetric.h.copyOf())
        checkPayload(body)
        val encrypted = symmetric.encryptAndHash(body)
        step = Step.DONE
        return e.public + encrypted
    }

    /** Initiator, message 2, returning the hash the responder signed (after `e, ee`) and the payload. */
    fun readMessage2Capturing(message: ByteArray): Pair<ByteArray, ByteArray> {
        expect(Step.READ_2)
        checkMessage(message)
        val re = message.copyOfRange(0, dh.publicLen)
        remoteEphemeral = re
        symmetric.mixHash(re)
        val local = checkNotNull(ephemeral) { "Local ephemeral key missing at READ_2" }
        symmetric.mixKey(dh.agree(local, re))
        val signed = symmetric.h.copyOf()
        val payload = symmetric.decryptAndHash(message.copyOfRange(dh.publicLen, message.size))
        step = Step.DONE
        return signed to payload
    }

    /** The transport keys: (send, receive) for this side. Callable once, after message 2. */
    fun split(): Pair<CipherState, CipherState> {
        expect(Step.DONE)
        val (toResponder, toInitiator) = symmetric.split()
        ephemeral = null
        splitDone = true
        return if (initiator) toResponder to toInitiator else toInitiator to toResponder
    }

    private var splitDone = false

    private fun expect(wanted: Step) {
        if (splitDone) throw NoiseException("handshake already finished")
        if (step != wanted) throw NoiseException("handshake message out of turn: expected $step")
    }

    private fun checkPayload(payload: ByteArray) {
        if (payload.size > MAX_PAYLOAD) throw NoiseException("payload too large")
    }

    private fun checkMessage(message: ByteArray) {
        if (message.size > MAX_MESSAGE) throw NoiseException("handshake message too large")
        if (message.size < dh.publicLen) throw NoiseException("handshake message too short")
    }

    companion object {
        /** Goldenage's own bound, far below Noise's 65535 (INV-218). */
        const val MAX_MESSAGE = 4096
        const val MAX_PAYLOAD = MAX_MESSAGE - 256
    }
}
