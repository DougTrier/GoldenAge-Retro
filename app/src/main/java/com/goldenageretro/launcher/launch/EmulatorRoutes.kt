/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.content.Intent
import com.goldenageretro.launcher.BuildConfig
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.security.MessageDigest

/**
 * How a route hands a game over (IMPLEMENTATION-BASELINE-52). Each form is the emulator's own public launch interface:
 * direct routes from the manifests read on the owned devices on 2026-09-27; the others from a published front-end's Android
 * launch configuration (research, private capability matrix), and every one is proven by the route check before it is trusted.
 */
internal sealed interface Handoff {
    /**
     * The file as the intent's data (a "view this file" route): its content link with read permission for it; or, with
     * [path], a file:// link to its device path, for an emulator that reads the link's path as a file (Mupen64Plus FZ: its
     * splash screen passes only the link's path to its game screen, found on the Odin 2026-09-27 and in its public source).
     * With [bare] as well, the intent's data is the device path itself with no scheme, for an emulator that opens its
     * data text as a file name (Flycast 2.7 on the Thor, 2026-10-16: "Cannot stat file:///…" for a file:// link, and
     * the game boots from the bare path; baseline 683).
     * With [clearTask], the emulator's task is started afresh (INV-738): Azahar on the Thor, 2026-11-03, kept its task
     * after its process ended and Android reopened it with the previous game's file, never the one sent; ES-DE's
     * Android systems start Azahar the same way.
     */
    data class ViewData(val mimeType: String = "application/octet-stream", val path: Boolean = false,
        val bare: Boolean = false, val clearTask: Boolean = false,
        /** Some public file interfaces require their own action while retaining the same document/read grant. */
        val action: String = Intent.ACTION_VIEW, val clipData: Boolean = false,
        /** Unpacked Wii U code files name their containing title directory, bounded by the selected source tree. */
        val titleDirectory: Boolean = false,
        /** A reviewed emulator needs a normal final filename instead of a storage document ID. */
        val namedDocument: Boolean = false,
        /** An explicit native package/container contract, not an arbitrary raw-ROM file interface. */
        val requiredExtension: String? = null,
        /** Optional extra carrying the selected platform for multi-system emulators with shared extensions. */
        val systemExtra: String? = null,
        val systemNames: Map<String, String> = emptyMap()) : Handoff {
        init {
            require(requiredExtension == null || Regex("[a-z0-9]{1,8}").matches(requiredExtension))
            require(!bare || path) { "a bare path is a path" }
            require(!titleDirectory || !path) { "a title directory uses a document URI" }
            require(!namedDocument || (!path && !titleDirectory)) { "a named document names one readable file" }
        }
    }

    /**
     * The file named by an extra: its content link, with permission on the intent's attached data (ClipData); or, with
     * [path], its device path, for an emulator that passes the game to another of its screens, where a one-file grant no
     * longer reaches (Dolphin, found on the Odin 2026-09-27: the link "does not exist", the path boots the game).
     */
    data class ExtraLink(val action: String, val extra: String, val category: String? = null,
        val booleans: Map<String, Boolean> = emptyMap(), val path: Boolean = false,
        /** Start the emulator's task afresh, as ES-DE does for Winlator, so a running session takes the new game. */
        val clearTask: Boolean = false,
        /** The extra that carries the disc's own product number, for an emulator that finds a game by it (INV-800). */
        val gameCodeExtra: String? = null,
        /** Typed native parameters stay integers; a string with the same digits is a different IPC contract. */
        val integers: Map<String, Int> = emptyMap(),
        /** aPS3e accepts the complete unpacked title directory, bounded by the same selected source tree. */
        val ps3Directory: Boolean = false,
        /** Optional extra carrying the selected platform for multi-system emulators with shared extensions. */
        val systemExtra: String? = null,
        val systemNames: Map<String, String> = emptyMap()) : Handoff {
        init { require(!ps3Directory || path) { "a PS3 directory uses the emulator's native device path" } }
    }

    /**
     * A store game by its ID (baseline 1082; ES-DE's Android systems): the game file is a small text file holding the
     * ID, as GameNative exports it, read whole and digits only; it goes in [idExtra] (an Int when [asInt]) and again
     * under each of [alsoIn]. [sourceExtra] names the store from the file's extension through [sources]; an extension
     * without a store is not given to the route.
     */
    data class StoreId(val action: String, val idExtra: String, val asInt: Boolean, val sourceExtra: String? = null,
        val sources: Map<String, String> = emptyMap(), val alsoIn: List<String> = emptyList(),
        val booleans: Map<String, Boolean> = emptyMap()) : Handoff

    /** A .scummvm/.svm text descriptor names an already configured native target; never infer it from a ROM name. */
    data object ScummVmTarget : Handoff

    /** Exact native library UUID, imported once for the installed Panda3DS edition. */
    data object PandaLibraryTarget : Handoff

    /** Full-JAR match to an explicitly linked native converted-directory library. */
    data object ConvertedJavaDirectory : Handoff

    /**
     * Vita3K (baseline 499; its public `Emulator.java`, read again for baseline 1113): an installed game's title ID,
     * never a file, sent the way Vita3K's own home-screen shortcuts start a game: the action `LAUNCH_` and the ID, and
     * the ID as Vita3K's command line in the [parameters] string array (`-r` and the ID). Its running copy changes game
     * only for a `LAUNCH_` request naming another game (`onNewIntent`), so a plain start would leave the previous game
     * on a warm send (INV-778). The [extra] string extra is kept as the earlier route sent it. The ID is read from the
     * game file's name (for example `[PCSE00120]`); a name without one cannot be handed over, so the route is not given
     * that game.
     */
    data class TitleId(val extra: String = "title_id", val parameters: String = "AppStartParameters") : Handoff

    /** RetroArch: a real file path, the core for the system and RetroArch's own config file. */
    data class RetroArchCore(val core: String) : Handoff {
        /** The core's file name in RetroArch's own cores directory, as its published Android builds name it. */
        val fileName: String get() = "${core}_libretro_android.so"
    }
}

/** Whether a route's emulator opens one file type (IMPLEMENTATION-BASELINE-498). */
internal enum class FormatAnswer { Supported, Unsupported, Unknown }

