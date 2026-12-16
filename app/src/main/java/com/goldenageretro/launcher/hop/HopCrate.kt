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
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Optional local sidecar artwork URIs discovered inside the track's authorized SAF album folder. */
internal data class HopSidecarUris(
    val labelA: Uri? = null,
    val labelB: Uri? = null,
    val cdFront: Uri? = null,
    val cdBack: Uri? = null,
    val cdDisc: Uri? = null,
    val cassetteCaseFront: Uri? = null,
    val cassetteCaseBack: Uri? = null,
    val cassetteA: Uri? = null,
    val cassetteB: Uri? = null,
) {
    fun mergeFallback(parent: HopSidecarUris): HopSidecarUris = HopSidecarUris(
        labelA = labelA ?: parent.labelA,
        labelB = labelB ?: parent.labelB,
        cdFront = cdFront ?: parent.cdFront,
        cdBack = cdBack ?: parent.cdBack,
        cdDisc = cdDisc ?: parent.cdDisc,
        cassetteCaseFront = cassetteCaseFront ?: parent.cassetteCaseFront,
        cassetteCaseBack = cassetteCaseBack ?: parent.cassetteCaseBack,
        cassetteA = cassetteA ?: parent.cassetteA,
        cassetteB = cassetteB ?: parent.cassetteB,
    )
}

/** One audio file in the crate, with optional cached folder & tag metadata for album grouping and matching. */
internal data class HopTrack(
    val uri: Uri,
    val fileName: String,
    val title: String = fileName.substringBeforeLast('.'),
    val artist: String = "",
    val album: String = "",
    val trackNumber: Int = 0,
    val discNumber: Int = 1,
    val folderArtUri: Uri? = null,
    val albumArtist: String = "",
    val year: String = "",
    val backArtUri: Uri? = null,
    val mbReleaseId: String? = null,
    val mbReleaseGroupId: String? = null,
    val durationSeconds: Double = 0.0,
    val sidecars: HopSidecarUris = HopSidecarUris(),
)

/** Physical playback medium inferred from verified pressing tags / MusicBrainz metadata (never guessed arbitrarily). */
internal enum class HopPhysicalMedium { VINYL_LP, VINYL_SINGLE, CD, UNKNOWN }

/** One grouped album in the Record Crate, split into virtual Side A / Side B when 4+ tracks are present. */
internal data class HopAlbum(
    val key: String,
    val title: String,
    val artist: String,
    val tracks: List<HopTrack>,
    val sideA: List<HopTrack>,
    val sideB: List<HopTrack>,
    val coverTrack: HopTrack,
)

/** What the file & artwork pipeline resolved for this record, including optional verified vinyl center label. */
internal class HopRecordInfo(
    val title: String,
    val artist: String,
    val art: ImageBitmap?,
    val album: String = "",
    val backArt: ImageBitmap? = null,
    val labelArt: ImageBitmap? = null,
    val artSourceLabel: String = "GoldenAge Records",
    val isVerifiedVinylLabel: Boolean = false,
)

/**
 * The Record Crate: recursively discovers supported audio files under one SAF music folder, persists a fast
 * lightweight index for instant reopening and Time Machine song matching, and groups tracks into Albums & Sides.
 */
