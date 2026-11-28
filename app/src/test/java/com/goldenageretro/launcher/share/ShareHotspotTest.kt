/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

/**
 * INV-677, INV-678 (baseline 1070): the page listens on a hotspot or tethering this device offers, never on mobile
 * data, and the Wi-Fi join code follows the syntax Android's and iOS's cameras read.
 */
class ShareHotspotTest {
    private fun v4(text: String) = InetAddress.getByName(text) as Inet4Address

    /** Mobile data can carry a private address (carrier NAT): it is never chosen, whatever it holds. */
    @Test fun mobileDataAndVpnAreNeverServedOn() {
        for (name in listOf("rmnet_data0", "rmnet0", "ccmni0", "pdp0", "v4-rmnet_data0", "clat4", "tun0", "ppp0",
            "dummy0", "ipsec0", "seth_lte0", "lo")) {
            assertNull(name, LocalInterfaces.pick(listOf(name to listOf(v4("10.12.0.5")))))
        }
        assertNull("an unknown kind of interface", LocalInterfaces.pick(listOf("xyz0" to listOf(v4("192.168.4.1")))))
    }

    /**
     * Found by NearbyHotspot1070Test (baseline 1070): on the Android emulator mobile data is `eth0`, 10.0.2.15, a name
     * and address that look like Ethernet. Whatever Android reports as cellular or VPN is never chosen.
     */
    @Test fun anInterfaceAndroidCallsMobileIsNeverChosenWhateverItsName() {
        val emulator = listOf("eth0" to listOf(v4("10.0.2.15")))
        assertEquals("by name alone it would be", v4("10.0.2.15"), LocalInterfaces.pick(emulator))
        assertNull(LocalInterfaces.pick(emulator, never = setOf("eth0")))
        assertNull(LocalInterfaces.appeared(emptySet(), emulator, never = setOf("eth0")))
        assertEquals(v4("192.168.49.1"), LocalInterfaces.pick(emulator + ("swlan0" to listOf(v4("192.168.49.1"))), setOf("eth0")))
    }

    @Test fun aHotspotOrTetheringAddressIsChosenAndOnlyAPrivateOne() {
        for (name in listOf("ap0", "swlan0", "softap0", "wlan1", "wlan0", "eth0", "rndis0", "usb0")) {
            assertEquals(name, v4("192.168.43.1"), LocalInterfaces.pick(listOf(name to listOf(v4("192.168.43.1")))))
        }
        assertNull("a public address", LocalInterfaces.pick(listOf("ap0" to listOf(v4("8.8.8.8")))))
        assertNull("link-local", LocalInterfaces.pick(listOf("ap0" to listOf(v4("169.254.3.4")))))
        assertEquals("mobile data first in the list still loses", v4("192.168.49.1"), LocalInterfaces.pick(listOf(
            "rmnet_data0" to listOf(v4("10.0.0.7")), "swlan0" to listOf(v4("192.168.49.1")))))
    }

    /** The hotspot just made is the address that appeared, not the Wi-Fi the device was already on. */
    @Test fun theNewHotspotIsTheAddressThatAppeared() {
        val home = v4("192.168.1.20")
        val made = v4("192.168.49.1")
        val now = listOf("wlan0" to listOf(home), "swlan0" to listOf(made))
        assertEquals(made, LocalInterfaces.appeared(setOf(home), now))
        assertNull(LocalInterfaces.appeared(setOf(home, made), now))
    }

    /** ZXing's WIFI: syntax: `\ ; , " :` escaped by a backslash, so any name or password joins as itself. */
    @Test fun theJoinCodeEscapesEverySpecialCharacter() {
        assertEquals("WIFI:T:WPA;S:AndroidShare_1234;P:abcd1234;;", WifiQr.join("AndroidShare_1234", "abcd1234"))
        val bs = "\\"
        assertEquals("WIFI:T:WPA;S:${bs}\"foo${bs};bar${bs}${bs}baz${bs}\";P:a${bs},b${bs}:c;;",
            WifiQr.join("\"foo;bar${bs}baz\"", "a,b:c"))
        assertEquals("ü Wi-Fi", WifiQr.escape("ü Wi-Fi"))
    }
}