/**
 * The file types a route's emulator documents it opens ([supported]) or is documented or observed to fail on
 * ([unsupported]), by lower-case extension. Every other type is unknown and still offered: front-end sources disagree
 * (DraStic's archives, PPSSPP's zip), and an unknown is never promoted to either side (INV-396). A route is never sent
 * a file it cannot open (INV-395); the source of each list is in the baseline 498 table, and for RetroArch's cores in
 * the baseline 502 table. With [refusesEncrypted], the emulator refuses an encrypted 3DS file whatever its type
 * (Azahar), so such a file is read first and the player is told why it is not offered (INV-742).
 */
internal data class RouteFormats(val supported: Set<String> = emptySet(), val unsupported: Set<String> = emptySet(),
    val refusesEncrypted: Boolean = false) {
    init {
        require(supported.none { it in unsupported }) { "a format is both supported and unsupported" }
        require((supported + unsupported).all { EXTENSION.matches(it) }) { "formats are bare lower-case extensions" }
    }

    fun answer(extension: String?): FormatAnswer = when (extension) {
        null -> FormatAnswer.Unknown
        in unsupported -> FormatAnswer.Unsupported
        in supported -> FormatAnswer.Supported
        else -> FormatAnswer.Unknown
    }

    companion object {
        private val EXTENSION = Regex("[a-z0-9]{1,9}")
        val UNKNOWN = RouteFormats()

        /** Archives: a refused one can be extracted, which the message says. */
        val ARCHIVES = setOf("zip", "7z", "rar")

        /** The last extension of the file a library document names ("1234-ABCD:Roms/gc/Game.7z" is "7z"), or null. */
        fun extension(documentId: String): String? {
            val name = documentId.substringAfterLast('/').substringAfterLast(':')
            val dot = name.lastIndexOf('.')
            if (dot <= 0 || dot == name.length - 1) return null
            return name.substring(dot + 1).lowercase(java.util.Locale.ROOT).takeIf { EXTENSION.matches(it) }
        }
    }
}

/** One way to hand a game to an emulator through its public route. Our responsibility ends at sending it (INV-177). */
internal data class EmulatorRoute(
    /** Stable identifier recorded with each launch. */
    val id: String,
    val packageName: String,
    val activity: String,
    /** Canonical platform IDs this route plays. */
    val systems: Set<String>,
    val handoff: Handoff = Handoff.ViewData(),
    /** What this route's emulator can open; a RetroArch route's are its core's (baseline 502). */
    val formats: RouteFormats = RouteFormats.UNKNOWN,
)

