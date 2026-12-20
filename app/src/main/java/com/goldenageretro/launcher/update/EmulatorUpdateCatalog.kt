/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.JsonException
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Failure
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.io.ByteArrayOutputStream

/** Distribution channel of an emulator release entry. */
enum class EmulatorInstallChannel { DIRECT_GITHUB_APK, GOOGLE_PLAY_ONLY }

/** One verified official upstream emulator catalog entry (INV-916, INV-918). */
data class EmulatorReleaseEntry(
    val id: String,
    val label: String,
    val packageName: String,
    val systemsSummary: String,
    val starterPack: Boolean,
    val channel: EmulatorInstallChannel,
    val releaseApiUrl: String?,
    val officialPageUrl: String,
    val obtainiumSourceUrl: String? = null,
    val obtainiumApkFilter: String = "",
    val obtainiumIncludePrereleases: Boolean = false,
    val assetSuffix: String = ".apk",
    val supportedAbis: Set<String> = setOf("arm64-v8a", "x86_64"),
    val directCertSha256Allowlist: Set<String>,
    val playStoreCertSha256Allowlist: Set<String> = emptySet(),
)

/** Cached upstream version check result (read from local cache at launch; never blocks offline, INV-918). */
data class CachedEmulatorRelease(
    val packageName: String,
    val latestVersionName: String,
    val latestVersionCode: Long,
    val downloadUrl: String,
    val etag: String?,
    val checkedAtMs: Long,
)

/** Outcome of a conditional GitHub Release feed check (INV-918). */
internal sealed interface GithubReleaseFetchResult {
    data class Found(val release: CachedEmulatorRelease) : GithubReleaseFetchResult
    data object NotModified : GithubReleaseFetchResult
    data object RateLimited : GithubReleaseFetchResult
    data class Unavailable(val reason: String) : GithubReleaseFetchResult
}

/** HTTP 304 confirms the cached feed. It says nothing about the version installed on this device. */
internal fun GithubReleaseFetchResult.confirmedRelease(cached: CachedEmulatorRelease?): CachedEmulatorRelease? =
    when (this) {
        is GithubReleaseFetchResult.Found -> release
        GithubReleaseFetchResult.NotModified -> cached
        GithubReleaseFetchResult.RateLimited, is GithubReleaseFetchResult.Unavailable -> null
    }

internal fun CachedEmulatorRelease.isNewerThan(installedVersion: String): Boolean =
    EmulatorUpdateCatalog.compareVersionStrings(latestVersionName, installedVersion) > 0

/** Report success only after Android actually accepted the external action. */
internal fun tryOpenUpdateLink(open: () -> Unit): Boolean = try {
    open()
    true
} catch (_: RuntimeException) {
    false
}

/** Admission decision before any emulator APK download or PackageInstaller session (INV-916). */
sealed interface EmulatorUpdateDecision {
    data class AllowDirectInstall(val isUpgrade: Boolean) : EmulatorUpdateDecision
    data class ManagedByGooglePlay(val playStoreUri: String) : EmulatorUpdateDecision
    data class UnsupportedAbi(val requiredAbis: Set<String>) : EmulatorUpdateDecision
    data class UntrustedSigner(val reason: String) : EmulatorUpdateDecision
}

/**
 * Clean-room official upstream catalog and strict signing-certificate admission guard (INV-916, INV-918).
 *
 * Pinning both direct official release certs and Google Play App Signing certs prevents cross-signed
 * INSTALL_FAILED_UPDATE_INCOMPATIBLE errors and protects user saves (Design Rule #6).
 */
internal object EmulatorUpdateCatalog {
    private const val MAX_JSON_BYTES = 512 * 1024

    /**
     * Community-consensus #1 emulator per platform family (INV-ONB-20). Shown in the top Recommended
     * section of Get more emulators (filtered to scanned platforms) so users can tap straight down
     * Install -> Install -> Install without wading through duplicate forks.
     */
    val RECOMMENDED_IDS: Set<String> = setOf(
        "retroarch",
        "dolphin",
        "ppsspp",
        "flycast",
        "melonds",
        "nethersx2",
        "azahar",
        "hakux",
        "vita3k",
        "cemu",
        "aps3e",
        "eden",
        "duckstation",
        "mupen64plus_fz",
        "scummvm",
    )

    private fun gh(
        id: String,
        label: String,
        pkg: String,
        systems: String,
        repo: String,
        abis: Set<String> = setOf("arm64-v8a"),
        certs: Set<String> = emptySet(),
        prerelease: Boolean = false,
        apkFilter: String = "",
    ) = EmulatorReleaseEntry(
        id = id,
        label = label,
        packageName = pkg,
        systemsSummary = systems,
        starterPack = false,
        channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
        releaseApiUrl = if (prerelease) {
            "https://api.github.com/repos/$repo/releases?per_page=1"
        } else {
            "https://api.github.com/repos/$repo/releases/latest"
        },
        officialPageUrl = "https://github.com/$repo/releases",
        obtainiumSourceUrl = "https://github.com/$repo",
        obtainiumApkFilter = apkFilter,
        obtainiumIncludePrereleases = prerelease,
        supportedAbis = abis,
        directCertSha256Allowlist = certs,
    )

