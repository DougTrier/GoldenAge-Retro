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
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.Handoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The exact request each form of hand-off builds (IMPLEMENTATION-BASELINE-52 slice B; baseline 280 cores and routes). */
@RunWith(AndroidJUnit4::class)
class EmulatorRoutesTest {
    @Test fun gbaDsGetsTheExactLocalRomPathWithoutChangingItsWarmTask() {
        val route = EmulatorRoutes.forSystem("gameboy-advance").single { it.id == "gbads.rom" }
        val id = "1234-ABCD:Roms/GBA/Mario Kart - Super Circuit (USA).gba"
        val selected = DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), id)
        val intent = EmulatorRoutes.intent(route, tree, id, selected)!!
        assertEquals("io.github.kyannon.gbads", intent.component?.packageName)
        assertEquals("io.github.kyannon.gbads.LauncherActivity", intent.component?.className)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("/storage/1234-ABCD/Roms/GBA/Mario Kart - Super Circuit (USA).gba",
            intent.getStringExtra("rom"))
        assertNull("the path contract does not relocate saves through a provider copy", intent.clipData)
        assertEquals(0, intent.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        assertNull("a remote source cannot be converted to a local ROM path", EmulatorRoutes.intent(route,
            "content://com.example.cloud/tree/x", "primary:Roms/Game.gba", document))
        val primaryId = "primary:Download/GBA DS Test/Mario Kart.gba"
        val primaryTree = "content://com.android.externalstorage.documents/tree/primary%3ADownload"
        val primaryDocument = DocumentsContract.buildDocumentUriUsingTree(primaryTree.toUri(), primaryId)
        assertEquals("$primaryRoot/Download/GBA DS Test/Mario Kart.gba",
            EmulatorRoutes.intent(route, primaryTree, primaryId, primaryDocument)!!.getStringExtra("rom"))
    }

    // Independent oracle: the app's actual external files directory belongs to the process's Android user.
    private val primaryRoot = requireNotNull(
        InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
    ).toPath().parent.parent.parent.parent.toString()
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ARoms"
    private val documentId = "1234-ABCD:Roms/Sony PS1/Game.chd"
    private val document: Uri = DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), documentId)
    private fun route(id: String) = EmulatorRoutes.ALL.single { it.id == id }
    private fun Intent.granted() = flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 && flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0

    /** Synthetic core paths in the verified form; they test request building and claim nothing about installation. */
    private val snesCore = "/data/data/com.retroarch.aarch64/cores/snes9x_libretro_android.so"
    private val nesCore = "/data/data/com.retroarch.aarch64/cores/fceumm_libretro_android.so"

    @Test fun aNamedExtraCarriesTheLinkAndItsPermission() {
        val intent = EmulatorRoutes.intent(route("duckstation.boot"), tree, documentId, document)!!
        assertEquals("com.github.stenzek.duckstation.EmulationActivity", intent.component?.className)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertEquals(document.toString(), intent.getStringExtra("bootPath"))
        assertEquals(false, intent.getBooleanExtra("resumeState", true))
        assertEquals("permission rides on the attached data", document, intent.clipData!!.getItemAt(0).uri)
        assertTrue(intent.granted())
    }

    /**
     * INV-778: Vita3K is started the way its own home-screen shortcuts start a game, so a warm send changes game: the
     * action `LAUNCH_` and the title ID, and `AppStartParameters` "-r" and the ID; never a file. Found on the Thor,
     * 2026-11-03: Vita3K's source reads no `title_id` extra, and its running copy changes game only for `LAUNCH_`.
     */
    @Test fun vita3kStartsTheInstalledTitleAsItsOwnShortcutsDo() {
        val vita = "1234-ABCD:Roms/PS Vita/Foosball 2012 [PCSE00039].vpk"
        fun vita3k() = EmulatorRoutes.ALL.single { it.id == "vita3k.title" }
        val intent = EmulatorRoutes.intent(vita3k(), tree, vita, document)!!
        assertEquals("org.vita3k.emulator.Emulator", intent.component?.className)
        assertEquals("LAUNCH_PCSE00039", intent.action)
        assertEquals(listOf("-r", "PCSE00039"), intent.getStringArrayExtra("AppStartParameters")?.toList())
        assertEquals("PCSE00039", intent.getStringExtra("title_id"))
        assertNull("never the file", intent.data)
        assertNull("a name without a title ID is not handed over", EmulatorRoutes.intent(vita3k(), tree,
            "1234-ABCD:Roms/PS Vita/Foosball 2012.vpk", document))
    }

    /** Dolphin is given the device path: its content link "does not exist" once its first screen hands it on (Odin). */
    @Test fun dolphinAutoStartsFromItsTvScreenWithTheDevicePath() {
        val intent = EmulatorRoutes.intent(route("dolphin.autostart"), tree, documentId, document)!!
        assertTrue(intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        assertEquals("/storage/1234-ABCD/Roms/Sony PS1/Game.chd", intent.getStringExtra("AutoStartFile"))
        assertNull("no link to grant", intent.clipData)
        assertNull("an off-device game cannot be given to Dolphin", EmulatorRoutes.intent(route("dolphin.autostart"),
            "content://com.example.cloud/tree/x", "primary:Roms/a.iso", document))
    }

    @Test fun retroArchGetsTheDevicePathTheCoreAndItsConfig() {
        val intent = EmulatorRoutes.intent(route("retroarch.aarch64.super-nintendo"), tree,
            "1234-ABCD:Roms/SNES/Game.sfc",
            document, snesCore)!!
        assertEquals("com.retroarch.browser.retroactivity.RetroActivityFuture", intent.component?.className)
        assertEquals("/storage/1234-ABCD/Roms/SNES/Game.sfc", intent.getStringExtra("ROM"))
        assertEquals("/data/data/com.retroarch.aarch64/cores/snes9x_libretro_android.so", intent.getStringExtra("LIBRETRO"))
        assertEquals("$primaryRoot/Android/data/com.retroarch.aarch64/files/retroarch.cfg",
            intent.getStringExtra("CONFIGFILE"))
    }

    @Test fun theDatedPlayBuildGetsOnlyTheVerifiedCoreAndOneAuthorizedFile() {
        val route = route("retroarch.aarch64.super-nintendo")
        val id = "1234-ABCD:Roms/SNES/Test Game.sfc"
        val file = DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), id)
        val intent = EmulatorRoutes.intent(route, tree, id, file, snesCore, retroArchDocument = true)!!
        assertEquals(file.toString(), intent.getStringExtra("ROM"))
        assertEquals(file, intent.clipData!!.getItemAt(0).uri)
        assertEquals(1, intent.clipData!!.itemCount)
        assertTrue(intent.granted())
        assertEquals(0, intent.flags and (Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
        assertEquals(snesCore, intent.getStringExtra("LIBRETRO"))
        assertNull(EmulatorRoutes.intent(route, tree, id, file, retroArchDocument = true))
        assertNull(EmulatorRoutes.intent(route, tree, id, Uri.parse("file:///somewhere"), snesCore,
            retroArchDocument = true))
    }

    /** Mupen64Plus FZ opens the link's path as a file, so it is given a file:// link to the device path (Odin, 2026-09-27). */
    @Test fun mupenIsGivenAFileLinkToTheDevicePath() {
        val intent =
            EmulatorRoutes.intent(route("mupen64plusae.view"), tree, "1234-ABCD:Roms/Nintendo 64/Game.n64", document)!!
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("file", intent.data?.scheme)
        assertEquals("/storage/1234-ABCD/Roms/Nintendo 64/Game.n64", intent.data?.path)
        assertNull("an off-device game cannot be given to it", EmulatorRoutes.intent(route("mupen64plusae.view"),
            "content://com.example.cloud/tree/x", "primary:Roms/a.n64", document))
    }

    /** The current public document interface accepts the selected URI and replaces a stale game activity. */
    @Test fun flycastReceivesTheSelectedDocumentAndReadGrant() {
        val intent = EmulatorRoutes.intent(route("flycast.view"), tree, "1234-ABCD:Roms/Dreamcast/AeroWings (USA).chd",
            document)!!
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("com.flycast.emulator.MainActivity", intent.component?.className)
        assertEquals(document, intent.data)
        assertEquals(document, intent.clipData?.getItemAt(0)?.uri)
        assertTrue(intent.granted())
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertEquals(document, EmulatorRoutes.intent(route("flycast.view"),
            "content://com.example.cloud/tree/x", "primary:Roms/a.chd", document)?.data)
    }

    /**
     * Azahar is started in a fresh task (INV-738): on the Thor its task outlived its process and Android reopened it with
     * the previous game's file, never the one sent. Routes not known to need it keep Android's ordinary task (ES-DE).
     */
    @Test fun azaharStartsInAFreshTaskWithTheSentGame() {
        fun any(id: String) = EmulatorRoutes.ALL.single { it.id == id }
        val fresh = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        val azahar = EmulatorRoutes.intent(any("azahar.view"), tree, documentId, document)!!
        assertEquals(Intent.ACTION_VIEW, azahar.action)
        assertEquals(document, azahar.data)
        assertTrue(azahar.granted())
        assertEquals(fresh, azahar.flags and fresh)
        // Current melonDS handles the second request in its retained activity with a native confirmation.
        val melon = EmulatorRoutes.intent(any("melonds.launch"), tree, documentId, document)!!
        assertEquals("me.magnum.melonds.LAUNCH_ROM", melon.action)
        assertEquals(0, melon.flags and fresh)
        for (id in listOf("eden.view", "x1box.view", "ppsspp.view")) {
            val other = EmulatorRoutes.intent(any(id), "content://com.android.externalstorage.documents/tree/primary%3ARoms",
                "primary:Roms/Game.chd", document)!!
            assertEquals(id, 0, other.flags and fresh)
        }
    }

    @Test fun aGrantedFolderHasAPathForItsRoomButIsNeverAGame() {
        val copies = android.net.Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AGames%20Copies")
        assertEquals("the copies folder's own path, so its free space can be read", "$primaryRoot/Games Copies",
            EmulatorRoutes.folderPath(copies))
        assertNull("the folder itself is still never sent as a game", EmulatorRoutes.devicePath(copies, "primary:Games Copies"))
        assertEquals("$primaryRoot/Games Copies/a.smc", EmulatorRoutes.devicePath(copies, "primary:Games Copies/a.smc"))
        assertNull("another provider has no folder path", EmulatorRoutes.folderPath(
            android.net.Uri.parse("content://com.example.provider/tree/primary%3AGames")))
    }

    @Test fun devicePathsComeOnlyFromDeviceStorage() {
        val storage = tree.toUri()
        val primary = "content://com.android.externalstorage.documents/tree/primary%3ARoms".toUri()
        assertEquals("$primaryRoot/Roms/NES/a.nes", EmulatorRoutes.devicePath(primary, "primary:Roms/NES/a.nes"))
        assertNull("a removable-volume grant cannot authorize primary storage",
            EmulatorRoutes.devicePath(storage, "primary:Roms/NES/a.nes"))
        assertNull("another provider has no device path", EmulatorRoutes.devicePath(
            "content://com.example.cloud/tree/x".toUri(), "primary:Roms/a.nes"))
        assertNull("no climbing out of the volume", EmulatorRoutes.devicePath(storage, "primary:../etc/x"))
        assertNull("no volume", EmulatorRoutes.devicePath(storage, "Roms/a.nes"))
        assertNull("RetroArch cannot be given an off-device game", EmulatorRoutes.intent(route("retroarch.aarch64.nes"),
            "content://com.example.cloud/tree/x", "primary:Roms/a.nes", document, nesCore))
    }

    @Test fun directSharedSourcesHaveScopedDevicePathsWithoutFabricatingSafPaths() {
        val own = "${BuildConfig.APPLICATION_ID}.ownedfolders"
        val direct = "content://$own/tree/shared-primary%3ADownload".toUri()
        assertEquals("$primaryRoot/Download/NES/a.nes",
            EmulatorRoutes.devicePath(direct, "shared-primary:Download/NES/a.nes"))
        assertNull(EmulatorRoutes.devicePath(direct, "shared-primary:Roms/a.nes"))
        assertNull(EmulatorRoutes.devicePath(direct, "shared-primary:Download/../a.nes"))
        assertNull(EmulatorRoutes.devicePath(direct, "primary:Download/a.nes"))
        assertNull(EmulatorRoutes.devicePath(direct, "internal:Download/a.nes"))
        val privateTree = "content://$own/tree/shared-primary%3AAndroid".toUri()
        assertNull(EmulatorRoutes.devicePath(privateTree, "shared-primary:Android/data/secret.nes"))
        // Only this app's own provider is direct: another copy's (the isolated device-test app beside the debug app,
        // or the debug app beside it) is a foreign authority with no device path (October 15, 2026).
        val other = if (BuildConfig.APPLICATION_ID.endsWith(".proof")) "com.goldenageretro.launcher.debug" else
            "com.goldenageretro.launcher.proof"
        assertNull(EmulatorRoutes.devicePath("content://$other.ownedfolders/tree/shared-primary%3ADownload".toUri(),
            "shared-primary:Download/NES/a.nes"))
    }

    /** Regression: a secondary user's game must never be rewritten into the owner's otherwise valid game path. */
    @Test fun everyPathHandoffUsesTheRunningUsersPrimaryStorage() {
        val primary = "content://com.android.externalstorage.documents/tree/primary%3ARoms"
        fun request(id: String, file: String, core: String? = null): Intent {
            val doc = "primary:Roms/$file"
            return requireNotNull(EmulatorRoutes.intent(route(id), primary, doc,
                DocumentsContract.buildDocumentUriUsingTree(primary.toUri(), doc), core))
        }
        assertEquals("$primaryRoot/Roms/N64/Test.n64", request("mupen64plusae.view", "N64/Test.n64").data?.path)
        assertEquals("$primaryRoot/Roms/Gameboy/Test.gba", request("myboy-free.view", "Gameboy/Test.gba").dataString)
        assertEquals("$primaryRoot/Roms/Gamecube/Test.iso",
            request("dolphin.autostart", "Gamecube/Test.iso").getStringExtra("AutoStartFile"))
        val retro = request("retroarch.aarch64.super-nintendo", "SNES/Test.sfc", snesCore)
        assertEquals("$primaryRoot/Roms/SNES/Test.sfc", retro.getStringExtra("ROM"))
        assertEquals("$primaryRoot/Android/data/com.retroarch.aarch64/files/retroarch.cfg",
            retro.getStringExtra("CONFIGFILE"))
        assertEquals("the verified core is preserved", snesCore, retro.getStringExtra("LIBRETRO"))
    }

    /**
     * The original routes keep their order ahead of everything added later; the PCSX ReARMed alternatives follow them
     * (baseline 280). The order presents choices; it never makes one.
     */
    @Test fun originalRouteOrderSurvivesAndNewPlatformChoicesAppend() {
        val playstation = EmulatorRoutes.forSystem("playstation").map { it.id }
        assertEquals(listOf("duckstation.boot", "retroarch.aarch64.playstation", "retroarch.ra32.playstation"),
            playstation.take(3))
        assertEquals(listOf("duckstation.boot", "retroarch.aarch64.playstation", "retroarch.ra32.playstation",
            "retroarch.aarch64.playstation.pcsx_rearmed", "retroarch.ra32.playstation.pcsx_rearmed", "emubox.psx",
            "armsx1.view", "phobos.uri", "omnidroid.view", "emucorer.view", "emucorer-parallel022.view"), playstation)
        assertEquals("the original NES record keeps its order", "retroarch.aarch64.nes",
            EmulatorRoutes.forSystem("nes").first().id)
    }

    /** Without the actual verified core path RetroArch is never sent a guessed one (INV-377; RetroArch 17433). */
    @Test fun retroArchIsRefusedWithoutTheActualCorePath() {
        val snes = route("retroarch.aarch64.super-nintendo")
        val rom = "1234-ABCD:Roms/SNES/Game.sfc"
        assertNull("no core proof, no request", EmulatorRoutes.intent(snes, tree, rom, document))
        listOf(
            "/data/data/com.retroarch.ra32/cores/snes9x_libretro_android.so" to "another package's core",
            "/data/data/com.retroarch.aarch64/cores/fceumm_libretro_android.so" to "another core",
            "/data/data/com.retroarch.aarch64/cores/../cores/snes9x_libretro_android.so" to "climbing",
            "/data/data/com.retroarch.aarch64//cores/snes9x_libretro_android.so" to "empty component",
            "data/data/com.retroarch.aarch64/cores/snes9x_libretro_android.so" to "relative",
            "/storage/emulated/0/Download/snes9x_libretro_android.so" to "a shared downloaded .so",
            "/data/local/tmp/com.retroarch.aarch64/cores/snes9x_libretro_android.so" to "an ADB scratch path",
            "/data/user/x/com.retroarch.aarch64/cores/snes9x_libretro_android.so" to "no user number",
            "/data/data/com.retroarch.aarch64/cores/snes9x_libretro_android.so\u0000" to "a control character",
            "/data/data/com.retroarch.aarch64/cores/sub/snes9x_libretro_android.so" to "a nested folder",
        ).forEach { (path, why) -> assertNull(why, EmulatorRoutes.intent(snes, tree, rom, document, path)) }
    }

    /** The core path is the current user's actual one, as verified; never rewritten to user 0's home. */
    @Test fun retroArchIsSentTheCurrentUsersVerifiedCorePathExactly() {
        val snes = route("retroarch.aarch64.super-nintendo")
        listOf(
            "/data/user/10/com.retroarch.aarch64/cores/snes9x_libretro_android.so",
            "/data/user/0/com.retroarch.aarch64/cores/snes9x_libretro_android.so",
            "/mnt/expand/0f1e2d3c-aaaa-bbbb-cccc-001122334455/user/0/com.retroarch.aarch64/cores/snes9x_libretro_android.so",
        ).forEach { path ->
            val intent = EmulatorRoutes.intent(snes, tree, "1234-ABCD:Roms/SNES/Game.sfc", document, path)!!
            assertEquals(path, intent.getStringExtra("LIBRETRO"))
        }
    }

    @Test fun otherHandoffsAreUnchangedByACorePath() {
        val without = EmulatorRoutes.intent(route("duckstation.boot"), tree, documentId, document)!!
        val with = EmulatorRoutes.intent(route("duckstation.boot"), tree, documentId, document, snesCore)!!
        assertEquals(without.getStringExtra("bootPath"), with.getStringExtra("bootPath"))
        assertFalse(with.hasExtra("LIBRETRO"))
    }

    /** Every route ID recorded before baseline 280 still names the same package, activity, system and core. */
    @Test fun earlierRouteIdsAreStable() {
        val earlierCores = mapOf(
            "nes" to "fceumm", "famicom-disk" to "fceumm", "super-nintendo" to "snes9x",
            "gameboy" to "gambatte", "gameboy-color" to "gambatte", "gameboy-advance" to "mgba",
            "mega-drive" to "genesis_plus_gx", "master-system" to "genesis_plus_gx", "game-gear" to "genesis_plus_gx",
            "sega-cd" to "genesis_plus_gx", "sega-32x" to "picodrive", "atari-2600" to "stella", "atari-lynx" to "handy",
            "pc-engine" to "mednafen_pce_fast", "pc-engine-cd" to "mednafen_pce_fast",
            "neo-geo-pocket" to "mednafen_ngp", "neo-geo-pocket-color" to "mednafen_ngp",
            "wonderswan" to "mednafen_wswan", "wonderswan-color" to "mednafen_wswan", "arcade" to "fbneo",
            "playstation" to "swanstation", "saturn" to "yabasanshiro", "psp" to "ppsspp", "nintendo-ds" to "melonds",
            "nintendo-64" to "mupen64plus_next", "dreamcast" to "flycast",
        )
        for ((pkg, short) in listOf("com.retroarch.aarch64" to "aarch64", "com.retroarch.ra32" to "ra32")) {
            earlierCores.forEach { (system, core) ->
                val earlier = route("retroarch.$short.$system")
                assertEquals(pkg, earlier.packageName)
                assertEquals("com.retroarch.browser.retroactivity.RetroActivityFuture", earlier.activity)
                assertEquals(setOf(system), earlier.systems)
                assertEquals(Handoff.RetroArchCore(core), earlier.handoff)
            }
        }
        val standalone = listOf("ppsspp.view", "drastic.view", "mupen64plusae.view", "yuzu.view", "duckstation.boot",
            "armsx2.view", "redream.view", "flycast.view", "dolphin.autostart", "dolphin-handheld.autostart")
        assertEquals(standalone, EmulatorRoutes.ALL.take(standalone.size).map { it.id })
        assertEquals("every ID is unique", EmulatorRoutes.ALL.size, EmulatorRoutes.ALL.map { it.id }.toSet().size)
    }

    /** PCSX ReARMed and both Stella cores are separate choices beside the earlier ones (INV-378, baseline 280). */
    @Test fun alternativeCoresAreSeparateAdditiveRoutes() {
        for (short in listOf("aarch64", "ra32")) {
            assertEquals(Handoff.RetroArchCore("pcsx_rearmed"), route("retroarch.$short.playstation.pcsx_rearmed").handoff)
            assertEquals(Handoff.RetroArchCore("stella2014"), route("retroarch.$short.atari-2600.stella2014").handoff)
            assertEquals(Handoff.RetroArchCore("stella2023"), route("retroarch.$short.atari-2600.stella2023").handoff)
            assertEquals(Handoff.RetroArchCore("swanstation"), route("retroarch.$short.playstation").handoff)
            assertEquals(Handoff.RetroArchCore("stella"), route("retroarch.$short.atari-2600").handoff)
        }
        assertEquals("stella2023_libretro_android.so", Handoff.RetroArchCore("stella2023").fileName)
        val atari = EmulatorRoutes.forSystem("atari-2600")
            .mapNotNull { (it.handoff as? Handoff.RetroArchCore)?.core }.toSet()
        assertEquals(setOf("stella", "stella2014", "stella2023"), atari)
        assertTrue("standalone choices coexist with every core",
            EmulatorRoutes.forSystem("atari-2600").any { it.id == "2600-emu.view" })
    }

    /** No platform is coupled to one emulator or core; a multi-platform emulator serves each of its platforms (INV-378). */
    @Test fun platformsKeepSeveralIndependentChoices() {
        fun choices(system: String) = EmulatorRoutes.forSystem(system).map { it.packageName to it.handoff }.toSet()
        assertTrue(choices("playstation").size >= 4)
        assertTrue(choices("atari-2600").size >= 3)
        assertTrue(choices("dreamcast").size >= 3)
        for (system in listOf("gamecube", "wii")) {
            assertTrue(system, EmulatorRoutes.forSystem(system).map { it.id }
                .containsAll(listOf("dolphin.autostart", "dolphin-handheld.autostart")))
        }
    }

    /** A platform never lists a route that does not play it. */
    @Test fun incompatiblePlatformsAreExcluded() {
        val systems = EmulatorRoutes.ALL.flatMap { it.systems }.toSet()
        systems.forEach { system -> assertTrue(EmulatorRoutes.forSystem(system).all { system in it.systems }) }
        assertTrue(EmulatorRoutes.forSystem("nes").none { (it.handoff as? Handoff.RetroArchCore)?.core in
            setOf("pcsx_rearmed", "swanstation", "stella2014", "stella2023") })
        assertTrue(EmulatorRoutes.forSystem("playstation").none { "virtual-boy" in it.systems })
        assertTrue(EmulatorRoutes.forSystem("no-such-platform").isEmpty())
    }

    @Test fun corePathsAreCheckedComponentByComponent() {
        assertTrue(EmulatorRoutes.isRetroArchCorePath(snesCore, "com.retroarch.aarch64", "snes9x"))
        assertFalse(EmulatorRoutes.isRetroArchCorePath(snesCore, "com.retroarch.aarch64", "snes9x/../x"))
        assertFalse(EmulatorRoutes.isRetroArchCorePath(snesCore, "com.retroarch", "snes9x"))
        assertFalse(EmulatorRoutes.isRetroArchCorePath("/data/data/com.retroarch.aarch64/cores/snes9x_libretro_android.so.bak",
            "com.retroarch.aarch64", "snes9x"))
    }

    /**
     * INV-800: Yaba Sanshiro 2 Pro is sent a game as its own pinned shortcut sends one: view, a fresh task, the link and
     * the disc's product number; without a number the link still goes, and Yaba says what it says. Proved on the Odin,
     * November 4, 2026: with the number the game started; without it Yaba answered "This game is not registered".
     */
    @Test fun yabaSanshiroIsSentTheDiscsProductNumber1124() {
        val yaba = EmulatorRoutes.ALL.single { it.id == "yabasanshiro-pro.uri" }
        val rom = "1234-ABCD:Roms/Sega Saturn/Game (USA).chd"
        val link = android.provider.DocumentsContract.buildDocumentUriUsingTree(android.net.Uri.parse(tree), rom)
        val intent = EmulatorRoutes.intent(yaba, tree, rom, link, gameCode = "T-15906H")!!
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("T-15906H", intent.getStringExtra("org.uoyabause.android.gamecode"))
        assertEquals(link.toString(), intent.getStringExtra("org.uoyabause.android.FileNameUri"))
        assertTrue("a fresh task", intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        val without = EmulatorRoutes.intent(yaba, tree, rom, link)!!
        assertEquals(null, without.getStringExtra("org.uoyabause.android.gamecode"))
    }

}
