/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.art.message
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.fadeWhenMoreBelow
import com.goldenageretro.launcher.goldDialogFrame
import com.goldenageretro.launcher.rememberPolishedButtons
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.InsetRow
import com.goldenageretro.launcher.NARROW
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ScanSession
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.launch.CustomRoutesRow
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.launcher.storage.ArtLimit
import com.goldenageretro.launcher.storage.StorageCare
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A platform's menu, from a long press or Select on its sidebar row (approved design 2026-09-28): Scrape all titles, with
 * how many have no art and about how many requests that takes, and Hide platform (its games leave the list; no file is
 * touched). The games without art are counted while the menu is open.
 *
 * Every line wraps rather than being cut short, and the menu is laid out by [MenuCard] (baseline 166).
 */
@Composable
internal fun PlatformMenu(theme: Theme, name: String, games: List<LibraryGamePreview>?, onScrape: () -> Unit, onHide: (() -> Unit)?,
    onDismiss: () -> Unit, view: com.goldenageretro.theme.LibraryView? = null, ownsView: Boolean = false,
    allPlatforms: Boolean = false, onView: ((com.goldenageretro.theme.LibraryView?) -> Unit)? = null,
    hasOverlay: Boolean = false, onOverlay: ((android.net.Uri?) -> Unit)? = null,
    hasIntro: Boolean = false, onIntro: ((android.net.Uri?) -> Unit)? = null, customSystem: String? = null,
    arrange: PlatformArrange? = null, screenScraperReady: Boolean = rememberScreenScraperArtworkReady(),
    onRescan: (() -> Unit)? = null) {
    val context = LocalContext.current
    val numbers = remember { NumberFormat.getIntegerInstance() }
    var withoutArt by remember { mutableStateOf<Int?>(null) }
    var withoutBoxArt by remember { mutableStateOf<Int?>(null) }
    var removedRevision by remember { mutableStateOf(0) }
    val freeRun by FreeArtBatch.progress.collectAsState()
    val screenRun by BatchScrape.progress.collectAsState()
    val freeFinished = freeRun?.takeIf { !it.running }?.jobId
    val screenFinished = screenRun?.takeIf { it.state != BatchState.RUNNING }?.jobId
    LaunchedEffect(games, freeFinished, screenFinished, removedRevision) {
        val list = games ?: return@LaunchedEffect
        val art = GameArt.shared(context)
        var withoutPicture = 0
        var withoutCover = 0
        withContext(Dispatchers.IO) {
            for (game in list) {
                val media = art.scrapeMedia(game.gameId.toString())
                if (media?.image == null) withoutPicture++
                if (media?.hasBoxArt != true) withoutCover++
            }
        }
        withoutArt = withoutPicture
        withoutBoxArt = withoutCover
    }
    // The account's own daily limit, read once (an account check does not use a request; measured 2026-09-28).
    var dailyLimit by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(screenScraperReady) {
        dailyLimit = if (screenScraperReady)
            (ScraperLogin(context.applicationContext).account() as? ScraperResult.Ok)?.value?.maxRequestsPerDay
        else null
    }
    // One lookup and one download per chosen kind ScreenScraper offers (the kept choice can name kinds it never offers).
    val perGame = remember { 1 + ScrapeChoice(context.applicationContext).read().kinds.count { it in com.goldenageretro.launcher.SCRAPE_ORDER } }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val scanRunning by ScanSession.running.collectAsState()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        com.goldenageretro.launcher.RegisterLocalCompanionInput()
        com.goldenageretro.launcher.LibraryDialogInput()
        MenuCard(theme, onDismiss) {
            MenuHeader(theme, name, games, withoutArt, numbers)
            // 1. Rescan this platform (Project Warp Speed): first and fastest everyday action when games change.
            if (onRescan != null) {
                Box(Modifier.focusRequester(first)) {
                    RescanPlatformRow(theme, allPlatforms, scanRunning) {
                        if (!scanRunning) onRescan()
                    }
                }
            }
            // Keep the focused rescan row above the scroll fade on shorter handhelds.
            if (view != null && onView != null) ViewRow(theme, view, ownsView, allPlatforms, onView)
            // 2. Artwork: most common task right after adding or rescanning games.
            if (screenScraperReady) {
                Box(if (onRescan == null) Modifier.focusRequester(first) else Modifier) {
                    ScrapeAllRow(theme, withoutArt, dailyLimit, perGame, numbers) {
                        if (games != null && withoutArt != 0) onScrape()
                    }
                }
                RoomLine(theme, withoutArt)
            }
            // Free box art is the first artwork action when no ScreenScraper account is available.
            Box(if (onRescan == null && !screenScraperReady) Modifier.focusRequester(first) else Modifier) {
                FreeArtRow(theme, withoutBoxArt, name, games) {
                    games?.let { com.goldenageretro.launcher.art.FreeArtBatch.start(context, it, name) }
                }
            }
            if (!screenScraperReady) RoomLine(theme, withoutBoxArt)
            // 3. Sidebar order / visibility (everyday arrangement, INV-826).
            if (arrange != null) ArrangeRows(theme, arrange)
            // 5. Hide platform (keeps files untouched; games move to Hidden).
            if (onHide != null) HideRow(theme, if (games == null) null else onHide)
            // 6. Custom apps & RetroArch cores for this platform (IMP-32.10).
            if (customSystem != null) CustomRoutesRow(theme, customSystem)
            // 7. Cover overlay & intro video customization (IMP-32.09 / IMP-32.08).
            if (onOverlay != null) OverlayRow(theme, hasOverlay, onOverlay)
            if (onIntro != null) IntroRow(theme, hasIntro, onIntro)
            // 8. Destructive art cleanup safely at the end (IMP-32.01, INV-644).
            RemoveArtRow(theme, name, games) { removedRevision++ }
            Copy(stringResource(R.string.batch_menu_keys), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}

/** Rescan only this platform's partition (or all platforms from the All Platforms row). */
@Composable
private fun RescanPlatformRow(theme: Theme, allPlatforms: Boolean, running: Boolean, onClick: () -> Unit) {
    InsetRow(theme, onClick = onClick) {
        Copy("↻", theme, color = if (running) ColorRole.MUTED else ColorRole.ACCENT, maxLines = 1)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Copy(
                stringResource(if (allPlatforms) R.string.batch_rescan_all else R.string.batch_rescan_platform),
                theme,
                color = if (running) ColorRole.MUTED else ColorRole.TEXT,
                weight = 600,
            )
            Copy(
                stringResource(
                    when {
                        running -> R.string.batch_rescan_running
                        allPlatforms -> R.string.batch_rescan_all_line
                        else -> R.string.batch_rescan_platform_line
                    }
                ),
                theme,
                MetricRole.CAPTION,
                ColorRole.MUTED,
            )
        }
    }
}

/** Choose or take away this platform's intro video (IMP-32.08, INV-705). */
@Composable
private fun IntroRow(theme: Theme, hasIntro: Boolean, onIntro: (android.net.Uri?) -> Unit) {
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) onIntro(uri) }
    Copy(stringResource(R.string.intro1085_row), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
    Copy(stringResource(R.string.intro1085_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Action(stringResource(R.string.intro1085_choose), theme, compact = true) { pick.launch(arrayOf("video/*")) }
        if (hasIntro) Action(stringResource(R.string.intro1085_remove), theme, compact = true) { onIntro(null) }
    }
}

/** Choose or take away the picture drawn over this platform's covers (IMP-32.09, INV-694, INV-695). */
@Composable
private fun OverlayRow(theme: Theme, hasOverlay: Boolean, onOverlay: (android.net.Uri?) -> Unit) {
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) onOverlay(uri) }
    Copy(stringResource(R.string.overlays1077_row), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
    Copy(stringResource(R.string.overlays1077_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Action(stringResource(R.string.overlays1077_choose), theme, compact = true) { pick.launch(arrayOf("image/*")) }
        if (hasOverlay) Action(stringResource(R.string.overlays1077_remove), theme, compact = true) { onOverlay(null) }
    }
}

/**
 * List, Grid or Carousel for this platform, the one in force marked (IMP-32.05, INV-690); on All platforms it sets the
 * view every platform without its own takes. A platform with its own view can go back to that one.
 */
@Composable
private fun ViewRow(theme: Theme, view: com.goldenageretro.theme.LibraryView, ownsView: Boolean, allPlatforms: Boolean,
    onView: (com.goldenageretro.theme.LibraryView?) -> Unit) {
    Copy(stringResource(if (allPlatforms) R.string.views1075_row_all else R.string.views1075_row), theme, MetricRole.CAPTION,
        ColorRole.ACCENT, weight = 700)
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in com.goldenageretro.theme.LibraryView.entries) {
            val label = stringResource(when (option) {
                com.goldenageretro.theme.LibraryView.LIST -> R.string.views1075_list
                com.goldenageretro.theme.LibraryView.GRID -> R.string.views1075_grid
                com.goldenageretro.theme.LibraryView.CAROUSEL -> R.string.views1075_carousel
            })
            Action(if (option == view) "✓ $label" else label, theme, compact = true, primary = option == view) { onView(option) }
        }
        if (ownsView && !allPlatforms) Action(stringResource(R.string.views1075_same_as_all), theme, compact = true) { onView(null) }
    }
}

