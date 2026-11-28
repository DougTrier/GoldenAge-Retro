/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.endLine
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.rememberFolderSelection
import com.goldenageretro.persistence.AndroidStorageFolderBrowser
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The limits offered, smallest first; the default is [GameCopies.DEFAULT_LIMIT]. */
private val LIMITS = listOf(8L, 16L, 32L, 64L, 128L, 256L).map { it * 1024 * 1024 * 1024 }

/** What the read-only list says about the names it shows, in short lines a controller steps through one by one. */
private val EARLIER_NOTE = listOf(R.string.copies_earlier_recorded, R.string.copies_earlier_changed,
    R.string.copies_earlier_unsafe, R.string.copies_earlier_decide)

/**
 * Copies of network games, in Settings, Storage (baseline 613): where copies go (a folder on this device's own storage),
 * the most they may use, and each copy with Keep (never removed to make room) and Remove (the copy only). While kept
 * copies are not offered ([keptCopiesOffered], not in 1.33.0.0; Doug, November 26, 2026, after Codex's eleventh
 * release re-audit: "List, don't delete") it says so and lists, read only, the names an earlier version recorded, each
 * with its volume and its path as recorded, unfinished copies included, from one read of the record (Codex release
 * re-audit 12). Nothing is deleted, written or checked: a recorded name may since hold a file the person put there, and
 * an interrupted copy can leave a file under a name it never recorded, so the page says it cannot tell what is safe to
 * delete.
 */
@Composable
internal fun GameCopiesSection(theme: Theme) { rememberGameCopiesContent873(theme).content() }

