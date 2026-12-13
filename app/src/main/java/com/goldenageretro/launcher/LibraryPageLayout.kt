/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** The same live folder task moves between panes; adapting must not dismiss an open checklist (INV-20/80). */
@Composable
internal fun LibraryPageLayout(theme: Theme, firstRun: Boolean, addFolder: (() -> Unit)?,
    actions: (@Composable RowScope.() -> Unit)?, folders: @Composable ColumnScope.() -> Unit,
    library: @Composable ColumnScope.() -> Unit, addShare: (() -> Unit)? = null) {
    val currentFolders by rememberUpdatedState(folders)
    val currentLibrary by rememberUpdatedState(library)
    // Only the task moves. Moving a Pane around another movable payload causes runtime-state resolution failures.
    val folderContent = remember { movableContentOf<ColumnScope> { currentFolders(it) } }
    val libraryContent = remember { movableContentOf<ColumnScope> { currentLibrary(it) } }
    val folderActions: (@Composable () -> Unit)? = addFolder?.let { add -> ({
        WrapRow(theme.tight(), theme.tight(), Modifier.fillMaxWidth()) {
            Action(stringResource(R.string.add_folder), theme, primary = firstRun, compact = !firstRun, action = add)
            addShare?.let { share -> Action(stringResource(R.string.smb_open), theme, compact = true, action = share) }
        }
    }) }
    val folderPane: @Composable (Modifier, Boolean) -> Unit = { modifier, compact ->
        // On first use the picker precedes the instructions. Keep the established footer for existing folders.
        val title = if (firstRun) R.string.first_run_head else R.string.folders_title
        Pane(theme, stringResource(title), modifier, scrollTitle = compact, fill = !compact,
            actions = if (firstRun || folderActions == null) null else ({ folderActions() })) {
            if (firstRun) folderActions?.invoke()
            folderContent(this)
        }
    }
    val libraryPane: @Composable (Modifier, Boolean) -> Unit = { modifier, compact ->
        Pane(theme, stringResource(R.string.library_pane), modifier,
            scrollTitle = compact, fill = !compact, actions = actions?.let { buttons -> ({
                LibraryActionRow(theme) { buttons() }
            }) }, content = { libraryContent(this) })
    }
    val gap = theme.metric(MetricRole.GAP).dp
    // Both panes need a heading, body and full action targets; large text also consumes real vertical room.
    val paneFloor = (theme.metric(MetricRole.ACTION) * PANE_ACTION_ROWS +
        theme.metric(MetricRole.BODY) * LocalDensity.current.fontScale * PANE_BODY_LINES).dp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth < NARROW || maxHeight < paneFloor) {
            val pane = Modifier.fillMaxWidth().heightIn(max = maxHeight)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(gap)) {
                folderPane(pane, true)
                libraryPane(pane, true)
            }
        } else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            folderPane(Modifier.weight(if (firstRun) FIRST_RUN_FOLDER_WEIGHT else 1f).fillMaxSize(), false)
            libraryPane(Modifier.weight(1f).fillMaxSize(), false)
        }
    }
}

/** Keep full-size targets, with a narrower horizontal gap so a third action fits on handhelds. */
@Composable
internal fun LibraryActionRow(theme: Theme, content: @Composable () -> Unit) {
    val horizontal = (theme.metric(MetricRole.GAP) * 0.25f).dp.coerceAtLeast(4.dp)
    WrapRow(horizontal, theme.tight(), Modifier.fillMaxWidth(), content)
}

private const val PANE_ACTION_ROWS = 4
private const val PANE_BODY_LINES = 3

private const val FIRST_RUN_FOLDER_WEIGHT = 1.2f