    private fun play(
        id: String,
        label: String,
        pkg: String,
        systems: String,
        certs: Set<String> = emptySet(),
        abis: Set<String> = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
    ) = EmulatorReleaseEntry(
        id = id,
        label = label,
        packageName = pkg,
        systemsSummary = systems,
        starterPack = false,
        channel = EmulatorInstallChannel.GOOGLE_PLAY_ONLY,
        releaseApiUrl = null,
        officialPageUrl = "https://play.google.com/store/apps/details?id=$pkg",
        supportedAbis = abis,
        directCertSha256Allowlist = certs,
    )

    private fun site(
        id: String,
        label: String,
        pkg: String,
        systems: String,
        pageUrl: String,
        releaseApiUrl: String? = null,
        obtainiumUrl: String? = null,
        starter: Boolean = false,
        abis: Set<String> = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
        certs: Set<String> = emptySet(),
        playCerts: Set<String> = emptySet(),
        apkFilter: String = "",
        prereleases: Boolean = false,
    ) = EmulatorReleaseEntry(
        id = id,
        label = label,
        packageName = pkg,
        systemsSummary = systems,
        starterPack = starter,
        channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
        releaseApiUrl = releaseApiUrl,
        officialPageUrl = pageUrl,
        obtainiumSourceUrl = obtainiumUrl,
        obtainiumApkFilter = apkFilter,
        obtainiumIncludePrereleases = prereleases,
        supportedAbis = abis,
        directCertSha256Allowlist = certs,
        playStoreCertSha256Allowlist = playCerts,
    )