@Composable
internal fun rememberGameCopiesContent873(theme: Theme): StorageContent873 {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var folder by remember { mutableStateOf<String?>(null) }
    var limit by remember { mutableStateOf(GameCopies.DEFAULT_LIMIT) }
    var copies by remember { mutableStateOf<List<GameCopy>>(emptyList()) }
    // While copies are off: what an earlier version recorded, from one read; null until read or when unreadable.
    var earlier by remember { mutableStateOf<EarlierCopies?>(null) }
    var said by remember { mutableStateOf<Int?>(null) }
    var readable by remember { mutableStateOf(true) }
    val run by GameCopies.progress.collectAsState()
    LaunchedEffect(refresh, run?.state) {
        if (!keptCopiesOffered) {
            // One read off the main thread (INV-884), applied together on it: the folder, the list and whether it is
            // whole always come from the same record, and the page never shows half of an update.
            val now = withContext(Dispatchers.IO) { GameCopies.earlier(context) }
            earlier = now
            readable = now != null
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            readable = GameCopies.readable(context)
            folder = GameCopies.folder(context)
            limit = GameCopies.limit(context)
            copies = GameCopies.all(context).sortedBy { it.title.lowercase() }
        }
    }
    // Through the shared folder selection, as every folder choice is (its own picker, or the device-storage sheet).
    val browser = remember { AndroidStorageFolderBrowser(context) }
    val pick = rememberFolderSelection(theme, browser, writable = true) { result ->
        val kept = result.data?.let { tree -> GameCopies.edit { GameCopies.setFolder(context, tree) } } ?: false
        said = if (kept) null else R.string.copies_folder_refused
        refresh++
        kept
    }
    fun bytes(value: Long) = Formatter.formatShortFileSize(context, value)
    return StorageContent873(said) { StorageColumns873(theme, information = {
        Copy(stringResource(R.string.copies_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
        Copy(stringResource(if (keptCopiesOffered) R.string.copies_line else R.string.copies_off), theme,
            MetricRole.CAPTION, ColorRole.MUTED)
        val internalName = stringResource(R.string.cleanup_internal_place)
        val cardName = stringResource(R.string.cleanup_card_place)
        val shown = folder?.let { runCatching { DocumentsContract.getTreeDocumentId(it.toUri()) }.getOrNull() }
            ?.let { DuplicateCleanup.folderName(it, internalName, cardName) }
        // An unreadable record is said, and nothing is offered that would write over it (INV-881).
        if (!readable) {
            // Off, it claims nothing about the files: nothing checks them (Codex release re-audit 12).
            val unreadable =
                if (keptCopiesOffered) R.string.copies_record_unreadable else R.string.copies_record_unreadable_off
            Copy(stringResource(unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        } else if (keptCopiesOffered) {
            val where = shown?.let { stringResource(R.string.copies_folder, it) }
            Copy(where ?: stringResource(R.string.copies_folder_none), theme)
        }
    }) {
        if (!readable) return@StorageColumns873
        if (keptCopiesOffered) {
            Action(stringResource(R.string.copies_choose_folder), theme, compact = true) { pick() }
            Copy(stringResource(R.string.copies_limit, bytes(limit), bytes(copies.sumOf { it.size })), theme,
                MetricRole.CAPTION)
            // Each change is written off the main thread, one at a time (INV-884).
            Action(stringResource(R.string.copies_change_limit), theme, compact = true) {
                val next = LIMITS.firstOrNull { it > limit } ?: LIMITS.first()
                scope.launch { if (GameCopies.edit { GameCopies.setLimit(context, next) }) refresh++ }
            }
        }
        run?.let { current -> endLine(current.state)?.let { Copy(current.title + ": " + stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) } }
        if (!keptCopiesOffered) {
            // Read only: the names an earlier version recorded; nothing here deletes, writes or checks. Every line,
            // the warning and the folder included, takes focus on its own, so a controller reaches each one and the
            // column scrolls under it (INV-51).
            val now = earlier ?: return@StorageColumns873
            val kept = now.kept.sortedBy { it.title.lowercase() }
            if (!now.whole) ListedLine(theme, stringResource(R.string.copies_record_partial), ColorRole.ACCENT)
            now.folder?.let { recorded ->
                val tree = runCatching { DocumentsContract.getTreeDocumentId(recorded.toUri()) }.getOrNull()
                ListedLine(theme, stringResource(R.string.copies_folder, tree?.let { recordedPlace(it) } ?: recorded),
                    ColorRole.TEXT)
            }
            if (now.folder != null || kept.isNotEmpty() || now.unfinished.isNotEmpty() || !now.whole) {
                EARLIER_NOTE.forEach { ListedLine(theme, stringResource(it)) }
            }
            kept.forEach { copy ->
                Column(Modifier.fillMaxWidth()) {
                    val title = copy.title.ifEmpty { stringResource(R.string.copies_untitled) }
                    val entry = copy.size?.let { stringResource(R.string.copies_entry, title, bytes(it)) } ?: title
                    ListedLine(theme, entry, ColorRole.TEXT)
                    copy.docs.forEach { ListedLine(theme, stringResource(R.string.copies_left_at, recordedPlace(it))) }
                }
            }
            now.unfinished.forEach { doc ->
                ListedLine(theme, stringResource(R.string.copies_left_unfinished, recordedPlace(doc)))
            }
            // Empty is said only for a record read whole.
            if (now.whole && kept.isEmpty() && now.unfinished.isEmpty()) {
                ListedLine(theme, stringResource(R.string.copies_left_none))
            }
            return@StorageColumns873
        }
        copies.forEach { copy ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Copy(stringResource(if (copy.pinned) R.string.copies_entry_pinned else R.string.copies_entry,
                        copy.title, bytes(copy.size)), theme, MetricRole.CAPTION)
                }
                Action(stringResource(if (copy.pinned) R.string.copies_unpin else R.string.copies_pin), theme,
                    compact = true) {
                    scope.launch {
                        GameCopies.edit { GameCopies.pin(context, copy.gameId, !copy.pinned) }
                        refresh++
                    }
                }
                Action(stringResource(R.string.copies_remove), theme, compact = true) {
                    scope.launch {
                        val removed = GameCopies.edit { GameCopies.remove(context, copy.gameId) }
                        said = if (removed) R.string.copies_removed else R.string.copies_not_removed
                        refresh++
                    }
                }
            }
        }
    } }
}

/**
 * Where a recorded file or folder was, as the read-only list shows it (Codex release re-audit 12): "Copies/game/name
 * on Internal storage", a removable volume by its own name, "Copies/game/name on SD card or USB drive (volume
 * 1111-AAAA)", and anything else exactly as recorded, so two recorded places on different volumes or paths read
 * differently.
 */
@Composable
private fun recordedPlace(doc: String): String {
    val (volume, path) = GameCopies.recordedPlace(doc) ?: return doc
    val where = volume?.let { stringResource(R.string.copies_card_volume, it) }
        ?: stringResource(R.string.cleanup_internal_place)
    return if (path.isEmpty()) where else stringResource(R.string.copies_place, where, path)
}

/**
 * One read-only line of the list kept copies leave while they are off, taking focus on its own with the Theme's focus
 * outline, so a controller reaches every line, however many files a copy recorded, and the list scrolls under it
 * (INV-51). It does nothing.
 */
@Composable
private fun ListedLine(theme: Theme, line: String, color: ColorRole = ColorRole.MUTED) {
    var focused by remember { mutableStateOf(false) }
    val outline = theme.metric(MetricRole.OUTLINE).dp
    Box(Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.focusable()
        .semantics(mergeDescendants = true) { }
        .then(if (focused) Modifier.border(outline, theme.ink(ColorRole.FOCUS),
            RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)) else Modifier)
        .padding(outline)) {
        Copy(line, theme, MetricRole.CAPTION, color)
    }
}
