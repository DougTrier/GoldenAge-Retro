/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.themedSurface
import android.content.Context

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.CompanionDialog
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.DialogPress
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.OwnedAction
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

private class ImportEntry896(val title: String, val text: () -> String)
private class ImportNote896(val title: String, val text: String) {
    val press = DialogPress { this }
}

/** Counts stay visible before Try it; complete source messages remain available without crowding the preview. */
@Composable
internal fun ImportNotes896(theme: Theme, read: PackageRead.Ready) {
    val context = LocalContext.current
    val host = LocalView.current
    var note by remember(read) { mutableStateOf<ImportNote896?>(null) }
    val entries = importEntries896(context, read)
    AppearanceButtons872(theme) {
        entries.forEach { entry ->
            OwnedAction(entry.title, theme, read, compact = true) { owner ->
                if (owner === read && host.hasWindowFocus()) note = ImportNote896(entry.title, entry.text())
            }
        }
    }
    note?.let { shown ->
        ImportNoteDialog896(theme, shown) { if (note === shown) note = null }
    }
}

private fun importEntries896(context: Context, read: PackageRead.Ready): List<ImportEntry896> = buildList {
    if (read.credits.isNotBlank()) add(ImportEntry896(context.getString(R.string.look_import_credit_title)) {
        context.getString(R.string.look_import_credits, read.credits)
    })
    if (read.refused.isNotEmpty()) add(ImportEntry896(
        context.getString(R.string.look_import_refused_count, read.refused.size)) {
        context.getString(R.string.look_import_refused, read.refused.joinToString())
    })
    if (read.unknownFields.isNotEmpty()) add(ImportEntry896(
        context.getString(R.string.look_import_unknown_count, read.unknownFields.size)) {
        context.getString(R.string.look_import_unknown, read.unknownFields.joinToString())
    })
    if (read.missingPictures > 0) add(ImportEntry896(
        context.getString(R.string.look_import_missing_count, read.missingPictures)) {
        context.getString(R.string.look_import_missing, read.missingPictures)
    })
}

/** One immutable opening, bounded text reader and pinned initially focused close, using the shared dialog policy. */
@Composable
private fun ImportNoteDialog896(theme: Theme, note: ImportNote896, onClose: () -> Unit) {
    val density = LocalDensity.current
    val close = remember(note) { FocusRequester() }
    DisposableEffect(note) { onDispose { note.press.ended() } }
    CompanionDialog(onDismissRequest = { note.press.token(note)?.let { onClose() } }, dismissOnClickOutside = false) {
        CompositionLocalProvider(LocalDensity provides density) {
            LibraryDialogInput(note.press, onClose)
            val host = LocalView.current
            BoxWithConstraints(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * NOTE_WIDTH_ACTIONS).dp)
                .fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                    .themedSurface(theme)
                    .padding(theme.metric(MetricRole.GAP).dp),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    Copy(note.title, theme, MetricRole.HEAD, ColorRole.ACCENT)
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        Copy(note.text, theme, MetricRole.CAPTION, ColorRole.MUTED)
                    }
                    OwnedAction(stringResource(R.string.look_import_note_close), theme, note,
                        modifier = Modifier.focusRequester(close)) { owner ->
                        if (owner === note && host.hasWindowFocus()) onClose()
                    }
                }
            }
            LaunchedEffect(close) { focusIfPossible(close) }
        }
    }
}

private const val NOTE_WIDTH_ACTIONS = 14
