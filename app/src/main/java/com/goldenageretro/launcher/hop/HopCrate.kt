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
)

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

/** What the file says about itself. [art] is embedded cover art or folder artwork, when present. */
internal class HopRecordInfo(val title: String, val artist: String, val art: ImageBitmap?, val album: String = "")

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
                    ),
                )
            }
            out
        }.getOrNull()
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
                        .put("artUri", t.folderArtUri?.toString().orEmpty()),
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
        context.contentResolver.query(childrenUri, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1).orEmpty()
                val mime = cursor.getString(2)
                when {
                    mime == DocumentsContract.Document.MIME_TYPE_DIR -> {
                        if (!name.startsWith(".")) subdirs.add(id to name)
                    }
                    folderArt == null && name.lowercase(Locale.US) in COVER_NAMES -> {
                        folderArt = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    }
                    isAudio(name, mime) -> localAudio.add(id to name)
                }
            }
        }
        for ((id, name) in localAudio) {
            if (found.size >= MAX_SCAN_FILES) break
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            val parsed = parseFileName(name, parentLabel)
            found.add(
                HopTrack(
                    uri = docUri,
                    fileName = name,
                    title = parsed.title,
                    artist = parsed.artist,
                    album = parsed.album,
                    trackNumber = parsed.trackNumber,
                    folderArtUri = folderArt,
                ),
            )
        }
        for ((subId, subName) in subdirs) {
            if (found.size >= MAX_SCAN_FILES) break
            scanDir(context, treeUri, subId, depth + 1, subName, found)
        }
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

    /** Groups a flat track list into virtual LP albums with Side A / Side B splits. */
    fun groupAlbums(tracks: List<HopTrack>): List<HopAlbum> {
        if (tracks.isEmpty()) return emptyList()
        val buckets = LinkedHashMap<String, MutableList<HopTrack>>()
        for (track in tracks) {
            val key = track.album.ifBlank { track.artist.ifBlank { "Singles & Loose Records" } }
            buckets.getOrPut(key) { ArrayList() }.add(track)
        }
        return buckets.entries.map { (title, list) ->
            val sorted = list.sortedWith(
                compareBy<HopTrack> { it.discNumber }
                    .thenBy { it.trackNumber }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.fileName },
            )
            val splitAt = if (sorted.size >= 4) (sorted.size + 1) / 2 else sorted.size
            val artist = sorted.firstNotNullOfOrNull { it.artist.takeIf(String::isNotBlank) }.orEmpty()
            HopAlbum(
                key = title.lowercase(Locale.US),
                title = title,
                artist = artist,
                tracks = sorted,
                sideA = sorted.subList(0, splitAt),
                sideB = if (splitAt < sorted.size) sorted.subList(splitAt, sorted.size) else emptyList(),
                coverTrack = sorted.firstOrNull { it.folderArtUri != null } ?: sorted.first(),
            )
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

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

    fun isAudio(fileName: String, mime: String?): Boolean =
        mime?.startsWith("audio/") == true || fileName.substringAfterLast('.', "").lowercase(Locale.US) in EXTENSIONS

    /** The file's own title, artist, album and picture (embedded art or folder art fallback). */
    suspend fun describe(context: Context, track: HopTrack): HopRecordInfo = withContext(Dispatchers.IO) {
        val fallback = track.title.ifBlank { track.fileName.substringBeforeLast('.') }
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, track.uri)
            val title = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim().orEmpty()
            val artist = (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))?.trim().orEmpty()
            val album = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim().orEmpty()
            val art = reader.embeddedPicture?.let(::decodeArt) ?: track.folderArtUri?.let { decodeArtUri(context, it) }
            HopRecordInfo(
                title = title.ifEmpty { fallback },
                artist = artist.ifEmpty { track.artist },
                art = art,
                album = album.ifEmpty { track.album },
            )
        } catch (_: RuntimeException) {
            val art = track.folderArtUri?.let { decodeArtUri(context, it) }
            HopRecordInfo(fallback, track.artist, art, track.album)
        } finally {
            runCatching { reader.release() }
        }
    }

    private fun decodeArtUri(context: Context, uri: Uri): ImageBitmap? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let(::decodeArt)
    }.getOrNull()

    private fun decodeArt(bytes: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_ART_PIXELS * 2) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }
}