internal object HopCrate {
    private const val PREFS = "goldenage-hop"
    private const val KEY_FOLDER = "crate-folder"
    private const val INDEX_FILE = "hop-crate-index.json"
    private const val MAX_ART_PIXELS = 512
    private const val MAX_SCAN_DEPTH = 4
    private const val MAX_SCAN_FILES = 2000
    private val EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav")
    private val PLAYLIST_EXTENSIONS = setOf("m3u", "m3u8", "pls", "cue", "xspf", "asx", "wpl")
    private val COVER_NAMES = setOf("cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "folder.jpg", "folder.jpeg",
        "folder.png", "front.jpg", "front.png", "album.jpg", "album.png")
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun savedFolder(context: Context): Uri? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FOLDER, null)?.let(Uri::parse)

    fun savedFolderLabel(context: Context): String? {
        val uri = savedFolder(context) ?: return null
        val raw = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: uri.lastPathSegment ?: return uri.toString()
        return raw.substringAfter(':', raw).ifBlank { raw }
    }

    /** Where the folder picker opens: the crate already chosen, or the device's Music folder the first time. */
    fun pickerStart(context: Context): Uri = savedFolder(context)
        ?: DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Music")

    /** Keeps read access to [folder] across restarts and lets go of the folder it replaces. */
    fun remember(context: Context, folder: Uri) {
        val app = context.applicationContext
        val resolver = app.contentResolver
        val previous = savedFolder(app)
        runCatching { resolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        if (previous != null && previous != folder) {
            runCatching { resolver.releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_FOLDER, folder.toString()) }
    }

    /** Loads cached tracks for [folder] immediately if present, avoiding scan latency on revisit. */
    fun loadCachedIndex(context: Context, folder: Uri): List<HopTrack>? {
        val file = File(context.applicationContext.cacheDir, INDEX_FILE)
        if (!file.isFile) return null
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            if (root.optString("folder") != folder.toString()) return null
            val arr = root.optJSONArray("tracks") ?: return null
            val out = ArrayList<HopTrack>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val uriStr = obj.optString("uri")
                val name = obj.optString("name")
                if (uriStr.isBlank() || name.isBlank()) continue
                if (name.substringAfterLast('.', "").lowercase(Locale.US) in PLAYLIST_EXTENSIONS) continue
                val artStr = obj.optString("artUri").takeIf { it.isNotBlank() }
                out.add(
                    HopTrack(
                        uri = Uri.parse(uriStr),
                        fileName = name,
                        title = obj.optString("title").ifBlank { name.substringBeforeLast('.') },
                        artist = obj.optString("artist"),
                        album = obj.optString("album"),
                        trackNumber = obj.optInt("track", 0),
                        discNumber = obj.optInt("disc", 1),
                        folderArtUri = artStr?.let(Uri::parse),
                        albumArtist = obj.optString("albumArtist"),
                        year = obj.optString("year"),
                        backArtUri = obj.optString("backArtUri").takeIf { it.isNotBlank() }?.let(Uri::parse),
                        mbReleaseId = HopMediaMetadata.validMbid(obj.optString("mbReleaseId")),
                        mbReleaseGroupId = HopMediaMetadata.validMbid(obj.optString("mbReleaseGroupId")),
                        durationSeconds = obj.optDouble("dur", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                        sidecars = readSidecarsFromJson(obj),
                    ),
                )
            }
            out
        }.getOrNull()
    }

    private fun readSidecarsFromJson(obj: JSONObject): HopSidecarUris {
        fun u(k: String): Uri? = obj.optString(k).takeIf { it.isNotBlank() }?.let(Uri::parse)
        return HopSidecarUris(
            labelA = u("labelAUri"),
            labelB = u("labelBUri"),
            cdFront = u("cdFrontUri"),
            cdBack = u("cdBackUri"),
            cdDisc = u("cdDiscUri"),
            cassetteCaseFront = u("cassCaseFrontUri"),
            cassetteCaseBack = u("cassCaseBackUri"),
            cassetteA = u("cassAUri"),
            cassetteB = u("cassBUri"),
        )
    }

    private fun saveCachedIndex(context: Context, folder: Uri, tracks: List<HopTrack>) {
        runCatching {
            val arr = JSONArray()
            for (t in tracks) {
                arr.put(
                    JSONObject()
                        .put("uri", t.uri.toString())
                        .put("name", t.fileName)
                        .put("title", t.title)
                        .put("artist", t.artist)
                        .put("album", t.album)
                        .put("track", t.trackNumber)
                        .put("disc", t.discNumber)
                        .put("artUri", t.folderArtUri?.toString().orEmpty())
                        .put("albumArtist", t.albumArtist)
                        .put("year", t.year)
                        .put("backArtUri", t.backArtUri?.toString().orEmpty())
                        .put("mbReleaseId", t.mbReleaseId.orEmpty())
                        .put("mbReleaseGroupId", t.mbReleaseGroupId.orEmpty())
                        .put("dur", t.durationSeconds)
                        .put("labelAUri", t.sidecars.labelA?.toString().orEmpty())
                        .put("labelBUri", t.sidecars.labelB?.toString().orEmpty())
                        .put("cdFrontUri", t.sidecars.cdFront?.toString().orEmpty())
                        .put("cdBackUri", t.sidecars.cdBack?.toString().orEmpty())
                        .put("cdDiscUri", t.sidecars.cdDisc?.toString().orEmpty())
                        .put("cassCaseFrontUri", t.sidecars.cassetteCaseFront?.toString().orEmpty())
                        .put("cassCaseBackUri", t.sidecars.cassetteCaseBack?.toString().orEmpty())
                        .put("cassAUri", t.sidecars.cassetteA?.toString().orEmpty())
                        .put("cassBUri", t.sidecars.cassetteB?.toString().orEmpty()),
                )
            }
            val payload = JSONObject().put("folder", folder.toString()).put("tracks", arr)
            val tmp = File(context.applicationContext.cacheDir, "$INDEX_FILE.tmp")
            val dst = File(context.applicationContext.cacheDir, INDEX_FILE)
            tmp.writeText(payload.toString(), Charsets.UTF_8)
            tmp.renameTo(dst)
        }
    }

    /** Recursively lists supported audio files inside [folder], capturing folder cover art and album hints. */
    suspend fun list(context: Context, folder: Uri): List<HopTrack>? = withContext(Dispatchers.IO) {
        runCatching {
            val rootId = DocumentsContract.getTreeDocumentId(folder)
            val found = ArrayList<HopTrack>()
            scanDir(context, folder, rootId, depth = 0, parentLabel = "", found = found)
            val sorted = found.sortedWith(
                compareBy<HopTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.album }
                    .thenBy { it.discNumber }
                    .thenBy { it.trackNumber }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.fileName },
            )
            saveCachedIndex(context, folder, sorted)
            sorted
        }.getOrNull()
    }

    private fun scanDir(
        context: Context,
        treeUri: Uri,
        docId: String,
        depth: Int,
        parentLabel: String,
        found: MutableList<HopTrack>,
        parentFront: Uri? = null,
        parentBack: Uri? = null,
        parentSidecars: HopSidecarUris = HopSidecarUris(),
        inheritParentArt: Boolean = false,
    ) {
        if (depth > MAX_SCAN_DEPTH || found.size >= MAX_SCAN_FILES) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val subdirs = ArrayList<Pair<String, String>>()
        val localAudio = ArrayList<Pair<String, String>>()
        var folderArt: Uri? = null
        var backArt: Uri? = null
        var labelA: Uri? = null
        var labelB: Uri? = null
        var cdFront: Uri? = null
        var cdBack: Uri? = null
        var cdDisc: Uri? = null
        var cassCaseFront: Uri? = null
        var cassCaseBack: Uri? = null
        var cassA: Uri? = null
        var cassB: Uri? = null
        context.contentResolver.query(childrenUri, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1).orEmpty()
                val mime = cursor.getString(2)
                val lower = name.lowercase(Locale.US)
                fun docUri() = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                when {
                    mime == DocumentsContract.Document.MIME_TYPE_DIR -> {
                        if (!name.startsWith(".")) subdirs.add(id to name)
                    }
                    folderArt == null && (lower in HopMediaMetadata.FRONT_SIDECARS || HopMediaMetadata.hasImageSuffix(lower, "-front", "_front")) -> folderArt = docUri()
                    backArt == null && (lower in HopMediaMetadata.BACK_SIDECARS || HopMediaMetadata.hasImageSuffix(lower, "-back", "_back")) -> backArt = docUri()
                    labelA == null && lower in HopMediaMetadata.LABEL_A_SIDECARS -> labelA = docUri()
                    labelB == null && lower in HopMediaMetadata.LABEL_B_SIDECARS -> labelB = docUri()
                    cdFront == null && lower in HopMediaMetadata.CD_FRONT_SIDECARS -> cdFront = docUri()
                    cdBack == null && lower in HopMediaMetadata.CD_BACK_SIDECARS -> cdBack = docUri()
                    cdDisc == null && (lower in HopMediaMetadata.CD_DISC_SIDECARS || HopMediaMetadata.hasImageSuffix(lower, "-cd", "_cd", "-disc", "_disc")) -> cdDisc = docUri()
                    cassCaseFront == null && lower in HopMediaMetadata.CASSETTE_CASE_FRONT_SIDECARS -> cassCaseFront = docUri()
                    cassCaseBack == null && lower in HopMediaMetadata.CASSETTE_CASE_BACK_SIDECARS -> cassCaseBack = docUri()
                    cassA == null && lower in HopMediaMetadata.CASSETTE_A_SIDECARS -> cassA = docUri()
                    cassB == null && lower in HopMediaMetadata.CASSETTE_B_SIDECARS -> cassB = docUri()
                    isAudio(name, mime) -> localAudio.add(id to name)
                }
            }
        }
        val effectiveFront = folderArt ?: if (inheritParentArt) parentFront else null
        val effectiveBack = backArt ?: if (inheritParentArt) parentBack else null
        val localSidecars = HopSidecarUris(
            labelA = labelA, labelB = labelB,
            cdFront = cdFront, cdBack = cdBack, cdDisc = cdDisc,
            cassetteCaseFront = cassCaseFront, cassetteCaseBack = cassCaseBack,
            cassetteA = cassA, cassetteB = cassB,
        )
        val effectiveSidecars = if (inheritParentArt) localSidecars.mergeFallback(parentSidecars) else localSidecars
        val parsedLocal = localAudio.map { (id, name) -> Triple(id, name, parseFileName(name, parentLabel)) }
        // Mixed-album folder guard: only attach folder sidecars when the folder does not mix unrelated albums/artists.
        val sidecarSafe = HopMediaMetadata.folderSidecarIsUnambiguous(
            albumHintsInFolder = parsedLocal.map { it.third.album },
            artistHintsInFolder = parsedLocal.map { it.third.artist },
        )
        for ((id, name, parsed) in parsedLocal) {
            if (found.size >= MAX_SCAN_FILES) break
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            found.add(
                HopTrack(
                    uri = docUri,
                    fileName = name,
                    title = parsed.title,
                    artist = parsed.artist,
                    album = parsed.album,
                    trackNumber = parsed.trackNumber,
                    folderArtUri = effectiveFront.takeIf { sidecarSafe },
                    backArtUri = effectiveBack.takeIf { sidecarSafe },
                    sidecars = if (sidecarSafe) effectiveSidecars else HopSidecarUris(),
                ),
            )
        }
        for ((subId, subName) in subdirs) {
            if (found.size >= MAX_SCAN_FILES) break
            val isDiscChild = DISC_SUBDIR_REGEX.matches(subName.trim())
            val nextLabel = if (isDiscChild && parentLabel.isNotBlank()) parentLabel else subName
            scanDir(context, treeUri, subId, depth + 1, nextLabel, found, effectiveFront, effectiveBack, effectiveSidecars, inheritParentArt = isDiscChild)
        }
    }

    private val DISC_SUBDIR_REGEX = Regex("^(?:cd|disc|disk)\\s*\\d+$", RegexOption.IGNORE_CASE)

    /** Reads real durations for an album's tracks via [MediaMetadataRetriever] on IO (cached in memory per URI). */
    private val durationCache = java.util.concurrent.ConcurrentHashMap<String, Double>()

    fun cachedDuration(uri: Uri): Double = durationCache[uri.toString()] ?: 0.0

    suspend fun resolveSideDurations(context: Context, sideTracks: List<HopTrack>): List<Double> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        sideTracks.map { tr ->
            val key = tr.uri.toString()
            val existing = tr.durationSeconds.takeIf { it > 1.0 } ?: durationCache[key]
            if (existing != null && existing > 1.0) {
                existing
            } else {
                val snap = HopMediaMetadata.readEmbeddedTags(app, tr.uri, decodeArtMaxPx = 0)
                val sec = if (snap.durationMs > 1000L) snap.durationMs / 1000.0 else 0.0
                if (sec > 1.0) durationCache[key] = sec
                sec
            }
        }
    }

    /**
     * Classifies an album's physical medium from verified MusicBrainz release format, original release era, and
     * local disc/track structure so future Vinyl Turntable <-> CD Player switching stays deterministic and honest.
     */
    fun classifyMedium(provenance: HopAlbumProvenance?, album: HopAlbum?): HopPhysicalMedium {
        val fmt = provenance?.format.orEmpty().lowercase(Locale.US)
        if (fmt.contains("7\"") || fmt.contains("7-inch") || fmt.contains("45")) return HopPhysicalMedium.VINYL_SINGLE
        if (fmt.contains("vinyl") || fmt.contains("lp")) return HopPhysicalMedium.VINYL_LP
        if (fmt.contains("cd") || fmt.contains("compact disc")) return HopPhysicalMedium.CD
        val origYear = provenance?.originalDate?.take(4)?.toIntOrNull()
            ?: album?.coverTrack?.year?.take(4)?.toIntOrNull()
        if (origYear != null && origYear < 1983) return HopPhysicalMedium.VINYL_LP
        val count = album?.tracks?.size ?: 0
        if (count in 1..2) return HopPhysicalMedium.VINYL_SINGLE
        if (count >= 15 && (origYear == null || origYear >= 1986)) return HopPhysicalMedium.CD
        return if (count >= 3) HopPhysicalMedium.VINYL_LP else HopPhysicalMedium.UNKNOWN
    }

    /** Formats a concise, strictly verified medium/year badge (e.g. `12" Vinyl · 1982`, `CD · 1994`) or empty string. */
    fun formatBadgeText(provenance: HopAlbumProvenance?, album: HopAlbum?): String {
        val medium = classifyMedium(provenance, album)
        val mediumLabel = when (medium) {
            HopPhysicalMedium.VINYL_LP -> "12\" Vinyl"
            HopPhysicalMedium.VINYL_SINGLE -> "7\" Single"
            HopPhysicalMedium.CD -> "Compact Disc"
            HopPhysicalMedium.UNKNOWN -> ""
        }
        val year = provenance?.originalDate?.take(4)?.takeIf { it.length == 4 }
            ?: provenance?.editionDate?.take(4)?.takeIf { it.length == 4 }
            ?: album?.coverTrack?.year?.take(4)?.takeIf { it.length == 4 }
            ?: ""
        return listOf(mediumLabel, year).filter(String::isNotBlank).joinToString(" · ")
    }

    internal class ParsedName(val title: String, val artist: String, val album: String, val trackNumber: Int)

    internal fun parseFileName(fileName: String, folderName: String): ParsedName {
        val stem = fileName.substringBeforeLast('.').trim()
        var rest = stem
        var trackNum = 0
        val numMatch = Regex("^(\\d{1,3})\\s*[-._)]\\s*(.+)$").matchEntire(rest)
        if (numMatch != null) {
            trackNum = numMatch.groupValues[1].toIntOrNull() ?: 0
            rest = numMatch.groupValues[2].trim()
        }
        val dashIdx = rest.indexOf(" - ")
        val (artist, title) = if (dashIdx > 0) {
            rest.substring(0, dashIdx).trim() to rest.substring(dashIdx + 3).trim()
        } else {
            "" to rest
        }
        return ParsedName(title = title.ifBlank { stem }, artist = artist, album = folderName, trackNumber = trackNum)
    }

    /** Groups a flat track list into virtual LP albums by (albumArtist/artist + album) with Side A / Side B splits. */
    fun groupAlbums(tracks: List<HopTrack>): List<HopAlbum> {
        if (tracks.isEmpty()) return emptyList()
        val buckets = LinkedHashMap<String, MutableList<HopTrack>>()
        val displayTitleByKey = HashMap<String, String>()
        for (track in tracks) {
            val albumName = track.album.trim()
            val primaryArtist = track.albumArtist.ifBlank { track.artist }.trim()
            val key = if (albumName.isNotEmpty()) {
                val normAlbum = HopMediaMetadata.normalizeForMatch(albumName)
                val normArtist = HopMediaMetadata.normalizeForMatch(primaryArtist)
                // Keep same-title albums by different artists separate unless tracks share a folder/compilation album.
                if (normArtist.isNotEmpty() && !isCompilationArtist(normArtist) && tracks.count {
                        HopMediaMetadata.normalizeForMatch(it.album) == normAlbum &&
                            HopMediaMetadata.normalizeForMatch(it.albumArtist.ifBlank { it.artist }) == normArtist
                    } == tracks.count { HopMediaMetadata.normalizeForMatch(it.album) == normAlbum }
                ) "$normArtist::$normAlbum" else normAlbum
            } else {
                "loose::${HopMediaMetadata.normalizeForMatch(primaryArtist).ifBlank { "singles" }}"
            }
            buckets.getOrPut(key) { ArrayList() }.add(track)
            displayTitleByKey.putIfAbsent(key, albumName.ifBlank { primaryArtist.ifBlank { "Singles & Loose Records" } })
        }
        return buckets.entries.map { (key, list) ->
            val sorted = list.sortedWith(
                compareBy<HopTrack> { it.discNumber }
                    .thenBy { it.trackNumber }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.fileName },
            )
            val splitAt = if (sorted.size >= 4) (sorted.size + 1) / 2 else sorted.size
            val distinctArtists = sorted.map { it.albumArtist.ifBlank { it.artist }.trim() }
                .filter(String::isNotBlank).distinctBy(HopMediaMetadata::normalizeStripArticle)
            val artist = when {
                distinctArtists.isEmpty() -> ""
                distinctArtists.size == 1 -> distinctArtists.first()
                else -> "Various Artists"
            }
            HopAlbum(
                key = key,
                title = displayTitleByKey[key] ?: "Singles & Loose Records",
                artist = artist,
                tracks = sorted,
                sideA = sorted.subList(0, splitAt),
                sideB = if (splitAt < sorted.size) sorted.subList(splitAt, sorted.size) else emptyList(),
                coverTrack = sorted.firstOrNull { it.folderArtUri != null } ?: sorted.first(),
            )
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    private fun isCompilationArtist(norm: String): Boolean =
        norm == "various artists" || norm == "various" || norm == "va"

    /**
     * Checks the user's cached Record Crate index for an accurate match against a Time Machine song label
     * (e.g. `"The Beatles — I Want to Hold Your Hand"` or `"Billie Jean - Michael Jackson"`).
     */
    fun findLocalMatch(context: Context, songEntry: String): HopTrack? {
        val folder = savedFolder(context) ?: return null
        val tracks = loadCachedIndex(context, folder) ?: return null
        return matchTrack(tracks, songEntry)
    }

    internal fun matchTrack(tracks: List<HopTrack>, songEntry: String): HopTrack? {
        val parts = songEntry.split("—", "–", " - ").map(String::trim).filter(String::isNotBlank)
        val queryParts = parts.map(::normalizeToken).filter { it.length >= 3 }
        if (queryParts.isEmpty()) return null
        val fullNorm = normalizeToken(songEntry)
        var best: HopTrack? = null
        var bestScore = 0
        for (track in tracks) {
            val titleNorm = normalizeToken(track.title)
            val artistNorm = normalizeToken(track.artist)
            val fileNorm = normalizeToken(track.fileName.substringBeforeLast('.'))
            if (titleNorm.length < 3 && fileNorm.length < 3) continue
            var score = 0
            for (q in queryParts) {
                if (titleNorm == q || fileNorm == q) score += 60
                else if (titleNorm.length >= 5 && (titleNorm.contains(q) || q.contains(titleNorm))) score += 35
                else if (fileNorm.length >= 5 && fileNorm.contains(q)) score += 30
                if (artistNorm.isNotEmpty() && (artistNorm == q || artistNorm.contains(q) || q.contains(artistNorm))) score += 25
            }
            if (fullNorm.isNotEmpty() && fileNorm.contains(fullNorm)) score += 40
            if (score > bestScore) {
                bestScore = score
                best = track
            }
        }
        return if (bestScore >= 55) best else null
    }

    private fun normalizeToken(raw: String): String =
        NON_ALNUM.replace(raw.lowercase(Locale.US), " ").trim()
            .removePrefix("the ").trim()

    /**
     * Permanent audio-track eligibility filter (`HOP-PERF-003`, `HOP-PERF-007`):
     * Playlist and CUE files (`.m3u`, `.m3u8`, `.pls`, `.cue`, `.xspf`, `.asx`, `.wpl` or playlist MIMEs)
     * must NEVER be presented as playable audio tracks or passed to the audio decoder.
     */
    fun isAudio(fileName: String, mime: String?): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in PLAYLIST_EXTENSIONS) return false
        return ext in EXTENSIONS || (mime?.startsWith("audio/") == true && !mime.contains("mpegurl", ignoreCase = true) && !mime.contains("scpls", ignoreCase = true))
    }

    /** Resolves tags + local-first/cached artwork cleanly via [HopArtworkRepository] without blocking audio. */
    suspend fun describe(context: Context, track: HopTrack, album: HopAlbum? = null, isSideB: Boolean = false): HopRecordInfo =
        withContext(Dispatchers.IO) {
            val fallback = track.title.ifBlank { track.fileName.substringBeforeLast('.') }
            val tags = HopMediaMetadata.readEmbeddedTags(context, track.uri, decodeArtMaxPx = HopMediaMetadata.DETAIL_500)
            val targetAlbum = album ?: groupAlbums(listOf(track)).firstOrNull()
            val resolved = targetAlbum?.let { HopArtworkRepository.shared(context).resolveLocalFirst(context, it, detail = true) }
            val frontArt = resolved?.frontDetail ?: tags.embeddedArt
                ?: track.folderArtUri?.let { HopMediaMetadata.decodeSafeUri(context, it, HopMediaMetadata.DETAIL_500) }
            val vinylLabel = if (resolved?.isVerifiedVinylLabel == true) {
                if (isSideB) resolved.labelSideB ?: resolved.labelSideA else resolved.labelSideA
            } else null
            // Fall back to the album's CD disc art (or front cover art) sized cleanly to the center paper label!
            val centerLabel = vinylLabel ?: resolved?.cdDiscArt ?: frontArt
            HopRecordInfo(
                title = tags.title.ifEmpty { fallback },
                artist = tags.artist.ifEmpty { tags.albumArtist.ifEmpty { track.artist } },
                art = frontArt,
                album = tags.album.ifEmpty { track.album },
                backArt = resolved?.backDetail,
                labelArt = centerLabel,
                artSourceLabel = resolved?.sourceLabel ?: if (tags.hasEmbeddedArt) "Embedded Tag Art" else "GoldenAge Records",
                isVerifiedVinylLabel = centerLabel != null,
            )
        }
}
