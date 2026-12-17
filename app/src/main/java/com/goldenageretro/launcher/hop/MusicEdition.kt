/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import com.goldenageretro.launcher.catalog.timemachine.HistoricalArchiveRecord
import com.goldenageretro.launcher.catalog.timemachine.TemporalDate
import com.goldenageretro.launcher.catalog.timemachine.TimeMachineLaunchRequest
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/** A year or month is useful in its own right. Never present an invented first day of a release. */
internal data class MusicDate(val year: Int, val month: Int? = null, val day: Int? = null) {
    val label: String get() = listOfNotNull(year, month, day).joinToString("-") { it.toString().padStart(2, '0') }

    companion object {
        private val date = Regex("""([0-9]{4})(?:-([0-9]{2})(?:-([0-9]{2}))?)?""")
        fun parse(raw: String?, today: LocalDate): MusicDate? {
            val match = date.matchEntire(raw?.trim() ?: return null) ?: return null
            val year = match.groupValues[1].toInt()
            val month = match.groups[2]?.value?.toInt()
            val day = match.groups[3]?.value?.toInt()
            if (year !in TemporalDate.EARLIEST_VIDEO_GAME_YEAR..today.year || month != null && month !in 1..12) return null
            val calendar = YearMonth.of(year, month ?: 1)
            if (day != null && !calendar.isValidDay(day)) return null
            if (calendar.atDay(day ?: 1).isAfter(today)) return null
            return MusicDate(year, month, day)
        }
    }
}

/** Frozen on the watch tap. No URIs, account names or audio leave the player with this snapshot. */
internal data class WatchTrack(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val yearTag: String,
    val albumEvidence: HopAlbumProvenance?,
    val localAlbums: List<String>,
    val history: List<ArtistMilestone> = emptyList(),
    val discCount: Int = 0,
    val releaseId: String? = null,
    val reference: AlbumReference? = null,
)

internal data class ArtistMilestone(val year: Int, val text: String, val source: String)

internal data class MusicFocus(
    val song: WatchTrack,
    val albumDate: MusicDate?,
    val editionDate: MusicDate?,
    val singleDate: MusicDate?,
    val source: String,
    val destination: MusicDate,
    val destinationKind: String,
) {
    val timeline: List<ArtistMilestone> = song.history.filter { it.year <= destination.year }
        .distinct().sortedBy { it.year }.takeLast(12)

    fun request() = TimeMachineLaunchRequest(
        targetYear = destination.year, targetMonth = destination.month, targetDay = destination.day,
        gameTitle = song.album.ifBlank { song.title }, platformId = null, musicFocus = this,
    )
}

internal object MusicEdition {
    private fun key(s: String) = s.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

    private fun uniqueDate(dates: List<MusicDate>): MusicDate? {
        val best = dates.maxByOrNull { if (it.day != null) 3 else if (it.month != null) 2 else 1 } ?: return null
        return best.takeIf {
            dates.all { d -> d.year == best.year && (d.month == null || d.month == best.month) && (d.day == null || d.day == best.day) }
        }
    }

    private fun verifiedReleases(rows: List<HistoricalArchiveRecord>, today: LocalDate) =
        rows.filter { row ->
            row.category.name == "MUSIC" && row.eventType == "ORIGINAL_RELEASE" &&
                row.verificationStatus.name in setOf("VERIFIED_PRIMARY", "VERIFIED_CORROBORATED", "SOURCED_SECONDARY") &&
                row.datePrecision.name in setOf("EXACT_DAY", "EXACT_MONTH", "YEAR_ONLY") &&
                row.conflictStatus.name == "NONE" &&
                row.primaryProviderId == "musicbrainz" && row.primaryRecordId.isNotBlank() &&
                row.title.contains(" — ") && row.year <= today.year
        }