    val ENTRIES: List<EmulatorReleaseEntry> = listOf(
        // Core official direct-feed starters (INV-916, INV-ONB-19: dynamic latest APK + pinned official cert)
        site(
            id = "retroarch", label = "RetroArch (64-bit)", pkg = "com.retroarch.aarch64",
            systems = "40+ classic consoles & handhelds",
            pageUrl = "https://www.retroarch.com/?page=platforms",
            releaseApiUrl = "https://buildbot.libretro.com/stable/",
            starter = true,
            abis = setOf("arm64-v8a", "x86_64"),
            certs = setOf("d7a5eab30902c9b2775af6fb4eac2d294a64634fb47dd1382bc3ac5bf669982e"),
        ),
        site(
            id = "dolphin", label = "Dolphin Emulator", pkg = "org.dolphinemu.dolphinemu",
            systems = "GameCube & Wii",
            pageUrl = "https://dolphin-emu.org/download/",
            releaseApiUrl = "https://dolphin-emu.org/update/latest/beta/",
            starter = true,
            abis = setOf("arm64-v8a", "x86_64"),
            certs = setOf("8e7556d64ce8f7f15e36c4b3380aab0e326431146f9b26d2adee35326951fcab"),
            playCerts = setOf("172913e46bd3a8d8f135c60fe18af1f62d72e0e5bedeff3f7a5d3b3c1705a6d5"),
        ),
        site(
            id = "ppsspp", label = "PPSSPP", pkg = "org.ppsspp.ppsspp",
            systems = "PlayStation Portable",
            pageUrl = "https://www.ppsspp.org/download/",
            releaseApiUrl = "https://www.ppsspp.org/download/",
            starter = true,
            certs = setOf("c5342629df16762391907b3297aad122b4c1a8a9e608dfb94217a08e3bbf13a2"),
        ),
        // Direct verified GitHub APK releases (1-tap cert-pinned Install + Obtainium)
        gh(
            id = "azahar", label = "Azahar", pkg = "org.azahar_emu.azahar",
            systems = "Nintendo 3DS", repo = "azahar-emu/azahar",
            abis = setOf("arm64-v8a", "x86_64"),
            certs = setOf("5ba2563e0d13fae2aba067d1c230cd1c863a93005c10d648ce5b331792aa0af1"),
            apkFilter = "vanilla",
        ),
        // Debug-signed upstream releases route safely to Official Site / Obtainium (INV-916: never pin debug keys).
        site(
            id = "azaharplus", label = "+AzaharPlus+", pkg = "io.github.azaharplus.android",
            systems = "Nintendo 3DS", pageUrl = "https://github.com/AzaharPlus/AzaharPlus/releases",
            obtainiumUrl = "https://github.com/AzaharPlus/AzaharPlus",
            abis = setOf("arm64-v8a"),
            apkFilter = "coexists",
            prereleases = true,
        ),
        gh(
            id = "borked3ds", label = "Borked3DS", pkg = "io.github.borked3ds.android",
            systems = "Nintendo 3DS", repo = "Borked3DS/Borked3DS",
            certs = setOf("1f4cd0bd74bc775dc49f51ef2e289ca4718ae2deeaa3e4f14ff952fdeebc6b10"),
        ),
        gh(
            id = "flycast", label = "Flycast", pkg = "com.flycast.emulator",
            systems = "Dreamcast / Naomi / Atomiswave", repo = "flyinghead/flycast",
            abis = setOf("arm64-v8a", "x86_64"),
            certs = setOf("0774794c54c7e463004754e2caba432a2057d917e64c5e24460606a7471b1395"),
        ),
        gh(
            id = "melonds", label = "melonDS", pkg = "me.magnum.melonds",
            systems = "Nintendo DS", repo = "rafaelvcaetano/melonDS-android",
            abis = setOf("arm64-v8a", "x86_64"),
            certs = setOf("0493bb8749289f0304cc868489dd68b930c19ccc4dce2da876bfe6b9bdbabebc"),
        ),
        gh(
            id = "cemu", label = "Cemu Android", pkg = "info.cemu.cemu",
            systems = "Wii U", repo = "SSimco/Cemu",
            certs = setOf("55d41ffc6b197c77958372301f529ca231ecd5b22bc83564de42087f4bcadb33"),
        ),
        gh(
            id = "vita3k", label = "Vita3K", pkg = "org.vita3k.emulator",
            systems = "PlayStation Vita", repo = "Vita3K/Vita3K-Android",
            certs = setOf("eadeff93b5fb0317051111f77d56abbaa0e6716cc847969926aa36dac4beb202"),
        ),
        gh(
            id = "joey64", label = "Joey64", pkg = "com.joeysretro.joey64",
            systems = "Nintendo 64 / 64DD", repo = "JoeysRetroHandhelds/Joey64",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
            certs = setOf("0defa68321fa580a1436342042fcdbaa9797593f352081b3112b6a728c308df0"),
        ),
        gh(
            id = "gopher64", label = "Gopher64", pkg = "io.github.gopher64.gopher64",
            systems = "Nintendo 64", repo = "gopher64/gopher64",
            certs = setOf("20d8b6128cdf5fd89619cdd6c0a090244d99ebe976a3e4d85aa717ddaca4f64a"),
        ),
        gh(
            id = "aps3e", label = "aPS3e", pkg = "aenu.aps3e",
            systems = "PlayStation 3", repo = "aenu1/aps3e",
            certs = setOf("7acaebec9e121cf269d2654a40423463456dd3bde8219a4d1359bf38138690ca"),
        ),
        gh(
            id = "nethersx2", label = "NetherSX2", pkg = "xyz.aethersx2.android",
            systems = "PlayStation 2", repo = "Trixarian/NetherSX2-patch",
            certs = setOf("9bf3772a94603282fb13c64ea8771d66817382f6aca9923e8a178e7219340296"),
        ),
        site(
            id = "armsx1", label = "ARMSX1", pkg = "com.nanodata.armsx",
            systems = "PlayStation 1", pageUrl = "https://github.com/ARMSX2/ARMSX1/releases",
            obtainiumUrl = "https://github.com/ARMSX2/ARMSX1",
            abis = setOf("arm64-v8a"),
        ),
        gh(
            id = "armsx2", label = "ARMSX2", pkg = "com.armsx2",
            systems = "PlayStation 2", repo = "ARMSX2/ARMSX2",
            certs = setOf("df91c9ce39d3f53c9bab5f2c1e0820e761800c93f1805305b87e87486d244d5a"),
            apkFilter = "sdk33",
        ),
        site(
            id = "armsx3", label = "ARMSX3", pkg = "com.armsx3",
            systems = "PlayStation 3", pageUrl = "https://github.com/ARMSX2/ARMSX3/releases",
            obtainiumUrl = "https://github.com/ARMSX2/ARMSX3",
            abis = setOf("arm64-v8a"),
        ),
        gh(
            id = "lemuroid", label = "Lemuroid", pkg = "com.swordfish.lemuroid",
            systems = "Multi-system retro launcher", repo = "Swordfish90/Lemuroid",
            abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            certs = setOf("4fa1cb59ea4d8ca8555315eba215205f667975ba8985bbe736904f21bfebbeaf"),
        ),
        gh(
            id = "skyemu", label = "SkyEmu", pkg = "com.sky.SkyEmu",
            systems = "GB / GBC / GBA / Nintendo DS", repo = "skylersaleh/SkyEmu",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
            certs = setOf("15c1f0e5ecdf7893e9cb1a4a9a7d62b72f4e91eef7b302de6f9f8666ee17f0a2"),
        ),
        site(
            id = "mame4droid2024", label = "MAME4droid Current", pkg = "com.seleuco.mame4d2024",
            systems = "Arcade (MAME)", pageUrl = "https://github.com/seleuco/MAME4droid-Current/releases",
            obtainiumUrl = "https://github.com/seleuco/MAME4droid-Current",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
        ),
        site(
            id = "keisho", label = "Keisho", pkg = "io.github.keisho_emu.keisho",
            systems = "Sega Model 2 & Model 3", pageUrl = "https://github.com/keisho-emu/keisho/releases",
            obtainiumUrl = "https://github.com/keisho-emu/keisho",
            abis = setOf("arm64-v8a"),
        ),
        site(
            id = "zaxnes", label = "Zaxnes", pkg = "io.github.nixxou.zaxnes",
            systems = "NES", pageUrl = "https://github.com/nixxou/zaxnes/releases",
            obtainiumUrl = "https://github.com/nixxou/zaxnes",
            abis = setOf("arm64-v8a"),
        ),
        gh(
            id = "hakux", label = "hakuX", pkg = "com.rfandango.haku_x",
            systems = "Original Xbox", repo = "rfandango/hakuX",
            certs = setOf("c4a350d5ce0d9183868eb4f91afc2a78275f93c4ef7817ed42cae0f316ca6828"),
        ),
        gh(
            id = "gamenative", label = "GameNative", pkg = "app.gamenative",
            systems = "PC / Steam Windows games", repo = "utkarshdalal/GameNative",
            certs = setOf("84f18931feba0334b66e5d1fc94a3f396a77f2b384c4a5da90ec76c59cb629de"),
        ),
        gh(
            id = "j2meloader", label = "J2ME Loader", pkg = "ru.playsoftware.j2meloader",
            systems = "Java ME (J2ME)", repo = "nikita36078/J2ME-Loader",
            abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            certs = setOf("de1bd54dfc5a8b856c4e82486dfb0c9857427b8f918f2a35d029d5bf569af79c"),
        ),
        gh(
            id = "jlmod", label = "JL-Mod", pkg = "ru.woesss.j2meloader",
            systems = "Java ME (J2ME)", repo = "woesss/JL-Mod",
            abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            certs = setOf("197257390fd08c4166cd992494913f0da905387d541175a087dc17d0a86c304e"),
            apkFilter = "arm64",
        ),
        gh(
            id = "eka2l1", label = "EKA2L1", pkg = "com.github.eka2l1",
            systems = "Symbian / N-Gage", repo = "EKA2L1/EKA2L1",
            certs = setOf("de1bd54dfc5a8b856c4e82486dfb0c9857427b8f918f2a35d029d5bf569af79c"),
        ),
        site(
            id = "ruffle", label = "Ruffle Android", pkg = "rs.ruffle",
            systems = "Adobe Flash (.swf)", pageUrl = "https://github.com/ruffle-rs/ruffle-android/releases",
            obtainiumUrl = "https://github.com/ruffle-rs/ruffle-android",
            abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
        ),
        gh(
            id = "tic80", label = "TIC-80", pkg = "com.nesbox.tic",
            systems = "TIC-80 Fantasy Computer", repo = "nesbox/TIC-80",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
            certs = setOf("05c4629ef97c2a7a65925d37e4a39c80ad95173c98ea2652b2bafc8705ae13bb"),
        ),
        site(
            id = "uae4arm", label = "Uae4arm", pkg = "atua.anddev.uae4arm",
            systems = "Commodore Amiga", pageUrl = "https://github.com/lubomyr/uae4arm/releases",
            obtainiumUrl = "https://github.com/lubomyr/uae4arm",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
        ),
        // Verified official project download sites
        site(
            id = "eden", label = "Eden", pkg = "dev.eden.eden_emulator",
            systems = "Nintendo Switch", pageUrl = "https://eden-emu.dev/downloads/",
            abis = setOf("arm64-v8a"),
        ),
        site(
            id = "scummvm", label = "ScummVM", pkg = "org.scummvm.scummvm",
            systems = "ScummVM Adventure Games", pageUrl = "https://www.scummvm.org/downloads/",
        ),
        site(
            id = "play_ps2", label = "Play!", pkg = "com.virtualapplications.play",
            systems = "PlayStation 2", pageUrl = "https://purei.org/downloads.php",
        ),
        site(
            id = "amiberry", label = "Amiberry", pkg = "com.blitterstudio.amiberry",
            systems = "Commodore Amiga", pageUrl = "https://github.com/BlitterStudio/amiberry/releases",
            obtainiumUrl = "https://github.com/BlitterStudio/amiberry",
        ),
        site(
            id = "panda3ds", label = "Panda3DS", pkg = "com.panda3ds.pandroid",
            systems = "Nintendo 3DS", pageUrl = "https://github.com/wheremyfoodat/Panda3DS/releases",
            obtainiumUrl = "https://github.com/wheremyfoodat/Panda3DS",
            abis = setOf("arm64-v8a"),
        ),
        site(
            id = "noods", label = "NooDS", pkg = "com.hydra.noods",
            systems = "Nintendo DS & GBA", pageUrl = "https://github.com/Hydr8gon/NooDS/releases",
            obtainiumUrl = "https://github.com/Hydr8gon/NooDS",
        ),
        site(
            id = "citra_mmj", label = "Citra MMJ", pkg = "org.citra.emu",
            systems = "Nintendo 3DS", pageUrl = "https://github.com/weihuoya/citra/releases",
            obtainiumUrl = "https://github.com/weihuoya/citra",
            abis = setOf("arm64-v8a"),
        ),
        // Live-verified Google Play emulators supported by GoldenAge Retro
        play(
            id = "duckstation", label = "DuckStation", pkg = "com.github.stenzek.duckstation",
            systems = "PlayStation 1",
            certs = setOf("a6357957d296b3b03edeb62da317cb347ecde63b6577977ffcbfe0d9a6975450"),
            abis = setOf("arm64-v8a", "x86_64"),
        ),
        play("mupen64plus_fz", "Mupen64Plus FZ", "org.mupen64plusae.v3.fzurita", "Nintendo 64"),
        play("redream", "Redream", "io.recompiled.redream", "Sega Dreamcast"),
        play("yabasanshiro2", "Yaba Sanshiro 2 Pro", "org.devmiyax.yabasanshioro2.pro", "Sega Saturn"),
        play("mame4droid_139", "MAME4droid (0.139u1)", "com.seleuco.mame4droid", "Arcade (MAME 0.139u1)"),
        play("snes9x_ex", "Snes9x EX+", "com.explusalpha.Snes9xPlus", "Super Nintendo (SNES)"),
        play("nes_emu", "NES.emu", "com.explusalpha.NesEmu", "NES / Famicom Disk System"),
        play("gba_emu", "GBA.emu", "com.explusalpha.GbaEmu", "Game Boy Advance"),
        play("gbc_emu", "GBC.emu", "com.explusalpha.GbcEmu", "Game Boy / Game Boy Color"),
        play("md_emu", "MD.emu", "com.explusalpha.MdEmu", "Genesis / Master System / Game Gear / Sega CD"),
        play("a2600_emu", "2600.emu", "com.explusalpha.A2600Emu", "Atari 2600"),
        play("c64_emu", "C64.emu", "com.explusalpha.C64Emu", "Commodore 64"),
        play("lynx_emu", "Lynx.emu", "com.explusalpha.LynxEmu", "Atari Lynx"),
        play("pce_emu", "PCE.emu", "com.PceEmu", "PC Engine / TurboGrafx-16"),
        play("saturn_emu", "Saturn.emu", "com.explusalpha.SaturnEmu", "Sega Saturn"),
        play("neo_emu", "NEO.emu", "com.explusalpha.NeoEmu", "Neo Geo"),
        play("msx_emu", "MSX.emu", "com.explusalpha.MsxEmu", "MSX / ColecoVision"),
        play("ngp_emu", "NGP.emu", "com.explusalpha.NgpEmu", "Neo Geo Pocket / Color"),
        play("swan_emu", "Swan.emu", "com.explusalpha.SwanEmu", "WonderSwan / Color"),
        play("pizzaboy_a", "Pizza Boy A Basic", "it.dbtecno.pizzaboygba", "Game Boy Advance"),
        play("pizzaboy_c", "Pizza Boy C Basic", "it.dbtecno.pizzaboy", "Game Boy / Game Boy Color"),
        play("pizzaboy_sc", "Pizza Boy SC Basic", "it.dbtecno.pizzaboyscbasic", "Genesis / Master System / Game Gear"),
        play("myboy", "My Boy! Free", "com.fastemulator.gbafree", "Game Boy Advance"),
        play("myoldboy", "My OldBoy! Free", "com.fastemulator.gbcfree", "Game Boy / Game Boy Color"),
        play("emubox", "EmuBox", "com.emulator.box.aio", "SNES / PlayStation / GBA / DS"),
        play("super64", "Super64 Plus", "org.mupen64plusae.super64bit.free", "Nintendo 64"),
        play("colem", "ColEm", "com.fms.colem", "ColecoVision"),
        play("fmsx", "fMSX", "com.fms.fmsx", "MSX"),
        play("speccy", "Speccy", "com.fms.speccy", "ZX Spectrum"),
        play("swfplayer", "SWF Player Free", "com.issess.flashplayer", "Adobe Flash (.swf)"),
    )

