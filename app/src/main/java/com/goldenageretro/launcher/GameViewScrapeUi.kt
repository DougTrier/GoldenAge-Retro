/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.storage.keptCopiesOffered
import android.view.KeyEvent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import android.view.View
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.ArtFetches
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.art.ManualPage
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.art.fetch
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.pausedLine
import androidx.compose.ui.res.pluralStringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import androidx.compose.ui.graphics.Color
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.storage.StorageCare
import com.goldenageretro.launcher.scrape.MediaExtras
import com.goldenageretro.launcher.scrape.ScrapedMedia

/**
 * The game view's line for art with the person's keys (IMP-32.03, [GameArtFetchState.keyedLine]): asking, kept beside
 * what it had, none, unreachable, named for its source.
 */
@Composable
internal fun keyedArtLine(line: KeyedArtLine?): String? {
    val name = stringResource(line?.source?.name ?: return null)
    return stringResource(when (line.kind) {
        KeyedArtLine.Kind.Asking -> R.string.keyed1086_asking
        KeyedArtLine.Kind.Saved -> R.string.keyed1086_saved
        KeyedArtLine.Kind.NotFound -> R.string.keyed1086_not_found
        KeyedArtLine.Kind.Unavailable -> R.string.keyed1086_unavailable
        KeyedArtLine.Kind.CredentialsRejected -> R.string.keyed1086_wrong
        KeyedArtLine.Kind.RateLimited -> R.string.keyed1086_rate_limited
    }, name)
}

/**
 * The game view's line for its achievements ([GameAchievementsState.line]): asking, its progress, or why there is
 * none; null before any press.
 */
@Composable
internal fun achievementsLine(line: AchievementsLine?): String? = when (line) {
    null -> null
    is AchievementsLine.Progress -> stringResource(R.string.ra_game_progress, line.achieved, line.total)
    is AchievementsLine.Text -> stringResource(line.text)
}

/**
 * The game view's line for a scrape ([GameScrapeState.line]): under way, what it saved, or why it could not; or that
 * a lookup found the game while another window owned input, so no chooser was put over it and nothing was fetched
 * (260 C3). Null before any press.
 */
@Composable
internal fun scrapeLine(line: ScrapeLine?): String? = when (line) {
    null -> null
    is ScrapeLine.Reading -> stringResource(R.string.scrape_reading, line.percent)
    is ScrapeLine.Working -> stringResource(line.text)
    ScrapeLine.SetAside -> stringResource(R.string.library260_scrape_set_aside)
    is ScrapeLine.Result -> scrapeResultLine(line.outcome)
}

/** What a finished lookup or fetch came to, in words. */
@Composable
internal fun scrapeResultLine(outcome: ScrapeOutcome): String = when {
    outcome is ScrapeOutcome.Saved -> savedScrapeLine(outcome)
    outcome == ScrapeOutcome.NoSystem -> stringResource(R.string.scrape_no_system)
    outcome == ScrapeOutcome.NoFile -> stringResource(R.string.scrape_no_file)
    outcome is ScrapeOutcome.BackgroundBusy -> stringResource(R.string.background277_busy)
    else -> when ((outcome as ScrapeOutcome.Failed).result) {
        ScraperResult.NotFound -> stringResource(R.string.scrape_not_found)
        ScraperResult.WrongLogin -> stringResource(R.string.scraper_wrong_login)
        is ScraperResult.Refused -> stringResource(R.string.scraper_refused,
            (outcome.result as ScraperResult.Refused).message)
        is ScraperResult.Paused -> pausedLine(outcome.result as ScraperResult.Paused)
        ScraperResult.NotInThisBuild -> stringResource(R.string.scraper_free_art_instead)
        else -> stringResource(R.string.scraper_unreachable)
    }
}

/** Pure JVM-testable selector distinguishing provider absence from user media opt-out (INV-FA-17). */
internal fun savedScrapeNoFilesStringRes(outcome: ScrapeOutcome.Saved): Int = when {
    outcome.failures > 0 -> if (outcome.files > 0 || outcome.details) R.string.scrape_save_partial else R.string.scrape_save_failed
    outcome.details && !outcome.mediaOffered -> R.string.scrape_saved_details
    outcome.details -> R.string.scrape_saved_details_only
    else -> R.string.scrape_saved_nothing
}

/** Media/details feedback uses acknowledged publication; local write refusal has its own truthful message. */
@Composable
internal fun savedScrapeLine(outcome: ScrapeOutcome.Saved): String = when {
    outcome.failures > 0 -> stringResource(savedScrapeNoFilesStringRes(outcome))
    outcome.files > 0 -> pluralStringResource(if (outcome.details) R.plurals.scrape_saved else R.plurals
        .scrape_saved_files,
        outcome.files, outcome.files)
    else -> stringResource(savedScrapeNoFilesStringRes(outcome))
}

/**
 * The scrape chooser: only what ScreenScraper has for this game, each with its size when given, ticked as the user last
 * chose (remembered on the device); Get fetches the ticked ones. A, touch or Enter toggles a row; B or Cancel closes
 * it.
 */
