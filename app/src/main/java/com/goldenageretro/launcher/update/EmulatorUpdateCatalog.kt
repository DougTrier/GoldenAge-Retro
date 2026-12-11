/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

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

    val ENTRIES: List<EmulatorReleaseEntry> = listOf(
        EmulatorReleaseEntry(
            id = "retroarch",
            label = "RetroArch (64-bit)",
            packageName = "com.retroarch.aarch64",
            systemsSummary = "40+ classic consoles & handhelds",
            starterPack = true,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = null,
            officialPageUrl = "https://www.retroarch.com/?page=platforms",
            directCertSha256Allowlist = setOf(
                "d7a5eab30902c9b2775af6fb4eac2d294a64634fb47dd1382bc3ac5bf669982e",
            ),
        ),
        EmulatorReleaseEntry(
            id = "dolphin",
            label = "Dolphin Emulator",
            packageName = "org.dolphinemu.dolphinemu",
            systemsSummary = "GameCube & Wii",
            starterPack = true,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = null,
            officialPageUrl = "https://dolphin-emu.org/download/",
            directCertSha256Allowlist = setOf(
                "8e7556d64ce8f7f15e36c4b3380aab0e326431146f9b26d2adee35326951fcab",
            ),
            playStoreCertSha256Allowlist = setOf(
                "172913e46bd3a8d8f135c60fe18af1f62d72e0e5bedeff3f7a5d3b3c1705a6d5",
            ),
        ),
        EmulatorReleaseEntry(
            id = "ppsspp",
            label = "PPSSPP",
            packageName = "org.ppsspp.ppsspp",
            systemsSummary = "PlayStation Portable",
            starterPack = true,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = null,
            officialPageUrl = "https://www.ppsspp.org/download/",
            supportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            directCertSha256Allowlist = setOf(
                "c5342629df16762391907b3297aad122b4c1a8a9e608dfb94217a08e3bbf13a2",
            ),
        ),
        EmulatorReleaseEntry(
            id = "azahar",
            label = "Azahar",
            packageName = "org.azahar_emu.azahar",
            systemsSummary = "Nintendo 3DS",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/azahar-emu/azahar/releases/latest",
            officialPageUrl = "https://github.com/azahar-emu/azahar/releases",
            obtainiumSourceUrl = "https://github.com/azahar-emu/azahar",
            directCertSha256Allowlist = setOf(
                "5ba2563e0d13fae2aba067d1c230cd1c863a93005c10d648ce5b331792aa0af1",
            ),
        ),
        EmulatorReleaseEntry(
            id = "flycast",
            label = "Flycast",
            packageName = "com.flycast.emulator",
            systemsSummary = "Dreamcast / Naomi / Atomiswave",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/flyinghead/flycast/releases/latest",
            officialPageUrl = "https://github.com/flyinghead/flycast/releases",
            obtainiumSourceUrl = "https://github.com/flyinghead/flycast",
            directCertSha256Allowlist = setOf(
                "0774794c54c7e463004754e2caba432a2057d917e64c5e24460606a7471b1395",
            ),
        ),
        EmulatorReleaseEntry(
            id = "melonds",
            label = "melonDS",
            packageName = "me.magnum.melonds",
            systemsSummary = "Nintendo DS",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/rafaelvcaetano/melonDS-android/releases/latest",
            officialPageUrl = "https://github.com/rafaelvcaetano/melonDS-android/releases",
            obtainiumSourceUrl = "https://github.com/rafaelvcaetano/melonDS-android",
            directCertSha256Allowlist = setOf(
                "0493bb8749289f0304cc868489dd68b930c19ccc4dce2da876bfe6b9bdbabebc",
            ),
        ),
        EmulatorReleaseEntry(
            id = "duckstation",
            label = "DuckStation",
            packageName = "com.github.stenzek.duckstation",
            systemsSummary = "PlayStation 1",
            starterPack = false,
            channel = EmulatorInstallChannel.GOOGLE_PLAY_ONLY,
            releaseApiUrl = null,
            officialPageUrl = "https://play.google.com/store/apps/details?id=com.github.stenzek.duckstation",
            directCertSha256Allowlist = setOf(
                "a6357957d296b3b03edeb62da317cb347ecde63b6577977ffcbfe0d9a6975450",
            ),
        ),
        EmulatorReleaseEntry(
            id = "cemu",
            label = "Cemu Android",
            packageName = "info.cemu.cemu",
            systemsSummary = "Wii U",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/SSimco/Cemu/releases/latest",
            officialPageUrl = "https://github.com/SSimco/Cemu/releases",
            obtainiumSourceUrl = "https://github.com/SSimco/Cemu",
            supportedAbis = setOf("arm64-v8a"),
            directCertSha256Allowlist = emptySet(),
        ),
        EmulatorReleaseEntry(
            id = "vita3k",
            label = "Vita3K",
            packageName = "org.vita3k.emulator",
            systemsSummary = "PlayStation Vita",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/Vita3K/Vita3K-Android/releases/latest",
            officialPageUrl = "https://github.com/Vita3K/Vita3K-Android/releases",
            obtainiumSourceUrl = "https://github.com/Vita3K/Vita3K-Android",
            supportedAbis = setOf("arm64-v8a"),
            directCertSha256Allowlist = emptySet(),
        ),
        EmulatorReleaseEntry(
            id = "joey64",
            label = "Joey64",
            packageName = "com.joeysretro.joey64",
            systemsSummary = "Nintendo 64",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/JoeysRetroHandhelds/Joey64/releases/latest",
            officialPageUrl = "https://github.com/JoeysRetroHandhelds/Joey64/releases",
            obtainiumSourceUrl = "https://github.com/JoeysRetroHandhelds/Joey64",
            supportedAbis = setOf("arm64-v8a", "armeabi-v7a"),
            directCertSha256Allowlist = emptySet(),
        ),
        EmulatorReleaseEntry(
            id = "aps3e",
            label = "aPS3e",
            packageName = "aenu.aps3e",
            systemsSummary = "PlayStation 3",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/aenu1/aps3e/releases/latest",
            officialPageUrl = "https://github.com/aenu1/aps3e/releases",
            obtainiumSourceUrl = "https://github.com/aenu1/aps3e",
            supportedAbis = setOf("arm64-v8a"),
            directCertSha256Allowlist = emptySet(),
        ),
        EmulatorReleaseEntry(
            id = "lemuroid",
            label = "Lemuroid",
            packageName = "com.swordfish.lemuroid",
            systemsSummary = "Multi-system retro launcher",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/Swordfish90/Lemuroid/releases/latest",
            officialPageUrl = "https://github.com/Swordfish90/Lemuroid/releases",
            obtainiumSourceUrl = "https://github.com/Swordfish90/Lemuroid",
            supportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            directCertSha256Allowlist = emptySet(),
        ),
        EmulatorReleaseEntry(
            id = "nethersx2",
            label = "NetherSX2",
            packageName = "xyz.aethersx2.android",
            systemsSummary = "PlayStation 2",
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = "https://api.github.com/repos/Trixarian/NetherSX2-patch/releases/latest",
            officialPageUrl = "https://github.com/Trixarian/NetherSX2-patch/releases",
            obtainiumSourceUrl = "https://github.com/Trixarian/NetherSX2-patch",
            supportedAbis = setOf("arm64-v8a"),
            directCertSha256Allowlist = emptySet(),
        ),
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
        val obj = try {
            JSONObject(jsonText)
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
        val finalUrl = selectBestApkUrl(assetPairs, entry.assetSuffix) ?: return null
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

    /** Selects the best official HTTPS APK asset, preferring direct/vanilla builds over Play or debug APKs. */
    internal fun selectBestApkUrl(assets: List<Pair<String, String>>, assetSuffix: String = ".apk"): String? {
        var fallback: String? = null
        for ((name, dl) in assets) {
            if (!name.endsWith(assetSuffix, ignoreCase = true) || !dl.startsWith("https://")) continue
            val isDebug = name.contains("debug", ignoreCase = true)
            val isGooglePlay = name.contains("googleplay", ignoreCase = true)
            if (!isDebug && !isGooglePlay) return dl
            if (fallback == null && !isDebug) fallback = dl
        }
        return fallback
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
