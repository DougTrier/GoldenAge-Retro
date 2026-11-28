/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.meet

import java.net.URI
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * Optional relay-file capability for one already approved authenticated session. This class neither authenticates
 * packets nor connects to an endpoint: its owner must open the Session packet first and must supply an explicitly
 * permitted local endpoint. Default absence of a policy never enables files. Single owner thread; poll [pollOffer]
 * and feed opened capability packets to [receive]. No live authorization survives [end].
 */
class RelayFileCapability(
    endpoint: Endpoint?,
    private val clock: () -> Long,
    private val localLimits: Limits = Limits(),
    nonce: ByteArray = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes),
) {
    /** Local policy identity, not permission discovered from a peer or from a successful WebSocket connection. */
    class Endpoint private constructor(val uri: URI) {
        private val identity = MessageDigest.getInstance("SHA-256").digest(uri.toASCIIString().toByteArray(Charsets.UTF_8))
        val hash: ByteArray get() = identity.copyOf()

        companion object {
            /**
             * Validates locally authorized configuration without DNS or I/O. WS is available only to an explicit test
             * caller and a literal loopback address; aliases need not be resolved to decide policy. WebSocket.connect
             * still performs its own transport checks. Queries remain exact parts of the local endpoint identity.
             */
            fun fromLocalPolicy(uri: URI, allowLoopbackTest: Boolean = false): Endpoint? {
                if (uri.isOpaque || uri.rawUserInfo != null || uri.rawFragment != null) return null
                val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
                val host = uri.host?.removeSurrounding("[", "]")?.lowercase(Locale.ROOT) ?: return null
                if (host.isEmpty() || uri.port !in -1..65535 || uri.port == 0) return null
                if (scheme != "wss" && !(scheme == "ws" && allowLoopbackTest && literalLoopback(host))) return null
                val port = uri.port.takeUnless { it == -1 || it == if (scheme == "wss") 443 else 80 }
                val authority = (if (':' in host) "[$host]" else host) + (port?.let { ":$it" } ?: "")
                val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
                if (!path.startsWith('/')) return null
                val query = uri.rawQuery?.let { "?$it" } ?: ""
                val canonical = URI("$scheme://$authority$path$query").normalize()
                return Endpoint(canonical)
            }

            private fun literalLoopback(host: String): Boolean {
                if (host == "::1" || host == "0:0:0:0:0:0:0:1") return true
                val parts = host.split('.')
                return parts.size == 4 && parts[0] == "127" && parts.all {
                    it.isNotEmpty() && it.all { c -> c in '0'..'9' } &&
                        (it == "0" || !it.startsWith('0')) && it.toIntOrNull()?.let { n -> n in 0..255 } == true
                }
            }
        }
    }

    data class Limits(val maxFileBytes: Long = MAX_FILE_BYTES, val packetsPerSecond: Int = MAX_PACKETS_PER_SECOND) {
        init {
            require(maxFileBytes in 1L..MAX_FILE_BYTES)
            require(packetsPerSecond in 1..MAX_PACKETS_PER_SECOND)
        }
    }

    /** Decoded values own their arrays; accessors cannot change the packet retained by a negotiation. */
    class Message internal constructor(
        val phase: Int,
        endpoint: ByteArray,
        val limits: Limits,
        nonce: ByteArray,
        echo: ByteArray?,
    ) {
        private val endpointBytes = endpoint.copyOf()
        private val nonceBytes = nonce.copyOf()
        private val echoBytes = echo?.copyOf()
        val endpointHash: ByteArray get() = endpointBytes.copyOf()
        val nonce: ByteArray get() = nonceBytes.copyOf()
        val echo: ByteArray? get() = echoBytes?.copyOf()
    }

    enum class State { DISABLED, NEGOTIATING, READY, ENDED }
    enum class Failure { NOT_CONFIGURED, MALFORMED, ENDPOINT_MISMATCH, CONFLICTING, TIMED_OUT }

    private val localEndpoint = endpoint?.hash
    private val ownNonce = nonce.copyOf().also { require(it.size == NONCE_BYTES) }
    private var lastNow = clock()
    private val startedAt = lastNow
    private var lastOfferAt = lastNow
    private var offerCount = 0
    private var peerOffer: Message? = null
    private var peerAccept: Message? = null
    private var agreed: Limits? = null
    var state: State = if (endpoint == null) State.DISABLED else State.NEGOTIATING
        private set
    var failure: Failure? = if (endpoint == null) Failure.NOT_CONFIGURED else null
        private set
    val offersSent: Int get() = offerCount
    val ready: Boolean get() { expire(); return state == State.READY }
    val negotiated: Limits? get() { expire(); return agreed }

    /** No catch-up bursts: each actual retry is at least one second after the preceding actual send. */
    fun pollOffer(): ByteArray? {
        val now = expire()
        if (state != State.NEGOTIATING || offerCount >= MAX_OFFERS) return null
        if (offerCount != 0 && elapsed(now, lastOfferAt) < RETRY_MS) return null
        lastOfferAt = now
        offerCount++
        return offer(checkNotNull(localEndpoint), localLimits, ownNonce)
    }

    /** Returns at most one idempotent ACCEPT. Receiving an ACCEPT alone never enables a route. */
    fun receive(packet: ByteArray): List<ByteArray> {
        expire()
        if (state == State.DISABLED || state == State.ENDED) return emptyList()
        val message = decode(packet) ?: return disable(Failure.MALFORMED)
        if (!message.endpointHash.contentEquals(checkNotNull(localEndpoint))) return disable(Failure.ENDPOINT_MISMATCH)
        if (message.phase == OFFER) {
            val before = peerOffer
            if (before != null && !same(before, message)) return disable(Failure.CONFLICTING)
            peerOffer = message
            if (!evaluate()) return emptyList()
            return listOf(accept(checkNotNull(localEndpoint), minimum(localLimits, message.limits), ownNonce, message.nonce))
        }
        if (!checkNotNull(message.echo).contentEquals(ownNonce)) return disable(Failure.CONFLICTING)
        val before = peerAccept
        if (before != null && !same(before, message)) return disable(Failure.CONFLICTING)
        peerAccept = message
        evaluate()
        return emptyList()
    }

    /** Packet arrays already handed to the caller belong to that caller; only this session's retained state is wiped. */
    fun end() {
        state = State.ENDED
        ownNonce.fill(0)
        localEndpoint?.fill(0)
        peerOffer = null
        peerAccept = null
        agreed = null
        offerCount = 0
        failure = null
    }

    private fun evaluate(): Boolean {
        val offer = peerOffer ?: return true
        val answer = peerAccept ?: return true
        val limits = minimum(localLimits, offer.limits)
        if (!answer.nonce.contentEquals(offer.nonce) || answer.limits != limits) {
            disable(Failure.CONFLICTING)
            return false
        }
        agreed = limits
        state = State.READY
        return true
    }

    private fun disable(why: Failure): List<ByteArray> {
        state = State.DISABLED
        failure = why
        agreed = null
        peerOffer = null
        peerAccept = null
        return emptyList()
    }

    private fun expire(): Long {
        lastNow = maxOf(lastNow, clock())
        if (state == State.NEGOTIATING && elapsed(lastNow, startedAt) >= NEGOTIATION_MS) disable(Failure.TIMED_OUT)
        return lastNow
    }

    companion object {
        const val KIND = 3
        const val VERSION = 1
        const val OFFER = 1
        const val ACCEPT = 2
        const val HASH_BYTES = 32
        const val NONCE_BYTES = 16
        const val OFFER_BYTES = 61
        const val ACCEPT_BYTES = 77
        const val MAX_FILE_BYTES = 65_536L
        const val MAX_PACKETS_PER_SECOND = 1
        const val MAX_OFFERS = 8
        const val RETRY_MS = 1_000L
        const val NEGOTIATION_MS = 10_000L

        fun offer(endpointHash: ByteArray, limits: Limits, nonce: ByteArray): ByteArray = encode(OFFER, endpointHash, limits, nonce, null)
        fun accept(endpointHash: ByteArray, limits: Limits, nonce: ByteArray, echo: ByteArray): ByteArray =
            encode(ACCEPT, endpointHash, limits, nonce, echo)

        private fun encode(phase: Int, endpointHash: ByteArray, limits: Limits, nonce: ByteArray, echo: ByteArray?): ByteArray {
            require(endpointHash.size == HASH_BYTES && nonce.size == NONCE_BYTES)
            require(echo == null || echo.size == NONCE_BYTES)
            return ByteBuffer.allocate(if (phase == OFFER) OFFER_BYTES else ACCEPT_BYTES)
                .put(KIND.toByte()).put(VERSION.toByte()).put(phase.toByte()).put(endpointHash)
                .putLong(limits.maxFileBytes).putShort(limits.packetsPerSecond.toShort()).put(nonce)
                .apply { if (echo != null) put(echo) }.array()
        }

        /** Positive u64 values beyond the controlled cap (including the high-bit range) are refused, never truncated. */
        fun decode(packet: ByteArray): Message? {
            if (packet.size != OFFER_BYTES && packet.size != ACCEPT_BYTES) return null
            val b = ByteBuffer.wrap(packet)
            if (b.get().toInt() != KIND || b.get().toInt() != VERSION) return null
            val phase = b.get().toInt()
            if (phase != OFFER && phase != ACCEPT) return null
            if (packet.size != if (phase == OFFER) OFFER_BYTES else ACCEPT_BYTES) return null
            val endpoint = ByteArray(HASH_BYTES).also { b.get(it) }
            val size = b.long
            val rate = b.short.toInt() and 0xffff
            if (size !in 1L..MAX_FILE_BYTES || rate !in 1..MAX_PACKETS_PER_SECOND) return null
            val nonce = ByteArray(NONCE_BYTES).also { b.get(it) }
            val echo = if (phase == ACCEPT) ByteArray(NONCE_BYTES).also { b.get(it) } else null
            return Message(phase, endpoint, Limits(size, rate), nonce, echo)
        }

        private fun minimum(a: Limits, b: Limits) = Limits(minOf(a.maxFileBytes, b.maxFileBytes), minOf(a.packetsPerSecond, b.packetsPerSecond))
        private fun same(a: Message, b: Message): Boolean {
            val left = a.echo
            val right = b.echo
            return a.phase == b.phase && a.limits == b.limits && a.endpointHash.contentEquals(b.endpointHash) &&
                a.nonce.contentEquals(b.nonce) &&
                ((left == null && right == null) || (left != null && right != null && left.contentEquals(right)))
        }
        private fun elapsed(now: Long, then: Long): Long = (now - then).let { if (it < 0) Long.MAX_VALUE else it }
    }
}