@Composable
internal fun ScrapeChooser(theme: Theme, game: ScrapedGame, file: String?, onGet: (ScrapeChoice.Choice) -> Unit,
    onCancel: () -> Unit) =
    ScrapeChooser(theme, game.title ?: "", SCRAPE_ORDER.filter { it in game.media },
        game.media.mapValues { it.value.size },
        hasDetails = game.description != null || game.year != null || game.publisher != null, file = file ?: "", onGet,
            onCancel)

/**
 * The same chooser for many games at once (approved design 2026-09-28): every kind, without sizes, since each game has
 * its
 * own; [file] null names the physical kind "Cartridge or disc".
 */
@Composable
internal fun ScrapeChooser(theme: Theme, subtitle: String, offered: List<MediaKind>, sizes: Map<MediaKind, Long?>,
    hasDetails: Boolean,
    file: String?, onGet: (ScrapeChoice.Choice) -> Unit, onCancel: () -> Unit,
    inputOwner:Any? = null, allowed:()->Boolean = {true}, inDialog: Boolean = true) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember { ScrapeChoice(context.applicationContext) }
    val start = remember { store.read() }
    // Videos and manuals are always offered, unticked until the person ticks them (Doug, October 29: "they may not want
    // the Videos and Manuals because they take up a lot of space"; INV-649). Ticking one is the explicit request.
    val shown = offered
    val extras = MediaExtras.KINDS
    // Each kind's typical size here, for many games at once, where ScreenScraper gives no sizes (INV-650).
    val typical by androidx.compose.runtime.produceState(emptyMap<MediaKind, Long>(), sizes) {
        if (sizes.isEmpty()) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            StorageCare.kindAverages(java.io.File(context.filesDir, "scraped"))
        }
    }
    val windowWidth = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp()
    }
    val across = if (windowWidth >= WIDE_CHOOSER_DP.dp) 3 else 2
    var kinds by remember { mutableStateOf(start.kinds) }
    var details by remember { mutableStateOf(start.details) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    fun keep() { store.save(ScrapeChoice.Choice(kinds, details)) }
    // Wide enough that each kind's name shows whole, two across (the platform's default width cut "Cartridge" short on
    // the Odin).
    // The card, drawn in its dialog; [inDialog] false draws it in place, for a test that sets its space (INV-656).
    val card: @Composable () -> Unit = {
        val chooserHost = androidx.compose.ui.platform.LocalView.current
        val chooserOccurrence = remember(inputOwner, kinds, details) { Any() }
        // The choices scroll and Get and Cancel stay below them, always on screen (INV-656: on the Thor's lower screen
        // the Video and Manual row pushed both buttons past the edge).
        Column(Modifier.fillMaxWidth(CHOOSER_WIDTH).background(theme.ink(ColorRole.SURFACE), RoundedCornerShape(16.dp))
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), RoundedCornerShape(16.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Copy(stringResource(R.string.scrape_choose_title), theme, color = ColorRole.ACCENT, weight = 700,
                maxLines = 1)
            Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
            if (shown.any { it in extras }) Copy(stringResource(R.string.scrape_choose_extras_hint), theme,
                MetricRole.CAPTION,
                ColorRole.MUTED, maxLines = 2)
            // Plain checkboxes, three across where there is room and two otherwise, so every kind fits without
            // scrolling
            // (Doug 2026-09-28: "just checkboxs is fins so we dont need to scroll"); only the focused one is outlined.
            shown.chunked(across).forEachIndexed { row, pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEachIndexed { column, kind ->
                        val on = kind in kinds
                        val size = sizes[kind]?.let(::megabytes)
                            ?: typical[kind]?.let { stringResource(R.string.scrape_choose_each, megabytes(it)) }
                        CheckItem(theme, on, tabLabel(kind, file), size,
                            Modifier.weight(1f).then(if (row == 0 && column == 0) Modifier
                                .focusRequester(first) else Modifier)) {
                            // Ticking a video or manual is the request that lets them download (INV-649).
                            if (!on && kind in extras) MediaExtras.set(context, true)
                            kinds = if (on) kinds - kind else kinds + kind; keep()
                        }
                    }
                    repeat(across - pair.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (hasDetails) CheckItem(theme, details, stringResource(R.string.scrape_choose_details), null,
                Modifier.fillMaxWidth()) {
                details = !details; keep()
            }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val any = kinds.any { it in offered } || details
                if(inputOwner==null) {
                    Action(stringResource(R.string.scrape_get), theme, primary = true) {
                        if (any) onGet(ScrapeChoice.Choice(kinds.filter { it in offered }.toSet(), details))
                    }
                    Action(stringResource(R.string.scrape_cancel), theme) { onCancel() }
                } else {
                    OwnedAction(stringResource(R.string.scrape_get), theme, chooserOccurrence, primary = true) {
                        if(it===chooserOccurrence && any && chooserHost.hasWindowFocus() && allowed())
                            onGet(ScrapeChoice.Choice(kinds.filter { it in offered }.toSet(), details))
                    }
                    OwnedAction(stringResource(R.string.scrape_cancel), theme, chooserOccurrence) {
                        if(it===chooserOccurrence && chooserHost.hasWindowFocus())onCancel()
                    }
                }
                if (!any) Copy(stringResource(R.string.scrape_choose_none), theme, MetricRole.CAPTION, ColorRole.MUTED,
                    maxLines = 2)
            }
        }
    }
    if (inDialog) CompanionDialog(onDismissRequest = onCancel) { card() } else card()
}

/** One chooser checkbox: the box, its label and the size; A,
    touch or Enter toggles it; the focus ring shows only on focus. */
@Composable
internal fun CheckItem(theme: Theme, on: Boolean, label: String, size: String?, modifier: Modifier,
    onToggle: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Row(modifier.heightIn(min = theme.metric(MetricRole.ACTION).dp)
        .border(theme.metric(MetricRole.OUTLINE).dp,
            if (focused) theme.ink(ColorRole.FOCUS) else androidx.compose.ui.graphics.Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }
        .clickable(role = Role.Checkbox, onClick = onToggle)
        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Copy(if (on) "☑" else "☐", theme, color = ColorRole.ACCENT, maxLines = 1)
        // The size sits under the name, so the name keeps the row's width (Doug 2026-09-28: "put the size under each").
        Column(Modifier.weight(1f)) {
            Copy(label, theme, maxLines = 1)
            size?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1) }
        }
    }
}

