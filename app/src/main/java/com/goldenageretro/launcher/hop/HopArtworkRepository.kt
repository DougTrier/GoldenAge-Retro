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
import kotlinx.coroutines.CoroutineStart
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Live progress of a user-triggered crate-wide artwork scrape (`🎨 Scrape Art`). */
internal data class HopScrapeStatus(
    val active: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
)

/** Resolved artwork bundle for one album/record with explicit provenance and per-medium physical scans. */
internal data class HopResolvedArt(
    val frontThumb: ImageBitmap? = null,
    val frontDetail: ImageBitmap? = null,
    val backDetail: ImageBitmap? = null,
    val labelSideA: ImageBitmap? = null,
    val labelSideB: ImageBitmap? = null,
    val cdFrontDetail: ImageBitmap? = null,
    val cdBackDetail: ImageBitmap? = null,
    val cdDiscArt: ImageBitmap? = null,
    val cassetteCaseFront: ImageBitmap? = null,
    val cassetteCaseBack: ImageBitmap? = null,
    val cassetteArtA: ImageBitmap? = null,
    val cassetteArtB: ImageBitmap? = null,
    val sourceLabel: String = "GoldenAge Records",
    val provenance: HopAlbumProvenance? = null,
    val ambiguousCandidates: List<ScoredMbCandidate> = emptyList(),
    val isUserOverride: Boolean = false,
    val isVerifiedVinylLabel: Boolean = false,
) {
    fun vinylLabel(sideB: Boolean): ImageBitmap? = when {
        !isVerifiedVinylLabel -> null
        sideB -> labelSideB
        else -> labelSideA
    }
}

// Old provider entries lack evidence of an explicit side and can include ambiguous "Side A/B" scans.
internal const val LABEL_RENDITION = "500-side-v2"