/**
 * The menu's card, sized by the space its dialog actually has (baseline 166): below [NARROW] it fills that space
 * less the theme's padding on each side, wider it keeps 45% of it, and it is never taller than the space less that
 * padding. [choices] scroll; Cancel stays below them, always on screen.
 */
@Composable
internal fun MenuCard(theme: Theme, onDismiss: () -> Unit, dismissLabel: Int = R.string.scrape_cancel,
    choices: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints {
        val margin = theme.metric(MetricRole.PADDING).dp
        val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
        val spacing = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)
        val width = if (maxWidth < NARROW) (maxWidth - margin * 2).coerceAtLeast(0.dp) else maxWidth * MENU_WIDTH
        val polished = rememberPolishedButtons()
        val customDialogBorder = theme.elementValue(com.goldenageretro.theme.ThemeElement.DIALOG,
            com.goldenageretro.theme.ElementProperty.BORDER) != null
        val dialogFrame = if (polished && !customDialogBorder) {
            Modifier.goldDialogFrame(shape, theme.ink(ColorRole.SURFACE))
        } else {
            val edge = theme.element(com.goldenageretro.theme.ThemeElement.DIALOG).border?.let {
                androidx.compose.ui.graphics.Color(it)
            } ?: theme.ink(ColorRole.MUTED).copy(alpha = 0.25f)
            Modifier.background(theme.ink(ColorRole.SURFACE), shape)
                .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
        }
        Column(Modifier.width(width).heightIn(max = (maxHeight - margin * 2).coerceAtLeast(0.dp))
            .then(dialogFrame)
            .padding(margin), verticalArrangement = spacing) {
            // A menu longer than the screen fades at its foot, so it is plain that more is below (INV-817).
            val scroll = rememberScrollState()
            Column(Modifier.weight(1f, fill = false).fadeWhenMoreBelow(scroll).verticalScroll(scroll),
                verticalArrangement = spacing, content = choices)
            Action(stringResource(dismissLabel), theme, compact = true, action = onDismiss)
        }
    }
}

