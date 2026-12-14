/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.themedSurface
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.launcher.storage.ListEdit
import com.goldenageretro.launcher.storage.StoredList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PC and Steam in the Library (IMP-30.03, IMP-30.04): game shortcuts from Moonlight, GameNative, Steam Link and the Xbox
 * app, kept in Goldenage and started exactly as their apps defined them. While Goldenage is the Home app the providers'
 * own shortcuts are offered to add, and apps can pin new ones; otherwise it says so, and nothing is guessed.
 */
@Composable
internal fun GameShortcutsPanel(theme: Theme, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var kept by remember { mutableStateOf<List<GameShortcut>>(emptyList()) }
    var offered by remember { mutableStateOf<List<GameShortcut>>(emptyList()) }
    var host by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var unreadable by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(refresh) {
        withContext(Dispatchers.IO) {
            host = GameShortcuts.isHost(context)
            // Approvals a stopped process left are settled before the list is shown (18-03).
            GameShortcuts.reconcileApprovals(context)
            val stored = GameShortcuts.stored(context)
            unreadable = stored is StoredList.Unreadable
            kept = stored.rows
            offered = GameShortcuts.offered(context).filter { candidate -> kept.none { it.sameAs(candidate) } }
        }
    }
    // Every edit is a read-modify-write of the file off the main thread; an unreadable list is never changed (INV-854).
    fun edit(failed: Int, change: () -> ListEdit) {
        scope.launch {
            status = shortcutEditFailure(withContext(Dispatchers.IO) { change() }, failed)
            refresh++
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        com.goldenageretro.launcher.typewriter.TypewriterDialogHost {
        Column(Modifier.widthIn(max = 640.dp).padding(16.dp)
            .themedSurface(theme)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy(stringResource(R.string.shortcuts_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
            Copy(stringResource(R.string.shortcuts_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
            if (!host) Copy(stringResource(R.string.shortcuts_not_home), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            if (unreadable) Copy(stringResource(R.string.shortcuts_unreadable), theme, MetricRole.CAPTION,
                ColorRole.ACCENT)
            else if (kept.isEmpty()) Copy(stringResource(R.string.shortcuts_none), theme, MetricRole.CAPTION,
                ColorRole.MUTED)
            kept.forEach { s ->
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(s.label, theme, compact = true, primary = true) {
                        status = when (GameShortcuts.start(context, s)) {
                            ShortcutStart.Sent -> { onClose(); null }
                            ShortcutStart.NotHome -> R.string.shortcuts_not_home
                            ShortcutStart.Gone -> R.string.shortcuts_gone
                            ShortcutStart.Refused -> R.string.shortcuts_refused
                        }
                    }
                    Action(stringResource(R.string.shortcuts_remove), theme, compact = true) {
                        edit(R.string.shortcuts_not_removed) { GameShortcuts.remove(context, s) }
                    }
                }
            }
            if (offered.isNotEmpty()) {
                Copy(stringResource(R.string.shortcuts_offered), theme, MetricRole.HEAD)
                offered.forEach { s ->
                    Action(stringResource(R.string.shortcuts_add, s.label), theme, Modifier.fillMaxWidth()) {
                        edit(R.string.shortcuts_not_saved) { GameShortcuts.add(context, s) }
                    }
                }
            }
            status?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            // IMP-30.04: a PC running Sunshine, paired once, its games read straight from it (baseline 646).
            GameStreamSection(theme)
            Action(stringResource(R.string.reel_close), theme, Modifier.fillMaxWidth(), action = onClose)
        }
        }
    }
}

/** Null means the shortcut edit was confirmed on disk. Both shortcut surfaces use the same failure copy. */
internal fun shortcutEditFailure(result: ListEdit, failed: Int): Int? = when (result) {
    ListEdit.SAVED -> null
    ListEdit.UNREADABLE -> R.string.shortcuts_unreadable
    ListEdit.REFUSED, ListEdit.NOT_SAVED -> failed
    ListEdit.UNCONFIRMED -> R.string.shortcuts_unconfirmed
}