    fun entryForPackage(packageName: String): EmulatorReleaseEntry? =
        ENTRIES.firstOrNull { it.packageName == packageName }

    /**
     * Evaluates whether an emulator may be installed or updated directly via Android PackageInstaller (INV-916).
     * Never allows cross-signed updates against Google Play-signed installs, and never allows ABI-incompatible APKs.
     */
    fun evaluateAdmission(
        entry: EmulatorReleaseEntry,
        deviceAbis: Set<String>,
        installedCertSha256: String?,
        candidateCertSha256: String?,
    ): EmulatorUpdateDecision {
        if (deviceAbis.intersect(entry.supportedAbis).isEmpty()) {
            return EmulatorUpdateDecision.UnsupportedAbi(entry.supportedAbis)
        }
        val playUri = "https://play.google.com/store/apps/details?id=${entry.packageName}"
        if (entry.channel == EmulatorInstallChannel.GOOGLE_PLAY_ONLY) {
            return EmulatorUpdateDecision.ManagedByGooglePlay(playUri)
        }
        val normInstalled = installedCertSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (normInstalled != null && normInstalled in entry.playStoreCertSha256Allowlist) {
            return EmulatorUpdateDecision.ManagedByGooglePlay(playUri)
        }
        val normCandidate = candidateCertSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (entry.directCertSha256Allowlist.isEmpty()) {
            return EmulatorUpdateDecision.UntrustedSigner(
                "No pinned official signing certificate configured; install from official page"
            )
        }
        if (normCandidate == null) {
            return EmulatorUpdateDecision.UntrustedSigner("Missing verified APK signing certificate")
        }
        val normalizedAllowlist = entry.directCertSha256Allowlist.map { it.trim().lowercase() }.toSet()
        if (normCandidate !in normalizedAllowlist) {
            return EmulatorUpdateDecision.UntrustedSigner("APK certificate not in official allowlist")
        }
        if (normInstalled != null && normCandidate != normInstalled) {
            return EmulatorUpdateDecision.UntrustedSigner(
                "APK certificate differs from installed app; refusing cross-signed update"
            )
        }
        return EmulatorUpdateDecision.AllowDirectInstall(isUpgrade = normInstalled != null)
    }