/** The platform's name, then its game count and how many have no art, or that they are still being counted. */
@Composable
private fun MenuHeader(theme: Theme, name: String, games: List<LibraryGamePreview>?, withoutArt: Int?,
    numbers: NumberFormat) {
    Copy(name, theme, color = ColorRole.ACCENT, weight = 700)
    val count = games?.size?.let { pluralStringResource(R.plurals.batch_games, it, numbers.format(it)) } ?: ""
    Copy(withoutArt?.let { stringResource(R.string.batch_menu_counts, count, numbers.format(it)) }
        ?: stringResource(R.string.batch_menu_counting, count), theme, MetricRole.CAPTION, ColorRole.MUTED)
}

/**
 * Scrape all titles, with how many lack art and about how many requests that takes; [onClick] decides whether it runs.
 */
@Composable
private fun ScrapeAllRow(theme: Theme, withoutArt: Int?, dailyLimit: Int?, perGame: Int, numbers: NumberFormat,
    onClick: () -> Unit) {
    InsetRow(theme, onClick = onClick) {
        Copy("⇩", theme, color = ColorRole.ACCENT, maxLines = 1)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Copy(stringResource(R.string.batch_scrape_all), theme, weight = 600)
            val none = withoutArt
            val line = when {
                none == 0 -> stringResource(R.string.batch_scrape_all_none)
                none == null -> null
                dailyLimit != null -> stringResource(R.string.batch_scrape_all_line, numbers.format(none), numbers.format(none * perGame),
                    numbers.format(dailyLimit))
                else -> stringResource(R.string.batch_scrape_all_line_open, numbers.format(none), numbers.format(none * perGame))
            }
            line?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED) }
        }
    }
}

