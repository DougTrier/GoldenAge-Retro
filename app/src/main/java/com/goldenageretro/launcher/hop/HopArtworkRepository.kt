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
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Resolved artwork bundle for one album/record with explicit provenance and rights transparency. */
internal data class HopResolvedArt(
    val frontThumb: ImageBitmap? = null,
    val frontDetail: ImageBitmap? = null,
    val backDetail: ImageBitmap? = null,
    val labelSideA: ImageBitmap? = null,
    val labelSideB: ImageBitmap? = null,
    val sourceLabel: String = "GoldenAge Records",
    val provenance: HopAlbumProvenance? = null,
    val ambiguousCandidates: List<ScoredMbCandidate> = emptyList(),
    val isUserOverride: Boolean = false,
    val isVerifiedVinylLabel: Boolean = false,
)

/**
 * Coordinates local-first artwork resolution (Priority 0: user override -> embedded -> unambiguous sidecar)
 * and optional user-enabled MusicBrainz + Cover Art Archive enrichment (Priority 1).
 *
 * Invariants:
 * - Fully functional offline with zero network calls when `settings.onlineArtEnabled == false`.
 * - Single-flight deduplication per album key; never spawns one network job per song.
 * - Artwork resolution is strictly asynchronous and NEVER touches `VinylEngine` playback, RPM, queue, or focus.
 * - Clearing cache or disabling online art bumps generation and cancels in-flight jobs immediately.
 */
