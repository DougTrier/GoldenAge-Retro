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
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import com.goldenageretro.launcher.launch.ConvertedJavaGames
import com.goldenageretro.launcher.launch.RetroArchSystemFolder
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.EmulatorDataTrees
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.TreeGrantChanges
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

/** Compact visual badge classification for a track or album's storage origin & offline readiness. */
internal enum class HopSourceBadgeKind {
    LOCAL,
    SD_CARD,
    NAS,
    NETWORK_SHARE,
    AVAILABLE_OFFLINE,
    NETWORK_UNAVAILABLE,
}

/** Concise badge model rendered on Now Playing, album cards, album details, and track rows. */
internal data class HopSourceBadgeInfo(
    val kind: HopSourceBadgeKind,
    val label: String,
    val libraryName: String = "",
) {
    val compactText: String
        get() = if (libraryName.isNotBlank() && (kind == HopSourceBadgeKind.NAS || kind == HopSourceBadgeKind.NETWORK_SHARE)) {
            "$label · $libraryName"
        } else {
            label
        }
}

/** One audio file in the crate, with optional cached folder, tag, local-copy, and network-source metadata. */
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
    val sourceId: String = LOCAL_SOURCE_ID,
    val profileId: String = "",
    val sourceKind: HopSourceKind = HopSourceKind.LOCAL,
    val sourceName: String = "Local Music",
    val sourceAvailable: Boolean = true,
    val canonicalSourcePath: String = "",
    /** Full share-scoped canonical file identity (`host:port/share/relPath`) preventing cross-share aliasing (INV-5D-05). */
    val canonicalFileKey: String = "",
    val genre: String = "",
    val hasLocalCopy: Boolean = false,
    val linkedNetworkSourceName: String = "",
    val linkedNetworkSourceKind: HopSourceKind? = null,
    val linkedNetworkSourceId: String = "",
    val linkedNetworkUri: Uri? = null,
    val linkedNetworkAvailable: Boolean = true,
    val sourceSizeBytes: Long = -1L,
    val sourceLastModifiedMs: Long = 0L,
) {
    val isNetwork: Boolean get() = sourceKind == HopSourceKind.NAS || sourceKind == HopSourceKind.NETWORK_SHARE

    fun matchesUri(target: Uri?): Boolean = target != null && (uri == target || linkedNetworkUri == target)

    fun matchesTrack(other: HopTrack?): Boolean =
        other != null && (matchesUri(other.uri) || (other.linkedNetworkUri != null && matchesUri(other.linkedNetworkUri)))

    fun badgeInfo(): HopSourceBadgeInfo = when {
        hasLocalCopy -> HopSourceBadgeInfo(
            kind = HopSourceBadgeKind.AVAILABLE_OFFLINE,
            label = "Available Offline",
            libraryName = linkedNetworkSourceName.ifBlank { if (isNetwork) sourceName else "" },
        )
        isNetwork && !sourceAvailable -> HopSourceBadgeInfo(
            kind = HopSourceBadgeKind.NETWORK_UNAVAILABLE,
            label = "Network Unavailable",
            libraryName = sourceName,
        )
        sourceKind == HopSourceKind.NAS -> HopSourceBadgeInfo(
            kind = HopSourceBadgeKind.NAS,
            label = "NAS",
            libraryName = sourceName,
        )
        sourceKind == HopSourceKind.NETWORK_SHARE -> HopSourceBadgeInfo(
            kind = HopSourceBadgeKind.NETWORK_SHARE,
            label = "Network Share",
            libraryName = sourceName,
        )
        sourceKind == HopSourceKind.SD_CARD -> HopSourceBadgeInfo(
            kind = HopSourceBadgeKind.SD_CARD,
            label = "SD Card",
        )
        else -> HopSourceBadgeInfo(
            kind = HopSourceBadgeKind.LOCAL,
            label = "Local Music",
        )
    }

    companion object {
        const val LOCAL_SOURCE_ID = "local"
    }
}

/** Physical playback medium inferred from verified pressing tags / MusicBrainz metadata (never guessed arbitrarily). */
internal enum class HopPhysicalMedium { VINYL_LP, VINYL_SINGLE, CD, UNKNOWN }

/** Matched local crate track plus the resolved physical Hop deck (`VINYL`, `CD`, or `TAPE`) for Discover History playback. */
internal data class HopDiscoverMatch(
    val track: HopTrack,
    val deckMode: HopDeckMode,
) {
    val deckLabel: String
        get() = when (deckMode) {
            HopDeckMode.VINYL -> "Record"
            HopDeckMode.CD -> "CD"
            HopDeckMode.TAPE -> "Cassette"
        }
}

/** One grouped album in the Record Crate, split into virtual Side A / Side B when 4+ tracks are present. */
internal data class HopAlbum(
    val key: String,
    val title: String,
    val artist: String,
    val tracks: List<HopTrack>,
    val sideA: List<HopTrack>,
    val sideB: List<HopTrack>,
    val coverTrack: HopTrack,
) {
    /** Album-level badge: shows `Available Offline` only when EVERY track in the album is available locally. */
    fun badgeInfo(): HopSourceBadgeInfo = resolveAlbumBadge(
        entries = tracks.map { Triple(it.isNetwork && !it.hasLocalCopy, it.sourceAvailable, it.badgeInfo()) },
        fallback = coverTrack.badgeInfo(),
    )

    companion object {
        /** Pure JVM-testable album badge resolver (`pendingNetwork = isNetwork && !hasLocalCopy`). */
        fun resolveAlbumBadge(
            entries: List<Triple<Boolean, Boolean, HopSourceBadgeInfo>>,
            fallback: HopSourceBadgeInfo,
        ): HopSourceBadgeInfo {
            if (entries.isEmpty()) return fallback
            val unavailableNet = entries.firstOrNull { (pendingNet, avail, _) -> pendingNet && !avail }
            if (unavailableNet != null) return unavailableNet.third
            val availableNet = entries.firstOrNull { (pendingNet, _, _) -> pendingNet }
            if (availableNet != null) return availableNet.third
            val offlineCopy = entries.firstOrNull { (_, _, badge) -> badge.kind == HopSourceBadgeKind.AVAILABLE_OFFLINE }
            if (offlineCopy != null) return offlineCopy.third
            return fallback
        }
    }
}

