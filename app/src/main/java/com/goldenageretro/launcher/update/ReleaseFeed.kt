/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.JsonException
import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * GitHub's "latest release" answer for the project's release source, read strictly (IMP-17.04,
 * IMPLEMENTATION-BASELINE-495; INV-138). Pure Kotlin: no Android, no network.
 *
 * The answer is bounded before it is parsed, parsed by the project's strict JSON reader (duplicate keys, fractions,
 * unpaired surrogates and deep nesting refused), and then only a release this source published is admitted: one APK,
 * its download address on github.com under the same repository and tag, and a SHA-256 digest from GitHub's asset
 * `digest` field or a `<apk>.sha256` asset. The digest and the feed come from the same place, so they protect the
 * download's integrity, not its authenticity; authenticity is the APK signer, which must be this app's own
 * ([UpdateAdmission]).
 */
internal object ReleaseFeed {
    /** The largest answer read. A release with long notes is far below it. */
    const val MAX_BYTES = 1024 * 1024

    /** The largest APK accepted; a proposed bound, raised only with a measurement. */
    const val MAX_APK_BYTES = 256L * 1024 * 1024

    /** A `.sha256` file is one line. */
    const val MAX_DIGEST_FILE = 1024

    /** release → assets → asset → uploader is depth 3; nothing in a release needs more. */
    private const val MAX_DEPTH = 6
    private const val MAX_ASSETS = 100

    /** Play's largest version code; a tag above it cannot be a real build of this app. */
    private const val MAX_VERSION_CODE = 2_100_000_000L

    const val API_HOST = "api.github.com"
    const val DOWNLOAD_HOST = "github.com"

    /**
     * Where github.com sends a release download: short-lived signed URLs on GitHub's asset hosts (observed by
     * StepSecurity egress profiles for release downloads; see baseline 495's failure research). Nothing else is followed.
     */
    val ASSET_HOSTS = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

    /** The release source, from the build's `goldenage.updateFeed` setting. */
    data class Source(val owner: String, val repository: String) {
        val url: String get() = "https://$API_HOST/repos/$owner/$repository/releases/latest"
    }

    private val SOURCE = Regex("https://api\\.github\\.com/repos/([A-Za-z0-9][A-Za-z0-9-]{0,38})/([A-Za-z0-9._-]{1,100})/releases/latest")

    /** The source a configured address names, or null when it is not exactly a GitHub latest-release address. */
    fun source(configured: String): Source? {
        val match = SOURCE.matchEntire(configured) ?: return null
        val repository = match.groupValues[2]
        if (repository == "." || repository == "..") return null
        return Source(match.groupValues[1], repository)
    }

    /** A release's version: the name shown to people and the version code Android compares. */
    data class Version(val major: Int, val minor: Int, val patch: Int, val code: Long, val revision: Int? = null) {
        val name: String get() = "$major.$minor.$patch" + (revision?.let { ".$it" } ?: "")
    }

    private val TAG = Regex("v(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})" +
        "(?:\\.(0|[1-9][0-9]{0,3}))?\\+([1-9][0-9]{0,9})")

    /**
     * The tag grammar: `v<major>.<minor>.<patch>[.<revision>]+<versionCode>`, for example `v0.2.0+7` or `v1.33.0.0+8`
     * (the four-number release name Doug chose, baseline 1235). The version code is SemVer build metadata, so the tag
     * alone says whether a release is newer, and the downloaded APK must carry the same code.
     */
    fun version(tag: String): Version? {
        val match = TAG.matchEntire(tag) ?: return null
        val code = match.groupValues[5].toLong()
        if (code > MAX_VERSION_CODE) return null
        val revision = match.groupValues[4].takeIf { it.isNotEmpty() }?.toInt()
        return Version(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt(), code,
            revision)
    }

    /** One published file of a release. */
    data class Asset(val name: String, val url: String, val size: Long)

    /** A release this source published, with its one APK and where its digest comes from. */
    data class Release(val tag: String, val version: Version, val apk: Asset,
        /** GitHub's own SHA-256 of the APK, lowercase hex, when the API gave one. */
        val apkDigest: String?,
        /** A `<apk>.sha256` asset, when the release has one. */
        val digestAsset: Asset?)

    enum class Refusal {
        TOO_LARGE, MALFORMED, NOT_PUBLISHED, BAD_TAG, NO_APK, SEVERAL_APKS, BAD_ASSET, BAD_SIZE,
        INSECURE_URL, FOREIGN_HOST, FOREIGN_SOURCE, NO_DIGEST, BAD_DIGEST,
    }

    sealed interface Read {
        data class Ok(val release: Release) : Read
        data class Refused(val reason: Refusal) : Read
    }

    private val ASSET_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val DIGEST = Regex("sha256:([0-9a-f]{64})")

