/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INV-549 (baseline 646): only a typed private address literal is ever contacted. Every refusal here comes before any
 * request: a name is never looked up, and a public, loopback or link-local address is never asked.
 */
class GameStreamAddressTest {
    @Test fun aNameOrMalformedAddressIsNeverLookedUp() {
        for (typed in listOf("", "my-pc", "pc.local", "192.168.1", "192.168.1.256", "192.168.01.2x", "http://192.168.1.20",
            "192.168.1.20:47989", "fe80::1%wlan0", "\u0661\u0669\u0662.168.1.20")) {
            assertEquals(typed, GameStreamCheck.NotAnAddress, GameStreamHosts.check(typed))
        }
    }

    @Test fun onlyAPrivateNetworkAddressIsAsked() {
        for (typed in listOf("8.8.8.8", "127.0.0.1", "169.254.1.2", "100.64.0.1", "0.0.0.0", "::1", "fe80::1", "2001:4860::8888")) {
            assertEquals(typed, GameStreamCheck.NotPrivate, GameStreamHosts.check(typed))
        }
    }
}
