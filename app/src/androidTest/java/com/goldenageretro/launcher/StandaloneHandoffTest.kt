/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.Handoff
import com.goldenageretro.launcher.launch.StandaloneEditions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** IPC contract checks; these do not claim that an emulator, firmware or a game is installed. */
@RunWith(AndroidJUnit4::class)
class StandaloneHandoffTest {
    private val game = Uri.parse("content://org.example.documents/document/rom.n64")
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ARoms"

    @Test fun joeyReceivesExactlyOneReadableContentUriAndNoExtras() {
        val joey = EmulatorRoutes.ALL.single { it.id == "joey64.view" }
        val intent = requireNotNull(EmulatorRoutes.intent(joey, tree, "primary:Roms/Game.n64", game))
        assertEquals("com.joeysretro.joey64", intent.component?.packageName)
        assertEquals("com.joeysretro.joey64.MainActivity", intent.component?.className)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(game, intent.data)
        assertNull(intent.extras)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION != 0)
    }

    @Test fun melonEditionsReceiveTheirOwnActionAndTheGrantedFile() {
        for (id in listOf("melonds-nightly.launch", "melonds-dual.launch")) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Game.nds", game))
            assertEquals("${route.packageName}.LAUNCH_ROM", intent.action)
            assertEquals(game.toString(), intent.getStringExtra("uri"))
            assertEquals(game, intent.clipData?.getItemAt(0)?.uri)
            assertEquals(1, intent.clipData?.itemCount)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        }
    }

    @Test fun cemuForksKeepTheirActualActivityNamespaceAndContentGrant() {
        for (id in listOf("cemu.view", "cemu-debug.view", "cidemu.view")) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Game.wua", game))
            assertEquals(route.packageName, intent.component?.packageName)
            assertEquals("info.cemu.cemu.emulation.EmulationActivity", intent.component?.className)
            assertEquals(game, intent.data)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        }
    }

    @Test fun pathOnlyEditionsRefuseAnOffDeviceGameAndContentEditionsKeepTheUri() {
        for (route in StandaloneEditions.routes) {
            val intent = EmulatorRoutes.intent(route, "content://org.example.cloud/tree/games", "games/Game.n64", game)
            val path = (route.handoff as? Handoff.ViewData)?.path == true ||
                (route.handoff as? Handoff.ExtraLink)?.path == true
            if (path) assertNull(route.id, intent)
            else {
                requireNotNull(intent)
                assertEquals(route.packageName, intent.component?.packageName)
                assertTrue(route.id, intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertFalse(route.id, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
            }
        }
    }
}
