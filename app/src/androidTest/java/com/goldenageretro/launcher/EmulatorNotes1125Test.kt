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
 * INV-801: reviewed prerequisites are visible before confirming a launch. The original library-only notes remain;
 * added interfaces name their folder, confirmation or native Exit requirement instead of implying automatic setup.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorNotes1125Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun reviewedPrerequisitesCarryAReadableSetupNote() {
        val routes = EmulatorRoutes.ALL
        val noted = routes.filter { EmulatorNotes.forRoute(it.id) != null }.map { it.id }.toSet()
        assertEquals(setOf("yabasanshiro-pro.uri", "melonds.launch", "vita3k.title", "watermelonds.launch",
            "seedlessds.view", "cemu.view", "cemu-debug.view", "cidemu.view", "nethersx2.boot", "classicboy.nes",
            "noods.path", "hataroid.floppy", "mame-current.view", "mame-0139.view", "gopher64.view", "emubox.psx",
            "scummvm.target", "aps3e.directory", "panda3ds.library", "j2me-loader.converted", "jl-mod.converted",
            "citra-antutu.gamepath", "eightbitwonders.import", "nesoid.path", "eka2l1.file",
            "eka2l1-dualstick.file"),
            noted)
        for (id in noted) assertTrue("$id has readable instructions",
            context.getString(requireNotNull(EmulatorNotes.forRoute(id))).length in 20..300)
        for ((id, name) in listOf("yabasanshiro-pro.uri" to "Yaba Sanshiro", "melonds.launch" to "melonDS", "vita3k.title" to "Vita3K")) {
            val note = context.getString(EmulatorNotes.forRoute(id)!!)
            assertTrue("$id names its emulator: $note", note.startsWith(name))
        }
    }

    @Test fun guidedClassicBoyNeverPromisesAutomaticCoreSelection() {
        val text = context.getString(requireNotNull(EmulatorNotes.forRoute("classicboy.nes")))
        assertTrue(text.contains("NES/FDS"))
        assertTrue(text.contains("after handoff"))
        assertTrue(text.contains("Other ClassicBoy cores are not covered"))
    }
}
