/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * INV-710 (baseline 1090), on a disposable emulator with the app's real stores and Download folder: a platform's own app
 * or RetroArch core is kept only when it is well formed for a known system; an app becomes a "view this file" route and
 * a core a RetroArch route in each build; a shared file round-trips; a file with anything wrong in it adds nothing.
 */
@RunWith(AndroidJUnit4::class)
class CustomRoutes1090Test {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "custom1090")
    private val shared = mutableListOf<Uri>()

    @Before @After fun reset() {
        context.getSharedPreferences("custom-routes", Context.MODE_PRIVATE).edit().clear().commit()
        folder.deleteRecursively()
        shared.forEach { runCatching { context.contentResolver.delete(it, null, null) } }
    }

    @Test fun onlyAWellFormedAppOrCoreForAKnownSystemIsKept() {
        assertTrue(CustomRoutes.add(context, CustomRoutes.Entry("nes", "org.example.emu", "org.example.emu.PlayActivity")))
        assertTrue(CustomRoutes.add(context, CustomRoutes.Entry("nes", core = "nestopia")))
        assertFalse("unknown system", CustomRoutes.add(context, CustomRoutes.Entry("not-a-system", core = "nestopia")))
        assertFalse("bad core name", CustomRoutes.add(context, CustomRoutes.Entry("nes", core = "../evil")))
        assertFalse("bad package", CustomRoutes.add(context, CustomRoutes.Entry("nes", "nodots", "a.B")))
        assertFalse("both at once", CustomRoutes.add(context, CustomRoutes.Entry("nes", "org.example.emu", "a.B", "nestopia")))
        assertFalse("never Goldenage itself", CustomRoutes.add(context,
            CustomRoutes.Entry("nes", "com.goldenageretro.launcher", "com.goldenageretro.launcher.MainActivity")))
        assertEquals(2, CustomRoutes.entries(context).size)
    }

    @Test fun anAppIsAViewRouteAndACoreARetroArchRouteInEachBuild() {
        CustomRoutes.add(context, CustomRoutes.Entry("nes", "org.example.emu", "org.example.emu.PlayActivity"))
        CustomRoutes.add(context, CustomRoutes.Entry("nes", core = "nestopia"))
        val routes = CustomRoutes.forSystem(context, "nes")
        val app = routes.single { it.packageName == "org.example.emu" }
        assertEquals("org.example.emu.PlayActivity", app.activity)
        assertTrue(app.handoff is Handoff.ViewData)
        val cores = routes.filter { it.handoff is Handoff.RetroArchCore }
        assertEquals(EmulatorRoutes.retroArchPackages.toSet(), cores.map { it.packageName }.toSet())
        assertTrue(cores.all { (it.handoff as Handoff.RetroArchCore).core == "nestopia" })
        assertTrue("another system gets none", CustomRoutes.forSystem(context, "snes").isEmpty())
    }

    @Test fun aSharedFileRoundTrips() {
        CustomRoutes.add(context, CustomRoutes.Entry("gameboy", core = "sameboy"))
        val uri = CustomRoutes.export(context, "gameboy")!!.also { shared += it }
        context.getSharedPreferences("custom-routes", Context.MODE_PRIVATE).edit().clear().commit()
        assertEquals(listOf(CustomRoutes.Entry("gameboy", core = "sameboy")), CustomRoutes.import(context, uri))
        assertEquals(1, CustomRoutes.entries(context).size)
    }

    /** Forced red for INV-710: one bad entry refuses the whole file. */
    @Test fun aFileWithAnythingWrongAddsNothing() {
        folder.mkdirs()
        fun file(text: String) = Uri.fromFile(File(folder, "p.json").apply { writeText(text) })
        val oneBad = """{"schema":1,"system":"nes","apps":[],"cores":["nestopia","no good"]}"""
        assertNull(CustomRoutes.import(context, file(oneBad)))
        assertNull(CustomRoutes.import(context, file("""{"schema":2,"system":"nes","cores":["nestopia"]}""")))
        assertNull(CustomRoutes.import(context, file("not json")))
        assertNull(CustomRoutes.import(context, file("x".repeat(20_000))))
        assertTrue("nothing was kept", CustomRoutes.entries(context).isEmpty())
    }

    /**
     * Forced red for INV-710 (Codex release re-audit 13, finding 13-04): a part of the file that is there but of the
     * wrong kind refuses the whole file, never keeping the rest. Nothing is written.
     */
    @Test fun aFileWithAPartOfTheWrongKindAddsNothing() {
        folder.mkdirs()
        fun file(text: String) = Uri.fromFile(File(folder, "p.json").apply { writeText(text) })
        val app = """{"app":"org.example.emu","activity":"org.example.emu.PlayActivity"}"""
        for (bad in listOf(
            """{"schema":1,"system":"nes","apps":{},"cores":["nestopia"]}""",
            """{"schema":1,"system":"nes","apps":[$app],"cores":{}}""",
            """{"schema":1,"system":"nes","cores":[123]}""",
            """{"schema":1,"system":"nes","cores":["nestopia",null]}""",
            """{"schema":1,"system":"nes","apps":null,"cores":["nestopia"]}""",
            """{"schema":1,"system":"nes","apps":["org.example.emu"]}""",
            """{"schema":1,"system":"nes","apps":[{"app":"org.example.emu","activity":5}]}""",
            """{"schema":"1","system":"nes","cores":["nestopia"]}""",
            """{"schema":1,"system":5,"cores":["nestopia"]}""",
            // Anything after the object (Codex release re-audit 14, finding 14-05) refuses the whole file.
            """{"schema":1,"system":"nes","cores":["nestopia"]} not json""",
            """{"schema":1,"system":"nes","cores":["nestopia"]}{"schema":1}""",
            """{"schema":1,"system":"nes","cores":["nestopia"]} // junk""",
            """{"schema":1,"system":"nes","cores":["nestopia"]} # junk""",
        )) {
            assertNull(bad, CustomRoutes.import(context, file(bad)))
        }
        assertNull("nothing was written", context.getSharedPreferences("custom-routes", Context.MODE_PRIVATE)
            .getString("entries", null))
        assertEquals("a well-formed file is kept", 2, CustomRoutes.import(context,
            file("""{"schema":1,"system":"nes","apps":[$app],"cores":["nestopia"]}"""))?.size)
    }

    /**
     * 13-04: a saved list that cannot all be read is said, and nothing is added, removed or imported over it until the
     * person chooses to keep only what can be read; then only that is kept and changes work again.
     */
    @Test fun aSavedListThatCannotAllBeReadIsChangedOnlyByThePersonsChoice() {
        val prefs = context.getSharedPreferences("custom-routes", Context.MODE_PRIVATE)
        folder.mkdirs()
        val file = Uri.fromFile(File(folder, "p.json").apply {
            writeText("""{"schema":1,"system":"nes","cores":["nestopia"]}""")
        })
        val truncated = """[{"system":"gameboy","core":"sameboy"},{"system":"nes""""
        val partial = """[{"system":"gameboy","core":"sameboy"},{"system":"nes","core":"../bad"}]"""
        // A saved core that is a number (14-05) is not read as text, so it is never rewritten as text by a change.
        val numbered = """[{"system":"gameboy","core":"sameboy"},{"system":"nes","core":123}]"""
        val trailing = """[{"system":"gameboy","core":"sameboy"}] trailing"""
        for (saved in listOf(truncated, numbered, trailing, partial)) {
            assertTrue(prefs.edit().putString("entries", saved).commit())
            assertFalse(CustomRoutes.inventoryReadable(context))
            assertFalse("no add", CustomRoutes.add(context, CustomRoutes.Entry("nes", core = "nestopia")))
            assertFalse("no remove", CustomRoutes.remove(context, CustomRoutes.Entry("gameboy", core = "sameboy")))
            assertNull("no import", CustomRoutes.import(context, file))
            assertEquals("the saved list is exactly as it was", saved, prefs.getString("entries", null))
        }
        assertTrue("the person keeps only what can be read", CustomRoutes.keepReadable(context))
        assertTrue(CustomRoutes.inventoryReadable(context))
        assertEquals(listOf(CustomRoutes.Entry("gameboy", core = "sameboy")), CustomRoutes.entries(context))
        assertEquals(listOf(CustomRoutes.Entry("nes", core = "nestopia")), CustomRoutes.import(context, file))
        assertEquals(2, CustomRoutes.entries(context).size)
    }
}