/**
 * The space a run would take, from what a scraped game takes on this device, beside the free space (baseline 611; Doug,
 * October 14: "I may not have room to store it all"). Before any game has art only the free space is shown.
 */
private data class ScrapeRoomEstimate(val average: Long?, val free: Long?)

private data class ArtLimitUsage(val cap: Long, val used: Long)

@Composable
private fun RoomLine(theme: Theme, withoutArt: Int?) {
    val context = LocalContext.current
    var room by remember { mutableStateOf<ScrapeRoomEstimate?>(null) }
    // The person's art limit and the art kept now, shown only when a limit is set (INV-643).
    var limit by remember { mutableStateOf<ArtLimitUsage?>(null) }
    LaunchedEffect(withoutArt) {
        limit = withContext(Dispatchers.IO) {
            ArtLimit(context).read()?.let { cap ->
                ArtLimitUsage(cap, StorageCare.bytes(java.io.File(context.filesDir, "scraped")))
            }
        }
        room = withContext(Dispatchers.IO) {
            ScrapeRoomEstimate(StorageCare.scrapedAverage(context), StorageCare.free(context))
        }
    }
    val (average, free) = room ?: return
    limit?.let { (cap, used) ->
        fun size(n: Long) = android.text.format.Formatter.formatShortFileSize(context, n)
        Copy(stringResource(R.string.art_limit_room, size(cap), size(used)), theme, MetricRole.CAPTION,
            if (used >= cap) ColorRole.ACCENT else ColorRole.MUTED)
    }
    if (withoutArt == null || withoutArt == 0 || free == null) return
    fun bytes(n: Long) = android.text.format.Formatter.formatShortFileSize(context, n)
    val line = if (average == null) stringResource(R.string.bulk_scrape_room_unknown, bytes(free))
        else stringResource(R.string.bulk_scrape_room, bytes(average * withoutArt), bytes(average), bytes(free))
    Copy(line, theme, MetricRole.CAPTION, if (average != null && average * withoutArt > free) ColorRole.ACCENT else ColorRole.MUTED)
}

