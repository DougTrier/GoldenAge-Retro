/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorNotes
import com.goldenageretro.launcher.launch.EmulatorRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-801: only the emulators that play nothing but their own library carry a setup note, each for a route that exists
 * and naming its own emulator; the rest, which open the game they are handed, carry none. Doug, 2026-11-04: "we need to
 * let the people know they need to add it to the list but also most emulators are that way arent they?"
 */
@RunWith(AndroidJUnit4::class)
class EmulatorNotes1125Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun onlyTheLibraryOnlyEmulatorsCarryASetupNote1125() {
        val routes = EmulatorRoutes.ALL + EmulatorRoutes.CANDIDATES
        val noted = routes.filter { EmulatorNotes.forRoute(it.id) != null }.map { it.id }.toSet()
        assertEquals(setOf("yabasanshiro-pro.uri", "melonds.launch", "vita3k.title"), noted)
        for ((id, name) in listOf("yabasanshiro-pro.uri" to "Yaba Sanshiro", "melonds.launch" to "melonDS", "vita3k.title" to "Vita3K")) {
            val note = context.getString(EmulatorNotes.forRoute(id)!!)
            assertTrue("$id names its emulator: $note", note.startsWith(name))
        }
    }
}
