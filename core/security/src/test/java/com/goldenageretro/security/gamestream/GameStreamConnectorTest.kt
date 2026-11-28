/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.gamestream

import com.goldenageretro.security.http.HttpsTarget
import java.io.IOException
import java.net.InetAddress
import javax.net.ssl.KeyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-549 (baseline 645): each refusal comes before any connection is attempted, so no byte can leave. */
class GameStreamConnectorTest {
    private fun address(vararg octets: Int) = InetAddress.getByAddress(ByteArray(octets.size) { octets[it].toByte() })
    private fun target(port: Int) = checkNotNull(HttpsTarget.parse("https://192.168.1.20:$port/serverinfo"))

    private fun refused(connector: GameStreamConnector, address: InetAddress, port: Int): String =
        try {
            connector.open(address, target(port), 1, 1).close()
            "opened"
        } catch (failure: IOException) {
            failure.message.orEmpty()
        }

    @Test fun onlyPrivateAddressesAreReached() {
        val connector = GameStreamConnector()
        for (outside in listOf(address(8, 8, 8, 8), address(127, 0, 0, 1), address(169, 254, 169, 254), address(100, 64, 0, 1))) {
            assertEquals(outside.hostAddress, "not a private address", refused(connector, outside, GameStreamConnector.HTTP_PORT))
        }
    }

    @Test fun onlyTheTwoGameStreamPortsAreReached() {
        val connector = GameStreamConnector()
        for (port in listOf(80, 443, 47990, 47988, 8080)) {
            assertEquals("port $port", "not a GameStream port", refused(connector, address(192, 168, 1, 20), port))
        }
    }

    @Test fun httpsNeedsAPinnedCertificateAndThisDevicesKeys() {
        assertEquals("not paired", refused(GameStreamConnector(), address(10, 0, 0, 5), GameStreamConnector.HTTPS_PORT))
        assertEquals("not paired", refused(GameStreamConnector(pinned = ByteArray(10)), address(10, 0, 0, 5),
            GameStreamConnector.HTTPS_PORT))
        assertEquals("not paired", refused(GameStreamConnector(clientKeys = emptyArray<KeyManager>()), address(10, 0, 0, 5),
            GameStreamConnector.HTTPS_PORT))
    }

    @Test fun theTwoPortsAreTheProtocolsOwn() {
        assertTrue(GameStreamConnector.HTTP_PORT == 47989 && GameStreamConnector.HTTPS_PORT == 47984)
    }
}