    /** Credit only exact artist matches. Never infer a band's history from a song title or a substring. */
    fun artistTimeline(
        artistName: String,
        rows: List<HistoricalArchiveRecord>,
        today: LocalDate,
        annualSongs: Map<Int, List<String>>,
        profiles: Sequence<String>,
    ): List<ArtistMilestone> {
        val artist = key(artistName)
        if (artist.isBlank() || artist in setOf("unknown artist", "various artists", "unknown")) return emptyList()
        val history = mutableListOf<ArtistMilestone>()
        profiles.forEach { line ->
            val fields = line.split('|')
            if (fields.size != 5 || fields[0].split(';').none { key(it) == artist }) return@forEach
            val year = fields[1].toIntOrNull() ?: return@forEach
            if (year <= today.year && fields[4].startsWith("https://")) {
                history.add(ArtistMilestone(year, fields[2], fields[3]))
            }
        }
        verifiedReleases(rows, today).filter {
            key(it.title.substringAfterLast(" — ")) == artist && it.releaseType in setOf("ALBUM", "SINGLE")
        }.groupBy { it.title to it.releaseType }.values.forEach { matches ->
            val item = matches.first()
            if (matches.all { it.primaryRecordId == item.primaryRecordId && it.year == item.year }) {
                val kind = if (item.releaseType == "ALBUM") "Album" else "Single"
                history.add(ArtistMilestone(item.year, "$kind  ·  ${item.title.substringBeforeLast(" — ")}", "MusicBrainz"))
            }
        }
        for ((year, titles) in annualSongs) {
            for (credit in titles) {
                val parts = credit.split(" - ", limit = 2)
                if (parts.size == 2 && key(parts[0]) == artist && parts[1].isNotBlank() && year <= today.year) {
                    history.add(ArtistMilestone(year, "On the radio  ·  ${parts[1]}", "GoldenAge almanac"))
                }
            }
        }
        return history.distinct().sortedBy { it.year }
    }

    fun resolve(song: WatchTrack, rows: List<HistoricalArchiveRecord>, today: LocalDate): MusicFocus? {
        val artist = key(song.artist)
        val albumArtist = key(song.albumArtist.ifBlank { song.artist })
        val label = HopAlbumIdentity.clean(song.album, song.albumArtist.ifBlank { song.artist })
        val reference = song.reference
        val albumTitle = reference?.title ?: label.title
        val evidence = song.albumEvidence?.takeIf {
            it.provider == "musicbrainz+caa" && it.status == "MATCHED" &&
                when (it.matchKind) {
                    "MANUAL" -> it.releaseMbid.isNotBlank()
                    "EXACT_EDITION" -> it.confidence >= HopMusicBrainzMatcher.EXACT_EDITION_THRESHOLD && it.releaseMbid.isNotBlank()
                    "RELEASE_GROUP" -> it.confidence >= HopMusicBrainzMatcher.RELEASE_GROUP_THRESHOLD && it.releaseGroupMbid.isNotBlank()
                    else -> false
                } &&
                it.matchedArtist.isNotBlank() && key(it.matchedArtist) == albumArtist &&
                it.matchedTitle.isNotBlank() && HopAlbumIdentity.key(it.matchedTitle) == HopAlbumIdentity.key(albumTitle)
        }
        val original = MusicDate.parse(evidence?.originalDate, today)
        val edition = MusicDate.parse(evidence?.takeUnless { it.matchKind == "RELEASE_GROUP" }?.editionDate, today)
        val matched = verifiedReleases(rows, today)
        fun dates(type: String, name: String, by: String): List<MusicDate> {
            if (name.isBlank() || by.isBlank()) return emptyList()
            val exact = matched.filter {
                it.releaseType == type && key(it.title.substringBeforeLast(" — ")) == key(name) &&
                    key(it.title.substringAfterLast(" — ")) == by
            }
            if (exact.map { it.primaryRecordId }.distinct().size > 1) return emptyList()
            return exact.mapNotNull {
                val month = it.month.takeUnless { _ -> it.datePrecision.name == "YEAR_ONLY" }
                val day = it.day.takeIf { _ -> it.datePrecision.name == "EXACT_DAY" && month != null }
                MusicDate.parse(MusicDate(it.year, month, day).label, today)
            }
        }
        val albums = dates("ALBUM", albumTitle, albumArtist) + listOfNotNull(original, reference?.date)
        val album = uniqueDate(albums)
        val single = uniqueDate(dates("SINGLE", song.title, artist))
        val yearTag = MusicDate.parse(song.yearTag, today)
        val folderDate = MusicDate.parse(label.year, today)
        val conflict = albums.isNotEmpty() && album == null ||
            album != null && edition != null && album.year > edition.year
        val target = if (conflict) null else album ?: edition ?: yearTag ?: folderDate ?: single
        if (target == null) return null
        val kind = when {
            reference != null -> listOf("Album release", reference.medium).filter(String::isNotBlank).joinToString(" · ")
            album != null -> "Original album"
            edition != null -> "Album edition"
            yearTag != null -> "Library year"
            folderDate != null -> "Folder year"
            else -> "Single"
        }
        val source = when {
            reference != null -> reference.source
            album != null && original != null -> "MusicBrainz album group"
            album != null || kind == "Single" -> "MusicBrainz · local archive"
            edition != null -> "MusicBrainz edition"
            kind == "Folder year" -> "From the folder name · release unverified"
            else -> "Library metadata · release unverified"
        }
        return MusicFocus(song.copy(albumEvidence = null, album = albumTitle), album, edition, single, source, target, kind)
    }
}