/** Free box art for games here without a cover, with the run's progress while it lasts (IMP-09.01). */
@Composable
private fun FreeArtRow(theme: Theme, withoutBoxArt: Int?, name: String, games: List<LibraryGamePreview>?, onClick: () -> Unit) {
    val run by FreeArtBatch.progress.collectAsState()
    val source = stringResource(remember(games) {
        when {
            games.isNullOrEmpty() -> R.string.freeart_sources
            games.none { it.platformId?.let(com.goldenageretro.persistence.SearchLibrary::canonicalSystem) == "windows" } ->
                R.string.freeart_source_libretro
            games.all { it.platformId?.let(com.goldenageretro.persistence.SearchLibrary::canonicalSystem) == "windows" } ->
                R.string.freeart_source_steam
            else -> R.string.freeart_sources
        }
    })
    val view = com.goldenageretro.launcher.art.FreeArtBatch.view(run, name)
    val numbers = remember { NumberFormat.getIntegerInstance() }
    InsetRow(theme, onClick = { if (run?.running != true && withoutBoxArt != 0) onClick() }) {
        Copy("⇩", theme, color = ColorRole.ACCENT, maxLines = 1)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Copy(stringResource(R.string.freeart_batch), theme, weight = 600)
            val shown = run.takeIf { view == com.goldenageretro.launcher.art.FreeArtBatch.View.OWN }
            val line = when {
                view == com.goldenageretro.launcher.art.FreeArtBatch.View.ELSEWHERE ->
                    stringResource(R.string.freeart_batch_elsewhere)
                shown != null -> freeArtProgressLine(shown, numbers, source)
                withoutBoxArt == 0 -> stringResource(R.string.freeart_batch_all_covered)
                withoutBoxArt != null -> stringResource(R.string.freeart_batch_missing, numbers.format(withoutBoxArt),
                    stringResource(R.string.freeart_batch_line))
                else -> stringResource(R.string.freeart_batch_line)
            }
            Copy(line, theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}

/**
 * Remove downloaded art for this platform's games (IMP-32.01, baseline 1055, INV-644): the first press asks, the second
 * removes. Pictures, videos and manuals Goldenage downloaded go; details and the person's own pictures stay. Not while
 * an art run is under way, since it could be writing to the same folders.
 */
@Composable
internal fun freeArtProgressLine(progress: FreeArtBatch.Progress,
    numbers: NumberFormat, source: String = stringResource(R.string.freeart_sources)): String = when {
    progress.running -> stringResource(R.string.freeart_batch_running, source,
        numbers.format(progress.checked - progress.skipped), numbers.format(progress.skipped), numbers.format(progress.added))
    else -> {
        val counts = stringResource(R.string.freeart_batch_results, source, numbers.format(progress.added),
            numbers.format(progress.notFound), numbers.format(progress.failed), numbers.format(progress.skipped))
        val status = when {
            progress.interrupted -> R.string.scrape_job_unconfirmed
            progress.stoppedBy != null -> progress.stoppedBy.message()
            progress.unreachable -> R.string.freeart_unavailable
            progress.artLimit -> R.string.art_limit_reached
            progress.checked < progress.total -> R.string.batch_end_stopped
            else -> null
        }
        if (status == null) counts else stringResource(R.string.freeart_batch_stopped, stringResource(status),
            counts, numbers.format((progress.total - progress.checked).coerceAtLeast(0)))
    }
}

@Composable
private fun RemoveArtRow(theme: Theme, name: String, games: List<LibraryGamePreview>?, onRemoved: () -> Unit) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val free by com.goldenageretro.launcher.art.FreeArtBatch.progress.collectAsState()
    val batch by BatchScrape.progress.collectAsState()
    val busy = free?.running == true || batch?.state == BatchState.RUNNING
    var asked by remember { mutableStateOf(false) }
    var line by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val removedText = stringResource(R.string.art_remove_done)
    val partlyText = stringResource(R.string.art_remove_partly)
    val nothingText = stringResource(R.string.art_remove_nothing)
    InsetRow(theme, onClick = onClick@{
        val list = games ?: return@onClick
        if (busy || working) return@onClick
        if (!asked) { asked = true; line = null; return@onClick }
        asked = false; working = true
        scope.launch {
            val removed = withContext(Dispatchers.IO) {
                com.goldenageretro.launcher.storage.StorageCare.removeDownloadedArt(context, list.map { it.gameId.toString() })
            }
            val art = GameArt.shared(context)
            list.forEach { art.changed(it.gameId.toString()) }
            if (removed.files > 0) onRemoved()
            line = when (removed.said) {
                com.goldenageretro.launcher.storage.ArtRemoved.Said.PARTLY -> partlyText
                com.goldenageretro.launcher.storage.ArtRemoved.Said.NOTHING -> nothingText
                com.goldenageretro.launcher.storage.ArtRemoved.Said.REMOVED -> String.format(removedText,
                    android.text.format.Formatter.formatShortFileSize(context, removed.bytes))
            }
            working = false
        }
    }) {
        Copy("✕", theme, color = ColorRole.ACCENT, maxLines = 1)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Copy(stringResource(R.string.art_remove_title), theme, weight = 600)
            val shown = when {
                busy -> stringResource(R.string.art_remove_busy)
                asked -> stringResource(R.string.art_remove_confirm, name)
                else -> line ?: stringResource(R.string.art_remove_line)
            }
            Copy(shown, theme, MetricRole.CAPTION, if (asked) ColorRole.ACCENT else ColorRole.MUTED)
        }
    }
}