/** What the file & artwork pipeline resolved for this record, including optional verified vinyl center label. */
internal class HopRecordInfo(
    val title: String,
    val artist: String,
    val art: ImageBitmap?,
    val album: String = "",
    val backArt: ImageBitmap? = null,
    val labelArt: ImageBitmap? = null,
    val yearTag: String = "",
    val albumEvidence: HopAlbumProvenance? = null,
    val artSourceLabel: String = "GoldenAge Records",
    val isVerifiedVinylLabel: Boolean = false,
    val cdCover: ImageBitmap? = null,
    val tapeCover: ImageBitmap? = null,
) {
    fun coverFor(deck: HopDeckMode): ImageBitmap? = when (deck) {
        HopDeckMode.VINYL -> art ?: labelArt
        HopDeckMode.CD -> cdCover ?: art
        HopDeckMode.TAPE -> tapeCover ?: art
    }
}

/**
 * The Record Crate: recursively discovers supported audio files under one SAF music folder, persists a fast
 * lightweight index for instant reopening and Time Machine song matching, and groups tracks into Albums & Sides.
 */
internal object HopCrate {
    private const val PREFS = "goldenage-hop"
    private const val KEY_FOLDER = "crate-folder"
    private const val INDEX_FILE = "hop-crate-index.json"
    private val cacheIndexLock = Any()
    private const val MAX_ART_PIXELS = 512
    private const val MAX_SCAN_DEPTH = 4
    private const val MAX_SCAN_FILES = 2000
    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024
    private val EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav")
    private val PLAYLIST_EXTENSIONS = setOf(
        "m3u", "m3u8", "pls", "cue", "xspf", "asx", "wpl",
        "wax", "ram", "b4s", "fpl", "zpl", "kpl", "mpcpl",
    )
    private val ALLOWED_AUDIO_MIMES = setOf(
        "audio/mpeg", "audio/mp3", "audio/flac", "audio/x-flac",
        "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/aacp",
        "audio/ogg", "audio/opus", "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave",
    )
    private val COVER_NAMES = setOf("cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "folder.jpg", "folder.jpeg",
        "folder.png", "front.jpg", "front.png", "album.jpg", "album.png")
    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val YEAR_REGEX = Regex("\\b(19[5-9]\\d|20[0-2]\\d)\\b")
    private val CASSETTE_TAG_REGEX = Regex("\\b(cassette|tape|k7|c60|c90|mixtape|type\\s*ii)\\b", RegexOption.IGNORE_CASE)
    private val CD_TAG_REGEX = Regex("\\b(cd|cd1|cd2|cd3|disc\\s*\\d+|compact\\s*disc|cd-?rip|sacd|cd-?da)\\b", RegexOption.IGNORE_CASE)
    private val VINYL_TAG_REGEX = Regex("\\b(vinyl|lp|12\"|7\"|45\\s*rpm|33\\s*rpm|gatefold)\\b", RegexOption.IGNORE_CASE)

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