    /** Reads [bytes], the whole answer, as a release published by [source]. */
    fun read(bytes: ByteArray, source: Source): Read {
        if (bytes.size > MAX_BYTES) return Read.Refused(Refusal.TOO_LARGE)
        val text = utf8(bytes) ?: return Read.Refused(Refusal.MALFORMED)
        val parsed = try { Json.parse(text, MAX_DEPTH) } catch (_: JsonException) { return Read.Refused(Refusal.MALFORMED) }
        val root = parsed as? Map<*, *> ?: return Read.Refused(Refusal.MALFORMED)
        // GitHub's latest-release answer never names a draft or pre-release; one that does is not this source's release.
        if (root["draft"] != false || root["prerelease"] != false) return Read.Refused(Refusal.NOT_PUBLISHED)
        val tag = root["tag_name"] as? String ?: return Read.Refused(Refusal.MALFORMED)
        val version = version(tag) ?: return Read.Refused(Refusal.BAD_TAG)
        val listed = root["assets"] as? List<*> ?: return Read.Refused(Refusal.MALFORMED)
        if (listed.size > MAX_ASSETS) return Read.Refused(Refusal.MALFORMED)
        val assets = listed.map { asset(it) ?: return Read.Refused(Refusal.MALFORMED) }
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) return Read.Refused(Refusal.NO_APK)
        if (apks.size > 1) return Read.Refused(Refusal.SEVERAL_APKS)
        val apk = apks.single()
        apk.refusal(source, tag, 1..MAX_APK_BYTES)?.let { return Read.Refused(it) }
        val apkDigest = when (val digest = apk.digest) {
            null -> null
            else -> DIGEST.matchEntire(digest)?.groupValues?.get(1) ?: return Read.Refused(Refusal.BAD_DIGEST)
        }
        val digestAssets = assets.filter { it.name == apk.name + ".sha256" }
        if (digestAssets.size > 1) return Read.Refused(Refusal.BAD_DIGEST)
        val digestAsset = digestAssets.singleOrNull()
        digestAsset?.refusal(source, tag, 1L..MAX_DIGEST_FILE)?.let { return Read.Refused(it) }
        if (apkDigest == null && digestAsset == null) return Read.Refused(Refusal.NO_DIGEST)
        return Read.Ok(Release(tag, version, Asset(apk.name, apk.url, apk.size), apkDigest,
            digestAsset?.let { Asset(it.name, it.url, it.size) }))
    }

    /**
     * The SHA-256 a `.sha256` asset states for [apkName], lowercase, or null when the file is not exactly one
     * `sha256sum` line: 64 hex digits, optionally followed by the APK's own name.
     */
    fun digestFile(bytes: ByteArray, apkName: String): String? {
        if (bytes.isEmpty() || bytes.size > MAX_DIGEST_FILE) return null
        val text = utf8(bytes)?.removeSuffix("\n")?.removeSuffix("\r") ?: return null
        val match = Regex("([0-9A-Fa-f]{64})(?:[ ]+\\*?(\\S+))?").matchEntire(text) ?: return null
        val named = match.groupValues[2]
        if (named.isNotEmpty() && named != apkName) return null
        return match.groupValues[1].lowercase()
    }

    /**
     * Where a download may be redirected: HTTPS to one of [ASSET_HOSTS] on the default port, with no user name or
     * fragment. Anything else, including a relative address or a hop back to github.com, is refused (INV-138).
     */
    fun redirectTarget(location: String?): String? {
        if (location == null || location.length > 8192) return null
        val uri = try { URI(location) } catch (_: URISyntaxException) { return null }
        if (!uri.isAbsolute || uri.scheme != "https" || uri.rawUserInfo != null || uri.rawFragment != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host ?: return null
        if (host !in ASSET_HOSTS) return null
        return location
    }

    /** Whether [url] is one this feature may ever open: HTTPS on the API host, the download host or an asset host. */
    fun reachable(url: String): Boolean {
        val uri = try { URI(url) } catch (_: URISyntaxException) { return false }
        if (uri.scheme != "https" || uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443)) return false
        return reachableHost(uri.host ?: return false)
    }

    /** Whether [host], exactly as spelled, is the API host, the download host or an asset host. */
    fun reachableHost(host: String): Boolean = host == API_HOST || host == DOWNLOAD_HOST || host in ASSET_HOSTS

    private class Listed(val name: String, val url: String, val size: Long, val state: String, val digest: String?) {
        /** Why this asset is not a file [source] published under [tag], or null when it is. */
        fun refusal(source: Source, tag: String, sizes: LongRange): Refusal? {
            if (state != "uploaded") return Refusal.NOT_PUBLISHED
            if (!ASSET_NAME.matches(name)) return Refusal.BAD_ASSET
            if (size !in sizes) return Refusal.BAD_SIZE
            val uri = try { URI(url) } catch (_: URISyntaxException) { return Refusal.BAD_ASSET }
            if (uri.scheme != "https") return Refusal.INSECURE_URL
            if (uri.host != DOWNLOAD_HOST || uri.rawUserInfo != null || uri.port != -1) return Refusal.FOREIGN_HOST
            // GitHub names owners and repositories without regard to case; the tag and file name are exact.
            val prefix = "https://$DOWNLOAD_HOST/${source.owner}/${source.repository}/releases/download/"
            if (!url.startsWith(prefix, ignoreCase = true)) return Refusal.FOREIGN_SOURCE
            val rest = url.substring(prefix.length)
            val allowed = setOf("$tag/$name", "${tag.replace("+", "%2B")}/$name")
            if (rest !in allowed) return Refusal.FOREIGN_SOURCE
            return null
        }
    }

    private fun asset(value: Any?): Listed? {
        val map = value as? Map<*, *> ?: return null
        val name = map["name"] as? String ?: return null
        val url = map["browser_download_url"] as? String ?: return null
        val size = map["size"] as? Long ?: return null
        val state = map["state"] as? String ?: return null
        val digest = when (val raw = map["digest"]) {
            null -> null
            is String -> raw
            else -> return null
        }
        return Listed(name, url, size, state, digest)
    }

    private fun utf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
