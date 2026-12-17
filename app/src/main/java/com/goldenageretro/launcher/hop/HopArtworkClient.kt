/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.Context
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import com.goldenageretro.security.http.ProviderPauses
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Result of one bounded, host-allowlisted provider request. */
internal sealed interface HopHttpOutcome {
    data class Ok(val bytes: ByteArray, val contentType: String, val finalUrl: String) : HopHttpOutcome
    data object NotFound : HopHttpOutcome
    data class Throttled(val retryAfterMillis: Long?) : HopHttpOutcome
    data class Rejected(val reason: String) : HopHttpOutcome
    data class Failed(val reason: String) : HopHttpOutcome
}

/**
 * Hardened MusicBrainz + Cover Art Archive network client built directly on `:core:security:http.BoundedHttps`.
 *
 * Security & provider-compliance invariants:
 * - Strict HTTPS-only host allowlist checked on EVERY hop (initial URL and every 3xx redirect, max 4 hops):
 *   `musicbrainz.org`, `coverartarchive.org`, `archive.org`, and `*.archive.org`.
 * - `ProviderNetworkScope.PublicInternet` blocks loopback, RFC 1918, link-local, and cloud metadata targets
 *   against DNS rebinding inside `BoundedHttps`.
 * - Central process-wide MusicBrainz rate limiter enforces <= 1 request/second (`>= 1,050 ms` spacing) across
 *   scanning, UI actions, and retries, with persistent `ProviderPauses` on 429/503.
 * - Enforces response size caps, MIME allowlists, and actual magic-byte image validation (JPEG/PNG/WebP only).
 */
