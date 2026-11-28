/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.gamestream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-838 (the Thor, 2026-11-05: Big Picture stayed open on Doug's PC after Back): which app a host is streaming, read
 * only from a busy host, and whether it said it quit. Replies as Sunshine's nvhttp.cpp writes them.
 */
class GameStreamLeftRunning1149Test {
    private fun reply(fields: String, status: Int = 200) = GameStreamXml.read("<root status_code=\"$status\">$fields</root>".toByteArray())!!

    @Test fun onlyABusyHostHasARunningApp() {
        assertEquals(1093255277, gameStreamRunningApp(reply("<currentgame>1093255277</currentgame><state>SUNSHINE_SERVER_BUSY</state>")))
        assertEquals("the last game played is not a running one", 0,
            gameStreamRunningApp(reply("<currentgame>1093255277</currentgame><state>SUNSHINE_SERVER_FREE</state>")))
        assertEquals(0, gameStreamRunningApp(reply("<currentgame>0</currentgame><state>SUNSHINE_SERVER_BUSY</state>")))
        assertEquals(0, gameStreamRunningApp(reply("<currentgame>-4</currentgame><state>SUNSHINE_SERVER_BUSY</state>")))
        assertEquals(0, gameStreamRunningApp(reply("<currentgame>x</currentgame><state>SUNSHINE_SERVER_BUSY</state>")))
        assertEquals(0, gameStreamRunningApp(reply("<state>SUNSHINE_SERVER_BUSY</state>")))
    }

    @Test fun aQuitCountsOnlyWhenTheHostSaysSo() {
        assertTrue(gameStreamQuitAccepted(reply("<cancel>1</cancel>")))
        assertFalse(gameStreamQuitAccepted(reply("<cancel>0</cancel>")))
        assertFalse(gameStreamQuitAccepted(reply("")))
        assertFalse(gameStreamQuitAccepted(reply("<cancel>1</cancel>", status = 401)))
    }
}
