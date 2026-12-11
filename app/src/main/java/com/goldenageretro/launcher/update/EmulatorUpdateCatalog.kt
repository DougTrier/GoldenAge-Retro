/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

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
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val MAX_JSON_BYTES = 512 * 1024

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
        obtainiumUrl: String? = null,
        starter: Boolean = false,
        abis: Set<String> = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
        certs: Set<String> = emptySet(),
        playCerts: Set<String> = emptySet(),
    ) = EmulatorReleaseEntry(
        id = id,
        label = label,
        packageName = pkg,
        systemsSummary = systems,
        starterPack = starter,
        channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
        releaseApiUrl = null,
        officialPageUrl = pageUrl,
        obtainiumSourceUrl = obtainiumUrl,
        supportedAbis = abis,
        directCertSha256Allowlist = certs,
        playStoreCertSha256Allowlist = playCerts,
    )

    val ENTRIES: List<EmulatorReleaseEntry> = listOf(
        // Core official sites
        site(
            id = "retroarch", label = "RetroArch (64-bit)", pkg = "com.retroarch.aarch64",
            systems = "40+ classic consoles & handhelds",
            pageUrl = "https://www.retroarch.com/?page=platforms", starter = true,
            abis = setOf("arm64-v8a", "x86_64"),
            certs = setOf("d7a5eab30902c9b2775af6fb4eac2d294a64634fb47dd1382bc3ac5bf669982e"),
        ),
        site(
            id = "dolphin", label = "Dolphin Emulator", pkg = "org.dolphinemu.dolphinemu",
            systems = "GameCube & Wii",
            pageUrl = "https://dolphin-emu.org/download/", starter = true,
            abis = setOf("arm64-v8a", "x86_64"),
            certs = setOf("8e7556d64ce8f7f15e36c4b3380aab0e326431146f9b26d2adee35326951fcab"),
            playCerts = setOf("172913e46bd3a8d8f135c60fe18af1f62d72e0e5bedeff3f7a5d3b3c1705a6d5"),
        ),
        site(
            id = "ppsspp", label = "PPSSPP", pkg = "org.ppsspp.ppsspp",
            systems = "PlayStation Portable",
            pageUrl = "https://www.ppsspp.org/download/", starter = true,
            certs = setOf("c5342629df16762391907b3297aad122b4c1a8a9e608dfb94217a08e3bbf13a2"),
        ),
        // Direct verified GitHub APK releases (1-tap Install + Obtainium)
        gh(
            id = "azahar", label = "Azahar", pkg = "org.azahar_emu.azahar",
            systems = "Nintendo 3DS", repo = "azahar-emu/azahar",
            abis = setOf("arm64-v8a", "x86_64"),
            certs = setOf("5ba2563e0d13fae2aba067d1c230cd1c863a93005c10d648ce5b331792aa0af1"),
            apkFilter = "vanilla",
        ),
        gh(
            id = "azaharplus", label = "+AzaharPlus+", pkg = "io.github.azaharplus.android",
            systems = "Nintendo 3DS", repo = "AzaharPlus/AzaharPlus",
            apkFilter = "coexists",
        ),
        gh(
            id = "borked3ds", label = "Borked3DS", pkg = "io.github.borked3ds.android",
            systems = "Nintendo 3DS", repo = "Borked3DS/Borked3DS",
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
        ),
        gh(
            id = "vita3k", label = "Vita3K", pkg = "org.vita3k.emulator",
            systems = "PlayStation Vita", repo = "Vita3K/Vita3K-Android",
        ),
        gh(
            id = "joey64", label = "Joey64", pkg = "com.joeysretro.joey64",
            systems = "Nintendo 64 / 64DD", repo = "JoeysRetroHandhelds/Joey64",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
        ),
        gh(
            id = "gopher64", label = "Gopher64", pkg = "io.github.gopher64.gopher64",
            systems = "Nintendo 64", repo = "gopher64/gopher64",
        ),
        gh(
            id = "aps3e", label = "aPS3e", pkg = "aenu.aps3e",
            systems = "PlayStation 3", repo = "aenu1/aps3e",
        ),
        gh(
            id = "nethersx2", label = "NetherSX2", pkg = "xyz.aethersx2.android",
            systems = "PlayStation 2", repo = "Trixarian/NetherSX2-patch",
        ),
        gh(
            id = "armsx1", label = "ARMSX1", pkg = "com.nanodata.armsx",
            systems = "PlayStation 1", repo = "ARMSX2/ARMSX1",
        ),
        gh(
            id = "armsx2", label = "ARMSX2", pkg = "com.armsx2",
            systems = "PlayStation 2", repo = "ARMSX2/ARMSX2",
            apkFilter = "sdk33",
        ),
        gh(
            id = "armsx3", label = "ARMSX3", pkg = "com.armsx3",
            systems = "PlayStation 3", repo = "ARMSX2/ARMSX3",
            apkFilter = "sdk33",
        ),
        gh(
            id = "lemuroid", label = "Lemuroid", pkg = "com.swordfish.lemuroid",
            systems = "Multi-system retro launcher", repo = "Swordfish90/Lemuroid",
            abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
        ),
        gh(
            id = "skyemu", label = "SkyEmu", pkg = "com.sky.SkyEmu",
            systems = "GB / GBC / GBA / Nintendo DS", repo = "skylersaleh/SkyEmu",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
        ),
        gh(
            id = "mame4droid2024", label = "MAME4droid Current", pkg = "com.seleuco.mame4d2024",
            systems = "Arcade (MAME)", repo = "seleuco/MAME4droid-Current",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
        ),
        gh(
            id = "keisho", label = "Keisho", pkg = "io.github.keisho_emu.keisho",
            systems = "Sega Model 2 & Model 3", repo = "keisho-emu/keisho",
        ),
        gh(
            id = "zaxnes", label = "Zaxnes", pkg = "io.github.nixxou.zaxnes",
            systems = "NES", repo = "nixxou/zaxnes",
        ),
        gh(
            id = "hakux", label = "hakuX", pkg = "com.rfandango.haku_x",
            systems = "Original Xbox", repo = "rfandango/hakuX",
        ),
        gh(
            id = "gamenative", label = "GameNative", pkg = "app.gamenative",
            systems = "PC / Steam Windows games", repo = "utkarshdalal/GameNative",
        ),
        gh(
            id = "j2meloader", label = "J2ME Loader", pkg = "ru.playsoftware.j2meloader",
            systems = "Java ME (J2ME)", repo = "nikita36078/J2ME-Loader",
            abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
        ),
        gh(
            id = "jlmod", label = "JL-Mod", pkg = "ru.woesss.j2meloader",
            systems = "Java ME (J2ME)", repo = "woesss/JL-Mod",
            abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            apkFilter = "arm64",
        ),
        gh(
            id = "eka2l1", label = "EKA2L1", pkg = "com.github.eka2l1",
            systems = "Symbian / N-Gage", repo = "EKA2L1/EKA2L1",
        ),
        gh(
            id = "ruffle", label = "Ruffle Android", pkg = "rs.ruffle",
            systems = "Adobe Flash (.swf)", repo = "ruffle-rs/ruffle-android",
            abis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            prerelease = true,
            apkFilter = "arm64",
        ),
        gh(
            id = "tic80", label = "TIC-80", pkg = "com.nesbox.tic",
            systems = "TIC-80 Fantasy Computer", repo = "nesbox/TIC-80",
            abis = setOf("arm64-v8a", "armeabi-v7a"),
        ),
        gh(
            id = "uae4arm", label = "Uae4arm", pkg = "atua.anddev.uae4arm",
            systems = "Commodore Amiga", repo = "lubomyr/uae4arm",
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
        play("classicboy", "ClassicBoy Lite", "com.portableandroid.classicboyLite", "Multi-system retro emulator"),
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
        if (normCandidate != null) {
            if (entry.directCertSha256Allowlist.isNotEmpty() && normCandidate !in entry.directCertSha256Allowlist) {
                return EmulatorUpdateDecision.UntrustedSigner("APK certificate not in official allowlist")
            }
            if (normInstalled != null && normCandidate != normInstalled) {
                return EmulatorUpdateDecision.UntrustedSigner(
                    "APK certificate differs from installed app; refusing cross-signed update"
                )
            }
        }
        return EmulatorUpdateDecision.AllowDirectInstall(isUpgrade = normInstalled != null)
    }

    /**
     * Conditional HTTPS GitHub Release check using `If-None-Match` (304 Not Modified does not consume
     * GitHub's unauthenticated rate limit, INV-918). Returns null on 304, offline, or any non-200 error.
     */
    fun fetchLatestGithubRelease(
        entry: EmulatorReleaseEntry,
        previousEtag: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): CachedEmulatorRelease? {
        val urlText = entry.releaseApiUrl ?: return null
        if (!urlText.startsWith("https://")) return null
        val conn = (URL(urlText).openConnection() as? HttpURLConnection) ?: return null
        return try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "GoldenageRetro-UpdateCheck")
            if (!previousEtag.isNullOrBlank()) {
                conn.setRequestProperty("If-None-Match", previousEtag)
            }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) return null
            val body = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_JSON_BYTES) return null
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
            val etag = conn.getHeaderField("ETag")
            parseGithubReleaseJson(entry, body, etag, nowMs)
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseGithubReleaseJson(
        entry: EmulatorReleaseEntry,
        jsonText: String,
        etag: String?,
        nowMs: Long,
    ): CachedEmulatorRelease? {
        val trimmed = jsonText.trim()
        val obj = try {
            if (trimmed.startsWith("[")) JSONArray(trimmed).optJSONObject(0) ?: return null
            else JSONObject(trimmed)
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

    /** Selects the best official HTTPS APK asset, preferring direct/vanilla/arm64/coexist builds over Play or debug APKs. */
    internal fun selectBestApkUrl(
        assets: List<Pair<String, String>>,
        assetSuffix: String = ".apk",
        preferredToken: String = "",
    ): String? {
        var bestUrl: String? = null
        var bestScore = Int.MIN_VALUE
        for ((name, dl) in assets) {
            if (!name.endsWith(assetSuffix, ignoreCase = true) || !dl.startsWith("https://")) continue
            val low = name.lowercase()
            if ("debug" in low) continue
            var score = 0
            if (preferredToken.isNotBlank() && preferredToken.lowercase() in low) score += 50
            if ("vanilla" in low || "coexists" in low) score += 30
            if ("arm64" in low || "aarch64" in low || "universal" in low) score += 20
            if ("sdk33" in low || "a13" in low) score += 10
            if ("googleplay" in low) score -= 40
            if ("replaces_azahar" in low || "legacy-xr" in low) score -= 35
            if ("armeabi-v7a" in low || "x86" in low) score -= 25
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

    /** Compares version strings numerically by segment (handles 2606a < 2609b, 5.0-20699 < 5.0-21383, 1.22.2 < 1.23.0). */
    internal fun compareVersionStrings(left: String, right: String): Int {
        val leftParts = Regex("\\d+|[a-zA-Z]+").findAll(left.trim()).map { it.value }.toList()
        val rightParts = Regex("\\d+|[a-zA-Z]+").findAll(right.trim()).map { it.value }.toList()
        val maxLen = maxOf(leftParts.size, rightParts.size)
        for (i in 0 until maxLen) {
            val lp = leftParts.getOrNull(i)
            val rp = rightParts.getOrNull(i)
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
}
