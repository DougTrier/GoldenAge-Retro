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
import com.goldenageretro.launcher.launch.FormatAnswer
import com.goldenageretro.launcher.launch.BorrowedEmulatorPackages
import com.goldenageretro.launcher.apps.AndroidGameList
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.Handoff
import com.goldenageretro.launcher.launch.NamedGameDocuments
import com.goldenageretro.launcher.launch.StandaloneEditions
import com.goldenageretro.launcher.launch.AdditionalStandaloneEditions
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

    @Test fun ekaReceivesOnlyTheSelectedNativeJsonFileAndItsReadAttachment() {
        val route = EmulatorRoutes.ALL.single { it.id == "eka2l1.file" }
        val selected = Uri.parse("$tree/document/primary%3ARoms%2FFrozen%20Bubble.json")
        val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Frozen Bubble.json", selected))
        assertEquals("com.github.eka2l1.emu.EmulatorActivity", intent.component?.className)
        assertEquals("com.github.eka2l1", intent.component?.packageName)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/json", intent.type)
        assertEquals(selected, intent.data)
        assertEquals(selected, intent.clipData?.getItemAt(0)?.uri)
        assertEquals(1, intent.clipData?.itemCount)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        for (flag in listOf(Intent.FLAG_ACTIVITY_CLEAR_TASK, Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION, Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) {
            assertFalse(intent.flags and flag != 0)
        }
        assertNull(intent.extras)
        for (extension in listOf("sis", "sisx", "blz", "dat")) {
            assertNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Game.$extension", selected))
        }
    }

    @Test fun nesoidReceivesTheSelectedLocalPathWithoutTaskReplacement() {
        val route = EmulatorRoutes.ALL.single { it.id == "nesoid.path" }
        val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.nes", game))
        assertEquals("com.androidemu.nes.EmulatorActivity", intent.component?.className)
        assertEquals("com.androidemu.nes", intent.component?.packageName)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertNull(requireNotNull(intent.data).scheme)
        assertTrue(requireNotNull(intent.data?.path).endsWith("/Roms/Chosen.nes"))
        assertNull(intent.clipData)
        assertNull(intent.extras)
        assertFalse(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertNull(EmulatorRoutes.intent(route, "content://org.example.cloud/tree/games", "games/Chosen.nes", game))
    }

    @Test fun conditionalPackageRolesAreRecomputedWithoutRestartOrStaticCachePollution() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var nativeEdition = false
        fun listed() = AndroidGameList.emulatorPackages(context) { nativeEdition }
        assertFalse(BorrowedEmulatorPackages.PACKAGE in listed())
        nativeEdition = true
        assertTrue(BorrowedEmulatorPackages.PACKAGE in listed())
        nativeEdition = false
        assertFalse(BorrowedEmulatorPackages.PACKAGE in listed())
    }

    @Test fun theGuardedCitraEditionUsesTheReviewedRawGamePathAndNativeExitBoundary() {
        val route = EmulatorRoutes.ALL.single { it.id == "citra-antutu.gamepath" }
        val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.3ds", game))
        assertEquals("org.citra.emu.ui.EmulationActivity", intent.component?.className)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertTrue(requireNotNull(intent.getStringExtra("GamePath")).endsWith("/Roms/Chosen.3ds"))
        assertNull(intent.data); assertNull(intent.clipData)
        assertFalse(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertNull(EmulatorRoutes.intent(route, "content://org.example.cloud/tree/games", "games/Chosen.3ds", game))
    }

    @Test fun eightBitWondersUsesItsPublicPackageImporterAndKeepsTheNativeConfirmation() {
        val route = EmulatorRoutes.ALL.single { it.id == "eightbitwonders.import" }
        val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.8bw", game))
        assertEquals("de.rainerhock.eightbitwonders.ImportFileActivity", intent.component?.className)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(game, intent.data)
        assertEquals("application/octet-stream", intent.type)
        assertEquals(FormatAnswer.Supported, route.formats.answer("8bw"))
        assertNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Unpackaged.tap", game))
        assertFalse(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertNull(intent.extras)
    }

    @Test fun aps3eGetsOnlyTheSelectedCompleteLocalTitleDirectory() {
        val route = EmulatorRoutes.ALL.single { it.id == "aps3e.directory" }
        val id = "primary:Roms/Chosen/PS3_GAME/USRDIR/EBOOT.BIN"
        val intent = requireNotNull(EmulatorRoutes.intent(route, tree, id, game))
        assertEquals("aenu.intent.action.APS3E", intent.action)
        assertEquals("aenu.aps3e.EmulatorActivity", intent.component?.className)
        assertTrue(requireNotNull(intent.getStringExtra("game_dir")).endsWith("/Roms/Chosen"))
        assertNull(intent.data)
        assertNull(intent.clipData)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertNull(EmulatorRoutes.intent(route, "content://org.example.cloud/tree/games", id, game))
        assertNull(EmulatorRoutes.intent(route,
            "content://com.android.externalstorage.documents/tree/primary%3ARoms%2FChosen%2FPS3_GAME", id, game))
        assertNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.iso", game))
    }

    @Test fun scummVmUsesOnlyAnExplicitTargetAndNeverADataFileName() {
        val route = EmulatorRoutes.ALL.single { it.id == "scummvm.target" }
        val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.scummvm", game,
            nativeTarget = "lure-vga"))
        assertEquals("org.scummvm.scummvm.SplashActivity", intent.component?.className)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertEquals("scummvm:lure-vga", intent.data.toString())
        assertFalse(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertNull(intent.extras)
        assertNull(intent.clipData)
        assertNull(EmulatorRoutes.intent(route, tree, "primary:Roms/lure.scummvm", game))
        assertNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Game.dsk", game, nativeTarget = "sky"))
        assertNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Game.svm", game, nativeTarget = "sky;quit"))
    }

    @Test fun newPathEditionsNeverConvertACloudDocumentIntoALocalPath() {
        for ((id, replace) in mapOf("armsx3.eboot" to false, "super64plus.view" to true,
            "classicboy.nes" to false)) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.rom", game))
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertNull(intent.data?.scheme)
            assertTrue(requireNotNull(intent.data).toString().endsWith("/Roms/Chosen.rom"))
            assertNull(intent.clipData)
            assertNull(intent.extras)
            assertEquals(replace, intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
            assertNull(EmulatorRoutes.intent(route, "content://org.example.cloud/tree/games", "games/Chosen.rom", game))
        }
    }

    @Test fun emuBoxGetsATypedSaveSlotAndOnlyTheCurrentUsersPath() {
        for (id in listOf("emubox.snes", "emubox.psx")) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.bin", game))
            assertEquals(route.activity, intent.component?.className)
            assertEquals("com.emulator.box.aio", intent.component?.packageName)
            assertNull(intent.data)
            assertNull(intent.clipData)
            assertEquals(0, intent.getIntExtra("SAVESLOT", -1))
            assertTrue(requireNotNull(intent.getStringExtra("GAMEPATH")).endsWith("/Roms/Chosen.bin"))
            assertEquals(id == "emubox.snes", intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
            assertNull(EmulatorRoutes.intent(route, "content://org.example.cloud/tree/games", "games/Chosen.bin", game))
        }
    }

    @Test fun netherKeepsTheSelectedBootPathAndNeverRequestsAResumeState() {
        val route = EmulatorRoutes.ALL.single { it.id == "nethersx2.boot" }
        val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.chd", game))
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertEquals("xyz.aethersx2.android", intent.component?.packageName)
        assertEquals("xyz.aethersx2.android.EmulationActivity", intent.component?.className)
        assertEquals(game.toString(), intent.getStringExtra("bootPath"))
        assertEquals(false, intent.getBooleanExtra("resumeState", true))
        assertEquals(game, intent.clipData?.getItemAt(0)?.uri)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
    }

    @Test fun edenKeepsItsPublicFileActionAndReadOnlyAttachment() {
        val route = EmulatorRoutes.ALL.single { it.id == "eden.view" }
        val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.nro", game))
        assertEquals("android.nfc.action.TECH_DISCOVERED", intent.action)
        assertEquals(game, intent.data)
        assertEquals(game, intent.clipData?.getItemAt(0)?.uri)
        assertEquals(1, intent.clipData?.itemCount)
        assertFalse(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION != 0)
    }

    @Test fun additionalContentHandlersReceiveOnlyTheSelectedDocument() {
        for (route in AdditionalStandaloneEditions.routes) {
            val handoff = route.handoff as? Handoff.ViewData ?: continue
            if (handoff.path) continue
            val extension = handoff.requiredExtension ?: "rom"
            val documentId = "primary:Roms/Chosen.$extension"
            val selected = Uri.parse("$tree/document/primary%3ARoms%2FChosen.$extension")
            val named = if (handoff.namedDocument) NamedGameDocuments.wrap(BuildConfig.APPLICATION_ID, selected)
                else null
            val delivered = named ?: selected
            val intent = requireNotNull(EmulatorRoutes.intent(route, tree, documentId, selected,
                namedDocument = named))
            assertEquals(route.id, route.packageName, intent.component?.packageName)
            assertEquals(route.id, route.activity, intent.component?.className)
            assertEquals(route.id, Intent.ACTION_VIEW, intent.action)
            assertEquals(route.id, delivered, intent.data)
            assertTrue(route.id, intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertFalse(route.id, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
            assertFalse(route.id, intent.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION != 0)
            assertEquals(route.id, if (handoff.clipData) delivered else null, intent.clipData?.getItemAt(0)?.uri)
            assertEquals(route.id, handoff.clearTask, intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
            assertNull(route.id, intent.extras)
        }
    }

    @Test fun aNamedAliasForAnotherGameNeverReplacesTheSelectedDocument() {
        val route = EmulatorRoutes.ALL.single { it.id == "unrealspeccy.named" }
        val first = Uri.parse("$tree/document/primary%3ARoms%2FFirst.tap")
        val second = Uri.parse("$tree/document/primary%3ARoms%2FSecond.tap")
        val alias = requireNotNull(NamedGameDocuments.wrap(BuildConfig.APPLICATION_ID, second))
        assertNull(EmulatorRoutes.intent(route, tree, "primary:Roms/First.tap", first, namedDocument = alias))
        assertNull(EmulatorRoutes.intent(route, tree, "primary:Roms/First.tap", first))
    }

    @Test fun freeFastEmulatorsKeepTheirOwnRawPathContract() {
        for (id in listOf("myboy-free.view", "myoldboy-free.view")) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.rom", game))
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertNull(intent.data?.scheme)
            assertTrue(requireNotNull(intent.data).toString().endsWith("/Roms/Chosen.rom"))
            assertNull(intent.clipData)
            assertFalse(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
            assertNull(EmulatorRoutes.intent(route, "content://org.example.cloud/tree/games", "games/Chosen.rom", game))
        }
    }

    @Test fun pizzaBasicUsesRomUriExtraAndOnlyAReadGrant() {
        for (id in listOf("pizzaboy-a-basic.uri", "pizzaboy-c-basic.uri")) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/Chosen.rom", game))
            assertEquals(game.toString(), intent.getStringExtra("rom_uri"))
            assertNull(intent.data)
            assertEquals(game, intent.clipData?.getItemAt(0)?.uri)
            assertEquals(1, intent.clipData?.itemCount)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        }
    }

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

    @Test fun dsForksKeepEachSelectedGameAndGrantOnlyReadAccess() {
        for (id in listOf("watermelonds.launch", "seedlessds.view")) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            for (name in listOf("First.nds", "Second.nds")) {
                val file = Uri.parse("$tree/document/primary%3ARoms%2F$name")
                val intent = requireNotNull(EmulatorRoutes.intent(route, tree, "primary:Roms/$name", file))
                assertEquals(route.packageName, intent.component?.packageName)
                assertEquals(route.activity, intent.component?.className)
                if (id == "seedlessds.view") {
                    assertEquals(Intent.ACTION_VIEW, intent.action)
                    assertEquals(file, intent.data)
                    assertNull(intent.extras)
                    assertNull(intent.clipData)
                } else {
                    assertEquals("me.magnum.melondualds.LAUNCH_ROM", intent.action)
                    assertEquals(file.toString(), intent.getStringExtra("uri"))
                    assertEquals(file, intent.clipData?.getItemAt(0)?.uri)
                    assertEquals(1, intent.clipData?.itemCount)
                }
                assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
                // WatermelonDS handles same-game resume and asks before switching in onNewIntent.
                assertEquals(id == "seedlessds.view", intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
                assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
                assertFalse(intent.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION != 0)
            }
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

    @Test fun unpackedWiiUGamesSendOnlyTheirOwnInTreeTitleDirectory() {
        for (id in listOf("cemu.view", "cemu-debug.view", "cidemu.view")) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            for (title in listOf("First", "Second")) {
                val doc = "primary:Roms/$title/code/Game.rpx"
                val file = android.provider.DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree), doc)
                val expected = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                    Uri.parse(tree), "primary:Roms/$title")
                val intent = requireNotNull(EmulatorRoutes.intent(route, tree, doc, file))
                assertEquals(expected, intent.data)
                assertEquals(expected, intent.clipData?.getItemAt(0)?.uri)
                assertEquals(1, intent.clipData?.itemCount)
                assertEquals(android.provider.DocumentsContract.Document.MIME_TYPE_DIR, intent.type)
                assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
                assertFalse(intent.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION != 0)
                val narrow = "content://com.android.externalstorage.documents/tree/primary%3ARoms%2F$title%2Fcode"
                assertNull(EmulatorRoutes.intent(route, narrow, doc, file))
            }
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

    @Test fun multiSystemDisambiguationAndNewFallbackRoutesFollowExactContracts() {
        val phobos = EmulatorRoutes.ALL.single { it.id == "phobos.uri" }
        val phobosFds = requireNotNull(EmulatorRoutes.intent(phobos, tree, "primary:Roms/Game.fds", game,
            system = "famicom-disk"))
        assertEquals("fds", phobosFds.getStringExtra("system"))
        assertNull("unknown system is refused before building intent",
            EmulatorRoutes.intent(phobos, tree, "primary:Roms/Game.fds", game, system = "virtual-boy"))

        val omnidroid = EmulatorRoutes.ALL.single { it.id == "omnidroid.view" }
        val omni7800 = requireNotNull(EmulatorRoutes.intent(omnidroid, tree, "primary:Roms/Game.a78", game,
            system = "atari-7800"))
        assertEquals("atari7800", omni7800.getStringExtra("SYSTEM"))
        assertNull("unregistered system is refused before building intent",
            EmulatorRoutes.intent(omnidroid, tree, "primary:Roms/Game.a78", game, system = "virtual-boy"))

        val ekaDual = EmulatorRoutes.ALL.single { it.id == "eka2l1-dualstick.file" }
        val ekaIntent = requireNotNull(EmulatorRoutes.intent(ekaDual, tree, "primary:Roms/Game.json", game))
        assertEquals("application/json", ekaIntent.type)
        assertNull(EmulatorRoutes.intent(ekaDual, tree, "primary:Roms/Game.sis", game))

        for ((id, doc, mime) in listOf(
            Triple("amiberry.view", "primary:Roms/Game.adf", "application/octet-stream"),
            Triple("swiff.view", "primary:Roms/Game.swf", "application/x-shockwave-flash"),
            Triple("vsmileemu.view", "primary:Roms/Game.bin", "application/octet-stream"),
            Triple("swf-player-free.view", "primary:Roms/Game.swf", "application/x-shockwave-flash"),
        )) {
            val route = EmulatorRoutes.ALL.single { it.id == id }
            val intent = requireNotNull(EmulatorRoutes.intent(route, tree, doc, game))
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(mime, intent.type)
            assertTrue(id, intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertFalse(id, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        }

        val pizzaSc = EmulatorRoutes.ALL.single { it.id == "pizzaboy-sc-basic.uri" }
        val pizzaIntent = requireNotNull(EmulatorRoutes.intent(pizzaSc, tree, "primary:Roms/Game.sms", game))
        assertEquals(game.toString(), pizzaIntent.getStringExtra("rom_uri"))
        assertTrue(pizzaIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(pizzaIntent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
    }
}
