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
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoute
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.Handoff
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Guard serialized handoff boundaries only; no intent is dispatched and no emulator or game file is accessed. */
@RunWith(AndroidJUnit4::class)
class GraphicsGap773Test {
    private val real773 = InstrumentationRegistry.getInstrumentation().targetContext
    private val contract773 = mapOf(
        "ppsspp.view" to emptySet(), "drastic.view" to emptySet(), "mupen64plusae.view" to emptySet(),
        "yuzu.view" to emptySet(), "duckstation.boot" to setOf("bootPath", "resumeState"),
        "armsx2.view" to emptySet(), "redream.view" to emptySet(), "flycast.view" to emptySet(),
        "dolphin.autostart" to setOf("AutoStartFile"), "dolphin-handheld.autostart" to setOf("AutoStartFile"),
        "azahar.view" to emptySet(), "citra-mmj.gamepath" to setOf("GamePath"), "melonds.launch" to setOf("uri"),
        "vita3k.title" to setOf("title_id", "AppStartParameters"), "x1box.view" to emptySet(),
        "gamenative.store" to setOf("app_id", "game_source"),
        "yabasanshiro-pro.uri" to setOf("org.uoyabause.android.FileNameUri"), "eden.view" to emptySet(),
    )
    @Before fun admit773BeforeOutput() {
        assertEquals("com.goldenageretro.launcher.proof", real773.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("graphics773-mode"))
    }
    private fun routes773(): List<EmulatorRoute> {
        val routes773 = EmulatorRoutes.ALL
        assertEquals(routes773.size, routes773.map { it.id }.toSet().size)
        assertEquals(contract773.keys, routes773.filterNot { it.handoff is Handoff.RetroArchCore }.map { it.id }.toSet())
        assertTrue(routes773.any { it.id == "retroarch.aarch64.nes" })
        assertTrue(routes773.any { it.id == "retroarch.ra32.nes" })
        return routes773
    }
    private fun wire773(route773: EmulatorRoute): Intent {
        val handoff773 = route773.handoff
        val core773 = if (handoff773 is Handoff.RetroArchCore)
            "/data/data/" + route773.packageName + "/cores/" + handoff773.fileName else null
        val sample = if (handoff773 is Handoff.StoreId) "Sample773.steam" else "Sample773 [PCSE00120].bin"
        val intent773 = checkNotNull(EmulatorRoutes.intent(route773,
            "content://com.android.externalstorage.documents/tree/primary%3AGoldenage773",
            "primary:Goldenage773/$sample",
            Uri.parse("content://" + real773.packageName + ".inert773/document/Sample773"), core773, storeId = "123"))
        val parcel773 = Parcel.obtain()
        return try {
            intent773.writeToParcel(parcel773, 0); parcel773.setDataPosition(0)
            Intent.CREATOR.createFromParcel(parcel773)
        } finally { parcel773.recycle() }
    }
    @Test fun allHandoffsCarryOnlyDocumentedGameLaunchExtras() {
        val routes773 = routes773()
        for (route773 in routes773) {
            val intent773 = wire773(route773)
            val keys773 = if (route773.handoff is Handoff.RetroArchCore) setOf("ROM", "LIBRETRO", "CONFIGFILE")
                else contract773.getValue(route773.id)
            assertEquals("only documented game-launch fields773 " + route773.id,
                keys773, intent773.extras?.keySet().orEmpty())
            assertEquals(route773.packageName, intent773.component?.packageName)
            assertEquals(route773.activity, intent773.component?.className)
        }
        File(real773.filesDir, "graphics773-handoff-keys.json").writeText(JSONObject()
            .put("ids", JSONArray(routes773.map { it.id })).put("nonRetro", contract773.size).toString())
    }
    @Test fun everyRetroArchVariantUsesItsOwnExistingConfiguration() {
        val primary773 = requireNotNull(real773.getExternalFilesDir(null))
            .toPath().parent.parent.parent.parent.toString()
        val routes773 = routes773().filter { it.handoff is Handoff.RetroArchCore }
        assertEquals(setOf("com.retroarch.aarch64", "com.retroarch.ra32"), routes773.map { it.packageName }.toSet())
        for (route773 in routes773) {
            val intent773 = wire773(route773)
            assertEquals("emulator own configuration must be retained773 " + route773.id,
                primary773 + "/Android/data/" + route773.packageName + "/files/retroarch.cfg",
                intent773.getStringExtra("CONFIGFILE"))
        }
        File(real773.filesDir, "graphics773-own-config.json").writeText(JSONObject()
            .put("ids", JSONArray(routes773.map { it.id })).toString())
    }
}