internal object EmulatorRoutes {
    private val retroArchCores = mapOf(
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

    /**
     * Systems that had no route (IMP-32.23, baseline 1128; Doug, 2026-11-04: "it is not to hard to download the cores
     * needed in retoarch so we can test"): each system's core, named as libretro's Android buildbot names its file
     * (`<core>_libretro_android.so.zip`, read 2026-11-04, INV-412). Their routes come after every earlier route, so no
     * recorded choice moves (INV-378), and their formats stay unknown until a core's own source is read beside its
     * core-info file (INV-396). A core that needs a system file says so through the BIOS page, never by Goldenage
     * supplying one.
     */
    internal val retroArchAddedCores = linkedMapOf(
        "atari-5200" to "a5200", "atari-7800" to "prosystem", "atari-8bit" to "atari800", "atari-jaguar" to "virtualjaguar",
        "colecovision" to "gearcoleco", "intellivision" to "freeintv", "vectrex" to "vecx", "odyssey-2" to "o2em",
        "3do" to "opera", "virtual-boy" to "mednafen_vb", "pokemon-mini" to "pokemini", "sg-1000" to "gearsystem",
        "supergrafx" to "mednafen_supergrafx", "pc-fx" to "mednafen_pcfx", "neo-geo-cd" to "neocd", "amiga" to "puae",
        "c64" to "vice_x64sc", "msx" to "bluemsx", "zx-spectrum" to "fuse", "amstrad-cpc" to "cap32", "dos" to "dosbox_pure",
    )

    /**
     * Further published libretro cores a system can also use (baseline 280, INV-378): each is its own route with its own
     * stable ID, added after every earlier route, never a replacement for a route a player already recorded. A later
     * supported core is one more entry here, named as RetroArch's published Android builds name its file (INV-412).
     */
    private val retroArchAlternatives = mapOf(
        "playstation" to listOf("pcsx_rearmed"),
        "atari-2600" to listOf("stella2014", "stella2023"),
        // libretro publishes Mupen64Plus-Next for Android only as GLES2 and GLES3 builds, never as mupen64plus_next, and
        // its GLES2 build "will have graphical issues" on a GLES3 device (docs.libretro.com/library/mupen64plus); the
        // earlier route keeps its ID and core, unavailable wherever that file is absent (INV-377, baseline 502).
        "nintendo-64" to listOf("mupen64plus_next_gles3"),
        "nes" to listOf("nestopia"),
    )

    /** The archives RetroArch's Android releases read a game from (v1.22.2: zip and 7z); rar only on its newer source. */
    private val RETROARCH_ARCHIVES = setOf("zip", "7z")
    /** Types naming more files of the same game (cue sheet, disc table, playlist): one file cannot carry the set. */
    private val NAMES_OTHER_FILES = setOf("cue", "ccd", "toc", "mds", "gdi", "m3u")

    /**
     * A core's formats (baseline 502): [listed] are the types its libretro core-info file and its own source both
     * name; a type only one of them names stays unknown (INV-396). RetroArch takes exactly one file from a .zip or .7z,
     * the first by name of a listed type, so archives open on a core that lets it extract and lists no type naming other
     * files; a core that [blocksExtraction] is handed the archive and opens only those it lists. No source documents a
     * type failing, so nothing is unsupported here.
     */
    private fun retroArchFormats(listed: Set<String>, blocksExtraction: Boolean = false, fails: Set<String> = emptySet()) =
        RouteFormats(if (blocksExtraction || listed.any { it in NAMES_OTHER_FILES }) listed else listed + RETROARCH_ARCHIVES, fails)

    // What each core opens: core-info files at libretro-core-info 5a74858a, each core's own source at the commit in the
    // baseline 502 table. A core missing here keeps its routes unknown.
    private val retroArchCoreFormats = mapOf(
        "fceumm" to retroArchFormats(setOf("fds", "nes", "unif", "unf")),
        // Nestopia core-info and retro_get_system_info agree. The Famicom Disk System route stays separate.
        "nestopia" to retroArchFormats(setOf("nes", "unf", "unif", "nsf")),
        "snes9x" to retroArchFormats(setOf("smc", "sfc", "swc", "fig", "bs", "st")),
        "gambatte" to retroArchFormats(setOf("gb", "gbc", "dmg")),
        // Its source names gb and gbc only when built with Game Boy support, and adds sgb.
        "mgba" to retroArchFormats(setOf("gba")),
        "genesis_plus_gx" to retroArchFormats(setOf("mdx", "md", "smd", "gen", "bin", "cue", "iso", "sms", "bms", "gg",
            "sg", "68k", "sgd", "chd", "m3u")),
        "picodrive" to retroArchFormats(setOf("bin", "gen", "smd", "md", "32x", "cue", "iso", "chd", "sms", "gg", "sg",
            "sc", "m3u", "68k", "sgd", "pco")),
        "stella" to retroArchFormats(setOf("a26", "bin")),
        "stella2014" to retroArchFormats(setOf("a26", "bin")),
        "stella2023" to retroArchFormats(setOf("a26", "bin")),
        "handy" to retroArchFormats(setOf("lnx", "lyx", "o")),
        "mednafen_pce_fast" to retroArchFormats(setOf("pce", "cue", "ccd", "chd", "toc", "m3u")),
        "mednafen_ngp" to retroArchFormats(setOf("ngp", "ngc", "ngpc", "npc")),
        "mednafen_wswan" to retroArchFormats(setOf("ws", "wsc", "pc2")),
        "fbneo" to retroArchFormats(setOf("zip", "7z", "cue", "ccd"), blocksExtraction = true),
        "swanstation" to retroArchFormats(setOf("exe", "psexe", "cue", "bin", "img", "iso", "chd", "pbp", "ecm", "mds",
            "psf", "m3u")),
        "pcsx_rearmed" to retroArchFormats(setOf("bin", "cue", "img", "mdf", "pbp", "toc", "cbn", "m3u", "chd", "iso",
            "exe")),
        // Its core-info file adds bin and zip; its source does not, and blocks extraction, so RetroArch hands it the archive
        // itself, which it cannot open: the Odin showed a black screen for every .7z Saturn game (2026-10-27, baseline 1049;
        // INV-628). zip and 7z are recorded as failing for it; rar stays unknown, as for every RetroArch route.
        "yabasanshiro" to retroArchFormats(setOf("ccd", "chd", "cue", "iso", "mds"), blocksExtraction = true,
            fails = setOf("zip", "7z")),
        "ppsspp" to retroArchFormats(setOf("elf", "iso", "cso", "prx", "pbp", "chd")),
        "melonds" to retroArchFormats(setOf("nds", "ids", "dsi")),
        "mupen64plus_next" to retroArchFormats(setOf("n64", "v64", "z64", "bin", "u1")),
        // Its own core-info file lists the same types; one source tree builds both.
        "mupen64plus_next_gles3" to retroArchFormats(setOf("n64", "v64", "z64", "bin", "u1")),
        // Dreamcast only: Flycast loads zip, 7z, bin, dat and lst as arcade boards (core/emulator.cpp getGamePlatform).
        "flycast" to retroArchFormats(setOf("chd", "cdi", "elf", "cue", "gdi", "m3u"), blocksExtraction = true),
    )

    private const val RETROARCH_ACTIVITY = "com.retroarch.browser.retroactivity.RetroActivityFuture"
    internal val retroArchPackages = listOf("com.retroarch.aarch64", "com.retroarch.ra32")

    private fun retroArch(packageName: String, system: String) = retroArchCores.getValue(system).let { core ->
        EmulatorRoute("retroarch.${packageName.substringAfterLast('.')}.$system", packageName, RETROARCH_ACTIVITY,
            setOf(system), Handoff.RetroArchCore(core), retroArchCoreFormats[core] ?: RouteFormats.UNKNOWN)
    }

    /** Previously valid IDs keep their spelling. Long user-defined names must also fit a saved launch choice. */
    internal fun customRouteId(name: String): String {
        if (name.length <= 64) return name
        return MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** A core the person named for [system] (IMP-32.10, baseline 1090): offered only where its file is verified. */
    internal fun customCore(packageName: String, system: String, core: String) = EmulatorRoute(
        customRouteId("custom.core.${packageName.substringAfterLast('.')}.$system.$core"), packageName, RETROARCH_ACTIVITY, setOf(system),
        Handoff.RetroArchCore(core), retroArchCoreFormats[core] ?: RouteFormats.UNKNOWN)

    private fun retroArchAlternative(packageName: String, system: String, core: String) = EmulatorRoute(
        "retroarch.${packageName.substringAfterLast('.')}.$system.$core", packageName, RETROARCH_ACTIVITY, setOf(system),
        Handoff.RetroArchCore(core), retroArchCoreFormats[core] ?: RouteFormats.UNKNOWN)

    /**
     * Every route: a system's standalone emulators first, then RetroArch (64-bit, then 32-bit), then the alternative
     * RetroArch cores. The order is presentation order only; which route plays a game is the player's recorded choice,
     * never a position in this list (INV-148, INV-378, baseline 280).
     */
    // What each standalone emulator opens (baseline 498: its public source or documentation, and the Odin run of
    // 2026-10-10 where Dolphin showed its game list for a .7z and DuckStation hung on one).
    private val PPSSPP = RouteFormats(setOf("iso", "cso", "chd", "pbp", "elf", "prx"), setOf("7z", "rar"))
    // DraStic opened a .zip handed to it on the Odin (r2.6.0.4a, 2026-10-10); its 7z and rar stay unknown.
    private val DRASTIC = RouteFormats(setOf("nds", "zip"))
    private val MUPEN = RouteFormats(setOf("n64", "v64", "z64", "zip", "7z"))
    private val YUZU = RouteFormats(setOf("xci", "nsp", "nca", "nro", "nso"), RouteFormats.ARCHIVES)
    private val DUCKSTATION = RouteFormats(
        setOf("bin", "cue", "chd", "ecm", "mds", "mdf", "ccd", "pbp", "psf", "exe", "psexe"), setOf("7z"))
    private val ARMSX2 = RouteFormats(
        setOf("iso", "chd", "cso", "zso", "gz", "bin", "mdf", "img", "nrg", "dump", "elf"), RouteFormats.ARCHIVES)
    private val REDREAM = RouteFormats(setOf("gdi", "bin", "cue", "chd", "cdi"))
    // Archives stay unknown on Flycast so Dreamcast keeps INV-396 while NAOMI/Atomiswave zips stay offered.
    private val FLYCAST = RouteFormats(setOf("chd", "gdi", "cdi", "cue", "lst", "dat", "bin"))
    private val DOLPHIN = RouteFormats(
        // .m3u: Dolphin's boot code reads a multi-disc playlist; launched by Dolphin 2606a on the Thor (INV-792).
        setOf("gcm", "tgc", "bin", "iso", "ciso", "gcz", "wbfs", "wia", "rvz", "nfs", "wad", "dol", "elf", "json", "dff", "m3u"),
        RouteFormats.ARCHIVES)

    private val baseRoutes: List<EmulatorRoute> = listOf(
        EmulatorRoute("ppsspp.view", "org.ppsspp.ppsspp", "org.ppsspp.ppsspp.PpssppActivity", setOf("psp"), formats = PPSSPP),
        EmulatorRoute("drastic.view", "com.dsemu.drastic", "com.dsemu.drastic.DraSticActivity", setOf("nintendo-ds"),
            formats = DRASTIC),
        EmulatorRoute("mupen64plusae.view", "org.mupen64plusae.v3.fzurita", "paulscode.android.mupen64plusae.SplashActivity",
            setOf("nintendo-64"), Handoff.ViewData(path = true), MUPEN),
        EmulatorRoute("yuzu.view", "org.yuzu.yuzu_emu", "org.yuzu.yuzu_emu.activities.EmulationActivity", setOf("switch"),
            formats = YUZU),
        EmulatorRoute("duckstation.boot", "com.github.stenzek.duckstation", "com.github.stenzek.duckstation.EmulationActivity",
            setOf("playstation"), Handoff.ExtraLink(Intent.ACTION_MAIN, "bootPath",
                booleans = mapOf("resumeState" to false), clearTask = true),
            DUCKSTATION),
        // The shared AetherSX2/NetherSX2 interface is declared separately with its native setup prerequisites.
        EmulatorRoute("armsx2.view", "com.armsx2", "com.armsx2.MainActivity", setOf("playstation-2"), formats = ARMSX2),
        EmulatorRoute("redream.view", "io.recompiled.redream", "io.recompiled.redream.MainActivity", setOf("dreamcast"),
            formats = REDREAM),
        // Current Flycast accepts a read-granted document. Replacing its activity task avoids resuming the old game;
        // this does not stop the native process or rewrite its configuration.
        EmulatorRoute("flycast.view", "com.flycast.emulator", "com.flycast.emulator.MainActivity",
            setOf("dreamcast", "naomi", "atomiswave"),
            Handoff.ViewData(clearTask = true, clipData = true), formats = FLYCAST),
        EmulatorRoute("dolphin.autostart", "org.dolphinemu.dolphinemu", "org.dolphinemu.dolphinemu.ui.main.TvMainActivity",
            setOf("gamecube", "wii"), Handoff.ExtraLink(Intent.ACTION_MAIN, "AutoStartFile", Intent.CATEGORY_LEANBACK_LAUNCHER, path = true),
            DOLPHIN),
        EmulatorRoute("dolphin-handheld.autostart", "org.dolphinemu.handheld", "org.dolphinemu.dolphinemu.ui.main.TvMainActivity",
            setOf("gamecube", "wii"), Handoff.ExtraLink(Intent.ACTION_MAIN, "AutoStartFile", Intent.CATEGORY_LEANBACK_LAUNCHER, path = true),
            DOLPHIN),
    ) + retroArchPackages.flatMap { pkg -> retroArchCores.keys.map { retroArch(pkg, it) } } +
        retroArchPackages.flatMap { pkg ->
            retroArchAlternatives.flatMap { (system, cores) -> cores.map { retroArchAlternative(pkg, system, it) } }
        }

    // What each emulator opens (baseline 499: its public source, ES-DE and the issues named there).
    private val AZAHAR = RouteFormats(setOf("3ds", "3dsx", "app", "axf", "cci", "cxi", "elf", "z3dsx", "zcxi"),
        // Azahar #1922: a front-end launch of a .zcci gave "invalid format". Encrypted games it refuses itself (INV-742).
        setOf("zcci"), refusesEncrypted = true)
    private val MELONDS = RouteFormats(setOf("nds", "zip", "7z"))
    private val YABA_PRO = RouteFormats(setOf("chd"), RouteFormats.ARCHIVES)
    private val VITA3K = RouteFormats(setOf("vpk"))

    // PC games (baseline 1082, IMP-32.13): GameNative opens a store game from the ID file it exports; PC games streamed
    // from a Sunshine host go through Moonlight (baseline 1147). GameHub Lite was withdrawn (baseline 1142, INV-831), and
    // Winlator by Doug's decision (baseline 1150): it needs each game's own files set up in a container by hand, and a
    // Steam-protected game refuses to start in it. A program file itself is never sent (INV-395).
    private val STORE_FILES = setOf("steam", "epic", "gog", "amazon", "pcgame")
    private val GAMENATIVE = RouteFormats(STORE_FILES, setOf("desktop", "exe", "bat"))

    /** Built-in handoffs, in their existing chooser order. Route IDs also identify saved choices. */
    val ALL: List<EmulatorRoute> = baseRoutes + listOf(
        // Each app by its own published package only: ES-DE's find rules also list renamed builds that borrow other
        // apps' package names (a benchmark's, a game's), which Goldenage never sends a game to (baseline 1082).
        EmulatorRoute("gamenative.store", "app.gamenative", "app.gamenative.MainActivity", setOf("windows"),
            Handoff.StoreId("app.gamenative.LAUNCH_GAME", "app_id", asInt = true, sourceExtra = "game_source",
                sources = mapOf("steam" to "STEAM", "epic" to "EPIC", "gog" to "GOG", "amazon" to "AMAZON",
                    "pcgame" to "CUSTOM_GAME")), GAMENATIVE),
        EmulatorRoute("azahar.view", "org.azahar_emu.azahar", "org.citra.citra_emu.activities.EmulationActivity",
            setOf("nintendo-3ds"), Handoff.ViewData(clearTask = true), AZAHAR),
        // Citra MMJ's EmulationActivity reads GamePath from its starting intent.
        EmulatorRoute("citra-mmj.gamepath", "org.citra.emu", "org.citra.emu.ui.EmulationActivity",
            setOf("nintendo-3ds"), Handoff.ExtraLink(Intent.ACTION_VIEW, "GamePath", path = true, clearTask = true),
            RouteFormats(setOf("3ds"))),
        // Current melonDS handles a new uri in its retained activity and asks before switching the active game.
        EmulatorRoute("melonds.launch", "me.magnum.melonds", "me.magnum.melonds.ui.emulator.EmulatorActivity",
            setOf("nintendo-ds"), Handoff.ExtraLink("me.magnum.melonds.LAUNCH_ROM", "uri"), MELONDS),
        // Vita3K starts an installed game by its title ID.
        EmulatorRoute("vita3k.title", "org.vita3k.emulator", "org.vita3k.emulator.Emulator", setOf("ps-vita"),
            Handoff.TitleId(), VITA3K),
        // Only the Pro edition opens a game from a front-end, and only .chd (ES-DE). It plays a game it has in its own
        // list, found by the disc's product number, as its own pinned shortcut sends it: view, a fresh task, the link
        // and the code (INV-800; proved on the Odin, Yaba Sanshiro 2 Pro 1.20.51, 2026-11-04).
        EmulatorRoute("yabasanshiro-pro.uri", "org.devmiyax.yabasanshioro2.pro", "org.uoyabause.android.Yabause",
            setOf("saturn"), Handoff.ExtraLink(Intent.ACTION_VIEW, "org.uoyabause.android.FileNameUri", clearTask = true,
                gameCodeExtra = "org.uoyabause.android.gamecode"), YABA_PRO),
        // Eden opens the selected Switch game cold and warm on Thor (baseline 1102).
        EmulatorRoute("eden.view", "dev.eden.eden_emulator", "org.yuzu.yuzu_emu.activities.EmulationActivity",
            setOf("switch"), Handoff.ViewData(action = "android.nfc.action.TECH_DISCOVERED", clipData = true), YUZU),
        // X1 Box (xemu for Android): its launcher activity declares "view this file" for any content (baseline 1049).
        EmulatorRoute("x1box.view", "com.izzy2lost.x1box", "com.izzy2lost.x1box.LauncherActivity", setOf("xbox"), formats = RouteFormats(setOf("iso"))),
        // X360 Mobile's verified FrontendLaunchActivity route is appended in AdditionalStandaloneEditions.kt
        // (MainActivity and SplashActivity rejected external URIs in baseline 1049).
    ) +
        // IMP-32.23: the systems that had none, after every earlier route (INV-378).
        retroArchPackages.flatMap { pkg ->
            retroArchAddedCores.map { (system, core) ->
                EmulatorRoute("retroarch.${pkg.substringAfterLast('.')}.$system", pkg, RETROARCH_ACTIVITY, setOf(system),
                    Handoff.RetroArchCore(core), retroArchCoreFormats[core] ?: RouteFormats.UNKNOWN)
            }
        } + StandaloneEditions.routes + AdditionalStandaloneEditions.routes

    /** Flycast's corrected document/task contract passed the integrated Thor cold/cached-warm/return check. */
    val RELEASE_ROUTES: List<EmulatorRoute> = ALL

    /** Release-eligible routes, with unqualified contracts retained only in a test build. */
    fun offered(): List<EmulatorRoute> = if (com.goldenageretro.launcher.BuildConfig.DEBUG) ALL else RELEASE_ROUTES

    /** The routes for [system], in presentation order. */
    fun forSystem(system: String): List<EmulatorRoute> = offered().filter { system in it.systems }

    /** Current-user package/activity resolution; callers already use the IO lane for package-manager reads. */
    /**
     * Mainline recommended standalone routes that auto-default over RetroArch cores or legacy forks
     * when the player has not yet saved a preference (INV-ONB-10, INV-ONB-14).
     * At most one route per system so automatic default resolution stays unambiguous, and always
     * overridable per-game or per-system via Play with (X).
     */
    private val RECOMMENDED_ROUTE_IDS: Set<String> = setOf(
        "dolphin.autostart",
        "ppsspp.view",
        "duckstation.boot",
        "nethersx2.boot",
        "flycast.view",
        "mupen64plusae.view",
        "melonds.launch",
        "azahar.view",
    )

    fun isRecommendedRoute(routeId: String): Boolean = routeId in RECOMMENDED_ROUTE_IDS

    /** True when [packageName] owns at least one mainline recommended standalone route (INV-ONB-16). */
    fun isRecommendedPackage(packageName: String): Boolean =
        ALL.any { it.packageName == packageName && it.id in RECOMMENDED_ROUTE_IDS }

    /** Canonical platform IDs supported by [packageName] across all catalog routes (INV-ONB-16). */
    fun supportedPlatformsForPackage(packageName: String): Set<String> =
        ALL.filter { it.packageName == packageName }.flatMapTo(LinkedHashSet()) { it.systems }

    fun installedSystem(context: android.content.Context, system: String): List<EmulatorRoute> {
        val availability = EmulatorAvailability(context)
        return forSystem(system).filter { BorrowedEmulatorPackages.allows(context, it) }.map {
            PublicGameEntryPoint.resolve(context, JavaMeEntryPoint.resolve(context,
                StandaloneEditions.resolve(it, availability::entryPoint), availability::entryPoint))
        }
    }

    /** Kept for the direct-route tests and checks: the routes that take a game as "view this file". */
    val DIRECT: List<EmulatorRoute> get() = ALL.filter { it.handoff is Handoff.ViewData }

    /**
     * The file path of a document in the device's own storage, from its storage document ID ("1234-ABCD:Roms/x" is
     * /storage/1234-ABCD/Roms/x; "primary:x" is under this Android user's primary storage). Other providers have no
     * device path: RetroArch then cannot be given the game, and the launcher says so.
     *
     * Only a document inside the folder the user actually granted becomes a path (baseline 249; Android intent-redirection
     * guidance): the tree must be exactly content://com.android.externalstorage.documents/tree/<volume>:<folder>, the
     * document on that same volume and strictly below that folder, compared folder by folder rather than as raw text.
     * A volume-root grant ("primary:") is allowed; the granted folder itself is not a game. Every component must be a
     * plain name: no empty, ".", "..", backslash, control or invisible format character, or broken surrogate pair.
     */
    fun devicePath(treeUri: Uri, documentId: String): String? = path(treeUri, documentId, folderItself = false)

    /**
     * The device path of the granted folder itself, for measuring its free space (found 2026-11-05: the copies folder's
     * room was read through [devicePath], which never names the granted folder, so every copy said "no room"). Never
     * given to an emulator: a folder is not a game.
     */
    fun folderPath(treeUri: Uri): String? = try {
        path(treeUri, android.provider.DocumentsContract.getTreeDocumentId(treeUri), folderItself = true)
    } catch (_: IllegalArgumentException) { null }

    private fun path(treeUri: Uri, documentId: String, folderItself: Boolean): String? {
        // This app's own folders provider, named from its application ID (the release app, the debug app or the
        // isolated device-test copy alike).
        val direct = treeUri.authority in setOf("com.goldenageretro.launcher.ownedfolders",
            "${com.goldenageretro.launcher.BuildConfig.APPLICATION_ID}.ownedfolders")
        if (treeUri.scheme != "content" || (!direct && treeUri.authority != EXTERNAL_STORAGE)) return null
        if (treeUri.query != null || treeUri.fragment != null) return null
        val segments = treeUri.pathSegments
        if (segments.size != 2 || segments[0] != "tree") return null
        fun storageId(value: String): StorageId? {
            if (!direct) return StorageId.parse(value)
            // Shared direct sources are a separate volume-relative namespace, never an inferred SAF path.
            if (!value.startsWith("shared-")) return null
            val parsed = StorageId.parse(value.removePrefix("shared-")) ?: return null
            if (parsed.folders.firstOrNull().equals("Android", ignoreCase = true) &&
                (parsed.folders.getOrNull(1).equals("data", ignoreCase = true) ||
                    parsed.folders.getOrNull(1).equals("obb", ignoreCase = true))) return null
            return parsed
        }
        val tree = storageId(segments[1]) ?: return null
        val document = storageId(documentId) ?: return null
        if (document.volume != tree.volume) return null
        if (if (folderItself) document.folders.size != tree.folders.size else document.folders.size <= tree.folders.size) return null
        if (document.folders.subList(0, tree.folders.size) != tree.folders) return null
        val relative = document.folders.joinToString("/")
        return if (document.volume == "primary") "${Environment.getExternalStorageDirectory().path}/$relative"
            else "/storage/${document.volume}/$relative"
    }

    /**
     * True only when [path] is [core]'s file in [packageName]'s own cores directory under an Android app data directory
     * for one user: /data/data/<package>, /data/user/<n>/<package> or /mnt/expand/<volume>/user/<n>/<package>, then
     * cores/<core>_libretro_android.so (baseline 280). Compared component by component; every component a plain name.
     * The path itself proves nothing about presence: only [RetroArchCoreInventory] verifies the actual core (INV-377).
     */
    fun isRetroArchCorePath(path: String, packageName: String, core: String): Boolean {
        if (path.length > MAX_ID_LENGTH || !path.startsWith("/")) return false
        val parts = path.substring(1).split('/')
        if (!parts.all { StorageId.isPlainName(it) }) return false
        if (!CORE_NAME.matches(core) || parts.size < 5) return false
        if (parts.takeLast(3) != listOf(packageName, "cores", Handoff.RetroArchCore(core).fileName)) return false
        val home = parts.dropLast(3)
        return home == listOf("data", "data") ||
            (home.size == 3 && home[0] == "data" && home[1] == "user" && USER_ID.matches(home[2])) ||
            (home.size == 5 && home[0] == "mnt" && home[1] == "expand" && SAFE_VOLUME.matches(home[2]) &&
                home[3] == "user" && USER_ID.matches(home[4]))
    }

    /** A storage document or tree ID split into its volume and folder components, or null when any part is unsafe. */
    private class StorageId(val volume: String, val folders: List<String>) {
        companion object {
            fun parse(id: String): StorageId? {
                if (id.length > MAX_ID_LENGTH) return null
                val colon = id.indexOf(':')
                if (colon <= 0) return null
                val volume = id.substring(0, colon)
                if (!SAFE_VOLUME.matches(volume)) return null
                val relative = id.substring(colon + 1)
                val folders = if (relative.isEmpty()) emptyList() else relative.split('/')
                if (!folders.all(::isPlainName)) return null
                return StorageId(volume, folders)
            }

            fun isPlainName(name: String): Boolean {
                if (name.isEmpty() || name.length > MAX_NAME_LENGTH || name == "." || name == "..") return false
                var i = 0
                while (i < name.length) {
                    val ch = name[i]
                    if (ch.isLowSurrogate()) return false
                    if (ch.isHighSurrogate() && (i + 1 >= name.length || !name[i + 1].isLowSurrogate())) return false
                    val point = name.codePointAt(i)
                    if (point == '\\'.code || Character.isISOControl(point) ||
                        Character.getType(point) == Character.FORMAT.toInt()) return false
                    i += Character.charCount(point)
                }
                return true
            }
        }
    }

    /** A storage volume as Android names it: "primary" or a removable volume's ID such as "1234-ABCD". */
    private val SAFE_VOLUME = Regex("""[A-Za-z0-9][A-Za-z0-9-]{0,63}""")
    /** A libretro core name as its published file names spell it. */
    private val CORE_NAME = Regex("""[a-z0-9][a-z0-9_]{0,63}""")
    private val USER_ID = Regex("""0|[1-9][0-9]{0,8}""")
    private const val MAX_ID_LENGTH = 4096
    private const val MAX_NAME_LENGTH = 255

    /** Pure boundary check; no file is accessed, no URI grant is issued and no name is guessed outside the tree. */
    internal fun titleDirectoryId(treeId: String, documentId: String): String? {
        if (RouteFormats.extension(documentId) !in setOf("rpx", "elf")) return null
        val tree = StorageId.parse(treeId) ?: return null
        val game = StorageId.parse(documentId) ?: return null
        if (tree.volume != game.volume || game.folders.size < 3 || game.folders[game.folders.lastIndex - 1] != "code") {
            return null
        }
        val title = game.folders.dropLast(2)
        if (title.isEmpty() || title.size < tree.folders.size || title.take(tree.folders.size) != tree.folders) {
            return null
        }
        return game.volume + ":" + title.joinToString("/")
    }

    /** Lexical containment only; the backing provider and the app's current root grant still control actual reads. */
    internal fun documentInsideTree(treeId: String, documentId: String): Boolean {
        val tree = StorageId.parse(treeId) ?: return false
        val game = StorageId.parse(documentId) ?: return false
        return tree.volume == game.volume && game.folders.size > tree.folders.size &&
            game.folders.take(tree.folders.size) == tree.folders
    }

    private fun titleDirectoryDocument(treeUri: String, documentId: String, document: Uri): Uri? = try {
        val tree = treeUri.toUri()
        if (tree.scheme != "content" || document.scheme != "content" || tree.authority != EXTERNAL_STORAGE ||
            document.authority != tree.authority ||
            DocumentsContract.getDocumentId(document) != documentId) null else {
            titleDirectoryId(DocumentsContract.getTreeDocumentId(tree), documentId)?.let { title ->
                DocumentsContract.buildDocumentUriUsingTree(tree, title)
            }
        }
    } catch (invalid: IllegalArgumentException) { null }

    /** Only a known unpacked PS3 boot-file or `.ps3folder` stub names a title root; arbitrary BIN files do not. */
    internal fun ps3DirectoryId(treeId: String, documentId: String): String? {
        val tree = StorageId.parse(treeId) ?: return null
        val game = StorageId.parse(documentId) ?: return null
        if (tree.volume != game.volume) return null
        val parts = game.folders
        val last = parts.lastOrNull() ?: return null
        val title = when {
            last.endsWith(".ps3folder", ignoreCase = true) -> {
                val folderName = last.dropLast(".ps3folder".length)
                if (!StorageId.isPlainName(folderName)) return null
                parts.dropLast(1) + folderName
            }
            last.equals("EBOOT.BIN", ignoreCase = true) -> {
                val levels = when {
                    parts.size >= 3 &&
                        parts[parts.lastIndex - 2].equals("PS3_GAME", ignoreCase = true) &&
                        parts[parts.lastIndex - 1].equals("USRDIR", ignoreCase = true) -> 3
                    parts.size >= 2 &&
                        parts[parts.lastIndex - 1].equals("USRDIR", ignoreCase = true) -> 2
                    else -> return null
                }
                parts.dropLast(levels)
            }
            else -> return null
        }
        if (title.isEmpty() || title.size < tree.folders.size || title.take(tree.folders.size) != tree.folders) {
            return null
        }
        return game.volume + ":" + title.joinToString("/")
    }

    private fun ps3DirectoryPath(treeUri: String, documentId: String): String? = try {
        val tree = treeUri.toUri()
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        val title = ps3DirectoryId(treeId, documentId)
        if (title == null) null else if (title == treeId) folderPath(tree) else devicePath(tree, title)
    } catch (_: IllegalArgumentException) { null }

    /**
     * Resolves a `.ps3folder` library stub to the real `EBOOT.BIN` inside its sibling unpacked PS3 title directory
     * (supporting both disc `PS3_GAME/USRDIR/EBOOT.BIN` and PSN `USRDIR/EBOOT.BIN` layouts).
     */
    internal fun resolvePs3EbootInTitleDir(titleDir: java.io.File): String? {
        val dirPath = titleDir.toPath()
        if (!java.nio.file.Files.isDirectory(dirPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null
        val canonicalRoot = runCatching { titleDir.canonicalFile }.getOrNull() ?: return null
        val rootPrefix = canonicalRoot.path.trimEnd(java.io.File.separatorChar) + java.io.File.separatorChar
        val layouts = listOf(listOf("PS3_GAME", "USRDIR", "EBOOT.BIN"), listOf("USRDIR", "EBOOT.BIN"))
        for (segments in layouts) {
            var current = titleDir
            var safe = true
            for (index in segments.indices) {
                val expected = segments[index]
                val direct = java.io.File(current, expected)
                val isLast = index == segments.lastIndex
                val matched = if (
                    if (isLast) java.nio.file.Files.isRegularFile(direct.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    else java.nio.file.Files.isDirectory(direct.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                ) {
                    direct
                } else {
                    current.listFiles()?.firstOrNull { child ->
                        child.name.equals(expected, ignoreCase = true) &&
                            if (isLast) java.nio.file.Files.isRegularFile(child.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            else java.nio.file.Files.isDirectory(child.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    }
                }
                if (matched == null) {
                    safe = false
                    break
                }
                current = matched
            }
            if (!safe) continue
            val canonicalLeaf = runCatching { current.canonicalFile }.getOrNull() ?: continue
            if (canonicalLeaf.path.startsWith(rootPrefix)) return canonicalLeaf.path
        }
        return null
    }

    /**
     * Resolves a `.ps3folder` stub to the local `EBOOT.BIN` path off the main thread. Checks direct storage first
     * (rejecting symlinks and out-of-tree paths), with a SAF [DocumentsContract] fallback when scoped storage hides
     * sibling directories from `java.io.File`.
     */
    internal fun resolvePs3EbootPath(context: Context, treeUri: String, documentId: String): String? {
        val dirPath = ps3DirectoryPath(treeUri, documentId) ?: return null
        resolvePs3EbootInTitleDir(java.io.File(dirPath))?.let { return it }
        return resolvePs3EbootViaSaf(context, treeUri, documentId, dirPath)
    }

    private fun resolvePs3EbootViaSaf(context: Context, treeUri: String, documentId: String, dirPath: String): String? =
        try {
            val tree = treeUri.toUri()
            val treeId = DocumentsContract.getTreeDocumentId(tree)
            val titleId = ps3DirectoryId(treeId, documentId) ?: return null
            val candidates = listOf("PS3_GAME/USRDIR/EBOOT.BIN", "USRDIR/EBOOT.BIN")
            val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            for (rel in candidates) {
                val ebootDocId = "$titleId/$rel"
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, ebootDocId)
                val exists = context.contentResolver.query(uri, projection, null, null, null)?.use { it.moveToFirst() }
                    ?: false
                if (exists) return java.io.File(dirPath, rel).path
            }
            null
        } catch (_: RuntimeException) {
            null
        }

    /**
     * The request for one game. The emulator opens in its own task (Doug, 2026-09-27): the Goldenage icon always opens
     * Goldenage however the game is left, and with the launcher role the exit lands on us (INV-177). Read permission is
     * granted for this one file only. Null when the route cannot use this game location, and
     * for RetroArch when [corePath] is not the actual verified core file for that package and core (baseline 280,
     * INV-377): a core is never named by a guessed path.
     */
    // The config path names RetroArch's own config file, as its documented launch interface requires; it is RetroArch's
    // storage, not ours, so Context.getFilesDir() cannot express it.
    @SuppressLint("SdCardPath")
    fun intent(route: EmulatorRoute, treeUri: String, documentId: String, document: Uri, corePath: String? = null,
        storeId: String? = null, gameCode: String? = null, retroArchDocument: Boolean = false,
        nativeTarget: String? = null, namedDocument: Uri? = null,
        convertedJava: ConvertedJavaGames.Target? = null, nativeGameName: String? = null,
        system: String? = null, ps3EbootPath: String? = null): Intent? {
        if (system != null && system !in route.systems) return null
        val base = Intent().setClassName(route.packageName, route.activity)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val requiredExtension = (route.handoff as? Handoff.ViewData)?.requiredExtension
        if (requiredExtension != null && RouteFormats.extension(documentId) != requiredExtension) return null
        if ((route.handoff as? Handoff.ViewData)?.clearTask == true) {
            base.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return when (val handoff = route.handoff) {
            is Handoff.ViewData -> if (handoff.path) {
                val file = if (route.id == "armsx3.eboot" && RouteFormats.extension(documentId) == "ps3folder") {
                    ps3EbootPath ?: return null
                } else {
                    devicePath(treeUri.toUri(), documentId) ?: return null
                }
                val value = if (handoff.bare) file.toUri() else Uri.fromFile(java.io.File(file))
                base.setAction(handoff.action).setData(value).apply {
                    handoff.systemExtra?.let { extra ->
                        system?.let { putExtra(extra, handoff.systemNames[it] ?: it) }
                    }
                }
            } else {
                val directory = handoff.titleDirectory && RouteFormats.extension(documentId) in setOf("rpx", "elf")
                val selected = when {
                    directory -> titleDirectoryDocument(treeUri, documentId, document) ?: return null
                    handoff.namedDocument -> namedDocument?.takeIf {
                        NamedGameDocuments.resolve(BuildConfig.APPLICATION_ID, it)
                            ?.document == document
                    } ?: return null
                    else -> document
                }
                val mime = if (directory) DocumentsContract.Document.MIME_TYPE_DIR else handoff.mimeType
                base.setAction(handoff.action).setDataAndType(selected, mime).apply {
                    if (handoff.clipData) clipData = ClipData.newRawUri("", selected)
                    handoff.systemExtra?.let { extra ->
                        system?.let { putExtra(extra, handoff.systemNames[it] ?: it) }
                    }
                }
            }
            is Handoff.ExtraLink -> {
                val named = when {
                    handoff.ps3Directory -> ps3DirectoryPath(treeUri, documentId) ?: return null
                    handoff.path -> devicePath(treeUri.toUri(), documentId) ?: return null
                    else -> document.toString()
                }
                base.setAction(handoff.action).apply {
                    if (handoff.clearTask) addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    handoff.category?.let(::addCategory)
                    putExtra(handoff.extra, named)
                    handoff.gameCodeExtra?.let { extra -> gameCode?.let { putExtra(extra, it) } }
                    handoff.booleans.forEach { (key, value) -> putExtra(key, value) }
                    handoff.integers.forEach { (key, value) -> putExtra(key, value) }
                    handoff.systemExtra?.let { extra ->
                        system?.let { putExtra(extra, handoff.systemNames[it] ?: it) }
                    }
                    if (!handoff.path) clipData = ClipData.newRawUri("", document)
                }
            }
            is Handoff.StoreId -> {
                val id = storeId?.takeIf { StoreIds.valid(it) } ?: return null
                val source = handoff.sourceExtra?.let { extra ->
                    extra to (handoff.sources[RouteFormats.extension(documentId)] ?: return null)
                }
                base.setAction(handoff.action).apply {
                    source?.let { (extra, value) -> putExtra(extra, value) }
                    for (extra in listOf(handoff.idExtra) + handoff.alsoIn) {
                        if (handoff.asInt) putExtra(extra, id.toInt()) else putExtra(extra, id)
                    }
                    handoff.booleans.forEach { (key, value) -> putExtra(key, value) }
                }
            }
            is Handoff.TitleId -> {
                val id = TITLE_ID.find(documentId.substringAfterLast('/'))?.value ?: return null
                base.setAction("LAUNCH_$id").putExtra(handoff.extra, id).putExtra(handoff.parameters, arrayOf("-r", id))
            }
            Handoff.ConvertedJavaDirectory -> {
                val target = convertedJava?.takeIf { it.packageName == route.packageName &&
                    it.packageName in ConvertedJavaGames.PACKAGES && it.original == document } ?: return null
                if (RouteFormats.extension(documentId) != "jar") return null
                val path = ConvertedJavaGames.nativePath(target.tree, target.directoryId) ?: return null
                base.setAction(Intent.ACTION_VIEW).setData(path.toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra("midletName", (nativeGameName ?: documentId.substringAfterLast('/')).take(256))
            }
            Handoff.PandaLibraryTarget -> {
                val id = nativeTarget?.takeIf(PandaLibrary::validId) ?: return null
                base.setAction(Intent.ACTION_VIEW).setData(Uri.Builder().scheme("pandroid-game").authority(id).build())
            }
            Handoff.ScummVmTarget -> {
                if (RouteFormats.extension(documentId) !in setOf("scummvm", "svm")) return null
                val id = nativeTarget?.takeIf(ScummVmTargets::valid) ?: return null
                base.setAction(Intent.ACTION_MAIN).setData(Uri.fromParts("scummvm", id, null))
            }
            is Handoff.RetroArchCore -> {
                val core = corePath?.takeIf { isRetroArchCorePath(it, route.packageName, handoff.core) } ?: return null
                // A reviewed Play build can read a single Android document with a file-only grant. Multi-file
                // formats keep their existing device path so a cue sheet or playlist can resolve its other files.
                val extension = RouteFormats.extension(documentId)
                val useDocument = retroArchDocument && extension != null && extension !in NAMES_OTHER_FILES
                val rom = if (useDocument) {
                    if (document.scheme != "content") return null
                    base.clipData = ClipData.newRawUri("", document)
                    document.toString()
                } else devicePath(treeUri.toUri(), documentId) ?: return null
                base.setAction(Intent.ACTION_MAIN)
                    .putExtra("ROM", rom)
                    .putExtra("LIBRETRO", core)
                    .putExtra("CONFIGFILE", "${Environment.getExternalStorageDirectory().path}/Android/data/" +
                        "${route.packageName}/files/retroarch.cfg")
            }
        }
    }

    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    /** A PlayStation Vita title ID: four capital letters and five digits, such as PCSE00120. */
    private val TITLE_ID = Regex("\\b[A-Z]{4}[0-9]{5}\\b")
}
