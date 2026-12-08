/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.scrape.BatchProgress
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.ShelfPlatform
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.scrape.BatchProgressPanel
import com.goldenageretro.launcher.scrape.CapturedScrapeInput
import com.goldenageretro.launcher.scrape.MenuCard
import com.goldenageretro.launcher.scrape.PlatformArrange
import com.goldenageretro.launcher.scrape.PlatformMenu
import com.goldenageretro.theme.ThemeResolver

/**
 * Platform context-menu modal extracted from [LibraryBrowser] (arrange, view mode, intro video, overlay, scrape,
 * hide platform, rescan).
 */
@Composable
internal fun LibraryPlatformMenuModal(
    theme: Theme,
    context: Context,
    resources: Resources,
    scope: CoroutineScope,
    numbers: NumberFormat,
    id: String,
    reload: Int,
    exclusions: Set<String>?,
    excluded: LibraryRead<Set<String>>,
    choiceView: PlatformLibraryView,
    liveChoice: () -> PlatformLibraryView,
    collectionFence: LibraryCollectionInputFence?,
    platformsList: List<ShelfPlatform>,
    arrangement: PlatformArrangement.State,
    batch: LibraryBatchScrape<BatchScrapeOffer, CapturedScrapeOffer>,
    screenScraperReady: Boolean,
    shelf: LibraryShelf,
    changes: LibraryChangeWatch,
    onOwnChange: (ShelfChange, LibraryChangeStamp?) -> Unit,
    onMessage: (String?) -> Unit,
    onTransientMessage: (String) -> Unit,
    onReload: () -> Unit,
    onRescanStarted: (RescanWatch) -> Unit,
    onDismiss: () -> Unit,
) {
    val name = if (id == ALL_MENU) stringResource(R.string.browser_all_platforms) else SearchLibrary.systemName(id)
    val menuView = remember(id, reload, exclusions, choiceView, collectionFence?.proof) {
        MenuView(id, reload, exclusions, choiceView, collectionFence?.proof)
    }
    val menuRead by produceState<Pair<MenuView, List<LibraryGamePreview>?>?>(null, menuView) {
        val asked = menuView
        val ids = asked.exclusions ?: return@produceState
        value = asked to resultOrNull { readView(context, asked, ids) }
    }
    fun menuTarget(): List<LibraryGamePreview>? = menuRead?.takeIf { (view, _) ->
        view === menuView && reload == view.reload &&
            excluded.readyFor(reload) === view.exclusions && liveChoice() == view.choice &&
            (view.choice.collection == null || collectionFence?.admits(view.proof) == true)
    }?.second
    val reopening = menuTarget()
    LaunchedEffect(reopening, batch.offeredFor, screenScraperReady) {
        if (screenScraperReady && batch.reopens(id) && reopening != null) {
            batch.offer(BatchScrapeOffer(name, reopening, counted = true), id)
            onDismiss()
        }
    }
    val viewPlatform = if (id == ALL_MENU) null else id
    val arrangedNow = PlatformArrangement.arrange(
        platformsList.filter { it.platformId != null },
        { it.platformId },
        arrangement,
    )
    val shownKeys = arrangedNow.shown.mapNotNull { it.platformId }
    PlatformMenu(
        theme = theme,
        name = name,
        games = menuTarget(),
        arrange = viewPlatform?.let { platform ->
            PlatformArrange(
                hidden = platform in arrangement.hidden,
                first = shownKeys.firstOrNull() == platform,
                last = shownKeys.lastOrNull() == platform,
            ) { change ->
                onDismiss()
                val kept = when (change) {
                    null -> PlatformArrangement.setHidden(context, platform, platform !in arrangement.hidden)
                    else -> PlatformArrangement.move(context, shownKeys, platform, change)
                }
                if (!kept) onMessage(resources.getString(R.string.arrange_not_saved))
            }
        },
        view = theme.view(viewPlatform),
        ownsView = viewPlatform?.let(theme::ownsView) ?: false,
        allPlatforms = viewPlatform == null,
        onView = { chosen ->
            onDismiss()
            val kept = Appearance.set(
                ThemeResolver.viewKey(viewPlatform),
                chosen?.key,
            )
            if (!kept) onMessage(resources.getString(R.string.views1075_not_saved))
        },
        hasIntro = viewPlatform?.let { PlatformIntros.video(context, it) } != null,
        customSystem = viewPlatform,
        onIntro = viewPlatform?.let { platform ->
            { uri: android.net.Uri? ->
                onDismiss()
                if (!PlatformIntros.set(context.applicationContext, platform, uri)) {
                    onMessage(resources.getString(R.string.intro1085_not_saved))
                }
            }
        },
        hasOverlay = viewPlatform?.let(theme::overlay) != null,
        onOverlay = viewPlatform?.let { platform ->
            { uri: android.net.Uri? ->
                onDismiss()
                scope.launch {
                    val refusal = withContext(Dispatchers.IO) {
                        PlatformOverlays.set(context.applicationContext, platform, uri)
                    }
                    onMessage(refusal?.let { resources.getString(overlayRefusal(it)) })
                }
            }
        },
        onScrape = {
            menuTarget()?.let { batch.offer(BatchScrapeOffer(name, it, counted = true), id) }
            onDismiss()
        },
        onHide = if (id == ALL_MENU) null else ({
            val hide = menuTarget()
            onDismiss()
            val starting = changes.checkpoint.stamp
            if (hide != null) scope.launch {
                val results = hide.mapIndexed { index, game ->
                    if (index % HIDE_REPORT == 0) {
                        onMessage(resources.getString(R.string.batch_hiding, name,
                            numbers.format(index), numbers.format(hide.size)))
                    }
                    resultOrNull { withContext(Dispatchers.IO) { shelf.hideStamped(game, true) } }
                        ?: ShelfChange(ShelfWrite.NotSaved)
                }
                onMessage(if (results.all { it.write == ShelfWrite.Saved }) null
                    else resources.getString(R.string.batch_hide_not_saved))
                onReload()
                results.lastOrNull {
                    it.write == ShelfWrite.Saved &&
                        (it.before == null || it.after == null || it.before?.gameState != it.after?.gameState)
                }?.let { onOwnChange(it, starting) }
            }
        }),
        onDismiss = onDismiss,
        screenScraperReady = screenScraperReady,
        onRescan = {
            onDismiss()
            val beforeAccepted = ScanSession.accepted.get()
            val beforeSeq = ScanSession.finished.value?.sequence ?: 0L
            val isAll = viewPlatform == null
            val startedText = if (isAll) resources.getString(R.string.batch_rescan_all_started)
            else resources.getString(R.string.batch_rescan_started, name)
            if (viewPlatform != null) ScanSession.startPlatform(context, viewPlatform)
            else ScanSession.start(context, fresh = false)
            if (ScanSession.accepted.get() > beforeAccepted) {
                onMessage(startedText)
                onRescanStarted(RescanWatch(name, isAll, beforeSeq, startedText))
            } else {
                onTransientMessage(resources.getString(R.string.batch_rescan_running))
            }
        },
    )
}

