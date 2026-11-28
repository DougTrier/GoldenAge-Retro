/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import com.goldenageretro.persistence.ProviderNetworkScope
import java.net.InetAddress
import java.net.UnknownHostException

/** The kind of network one address belongs to, for deciding whether a provider request may go there. */
enum class AddressKind {
    /** Globally routed unicast: the only kind a public provider may use. */
    Public,

    /** The RFC 1918 private IPv4 networks. */
    Private,

    /** IPv6 unique local addresses, fc00::/7. */
    UniqueLocal,

    /** This device itself. */
    Loopback,

    /** 0.0.0.0/8 or ::, which some stacks quietly treat as this device. */
    Unspecified,

    /** 169.254/16 and fe80::/10: the local link, where metadata and router services answer. */
    LinkLocal,

    /** 100.64/10, carrier-grade NAT's shared space: neither the public internet nor the user's own network. */
    SharedAddress,

    /** Multicast and broadcast. */
    Multicast,

    /** A cloud instance-metadata service: never a provider, whatever the scope. */
    Metadata,

    /** Documentation, benchmarking, deprecated or otherwise special-purpose space. */
    Reserved,
}

/** Whether a request may go to a host, decided on every address it resolves to. */
sealed interface DestinationResult {
    /** Every address is permitted. Connect only to these, never to a second lookup's answer. */
    class Allowed(val addresses: List<InetAddress>) : DestinationResult {
        override fun toString(): String = "Allowed(${addresses.size})"
    }

    /** At least one address is not permitted; [kind] is the first such. */
    data class Refused(val kind: AddressKind) : DestinationResult

    /** The name did not resolve, or resolved to an implausible number of addresses. */
    data object Unresolved : DestinationResult
}

/** Resolves a host name to its addresses: the platform resolver in production, a fixed table in tests. */
fun interface HostResolver {
    /** Every address [host] resolves to; throws [UnknownHostException] when there is none. */
    fun resolve(host: String): List<InetAddress>

    /** The platform resolver. */
    companion object {
        /** Android's own resolver, which answers an address literal without a lookup. */
        val Platform: HostResolver = HostResolver { InetAddress.getAllByName(it).toList() }
    }
}

/**
 * Request-time destination policy for provider traffic (INV-112, SCRAPERS.md custom provider contract; IMPLEMENTATION-
 * BASELINE-08 left it to this point). A public provider may reach only globally routed unicast addresses; an explicitly
 * configured private-LAN provider only RFC 1918 or unique-local addresses. Loopback, unspecified, link-local, shared,
 * multicast, reserved and cloud-metadata addresses are refused for both. Every resolved address must pass, IPv4 inside
 * IPv6 (mapped, compatible, NAT64 and 6to4 forms) is judged by the IPv4 address it carries, and the caller connects to
 * the very addresses judged here, so a second, different DNS answer cannot redirect the request (DNS rebinding).
 */
object ProviderDestination {
    /** More addresses than this for one name is treated as no usable answer. */
    const val MAX_ADDRESSES = 64

    private val metadataV4 = setOf(
        0xa9fea9feL, // 169.254.169.254: AWS, Google Cloud, Azure, Oracle and others
        0xa9feaa02L, // 169.254.170.2: AWS container credentials
        0xa83f8110L, // 168.63.129.16: Azure platform services
        0x646464c8L, // 100.100.100.200: Alibaba Cloud
    )
    private val metadataV6 = byteArrayOf(0xfd.toByte(), 0, 0x0e, 0xc2.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x02, 0x54)
    private val reservedV4 = listOf(
        0xc0000000L to 24, 0xc0000200L to 24, 0xc0586300L to 24, 0xc6120000L to 15,
        0xc6336400L to 24, 0xcb007100L to 24, 0xf0000000L to 4,
    )
    private const val NAT64_PREFIX = 0x0064ff9b00000000L
    private const val IPV4_BYTES = 4
    private const val IPV6_BYTES = 16

    /** Whether [scope] may send a request to an address of [kind]. */
    fun permits(scope: ProviderNetworkScope, kind: AddressKind): Boolean = when (scope) {
        ProviderNetworkScope.PublicInternet -> kind == AddressKind.Public
        ProviderNetworkScope.ExplicitPrivateLan -> kind == AddressKind.Private || kind == AddressKind.UniqueLocal
    }