/**
 * A sidebar entry's place in the Library's list (INV-826): [hidden] when it is off the list, [first] and [last] when it is
 * already there; [onChange] is given a move, or null to take it off the list or put it back.
 */
internal class PlatformArrange(
    val hidden: Boolean,
    val first: Boolean,
    val last: Boolean,
    val canHide: Boolean = true,
    val onChange: (com.goldenageretro.launcher.PlatformArrangement.Move?) -> Unit,
)

/** Focused arrange dialog for non-platform sidebar buttons (move up/down/top, hide/show in list). */
@Composable
internal fun SidebarArrangeDialog(
    theme: Theme,
    name: String,
    arrange: PlatformArrange,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        com.goldenageretro.launcher.RegisterLocalCompanionInput()
        com.goldenageretro.launcher.LibraryDialogInput()
        MenuCard(theme, onDismiss) {
            Copy(name, theme, MetricRole.TITLE, weight = 700)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ArrangeRows(theme, arrange, firstFocus = first)
            }
            Copy(stringResource(R.string.batch_menu_keys), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}

/** Move up, Move down, Move to the top, and Hide from the list or Show in the list; a move that changes nothing is not offered. */
@Composable
private fun ArrangeRows(theme: Theme, arrange: PlatformArrange, firstFocus: FocusRequester? = null) {
    var assignedFirst = false
    @Composable fun row(mark: String, title: Int, line: Int?, action: () -> Unit) {
        val mod = if (firstFocus != null && !assignedFirst) {
            assignedFirst = true
            Modifier.focusRequester(firstFocus)
        } else Modifier
        Box(mod) {
            InsetRow(theme, onClick = action) {
                Copy(mark, theme, color = ColorRole.ACCENT, maxLines = 1)
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Copy(stringResource(title), theme, weight = 600)
                    line?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED) }
                }
            }
        }
    }
    if (!arrange.hidden) {
        if (!arrange.first) row("⤒", R.string.arrange_top, null) { arrange.onChange(com.goldenageretro.launcher.PlatformArrangement.Move.Top) }
        if (!arrange.first) row("↑", R.string.arrange_up, null) { arrange.onChange(com.goldenageretro.launcher.PlatformArrangement.Move.Up) }
        if (!arrange.last) row("↓", R.string.arrange_down, null) { arrange.onChange(com.goldenageretro.launcher.PlatformArrangement.Move.Down) }
        if (arrange.canHide) row("–", R.string.arrange_hide, R.string.arrange_hide_line) { arrange.onChange(null) }
    } else row("+", R.string.arrange_show, R.string.arrange_show_line) { arrange.onChange(null) }
}

