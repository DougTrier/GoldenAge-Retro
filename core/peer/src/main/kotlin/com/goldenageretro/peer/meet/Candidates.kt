/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.meet

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/**
 * The addresses an approved friend may try to reach this device at (IMPLEMENTATION-BASELINE-66; INV-227, INV-256).
 * Sent only after approval, inside the call's session. At most [MAX]; exact encoding. An address that could turn the
 * device into a traffic cannon or reach its own services is never tried: the unspecified address, multicast, broadcast,
 * this device itself (unless a test allows loopback) and port 0 (the lesson of RFC 7675's consent: never send to an
 * address merely because a peer named it).
 */
object Candidates {
    const val MAX = 8

    fun encode(addresses: List<InetSocketAddress>): ByteArray {
        require(addresses.size <= MAX) { "at most $MAX candidates" }
        val out = ByteBuffer.allocate(1 + addresses.size * (1 + 16 + 2))
        out.put(addresses.size.toByte())
        for (a in addresses) {
            val raw = a.address.address
            out.put(if (raw.size == 4) 4 else 6).put(raw).putShort(a.port.toShort())
        }
        return out.array().copyOf(out.position())
    }

    /** The usable addresses in [data], or null when the encoding itself is wrong in any way. */
    fun decode(data: ByteArray, allowLoopback: Boolean = false): List<InetSocketAddress>? {
        val b = ByteBuffer.wrap(data)
        if (!b.hasRemaining()) return null
        val count = b.get().toInt() and 0xff
        if (count > MAX) return null
        val out = ArrayList<InetSocketAddress>()
        repeat(count) {
            if (!b.hasRemaining()) return null
            val len = when (b.get().toInt()) { 4 -> 4; 6 -> 16; else -> return null }
            if (b.remaining() < len + 2) return null
            val raw = ByteArray(len).also { b.get(it) }
            val port = b.short.toInt() and 0xffff
            val address = InetAddress.getByAddress(raw)
            if (usable(address, port, allowLoopback)) out += InetSocketAddress(address, port)
        }
        return if (b.hasRemaining()) null else out
    }

    fun usable(address: InetAddress, port: Int, allowLoopback: Boolean = false): Boolean {
        if (port == 0) return false
        if (address.isAnyLocalAddress || address.isMulticastAddress) return false
        if (address.isLoopbackAddress && !allowLoopback) return false
        if (address is Inet4Address) {
            val b = address.address
            // Any x.x.x.255: the common /24 LAN broadcast, and 255.255.255.255 with it.
            if (b[3] == 255.toByte()) return false
        }
        if (address is Inet6Address && address.isLinkLocalAddress) return false // needs a scope we cannot carry
        return true
    }
}