    /** Resolves [host] once through [resolver] and allows it only when every address is permitted for [scope]. */
    fun authorize(host: String, scope: ProviderNetworkScope, resolver: HostResolver): DestinationResult {
        val addresses = try { resolver.resolve(host) } catch (_: UnknownHostException) { return DestinationResult.Unresolved }
        if (addresses.isEmpty() || addresses.size > MAX_ADDRESSES) return DestinationResult.Unresolved
        for (address in addresses) {
            val kind = classify(address.address)
            if (!permits(scope, kind)) return DestinationResult.Refused(kind)
        }
        return DestinationResult.Allowed(addresses.toList())
    }

    /** The kind of a raw 4- or 16-byte address; any other length is [AddressKind.Reserved]. */
    fun classify(address: ByteArray): AddressKind = when (address.size) {
        IPV4_BYTES -> ipv4(word(address, 0))
        IPV6_BYTES -> ipv6(address)
        else -> AddressKind.Reserved
    }

    private fun ipv4(value: Long): AddressKind = when {
        value in metadataV4 -> AddressKind.Metadata
        within(value, 0x00000000L, 8) -> AddressKind.Unspecified
        within(value, 0x7f000000L, 8) -> AddressKind.Loopback
        within(value, 0x0a000000L, 8) || within(value, 0xac100000L, 12) || within(value, 0xc0a80000L, 16) ->
            AddressKind.Private
        within(value, 0x64400000L, 10) -> AddressKind.SharedAddress
        within(value, 0xa9fe0000L, 16) -> AddressKind.LinkLocal
        within(value, 0xe0000000L, 4) -> AddressKind.Multicast
        reservedV4.any { (network, bits) -> within(value, network, bits) } -> AddressKind.Reserved
        else -> AddressKind.Public
    }

    private fun ipv6(b: ByteArray): AddressKind {
        val high = (word(b, 0) shl 32) or word(b, 4)
        val low = (word(b, 8) shl 32) or word(b, 12)
        return when {
            high == 0L && low == 0L -> AddressKind.Unspecified
            high == 0L && low == 1L -> AddressKind.Loopback
            b.contentEquals(metadataV6) -> AddressKind.Metadata
            else -> embeddedIpv4(b, high, low)?.let(::ipv4) ?: ipv6Unicast(b)
        }
    }

    /** The IPv4 address an IPv4-mapped, IPv4-compatible, NAT64 well-known-prefix or 6to4 address carries. */
    private fun embeddedIpv4(b: ByteArray, high: Long, low: Long): Long? = when {
        high == 0L && (low ushr 32) == 0xffffL -> word(b, 12)
        high == 0L && (low ushr 32) == 0L -> word(b, 12)
        high == NAT64_PREFIX && (low ushr 32) == 0L -> word(b, 12)
        (word(b, 0) ushr 16) == 0x2002L -> ((word(b, 0) and 0xffffL) shl 16) or (word(b, 4) ushr 16)
        else -> null
    }

    private fun ipv6Unicast(b: ByteArray): AddressKind {
        val first = word(b, 0)
        val top = first ushr 16
        return when {
            (top and 0xff00L) == 0xff00L -> AddressKind.Multicast
            (top and 0xffc0L) == 0xfe80L -> AddressKind.LinkLocal
            (top and 0xfe00L) == 0xfc00L -> AddressKind.UniqueLocal
            // Outside 2000::/3 is unassigned or special (site-local, discard, local-use NAT64 among them).
            (top and 0xe000L) != 0x2000L -> AddressKind.Reserved
            first == 0x20010db8L || within(first, 0x20010000L, 23) || within(first, 0x3fff0000L, 20) ->
                AddressKind.Reserved
            else -> AddressKind.Public
        }
    }

    private fun within(value: Long, network: Long, bits: Int): Boolean = (value ushr (32 - bits)) == (network ushr (32 - bits))

    private fun word(b: ByteArray, offset: Int): Long = ((b[offset].toLong() and 0xff) shl 24) or
        ((b[offset + 1].toLong() and 0xff) shl 16) or ((b[offset + 2].toLong() and 0xff) shl 8) or (b[offset + 3].toLong() and 0xff)
}