/** Hide platform; a null [onClick] (the list still loading) leaves it without an action. */
@Composable
private fun HideRow(theme: Theme, onClick: (() -> Unit)?) {
    InsetRow(theme, onClick = onClick) {
        Copy("◌", theme, color = ColorRole.ACCENT, maxLines = 1)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Copy(stringResource(R.string.batch_hide_platform), theme, weight = 600)
            Copy(stringResource(R.string.batch_hide_platform_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}

/** The run's progress over the list (approved design): the bar, the game under way, four counts, Keep browsing and Stop. */
@Composable
internal fun BatchProgressPanel(theme: Theme, run: BatchProgress, choices: String, onKeepBrowsing: () -> Unit, onStop: () -> Unit,
    onClose: () -> Unit) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val running = run.state == BatchState.RUNNING
    Dialog(onDismissRequest = onKeepBrowsing, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        com.goldenageretro.launcher.RegisterLocalCompanionInput()
        com.goldenageretro.launcher.LibraryDialogInput()
        val progressShape = RoundedCornerShape(16.dp)
        val polished = rememberPolishedButtons() &&
            theme.elementValue(com.goldenageretro.theme.ThemeElement.DIALOG,
                com.goldenageretro.theme.ElementProperty.BORDER) == null
        val progressFrame = if (polished) {
            Modifier.goldDialogFrame(progressShape, theme.ink(ColorRole.SURFACE))
        } else {
            val edge = theme.element(com.goldenageretro.theme.ThemeElement.DIALOG).border?.let {
                androidx.compose.ui.graphics.Color(it)
            } ?: theme.ink(ColorRole.MUTED).copy(alpha = 0.25f)
            Modifier.background(theme.ink(ColorRole.SURFACE), progressShape)
                .border(1.dp, edge, progressShape)
        }
        Column(Modifier.fillMaxWidth(PANEL_WIDTH).then(progressFrame)
            .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy(stringResource(if (running) R.string.batch_title else R.string.batch_title_done, run.label), theme, color = ColorRole.ACCENT,
                weight = 700, maxLines = 1)
            Copy(stringResource(R.string.batch_choices, choices), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
            ProgressBar(theme, run, Modifier.fillMaxWidth().height(10.dp))
            Copy(if (running && run.now != null) stringResource(R.string.batch_now, numbers.format(run.done), numbers.format(run.total), run.now)
                else endLine(run), theme, maxLines = 2)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Stat(theme, run.saved, stringResource(R.string.batch_saved), Modifier.weight(1f))
                Stat(theme, run.notFound, stringResource(R.string.batch_not_found), Modifier.weight(1f))
                Stat(theme, run.skipped, stringResource(R.string.batch_skipped), Modifier.weight(1f))
                if (run.failed > 0) Stat(theme, run.failed, stringResource(R.string.batch_failed), Modifier.weight(1f))
                Stat(theme, run.requestsToday, run.maxPerDay?.let { stringResource(R.string.batch_requests, numbers.format(it)) }
                    ?: stringResource(R.string.batch_requests_run), Modifier.weight(1f))
            }
            if (run.needsSystem > 0) Copy(stringResource(R.string.batch_needs_system, numbers.format(run.needsSystem)), theme,
                MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
            if (run.genresAdded > 0 || run.genresNone > 0) Copy(stringResource(R.string.batch_genres,
                numbers.format(run.genresAdded), numbers.format(run.genresNone)), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (running) {
                    Action(stringResource(R.string.batch_keep_browsing), theme, primary = true, compact = true, action = onKeepBrowsing)
                    Action(stringResource(R.string.batch_stop), theme, compact = true, action = onStop)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        Copy(stringResource(R.string.batch_note), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
                    }
                } else Action(stringResource(R.string.batch_close), theme, primary = true, compact = true, action = onClose)
            }
        }
    }
}

/** A running (or just ended) scrape while the user keeps browsing: it takes the footer's place (approved design). */
@Composable
internal fun BatchStrip(theme: Theme, run: BatchProgress, onShow: () -> Unit, onStop: () -> Unit, onClose: () -> Unit) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val running = run.state == BatchState.RUNNING
    Row(Modifier.fillMaxWidth().background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.95f), RoundedCornerShape(10.dp))
        .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), RoundedCornerShape(10.dp)).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Copy(stringResource(if (running) R.string.batch_strip else R.string.batch_title_done, run.label), theme, MetricRole.CAPTION, maxLines = 1)
        ProgressBar(theme, run, Modifier.width(STRIP_BAR).height(6.dp))
        Copy(stringResource(R.string.batch_count, numbers.format(run.done), numbers.format(run.total)), theme, MetricRole.CAPTION, maxLines = 1)
        Box(Modifier.weight(1f)) {
            Copy(if (running) stringResource(R.string.batch_strip_requests, numbers.format(run.requestsToday)) else endLine(run), theme,
                MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
        }
        Action(stringResource(R.string.batch_show), theme, compact = true, action = onShow)
        if (running) Action(stringResource(R.string.batch_stop), theme, compact = true, action = onStop)
        else Action(stringResource(R.string.batch_close), theme, compact = true, action = onClose)
    }
}