    private val https = BoundedHttps()
    private val DIRECT_FEED_HOSTS = setOf(
        ReleaseFeed.API_HOST,
        "buildbot.libretro.com",
        "dolphin-emu.org",
        "www.ppsspp.org",
    )
    private val RETROARCH_STABLE_DIR = Regex("""href=["']/?stable/(\d+(?:\.\d+){1,3})/["']""", RegexOption.IGNORE_CASE)
    private val PPSSPP_APK_LINK = Regex(
        """https://www\.ppsspp\.org/files/(\d+(?:_\d+){1,3})/ppsspp\.apk""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Conditional HTTPS official release check using `If-None-Match` (304 Not Modified does not consume
     * GitHub's unauthenticated rate limit, INV-918), routed through [BoundedHttps] for public-IP DNS
     * pinning and explicit TLS 1.2/1.3 enforcement (DEF-08, INV-ONB-19).
     */
    fun fetchLatestGithubReleaseStatus(
        entry: EmulatorReleaseEntry,
        previousEtag: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): GithubReleaseFetchResult {
        val urlText = entry.releaseApiUrl ?: return GithubReleaseFetchResult.Unavailable("No direct release feed")
        val target = HttpsTarget.parse(urlText)?.takeIf {
            it.port == 443 && it.host.lowercase() in DIRECT_FEED_HOSTS
        } ?: return GithubReleaseFetchResult.Unavailable("Untrusted release feed host")
        val etagHeader = previousEtag?.trim()?.takeIf { it.isNotEmpty() }?.let { "If-None-Match" to it }
        val request = HttpsRequest(
            target = target,
            role = BodyRole.Api,
            userAgent = "GoldenageRetro-UpdateCheck",
            header = etagHeader,
        )
        val body = ByteArrayOutputStream()
        return when (val result = https.download(request, MAX_JSON_BYTES.toLong()) { chunk, count ->
            body.write(chunk, 0, count)
        }) {
            is HttpsResult.Answered -> when (result.status) {
                304 -> GithubReleaseFetchResult.NotModified
                403, 429 -> GithubReleaseFetchResult.RateLimited
                200 -> {
                    val text = String(body.toByteArray(), Charsets.UTF_8)
                    val etag = result.header("etag")
                    val parsed = parseDirectReleaseFeed(target.host.lowercase(), entry, text, etag, nowMs)
                    if (parsed != null) GithubReleaseFetchResult.Found(parsed)
                    else GithubReleaseFetchResult.Unavailable("No compatible Android APK in latest release")
                }
                else -> GithubReleaseFetchResult.Unavailable("Release host returned HTTP ${result.status}")
            }
            is HttpsResult.Throttled, is HttpsResult.Paused -> GithubReleaseFetchResult.RateLimited
            is HttpsResult.Redirected -> GithubReleaseFetchResult.Unavailable("Unexpected redirect from release feed")
            is HttpsResult.Refused -> GithubReleaseFetchResult.Unavailable("Untrusted release feed destination")
            is HttpsResult.Failed -> when (result.failure) {
                Failure.TooLarge -> GithubReleaseFetchResult.Unavailable("Release metadata exceeded size limit")
                else -> GithubReleaseFetchResult.Unavailable("Network error while checking release")
            }
        }
    }

    private fun parseDirectReleaseFeed(
        host: String,
        entry: EmulatorReleaseEntry,
        text: String,
        etag: String?,
        nowMs: Long,
    ): CachedEmulatorRelease? = when (host) {
        ReleaseFeed.API_HOST -> parseGithubReleaseJson(entry, text, etag, nowMs)
        "buildbot.libretro.com" -> parseRetroArchStableIndex(entry, text, etag, nowMs)
        "dolphin-emu.org" -> parseDolphinUpdateJson(entry, text, etag, nowMs)
        "www.ppsspp.org" -> parsePpssppDownloadHtml(entry, text, etag, nowMs)
        else -> null
    }

    /** Resolves the highest official RetroArch stable 64-bit Android APK from Libretro's stable index (INV-ONB-19). */
    internal fun parseRetroArchStableIndex(
        entry: EmulatorReleaseEntry,
        html: String,
        etag: String?,
        nowMs: Long,
    ): CachedEmulatorRelease? {
        val latest = RETROARCH_STABLE_DIR.findAll(html)
            .map { it.groupValues[1] }
            .distinct()
            .maxWithOrNull { a, b -> compareVersionStrings(a, b) }
            ?: return null
        val url = "https://buildbot.libretro.com/stable/$latest/android/RetroArch_aarch64.apk"
        return CachedEmulatorRelease(
            packageName = entry.packageName,
            latestVersionName = latest,
            latestVersionCode = extractNumericVersionKey(latest),
            downloadUrl = url,
            etag = etag,
            checkedAtMs = nowMs,
        )
    }

    /** Resolves the latest official Dolphin Android APK from dolphin-emu.org's JSON update feed (INV-ONB-19). */
    internal fun parseDolphinUpdateJson(
        entry: EmulatorReleaseEntry,
        jsonText: String,
        etag: String?,
        nowMs: Long,
    ): CachedEmulatorRelease? {
        val root = try {
            Json.parse(jsonText.trim(), 6) as? Map<*, *> ?: return null
        } catch (_: JsonException) {
            return null
        }
        val rev = (root["shortrev"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val artifacts = root["artifacts"] as? List<*> ?: return null
        var apkUrl: String? = null
        for (rawItem in artifacts) {
            val item = rawItem as? Map<*, *> ?: continue
            val system = (item["system"] as? String)?.trim().orEmpty()
            val url = (item["url"] as? String)?.trim().orEmpty()
            if (system.equals("Android", ignoreCase = true) &&
                url.startsWith("https://dl.dolphin-emu.org/", ignoreCase = true) &&
                url.endsWith(".apk", ignoreCase = true)
            ) {
                apkUrl = url
                break
            }
        }
        val finalUrl = apkUrl ?: return null
        return CachedEmulatorRelease(
            packageName = entry.packageName,
            latestVersionName = rev,
            latestVersionCode = extractNumericVersionKey(rev),
            downloadUrl = finalUrl,
            etag = etag,
            checkedAtMs = nowMs,
        )
    }

    /** Resolves the latest official non-VR PPSSPP Android APK from ppsspp.org/download/ (INV-ONB-19). */
    internal fun parsePpssppDownloadHtml(
        entry: EmulatorReleaseEntry,
        html: String,
        etag: String?,
        nowMs: Long,
    ): CachedEmulatorRelease? {
        val best = PPSSPP_APK_LINK.findAll(html)
            .map { it.groupValues[1].replace('_', '.') to it.value }
            .distinctBy { it.first }
            .maxWithOrNull { a, b -> compareVersionStrings(a.first, b.first) }
            ?: return null
        return CachedEmulatorRelease(
            packageName = entry.packageName,
            latestVersionName = best.first,
            latestVersionCode = extractNumericVersionKey(best.first),
            downloadUrl = best.second,
            etag = etag,
            checkedAtMs = nowMs,
        )
    }

    /** Convenience wrapper returning the parsed release when found, or null on 304/offline/error. */
    fun fetchLatestGithubRelease(
        entry: EmulatorReleaseEntry,
        previousEtag: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): CachedEmulatorRelease? =
        (fetchLatestGithubReleaseStatus(entry, previousEtag, nowMs) as? GithubReleaseFetchResult.Found)?.release

    internal fun parseGithubReleaseJson(
        entry: EmulatorReleaseEntry,
        jsonText: String,
        etag: String?,
        nowMs: Long,
    ): CachedEmulatorRelease? {
        val trimmed = jsonText.trim()
        val obj = try {
            if (trimmed.startsWith("[")) ScreenScraperJson.parseArray(trimmed).optJSONObject(0) ?: return null
            else ScreenScraperJson.parseObject(trimmed)
        } catch (_: Exception) {
            return null
        }
        if (obj.optBoolean("draft", false)) return null
        val tag = obj.optString("tag_name").trim().ifEmpty { return null }
        val assets = obj.optJSONArray("assets") ?: return null
        val assetPairs = mutableListOf<Pair<String, String>>()
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            assetPairs += asset.optString("name") to asset.optString("browser_download_url")
        }
        val finalUrl = selectBestApkUrl(assetPairs, entry.assetSuffix, entry.obtainiumApkFilter) ?: return null
        val codeGuess = extractNumericVersionKey(tag)
        return CachedEmulatorRelease(
            packageName = entry.packageName,
            latestVersionName = tag,
            latestVersionCode = codeGuess,
            downloadUrl = finalUrl,
            etag = etag,
            checkedAtMs = nowMs,
        )
    }

    /** Selects the best official HTTPS APK asset for [deviceAbis], preferring direct/vanilla/matching-ABI builds. */
    internal fun selectBestApkUrl(
        assets: List<Pair<String, String>>,
        assetSuffix: String = ".apk",
        preferredToken: String = "",
        deviceAbis: List<String> = runCatching { android.os.Build.SUPPORTED_ABIS?.toList() }.getOrNull().orEmpty(),
    ): String? {
        val prefersArm64 = deviceAbis.isEmpty() || "arm64-v8a" in deviceAbis
        val prefersArm32Only = deviceAbis.isNotEmpty() && "arm64-v8a" !in deviceAbis && "armeabi-v7a" in deviceAbis
        val prefersX86Only = deviceAbis.isNotEmpty() && "arm64-v8a" !in deviceAbis &&
            ("x86_64" in deviceAbis || "x86" in deviceAbis)
        var bestUrl: String? = null
        var bestScore = Int.MIN_VALUE
        for ((name, dl) in assets) {
            if (!name.endsWith(assetSuffix, ignoreCase = true) || !dl.startsWith("https://")) continue
            val low = name.lowercase()
            if ("debug" in low) continue
            val hasArm64 = "arm64" in low || "aarch64" in low
            val hasArm32 = "armeabi" in low || "armv7" in low || "arm32" in low
            val hasX64 = "x86_64" in low || "x86-64" in low || "amd64" in low
            val hasX86Only = "x86" in low.replace("x86_64", "").replace("x86-64", "")
            val hasX86 = hasX64 || hasX86Only
            val isUniversal = "universal" in low || (!hasArm64 && !hasArm32 && !hasX86)
            // A preferred release label can never make an explicitly incompatible build installable.
            if (deviceAbis.isNotEmpty() && !isUniversal &&
                !(hasArm64 && "arm64-v8a" in deviceAbis) &&
                !(hasArm32 && "armeabi-v7a" in deviceAbis) &&
                !(hasX64 && "x86_64" in deviceAbis) &&
                !(hasX86Only && "x86" in deviceAbis)
            ) continue
            var score = 0
            if (preferredToken.isNotBlank() && preferredToken.lowercase() in low) score += 50
            if ("vanilla" in low || "coexists" in low) score += 30
            if (prefersArm64 && (hasArm64 || isUniversal)) score += 20
            if (prefersArm64 && !hasArm64 && (hasArm32 || hasX86)) score -= 25
            if (prefersArm32Only && (hasArm32 || isUniversal)) score += 20
            if (prefersArm32Only && hasArm64 && !hasArm32) score -= 25
            if (prefersX86Only && (hasX86 || isUniversal)) score += 20
            if (prefersX86Only && !hasX86 && (hasArm64 || hasArm32)) score -= 25
            if ("sdk33" in low || "a13" in low) score += 10
            if ("googleplay" in low) score -= 40
            if ("replaces_azahar" in low || "legacy-xr" in low) score -= 35
            if (score > bestScore) {
                bestScore = score
                bestUrl = dl
            }
        }
        return bestUrl
    }

    internal fun extractNumericVersionKey(versionTag: String): Long {
        val digits = Regex("\\d+").findAll(versionTag).map { it.value.toLongOrNull() ?: 0L }.toList()
        if (digits.isEmpty()) return 0L
        var acc = 0L
        for (part in digits.take(3)) {
            acc = acc * 100_000L + part.coerceIn(0L, 99_999L)
        }
        return acc
    }

    private val VERSION_PREFIX = Regex("^(?:release[-_]?|rel[-_]?|ver\\.?|v|r)(?=\\d)", RegexOption.IGNORE_CASE)
    private val PRERELEASE_TOKENS = setOf("alpha", "beta", "rc", "dev", "nightly", "preview", "pre", "snapshot")

    /**
     * Compares version strings cleanly across GitHub tags (`v1.2.0`, `r123`, `1.2-beta1`) and Android
     * `versionName`s (`1.2`, `1.2.0`): strips leading `v`/`r`/`rel-` prefixes, normalizes trailing `.0`
     * segments, and ranks pre-release suffixes strictly below final releases.
     */
    internal fun compareVersionStrings(left: String, right: String): Int {
        val (leftCore, leftPre) = splitCoreAndPrerelease(left)
        val (rightCore, rightPre) = splitCoreAndPrerelease(right)
        val maxCore = maxOf(leftCore.size, rightCore.size)
        for (i in 0 until maxCore) {
            val lp = leftCore.getOrNull(i) ?: "0"
            val rp = rightCore.getOrNull(i) ?: "0"
            val ln = lp.toLongOrNull()
            val rn = rp.toLongOrNull()
            val cmp = when {
                ln != null && rn != null -> ln.compareTo(rn)
                ln != null -> 1
                rn != null -> -1
                else -> lp.compareTo(rp, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        if (leftPre.isEmpty() && rightPre.isEmpty()) return 0
        if (leftPre.isEmpty()) return 1
        if (rightPre.isEmpty()) return -1
        val maxPre = maxOf(leftPre.size, rightPre.size)
        for (i in 0 until maxPre) {
            val lp = leftPre.getOrNull(i)
            val rp = rightPre.getOrNull(i)
            if (lp == null && rp == null) return 0
            if (lp == null) return -1
            if (rp == null) return 1
            val ln = lp.toLongOrNull()
            val rn = rp.toLongOrNull()
            val cmp = if (ln != null && rn != null) ln.compareTo(rn) else lp.compareTo(rp, ignoreCase = true)
            if (cmp != 0) return cmp
        }
        return 0
    }

    private fun splitCoreAndPrerelease(raw: String): Pair<List<String>, List<String>> {
        val cleaned = VERSION_PREFIX.replace(raw.trim(), "")
        val tokens = Regex("\\d+|[a-zA-Z]+").findAll(cleaned).map { it.value }.toList()
        val preIdx = tokens.indexOfFirst { it.lowercase() in PRERELEASE_TOKENS }
        val core = (if (preIdx >= 0) tokens.subList(0, preIdx) else tokens).toMutableList()
        val pre = if (preIdx >= 0) tokens.subList(preIdx, tokens.size) else emptyList()
        while (core.size > 1 && core.last().toLongOrNull() == 0L) {
            core.removeAt(core.lastIndex)
        }
        return core to pre
    }
}
