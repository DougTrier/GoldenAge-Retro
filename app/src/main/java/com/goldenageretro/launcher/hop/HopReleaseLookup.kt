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
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private data class Choices(val text: String, val releases: List<MbReleaseCandidate> = emptyList(), val choose: Boolean = false)

internal fun watchQuery(song: WatchTrack): HopAlbumQuery? {
    val artist = song.albumArtist.ifBlank { song.artist }.trim()
    val label = HopAlbumIdentity.clean(song.album, artist)
    val title = song.reference?.title ?: label.title
    if (listOf(artist, title).any { s ->
            s.length !in 1..180 || s.any { it.isISOControl() || it in "/\\@%=" } ||
                HopAlbumIdentity.key(s) in setOf("", "unknown", "unknown album", "unknown artist")
        }) return null
    return HopAlbumQuery("", title, artist, discCount = maxOf(song.discCount, label.discs),
        mbReleaseId = song.reference?.releaseId ?: HopMediaMetadata.validMbid(song.releaseId))
}

internal fun matchesWatchQuery(query: HopAlbumQuery, release: MbReleaseCandidate, count: Int): Boolean =
    (query.mbReleaseId == null || query.mbReleaseId == release.releaseMbid) &&
        HopAlbumIdentity.key(query.albumArtist) == HopAlbumIdentity.key(release.artist) &&
        HopAlbumIdentity.key(query.albumTitle) == HopAlbumIdentity.key(release.title) &&
        (count == 0 || release.trackCount == count) &&
        (query.discCount <= 1 || release.discCount == query.discCount) &&
        release.status.equals("Official", ignoreCase = true)

private suspend fun compareDiscs(app: Context, tracks: List<HopTrack>, candidate: MbReleaseCandidate): String {
    if (tracks.isEmpty() || tracks.any { !it.fileName.endsWith(".flac", ignoreCase = true) }) {
        return "CD timing requires a complete set of separate FLAC tracks."
    }
    val order = HopDiscLayout.order(tracks.map { it.discNumber to it.trackNumber }, candidate.discCount, emptyList())
        ?: return "CD timing needs consecutive track numbers on each disc."
    if (candidate.discIds.isEmpty() || candidate.discIds.any { it.isEmpty() }) {
        return "MusicBrainz has no complete timing data for this edition."
    }
    val ids = order.map { disc ->
        val lengths = disc.map { index ->
            currentCoroutineContext().ensureActive()
            val uri = tracks[index].uri
            if (uri.scheme != "content") return "CD timing unavailable for this source."
            runInterruptible {
                app.contentResolver.openInputStream(uri)?.use { HopDiscLayout.frames(it) }
            } ?: return "FLAC timing is unavailable or does not follow CD frame boundaries."
        }
        HopDiscLayout.discId(lengths) ?: return "Track lengths fall outside the CD range."
    }
    return HopDiscLayout.compare(ids, candidate.discIds)
}

private suspend fun requestRelease(
    app: Context,
    query: HopAlbumQuery,
    tracks: List<HopTrack>,
    today: LocalDate,
): Choices {
    val client = HopArtworkClient(app)
    val id = query.mbReleaseId
    val (rows, outcome) = if (id != null) {
        val (row, response) = client.lookupReleaseByMbid(id, includeDiscIds = true)
        listOfNotNull(row) to response
    } else client.searchReleases(query)
    if (outcome is HopHttpOutcome.Throttled) return Choices("MusicBrainz is busy. Try again later.")
    if (outcome !is HopHttpOutcome.Ok && outcome !is HopHttpOutcome.NotFound) {
        return Choices("MusicBrainz unavailable. Local results are unchanged.")
    }
    val matches = rows.filter { matchesWatchQuery(query, it, tracks.size) && MusicDate.parse(it.editionDate, today) != null }
        .distinctBy { it.releaseMbid }
    if (matches.isEmpty()) return Choices("No matching dated edition from MusicBrainz.")
    if (id == null) return Choices("Choose an edition to check.", matches.take(5), choose = true)
    val release = matches.single()
    val timing = if (release.mediaFormats.any { it.equals("CD", true) }) {
        compareDiscs(app, tracks, release)
    } else "CD timing unavailable for this format."
    return Choices(timing, listOf(release))
}

/** Explicit one-time metadata request. Keep queries, choices and results scoped to the open watch. */
@Composable
internal fun MusicReleaseLookup(selection: WatchSelection, song: WatchTrack, today: LocalDate, select: (MusicFocus) -> Unit) {
    val app = LocalContext.current.applicationContext
    val initial = remember(song) { watchQuery(song) } ?: return
    var pending by remember(selection) { mutableStateOf<HopAlbumQuery?>(null) }
    var results by remember(selection) { mutableStateOf<Choices?>(null) }
    val style = TextStyle(color = Color(0xFFEDDDBF), fontSize = 13.sp)
    LaunchedEffect(selection, pending) {
        val query = pending ?: return@LaunchedEffect
        results = try {
            withTimeoutOrNull(30000L) {
                withContext(Dispatchers.IO) { requestRelease(app, query, selection.tracks, today) }
            } ?: Choices("Lookup timed out. Local results are unchanged.")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: IOException) {
            Choices("Unable to read CD timing. Check that the music folder is available.")
        } catch (_: RuntimeException) {
            Choices("Lookup unavailable. Local results are unchanged.")
        }
        pending = null
    }
    if (pending != null) {
        BasicText("Checking release information…", style = style)
        return
    }
    val choices = results
    if (choices != null) BasicText(choices.text, style = style)
    if (choices == null || choices.releases.isEmpty()) {
        val note = if (initial.mbReleaseId != null) "Sends only the release ID. CD timings stay here."
            else "Search terms  ·  " + initial.albumArtist + "  ·  " + initial.albumTitle
        BasicText(note, style = style)
        CratePill(if (initial.mbReleaseId != null) "Check edition on MusicBrainz" else "Find on MusicBrainz", false) {
            pending = initial
        }
    } else {
        val checking = choices.choose
        for (row in choices.releases) {
            val date = MusicDate.parse(row.editionDate, today) ?: continue
            val caption = listOf(date.label, row.country, row.mediaFormats.sorted().joinToString("/").take(24))
                .filter(String::isNotBlank).joinToString(" · ")
            CratePill(if (checking) caption else "Use " + caption, false) {
                if (checking) pending = initial.copy(mbReleaseId = row.releaseMbid)
                else select(MusicFocus(song.copy(album = row.title, albumEvidence = null), song.reference?.date, date,
                    null, "MusicBrainz · chosen by you", date, "Selected edition"))
            }
        }
    }
}
