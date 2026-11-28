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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Request-time destination policy (baseline 492; INV-112, INV-49): every range on its own, the IPv4-inside-IPv6 forms
 * that let n8n-mcp (CVE-2026-42449) and Cloudreve past IPv4-only checks, and the all-addresses rule that stops a mixed
 * DNS answer. Address bytes only: no lookup leaves the machine.
 */
class ProviderDestinationTest {
    private fun v4(text: String): ByteArray = text.split('.').map { it.toInt().toByte() }.toByteArray()

    private fun v6(vararg groups: Int): ByteArray {
        require(groups.size == 8)
        return ByteArray(16) { i -> (groups[i / 2] shr (if (i % 2 == 0) 8 else 0)).toByte() }
    }

    private fun kind(text: String) = ProviderDestination.classify(v4(text))

    @Test fun publicIpv4IsPublic() {
        for (address in listOf("8.8.8.8", "1.1.1.1", "93.184.216.34", "11.0.0.1", "172.32.0.1", "100.128.0.1", "223.255.255.254")) {
            assertEquals(address, AddressKind.Public, kind(address))
        }
    }

    @Test fun eachSpecialIpv4RangeIsItsOwnKind() {
        val expected = mapOf(
            "0.0.0.0" to AddressKind.Unspecified, "0.255.255.255" to AddressKind.Unspecified,
            "127.0.0.1" to AddressKind.Loopback, "127.255.255.254" to AddressKind.Loopback,
            "10.0.0.1" to AddressKind.Private, "10.255.255.255" to AddressKind.Private,
            "172.16.0.1" to AddressKind.Private, "172.31.255.255" to AddressKind.Private,
            "192.168.0.1" to AddressKind.Private, "192.168.255.255" to AddressKind.Private,
            "100.64.0.1" to AddressKind.SharedAddress, "100.127.255.255" to AddressKind.SharedAddress,
            "169.254.0.1" to AddressKind.LinkLocal, "169.254.255.255" to AddressKind.LinkLocal,
            "224.0.0.1" to AddressKind.Multicast, "239.255.255.250" to AddressKind.Multicast,
            "240.0.0.1" to AddressKind.Reserved, "255.255.255.255" to AddressKind.Reserved,
            "192.0.0.8" to AddressKind.Reserved, "192.0.2.1" to AddressKind.Reserved, "198.18.0.1" to AddressKind.Reserved,
            "198.19.255.255" to AddressKind.Reserved, "198.51.100.1" to AddressKind.Reserved, "203.0.113.1" to AddressKind.Reserved,
        )
        for ((address, want) in expected) assertEquals(address, want, kind(address))
    }

    @Test fun cloudMetadataAddressesAreMetadata() {
        for (address in listOf("169.254.169.254", "169.254.170.2", "168.63.129.16", "100.100.100.200")) {
            assertEquals(address, AddressKind.Metadata, kind(address))
        }
        assertEquals(AddressKind.Metadata, ProviderDestination.classify(v6(0xfd00, 0x0ec2, 0, 0, 0, 0, 0, 0x0254)))
    }

    @Test fun eachSpecialIpv6RangeIsItsOwnKind() {
        val expected = listOf(
            v6(0, 0, 0, 0, 0, 0, 0, 0) to AddressKind.Unspecified,
            v6(0, 0, 0, 0, 0, 0, 0, 1) to AddressKind.Loopback,
            v6(0xfe80, 0, 0, 0, 0, 0, 0, 1) to AddressKind.LinkLocal,
            v6(0xfebf, 0xffff, 0, 0, 0, 0, 0, 1) to AddressKind.LinkLocal,
            v6(0xfc00, 0, 0, 0, 0, 0, 0, 1) to AddressKind.UniqueLocal,
            v6(0xfd12, 0x3456, 0, 0, 0, 0, 0, 1) to AddressKind.UniqueLocal,
            v6(0xff02, 0, 0, 0, 0, 0, 0, 1) to AddressKind.Multicast,
            v6(0xfec0, 0, 0, 0, 0, 0, 0, 1) to AddressKind.Reserved,
            v6(0x2001, 0x0db8, 0, 0, 0, 0, 0, 1) to AddressKind.Reserved,
            v6(0x2001, 0, 0x4136, 0xe378, 0x8000, 0x63bf, 0x3fff, 0xfdd2) to AddressKind.Reserved,
            v6(0x3fff, 0, 0, 0, 0, 0, 0, 1) to AddressKind.Reserved,
            v6(0x0100, 0, 0, 0, 0, 0, 0, 1) to AddressKind.Reserved,
            v6(0x0064, 0xff9b, 0x0001, 0, 0, 0, 0, 1) to AddressKind.Reserved,
            v6(0x4000, 0, 0, 0, 0, 0, 0, 1) to AddressKind.Reserved,
            v6(0x2606, 0x4700, 0, 0, 0, 0, 0, 0x1111) to AddressKind.Public,
            v6(0x2a00, 0x1450, 0x4001, 0x0802, 0, 0, 0, 0x200e) to AddressKind.Public,
        )
        for ((bytes, want) in expected) assertEquals(InetAddress.getByAddress(bytes).hostAddress, want, ProviderDestination.classify(bytes))
    }

