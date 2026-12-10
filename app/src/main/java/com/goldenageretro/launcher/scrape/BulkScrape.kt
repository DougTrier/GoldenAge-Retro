/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.InsetRow
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.SCRAPE_ORDER
import com.goldenageretro.launcher.ScrapeChooser
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfPlatform
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the section shows: still reading, the platforms with their totals, or a read that failed. */
private sealed interface BulkRead {
    data object Reading : BulkRead
    data class Ready(val total: Long, val platforms: List<ShelfPlatform>) : BulkRead
    data object Unavailable : BulkRead
}

/** One menu being opened: which platform (null for every platform), its name, and its games once read. */
private class BulkMenu(val platformId: String?, val name: String) {
    var games by mutableStateOf<List<LibraryGamePreview>?>(null)
}

/**
 * Scrape artwork in bulk, on the ScreenScraper page (baseline 611; Doug, October 14: "there needs to be a way to scrape
 * artwork in bulk or by platform"). Every platform, or one, opens the same menu as a platform's menu in the Library:
 * how many games lack art, the requests that will use, then the chooser and the same batch run. The games are the ones
 * the Library shows: not hidden and not from a removed or unticked folder (baseline 245). Nothing runs until Get.
 */
private data class BulkScrapeOffer(val label: String, val games: List<LibraryGamePreview>)

@Composable
internal fun ColumnScope.BulkScrapeSection(theme: Theme, screenScraperReady: Boolean) {
    val context = LocalContext.current
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var read by remember { mutableStateOf<BulkRead>(BulkRead.Reading) }
    var menu by remember { mutableStateOf<BulkMenu?>(null) }
    var offer by remember { mutableStateOf<BulkScrapeOffer?>(null) }
    var showProgress by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val run by BatchScrape.progress.collectAsState()
    LaunchedEffect(attempt) {
        read = BulkRead.Reading
        read = runCatching {
            withContext(Dispatchers.IO) { LibraryShelf.open(context).platforms() }
        }.fold({ (total, rows) -> BulkRead.Ready(total, rows.filter { it.platformId != null }) }, { BulkRead.Unavailable })
    }
    fun open(platformId: String?, name: String) {
        val opening = BulkMenu(platformId, name)
        menu = opening
        scope.launch {
            opening.games = runCatching {
                withContext(Dispatchers.IO) {
                    val out = LibraryBrowseCatalog.open(context).let { c -> try { c.outOfViewGames() } finally { c.close() } }
                    LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, platformId)
                        .filter { it.gameId.toString() !in out && it.hidden != true }
                }
            }.getOrNull()
        }
    }

    Column(Modifier.padding(top = 8.dp)) {
        Copy(stringResource(R.string.bulk_scrape_title), theme, weight = 600)
        Copy(stringResource(if (screenScraperReady) R.string.bulk_scrape_line else R.string.freeart_batch_line),
            theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    ScrapeJobsEntry(theme)
    run?.let { current ->
        BatchStrip(theme, current, onShow = { showProgress = true }, onStop = BatchScrape::stop, onClose = BatchScrape::dismiss)
    }
    when (val state = read) {
        BulkRead.Reading -> Copy(stringResource(R.string.bulk_scrape_reading), theme, color = ColorRole.MUTED)
        BulkRead.Unavailable -> {
            Copy(stringResource(R.string.bulk_scrape_unavailable), theme, color = ColorRole.ACCENT)
            Action(stringResource(R.string.bulk_scrape_retry), theme) { attempt++ }
        }
        is BulkRead.Ready -> if (state.total == 0L) Copy(stringResource(R.string.bulk_scrape_empty), theme, color = ColorRole.MUTED)
        else {
            val all = stringResource(R.string.browser_all_platforms)
            BulkRow(theme, all, pluralStringResource(R.plurals.browser_platform_games, state.total.toCount(),
                numbers.format(state.total))) { open(null, all) }
            state.platforms.forEach { row ->
                val platformId = row.platformId ?: return@forEach
                val name = SearchLibrary.systemName(platformId)
                BulkRow(theme, name, pluralStringResource(R.plurals.browser_platform_games, row.games.toCount(),
                    numbers.format(row.games))) { open(platformId, name) }
            }
        }
    }

    menu?.let { opened ->
        // No Hide platform here: hiding belongs to the Library, where the games it hides are in view.
        PlatformMenu(theme, opened.name, opened.games,
            onScrape = { opened.games?.let { offer = BulkScrapeOffer(opened.name, it) }; menu = null },
            onHide = null, onDismiss = { menu = null }, screenScraperReady = screenScraperReady)
    }
    offer?.takeIf { screenScraperReady }?.let { (label, games) ->
        ScrapeChooser(theme, label + " · " + pluralStringResource(R.plurals.batch_games, games.size, numbers.format(games.size)),
            SCRAPE_ORDER, emptyMap(), hasDetails = true, file = null,
            onGet = { choice ->
                offer = null
                busy = !BatchScrape.start(context, label, games, choice)
                if (!busy) showProgress = true
            }, onCancel = { offer = null })
    }
    if (busy) Copy(stringResource(R.string.batch_busy), theme, color = ColorRole.ACCENT)
    val current = run
    if (showProgress && current != null) {
        val names = batchChoiceNames(current)
        BatchProgressPanel(theme, current, names, onKeepBrowsing = { showProgress = false },
            onStop = BatchScrape::stop, onClose = { showProgress = false; BatchScrape.dismiss() })
    }
}

@Composable
private fun BulkRow(theme: Theme, name: String, games: String, onClick: () -> Unit) = InsetRow(theme, onClick = onClick) {
    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
        Copy(name, theme, weight = 600, maxLines = 2)
        Copy(games, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
    }
    Copy("⇩", theme, color = ColorRole.ACCENT, maxLines = 1)
}

private fun Long.toCount(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
