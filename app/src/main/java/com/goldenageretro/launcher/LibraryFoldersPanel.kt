/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.goldenageretro.persistence.LibraryFolder
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryFolderState
import com.goldenageretro.persistence.LibrarySubfolder
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.launch

/** What the folder panel needs from the store; the app passes [LibraryFolderSelection], tests a fake. */
internal interface FolderChoices {
    suspend fun folders(): List<LibraryFolder>
    suspend fun subfolders(folderId: String): List<LibrarySubfolder>?
    suspend fun setTicked(folderId: String, subfolderId: String, ticked: Boolean): Boolean
    suspend fun selectAll(folderId: String): Boolean
    suspend fun remove(folderId: String): Boolean
}

internal fun LibraryFolderSelection.choices(): FolderChoices = object : FolderChoices {
    override suspend fun folders() = this@choices.folders()
    override suspend fun subfolders(folderId: String) = this@choices.subfolders(folderId)
    override suspend fun setTicked(folderId: String, subfolderId: String, ticked: Boolean) = this@choices.setTicked(folderId, subfolderId, ticked)
    override suspend fun selectAll(folderId: String) = this@choices.selectAll(folderId)
    override suspend fun remove(folderId: String) = this@choices.remove(folderId)
}

/**
 * The selected game folders as rows (concept R001, IMPLEMENTATION-BASELINE-50; behaviour from baselines 34 and 43):
 * "Choose ▾" opens the system-folder checklist as a sheet, and "⋯" opens a menu holding Remove with its confirmation.
 * Every tick is saved as it is made; nothing here starts a scan or touches a file. Changes are refused while a scan
 * runs, so a scan hides these actions.
 */
@Composable
internal fun ColumnScope.LibraryFoldersPanel(theme: Theme, folders: FolderChoices, scanning: Boolean, reload: Any? = null, changed: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var listed by remember { mutableStateOf<List<LibraryFolder>>(emptyList()) }
    var choosing by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // [reload] changes when a folder is added elsewhere on the screen (found in the first real picker run).
    LaunchedEffect(revision, scanning, reload) { listed = folders.folders() }
    fun after(block: suspend () -> Unit) { scope.launch { block(); revision++; changed() } }

    for (folder in listed) {
        FolderRow(theme, folder, scanning,
            choose = { choosing = folder.id; removing = null },
            more = { removing = folder.id; choosing = null }) {
            if (removing == folder.id) RemoveMenu(theme, folder.name ?: stringResource(R.string.folder_name_unknown),
                onDismiss = { removing = null }) {
                removing = null; after { folders.remove(folder.id) }
            }
        }
    }
    val open = listed.firstOrNull { it.id == choosing }
    if (open != null && !scanning) ChecklistSheet(theme, folders, open, onDone = { choosing = null }) { revision++; changed() }
}

