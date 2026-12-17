/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.database.sqlite.SQLiteDatabase
import android.view.KeyEvent
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class MusicResponse(val request: MusicQuery, val page: HopSearch.Page?)

private data class MusicQuery(val text: String, val history: List<HopSearch.Position> = emptyList()) {
    val position get() = history.lastOrNull() ?: HopSearch.Position()
}

@Composable
internal fun HopMusicSearchButton(tracks: List<HopTrack>, manager: HopNetworkLibraryManager, play: (HopTrack) -> Unit) {
    var open by remember { mutableStateOf(false) }
    CratePill(stringResource(R.string.hop_search_shortcut), active = open) { open = true }
    if (open) HopMusicSearchDialog(tracks, manager, "", { open = false }, play)
}

@Composable
internal fun HopMusicSearchDialog(
    tracks: List<HopTrack>,
    manager: HopNetworkLibraryManager,
    initialWords: String,
    close: () -> Unit,
    play: (HopTrack) -> Unit,
) {
    val local = remember(tracks) { tracks.filter { !it.isNetwork } }
    var query by remember { mutableStateOf(MusicQuery(initialWords.take(128))) }
    // One local index per open dialog. Replace only the query, never the index, on typing.
    var response by remember(local) { mutableStateOf<MusicResponse?>(null) }
    var unavailable by remember(local) { mutableStateOf(false) }
    LaunchedEffect(local, manager) {
        try {
            withContext(HopBackground.search) {
                SQLiteDatabase.create(null).use { db ->
                    HopSearch.localIndex(db, local)
                    val links = local.mapNotNullTo(hashSetOf()) { it.linkedNetworkUri?.toString() }
                    snapshotFlow { query }.latestMusicQuery { request ->
                        val match = HopSearch.expression(request.text)
                        if (match.isEmpty()) return@latestMusicQuery
                        val page = try {
                            HopSearch.page(db, local, links, manager, match, request.position)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { null }
                        currentCoroutineContext().ensureActive()
                        if (query == request) response = MusicResponse(request, page)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { unavailable = true }
    }
    val current = response?.takeIf { it.request == query }
    val page = current?.page
    val gold = Color(0xFFFFD58A)
    val caption = TextStyle(color = gold, fontSize = 15.sp)
    val prompt = "Search all music by artist, album or track"
    Dialog(onDismissRequest = { close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        com.goldenageretro.launcher.RegisterLocalCompanionInput()
        androidx.compose.foundation.layout.Box {
            com.goldenageretro.launcher.typewriter.TypewriterDialogHost {
                val focus = remember { FocusRequester() }
                val keyboard = LocalSoftwareKeyboardController.current
                val navigation = LocalFocusManager.current
                LaunchedEffect(Unit) { if (initialWords.isEmpty()) focus.requestFocus() }
                Column(
                    Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.92f)
                        .onPreviewKeyEvent {
                            val event = it.nativeKeyEvent
                            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_B || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                                if (event.action == KeyEvent.ACTION_UP) close()
                                true
                            } else false
                        }
                        .background(Color(0xFF19140F), RoundedCornerShape(14.dp))
                        .border(1.dp, gold, RoundedCornerShape(14.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BasicTextField(
                            value = query.text,
                            onValueChange = { query = MusicQuery(it.take(128)) },
                            modifier = Modifier.weight(1f).focusRequester(focus)
                                .onPreviewKeyEvent {
                                    val key = it.nativeKeyEvent
                                    if (key.keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
                                        key.action == KeyEvent.ACTION_DOWN && !page?.tracks.isNullOrEmpty()
                                    ) {
                                        keyboard?.hide()
                                        navigation.moveFocus(FocusDirection.Down)
                                    } else false
                                }
                                .semantics { contentDescription = prompt }
                                .background(Color.Black, RoundedCornerShape(6.dp)).padding(12.dp),
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 17.sp),
                            cursorBrush = SolidColor(gold),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                keyboard?.hide()
                                navigation.moveFocus(FocusDirection.Down)
                            }),
                            decorationBox = { inner ->
                                if (query.text.isEmpty()) BasicText(prompt, style = caption, maxLines = 1)
                                inner()
                            },
                        )
                        CratePill("Close", active = false) { close() }
                    }
                    when {
                        unavailable || current != null && page == null -> BasicText("Music index unavailable. Close and retry.", style = caption)
                        HopSearch.expression(query.text).isEmpty() -> BasicText("Type part of a name. Results include local and network music.", style = caption)
                        page == null -> BasicText("Searching…", style = caption)
                        page.tracks.isEmpty() -> BasicText("No matching tracks", style = caption)
                        else -> {
                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(page.tracks) { track ->
                                    var focused by remember { mutableStateOf(false) }
                                    TrackRow(track, focused, modifier = Modifier.onFocusChanged { focused = it.isFocused }) {
                                        close()
                                        play(track)
                                    }
                                }
                            }
                        }
                    }
                    if (query.history.isNotEmpty() || page?.next != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (query.history.isNotEmpty()) CratePill("Previous", false) {
                                query = query.copy(history = query.history.dropLast(1))
                            }
                            BasicText("Page ${query.history.size + 1}", style = caption)
                            page?.next?.let { next ->
                                CratePill("Next", false) { query = query.copy(history = query.history + next) }
                            }
                        }
                    }
                }
            }
            HopVoiceInput { words -> query = MusicQuery(words.take(128)) }
        }
    }
}