internal fun matchesVinylEdition(key: String, type: String, release: String, matchKind: String): Boolean =
    release.isNotBlank() && (matchKind == "EXACT_EDITION" || matchKind == "MANUAL") &&
        key == "coverartarchive:$release:$type:$LABEL_RENDITION"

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
    private val scope = CoroutineScope(SupervisorJob() + HopBackground.online)
    private val queue = HopArtQueue()
    private val revisions = HopArtVersions()

    @Composable
    fun albumVersion(key: String?): Long {
        val id = key.orEmpty()
        val cell = remember(this, id) { MutableStateFlow(_version.value) }
        DisposableEffect(this, id) {
            revisions.attach(id, cell)
            onDispose { revisions.detach(id, cell) }
        }
        return cell.collectAsState().value
    }

    fun playbackPriority(active: Boolean) {
        queue.pause(active)
        if (active) cancelAllInFlight()
    }
    private val memCache = object : LruCache<String, ImageBitmap>(20 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.width.toLong() * value.height.toLong() * 4L).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version
    private val _scrapeStatus = MutableStateFlow(HopScrapeStatus())
    val scrapeStatus: StateFlow<HopScrapeStatus> = _scrapeStatus
    private val batchScrapeLock = Any()
    @Volatile private var batchScrapeJob: Job? = null
    private val ambiguousByAlbum = ConcurrentHashMap<String, List<ScoredMbCandidate>>()

    /** Releases transient decoded artwork bitmaps & candidate lists when leaving The Hop. */
    fun clearMemoryCaches() {
        synchronized(memCache) { memCache.evictAll() }
        ambiguousByAlbum.clear()
    }

    /** Immediately returns cached/local artwork without blocking audio or UI; optionally triggers online lookup. */
    suspend fun resolveLocalFirst(context: Context, album: HopAlbum, detail: Boolean = false): HopResolvedArt = withContext(HopBackground.artwork) {
        val app = context.applicationContext
        val targetPx = if (detail) HopMediaMetadata.DETAIL_500 else HopMediaMetadata.THUMB_250
        val rendition = if (detail) "500" else "250"
        val extras = resolveMediumExtras(app, album, loadDetail = detail)

        // Priority 0A: User-selected manual override (never overwritten automatically!).
        store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT)?.takeIf { it.second.isUserOverride }?.let { (file, _) ->
            val bmp = decodeCachedFile(file, targetPx)
            if (bmp != null) {
                return@withContext extras.copy(
                    frontThumb = bmp,
                    frontDetail = bmp,
                    sourceLabel = "User Override",
                    provenance = store.readProvenance(album.key),
                    isUserOverride = true,
                )
            }
        }

        // Priority 0B: Local embedded tag artwork (ID3 APIC / FLAC PICTURE / MP4 covr).
        val embedded = if (album.coverTrack.canReadLocalTags() && !queue.paused) {
            HopMediaMetadata.readEmbeddedTags(app, album.coverTrack.uri, decodeArtMaxPx = targetPx)
        } else LocalTagSnapshot()
        if (embedded.embeddedArt != null) {
            return@withContext extras.copy(
                frontThumb = embedded.embeddedArt,
                frontDetail = embedded.embeddedArt,
                sourceLabel = "Embedded Tag Art",
                provenance = store.readProvenance(album.key),
                ambiguousCandidates = ambiguousByAlbum[album.key].orEmpty(),
            )
        }

        // Priority 0C: Unambiguous local sidecar art (cover.jpg / folder.jpg / front.jpg / back.jpg / labels / CD / cassette).
        album.coverTrack.folderArtUri?.let { sidecarUri ->
            val bmp = decodeCachedUri(app, sidecarUri, targetPx)
            if (bmp != null) {
                return@withContext extras.copy(
                    frontThumb = bmp,
                    frontDetail = bmp,
                    sourceLabel = "Local Folder Cover",
                    provenance = store.readProvenance(album.key),
                    ambiguousCandidates = ambiguousByAlbum[album.key].orEmpty(),
                )
            }
        }

        // Priority 1 (Cached on disk): Previously fetched or explicitly requested MusicBrainz + CAA art (`INV-GB-17`).
        // Rendering already-cached artwork NEVER hits the network, so a one-time Scrape/Find Art fetch remains
        // visible even when automatic online lookups are disabled.
        val frontRec = store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT, rendition)
            ?: store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT)
        val frontBmp = frontRec?.first?.let { decodeCachedFile(it, targetPx) }
        val prov = store.readProvenance(album.key)
        if (allowRenderCachedProviderArt(frontBmp != null || prov != null)) {
            val label = when {
                prov?.matchKind == "EXACT_EDITION" -> "MusicBrainz · Exact Edition (${prov.confidence}%)"
                prov?.matchKind == "RELEASE_GROUP" -> "MusicBrainz · Album Fallback (${prov.confidence}%)"
                prov?.matchKind == "MANUAL" -> "MusicBrainz · User Confirmed"
                else -> "Cover Art Archive"
            }
            return@withContext extras.copy(
                frontThumb = frontBmp,
                frontDetail = frontBmp,
                sourceLabel = label,
                provenance = prov,
                ambiguousCandidates = ambiguousByAlbum[album.key].orEmpty(),
            )
        }

        extras.copy(
            provenance = store.readProvenance(album.key),
            ambiguousCandidates = ambiguousByAlbum[album.key].orEmpty(),
        )
    }

    private fun resolveMediumExtras(app: Context, album: HopAlbum, loadDetail: Boolean): HopResolvedArt {
        val sc = album.coverTrack.sidecars
        val px = if (loadDetail) HopMediaMetadata.DETAIL_500 else HopMediaMetadata.THUMB_250
        val back = if (loadDetail) {
            album.coverTrack.backArtUri?.let { decodeCachedUri(app, it, HopMediaMetadata.DETAIL_500) }
                ?: loadCachedArt(album.key, HopArtworkStore.ART_TYPE_BACK, HopMediaMetadata.DETAIL_500)
        } else null
        val edition = store.readProvenance(album.key)
        fun cachedLabel(type: String): ImageBitmap? {
            val (file, entry) = store.findAssetFile(album.key, type) ?: return null
            if (!entry.isUserOverride && (edition == null || edition.status != "MATCHED" ||
                    !matchesVinylEdition(entry.cacheKey, type, edition.releaseMbid, edition.matchKind))) return null
            return decodeCachedFile(file, px)
        }
        val labelA = sc.labelA?.let { decodeCachedUri(app, it, px) } ?: cachedLabel(HopArtworkStore.ART_TYPE_LABEL_A)
        val labelB = sc.labelB?.let { decodeCachedUri(app, it, px) } ?: cachedLabel(HopArtworkStore.ART_TYPE_LABEL_B)
        val cdFront = sc.cdFront?.let { decodeCachedUri(app, it, px) }
        val cdBack = if (loadDetail) sc.cdBack?.let { decodeCachedUri(app, it, HopMediaMetadata.DETAIL_500) } else null
        val cdDisc = sc.cdDisc?.let { decodeCachedUri(app, it, px) }
            ?: loadCachedArt(album.key, HopArtworkStore.ART_TYPE_CD_DISC, px)
        val cassCaseFront = sc.cassetteCaseFront?.let { decodeCachedUri(app, it, px) }
            ?: loadCachedArt(album.key, HopArtworkStore.ART_TYPE_CASSETTE_CASE_FRONT, px)
        val cassCaseBack = if (loadDetail) {
            sc.cassetteCaseBack?.let { decodeCachedUri(app, it, HopMediaMetadata.DETAIL_500) }
                ?: loadCachedArt(album.key, HopArtworkStore.ART_TYPE_CASSETTE_CASE_BACK, HopMediaMetadata.DETAIL_500)
        } else null
        val cassA = sc.cassetteA?.let { decodeCachedUri(app, it, px) }
            ?: loadCachedArt(album.key, HopArtworkStore.ART_TYPE_CASSETTE_A, px)
        val cassB = sc.cassetteB?.let { decodeCachedUri(app, it, px) }
            ?: loadCachedArt(album.key, HopArtworkStore.ART_TYPE_CASSETTE_B, px)
        return HopResolvedArt(
            backDetail = back,
            labelSideA = labelA,
            labelSideB = labelB,
            cdFrontDetail = cdFront,
            cdBackDetail = cdBack,
            cdDiscArt = cdDisc,
            cassetteCaseFront = cassCaseFront,
            cassetteCaseBack = cassCaseBack,
            cassetteArtA = cassA,
            cassetteArtB = cassB,
            isVerifiedVinylLabel = labelA != null || labelB != null,
        )
    }

    /**
     * Enqueues a deduplicated, cancellable online lookup for one visible/selected album.
     * Automatic lookups (`oneOffExplicit = false`) are strictly gated by `settings.onlineArtEnabled`;
     * explicit user-triggered `Find Art` (`oneOffExplicit = true`) performs a single lookup WITHOUT mutating settings.
     */
    fun requestOnlineEnrichment(
        context: Context,
        album: HopAlbum,
        force: Boolean = false,
        oneOffExplicit: Boolean = false,
    ) {
        val app = context.applicationContext
        queue.submit(scope, album.key) {
            val settings = HopSettingsStore.load(app)
            if (!allowOnlineLookup(settings.onlineArtEnabled, oneOffExplicit)) return@submit
            if (!force) {
                val existing = store.readProvenance(album.key)
                if (existing != null && existing.expiresAt > System.currentTimeMillis()) return@submit
                if (store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT)?.second?.isUserOverride == true) return@submit
            }
            currentCoroutineContext().ensureActive()
            enrichAlbumOnline(app, album, store.getGeneration(), settings.artCacheCapBytes)
        }
    }

    /** Saves a user-chosen image URI as a permanent manual override (protected from cache eviction & auto-replace). */
    suspend fun setUserOverride(context: Context, albumKey: String, uri: Uri): Boolean = withContext(HopBackground.artwork) {
        val app = context.applicationContext
        val bytes = HopMediaMetadata.readBoundedUriBytes(app, uri) ?: return@withContext false
        val mime = HopMediaMetadata.detectImageMime(bytes) ?: return@withContext false
        val checkBmp = HopMediaMetadata.decodeSafeBitmap(bytes, HopMediaMetadata.DETAIL_500) ?: return@withContext false
        checkBmp.recycle()
        val saved = store.storeAsset(
            albumKey = albumKey, provider = "user", releaseId = albumKey,
            artType = HopArtworkStore.ART_TYPE_FRONT, rendition = "LOCAL",
            bytes = bytes, mimeType = mime, sourceUrl = "user-override",
            rightsStatus = "user-supplied", attribution = "User-selected artwork",
            isUserOverride = true, generation = store.getGeneration(),
            ttlMillis = Long.MAX_VALUE, byteCap = Long.MAX_VALUE,
        ) != null
        if (saved) notifyChanged(albumKey)
        saved
    }

    /** Applies a user's explicit manual selection from ambiguous MusicBrainz candidates (`INV-GB-17`). */
    fun confirmManualCandidate(
        context: Context,
        album: HopAlbum,
        chosen: ScoredMbCandidate,
        oneOffExplicit: Boolean = true,
    ) {
        val settings = HopSettingsStore.load(context.applicationContext)
        if (!allowConfirmManualCandidate(settings.onlineArtEnabled, oneOffExplicit)) return
        val gen = store.getGeneration()
        queue.submit(scope, album.key) {
            ambiguousByAlbum.remove(album.key)
            persistAndDownloadCaa(album.key, chosen, matchKind = "MANUAL", gen = gen, capBytes = settings.artCacheCapBytes)
            notifyChanged(album.key)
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

    /**
     * Triggers a sequential background scrape of Front/Back covers and Vinyl center labels for albums/CDs/cassettes
     * in the crate. When [oneOffExplicit] is true (explicit `🎨 Scrape Art` button), executes a single pass WITHOUT
     * mutating or permanently enabling an opted-out `onlineArtEnabled = false` preference (R02).
     */
    fun scrapeCrateArt(
        context: Context,
        albums: List<HopAlbum>,
        force: Boolean = true,
        oneOffExplicit: Boolean = false,
    ) {
        if (albums.isEmpty() || queue.paused) return
        val app = context.applicationContext
        val settings = HopSettingsStore.load(app)
        if (!allowOnlineLookup(settings.onlineArtEnabled, oneOffExplicit)) return
        lateinit var created: Job
        created = scope.launch(start = CoroutineStart.LAZY) {
            fun isCurrentBatch(): Boolean = synchronized(batchScrapeLock) { batchScrapeJob === created }
            var completed = 0
            var total = 0
            try {
                val gen = store.getGeneration()
                val targets = albums.filter { album ->
                    currentCoroutineContext().ensureActive()
                    val isOverride = store.findAssetFile(album.key, HopArtworkStore.ART_TYPE_FRONT)?.second?.isUserOverride == true
                    if (isOverride) return@filter false
                    if (force) return@filter true
                    val existing = store.readProvenance(album.key)
                    existing == null || existing.expiresAt <= System.currentTimeMillis()
                }
                total = targets.size
                if (targets.isEmpty()) {
                    if (isCurrentBatch()) _scrapeStatus.value = HopScrapeStatus(active = false, done = albums.size, total = albums.size)
                    return@launch
                }
                if (isCurrentBatch()) _scrapeStatus.value = HopScrapeStatus(active = true, done = 0, total = total)
                for (album in targets) {
                    currentCoroutineContext().ensureActive()
                    enrichAlbumOnline(app, album, gen, settings.artCacheCapBytes)
                    completed++
                    if (isCurrentBatch()) _scrapeStatus.value = HopScrapeStatus(active = true, done = completed, total = total)
                }
            } catch (_: CancellationException) {
                // Respect cancellation immediately.
            } finally {
                synchronized(batchScrapeLock) {
                    if (batchScrapeJob === created) {
                        batchScrapeJob = null
                        _scrapeStatus.value = HopScrapeStatus(active = false, done = completed, total = total)
                    }
                }
            }
        }
        val prev = synchronized(batchScrapeLock) {
            batchScrapeJob.also { batchScrapeJob = created }
        }
        prev?.cancel()
        created.start()
    }

    fun cancelAllInFlight() {
        val prevBatch = synchronized(batchScrapeLock) {
            batchScrapeJob.also { batchScrapeJob = null }
        }
        prevBatch?.cancel()
        _scrapeStatus.value = HopScrapeStatus()
        queue.cancel()
    }

    private suspend fun enrichAlbumOnline(app: Context, album: HopAlbum, gen: Long, capBytes: Long) {
        val tags = if (album.coverTrack.canReadLocalTags() && !queue.paused) {
            HopMediaMetadata.readEmbeddedTags(app, album.coverTrack.uri, decodeArtMaxPx = 0)
        } else LocalTagSnapshot()
        val query = buildOutboundAlbumQuery(
            albumKey = album.key,
            tagAlbum = tags.album,
            tagAlbumArtist = tags.albumArtist,
            tagArtist = tags.artist,
            tagYear = tags.year,
            fallbackAlbumTitle = album.title,
            fallbackArtist = album.artist,
            trackCount = album.tracks.size,
            discCount = album.tracks.maxOfOrNull { it.discNumber } ?: 1,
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
                if (ambiguousByAlbum.size >= MAX_AMBIGUOUS_ENTRIES) {
                    ambiguousByAlbum.keys().asSequence().firstOrNull()?.let { ambiguousByAlbum.remove(it) }
                }
                ambiguousByAlbum[album.key] = decision.candidates
                saveNegativeStatus(album.key, "AMBIGUOUS", gen, NEGATIVE_TTL_MS)
            }
            MbMatchDecision.NoMatch -> saveNegativeStatus(album.key, "NO_ART", gen, NEGATIVE_TTL_MS)
        }
        notifyChanged(album.key)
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
        if (inventory.labelVerifiedVinyl && !useGroup && inventory.releaseMbid == c.releaseMbid &&
            canIdentifyVinylSides(c.discCount, c.mediaFormats)) {
            downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_LABEL_A, LABEL_RENDITION, inventory.labelSideAUrl, gen, capBytes)
            downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_LABEL_B, LABEL_RENDITION, inventory.labelSideBUrl, gen, capBytes)
        }
        downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_CD_DISC, "500", inventory.cdDiscUrl, gen, capBytes)
        downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_CASSETTE_A, "500", inventory.cassetteAUrl, gen, capBytes)
        downloadAndStore(albumKey, id, HopArtworkStore.ART_TYPE_CASSETTE_B, "500", inventory.cassetteBUrl, gen, capBytes)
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

    private fun decodeCachedUri(app: Context, uri: Uri, targetPx: Int): ImageBitmap? {
        val cacheKey = "uri:$uri:$targetPx"
        synchronized(memCache) { memCache.get(cacheKey) }?.let { return it }
        if (queue.paused) return null
        val bmp = HopMediaMetadata.decodeSafeUri(app, uri, targetPx) ?: return null
        synchronized(memCache) { memCache.put(cacheKey, bmp) }
        return bmp
    }

    private fun decodeCachedFile(file: File, targetPx: Int): ImageBitmap? {
        val cacheKey = "${file.absolutePath}:$targetPx"
        synchronized(memCache) { memCache.get(cacheKey) }?.let { return it }
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val bmp = HopMediaMetadata.decodeSafeBitmap(bytes, targetPx)?.asImageBitmap() ?: return null
        synchronized(memCache) { memCache.put(cacheKey, bmp) }
        return bmp
    }

    @Synchronized private fun notifyChanged(albumKey: String? = null) {
        _version.update { it + 1L }
        revisions.publish(albumKey, _version.value)
    }

    companion object {
        private const val MAX_AMBIGUOUS_ENTRIES = 128
        private const val POSITIVE_TTL_MS = 30L * 24 * 60 * 60 * 1000 // 30 days
        private const val NEGATIVE_TTL_MS = 7L * 24 * 60 * 60 * 1000  // 7 days for 404/no-art
        private const val ERROR_RETRY_TTL_MS = 15L * 60 * 1000        // 15 minutes for transient failure
        @Volatile private var instance: HopArtworkRepository? = null

        /**
         * Explicit opt-out gate (`R02`): automatic lookups run ONLY when `onlineArtEnabled` is true;
         * explicit one-off user triggers (`Scrape Art` / `Find Art`) run once WITHOUT persisting `onlineArtEnabled = true`.
         */
        internal fun allowOnlineLookup(onlineArtEnabled: Boolean, oneOffExplicit: Boolean): Boolean =
            onlineArtEnabled || oneOffExplicit

        internal fun parseFallbackFolderMeta(rawTitle: String, rawArtist: String, rawYear: String): Triple<String, String, String> {
            var title = rawTitle.trim().removePrefix("!").trim()
            var artist = rawArtist.trim()
            var year = rawYear.trim()
            val yearPrefix = Regex("""^[\[(]((?:19|20)\d{2})[\])]\s*[-–]?\s*(.+)$""").matchEntire(title)
            if (yearPrefix != null) {
                if (year.isBlank()) year = yearPrefix.groupValues[1]
                title = yearPrefix.groupValues[2].trim()
            }
            val dashIdx = title.indexOf(" - ")
            if (dashIdx > 0) {
                val left = title.substring(0, dashIdx).trim()
                val right = title.substring(dashIdx + 3).trim()
                if (artist.isBlank() && left.isNotBlank() && right.isNotBlank()) {
                    artist = left
                    title = right
                } else if (artist.isNotBlank() && left.equals(artist, ignoreCase = true) && right.isNotBlank()) {
                    title = right
                }
            }
            return Triple(title, artist, year)
        }

        internal fun buildOutboundAlbumQuery(
            albumKey: String,
            tagAlbum: String,
            tagAlbumArtist: String,
            tagArtist: String,
            tagYear: String,
            fallbackAlbumTitle: String,
            fallbackArtist: String,
            trackCount: Int = 0,
            discCount: Int = 1,
            mbReleaseId: String? = null,
            mbReleaseGroupId: String? = null,
        ): HopAlbumQuery {
            val rawTitle = tagAlbum.ifBlank { fallbackAlbumTitle }
            val rawArtist = tagAlbumArtist.ifBlank { tagArtist.ifBlank { fallbackArtist } }
            val (cleanTitle, cleanArtist, cleanYear) = parseFallbackFolderMeta(rawTitle, rawArtist, tagYear)
            val label = HopAlbumIdentity.clean(cleanTitle, cleanArtist)
            return HopAlbumQuery(
                albumKey = albumKey,
                albumTitle = label.title,
                albumArtist = cleanArtist,
                trackCount = trackCount,
                discCount = maxOf(discCount, label.discs),
                year = cleanYear.ifBlank { label.year },
                mbReleaseId = mbReleaseId,
                mbReleaseGroupId = mbReleaseGroupId,
            )
        }

        /** Separates permission to render already-fetched cached artwork from automatic network lookup (`INV-GB-17`). */
        internal fun allowRenderCachedProviderArt(hasCachedAssetOrProvenance: Boolean): Boolean =
            hasCachedAssetOrProvenance

        /** Allows explicit manual candidate confirmation under one-off user intent without enabling automatic lookups (`INV-GB-17`). */
        internal fun allowConfirmManualCandidate(onlineArtEnabled: Boolean, oneOffExplicit: Boolean): Boolean =
            allowOnlineLookup(onlineArtEnabled, oneOffExplicit)

        fun shared(context: Context): HopArtworkRepository =
            instance ?: synchronized(this) {
                instance ?: HopArtworkRepository(
                    store = HopArtworkStore(context.applicationContext),
                    client = HopArtworkClient(context.applicationContext),
                ).also { instance = it }
            }
    }
}