/**
 * Batch scrape chooser, captured-selection scrape/free-art chooser, and batch progress modals extracted from
 * [LibraryBrowser].
 */
@Composable
internal fun LibraryBatchModalsHost(
    theme: Theme,
    context: Context,
    resources: Resources,
    numbers: NumberFormat,
    batch: LibraryBatchScrape<BatchScrapeOffer, CapturedScrapeOffer>,
    batchOffer: BatchScrapeOffer?,
    capturedOffer: CapturedScrapeOffer?,
    screenScraperReady: Boolean,
    selectedFreeArtLabel: String,
    run: BatchProgress?,
    showProgress: Boolean,
    allowCaptured: (CapturedScrapeOffer) -> Boolean,
    onEndSelecting: () -> Unit,
    onMessage: (String) -> Unit,
) {
    batchOffer?.takeIf { screenScraperReady }?.let { (label, offered, count) ->
        ScrapeChooser(
            theme,
            if (count) label + " · " + pluralStringResource(R.plurals.batch_games, offered.size,
                numbers.format(offered.size)) else label,
            SCRAPE_ORDER,
            emptyMap(),
            hasDetails = true,
            file = null,
            onGet = { choice ->
                batch.closeOffer()
                if (BatchScrape.start(context, label, offered, choice)) {
                    batch.started(); onEndSelecting()
                } else onMessage(resources.getString(R.string.batch_busy))
            },
            onCancel = { batch.closeOffer() },
        )
    }
    capturedOffer?.takeIf { it.freeArt || screenScraperReady }?.let { offered ->
        val (owner, sealed, _, freeArt) = offered
        val count = Math.toIntExact(sealed.expectedCount)
        val label = resources.getQuantityString(R.plurals.batch_picked_games, count, numbers.format(count))
        val close = { batch.closeCaptured(offered) }
        val allowed = { allowCaptured(offered) }
        if (freeArt) Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            MenuCard(theme, close) {
                Copy(label, theme, weight = 700)
                Copy(stringResource(R.string.freeart_batch_line), theme, MetricRole.CAPTION)
                Action(stringResource(R.string.freeart_selected), theme, primary = true) {
                    if (allowed()) {
                        batch.dropCaptured()
                        val input = CapturedScrapeInput(owner.captures, sealed)
                        if (FreeArtBatch.start(context, input, selectedFreeArtLabel)) {
                            onEndSelecting()
                        } else onMessage(resources.getString(R.string.batch_busy))
                    }
                }
            }
        } else ScrapeChooser(
            theme,
            label,
            SCRAPE_ORDER,
            emptyMap(),
            hasDetails = true,
            file = null,
            inputOwner = offered,
            allowed = allowed,
            onGet = { choice ->
                if (!allowed()) return@ScrapeChooser
                batch.dropCaptured()
                val input = CapturedScrapeInput(owner.captures, sealed)
                if (BatchScrape.start(context, label, input, choice)) {
                    batch.started()
                    onEndSelecting()
                } else onMessage(resources.getString(R.string.batch_busy))
            },
            onCancel = close,
        )
    }
    if (showProgress && run != null) {
        val names = com.goldenageretro.launcher.scrape.batchChoiceNames(run)
        BatchProgressPanel(
            theme,
            run,
            names,
            onKeepBrowsing = { batch.hideProgress() },
            onStop = BatchScrape::stop,
            onClose = { batch.hideProgress(); BatchScrape.dismiss() },
        )
    }
}
