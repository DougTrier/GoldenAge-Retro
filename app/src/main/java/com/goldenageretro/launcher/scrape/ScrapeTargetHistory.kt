/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.CaptureHistoryScopePanel
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.LibrarySelectionContext
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val GROUP_LABEL_PREFIX = 8

/** Reach existing private target-list history even after all job records are explicitly forgotten. */
@Composable
internal fun ScrapeTargetHistoryEntry(context: Context, theme: Theme) {
    val shelf = remember(context) { LibraryShelf.open(context) }
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<LibrarySelectionContext?>(null) }
    val owner = remember(selected) { Any() }
    Action(stringResource(R.string.scrape_jobs_target_lists), theme) { open = true }
    if (open) {
        val chosen = selected
        if (chosen == null) TargetGroups(shelf, theme, onSelect = { selected = it }, onClose = { open = false })
        else CaptureHistoryScopePanel(theme, shelf, chosen, owner, allowed = { open }, onClose = { selected = null })
    }
}

@Composable
private fun TargetGroups(shelf: LibraryShelf, theme: Theme,
    onSelect: (LibrarySelectionContext) -> Unit, onClose: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var contexts by remember { mutableStateOf<List<LibrarySelectionContext>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        contexts = null
        contexts = readGroups(shelf)
        failed = contexts == null
    }
    Dialog(onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        MenuCard(theme, onClose, dismissLabel = R.string.scrape_jobs_target_lists_back) {
            Copy(stringResource(R.string.scrape_jobs_target_lists), theme, weight = 700, color = ColorRole.ACCENT)
            Copy(stringResource(R.string.scrape_jobs_target_lists_note), theme, MetricRole.CAPTION)
            when {
                failed -> Copy(stringResource(R.string.scrape_jobs_unavailable), theme, color = ColorRole.ACCENT)
                contexts == null -> Copy(stringResource(R.string.scrape_jobs_reading), theme)
                contexts?.isEmpty() == true -> Copy(stringResource(R.string.scrape_jobs_target_lists_empty), theme)
                else -> contexts?.forEach { stored ->
                    val provider = checkNotNull(ScrapeInputSeal.provider(stored))
                    val label = when (provider) {
                        ScrapeRunProvider.FREE_ART -> R.string.scrape_jobs_free
                        ScrapeRunProvider.SCREEN_SCRAPER -> R.string.scrape_jobs_screen
                    }
                    Action(stringResource(label, stored.id.toString().take(GROUP_LABEL_PREFIX)), theme) {
                        onSelect(stored)
                    }
                }
            }
            Action(stringResource(R.string.scrape_jobs_refresh), theme) { revision++ }
        }
    }
}

/** No writes, target reads or request creation; failures remain unavailable instead of an invented empty list. */
private suspend fun readGroups(shelf: LibraryShelf): List<LibrarySelectionContext>? = try {
    withContext(Dispatchers.IO) {
        shelf.bulkCapture().historyContexts().filter { ScrapeInputSeal.provider(it) != null }
    }
} catch (cancelled: CancellationException) { throw cancelled }
catch (_: Exception) { null }
