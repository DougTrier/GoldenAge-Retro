/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import java.time.LocalDate

/** Local catalog data never overrides a conflicting tag, a different artist, or a different disc layout. */
internal data class AlbumReference(
    val title: String,
    val date: MusicDate,
    val medium: String,
    val source: String,
    val releaseId: String?,
    val discSizes: List<Int>,
)

internal data class AlbumLabel(val title: String, val year: String, val discs: Int)

internal object HopAlbumIdentity {
    private val discSet = Regex("""(?i)[\[(]\s*([1-9]\d?)\s*[x×-]?\s*(?:cds?|discs?|compact discs?)\s*[\])]""")
    private val noise = Regex("""(?i)\s*[\[(](?:flac|mp3|alac|wav|ape|lossless|320kbps)\b[^\])]{0,40}[\])]""")
    private val leadingYear = Regex("""^(?:[\[(]((?:19|20)\d{2})[\])]\s*-?\s*|((?:19|20)\d{2})\s*-\s*)(.+)$""")
    private val afterDiscs = Regex("""^\s*[-–]?\s*[\[(]?((?:19|20)\d{2})[\])]?(?:\s+[-–]\s+.{1,64})?\s*$""")
    private val wrappedYear = Regex("""^(.+?)\s+[\[(]((?:19|20)\d{2})[\])]$""")

    fun clean(raw: String, artist: String): AlbumLabel {
        var text = noise.replace(raw.take(512), " ").trim().removePrefix("!").trim()
        var year = ""
        val credit = artist.trim()
        if (credit.isNotEmpty() && text.startsWith(credit, ignoreCase = true)) {
            val suffix = text.drop(credit.length).trimStart()
            if (suffix.startsWith("-") || suffix.startsWith("–")) text = suffix.drop(1).trim()
        }
        leadingYear.matchEntire(text)?.let {
            year = it.groupValues[1].ifEmpty { it.groupValues[2] }
            text = it.groupValues[3].trim()
        }
        val set = discSet.find(text)
        if (set != null) {
            val tail = text.substring(set.range.last + 1)
            val dated = afterDiscs.matchEntire(tail)
            if (dated != null && year.isEmpty()) year = dated.groupValues[1]
            text = if (dated != null || tail.isBlank()) text.take(set.range.first).trim()
                else discSet.replace(text, " ").trim()
        }
        wrappedYear.matchEntire(text)?.let {
            if (year.isEmpty()) year = it.groupValues[2]
            text = it.groupValues[1].trim()
        }
        return AlbumLabel(text.ifBlank { raw }, year, set?.groupValues?.get(1)?.toIntOrNull() ?: 0)
    }

    fun key(raw: String) = HopMediaMetadata.normalizeForMatch(raw.replace("&", " and "))

    fun identify(song: WatchTrack, tracks: List<String>, rows: Sequence<String>, today: LocalDate): AlbumReference? {
        val artist = song.albumArtist.ifBlank { song.artist }
        if (artist.isBlank() || song.album.isBlank() || tracks.isEmpty()) return null
        val label = clean(song.album, artist)
        val title = key(label.title)
        val credit = key(artist)
        val trackKeys = tracks.map(::key).toSet()
        val years = listOf(song.yearTag.take(4), label.year).mapNotNull(String::toIntOrNull).distinct()
        return rows.mapNotNull { line ->
            val f = line.split('|')
            if (f.size != 10 || f[0].split(';').none { key(it) == credit }) return@mapNotNull null
            val exact = title == key(f[1])
            if (!exact && f[2].split(';').none { it.isNotBlank() && key(it) == title }) return@mapNotNull null
            val date = MusicDate.parse(f[3], today) ?: return@mapNotNull null
            val counts = f[4].split('+').map { it.toIntOrNull() ?: return@mapNotNull null }
            if (counts.any { it !in 1..99 } || counts.sum() != tracks.size) return@mapNotNull null
            if (years.any { it != date.year } || label.discs > 0 && counts.size != label.discs) return@mapNotNull null
            if (song.discCount > 1 && song.discCount != counts.size) return@mapNotNull null
            val anchors = f[5].split(';').map(::key).filter(String::isNotBlank).distinct()
            if (anchors.count { it in trackKeys } < 2) return@mapNotNull null
            if (!exact && (years.size != 1 || label.discs != counts.size)) return@mapNotNull null
            val id = HopMediaMetadata.validMbid(f[8])
            if (id != null && song.releaseId != null && id != song.releaseId) return@mapNotNull null
            if (!f[9].startsWith("https://")) return@mapNotNull null
            AlbumReference(f[1], date, f[6], f[7], id, counts)
        }.singleOrNull()
    }
}