@Composable
private fun endLine(run: BatchProgress): String {
    val until = run.pausedUntil
    if (run.state == BatchState.WAITING && until != null) {
        return stringResource(R.string.scraper519_batch_waiting, pauseTime(LocalContext.current, until))
    }
    return endText(run.state)
}

@Composable
private fun endText(state: BatchState): String = stringResource(when (state) {
    BatchState.RUNNING, BatchState.FINISHED -> R.string.batch_end_finished
    // A wait is always recorded with its time; without one it reads as a stop, which keeps what was saved too.
    BatchState.WAITING -> R.string.batch_end_stopped
    BatchState.STOPPED -> R.string.batch_end_stopped
    BatchState.DAILY_LIMIT -> R.string.batch_end_limit
    BatchState.LOW_SPACE -> R.string.bulk_scrape_low_space
    BatchState.ART_LIMIT -> R.string.art_limit_reached
    BatchState.LOGIN_REFUSED -> R.string.batch_end_login
    BatchState.UNREACHABLE -> R.string.batch_end_unreachable
    BatchState.CREDENTIALS_UNAVAILABLE -> R.string.scraper_credentials_unavailable
    BatchState.PROVIDER_UNAVAILABLE -> R.string.batch_end_provider_unavailable
    BatchState.INPUT_UNAVAILABLE -> R.string.selection266_scrape_unavailable
    BatchState.JOBS_FULL -> R.string.batch_jobs_full
    BatchState.INTERRUPTED -> R.string.scrape_job_unconfirmed
    BatchState.BACKGROUND_BUSY -> R.string.background277_busy
})

@Composable
private fun ProgressBar(theme: Theme, run: BatchProgress, modifier: Modifier) {
    val share = if (run.total == 0) 1f else run.done.toFloat() / run.total
    Box(modifier.background(theme.ink(ColorRole.TEXT).copy(alpha = 0.1f), RoundedCornerShape(5.dp))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(share.coerceIn(0f, 1f)).background(theme.ink(ColorRole.ACCENT), RoundedCornerShape(5.dp)))
    }
}

@Composable
private fun Stat(theme: Theme, value: Int, label: String, modifier: Modifier) {
    Column(modifier.background(theme.ink(ColorRole.TEXT).copy(alpha = 0.05f), RoundedCornerShape(9.dp))
        .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.2f), RoundedCornerShape(9.dp)).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Copy(NumberFormat.getIntegerInstance().format(value), theme, weight = 700, maxLines = 1)
        Copy(label, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
    }
}

private const val MENU_WIDTH = 0.45f
private const val PANEL_WIDTH = 0.62f
private val STRIP_BAR = 120.dp