    /** Detects whether an authorized SAF music tree lives on internal storage (`LOCAL`) or removable media (`SD_CARD`). */
    fun detectLocalSourceKind(folder: Uri?): HopSourceKind {
        if (folder == null) return HopSourceKind.LOCAL
        if (folder.authority != "com.android.externalstorage.documents") return HopSourceKind.LOCAL
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(folder) }.getOrNull().orEmpty()
        return if (
            treeId.isNotEmpty() &&
            !treeId.startsWith("primary:", ignoreCase = true) &&
            !treeId.startsWith("home:", ignoreCase = true) &&
            !treeId.startsWith("smb-", ignoreCase = true)
        ) {
            HopSourceKind.SD_CARD
        } else {
            HopSourceKind.LOCAL
        }
    }

    /** True if The Hop's configured local Music folder owns a read/write SAF grant for [uri]. */
    fun ownsReadGrant(context: Context, uri: Uri): Boolean =
        savedFolder(context.applicationContext) == uri

    private val rememberLock = Mutex()

    /**
     * Keeps durable read+write (or read-only fallback) authority for [folder] via the shared
     * [HopFolderGrantCoordinator] (`INV-GB-02`, `INV-5D-03`): serializes overlapping switches, confirms durable
     * authority BEFORE committing the new selection, keeps the previous selection on failure, and re-verifies all
     * owners (Library, Emulator SAF, RetroArch, ConvertedJavaGames, GameCopies, BBS) inside `TreeGrantChanges` before
     * releasing any flags.
     */
    suspend fun rememberAsync(context: Context, folder: Uri): Boolean = withContext(Dispatchers.IO) {
        rememberLock.withLock {
            val app = context.applicationContext
            val resolver = app.contentResolver
            val previous = savedFolder(app)
            val activeLibraryUris: Set<Uri>? = try {
                // INV-FA-07: strict folder read returns null on DB/store failure so unknown ownership blocks grant release.
                LibraryFolderSelection.open(app).foldersStrict()?.mapNotNull { it.location?.toUri() }?.toSet()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null // Conservative: unknown ownership blocks release (`INV-GB-02`).
            }
            fun isOwnAppProvider(uri: Uri): Boolean =
                uri.authority?.startsWith("${app.packageName}.") == true
            val ledger = object : HopFolderGrantCoordinator.GrantLedger<Uri> {
                override fun takeReadWrite(uri: Uri): Boolean = TreeGrantChanges.change(uri) {
                    runCatching {
                        resolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    }.isSuccess
                }

                override fun takeRead(uri: Uri): Boolean = TreeGrantChanges.change(uri) {
                    runCatching {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }.isSuccess
                }

                override fun hasPersistedRead(uri: Uri): Boolean = runCatching {
                    isOwnAppProvider(uri) ||
                        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
                }.getOrDefault(false)

                override fun hasPersistedWrite(uri: Uri): Boolean = runCatching {
                    isOwnAppProvider(uri) ||
                        resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
                }.getOrDefault(false)

                override fun otherOwnerNeedsRead(uri: Uri): Boolean {
                    if (savedFolder(app) == uri) return true
                    if (EmulatorDataTrees.contains(uri) || isOwnAppProvider(uri)) return true
                    if (RetroArchSystemFolder.ownsReadGrant(app, uri)) return true
                    if (ConvertedJavaGames.ownsReadGrant(app, uri)) return true
                    if (activeLibraryUris == null || uri in activeLibraryUris) return true
                    return hasExternalWriteOwner(app, uri)
                }

                override fun otherOwnerNeedsWrite(uri: Uri): Boolean {
                    if (savedFolder(app) == uri) return true
                    if (EmulatorDataTrees.contains(uri) || isOwnAppProvider(uri)) return true
                    if (ConvertedJavaGames.ownsReadGrant(app, uri)) return true
                    return hasExternalWriteOwner(app, uri)
                }

                override fun releaseFlags(uri: Uri, flags: Int) {
                    if (flags == 0 || isOwnAppProvider(uri) || EmulatorDataTrees.contains(uri)) return
                    TreeGrantChanges.change(uri) {
                        var safeFlags = flags
                        if ((safeFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0 && otherOwnerNeedsRead(uri)) {
                            safeFlags = safeFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION.inv()
                        }
                        if ((safeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0 && otherOwnerNeedsWrite(uri)) {
                            safeFlags = safeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION.inv()
                        }
                        if (safeFlags != 0) {
                            runCatching { resolver.releasePersistableUriPermission(uri, safeFlags) }
                        }
                    }
                }

                override fun saveSelection(uri: Uri): Boolean =
                    commitSelectionPreference(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE), uri.toString())
            }
            HopFolderGrantCoordinator.switchFolder(previous, folder, ledger) is HopFolderGrantCoordinator.SwitchResult.Committed
        }
    }

    /**
     * Persists the selected music folder URI synchronously and returns the actual `SharedPreferences.Editor.commit()`
     * boolean rather than discarding it (INV-FA-11).
     */
    internal fun commitSelectionPreference(
        prefs: android.content.SharedPreferences,
        uriText: String,
    ): Boolean = try {
        val saved = prefs.edit().putString(KEY_FOLDER, uriText).commit()
        saved
    } catch (_: Exception) {
        false
    }

    private fun hasExternalWriteOwner(app: Context, uri: Uri): Boolean {
        val raw = uri.toString()
        val prefsDir = File(app.applicationInfo.dataDir, "shared_prefs")
        val prefFiles = prefsDir.listFiles { _, name ->
            name.endsWith(".xml") && name != "$PREFS.xml"
        } ?: return true // Conservative: unreadable shared_prefs directory blocks release (INV-FA-07).
        if (prefFiles.any { file ->
                runCatching { file.length() > 512_000L || file.readText().contains(raw) }.getOrDefault(true)
            }
        ) {
            return true
        }
        val stateFiles = app.filesDir.listFiles { file ->
            file.isFile && (file.name == "game-copies.json" || file.name.startsWith("bbs"))
        } ?: return true
        return stateFiles.any { file ->
            runCatching { file.length() > 512_000L || file.readText().contains(raw) }.getOrDefault(true)
        }
    }

    /** True when the user's configured local Music SAF folder holds an active persisted write grant. */
    fun hasWritableSavedFolder(context: Context): Boolean {
        val folder = savedFolder(context) ?: return false
        return context.applicationContext.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == folder && perm.isWritePermission
        }
    }

    /**
     * Incrementally appends one verified downloaded track into the cached local index without rescanning everything.
     * Never writes a partial 1-track stub if the cache file was evicted — preserves existing index integrity (`P2-7`).
     */
    fun appendTrackToCachedIndex(context: Context, folder: Uri, track: HopTrack) {
        synchronized(cacheIndexLock) {
            val existing = loadCachedIndexLocked(context, folder) ?: return
            if (existing.any { it.uri == track.uri }) return
            saveCachedIndexLocked(context, folder, existing + track)
        }
    }

    /** Loads cached tracks for [folder] immediately if present, avoiding scan latency on revisit. */
    fun loadCachedIndex(context: Context, folder: Uri): List<HopTrack>? = synchronized(cacheIndexLock) {
        loadCachedIndexLocked(context, folder)
    }

    private fun loadCachedIndexLocked(context: Context, folder: Uri): List<HopTrack>? {
        val file = KeptAtomicFile(File(context.applicationContext.cacheDir, INDEX_FILE))
        if (!file.baseFile.isFile && !File(file.baseFile.path + ".bak").isFile) return null
        if (file.baseFile.isFile && file.baseFile.length() > MAX_CACHE_BYTES) return null
        fun JSONObject.str(k: String): String = (opt(k) as? String) ?: ""
        return try {
            val bytes = file.readFully()
            if (bytes.size > MAX_CACHE_BYTES) return null
            val root = WholeJson.obj(String(bytes, Charsets.UTF_8))
            if (root.str("folder") != folder.toString()) return null
            val localKind = detectLocalSourceKind(folder)
            val arr = root.optJSONArray("tracks") ?: return null
            val out = ArrayList<HopTrack>(arr.length().coerceAtMost(MAX_SCAN_FILES))
            for (i in 0 until arr.length().coerceAtMost(MAX_SCAN_FILES)) {
                val obj = arr.optJSONObject(i) ?: continue
                val uriStr = obj.str("uri")
                val name = obj.str("name")
                if (uriStr.isBlank() || name.isBlank()) continue
                if (!isAudio(name, null)) continue
                val artStr = obj.str("artUri").takeIf { it.isNotBlank() }
                out.add(
                    HopTrack(
                        uri = uriStr.toUri(),
                        fileName = name,
                        title = obj.str("title").ifBlank { name.substringBeforeLast('.') },
                        artist = obj.str("artist"),
                        album = obj.str("album"),
                        trackNumber = obj.optInt("track", 0),
                        discNumber = obj.optInt("disc", 1),
                        folderArtUri = artStr?.let(Uri::parse),
                        albumArtist = obj.str("albumArtist"),
                        year = obj.str("year"),
                        backArtUri = obj.str("backArtUri").takeIf { it.isNotBlank() }?.let(Uri::parse),
                        mbReleaseId = HopMediaMetadata.validMbid(obj.str("mbReleaseId")),
                        mbReleaseGroupId = HopMediaMetadata.validMbid(obj.str("mbReleaseGroupId")),
                        durationSeconds = obj.optDouble("dur", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                        sidecars = readSidecarsFromJson(obj),
                        sourceKind = localKind,
                        sourceName = localKind.label,
                        sourceSizeBytes = obj.optLong("size", -1L).takeIf { it > 0L } ?: -1L,
                        sourceLastModifiedMs = obj.optLong("mtime", 0L).coerceAtLeast(0L),
                    ),
                )
            }
            out
        } catch (_: Exception) {
            null
        } catch (_: StackOverflowError) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun readSidecarsFromJson(obj: JSONObject): HopSidecarUris {
        fun u(k: String): Uri? = (obj.opt(k) as? String)?.takeIf { it.isNotBlank() }?.let(Uri::parse)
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
        synchronized(cacheIndexLock) { saveCachedIndexLocked(context, folder, tracks) }
    }

    private fun saveCachedIndexLocked(context: Context, folder: Uri, tracks: List<HopTrack>) {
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
                        .put("cassBUri", t.sidecars.cassetteB?.toString().orEmpty())
                        .put("size", t.sourceSizeBytes)
                        .put("mtime", t.sourceLastModifiedMs),
                )
            }
            val payload = JSONObject().put("folder", folder.toString()).put("tracks", arr)
            val atomic = KeptAtomicFile(File(context.applicationContext.cacheDir, INDEX_FILE))
            val out = atomic.startWrite()
            try {
                out.write(payload.toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(out)
            } catch (err: Exception) {
                atomic.failWrite(out)
                throw err
            }
        }
    }

    /** Result of a local SAF directory enumeration capturing completeness vs skipped/truncated boundaries (`INV-GB-12`, `INV-GB-14`). */
    internal data class LocalScanResult(
        val tracks: List<HopTrack>,
        val complete: Boolean,
        val truncatedByLimit: Boolean,
        val depthLimitSkipped: Int,
        val failedSubtreeQueries: Int,
    )

    private class LocalScanTracker {
        var truncatedByLimit: Boolean = false
        var depthLimitSkipped: Int = 0
        var failedSubtreeQueries: Int = 0
        val isComplete: Boolean get() = !truncatedByLimit && depthLimitSkipped == 0 && failedSubtreeQueries == 0
    }

    /** Recursively lists supported audio files inside [folder], capturing completeness & file stamps (`INV-GB-12`, `INV-GB-14`). */
    suspend fun listDetailed(context: Context, folder: Uri): LocalScanResult? = withContext(Dispatchers.IO) {
        try {
            val rootId = DocumentsContract.getTreeDocumentId(folder)
            val found = ArrayList<HopTrack>()
            val tracker = LocalScanTracker()
            val rootOk = scanDir(
                context = context,
                treeUri = folder,
                docId = rootId,
                depth = 0,
                parentLabel = "",
                found = found,
                tracker = tracker,
                checkActive = { coroutineContext.ensureActive() },
            )
            if (!rootOk) return@withContext null
            coroutineContext.ensureActive()
            val sorted = found.sortedWith(
                compareBy<HopTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.album }
                    .thenBy { it.discNumber }
                    .thenBy { it.trackNumber }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.fileName },
            )
            // INV-GB-14: Only overwrite the cached local inventory when enumeration completed without skipped subtrees!
            if (tracker.isComplete && savedFolder(context) == folder) {
                saveCachedIndex(context, folder, sorted)
            }
            LocalScanResult(
                tracks = sorted,
                complete = tracker.isComplete,
                truncatedByLimit = tracker.truncatedByLimit,
                depthLimitSkipped = tracker.depthLimitSkipped,
                failedSubtreeQueries = tracker.failedSubtreeQueries,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Recursively lists supported audio files inside [folder], capturing folder cover art and album hints. */
    suspend fun list(context: Context, folder: Uri): List<HopTrack>? = listDetailed(context, folder)?.tracks

    private data class LocalAudioEntry(val id: String, val name: String, val sizeBytes: Long, val lastModifiedMs: Long)

    private fun scanDir(
        context: Context,
        treeUri: Uri,
        docId: String,
        depth: Int,
        parentLabel: String,
        found: MutableList<HopTrack>,
        tracker: LocalScanTracker,
        checkActive: () -> Unit,
        parentFront: Uri? = null,
        parentBack: Uri? = null,
        parentSidecars: HopSidecarUris = HopSidecarUris(),
        inheritParentArt: Boolean = false,
    ): Boolean {
        checkActive()
        if (found.size >= MAX_SCAN_FILES) {
            tracker.truncatedByLimit = true
            return true
        }
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val subdirs = ArrayList<Pair<String, String>>()
        val localAudio = ArrayList<LocalAudioEntry>()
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
        val cursor = try {
            context.contentResolver.query(childrenUri, columns, null, null, null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (depth > 0) {
                tracker.failedSubtreeQueries++
                return true
            }
            return false
        } ?: run {
            if (depth > 0) {
                tracker.failedSubtreeQueries++
                return true
            }
            return false
        }
        cursor.use { c ->
            while (c.moveToNext()) {
                checkActive()
                val id = c.getString(0) ?: continue
                val name = c.getString(1).orEmpty()
                val mime = c.getString(2)
                val sz = if (c.columnCount > 3 && !c.isNull(3)) c.getLong(3).takeIf { it > 0L } ?: -1L else -1L
                val lm = if (c.columnCount > 4 && !c.isNull(4)) c.getLong(4).coerceAtLeast(0L) else 0L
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
                    isAudio(name, mime) -> localAudio.add(LocalAudioEntry(id, name, sz, lm))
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
        val parsedLocal = localAudio.map { entry -> entry to parseFileName(entry.name, parentLabel) }
        val sidecarSafe = HopMediaMetadata.folderSidecarIsUnambiguous(
            albumHintsInFolder = parsedLocal.map { it.second.album },
            artistHintsInFolder = parsedLocal.map { it.second.artist },
        )
        val localKind = detectLocalSourceKind(treeUri)
        for ((entry, parsed) in parsedLocal) {
            if (found.size >= MAX_SCAN_FILES) {
                tracker.truncatedByLimit = true
                break
            }
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.id)
            found.add(
                HopTrack(
                    uri = docUri,
                    fileName = entry.name,
                    title = parsed.title,
                    artist = parsed.artist,
                    album = parsed.album,
                    trackNumber = parsed.trackNumber,
                    folderArtUri = effectiveFront.takeIf { sidecarSafe },
                    backArtUri = effectiveBack.takeIf { sidecarSafe },
                    sidecars = if (sidecarSafe) effectiveSidecars else HopSidecarUris(),
                    sourceKind = localKind,
                    sourceName = localKind.label,
                    sourceSizeBytes = entry.sizeBytes,
                    sourceLastModifiedMs = entry.lastModifiedMs,
                ),
            )
        }
        if (depth >= MAX_SCAN_DEPTH && subdirs.isNotEmpty()) {
            tracker.depthLimitSkipped += subdirs.size
            return true
        }
        for ((subId, subName) in subdirs) {
            checkActive()
            if (found.size >= MAX_SCAN_FILES) {
                tracker.truncatedByLimit = true
                break
            }
            val isDiscChild = DISC_SUBDIR_REGEX.matches(subName.trim())
            val nextLabel = if (isDiscChild && parentLabel.isNotBlank()) parentLabel else subName
            scanDir(
                context = context,
                treeUri = treeUri,
                docId = subId,
                depth = depth + 1,
                parentLabel = nextLabel,
                found = found,
                tracker = tracker,
                checkActive = checkActive,
                parentFront = effectiveFront,
                parentBack = effectiveBack,
                parentSidecars = effectiveSidecars,
                inheritParentArt = isDiscChild,
            )
        }
        return true
    }

    private val DISC_SUBDIR_REGEX = Regex("^(?:cd|disc|disk)\\s*\\d+$", RegexOption.IGNORE_CASE)

    /** Reads real durations for an album's tracks via [MediaMetadataRetriever] on IO (bounded LRU per URI). */
    private val durationCache = LruCache<String, Double>(1024)

    fun cachedDuration(uri: Uri): Double = synchronized(durationCache) { durationCache.get(uri.toString()) } ?: 0.0

    suspend fun resolveSideDurations(context: Context, sideTracks: List<HopTrack>): List<Double> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        sideTracks.map { tr ->
            coroutineContext.ensureActive()
            val key = tr.uri.toString()
            val existing = tr.durationSeconds.takeIf { it > 1.0 } ?: synchronized(durationCache) { durationCache.get(key) }
            if (existing != null && existing > 1.0) {
                existing
            } else {
                if (!tr.canReadLocalTags()) return@map 0.0
                val snap = HopMediaMetadata.readEmbeddedTags(app, tr.uri, decodeArtMaxPx = 0)
                val sec = if (snap.durationMs > 1000L) snap.durationMs / 1000.0 else 0.0
                if (sec > 1.0) synchronized(durationCache) { durationCache.put(key, sec) }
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

    /** Canonical cross-source album key consistent between `HopCrate`, `HopNetworkIndexDb`, and `HopAlbumMediumStore`. */
    internal fun canonicalAlbumKey(track: HopTrack): String {
        val alb = track.album.trim().lowercase(Locale.ROOT).ifEmpty { track.fileName.substringBeforeLast('.').lowercase(Locale.ROOT) }
        val art = track.albumArtist.ifBlank { track.artist }.trim().lowercase(Locale.ROOT)
        return if (art.isNotEmpty()) "$art|$alb" else alb
    }

    /** Groups a flat track list into virtual LP albums in O(N) time by (albumArtist/artist + album) with Side A / Side B splits. */
    fun groupAlbums(tracks: List<HopTrack>): List<HopAlbum> {
        if (tracks.isEmpty()) return emptyList()
        val albumTotals = HashMap<String, Int>(tracks.size / 4 + 4)
        val artistAlbumTotals = HashMap<Pair<String, String>, Int>(tracks.size / 4 + 4)
        val normAlbums = Array(tracks.size) { "" }
        val normArtists = Array(tracks.size) { "" }
        for (i in tracks.indices) {
            val t = tracks[i]
            val na = HopMediaMetadata.normalizeForMatch(t.album.trim())
            val nar = HopMediaMetadata.normalizeForMatch(t.albumArtist.ifBlank { t.artist }.trim())
            normAlbums[i] = na
            normArtists[i] = nar
            if (na.isNotEmpty()) {
                albumTotals[na] = (albumTotals[na] ?: 0) + 1
                if (nar.isNotEmpty()) {
                    val pair = nar to na
                    artistAlbumTotals[pair] = (artistAlbumTotals[pair] ?: 0) + 1
                }
            }
        }
        val buckets = LinkedHashMap<String, MutableList<HopTrack>>()
        val displayTitleByKey = HashMap<String, String>()
        for (i in tracks.indices) {
            val track = tracks[i]
            val albumName = track.album.trim()
            val primaryArtist = track.albumArtist.ifBlank { track.artist }.trim()
            val key = if (albumName.isNotEmpty()) {
                val normAlbum = normAlbums[i]
                val normArtist = normArtists[i]
                // Keep same-title albums by different artists separate unless tracks share a folder/compilation album.
                if (normArtist.isNotEmpty() && !isCompilationArtist(normArtist) &&
                    artistAlbumTotals[normArtist to normAlbum] == albumTotals[normAlbum]
                ) "$normArtist::$normAlbum" else normAlbum
            } else {
                "loose::${normArtists[i].ifBlank { "singles" }}"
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

    /** Loads the unified cached library (Local Music + all enabled Network Folder Roots, verified local-first deduplicated) without network I/O. */
    fun loadCachedIndexSnapshot(context: Context): List<HopTrack> {
        val folder = savedFolder(context)
        val local = folder?.let { loadCachedIndex(context, it) }.orEmpty()
        val network = runCatching { HopNetworkLibraryManager.shared(context).loadAllCachedNetworkTracks() }.getOrDefault(emptyList())
        if (network.isEmpty()) return local
        val dl = runCatching { HopNetworkDownloader.shared(context) }.getOrNull() ?: return local + network
        val activeTree = folder?.toString()
        val copyRecords = runCatching { dl.registry.allRecords() }.getOrDefault(emptyMap())
        return HopUnifiedLibraryMerger.mergeTracks(
            localTracks = local,
            networkTracks = network,
            copyRecords = copyRecords,
            preferLocalInUnified = true,
            expectedTreeUri = activeTree,
            verifyLocalContent = { rec, loc, netTrack ->
                dl.verifyRecordForBrowse(rec, loc, netTrack, activeTree)
            },
        )
    }

    /**
     * Resolves the physical playback deck (`VINYL`, `CD`, or `TAPE`) for a track (`INV-HOP-DISCOVER-001`):
     * 1. Explicit saved per-album medium preference (preserved across local, NAS & network sources!).
     * 2. Explicit inventory format tags in path/album/filename (`cassette`/`tape`, `cd`/`disc`, `vinyl`/`lp`),
     *    multi-disc numbering, or exclusive medium sidecar artwork.
     * 3. Default Vinyl turntable (never guesses CD vs Cassette solely from release year!).
     */
    fun resolveDeckModeForTrack(
        track: HopTrack,
        historicalYear: Int? = null,
        explicitPreference: HopDeckMode? = null,
    ): HopDeckMode {
        if (explicitPreference != null) return explicitPreference
        val decodedUri = runCatching { Uri.decode(track.uri.toString()) }.getOrDefault(track.uri.toString())
        return resolveDeckModeFromMetadata(
            uriPath = decodedUri,
            album = track.album,
            fileName = track.fileName,
            year = track.year,
            discNumber = track.discNumber,
            hasCassetteArt = track.sidecars.cassetteA != null || track.sidecars.cassetteB != null || track.sidecars.cassetteCaseFront != null,
            hasCdArt = track.sidecars.cdDisc != null || track.sidecars.cdFront != null,
            hasVinylArt = track.sidecars.labelA != null || track.sidecars.labelB != null,
            historicalYear = historicalYear,
            explicitPreference = explicitPreference,
        )
    }

    internal fun resolveDeckModeFromMetadata(
        uriPath: String,
        album: String,
        fileName: String,
        year: String = "",
        discNumber: Int = 1,
        hasCassetteArt: Boolean = false,
        hasCdArt: Boolean = false,
        hasVinylArt: Boolean = false,
        historicalYear: Int? = null,
        explicitPreference: HopDeckMode? = null,
    ): HopDeckMode {
        if (explicitPreference != null) return explicitPreference
        val corpus = "$uriPath $album $fileName"
        if (CASSETTE_TAG_REGEX.containsMatchIn(corpus)) return HopDeckMode.TAPE
        if (CD_TAG_REGEX.containsMatchIn(corpus) || discNumber > 1) return HopDeckMode.CD
        if (VINYL_TAG_REGEX.containsMatchIn(corpus)) return HopDeckMode.VINYL

        if (hasCassetteArt && !hasCdArt && !hasVinylArt) return HopDeckMode.TAPE
        if (hasCdArt && !hasVinylArt && !hasCassetteArt) return HopDeckMode.CD
        if (hasVinylArt && !hasCdArt && !hasCassetteArt) return HopDeckMode.VINYL

        // Do not infer original physical release medium solely from release year (Section 5); default to Vinyl turntable.
        return HopDeckMode.VINYL
    }

    /** Matches a Discover History song or archive music title against cached tracks and resolves its Hop deck. */
    fun matchDiscoverSong(
        tracks: List<HopTrack>,
        songEntry: String,
        historicalYear: Int? = null,
        creatorHint: String = "",
        mediumPrefs: Map<String, HopDeckMode> = emptyMap(),
    ): HopDiscoverMatch? {
        val hit = matchTrack(tracks, songEntry, creatorHint) ?: return null
        val pref = resolveSavedMediumPref(hit, mediumPrefs)
        return HopDiscoverMatch(track = hit, deckMode = resolveDeckModeForTrack(hit, historicalYear, explicitPreference = pref))
    }

    internal fun resolveSavedMediumPref(track: HopTrack, mediumPrefs: Map<String, HopDeckMode>): HopDeckMode? {
        if (mediumPrefs.isEmpty()) return null
        val canonical = canonicalAlbumKey(track)
        mediumPrefs[canonical]?.let { return it }
        val normAlbum = HopMediaMetadata.normalizeForMatch(track.album.trim())
        val normArtist = HopMediaMetadata.normalizeForMatch(track.albumArtist.ifBlank { track.artist }.trim())
        if (normArtist.isNotEmpty() && normAlbum.isNotEmpty()) {
            mediumPrefs["$normArtist::$normAlbum"]?.let { return it }
        }
        if (normAlbum.isNotEmpty()) mediumPrefs[normAlbum]?.let { return it }
        val rawAlb = track.album.trim().lowercase(Locale.ROOT)
        if (rawAlb.isNotEmpty()) mediumPrefs[rawAlb]?.let { return it }
        return null
    }

    /**
     * Checks the user's cached Record Crate index for an accurate match against a Time Machine song label
     * (e.g. `"The Beatles — I Want to Hold Your Hand"` or `"Billie Jean - Michael Jackson"`).
     */
    fun findLocalMatch(context: Context, songEntry: String, creatorHint: String = ""): HopTrack? {
        val tracks = loadCachedIndexSnapshot(context)
        if (tracks.isEmpty()) return null
        return matchTrack(tracks, songEntry, creatorHint)
    }

    /**
     * Exact-first, ambiguity-safe Discover track matcher (`INV-GB-13`):
     * - Retains short artist/title names (`U2`, `H`, `Go`).
     * - Exact title+artist outranks weaker matches regardless of list order.
     * - Withholds Play (`null`) on conflicting equal-score ties across different artists.
     * - Never infers a song solely from an album title.
     */
    internal fun <T> selectDiscoverMatch(
        items: List<T>,
        songEntry: String,
        creatorHint: String = "",
        titleOf: (T) -> String,
        artistOf: (T) -> String,
        albumOf: (T) -> String,
        fileNameOf: (T) -> String,
        sameRecording: (T, T) -> Boolean = { a, b -> a == b },
    ): T? {
        val rawParts = songEntry.split("—", "–", " - ").map(String::trim).filter(String::isNotBlank)
        val parts = if (creatorHint.isNotBlank() && rawParts.size == 1) rawParts + creatorHint.trim() else rawParts
        val queryParts = parts.map(::normalizeToken).filter { it.isNotEmpty() }
        if (queryParts.isEmpty()) return null
        if (queryParts.size == 1 && queryParts[0].length < 3) return null
        val fullNorm = normalizeToken(songEntry)
        var best: T? = null
        var bestScore = 0
        var bestArtistKey = ""
        var bestTitleKey = ""
        var ambiguousTie = false
        for (item in items) {
            val titleNorm = normalizeToken(titleOf(item))
            val artistNorm = normalizeToken(artistOf(item))
            val albumNorm = normalizeToken(albumOf(item))
            val fileNorm = normalizeToken(fileNameOf(item).substringBeforeLast('.'))
            if (titleNorm.isEmpty() && fileNorm.isEmpty()) continue
            val score = scoreDiscoverMatch(queryParts, fullNorm, titleNorm, artistNorm, albumNorm, fileNorm)
            if (score > bestScore) {
                bestScore = score
                best = item
                bestArtistKey = artistNorm
                bestTitleKey = titleNorm
                ambiguousTie = false
            } else if (score == bestScore && score >= 55 && best != null && !sameRecording(best, item)) {
                if (artistNorm != bestArtistKey || (artistNorm.isEmpty() && titleNorm != bestTitleKey)) {
                    ambiguousTie = true
                }
            }
        }
        return if (bestScore >= 55 && !ambiguousTie) best else null
    }

    internal fun matchTrack(tracks: List<HopTrack>, songEntry: String, creatorHint: String = ""): HopTrack? =
        selectDiscoverMatch(
            items = tracks,
            songEntry = songEntry,
            creatorHint = creatorHint,
            titleOf = { it.title },
            artistOf = { it.artist.ifBlank { it.albumArtist } },
            albumOf = { it.album },
            fileNameOf = { it.fileName },
            sameRecording = { a, b -> a.matchesTrack(b) },
        )

    internal fun scoreDiscoverCandidate(
        songEntry: String,
        title: String,
        artist: String,
        album: String,
        fileName: String,
        creatorHint: String = "",
    ): Int {
        val rawParts = songEntry.split("—", "–", " - ").map(String::trim).filter(String::isNotBlank)
        val parts = if (creatorHint.isNotBlank() && rawParts.size == 1) rawParts + creatorHint.trim() else rawParts
        val queryParts = parts.map(::normalizeToken).filter { it.isNotEmpty() }
        if (queryParts.isEmpty()) return 0
        if (queryParts.size == 1 && queryParts[0].length < 3) return 0
        val titleNorm = normalizeToken(title)
        val artistNorm = normalizeToken(artist)
        val albumNorm = normalizeToken(album)
        val fileNorm = normalizeToken(fileName.substringBeforeLast('.'))
        if (titleNorm.isEmpty() && fileNorm.isEmpty()) return 0
        return scoreDiscoverMatch(queryParts, normalizeToken(songEntry), titleNorm, artistNorm, albumNorm, fileNorm)
    }

    internal fun scoreDiscoverMatch(
        queryParts: List<String>,
        fullNorm: String,
        titleNorm: String,
        artistNorm: String,
        @Suppress("UNUSED_PARAMETER") albumNorm: String,
        fileNorm: String,
    ): Int {
        fun matchesTitle(q: String, allowShortExact: Boolean): Int {
            if (q.isEmpty()) return 0
            val exactAllowed = allowShortExact || q.length >= 3
            return when {
                exactAllowed && (titleNorm == q || fileNorm == q) -> 65
                titleNorm.length >= 5 && q.length >= 4 && titleNorm.contains(q) -> 42
                fileNorm.length >= 5 && q.length >= 4 && fileNorm.contains(q) -> 36
                else -> 0 // INV-GB-13: Never infer a song solely from its album title!
            }
        }
        fun matchesArtist(q: String): Boolean {
            if (artistNorm.isEmpty() || q.isEmpty()) return false
            if (artistNorm == q) return true
            return artistNorm.length >= 3 && q.length >= 3 && (artistNorm.contains(q) || q.contains(artistNorm))
        }

        var best = 0
        if (queryParts.size >= 2) {
            val a = queryParts[0]
            val b = queryParts[1]
            val tA = matchesTitle(a, allowShortExact = true)
            if (tA > 0) {
                val bonus = when {
                    matchesArtist(b) -> 30
                    artistNorm.isEmpty() && b.length >= 4 && fileNorm.contains(b) -> 15
                    artistNorm.isEmpty() -> 0
                    else -> -40 // Conflicting artist drops a 65 title match to 25 (< 55 threshold).
                }
                best = maxOf(best, tA + bonus)
            }
            val tB = matchesTitle(b, allowShortExact = true)
            if (tB > 0) {
                val bonus = when {
                    matchesArtist(a) -> 30
                    artistNorm.isEmpty() && a.length >= 4 && fileNorm.contains(a) -> 15
                    artistNorm.isEmpty() -> 0
                    else -> -40
                }
                best = maxOf(best, tB + bonus)
            }
        } else {
            val q = queryParts[0]
            best = matchesTitle(q, allowShortExact = false)
        }
        if (fullNorm.length >= 6 && fileNorm.contains(fullNorm)) best = maxOf(best, 70)
        return best
    }

    private fun normalizeToken(raw: String): String =
        NON_ALNUM.replace(raw.lowercase(Locale.US), " ").trim()
            .removePrefix("the ").trim()

    /**
     * Permanent audio-track eligibility filter (`HOP-PERF-003`, `HOP-PERF-007`):
     * Playlist and CUE files (`.m3u`, `.m3u8`, `.pls`, `.cue`, `.xspf`, `.asx`, `.wpl`, `.wax`, `.ram`, etc.)
     * and non-decodable audio formats (e.g. MIDI) must NEVER be presented as playable audio tracks.
     */
    fun isAudio(fileName: String, mime: String?): Boolean {
        val trimmed = fileName.trim()
        if (trimmed.isEmpty() || trimmed.startsWith(".") || trimmed.endsWith(".hoppart", ignoreCase = true)) return false
        val dot = trimmed.lastIndexOf('.')
        val ext = if (dot > 0 && dot < trimmed.lastIndex) trimmed.substring(dot + 1).lowercase(Locale.US) else ""
        if (ext in PLAYLIST_EXTENSIONS) return false
        if (ext.isNotEmpty()) return ext in EXTENSIONS
        val cleanMime = mime?.substringBefore(';')?.trim()?.lowercase(Locale.US) ?: return false
        return cleanMime in ALLOWED_AUDIO_MIMES
    }

    /** Resolves tags + local-first/cached artwork cleanly via [HopArtworkRepository] without blocking audio. */
    suspend fun describe(context: Context, track: HopTrack, album: HopAlbum? = null, isSideB: Boolean = false): HopRecordInfo =
        withContext(Dispatchers.IO) {
            val fallback = track.title.ifBlank { track.fileName.substringBeforeLast('.') }
            val tags = if (track.canReadLocalTags()) HopMediaMetadata.readEmbeddedTags(context, track.uri, decodeArtMaxPx = HopMediaMetadata.DETAIL_500) else LocalTagSnapshot()
            val targetAlbum = album ?: groupAlbums(listOf(track)).firstOrNull()
            val resolved = targetAlbum?.let { HopArtworkRepository.shared(context).resolveLocalFirst(context, it, detail = true) }
            val frontArt = resolved?.frontDetail ?: tags.embeddedArt
                ?: track.folderArtUri?.takeIf { track.canReadLocalTags() }?.let { HopMediaMetadata.decodeSafeUri(context, it, HopMediaMetadata.DETAIL_500) }
            val vinylLabel = if (resolved?.isVerifiedVinylLabel == true) {
                if (isSideB) resolved.labelSideB ?: resolved.labelSideA else resolved.labelSideA
            } else null
            // Fall back to the album's CD disc art (or front cover art) sized cleanly to the center paper label!
            val centerLabel = vinylLabel ?: resolved?.cdDiscArt ?: frontArt
            HopRecordInfo(
                title = tags.title.ifEmpty { fallback },
                artist = tags.artist.ifEmpty { tags.albumArtist.ifEmpty { track.artist } },
                art = frontArt,
                cdCover = resolved?.cdFrontDetail ?: frontArt ?: resolved?.cdDiscArt,
                tapeCover = resolved?.cassetteCaseFront ?: frontArt ?:
                    (if (isSideB) resolved?.cassetteArtB else resolved?.cassetteArtA),
                album = tags.album.ifEmpty { track.album },
                backArt = resolved?.backDetail,
                labelArt = centerLabel,
                yearTag = tags.year.ifBlank { track.year },
                albumEvidence = resolved?.provenance,
                artSourceLabel = resolved?.sourceLabel ?: if (tags.hasEmbeddedArt) "Embedded Tag Art" else "GoldenAge Records",
                isVerifiedVinylLabel = centerLabel != null,
            )
        }
}

/**
 * Pure-Kotlin SAF tree grant coordinator for The Hop (`INV-GB-02`).
 *
 * Changing one feature's SAF tree NEVER reduces another owner's effective grants and NEVER commits
 * an unretained replacement: new durable authority is verified BEFORE committing the preference,
 * and ONLY flags not required by any remaining owner are released on the retired tree.
 */
internal object HopFolderGrantCoordinator {
    const val FLAG_READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    const val FLAG_WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    interface GrantLedger<U> {
        fun takeReadWrite(uri: U): Boolean
        fun takeRead(uri: U): Boolean
        fun hasPersistedRead(uri: U): Boolean
        fun hasPersistedWrite(uri: U): Boolean
        fun otherOwnerNeedsRead(uri: U): Boolean
        fun otherOwnerNeedsWrite(uri: U): Boolean
        fun releaseFlags(uri: U, flags: Int)
        fun saveSelection(uri: U): Boolean
    }

    sealed interface SwitchResult {
        data class Committed(val writable: Boolean, val releasedPreviousFlags: Int) : SwitchResult
        data object GrantNotRetained : SwitchResult
        data object SelectionCommitFailed : SwitchResult
    }

    fun <U> switchFolder(previous: U?, next: U, ledger: GrantLedger<U>): SwitchResult {
        val hadReadBefore = ledger.hasPersistedRead(next)
        val hadWriteBefore = ledger.hasPersistedWrite(next)
        val tookRw = ledger.takeReadWrite(next)
        if (!tookRw) {
            ledger.takeRead(next)
        }
        val retainedRead = ledger.hasPersistedRead(next)
        if (!retainedRead) {
            return SwitchResult.GrantNotRetained
        }
        val retainedWrite = ledger.hasPersistedWrite(next)
        if (!ledger.saveSelection(next)) {
            val rollbackFlags = computeRollbackFlags(
                newlyTakenRead = !hadReadBefore,
                newlyTakenWrite = !hadWriteBefore && retainedWrite,
                otherNeedsRead = ledger.otherOwnerNeedsRead(next),
                otherNeedsWrite = ledger.otherOwnerNeedsWrite(next),
            )
            if (rollbackFlags != 0) ledger.releaseFlags(next, rollbackFlags)
            return SwitchResult.SelectionCommitFailed
        }
        var releasedPrevFlags = 0
        if (previous != null && previous != next) {
            val otherRead = ledger.otherOwnerNeedsRead(previous)
            val otherWrite = ledger.otherOwnerNeedsWrite(previous)
            if (!otherRead && !otherWrite) releasedPrevFlags = releasedPrevFlags or FLAG_READ
            if (!otherWrite) releasedPrevFlags = releasedPrevFlags or FLAG_WRITE
            if (releasedPrevFlags != 0) ledger.releaseFlags(previous, releasedPrevFlags)
        }
        return SwitchResult.Committed(writable = retainedWrite, releasedPreviousFlags = releasedPrevFlags)
    }

    private fun computeRollbackFlags(
        newlyTakenRead: Boolean,
        newlyTakenWrite: Boolean,
        otherNeedsRead: Boolean,
        otherNeedsWrite: Boolean,
    ): Int {
        var flags = 0
        if (newlyTakenRead && !otherNeedsRead && !otherNeedsWrite) flags = flags or FLAG_READ
        if (newlyTakenWrite && !otherNeedsWrite) flags = flags or FLAG_WRITE
        return flags
    }
}