/** A size in megabytes to one decimal place, as the chooser shows it (1.9 MB). */
internal fun megabytes(bytes: Long): String = String.format(java.util.Locale.getDefault(), "%.1f MB",
    bytes / 1_048_576.0)

/**
 * The shown picture's source and its alternatives (baseline 1058): "From libretro" and a "Use ScreenScraper's" button
 * per
 * copy kept beside it. Shown only for a downloaded picture; the person's own pictures are theirs and have no source
 * line.
 */
@Composable
internal fun ArtSourceRow(theme: Theme, gameId: String, kind: MediaKind, shown: android.net.Uri?, media: Any?,
    occurrence: Any,
    admitted: (Any) -> Boolean, chooseAlternative: Boolean = true, onChosen: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val store = remember { ScrapedMedia(context) }
    var revision by remember { mutableStateOf(0) }
    val downloaded = shown?.path?.startsWith(java.io.File(context.filesDir, "scraped").path) == true
    // Read again whenever the shown file changes (a scrape or a choice replaces it under the same name; Thor, October
    // 29).
    val stamp = remember(shown, media, revision) { shown?.path?.let { java.io.File(it).lastModified() } ?: 0L }
    val state by androidx.compose.runtime.produceState<Pair<ArtSource?, List<ArtSource>>?>(
        null, gameId, kind, revision, downloaded, stamp, media) {
        value = if (!downloaded) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store
            .sources(gameId, kind) }
    }
    val (from, others) = state ?: return
    if (from == null && others.isEmpty()) return
    var failed by remember(gameId, kind) { mutableStateOf(false) }
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        from?.let { Copy(stringResource(R.string.art_source_from, sourceName(it)), theme, MetricRole.CAPTION,
            ColorRole.MUTED, maxLines = 1) }
        if (chooseAlternative) others.forEach { other ->
            ViewTab(theme, stringResource(R.string.art_source_use, sourceName(other)), false, occurrence) {
                if (admitted(it)) scope.launch {
                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.choose(gameId,
                        kind, other) }
                    failed = !ok
                    if (ok) { GameArt.shared(context).changed(gameId); revision++; onChosen() }
                }
            }
        }
        if (failed) Copy(stringResource(R.string.art_source_failed), theme, MetricRole.CAPTION, ColorRole.ACCENT,
            maxLines = 2)
    }
}

@Composable
internal fun sourceName(source: ArtSource): String = stringResource(when (source) {
    ArtSource.SCREENSCRAPER -> R.string.art_source_screenscraper
    ArtSource.LIBRETRO -> R.string.art_source_libretro
    ArtSource.EARLIER -> R.string.art_source_earlier
    ArtSource.STEAMGRIDDB -> R.string.sgdb1086_source
    ArtSource.THEGAMESDB -> R.string.tgdb1086_source
    ArtSource.IGDB -> R.string.igdb1087_source
    ArtSource.STEAM -> R.string.steamart1145_source
})

/** How often a rebuilt view checks that its window is in front before putting the chooser back. */
internal const val RESTORE_POLL_MS = 50L

/** The chooser's share of the screen's width. */
internal const val CHOOSER_WIDTH = 0.72f
/** From this width the chooser shows its kinds three across, so videos and manuals fit without scrolling. */
internal const val WIDE_CHOOSER_DP = 640
/** Files smaller than this are read for their fingerprints in well under a second on the Odin: no percentage is shown
    . */
internal const val SHOW_READING_BYTES = 32L * 1024 * 1024