    @Test fun ipv4InsideIpv6IsJudgedByTheIpv4ItCarries() {
        val forms = listOf<(Int, Int) -> ByteArray>(
            { hi, lo -> v6(0, 0, 0, 0, 0, 0xffff, hi, lo) },   // ::ffff:a.b.c.d (mapped)
            { hi, lo -> v6(0, 0, 0, 0, 0, 0, hi, lo) },        // ::a.b.c.d (compatible)
            { hi, lo -> v6(0x0064, 0xff9b, 0, 0, 0, 0, hi, lo) }, // 64:ff9b::a.b.c.d (NAT64)
            { hi, lo -> v6(0x2002, hi, lo, 0, 0, 0, 0, 1) },   // 2002:a.b.c.d:: (6to4)
        )
        val cases = mapOf(
            (0x7f00 to 0x0001) to AddressKind.Loopback, (0xa9fe to 0xa9fe) to AddressKind.Metadata,
            (0x0a00 to 0x0001) to AddressKind.Private, (0xc0a8 to 0x0101) to AddressKind.Private,
            (0x6440 to 0x0001) to AddressKind.SharedAddress, (0xa9fe to 0x0101) to AddressKind.LinkLocal,
            (0x0808 to 0x0808) to AddressKind.Public,
        )
        for ((index, form) in forms.withIndex()) {
            for ((halves, want) in cases) assertEquals("form $index $halves", want, ProviderDestination.classify(form(halves.first, halves.second)))
        }
        // The platform turns a mapped literal into plain IPv4 before it reaches us; both spellings agree.
        assertEquals(AddressKind.Metadata, ProviderDestination.classify(InetAddress.getByName("::ffff:169.254.169.254").address))
    }

    @Test fun anAddressOfAnotherLengthIsReserved() {
        assertEquals(AddressKind.Reserved, ProviderDestination.classify(ByteArray(0)))
        assertEquals(AddressKind.Reserved, ProviderDestination.classify(ByteArray(5)))
    }

    @Test fun eachScopePermitsOnlyItsOwnKinds() {
        for (kind in AddressKind.entries) {
            assertEquals("public $kind", kind == AddressKind.Public, ProviderDestination.permits(ProviderNetworkScope.PublicInternet, kind))
            assertEquals("lan $kind", kind == AddressKind.Private || kind == AddressKind.UniqueLocal,
                ProviderDestination.permits(ProviderNetworkScope.ExplicitPrivateLan, kind))
        }
    }

    private fun resolver(vararg addresses: String): HostResolver =
        HostResolver { addresses.map { InetAddress.getByAddress(it, if (':' in it) parse6(it) else v4(it)) } }

    private fun parse6(text: String): ByteArray = InetAddress.getByName(text).address

    @Test fun everyResolvedAddressMustPass() {
        val mixed = ProviderDestination.authorize("mixed.example", ProviderNetworkScope.PublicInternet, resolver("8.8.8.8", "127.0.0.1"))
        assertEquals(DestinationResult.Refused(AddressKind.Loopback), mixed)
        val metadata = ProviderDestination.authorize("m.example", ProviderNetworkScope.PublicInternet, resolver("1.1.1.1", "169.254.169.254"))
        assertEquals(DestinationResult.Refused(AddressKind.Metadata), metadata)
        val clean = ProviderDestination.authorize("ok.example", ProviderNetworkScope.PublicInternet, resolver("8.8.8.8", "1.1.1.1"))
        assertTrue(clean is DestinationResult.Allowed)
        assertEquals(listOf("8.8.8.8", "1.1.1.1"), (clean as DestinationResult.Allowed).addresses.map { it.hostAddress })
    }

    @Test fun aPrivateLanProviderReachesOnlyTheLan() {
        val lan = ProviderNetworkScope.ExplicitPrivateLan
        assertTrue(ProviderDestination.authorize("nas", lan, resolver("192.168.1.20")) is DestinationResult.Allowed)
        assertTrue(ProviderDestination.authorize("nas6", lan, resolver("fd12:3456::20")) is DestinationResult.Allowed)
        assertEquals(DestinationResult.Refused(AddressKind.Public), ProviderDestination.authorize("x", lan, resolver("8.8.8.8")))
        assertEquals(DestinationResult.Refused(AddressKind.LinkLocal), ProviderDestination.authorize("x", lan, resolver("169.254.1.1")))
        assertEquals(DestinationResult.Refused(AddressKind.Loopback), ProviderDestination.authorize("x", lan, resolver("127.0.0.1")))
        assertEquals(DestinationResult.Refused(AddressKind.Metadata), ProviderDestination.authorize("x", lan, resolver("fd00:ec2::254")))
        assertEquals(DestinationResult.Refused(AddressKind.SharedAddress), ProviderDestination.authorize("x", lan, resolver("100.64.0.9")))
    }

    @Test fun noAnswerOrTooManyIsUnresolved() {
        val scope = ProviderNetworkScope.PublicInternet
        assertEquals(DestinationResult.Unresolved, ProviderDestination.authorize("none", scope) { throw UnknownHostException("none") })
        assertEquals(DestinationResult.Unresolved, ProviderDestination.authorize("empty", scope) { emptyList() })
        val many = (1..ProviderDestination.MAX_ADDRESSES + 1).map { "8.8.${it / 256}.${it % 256}" }.toTypedArray()
        assertEquals(DestinationResult.Unresolved, ProviderDestination.authorize("many", scope, resolver(*many)))
        val most = many.copyOf(ProviderDestination.MAX_ADDRESSES).requireNoNulls()
        assertTrue(ProviderDestination.authorize("max", scope, resolver(*most)) is DestinationResult.Allowed)
    }
}