/** Labels own a whole line; complete controls flow below rather than taking the label's last pixels. */
@Composable
private fun FolderRow(theme: Theme, folder: LibraryFolder, scanning: Boolean,
    choose: () -> Unit, more: () -> Unit, menu: @Composable () -> Unit) {
    val context = LocalContext.current
    val name = folder.name ?: stringResource(R.string.folder_name_unknown)
    val location = folder.location?.let { folderDirectory(context, it) }
        ?: stringResource(R.string.folder_location_unknown)
    val isExternal = location.contains("sd", ignoreCase = true) ||
        location.contains("external", ignoreCase = true) ||
        folder.location?.contains("primary", ignoreCase = true) == false
    val badgeIcon = if (isExternal) "▤" else "⊞"
    val badgeLabel = stringResource(if (isExternal) R.string.folder_storage_sd else R.string.folder_storage_internal)
    val stateText = folderState(folder)
    val badgeShape = RoundedCornerShape(6.dp)
    val badgeBorder = theme.ink(ColorRole.FOCUS).copy(alpha = 0.55f)
    @Composable fun Controls() {
        if (!scanning) WrapRow(theme.tight(), theme.tight()) {
            if (folder.state == LibraryFolderState.Active) {
                Action(stringResource(R.string.choose_dropdown), theme, compact = true, action = choose)
            }
            Box {
                Action(stringResource(R.string.folder_more), theme, compact = true,
                    description = stringResource(R.string.folder_more_description, name), action = more)
                menu()
            }
        }
    }
    @Composable fun StorageBadge() {
        Row(
            Modifier.background(theme.ink(ColorRole.SURFACE), badgeShape)
                .border(1.dp, badgeBorder, badgeShape)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box(Modifier.clearAndSetSemantics {}) {
                Copy(badgeIcon, theme, MetricRole.CAPTION, ColorRole.FOCUS,
                    weight = 700, maxLines = 1, scale = 0.80f)
            }
            Copy(badgeLabel, theme, MetricRole.CAPTION, ColorRole.FOCUS,
                weight = 700, maxLines = 1, scale = 0.80f)
        }
    }
    InsetRow(theme) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = (theme.metric(MetricRole.GAP) * 0.18f).dp)) {
            val inlineControls = maxWidth >= 460.dp
            if (inlineControls) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StorageBadge()
                            Copy(name, theme, weight = 600, maxLines = 1)
                        }
                        Copy("$location · $stateText", theme, size = MetricRole.CAPTION,
                            color = ColorRole.MUTED, maxLines = 1)
                    }
                    Controls()
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StorageBadge()
                        Copy(name, theme, weight = 600)
                    }
                    Copy(location, theme, size = MetricRole.CAPTION, color = ColorRole.MUTED)
                    Copy(stateText, theme, size = MetricRole.CAPTION, color = ColorRole.MUTED)
                    Controls()
                }
            }
        }
    }
}

@Composable
private fun folderState(folder: LibraryFolder): String = when (val state = folder.state) {
    LibraryFolderState.Active -> if (folder.chosenFolders == 0) stringResource(R.string.folder_state_all)
        else pluralStringResource(R.plurals.folder_state_chosen, folder.chosenFolders, folder.chosenFolders)
    is LibraryFolderState.Included -> state.parentName?.let { stringResource(R.string.folder_state_included, it) }
        ?: stringResource(R.string.folder_state_included_unknown)
    LibraryFolderState.Unavailable -> stringResource(R.string.folder_state_unavailable)
}

