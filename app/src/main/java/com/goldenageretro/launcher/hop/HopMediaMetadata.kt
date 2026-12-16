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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Locale

/**
 * Local-first music metadata, safe image validation/decoding, and deterministic Unicode normalization for The Hop.
 *
 * Never modifies user audio files, never uploads paths or file contents, and bounds every image decode in both
 * compressed byte size and pixel dimensions to defend against corrupt tags or decompression bombs.
 */
internal object HopMediaMetadata {
    const val MAX_LOCAL_IMAGE_BYTES = 8 * 1024 * 1024
    const val MAX_DECODE_DIMENSION = 4096
    const val THUMB_250 = 250
    const val DETAIL_500 = 500
    private val MBID_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val PUNCT_KEEP_UNICODE = Regex("[^\\p{L}\\p{N}\\s]+")
    private val SPACES = Regex("\\s+")
    private val YEAR_REGEX = Regex("\\b(19\\d{2}|20\\d{2})\\b")
    private val LUCENE_SPECIAL = setOf('+', '-', '&', '|', '!', '(', ')', '{', '}', '[', ']', '^', '"', '~', '*', '?', ':', '\\', '/')

    /** INV-HOP-ART-008: Front, back, vinyl label, CD, and cassette local sidecar names checked inside authorized SAF directories. */
    val FRONT_SIDECARS = setOf("cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "folder.jpg", "folder.jpeg", "folder.png", "front.jpg", "front.jpeg", "front.png", "front.webp", "album.jpg", "album.png")
    val BACK_SIDECARS = setOf("back.jpg", "back.jpeg", "back.png", "back.webp", "backcover.jpg", "backcover.png")
    val LABEL_A_SIDECARS = setOf("label.jpg", "label.jpeg", "label.png", "label.webp", "label_a.jpg", "label_a.jpeg", "label_a.png", "label_a.webp", "label-a.jpg", "label-a.png", "side_a.jpg", "side_a.png")
    val LABEL_B_SIDECARS = setOf("label_b.jpg", "label_b.jpeg", "label_b.png", "label_b.webp", "label-b.jpg", "label-b.png", "side_b.jpg", "side_b.png")
    val CD_FRONT_SIDECARS = setOf("cd_front.jpg", "cd_front.jpeg", "cd_front.png", "cd_front.webp", "cd-front.jpg", "cd-front.png", "cd_cover.jpg", "cd_cover.png")
    val CD_BACK_SIDECARS = setOf("cd_back.jpg", "cd_back.jpeg", "cd_back.png", "cd_back.webp", "cd-back.jpg", "cd-back.png", "cd_inlay.jpg", "cd_inlay.png")
    val CD_DISC_SIDECARS = setOf("cd_disc.jpg", "cd_disc.jpeg", "cd_disc.png", "cd_disc.webp", "cd-disc.jpg", "cd-disc.png", "disc.jpg", "disc.jpeg", "disc.png", "disc.webp", "cd.jpg", "cd.jpeg", "cd.png", "cd.webp")
    val CASSETTE_CASE_FRONT_SIDECARS = setOf("cassette_case.jpg", "cassette_case.jpeg", "cassette_case.png", "cassette_case.webp", "cassette_case_front.jpg", "cassette_case_front.png", "jcard.jpg", "jcard.png", "jcard_front.jpg", "jcard_front.png", "tape_case.jpg", "tape_case.png")
    val CASSETTE_CASE_BACK_SIDECARS = setOf("cassette_case_back.jpg", "cassette_case_back.jpeg", "cassette_case_back.png", "cassette_case_back.webp", "jcard_back.jpg", "jcard_back.png", "tape_case_back.jpg", "tape_case_back.png")
    val CASSETTE_A_SIDECARS = setOf("cassette.jpg", "cassette.jpeg", "cassette.png", "cassette.webp", "cassette_a.jpg", "cassette_a.jpeg", "cassette_a.png", "cassette_a.webp", "tape.jpg", "tape.png", "tape_a.jpg", "tape_a.png")
    val CASSETTE_B_SIDECARS = setOf("cassette_b.jpg", "cassette_b.jpeg", "cassette_b.png", "cassette_b.webp", "tape_b.jpg", "tape_b.png")
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp")

    /** Returns true when a lowercased filename is an image ending in one of [suffixes] (e.g. `album-front.jpg`). */
    fun hasImageSuffix(lowerName: String, vararg suffixes: String): Boolean {
        val dot = lowerName.lastIndexOf('.')
        if (dot <= 0) return false
        val ext = lowerName.substring(dot + 1)
        if (ext !in IMAGE_EXTS) return false
        val stem = lowerName.substring(0, dot)
        return suffixes.any { stem.endsWith(it) }
    }

    /** Returns canonical lowercase UUID if [raw] is a valid MusicBrainz ID, or null otherwise. */
    fun validMbid(raw: String?): String? {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        return cleaned.takeIf { MBID_REGEX.matches(it) }
    }

    /**
     * Deterministic Unicode-aware normalizer: preserves non-Latin scripts (Japanese, Cyrillic, Korean, etc.),
     * folds Latin diacritics (é -> e), collapses punctuation/whitespace, and keeps meaningful distinctions.
     */
    fun normalizeForMatch(raw: String): String {
        if (raw.isBlank()) return ""
        val nfd = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
        val noDiacritics = DIACRITICS.replace(nfd, "")
        val lowered = noDiacritics.lowercase(Locale.ROOT)
        val cleaned = PUNCT_KEEP_UNICODE.replace(lowered, " ")
        return SPACES.replace(cleaned, " ").trim()
    }

    /** Leading-article-stripped comparison key ("The Beatles" -> "beatles", preserving short standalone words). */
    fun normalizeStripArticle(raw: String): String {
        val norm = normalizeForMatch(raw)
        return when {
            norm.startsWith("the ") && norm.length > 5 -> norm.removePrefix("the ").trim()
            norm.startsWith("a ") && norm.length > 3 -> norm.removePrefix("a ").trim()
            norm.startsWith("an ") && norm.length > 4 -> norm.removePrefix("an ").trim()
            else -> norm
        }
    }

    /** Escapes Lucene query special characters cleanly before URL-encoding MusicBrainz search queries. */
    fun escapeLucene(raw: String): String {
        val trimmed = raw.trim().take(160)
        val sb = StringBuilder(trimmed.length + 16)
        for (ch in trimmed) {
            if (ch in LUCENE_SPECIAL) sb.append('\\')
            if (!ch.isISOControl()) sb.append(ch)
        }
        return sb.toString().trim()
    }

    /** Extracts a verified 4-digit year string (1900..2099) from an ID3/Vorbis/MP4 date tag without inventing dates. */
    fun extractYear(rawDate: String?): String {
        if (rawDate.isNullOrBlank()) return ""
        return YEAR_REGEX.find(rawDate)?.groupValues?.getOrNull(1).orEmpty()
    }

    /**
     * Checks magic header bytes for supported safe raster formats (JPEG, PNG, WebP).
     * Rejects spoofed MIME types, SVG/XML scripts, HTML error pages, and truncated buffers.
     */
    fun detectImageMime(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        // JPEG: FF D8 FF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return "image/jpeg"
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 &&
            bytes[4].toInt() == 0x0D && bytes[5].toInt() == 0x0A && bytes[6].toInt() == 0x1A && bytes[7].toInt() == 0x0A
        ) return "image/png"
        // WebP: RIFF....WEBP
        if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            bytes[8].toInt() == 0x57 && bytes[9].toInt() == 0x45 && bytes[10].toInt() == 0x42 && bytes[11].toInt() == 0x50
        ) return "image/webp"
        return null
    }

    /**
     * Safely decodes validated JPEG/PNG/WebP bytes within [maxDimension]px and [MAX_DECODE_DIMENSION] ceiling.
     * Returns null for image bombs, corrupt files, or unsupported formats.
     */
    fun decodeSafeBitmap(bytes: ByteArray, targetMaxPx: Int): Bitmap? {
        if (bytes.isEmpty() || bytes.size > MAX_LOCAL_IMAGE_BYTES) return null
        if (detectImageMime(bytes) == null) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || w > MAX_DECODE_DIMENSION || h > MAX_DECODE_DIMENSION) return null
        if (w.toLong() * h.toLong() > 16_777_216L) return null
        var sample = 1
        val cap = targetMaxPx.coerceIn(64, MAX_DECODE_DIMENSION)
        while (w / sample > cap * 2 || h / sample > cap * 2) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }

    /** Reads bounded bytes from a SAF [uri] (never exceeds [maxBytes], safe on revoked permissions or missing SD cards). */
    fun readBoundedUriBytes(context: Context, uri: Uri, maxBytes: Int = MAX_LOCAL_IMAGE_BYTES): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                if (n == 0) continue
                total += n
                if (total > maxBytes) return@runCatching null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    /** Safely decodes a SAF image URI into a Compose [ImageBitmap], rejecting huge or invalid images. */
    fun decodeSafeUri(context: Context, uri: Uri, targetMaxPx: Int): ImageBitmap? {
        val bytes = readBoundedUriBytes(context, uri) ?: return null
        return decodeSafeBitmap(bytes, targetMaxPx)?.asImageBitmap()
    }

    /**
     * Mixed-album folder guard: returns true ONLY when a directory's audio files do not contain conflicting
     * album identities, preventing a single `cover.jpg` in a mixed folder from mislabeling unrelated tracks.
     */
    fun folderSidecarIsUnambiguous(albumHintsInFolder: List<String>, artistHintsInFolder: List<String>): Boolean {
        val distinctAlbums = albumHintsInFolder.map(::normalizeStripArticle).filter(String::isNotBlank).toSet()
        if (distinctAlbums.size > 1) return false
        if (distinctAlbums.isEmpty()) {
            val distinctArtists = artistHintsInFolder.map(::normalizeStripArticle).filter(String::isNotBlank).toSet()
            if (distinctArtists.size > 2) return false
        }
        return true
    }

    /** Reads local audio tags & optional embedded art cleanly without throwing on corrupt or missing media. */
    fun readEmbeddedTags(context: Context, uri: Uri, decodeArtMaxPx: Int = DETAIL_500): LocalTagSnapshot {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, uri)
            val title = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
            val artist = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
            val albumArtist = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty().trim()
            val album = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().trim()
            val date = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
                ?: reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
            val disc = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
                ?.substringBefore('/')?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val track = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                ?.substringBefore('/')?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val durationMs = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val artBytes = if (decodeArtMaxPx > 0) {
                try {
                    reader.embeddedPicture
                } catch (_: OutOfMemoryError) {
                    null
                }
            } else null
            val art = artBytes?.let {
                try {
                    decodeSafeBitmap(it, decodeArtMaxPx)?.asImageBitmap()
                } catch (_: OutOfMemoryError) {
                    null
                }
            }
            LocalTagSnapshot(
                title = title,
                artist = artist,
                albumArtist = albumArtist,
                album = album,
                year = extractYear(date),
                discNumber = disc,
                trackNumber = track,
                durationMs = durationMs,
                embeddedArt = art,
                hasEmbeddedArt = art != null,
            )
        } catch (_: Exception) {
            LocalTagSnapshot()
        } catch (_: OutOfMemoryError) {
            LocalTagSnapshot()
        } finally {
            runCatching { reader.release() }
        }
    }
}

/** Snapshot of tags safely extracted from a local audio file via Android's platform metadata retriever. */
internal data class LocalTagSnapshot(
    val title: String = "",
    val artist: String = "",
    val albumArtist: String = "",
    val album: String = "",
    val year: String = "",
    val discNumber: Int = 1,
    val trackNumber: Int = 0,
    val durationMs: Long = 0L,
    val embeddedArt: ImageBitmap? = null,
    val hasEmbeddedArt: Boolean = false,
)