internal class HopArtworkRepository(
    internal val store: HopArtworkStore,
    private val client: HopArtworkClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Job>()
    private val memCache = LruCache<String, ImageBitmap>(64)
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version
    private val ambiguousByAlbum = ConcurrentHashMap<String, List<ScoredMbCandidate>>()

    /** Immediately returns cached/local artwork without blocking audio or UI; optionally triggers online lookup. */
    suspend fun resolveLocalFirst(context: Context, album: HopAlbum, detail: Boolean = false): HopResolvedArt = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val targetPx = if (detail) HopMediaMetadata.DETAIL_500 else HopMediaMetadata.THUMB_250
        val rendition = if (detail) "500" else "250"

        // Priority 0A: User-selected manual override (never overwritten automatically!).
        store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT)?.takeIf { it.second.isUserOverride }?.let { (file, _) ->
            val bmp = decodeCachedFile(file, targetPx)
            if (bmp != null) {
                return@withContext HopResolvedArt(
                    frontThumb = bmp,
                    frontDetail = bmp,
                    backDetail = loadCachedArt(album.key, HopArtworkStore.ART_TYPE_BACK, HopMediaMetadata.DETAIL_500),
                    sourceLabel = "User Override",
                    provenance = store.readProvenance(album.key),
                    isUserOverride = true,
                )
            }
        }

        // Priority 0B: Local embedded tag artwork (ID3 APIC / FLAC PICTURE / MP4 covr).
        val embedded = HopMediaMetadata.readEmbeddedTags(app, album.coverTrack.uri, decodeArtMaxPx = targetPx)
        if (embedded.embeddedArt != null) {
            val back = album.coverTrack.backArtUri?.let { HopMediaMetadata.decodeSafeUri(app, it, HopMediaMetadata.DETAIL_500) }
                ?: loadCachedArt(album.key, HopArtworkStore.ART_TYPE_BACK, HopMediaMetadata.DETAIL_500)
            val labelA = loadCachedArt(album.key, HopArtworkStore.ART_TYPE_LABEL_A, HopMediaMetadata.DETAIL_500)
            val labelB = loadCachedArt(album.key, HopArtworkStore.ART_TYPE_LABEL_B, HopMediaMetadata.DETAIL_500)
            return@withContext HopResolvedArt(
                frontThumb = embedded.embeddedArt,
                frontDetail = embedded.embeddedArt,
                backDetail = back,
                labelSideA = labelA,
                labelSideB = labelB,
                sourceLabel = "Embedded Tag Art",
                provenance = store.readProvenance(album.key),
                ambiguousCandidates = ambiguousByAlbum[album.key].orEmpty(),
                isVerifiedVinylLabel = labelA != null || labelB != null,
            )
        }

        // Priority 0C: Unambiguous local sidecar art (cover.jpg / folder.jpg / front.jpg / back.jpg).
        album.coverTrack.folderArtUri?.let { sidecarUri ->
            val bmp = HopMediaMetadata.decodeSafeUri(app, sidecarUri, targetPx)
            if (bmp != null) {
                val back = album.coverTrack.backArtUri?.let { HopMediaMetadata.decodeSafeUri(app, it, HopMediaMetadata.DETAIL_500) }
                return@withContext HopResolvedArt(
                    frontThumb = bmp,
                    frontDetail = bmp,
                    backDetail = back,
                    sourceLabel = "Local Folder Cover",
                    provenance = store.readProvenance(album.key),
                )
            }
        }

        // Priority 1 (Cached on disk): Previously retrieved MusicBrainz + CAA art (only when online art is enabled!).
        val settings = HopSettingsStore.load(app)
        if (settings.onlineArtEnabled) {
            val frontRec = store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT, rendition)
                ?: store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT)
            val frontBmp = frontRec?.first?.let { decodeCachedFile(it, targetPx) }
            val backBmp = if (detail) loadCachedArt(album.key, HopArtworkStore.ART_TYPE_BACK, HopMediaMetadata.DETAIL_500) else null
            val labelA = loadCachedArt(album.key, HopArtworkStore.ART_TYPE_LABEL_A, HopMediaMetadata.DETAIL_500)
            val labelB = loadCachedArt(album.key, HopArtworkStore.ART_TYPE_LABEL_B, HopMediaMetadata.DETAIL_500)
            val prov = store.readProvenance(album.key)
            if (frontBmp != null || prov != null) {
                val label = when {
                    prov?.matchKind == "EXACT_EDITION" -> "MusicBrainz · Exact Edition (${prov.confidence}%)"
                    prov?.matchKind == "RELEASE_GROUP" -> "MusicBrainz · Album Fallback (${prov.confidence}%)"
                    prov?.matchKind == "MANUAL" -> "MusicBrainz · User Confirmed"
                    else -> "Cover Art Archive"
                }
                return@withContext HopResolvedArt(
                    frontThumb = frontBmp,
                    frontDetail = frontBmp,
                    backDetail = backBmp,
                    labelSideA = labelA,
                    labelSideB = labelB,
                    sourceLabel = label,
                    provenance = prov,
                    ambiguousCandidates = ambiguousByAlbum[album.key].orEmpty(),
                    isVerifiedVinylLabel = labelA != null || labelB != null,
                )
            }
        }

        HopResolvedArt(
            provenance = store.readProvenance(album.key),
            ambiguousCandidates = ambiguousByAlbum[album.key].orEmpty(),
        )
    }

    /** Enqueues a deduplicated, cancellable online lookup for one visible/selected album when opt-in is enabled. */
    fun requestOnlineEnrichment(context: Context, album: HopAlbum, force: Boolean = false) {
        val app = context.applicationContext
        val settings = HopSettingsStore.load(app)
        if (!settings.onlineArtEnabled) return
        if (inFlight[album.key]?.isActive == true) return
        // Never overwrite a user override or query already-fresh cache unless explicitly forced.
        if (!force) {
            val existing = store.readProvenance(album.key)
            if (existing != null && existing.expiresAt > System.currentTimeMillis()) return
            if (store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT)?.second?.isUserOverride == true) return
        }
        val gen = store.getGeneration()
        val job = scope.launch {
            try {
                enrichAlbumOnline(app, album, gen, settings.artCacheCapBytes)
            } catch (_: CancellationException) {
                // Respect cancellation immediately without writing stale state.
            } finally {
                inFlight.remove(album.key)
            }
        }
        inFlight[album.key] = job
    }

    /** Saves a user-chosen image URI as a permanent manual override (protected from cache eviction & auto-replace). */
    suspend fun setUserOverride(context: Context, albumKey: String, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val bytes = HopMediaMetadata.readBoundedUriBytes(app, uri) ?: return@withContext false
        val mime = HopMediaMetadata.detectImageMime(bytes) ?: return@withContext false
        if (HopMediaMetadata.decodeSafeBitmap(bytes, HopMediaMetadata.DETAIL_500) == null) return@withContext false
        val saved = store.storeAsset(
            albumKey = albumKey, provider = "user", releaseId = albumKey,
            artType = HopArtworkStore.ART_TYPE_FRONT, rendition = "LOCAL",
            bytes = bytes, mimeType = mime, sourceUrl = "user-override",
            rightsStatus = "user-supplied", attribution = "User-selected artwork",
            isUserOverride = true, generation = store.getGeneration(),
            ttlMillis = Long.MAX_VALUE, byteCap = Long.MAX_VALUE,
        ) != null
        if (saved) notifyChanged()
        saved
    }

    /** Applies a user's manual selection from ambiguous MusicBrainz candidates and fetches its CAA art. */
    fun confirmManualCandidate(context: Context, album: HopAlbum, chosen: ScoredMbCandidate) {
        val settings = HopSettingsStore.load(context.applicationContext)
        if (!settings.onlineArtEnabled) return
        val gen = store.getGeneration()
        inFlight[album.key]?.cancel()
        inFlight[album.key] = scope.launch {
            try {
                ambiguousByAlbum.remove(album.key)
                persistAndDownloadCaa(album.key, chosen, matchKind = "MANUAL", gen = gen, capBytes = settings.artCacheCapBytes)
                notifyChanged()
            } finally {
                inFlight.remove(album.key)
            }
        }
    }

    /** Cancels all in-flight enrichment jobs and clears provider cache while preserving user overrides & music files. */
    fun clearProviderCache(): Long {
        cancelAllInFlight()
        ambiguousByAlbum.clear()
        synchronized(memCache) { memCache.evictAll() }
        val freed = store.clearProviderCache()
        notifyChanged()
        return freed
    }

    /** Called immediately when the user turns off online enrichment: stops all background requests and bumps generation. */
    fun onOnlineArtDisabled() {
        cancelAllInFlight()
        store.bumpGeneration()
        ambiguousByAlbum.clear()
        notifyChanged()
    }

    fun cancelAllInFlight() {
        for ((_, job) in inFlight) job.cancel()
        inFlight.clear()
    }

    private suspend fun enrichAlbumOnline(app: Context, album: HopAlbum, gen: Long, capBytes: Long) {
        val tags = HopMediaMetadata.readEmbeddedTags(app, album.coverTrack.uri, decodeArtMaxPx = 0)
        val query = HopAlbumQuery(
            albumKey = album.key,
            albumTitle = tags.album.ifBlank { album.title },
            albumArtist = tags.albumArtist.ifBlank { tags.artist.ifBlank { album.artist } },
            trackCount = album.tracks.size,
            discCount = album.tracks.maxOfOrNull { it.discNumber } ?: 1,
            year = tags.year,
            mbReleaseId = album.coverTrack.mbReleaseId,
            mbReleaseGroupId = album.coverTrack.mbReleaseGroupId,
        )
        if (query.albumTitle.isBlank() || query.albumTitle == "Singles & Loose Records") return

        val (candidates, outcome) = client.searchReleases(query)
        if (outcome !is HopHttpOutcome.Ok) {
            if (outcome is HopHttpOutcome.NotFound) saveNegativeStatus(album.key, "NO_ART", gen, NEGATIVE_TTL_MS)
            else saveNegativeStatus(album.key, "ERROR", gen, ERROR_RETRY_TTL_MS)
            return
        }
        when (val decision = HopMusicBrainzMatcher.decide(query, candidates)) {
            is MbMatchDecision.ExactEdition -> {
                ambiguousByAlbum.remove(album.key)
                persistAndDownloadCaa(album.key, decision.match, "EXACT_EDITION", gen, capBytes)
            }
            is MbMatchDecision.ReleaseGroupFallback -> {
                ambiguousByAlbum.remove(album.key)
                persistAndDownloadCaa(album.key, decision.match, "RELEASE_GROUP", gen, capBytes)
            }
            is MbMatchDecision.Ambiguous -> {
                ambiguousByAlbum[album.key] = decision.candidates
                saveNegativeStatus(album.key, "AMBIGUOUS", gen, NEGATIVE_TTL_MS)
            }
            MbMatchDecision.NoMatch -> saveNegativeStatus(album.key, "NO_ART", gen, NEGATIVE_TTL_MS)
        }
        notifyChanged()
    }

    private suspend fun persistAndDownloadCaa(
        albumKey: String,
        scored: ScoredMbCandidate,
        matchKind: String,
        gen: Long,
        capBytes: Long,
    ) {
        val c = scored.candidate
        val now = System.currentTimeMillis()
        val saved = store.saveProvenance(
            HopAlbumProvenance(
                albumKey = albumKey, provider = "musicbrainz+caa",
                releaseMbid = c.releaseMbid, releaseGroupMbid = c.releaseGroupMbid,
                matchKind = matchKind, confidence = scored.confidence,
                matchedTitle = c.title, matchedArtist = c.artist,
                originalDate = c.originalReleaseDate, editionDate = c.editionDate,
                format = c.mediaFormats.joinToString(", "), country = c.country,
                catalogNumber = c.catalogNumbers.firstOrNull().orEmpty(),
                status = "MATCHED", generation = gen, fetchedAt = now, expiresAt = now + POSITIVE_TTL_MS,
            ),
        )
        if (!saved) return
        val useGroup = matchKind == "RELEASE_GROUP" && c.releaseGroupMbid.isNotEmpty()
        val id = if (useGroup) c.releaseGroupMbid else c.releaseMbid
        val (inv, caaRes) = client.fetchCaaInventory(id, releaseGroup = useGroup, releaseIsVerifiedVinyl = !useGroup && c.isVinyl)
        val inventory = inv ?: if (!useGroup && c.releaseGroupMbid.isNotEmpty() && caaRes is HopHttpOutcome.NotFound) {
            client.fetchCaaInventory(c.releaseGroupMbid, releaseGroup = true, releaseIsVerifiedVinyl = false).first
        } else null
        if (inventory == null) return

        downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_FRONT, "250", inventory.front250Url, gen, capBytes)
        downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_FRONT, "500", inventory.front500Url, gen, capBytes)
        downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_BACK, "500", inventory.back500Url, gen, capBytes)
        if (inventory.labelVerifiedVinyl) {
            downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_LABEL_A, "500", inventory.labelSideAUrl, gen, capBytes)
            downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_LABEL_B, "500", inventory.labelSideBUrl, gen, capBytes)
        }
    }

    private suspend fun downloadAndStore(
        albumKey: String,
        releaseId: String,
        artType: String,
        rendition: String,
        url: String?,
        gen: Long,
        capBytes: Long,
    ) {
        if (url.isNullOrBlank()) return
        val res = client.fetchImage(url)
        if (res is HopHttpOutcome.Ok) {
            store.storeAsset(
                albumKey = albumKey, provider = "coverartarchive", releaseId = releaseId,
                artType = artType, rendition = rendition, bytes = res.bytes, mimeType = res.contentType,
                sourceUrl = res.finalUrl, rightsStatus = "copyright-owner-personal-cache",
                attribution = "Cover Art Archive / MusicBrainz", isUserOverride = false,
                generation = gen, ttlMillis = POSITIVE_TTL_MS, byteCap = capBytes,
            )
        }
    }

    private fun saveNegativeStatus(albumKey: String, status: String, gen: Long, ttlMs: Long) {
        val now = System.currentTimeMillis()
        store.saveProvenance(
            HopAlbumProvenance(
                albumKey = albumKey, provider = "musicbrainz", releaseMbid = "", releaseGroupMbid = "",
                matchKind = "NONE", confidence = 0, matchedTitle = "", matchedArtist = "",
                originalDate = "", editionDate = "", format = "", country = "", catalogNumber = "",
                status = status, generation = gen, fetchedAt = now, expiresAt = now + ttlMs,
            ),
        )
    }

    private fun loadCachedArt(albumKey: String, artType: String, targetPx: Int): ImageBitmap? =
        store.findAssetFile(albumKey, artType)?.first?.let { decodeCachedFile(it, targetPx) }

    private fun decodeCachedFile(file: File, targetPx: Int): ImageBitmap? {
        val cacheKey = "${file.absolutePath}:$targetPx"
        synchronized(memCache) { memCache.get(cacheKey) }?.let { return it }
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val bmp = HopMediaMetadata.decodeSafeBitmap(bytes, targetPx)?.asImageBitmap() ?: return null
        synchronized(memCache) { memCache.put(cacheKey, bmp) }
        return bmp
    }

    private fun notifyChanged() { _version.value = _version.value + 1L }

    companion object {
        private const val POSITIVE_TTL_MS = 30L * 24 * 60 * 60 * 1000 // 30 days
        private const val NEGATIVE_TTL_MS = 7L * 24 * 60 * 60 * 1000  // 7 days for 404/no-art
        private const val ERROR_RETRY_TTL_MS = 15L * 60 * 1000        // 15 minutes for transient failure
        @Volatile private var instance: HopArtworkRepository? = null

        fun shared(context: Context): HopArtworkRepository =
            instance ?: synchronized(this) {
                instance ?: HopArtworkRepository(
                    store = HopArtworkStore(context.applicationContext),
                    client = HopArtworkClient(context.applicationContext),
                ).also { instance = it }
            }
    }
}