internal class HopArtworkClient(
    private val https: BoundedHttps,
    private val userAgent: String = defaultUserAgent(),
    private val monoClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    constructor(context: Context) : this(
        https = BoundedHttps(pauses = ProviderPauses.shared(File(context.applicationContext.filesDir, "provider-pauses"))),
    )

    private val consecutiveFailures = AtomicInteger(0)
    private val circuitOpenUntilMs = AtomicLong(0L)

    /** Searches MusicBrainz releases using an escaped, URL-encoded Lucene query. */
    suspend fun searchReleases(query: HopAlbumQuery): Pair<List<MbReleaseCandidate>, HopHttpOutcome> {
        val lucene = HopMusicBrainzMatcher.buildReleaseLuceneQuery(query)
        if (lucene.isBlank()) return emptyList<MbReleaseCandidate>() to HopHttpOutcome.Rejected("empty-query")
        val encoded = URLEncoder.encode(lucene, "UTF-8")
        val url = "https://musicbrainz.org/ws/2/release/?query=$encoded&fmt=json&limit=10"
        return when (val res = fetchAllowed(url, isMusicBrainz = true, maxBytes = MAX_JSON_BYTES, expectImage = false)) {
            is HopHttpOutcome.Ok -> HopMusicBrainzMatcher.parseReleaseSearchJson(String(res.bytes, Charsets.UTF_8)) to res
            else -> emptyList<MbReleaseCandidate>() to res
        }
    }

    /** Looks up a specific MusicBrainz release by validated UUID (used when local tags contain an MBID). */
    suspend fun lookupReleaseByMbid(mbid: String, includeDiscIds: Boolean = false): Pair<MbReleaseCandidate?, HopHttpOutcome> {
        val valid = HopMediaMetadata.validMbid(mbid) ?: return null to HopHttpOutcome.Rejected("invalid-mbid")
        val includes = if (includeDiscIds) "artist-credits+discids+media+release-groups" else "release-groups+recordings+labels+media"
        val url = "https://musicbrainz.org/ws/2/release/$valid?inc=$includes&fmt=json"
        return when (val res = fetchAllowed(url, isMusicBrainz = true, maxBytes = MAX_JSON_BYTES, expectImage = false)) {
            is HopHttpOutcome.Ok -> {
                val parsed = HopJson.parseObject(String(res.bytes, Charsets.UTF_8))?.let(HopMusicBrainzMatcher::parseSingleRelease)
                parsed to res
            }
            else -> null to res
        }
    }

    /** Queries Cover Art Archive JSON inventory for a release or release-group MBID. */
    suspend fun fetchCaaInventory(mbid: String, releaseGroup: Boolean, releaseIsVerifiedVinyl: Boolean): Pair<CaaArtInventory?, HopHttpOutcome> {
        val valid = HopMediaMetadata.validMbid(mbid) ?: return null to HopHttpOutcome.Rejected("invalid-mbid")
        val segment = if (releaseGroup) "release-group" else "release"
        val url = "https://coverartarchive.org/$segment/$valid"
        return when (val res = fetchAllowed(url, isMusicBrainz = false, maxBytes = MAX_JSON_BYTES, expectImage = false)) {
            is HopHttpOutcome.Ok -> {
                val inv = HopMusicBrainzMatcher.parseCaaIndex(valid, String(res.bytes, Charsets.UTF_8), releaseIsVerifiedVinyl)
                inv to res
            }
            else -> null to res
        }
    }

    /** Downloads one bounded, allowlisted, magic-byte-verified artwork thumbnail (250px or 500px). */
    suspend fun fetchImage(url: String, maxBytes: Long = MAX_THUMB_BYTES): HopHttpOutcome =
        fetchAllowed(url, isMusicBrainz = false, maxBytes = maxBytes, expectImage = true)

    internal suspend fun fetchAllowed(
        initialUrl: String,
        isMusicBrainz: Boolean,
        maxBytes: Long,
        expectImage: Boolean,
    ): HopHttpOutcome {
        val now = monoClockMs()
        val openUntil = circuitOpenUntilMs.get()
        if (now < openUntil) return HopHttpOutcome.Throttled(openUntil - now)

        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!isAllowedUrl(currentUrl)) return HopHttpOutcome.Rejected("disallowed-host")
            val target = HttpsTarget.parse(currentUrl) ?: return HopHttpOutcome.Rejected("invalid-https-target")
            if (isMusicBrainz && hop == 0) waitMusicBrainzSlot()
            val req = HttpsRequest(
                target = target,
                role = if (expectImage) BodyRole.Media else BodyRole.Api,
                userAgent = userAgent,
                scope = ProviderNetworkScope.PublicInternet,
            )
            val sink = ByteArrayOutputStream()
            val result = https.download(req, maxBytes) { chunk, count -> sink.write(chunk, 0, count) }
            when (result) {
                is HttpsResult.Redirected -> {
                    val loc = result.location ?: return HopHttpOutcome.Rejected("empty-redirect")
                    currentUrl = resolveRedirect(currentUrl, loc) ?: return HopHttpOutcome.Rejected("unsafe-redirect")
                }
                is HttpsResult.Answered -> {
                    consecutiveFailures.set(0)
                    if (result.status == 404 || result.status == 410) return HopHttpOutcome.NotFound
                    if (result.status !in 200..299) return HopHttpOutcome.Failed("http-${result.status}")
                    val rawBytes = sink.toByteArray()
                    val headerMime = result.header("content-type").orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
                    if (expectImage) {
                        val detected = HopMediaMetadata.detectImageMime(rawBytes)
                            ?: return HopHttpOutcome.Rejected("invalid-image-signature")
                        if (headerMime.isNotEmpty() && headerMime !in ALLOWED_IMAGE_MIMES && headerMime != "binary/octet-stream") {
                            return HopHttpOutcome.Rejected("spoofed-mime")
                        }
                        val checkBmp = HopMediaMetadata.decodeSafeBitmap(rawBytes, HopMediaMetadata.DETAIL_500)
                            ?: return HopHttpOutcome.Rejected("unsafe-image-dimensions")
                        checkBmp.recycle()
                        return HopHttpOutcome.Ok(rawBytes, detected, currentUrl)
                    }
                    return HopHttpOutcome.Ok(rawBytes, headerMime.ifBlank { "application/json" }, currentUrl)
                }
                is HttpsResult.Paused -> return HopHttpOutcome.Throttled(result.untilMillis)
                is HttpsResult.Throttled -> {
                    recordTransientFailure()
                    return HopHttpOutcome.Throttled(result.retryAfter?.seconds?.times(1000L))
                }
                is HttpsResult.Refused -> return HopHttpOutcome.Rejected("refused-${result.reason.name}")
                is HttpsResult.Failed -> {
                    recordTransientFailure()
                    return HopHttpOutcome.Failed(result.failure.name)
                }
            }
        }
        return HopHttpOutcome.Rejected("too-many-redirects")
    }

    private suspend fun waitMusicBrainzSlot() {
        mbRateLock.withLock {
            val now = monoClockMs()
            val wait = (lastMbRequestMs + MIN_MB_INTERVAL_MS) - now
            if (wait > 0L) sleeper(wait)
            lastMbRequestMs = monoClockMs()
        }
    }

    private fun recordTransientFailure() {
        val count = consecutiveFailures.incrementAndGet()
        if (count >= CIRCUIT_FAILURE_THRESHOLD) {
            circuitOpenUntilMs.set(monoClockMs() + CIRCUIT_COOLDOWN_MS)
            consecutiveFailures.set(0)
        }
    }

    companion object {
        const val MAX_REDIRECTS = 4
        const val MIN_MB_INTERVAL_MS = 1_050L
        const val MAX_JSON_BYTES = 512L * 1024
        const val MAX_THUMB_BYTES = 2L * 1024 * 1024
        private const val CIRCUIT_FAILURE_THRESHOLD = 4
        private const val CIRCUIT_COOLDOWN_MS = 60_000L
        private val ALLOWED_IMAGE_MIMES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")
        private val mbRateLock = Mutex()
        @Volatile private var lastMbRequestMs = 0L

        internal fun resetRateLimiterForTests() { lastMbRequestMs = 0L }

        fun defaultUserAgent(): String =
            "GoldenAgeRetro/${BuildConfig.VERSION_NAME} (https://github.com/DougTrier/GoldenAge-Retro)"

        /** Strict HTTPS-only host allowlist covering MusicBrainz, Cover Art Archive, and Internet Archive CDN hosts. */
        fun isAllowedUrl(rawUrl: String): Boolean {
            val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (uri.port != -1 && uri.port != 443) return false
            if (!uri.userInfo.isNullOrEmpty()) return false
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
            if (host.isEmpty() || host.startsWith(".") || host.contains("..")) return false
            return host == "musicbrainz.org" ||
                host == "coverartarchive.org" ||
                host == "archive.org" ||
                host.endsWith(".archive.org")
        }

        internal fun resolveRedirect(baseUrl: String, location: String): String? {
            val trimmed = location.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isISOControl() }) return null
            val resolved = runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrNull() ?: return null
            // Never silently downgrade HTTPS to HTTP on redirect.
            return resolved.takeIf { isAllowedUrl(it) }
        }
    }
}
