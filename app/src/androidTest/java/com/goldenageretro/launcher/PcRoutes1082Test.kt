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
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorAvailability
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.FormatAnswer
import com.goldenageretro.launcher.launch.StoreIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * IMP-32.13 (baseline 1082), on a disposable emulator: PC games reach GameNative by a store game's ID file, each through its public launch interface as ES-DE's Android
 * systems use it (INV-702). The routes are candidates until a device proves them (INV-178), each by its own package;
 * a program file is never sent; an ID file gives only a positive whole number; an app that is not installed is not
 * offered as able to start.
 */
@RunWith(AndroidJUnit4::class)
class PcRoutes1082Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3AROMs"
    private fun route(id: String) = EmulatorRoutes.CANDIDATES.single { it.id == id }
    private fun document(name: String) = "primary:ROMs/windows/$name"
    private fun intent(id: String, name: String, storeId: String? = null): Intent? =
        EmulatorRoutes.intent(route(id), tree, document(name), Uri.parse("content://test/$name"), storeId = storeId)

    @Test fun pcRoutesAreCandidatesByTheirOwnPackagesAndNotInstalledHere() {
        val ids = listOf("gamenative.store")
        assertEquals(mapOf("gamenative.store" to "app.gamenative"), ids.associateWith { route(it).packageName })
        assertTrue("never a release route yet", EmulatorRoutes.RELEASE_ROUTES.none { it.id in ids })
        assertTrue("offered for Windows in a test build", EmulatorRoutes.forSystem("windows").map { it.id }.containsAll(ids))
        val availability = EmulatorAvailability(context)
        for (id in ids) assertFalse("$id is not installed on this emulator", availability.entryPoint(route(id)))
    }

    /**
     * Baseline 1150 (Doug, 2026-11-05: "drop Winlator"): no Winlator build is a route for any system, and a program file or
     * a .desktop shortcut is still never something GameNative is sent (INV-395).
     */
    @Test fun winlatorIsDroppedAndNoProgramIsEverSent() {
        val everyRoute = EmulatorRoutes.RELEASE_ROUTES + EmulatorRoutes.CANDIDATES
        assertTrue("no Winlator route", everyRoute.none { it.packageName.contains("winlator") || it.id.startsWith("winlator") })
        val formats = route("gamenative.store").formats
        for (program in listOf("exe", "bat", "desktop")) assertEquals(program, FormatAnswer.Unsupported, formats.answer(program))
    }

    @Test fun gameNativeGetsTheStoreAndTheIdAsAWholeNumber() {
        val steam = intent("gamenative.store", "Portal 2.steam", "620")!!
        assertEquals("app.gamenative/app.gamenative.MainActivity", steam.component!!.flattenToString())
        assertEquals("app.gamenative.LAUNCH_GAME", steam.action)
        assertEquals("STEAM", steam.getStringExtra("game_source"))
        assertEquals(620, steam.getIntExtra("app_id", -1))
        assertEquals("EPIC", intent("gamenative.store", "Celeste.epic", "77")!!.getStringExtra("game_source"))
        assertEquals("CUSTOM_GAME", intent("gamenative.store", "Mine.pcgame", "3")!!.getStringExtra("game_source"))
        assertNull("no store for the extension", intent("gamenative.store", "Notes.txt", "620"))
        assertNull("no ID", intent("gamenative.store", "Portal 2.steam", null))
        assertNull("not a whole number", intent("gamenative.store", "Portal 2.steam", "62a"))
        assertEquals(FormatAnswer.Unsupported, route("gamenative.store").formats.answer("desktop"))
    }

    /**
     * INV-831 (baseline 1142): GameHub Lite failed its device proof on the Thor ("Failed to find Steam" with its full and
     * Lightweight Steam clients, from Goldenage and from its own Play Now), so it is withdrawn: no route in any list,
     * for any system; its package is gone from the manifest's queries.
     */
    @Test fun aRouteThatFailedItsDeviceProofIsWithdrawn() {
        val everyRoute = EmulatorRoutes.RELEASE_ROUTES + EmulatorRoutes.CANDIDATES
        assertTrue("no GameHub route", everyRoute.none { it.packageName == "gamehub.lite" || it.id.startsWith("gamehub") })
        assertTrue("not offered for Windows", EmulatorRoutes.forSystem("windows").none { it.packageName == "gamehub.lite" })
        assertTrue("Steam games still have GameNative", EmulatorRoutes.forSystem("windows").any { it.id == "gamenative.store" })
    }

    @Test fun anIdFileGivesOnlyAPositiveWholeNumber() {
        val folder = File(context.cacheDir, "store1082").apply { mkdirs() }
        try {
            fun read(content: ByteArray) = StoreIds.read(context.contentResolver,
                Uri.fromFile(File(folder, "game.steam").apply { writeBytes(content) }))
            assertEquals("1145360", read("1145360\n".toByteArray()))
            assertEquals("620", read("620\r\n".toByteArray()))
            for (bad in listOf("", "0", "0123", "12ab", "-5", "2147483648", "1 2", "620\n\n", "1".repeat(17))) {
                assertNull("refused: [$bad]", read(bad.toByteArray()))
            }
        } finally {
            folder.deleteRecursively()
        }
    }
}