/** The "⋯" menu: what removing means, then Remove folder or Keep. It takes the controller until it closes. */
@Composable
private fun RemoveMenu(theme: Theme, name: String, onDismiss: () -> Unit, remove: () -> Unit) {
    val first = remember { FocusRequester() }
    Popup(alignment = Alignment.TopEnd, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Column(
            Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * 6).dp)
                .background(theme.ink(ColorRole.INSET), RoundedCornerShape(theme.tight()))
                .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.tight()))
                .padding(theme.tight()),
            verticalArrangement = Arrangement.spacedBy(theme.tight()),
        ) {
            Copy(stringResource(R.string.remove_question, name), theme, weight = 600)
            Copy(stringResource(R.string.remove_folder_note), theme, size = MetricRole.CAPTION, color = ColorRole.MUTED)
            WrapRow(theme.tight(), theme.tight()) {
                Box(Modifier.focusRequester(first)) { Action(stringResource(R.string.remove_folder_confirm), theme, action = remove) }
                Action(stringResource(R.string.keep_folder), theme, action = onDismiss)
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

/**
 * The system-folder checklist as a sheet over the Library (concept R001): three columns of ticks, "N of M chosen",
 * Select all and Done. Ticks save as they change; the last ticked folder stays ticked (baseline 34).
 */
@Composable
private fun ChecklistSheet(theme: Theme, folders: FolderChoices, folder: LibraryFolder, onDone: () -> Unit, saved: () -> Unit) {
    var rows by remember { mutableStateOf<List<LibrarySubfolder>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val done = remember { FocusRequester() }
    LaunchedEffect(folder.id, revision) { rows = folders.subfolders(folder.id); loaded = true }
    fun after(block: suspend () -> Unit) { scope.launch { block(); revision++; saved() } }
    val name = folder.name ?: stringResource(R.string.folder_name_unknown)
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BindSettingsDeckDialog()
        Column(
            Modifier.fillMaxWidth().padding(horizontal = theme.metric(MetricRole.PADDING).dp)
                .themedSurface(theme)
                .padding(theme.metric(MetricRole.GAP).dp),
            verticalArrangement = Arrangement.spacedBy(theme.tight()),
        ) {
            val list = rows
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.tight() * 0.5f)) {
                Copy(stringResource(R.string.sheet_title, name), theme, color = ColorRole.ACCENT, weight = 600)
                WrapRow(theme.tight(), theme.tight()) {
                    if (list != null) {
                        Copy(pluralStringResource(R.plurals.sheet_chosen, list.size, list.count { it.ticked }, list.size), theme, size = MetricRole.CAPTION, color = ColorRole.MUTED)
                        Action(stringResource(R.string.select_all_folders), theme, compact = true) { note = null; after { folders.selectAll(folder.id) } }
                    }
                    Box(Modifier.focusRequester(done)) { Action(stringResource(R.string.done_choosing), theme, primary = true, compact = true, action = onDone) }
                }
            }
            if (list == null) { if (loaded) Copy(stringResource(R.string.subfolders_unavailable), theme, color = ColorRole.MUTED) }
            else BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                val columns = when {
                    maxWidth >= 600.dp -> 3
                    maxWidth >= 360.dp -> 2
                    else -> 1
                }
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(theme.tight() * 0.67f)) {
                    for (line in list.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(theme.tight() * 0.67f)) {
                        for (row in line) Box(Modifier.weight(1f)) {
                            Check(row.name, row.systemName, row.ticked, theme) { ticked ->
                                after {
                                    val kept = folders.setTicked(folder.id, row.id, ticked)
                                    note = if (!kept && !ticked) R.string.keep_one_folder else null
                                }
                            }
                        }
                        repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            note?.let { Copy(stringResource(it), theme, color = ColorRole.ACCENT) }
        }
    }
    LaunchedEffect(Unit) { runCatching { done.requestFocus() } }
}

/**
 * One system folder in the checklist (concept R001's chip): a tick box, the folder name and, when known, its system,
 * announced as one checkbox. The same focus outline as every action.
 */
@Composable
internal fun Check(label: String, system: String?, checked: Boolean, theme: Theme, toggle: (Boolean) -> Unit) {
    CheckLabel877(label, system, checked, theme, labelLines = 1, toggle = toggle)
}

/** Shared label renderer; the original Check API retains one line, and Advanced explicitly requests full wrapping. */
@Composable
internal fun CheckLabel877(label: String, system: String?, checked: Boolean, theme: Theme, labelLines: Int,
    toggle: (Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.tight())
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
            .background(theme.ink(ColorRole.INSET), shape)
            .border(theme.metric(MetricRole.OUTLINE).dp, if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.INSET), shape)
            .onFocusChanged { focused = it.isFocused }
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = toggle)
            .padding(horizontal = (theme.metric(MetricRole.GAP) * 0.875f).dp),
        horizontalArrangement = Arrangement.spacedBy(theme.tight() * 0.67f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val box = (theme.metric(MetricRole.BODY) * 1.22f).dp
        val corner = RoundedCornerShape((theme.metric(MetricRole.CORNER) * 0.375f).dp)
        Box(Modifier.size(box).clearAndSetSemantics {}
            .then(if (checked) Modifier.background(theme.ink(ColorRole.ACCENT), corner) else Modifier)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(if (checked) ColorRole.ACCENT else ColorRole.MUTED), corner),
            contentAlignment = Alignment.Center) {
            if (checked) Copy("✓", theme, size = MetricRole.CAPTION, color = ColorRole.BACKGROUND, weight = 700)
        }
        // The folder name, and under it the system it holds when that says something the name does not.
        Column(Modifier.weight(1f).padding(vertical = (theme.metric(MetricRole.GAP) * 0.25f).dp)) {
            Copy(label, theme, color = if (focused) ColorRole.FOCUS else ColorRole.TEXT,
                maxLines = labelLines)
            system?.takeUnless { it.equals(label, ignoreCase = true) }?.let {
                Copy(it, theme, size = MetricRole.CAPTION, color = ColorRole.MUTED, maxLines = 1)
            }
        }
    }
}
