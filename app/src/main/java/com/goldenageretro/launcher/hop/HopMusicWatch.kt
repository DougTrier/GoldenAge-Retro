/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.goldenageretro.launcher.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.catalog.timemachine.HistoricalArchiveStore
import com.goldenageretro.launcher.catalog.timemachine.TemporalDate
import com.goldenageretro.launcher.catalog.timemachine.TimeMachineAssetKeys
import com.goldenageretro.launcher.catalog.timemachine.rememberTimeMachineSprite
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PocketWatchButton(open: () -> Unit) {
    var watchFocus by remember { mutableStateOf(false) }
    val art = rememberTimeMachineSprite(TimeMachineAssetKeys.POCKET_WATCH)
    if (art == null) CratePill("Watch", false, onClick = open)
    else Image(
        bitmap = art, contentDescription = stringResource(R.string.hop_player_watch),
        modifier = Modifier.size(48.dp).onFocusChanged { watchFocus = it.isFocused }
            .then(if (watchFocus) Modifier.border(2.dp, Color(0xFF81F6FF), RoundedCornerShape(8.dp)) else Modifier)
            .clickable(role = Role.Button, onClick = open).padding(2.dp),
    )
}

/** Retain the selected album only in the dialog. The newspaper never receives file locations. */
internal class WatchSelection(val song: WatchTrack, val tracks: List<HopTrack>)

@Composable
internal fun BindMusicWatch(player: HopPlayer, table: HopTurntable, albums: List<HopAlbum>, visible: Boolean) {
    val currentAlbums by rememberUpdatedState(albums)
    DisposableEffect(player, table, visible) {
        if (visible) table.onPocketWatch = {
            val record = table.record
            if (record != null && player.watch == null && !table.unloading) {
                val track = record.track
                val info = record.info
                val artist = info?.artist?.ifBlank { track.artist } ?: track.artist
                val related = currentAlbums.asSequence()
                    .filter { artist.isNotBlank() && artist.equals(it.artist, ignoreCase = true) }
                    .map { it.title }.filter { it.isNotBlank() }.distinct().take(6).toList()
                val album = currentAlbums.firstOrNull { a -> a.tracks.any { it.matchesTrack(track) } }
                val tracks = album?.tracks?.takeIf { it.size <= 200 }.orEmpty()
                val snapshot = WatchTrack(
                    title = info?.title ?: track.title, artist = artist,
                    album = info?.album?.ifBlank { track.album } ?: track.album,
                    albumArtist = track.albumArtist.ifBlank { artist },
                    yearTag = info?.yearTag?.ifBlank { track.year } ?: track.year, albumEvidence = info?.albumEvidence, localAlbums = related,
                    discCount = tracks.maxOfOrNull { it.discNumber } ?: 0,
                    releaseId = HopMediaMetadata.validMbid(track.mbReleaseId),
                )
                player.watch = WatchSelection(snapshot, tracks)
            }
        }
        onDispose { table.onPocketWatch = null }
    }
}

private val WatchGold = Color(0xFFFFDA8F)

@Composable
internal fun MusicWatchDialog(selection: WatchSelection, onDismiss: () -> Unit, visit: (MusicFocus) -> Unit) {
    val track = selection.song
    val app = LocalContext.current.applicationContext
    val today = remember { LocalDate.now() }
    var loading by remember(track) { mutableStateOf(true) }
    var result by remember(track) { mutableStateOf<MusicFocus?>(null) }
    var featured by remember(track) { mutableStateOf(track) }
    var year by remember(track) { mutableIntStateOf(today.year) }
    LaunchedEffect(track) {
        val snapshot = withContext(Dispatchers.IO) {
            val archive = HistoricalArchiveStore(app)
            val rows = listOf(track.artist, track.albumArtist).distinct().flatMap { archive.artistReleases(it) }
            val releases = rows.distinctBy { it.releaseId }
            val profiles = try {
                app.assets.open("time-machine/artist_history.txt").bufferedReader().use { it.readLines() }
            } catch (_: java.io.IOException) {
                emptyList()
            }
            val songs = com.goldenageretro.launcher.catalog.timemachine.TimeMachineAlmanac.annualSongs(app)
            val history = MusicEdition.artistTimeline(track.artist, releases, today, songs, profiles.asSequence())
            val reference = try {
                app.assets.open("time-machine/album_references.txt").bufferedReader().useLines { lines ->
                    HopAlbumIdentity.identify(track, selection.tracks.map { it.title }, lines, today)
                }
            } catch (_: java.io.IOException) {
                null
            }
            val enriched = track.copy(history = history, reference = reference)
            enriched to MusicEdition.resolve(enriched, releases, today)
        }
        featured = snapshot.first
        result = snapshot.second
        loading = false
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val shape = RoundedCornerShape(18.dp)
        Column(
            Modifier.padding(vertical = 10.dp).widthIn(max = 520.dp).fillMaxWidth(0.93f)
                .background(Color(0xFF19150F), shape).border(1.dp, WatchGold, shape)
                .verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                rememberTimeMachineSprite(TimeMachineAssetKeys.POCKET_WATCH)?.let {
                    Image(it, null, Modifier.size(46.dp).padding(end = 8.dp))
                }
                BasicText("POCKET WATCH   /   MUSIC", Modifier.weight(1f),
                    style = TextStyle(color = WatchGold, fontSize = 15.sp, fontWeight = FontWeight.Bold))
                CratePill("Close", false, onClick = onDismiss)
            }
            BasicText(result?.song?.album?.ifBlank { track.title } ?: track.album.ifBlank { track.title }, style = TextStyle(
                color = Color.White, fontFamily = FontFamily.Serif, fontSize = 23.sp, fontWeight = FontWeight.Bold))
            BasicText(listOf(track.title, track.artist).filter(String::isNotBlank).joinToString("  ·  "),
                style = TextStyle(color = WatchGold, fontSize = 15.sp))
            val focus = result
            when {
                loading -> BasicText("Checking the local archive…", style = TextStyle(color = Color.White))
                focus != null -> {
                    BasicText("${focus.destinationKind}  ·  ${focus.destination.label}\n${focus.source}",
                        style = TextStyle(color = Color.White, fontSize = 14.sp))
                    if (focus.singleDate != null && focus.destinationKind != "Single") {
                        BasicText("Single release  ·  ${focus.singleDate.label}  ·  MusicBrainz archive",
                            style = TextStyle(color = Color.White, fontSize = 14.sp))
                    }
                    CratePill("Open Music Edition  ·  ${focus.destination.year}", true, large = true) { visit(focus) }
                }
                else -> {
                    BasicText("No matching release in the local catalog. Choose a year to explore without changing the album.",
                        style = TextStyle(color = Color.White, fontSize = 14.sp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        for (delta in listOf(-10, -1, 1, 10)) {
                            CratePill(if (delta < 0) "$delta" else "+$delta", false) {
                                year = (year + delta).coerceIn(TemporalDate.EARLIEST_VIDEO_GAME_YEAR, today.year)
                            }
                        }
                    }
                    CratePill("Explore $year", true, large = true) {
                        visit(MusicFocus(featured.copy(albumEvidence = null), null, null, null, "Chosen by you",
                            MusicDate(year), "Selected year"))
                    }
                }
            }
            if (!loading) MusicReleaseLookup(selection, featured, today) { result = it }
        }
    }
}
