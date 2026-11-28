/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.net

import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.CRC32

/**
 * A STUN client for one question: "what address does the internet see me at?" (RFC 8489 Binding). Only Binding success
 * responses are read, strictly: the header, our own transaction ID, 4-byte-aligned attributes that fit the message, and
 * XOR-MAPPED-ADDRESS; a FINGERPRINT, when present, must be right. Everything else is refused (INV-218; the pjnath STUN
 * overflows CVE-2022-23537, CVE-2022-31031). Checked against RFC 5769's test vectors.
 */
object Stun {
    const val MAGIC = 0x2112A442
    private const val BINDING_REQUEST = 0x0001
    private const val BINDING_SUCCESS = 0x0101
    private const val XOR_MAPPED_ADDRESS = 0x0020
    private const val FINGERPRINT = 0x8028
    private const val HEADER = 20
    const val MAX_MESSAGE = 548

    private val random = SecureRandom()

    fun newTransaction(): ByteArray = ByteArray(12).also(random::nextBytes)

    fun request(transaction: ByteArray): ByteArray {
        require(transaction.size == 12)
        return ByteBuffer.allocate(HEADER).putShort(BINDING_REQUEST.toShort()).putShort(0).putInt(MAGIC).put(transaction).array()
    }

    /** True when [packet] looks like STUN at all (so it is not taken for one of our session packets). */
    fun looksLikeStun(packet: ByteArray): Boolean =
        packet.size >= HEADER && (packet[0].toInt() and 0xC0) == 0 && ByteBuffer.wrap(packet, 4, 4).int == MAGIC

    /** The mapped address from a Binding success response to [transaction], or null for anything else. */
    fun mappedAddress(packet: ByteArray, transaction: ByteArray): InetSocketAddress? {
        if (packet.size < HEADER || packet.size > MAX_MESSAGE || !looksLikeStun(packet)) return null
        val b = ByteBuffer.wrap(packet)
        if (b.short.toInt() and 0xffff != BINDING_SUCCESS) return null
        val length = b.short.toInt() and 0xffff
        if (length % 4 != 0 || HEADER + length != packet.size) return null
        b.int // magic, checked above
        val id = ByteArray(12).also { b.get(it) }
        if (!id.contentEquals(transaction)) return null
        var mapped: InetSocketAddress? = null
        while (b.remaining() > 0) {
            if (b.remaining() < 4) return null
            val start = b.position()
            val type = b.short.toInt() and 0xffff
            val len = b.short.toInt() and 0xffff
            val padded = (len + 3) and 3.inv()
            if (padded > b.remaining()) return null
            val value = ByteArray(len).also { b.get(it) }
            b.position(b.position() + (padded - len))
            when (type) {
                XOR_MAPPED_ADDRESS -> if (mapped == null) mapped = xorAddress(value, transaction) ?: return null
                FINGERPRINT -> {
                    // Must be last and match CRC-32 of everything before it, XORed with 0x5354554E (RFC 8489 §14.7).
                    if (len != 4 || b.remaining() != 0) return null
                    val crc = CRC32().apply { update(fingerprintInput(packet, start)) }.value.toInt() xor 0x5354554E
                    if (ByteBuffer.wrap(value).int != crc) return null
                }
            }
        }
        return mapped
    }

    private fun fingerprintInput(packet: ByteArray, fingerprintStart: Int): ByteArray = packet.copyOf(fingerprintStart)

    private fun xorAddress(v: ByteArray, transaction: ByteArray): InetSocketAddress? {
        if (v.size < 4 || v[0] != 0.toByte()) return null
        val family = v[1].toInt()
        val port = (((v[2].toInt() and 0xff) shl 8) or (v[3].toInt() and 0xff)) xor (MAGIC ushr 16)
        val key = ByteBuffer.allocate(16).putInt(MAGIC).put(transaction).array()
        val address = when (family) {
            1 -> if (v.size != 8) return null else ByteArray(4) { (v[4 + it].toInt() xor key[it].toInt()).toByte() }
            2 -> if (v.size != 20) return null else ByteArray(16) { (v[4 + it].toInt() xor key[it].toInt()).toByte() }
            else -> return null
        }
        if (port == 0) return null
        return InetSocketAddress(InetAddress.getByAddress(address), port)
    }
}
