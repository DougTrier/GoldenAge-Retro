/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.LibraryGamePreview
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private val NEWSPAPER_SECTIONS = listOf("FRONT PAGE", "SHOPPING", "MUSIC & FILM", "GAMES")
internal const val NEWSPAPER_GAMES_PER_PAGE = 12
internal const val PAGE_TURN_SOUND_THRESHOLD = 0.50f

/**
 * Single-shot per-gesture latch for the newspaper page-turn sound & haptic:
 * - Fires right as the turning sheet reaches half the screen (`>= 0.50` pages from where the flip began),
 *   so the paper rustle lands naturally in the middle of the visual curl.
 * - Latches for the remainder of the gesture so rocking back and forth across the midpoint NEVER repeats.
 * - Rearms only after the pager completely settles (`!scrollInProgress`).
 */
internal class PageTurnSoundLatch(initialPage: Int = 0) {
    var anchorPage: Int = initialPage
        private set
    var firedThisGesture: Boolean = false
        private set

    fun onPagerSample(
        currentPage: Int,
        currentPageOffsetFraction: Float,
        settledPage: Int,
        scrollInProgress: Boolean,
        pageCount: Int = Int.MAX_VALUE,
    ): Boolean {
        val continuous = currentPage + currentPageOffsetFraction
        if (!scrollInProgress) {
            val clampedByShrink = anchorPage >= pageCount && settledPage == (pageCount - 1).coerceAtLeast(0)
            val fireOnInstantJump = !clampedByShrink && !firedThisGesture && abs(settledPage - anchorPage) >= 1
            anchorPage = settledPage
            firedThisGesture = false
            return fireOnInstantJump
        }
        if (!firedThisGesture && abs(continuous - anchorPage) >= PAGE_TURN_SOUND_THRESHOLD) {
            firedThisGesture = true
            return true
        }
        return false
    }
}

internal fun newspaperGamePageCount(itemCount: Int): Int =
    if (itemCount <= 0) 1 else (itemCount + NEWSPAPER_GAMES_PER_PAGE - 1) / NEWSPAPER_GAMES_PER_PAGE

internal fun newspaperTotalPages(itemCount: Int): Int = 3 + newspaperGamePageCount(itemCount)

internal fun newspaperEffectivePageCount(itemCount: Int, isLoadingGames: Boolean, savedPage: Int): Int {
    val actual = newspaperTotalPages(itemCount)
    return if (isLoadingGames && savedPage >= actual) savedPage + 1 else actual
}

@Composable
private fun NewspaperPageTurnSoundEffect(
    pagerState: androidx.compose.foundation.pager.PagerState,
    cfg: TimeMachineConfig,
    audio: TimeMachineAudio,
    zoomState: NewspaperZoomState,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val soundLatch = remember(pagerState) { PageTurnSoundLatch(initialPage = pagerState.settledPage) }
    val latestCfg by rememberUpdatedState(cfg)
    LaunchedEffect(pagerState) {
        snapshotFlow {
            val offset = pagerState.currentPageOffsetFraction
            listOf(
                pagerState.currentPage + offset,
                pagerState.settledPage,
                pagerState.isScrollInProgress,
                pagerState.pageCount,
            )
        }.distinctUntilChanged().collect { sample ->
            val continuous = sample[0] as Float
            val settled = sample[1] as Int
            val scrolling = sample[2] as Boolean
            val pages = sample[3] as Int
            if (soundLatch.onPagerSample(0, continuous, settled, scrolling, pageCount = pages)) {
                val c = latestCfg
                if (c.newspaperPaperSounds) audio.play(TimeMachineSound.PAGE_TURN, c)
                if (c.hapticsEnabled) {
                    HapticFeedbackEngine.emitWithIntensity(view, context, HapticCue.TIME_DIAL_DETENT, c.hapticIntensity)
                }
            }
        }
    }
    LaunchedEffect(pagerState.settledPage) {
        zoomState.reset()
    }
}

/**
 * Interactive Multi-Page Vintage Broadsheet Newspaper ("GoldenAge Retro — Year in Review").
 * Features whole-sheet unified scrolling (newsprint fibers, edges, creases & ink move together),
 * realistic 3D left-spine hinged page-flip animation with dynamic sweeping curl shadow/highlight,
 * multi-stage broadsheet page-turn audio, paginated 12-card vintage game pages with Play & Favorite,
 * and ink-printed columns with tap-to-explore clippings.
 */
internal data class NewspaperPagePersistence(
    val editionKey: String,
    val page: Int,
    val unfoldedKey: String,
    val onPersistPage: (String, Int) -> Unit,
    val onPersistUnfoldedKey: (String) -> Unit,
)

@Composable
private fun rememberNewspaperSavedPage(
    editionKey: String,
    persistence: NewspaperPagePersistence,
): Pair<Int, (Int) -> Unit> {
    var savedEditionKey by rememberSaveable { mutableStateOf(persistence.editionKey.ifEmpty { editionKey }) }
    var savedPage by rememberSaveable {
        mutableIntStateOf(if (persistence.editionKey == editionKey) persistence.page else 0)
    }
    if (savedEditionKey != editionKey) {
        savedEditionKey = editionKey
        savedPage = if (persistence.editionKey == editionKey) persistence.page else 0
    }
    return savedPage to { page ->
        savedPage = page
        persistence.onPersistPage(editionKey, page)
    }
}

@Composable
private fun NewspaperUnfoldSoundEffect(
    year: Int,
    arrivedMonth: Int?,
    cfg: TimeMachineConfig,
    audio: TimeMachineAudio,
    zoomState: NewspaperZoomState,
    persistence: NewspaperPagePersistence,
) {
    var unfoldedEditionKey by rememberSaveable { mutableStateOf(persistence.unfoldedKey) }
    LaunchedEffect(year, arrivedMonth) {
        zoomState.reset()
        val unfoldKey = "$year:${arrivedMonth ?: 0}"
        if (unfoldedEditionKey != unfoldKey && persistence.unfoldedKey != unfoldKey) {
            unfoldedEditionKey = unfoldKey
            persistence.onPersistUnfoldedKey(unfoldKey)
            if (cfg.newspaperPaperSounds) audio.play(TimeMachineSound.PAPER_UNFOLD, cfg)
        }
    }
}

private data class NewspaperEditionWireState(
    val onlineDispatch: OnlineYearDispatch?,
    val monthlyDispatch: MonthlyHistoryDispatch?,
    val monthlyEnt: MonthlyEntertainmentDispatch?,
    val eraBundle: HistoricalEraBundle,
    val loadingMonthWire: Boolean,
    val spotlightCoverBmp: ImageBitmap?,
    val spotlightProfile: PocketWatchOnlineProfile?,
    val loadingSpotlightProfile: Boolean,
    val dailyWireResult: DailyWireResult,
)

@Composable
private fun rememberNewspaperWireState(
    context: android.content.Context,
    year: Int,
    arrivedMonth: Int?,
    spotlightFocus: PocketWatchGameFocus?,
    online: Boolean,
    cacheMb: Int,
): NewspaperEditionWireState {
    var onlineDispatch by remember(year, online, cacheMb) { mutableStateOf<OnlineYearDispatch?>(null) }
    var monthlyDispatch by remember(year, arrivedMonth, online, cacheMb) {
        mutableStateOf<MonthlyHistoryDispatch?>(null)
    }
    var monthlyEnt by remember(year, arrivedMonth, online, cacheMb) {
        mutableStateOf<MonthlyEntertainmentDispatch?>(null)
    }
    var eraBundle by remember(year, arrivedMonth) { mutableStateOf(HistoricalEraBundle.EMPTY) }
    var loadingMonthWire by remember(year, arrivedMonth, online, cacheMb) {
        mutableStateOf(arrivedMonth != null && online)
    }
    val focusKey = spotlightFocus?.game?.gameId
    val focusCoverUri = spotlightFocus?.coverUriString
    val focusDay = spotlightFocus?.releaseDay?.takeIf {
        spotlightFocus.hasExactDay &&
            spotlightFocus.releaseYear == year &&
            spotlightFocus.releaseMonth == arrivedMonth
    }
    var spotlightCoverBmp by remember(focusKey, focusCoverUri) { mutableStateOf<ImageBitmap?>(null) }
    var spotlightProfile by remember(focusKey, year, online, cacheMb) {
        mutableStateOf<PocketWatchOnlineProfile?>(null)
    }
    var loadingSpotlightProfile by remember(focusKey, year, online, cacheMb) {
        mutableStateOf(spotlightFocus != null && online)
    }
    var dailyWireResult by remember(year, arrivedMonth, focusDay, online, cacheMb) {
        val initialStatus = when {
            arrivedMonth == null || focusDay == null -> DailyWireStatus.IDLE
            online -> DailyWireStatus.LOADING
            else -> DailyWireStatus.OFFLINE
        }
        mutableStateOf(DailyWireResult(initialStatus))
    }

    LaunchedEffect(year, arrivedMonth) {
        eraBundle = newspaperSection {
            withContext(Dispatchers.IO) { loadHistoricalEraBundle(context, year, arrivedMonth) }
        } ?: HistoricalEraBundle.EMPTY
    }
    LaunchedEffect(year, arrivedMonth, online, cacheMb) {
        monthlyDispatch = arrivedMonth?.let { month ->
            newspaperSection { TimeMachineAlmanac.loadMonthlyHistoryDispatch(context, year, month, online, cacheMb) }
        }
        loadingMonthWire = false
    }
    LaunchedEffect(year, arrivedMonth, online, cacheMb) {
        monthlyEnt = arrivedMonth?.let { month ->
            newspaperSection { TimeMachineAlmanac.loadMonthlyEntertainment(context, year, month, online, cacheMb) }
        }
    }
    LaunchedEffect(year, online, cacheMb) {
        onlineDispatch = newspaperSection { TimeMachineAlmanac.loadOnlineDispatch(context, year, online, cacheMb) }
    }
    LaunchedEffect(focusKey, focusCoverUri) {
        spotlightCoverBmp = if (focusCoverUri != null) {
            newspaperSection { PocketWatchSpotlightLoader.loadCoverBitmap(context, focusCoverUri) }
        } else {
            null
        }
    }
    LaunchedEffect(focusKey, year, online, cacheMb) {
        spotlightProfile = spotlightFocus?.let { focus ->
            newspaperSection { PocketWatchSpotlightLoader.loadOnlineGameProfile(context, focus, online, cacheMb) }
        }
        loadingSpotlightProfile = false
    }
    LaunchedEffect(year, arrivedMonth, focusDay, online, cacheMb) {
        dailyWireResult = if (arrivedMonth != null && focusDay != null) {
            newspaperSection {
                PocketWatchSpotlightLoader.loadExactDayHistory(context, year, arrivedMonth, focusDay, online, cacheMb)
            } ?: DailyWireResult(DailyWireStatus.FAILED)
        } else {
            DailyWireResult(DailyWireStatus.IDLE)
        }
    }

    return NewspaperEditionWireState(
        onlineDispatch = onlineDispatch,
        monthlyDispatch = monthlyDispatch,
        monthlyEnt = monthlyEnt,
        eraBundle = eraBundle,
        loadingMonthWire = loadingMonthWire,
        spotlightCoverBmp = spotlightCoverBmp,
        spotlightProfile = spotlightProfile,
        loadingSpotlightProfile = loadingSpotlightProfile,
        dailyWireResult = dailyWireResult,
    )
}

@Composable
internal fun TimeMachineYearInReviewPanel(
    almanac: YearInReview,
    issue: NewspaperIssueDate,
    items: List<TemporalGameMatch>,
    isLoadingGames: Boolean,
    favorites: Set<String>,
    selectedPlatform: String?,
    fetchingPlatform: String?,
    cfg: TimeMachineConfig,
    audio: TimeMachineAudio,
    chromeCollapsed: Boolean,
    persistence: NewspaperPagePersistence,
    onExpandChrome: () -> Unit,
    onFetchPlatform: (String) -> Unit,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleCatalogFavorite: (String) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    modifier: Modifier = Modifier,
    spotlightFocus: PocketWatchGameFocus? = null,
    musicFocus: com.goldenageretro.launcher.hop.MusicFocus? = null,
) {
    val arrivedMonth = issue.month
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val year = almanac.year
    val focusKey = if (musicFocus != null) "music" else spotlightFocus?.game?.gameId?.toString().orEmpty()
    val editionKey = "${issue.dateline}:${selectedPlatform.orEmpty()}:$focusKey"
    val (savedPage, setSavedPage) = rememberNewspaperSavedPage(editionKey, persistence)
    val totalPages = newspaperEffectivePageCount(items.size, isLoadingGames, savedPage)
    val pagerState = androidx.compose.runtime.key(editionKey) {
        rememberPagerState(initialPage = savedPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))) { totalPages }
    }
    LaunchedEffect(editionKey, pagerState.settledPage) { setSavedPage(pagerState.settledPage) }
    val zoomState = remember(editionKey) { NewspaperZoomState() }
    val wire = rememberNewspaperWireState(
        context = context,
        year = year,
        arrivedMonth = arrivedMonth,
        spotlightFocus = spotlightFocus,
        online = cfg.newspaperOnlineEnrichment,
        cacheMb = cfg.newspaperCacheLimitMb,
    )
    var activeDetail by remember(almanac.year, arrivedMonth, focusKey) {
        mutableStateOf<NewspaperClippingDetail?>(null)
    }
    var linkNotice by remember(almanac.year, arrivedMonth, focusKey) { mutableStateOf<String?>(null) }

    NewspaperGamepadZoomEffect(zoomState = zoomState, enabled = activeDetail == null)
    NewspaperPageTurnSoundEffect(pagerState = pagerState, cfg = cfg, audio = audio, zoomState = zoomState)
    NewspaperUnfoldSoundEffect(year, arrivedMonth, cfg, audio, zoomState, persistence)

    fun flipTo(page: Int) {
        val target = page.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (target == pagerState.currentPage) return
        zoomState.reset()
        scope.launch {
            pagerState.animateScrollToPage(
                page = target,
                animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
            )
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .onPreviewKeyEvent { evt ->
                if (activeDetail != null) return@onPreviewKeyEvent false
                handleNewspaperKeyEvent(
                    keyEvent = evt.nativeKeyEvent,
                    zoomState = zoomState,
                    onFlipPage = { delta -> flipTo(pagerState.currentPage + delta) },
                    onZoomTick = {
                        if (cfg.hapticsEnabled) {
                            HapticFeedbackEngine.emitWithIntensity(view, context, HapticCue.TIME_DIAL_DETENT, cfg.hapticIntensity)
                        }
                    },
                )
            },
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (chromeCollapsed) 0.dp else 6.dp)) {
            if (!chromeCollapsed) {
                NewspaperSectionBar(
                    currentPage = pagerState.settledPage,
                    totalPages = totalPages,
                    editionMode = cfg.newspaperEditionMode,
                    isSpotlightEdition = spotlightFocus != null,
                    zoomPercent = zoomState.zoomPercent,
                    isZoomed = zoomState.isZoomed,
                    onToggleZoom = { zoomState.toggleQuickZoom() },
                    onSelectPage = ::flipTo,
                    onPrev = { flipTo(pagerState.currentPage - 1) },
                    onNext = { flipTo(pagerState.currentPage + 1) },
                    onToggleMode = {
                        TimeMachineSettingsStore.update(context) { it.copy(newspaperEditionMode = it.newspaperEditionMode.next()) }
                    },
                )
            }
            if (activeDetail == null && linkNotice != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xE8241B12), RoundedCornerShape(6.dp))
                        .border(1.dp, TimeMachinePalette.AmberGlow, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BasicText(
                        text = linkNotice.orEmpty(),
                        style = TextStyle(color = TimeMachinePalette.Parchment, fontSize = 11.sp),
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    CockpitActionChip(
                        label = "OK",
                        desc = stringResource(R.string.tm_a11y_exit),
                        accent = TimeMachinePalette.BrassBright,
                        onClick = { linkNotice = null },
                    )
                }
            }

            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = !zoomState.isZoomed,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { pageIndex ->
                Box(Modifier.fillMaxSize().broadsheetPageFlip(pagerState, pageIndex, totalPages)) {
                    ScrollableBroadsheetPage(
                        hasNextPage = pageIndex < totalPages - 1,
                        isCurrentPage = pageIndex == pagerState.currentPage,
                        zoomState = zoomState,
                        onTurnNext = { flipTo(pageIndex + 1) },
                    ) {
                        NewspaperPageBody(
                            musicFocus = musicFocus,
                            pageIndex = pageIndex,
                            totalPages = totalPages,
                            chromeCollapsed = chromeCollapsed,
                            almanac = almanac,
                            issue = issue,
                            editionMode = cfg.newspaperEditionMode,
                            wire = wire,
                            spotlightFocus = spotlightFocus,
                            items = items,
                            isLoadingGames = isLoadingGames,
                            favorites = favorites,
                            selectedPlatform = selectedPlatform,
                            fetchingPlatform = fetchingPlatform,
                            onFetchPlatform = onFetchPlatform,
                            onPlayLocalGame = onPlayLocalGame,
                            onToggleCatalogFavorite = onToggleCatalogFavorite,
                            onToggleLibraryFavorite = onToggleLibraryFavorite,
                            onTurnNextPage = { flipTo(pageIndex + 1) },
                            onOpenLink = { link ->
                                val ok = TimeMachineAlmanac.openExternalLink(context, link.url)
                                linkNotice = if (ok) null else "No browser available to open ${link.label}."
                            },
                            onSelectDetail = { linkNotice = null; activeDetail = it },
                        )
                    }
                }
            }
        }

        if (chromeCollapsed && activeDetail == null) {
            NewspaperCollapsedOverlays(
                currentPage = pagerState.settledPage,
                pageCount = totalPages,
                zoomPercent = zoomState.zoomPercent,
                isZoomed = zoomState.isZoomed,
                onToggleZoom = { zoomState.toggleQuickZoom() },
                onExpandChrome = onExpandChrome,
                onFlipTo = ::flipTo,
            )
        }

        activeDetail?.let { detail ->
            NewspaperClippingModal(
                detail = detail,
                notice = linkNotice,
                onOpenLink = { link ->
                    val ok = TimeMachineAlmanac.openExternalLink(context, link.url)
                    linkNotice = if (ok) null else "No web browser available to open ${link.label}."
                },
                onClose = { activeDetail = null; linkNotice = null },
                onPlayLocalGame = { local ->
                    activeDetail = null
                    onPlayLocalGame(local)
                },
            )
        }
    }
}

/** A missing section must not cancel its siblings or publish after navigation. */
internal suspend fun <T> newspaperSection(load: suspend () -> T?): T? {
    val result = try {
        load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    currentCoroutineContext().ensureActive()
    return result
}

private fun loadHistoricalEraBundle(
    context: android.content.Context,
    year: Int,
    arrivedMonth: Int?,
): HistoricalEraBundle = HistoricalArchiveStore(context).queryEraBundle(year, arrivedMonth)

/**
 * True flexible curved Bezier paper-bend page curl (zero stiff cardboard rotationY!).
 * As the page turns (`clamped` 0..1), a curved diagonal fold sweeps right-to-left clipping the turning
 * sheet cleanly to reveal the next page underneath, while rendering the arching bent backside newsprint
 * flap with cylindrical sunlight crest highlight and sweeping cast drop shadow at 60-120 FPS.
 */
private fun Modifier.broadsheetPageFlip(
    pagerState: androidx.compose.foundation.pager.PagerState,
    pageIndex: Int,
    pageCount: Int,
): Modifier = this
    .zIndex((pageCount - pageIndex).toFloat())
    .graphicsLayer {
        val rawOffset = (pagerState.currentPage - pageIndex) + pagerState.currentPageOffsetFraction
        val clamped = rawOffset.coerceIn(-1f, 1f)
        // Pin ONLY the actively turning/revealed sheets on top of each other; once a sheet finishes
        // flipping away (clamped >= 0.995f), leave translationX = 0f so HorizontalPager parks it
        // cleanly off-screen to the left and it NEVER intercepts touch clicks on Pages 2, 3, or 4!
        val parkedOffscreen = clamped >= 0.995f || clamped <= -0.995f
        translationX = if (parkedOffscreen) 0f else size.width * clamped
        alpha = if (clamped >= 0.995f) 0f else 1f
    }
    .drawWithContent {
        val rawOffset = (pagerState.currentPage - pageIndex) + pagerState.currentPageOffsetFraction
        val clamped = rawOffset.coerceIn(-1f, 1f)
        val w = size.width
        val h = size.height

        if (clamped > 0.004f && clamped < 0.995f) {
            // Flexible paper peel progress p in (0..1): bottom corner leads top edge for organic hand-turn curve!
            val p = clamped
            val arch = sin(p * PI).toFloat().coerceIn(0f, 1f)
            val bottomFoldX = (w * (1f - p * 1.12f)).coerceIn(-w * 0.12f, w)
            val topFoldX = (w * (1f - p * 0.92f) + w * 0.10f * arch).coerceIn(0f, w * 1.05f)
            val midFoldX = ((topFoldX + bottomFoldX) * 0.5f + w * 0.055f * arch).coerceIn(0f, w)
            val curlWidth = (w * (0.08f + 0.24f * arch)).coerceAtLeast(18f)

            // 1. Clip visible front of turning sheet strictly to the LEFT of the curved bend spine
            val frontClip = Path().apply {
                moveTo(0f, 0f)
                lineTo(topFoldX, 0f)
                quadraticTo(midFoldX, h * 0.50f, bottomFoldX, h)
                lineTo(0f, h)
                close()
            }
            clipPath(frontClip) {
                this@drawWithContent.drawContent()
                // Subtle shadow right inside the paper bend where the flat sheet begins lifting upward
                val innerShadowLeft = (minOf(topFoldX, bottomFoldX) - curlWidth * 0.55f).coerceAtLeast(0f)
                val innerShadowRight = maxOf(topFoldX, midFoldX).coerceAtLeast(innerShadowLeft + 1f)
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.0f to Color.Transparent,
                        0.65f to Color.Black.copy(alpha = 0.14f * arch),
                        1.0f to Color.Black.copy(alpha = 0.34f * arch),
                        startX = innerShadowLeft,
                        endX = innerShadowRight,
                    ),
                )
            }

            // 2. Soft curved drop shadow cast onto the revealed page underneath to the right of the fold
            val shadowTrail = (curlWidth * 0.85f).coerceAtLeast(20f)
            val castShadow = Path().apply {
                moveTo(topFoldX, 0f)
                lineTo((topFoldX + shadowTrail).coerceAtMost(w), 0f)
                quadraticTo((midFoldX + shadowTrail * 1.15f).coerceAtMost(w), h * 0.50f, (bottomFoldX + shadowTrail).coerceAtMost(w), h)
                lineTo(bottomFoldX, h)
                quadraticTo(midFoldX, h * 0.50f, topFoldX, 0f)
                close()
            }
            drawPath(
                path = castShadow,
                brush = Brush.horizontalGradient(
                    0.0f to Color.Black.copy(alpha = 0.42f * arch),
                    0.45f to Color.Black.copy(alpha = 0.18f * arch),
                    1.0f to Color.Transparent,
                    startX = minOf(topFoldX, bottomFoldX).coerceAtLeast(0f),
                    endX = (maxOf(topFoldX, bottomFoldX) + shadowTrail).coerceAtLeast(1f),
                ),
            )

            // 3. Arched curling pale newsprint backside flap curving smoothly back over the turning sheet!
            val backTopX = (topFoldX - curlWidth * 0.88f).coerceAtLeast(0f)
            val backMidX = (midFoldX - curlWidth * 1.08f).coerceAtLeast(0f)
            val backBotX = (bottomFoldX - curlWidth * 0.94f).coerceAtLeast(0f)
            val curlFlap = Path().apply {
                moveTo(topFoldX, 0f)
                quadraticTo(midFoldX, h * 0.50f, bottomFoldX, h)
                lineTo(backBotX, h)
                quadraticTo(backMidX, h * 0.50f, backTopX, 0f)
                close()
            }
            drawPath(
                path = curlFlap,
                brush = Brush.horizontalGradient(
                    0.00f to Color(0xFFCBB68E).copy(alpha = 0.94f),
                    0.28f to Color(0xFFF6EBD3).copy(alpha = 0.98f),
                    0.62f to Color(0xFFE7D6B5).copy(alpha = 0.97f),
                    0.88f to Color(0xFFBBA379).copy(alpha = 0.96f),
                    1.00f to Color(0xFF7D6644).copy(alpha = 0.90f),
                    startX = minOf(backTopX, backBotX),
                    endX = maxOf(topFoldX, bottomFoldX).coerceAtLeast(minOf(backTopX, backBotX) + 1f),
                ),
            )
            // Crisp hairline crease highlight along the curving fold edge
            val foldLine = Path().apply {
                moveTo(topFoldX, 0f)
                quadraticTo(midFoldX, h * 0.50f, bottomFoldX, h)
            }
            drawPath(
                path = foldLine,
                color = Color(0x883A2A18),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.6f),
            )
        } else {
            drawContent()
        }
    }

@Composable
private fun NewspaperPageBody(
    musicFocus: com.goldenageretro.launcher.hop.MusicFocus?,
    pageIndex: Int,
    totalPages: Int,
    chromeCollapsed: Boolean,
    almanac: YearInReview,
    issue: NewspaperIssueDate,
    editionMode: NewspaperEditionMode,
    wire: NewspaperEditionWireState,
    spotlightFocus: PocketWatchGameFocus?,
    items: List<TemporalGameMatch>,
    isLoadingGames: Boolean,
    favorites: Set<String>,
    selectedPlatform: String?,
    fetchingPlatform: String?,
    onFetchPlatform: (String) -> Unit,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleCatalogFavorite: (String) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    onTurnNextPage: () -> Unit,
    onOpenLink: (AlmanacLink) -> Unit,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val arrivedMonth = issue.month
    when (pageIndex) {
        0 -> NewspaperFrontPage(
            almanac = almanac,
            musicFocus = musicFocus,
            issue = issue,
            totalPages = totalPages,
            editionMode = editionMode,
            chromeCollapsed = chromeCollapsed,
            wire = wire,
            spotlightFocus = spotlightFocus,
            onPlayLocalGame = onPlayLocalGame,
            onToggleLibraryFavorite = onToggleLibraryFavorite,
            onOpenLink = onOpenLink,
            onSelectDetail = onSelectDetail,
        )
        1 -> NewspaperShoppingPage(almanac, chromeCollapsed, onSelectDetail)
        2 -> NewspaperArtsAndMoviesPage(
            almanac, arrivedMonth, wire.monthlyEnt, wire.eraBundle, chromeCollapsed, onSelectDetail,
        )
        else -> NewspaperGamesAndSourcesPage(
            almanac = almanac,
            destLabel = issue.dateline,
            items = items,
            isLoadingGames = isLoadingGames,
            gamePageIndex = (pageIndex - 3).coerceAtLeast(0),
            gamePageCount = newspaperGamePageCount(items.size),
            chromeCollapsed = chromeCollapsed,
            favorites = favorites,
            eraBundle = wire.eraBundle,
            selectedPlatform = selectedPlatform,
            fetchingPlatform = fetchingPlatform,
            dispatch = wire.onlineDispatch,
            onFetchPlatform = onFetchPlatform,
            onPlayLocalGame = onPlayLocalGame,
            onToggleCatalogFavorite = onToggleCatalogFavorite,
            onToggleLibraryFavorite = onToggleLibraryFavorite,
            onTurnNextPage = onTurnNextPage,
            onOpenLink = onOpenLink,
            onSelectDetail = onSelectDetail,
            isSpotlightEdition = spotlightFocus != null,
            hasExactDay = spotlightFocus?.hasExactDay == true,
            arrivedMonth = arrivedMonth,
        )
    }
}

/** This action belongs to the visit, independent of the selected newspaper date or section. */
internal val LocalReturnToHop = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun HopReturnChip(onReturn: () -> Unit) {
    CockpitActionChip(
        label = stringResource(R.string.tm_return_hop),
        desc = stringResource(R.string.tm_a11y_return_hop),
        accent = TimeMachinePalette.AmberGlow,
        onClick = onReturn,
    )
}

@Composable
private fun NewspaperFullPagePill(
    firstPage: Boolean,
    zoomPercent: Int,
    isZoomed: Boolean,
    onToggleZoom: () -> Unit,
    onExpandChrome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val zoomDesc = stringResource(R.string.tm_a11y_np_zoom)
    val menuDesc = stringResource(R.string.tm_a11y_np_menu)
    val backToHop = LocalReturnToHop.current
    val pill = Modifier.clip(RoundedCornerShape(8.dp))
        .background(Color(0xD81B140D))
        .border(1.dp, TimeMachinePalette.BrassBright.copy(alpha = 0.8f), RoundedCornerShape(8.dp))
        .padding(horizontal = 5.dp, vertical = 3.dp)
    val controls: @Composable () -> Unit = {
        if (backToHop != null) HopReturnChip(backToHop)
        if (isZoomed) {
            CockpitActionChip(
                label = "$zoomPercent% ↺",
                desc = zoomDesc,
                accent = TimeMachinePalette.AmberGlow,
                onClick = onToggleZoom,
            )
        }
        CockpitActionChip("☰ MENU", menuDesc, TimeMachinePalette.AmberGlow, onExpandChrome)
    }
    BoxWithConstraints(modifier) {
        // Wide front pages reserve a tall slot beside the engraved year. Inside pages reserve a single row.
        if (firstPage && backToHop != null && !isZoomed && maxWidth >= 724.dp) {
            Column(pill, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                controls()
            }
        } else {
            Row(pill, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                controls()
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.NewspaperCollapsedOverlays(
    currentPage: Int,
    pageCount: Int,
    zoomPercent: Int,
    isZoomed: Boolean,
    onToggleZoom: () -> Unit,
    onExpandChrome: () -> Unit,
    onFlipTo: (Int) -> Unit,
) {
    NewspaperFullPagePill(
        firstPage = currentPage == 0,
        zoomPercent = zoomPercent,
        isZoomed = isZoomed,
        onToggleZoom = onToggleZoom,
        onExpandChrome = onExpandChrome,
        modifier = Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 8.dp),
    )
    if (currentPage > 0) {
        NewspaperCornerTurnChip(
            label = "Pg $currentPage",
            isPrev = true,
            desc = stringResource(R.string.tm_a11y_np_prev),
            onClick = { onFlipTo(currentPage - 1) },
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 8.dp),
        )
    }
    if (currentPage < pageCount - 1) {
        NewspaperCornerTurnChip(
            label = "Pg ${currentPage + 2}",
            isPrev = false,
            desc = stringResource(R.string.tm_a11y_np_next),
            onClick = { onFlipTo(currentPage + 1) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun NewspaperCornerTurnChip(
    label: String,
    isPrev: Boolean,
    desc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val arrowBmp = rememberTimeMachineSprite(
        if (isPrev) TimeMachineAssetKeys.NP_CARD_ARROW_LEFT else TimeMachineAssetKeys.NP_CARD_ARROW_RIGHT,
    )
    val borderColor = if (focused) NewsprintPalette.FocusOutline else NewsprintPalette.RuleDark
    Row(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (focused) NewsprintPalette.PaperCard else NewsprintPalette.PaperBase.copy(alpha = 0.94f))
            .border(width = if (focused) 1.8.dp else 1.2.dp, color = borderColor, shape = RoundedCornerShape(4.dp))
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (isPrev) {
            if (arrowBmp != null) {
                Image(arrowBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(12.dp))
            } else {
                BasicText("◀", style = TextStyle(color = NewsprintPalette.InkBlack, fontSize = 10.sp))
            }
        }
        BasicText(
            text = label,
            style = TextStyle(
                color = NewsprintPalette.InkBlack,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 11.sp,
                letterSpacing = 0.4.sp,
            ),
            maxLines = 1,
        )
        if (!isPrev) {
            if (arrowBmp != null) {
                Image(arrowBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(12.dp))
            } else {
                BasicText("▶", style = TextStyle(color = NewsprintPalette.InkBlack, fontSize = 10.sp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewspaperSectionBar(
    currentPage: Int,
    totalPages: Int,
    editionMode: NewspaperEditionMode,
    isSpotlightEdition: Boolean = false,
    zoomPercent: Int,
    isZoomed: Boolean,
    onToggleZoom: () -> Unit,
    onSelectPage: (Int) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToggleMode: () -> Unit,
) {
    val zoomDesc = stringResource(R.string.tm_a11y_np_zoom)
    val editionDesc = stringResource(R.string.tm_a11y_np_edition)
    val prevDesc = stringResource(R.string.tm_a11y_np_prev)
    val nextDesc = stringResource(R.string.tm_a11y_np_next)
    val badgeKey = if (editionMode == NewspaperEditionMode.POINT_IN_TIME) {
        TimeMachineAssetKeys.NP_BADGE_PIT
    } else {
        TimeMachineAssetKeys.NP_BADGE_YIR
    }
    val badgeBmp = rememberTimeMachineSprite(badgeKey)
    val compactLabels = remember { listOf("1. Front", "2. Shop", "3. Arts", "4. Games") }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF241B12))
            .border(1.dp, TimeMachinePalette.BrassMid.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        val wide = maxWidth >= 680.dp
        val controlsRow: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                CockpitActionChip(
                    label = if (isZoomed) "$zoomPercent% ↺" else "ZOOM",
                    desc = zoomDesc,
                    accent = if (isZoomed) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassMid,
                    onClick = onToggleZoom,
                )
                if (!isSpotlightEdition && badgeBmp != null) {
                    Image(
                        bitmap = badgeBmp,
                        contentDescription = editionDesc,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.height(22.dp).clickable(onClick = onToggleMode),
                    )
                }
                val prevAccent = if (currentPage > 0) {
                    TimeMachinePalette.BrassBright
                } else {
                    TimeMachinePalette.BrassDeep
                }
                val nextAccent = if (currentPage < totalPages - 1) {
                    TimeMachinePalette.BrassBright
                } else {
                    TimeMachinePalette.BrassDeep
                }
                CockpitActionChip("◀", prevDesc, prevAccent, onPrev)
                BasicText(
                    text = "PG ${currentPage + 1}/$totalPages",
                    style = TextStyle(
                        color = TimeMachinePalette.Parchment,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                    ),
                    maxLines = 1,
                )
                CockpitActionChip("▶", nextDesc, nextAccent, onNext)
            }
        }
        if (wide) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NEWSPAPER_SECTIONS.forEachIndexed { idx, label ->
                        val active = if (idx == 3) currentPage >= 3 else idx == currentPage
                        val secDesc = stringResource(R.string.tm_a11y_np_section, label)
                        CockpitActionChip(
                            label = "${idx + 1}. $label",
                            desc = secDesc,
                            accent = if (active) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassMid,
                        ) { onSelectPage(idx) }
                    }
                }
                controlsRow()
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    NEWSPAPER_SECTIONS.forEachIndexed { idx, label ->
                        val active = if (idx == 3) currentPage >= 3 else idx == currentPage
                        val secDesc = stringResource(R.string.tm_a11y_np_section, label)
                        CockpitActionChip(
                            label = compactLabels.getOrElse(idx) { "${idx + 1}. $label" },
                            desc = secDesc,
                            accent = if (active) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassMid,
                        ) { onSelectPage(idx) }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    controlsRow()
                }
            }
        }
    }
}

/** The committed destination determines the issue. Hidden month and day dials never supply missing dates. */
internal data class NewspaperIssueDate(val date: TemporalDate, val precision: TemporalPrecision) {
    val month = date.month.takeIf { precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY }
    val day = date.day.takeIf { precision == TemporalPrecision.DAY }
    val dateline = date.format(precision)
    val title = when (precision) {
        TemporalPrecision.YEAR -> "Year in Review"
        TemporalPrecision.MONTH -> "Month in Review"
        TemporalPrecision.DAY -> "Day in Review"
        TemporalPrecision.DECADE -> "Decade in Review"
    }
    val editionLabel: String get() {
        val monthName = month?.let { TimeMachineAlmanac.FULL_MONTH_NAMES[it - 1].uppercase() }
        return when (precision) {
            TemporalPrecision.YEAR -> "${date.year} ANNUAL EDITION"
            TemporalPrecision.MONTH -> "$monthName ${date.year} EDITION"
            TemporalPrecision.DAY -> "$monthName $day, ${date.year} DAILY EDITION"
            TemporalPrecision.DECADE -> "$dateline DECADE EDITION"
        }
    }
}

@Composable
private fun ReviewTitle(bitmap: ImageBitmap?, issue: NewspaperIssueDate, modifier: Modifier, compact: Boolean) {
    val height = if (compact) 94.5.dp else 112.dp
    if (bitmap != null && issue.precision == TemporalPrecision.YEAR) {
        NewsprintInkSprite(bitmap, modifier.height(height))
        return
    }
    val style = TextStyle(
        color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black,
        fontSize = if (compact) 22.sp else 26.sp, textAlign = TextAlign.Center,
    )
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (bitmap != null) {
            NewsprintInkSprite(bitmap, Modifier.fillMaxWidth().height(height * 0.415f), srcBottomFraction = 0.415f)
        } else {
            BasicText("GoldenAge Retro", style = style)
        }
        BasicText(issue.title, style = style)
        if (bitmap != null) {
            NewsprintInkSprite(bitmap, Modifier.fillMaxWidth().height(height * 0.22f), srcTopFraction = 0.78f)
        }
    }
}

@Composable
private fun FrontPageMasthead(
    almanac: YearInReview,
    issue: NewspaperIssueDate,
    totalPages: Int,
    editionMode: NewspaperEditionMode,
    compact: Boolean,
    chromeCollapsed: Boolean,
) {
    val mastheadBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_MASTHEAD_LARGE)
    val bannerBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_BANNER_SPECIAL)
    val printScale = 1.75f
    val destLabel = issue.dateline
    val modeTag = if (editionMode == NewspaperEditionMode.POINT_IN_TIME) "POINT IN TIME" else issue.title.uppercase()

    if (compact) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = if (chromeCollapsed) 34.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ReviewTitle(mastheadBmp, issue, Modifier.fillMaxWidth(), compact = true)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (bannerBmp != null) {
                    val aspect = (bannerBmp.width.toFloat() / bannerBmp.height.coerceAtLeast(1).toFloat())
                        .coerceIn(2.0f, 3.6f)
                    val height = 26.dp * printScale
                    NewsprintInkSprite(bannerBmp, Modifier.weight(1f, fill = false).size(width = height * aspect, height = height))
                }
                EngravedYearNumerals(year = almanac.year, digitHeight = 28.dp)
            }
        }
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(end = if (chromeCollapsed) 92.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (bannerBmp != null) {
                val aspect = (bannerBmp.width.toFloat() / bannerBmp.height.coerceAtLeast(1).toFloat())
                    .coerceIn(2.0f, 3.6f)
                val height = 36.dp * printScale
                NewsprintInkSprite(bannerBmp, Modifier.size(width = height * aspect, height = height))
            }
            ReviewTitle(mastheadBmp, issue, Modifier.weight(1f).padding(horizontal = 10.dp), compact = false)
            EngravedYearNumerals(year = almanac.year, digitHeight = 38.dp)
        }
    }
    Box(Modifier.fillMaxWidth().height(1.5.dp).background(NewsprintPalette.InkBlack))
    if (compact) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = "${destLabel.uppercase()} · ${almanac.eraTag}",
                style = TextStyle(
                    color = NewsprintPalette.StampCrimson,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 9.5.sp,
                    letterSpacing = 0.5.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            BasicText(
                text = "$totalPages PGS · $modeTag",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 8.5.sp,
                ),
                maxLines = 1,
            )
        }
    } else {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = "VOLUME ${almanac.year} — GOLDENAGE RETRO ARCHIVE",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.5.sp,
                ),
                maxLines = 1,
            )
            BasicText(
                text = "${destLabel.uppercase()}  ·  ${almanac.eraTag}",
                style = TextStyle(
                    color = NewsprintPalette.StampCrimson,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 10.sp,
                    letterSpacing = 0.8.sp,
                ),
                maxLines = 1,
            )
            BasicText(
                text = "$totalPages PAGES — $modeTag",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.5.sp,
                ),
                maxLines = 1,
            )
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(NewsprintPalette.InkBlack))
}

/** PAGE 1 — AUTHENTIC CLASSIC BROADSHEET FRONT PAGE (Gaming-first center focus, World News & Calendar left rail). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewspaperFrontPage(
    almanac: YearInReview,
    musicFocus: com.goldenageretro.launcher.hop.MusicFocus?,
    issue: NewspaperIssueDate,
    totalPages: Int,
    editionMode: NewspaperEditionMode,
    chromeCollapsed: Boolean,
    wire: NewspaperEditionWireState,
    spotlightFocus: PocketWatchGameFocus?,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    onOpenLink: (AlmanacLink) -> Unit,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val arrivedMonth = issue.month
    val eraShowcase = remember(almanac.year) { NewspaperConsoleArt.eraShowcaseForYear(almanac.year) }
    val leftHardwareBmp = rememberTimeMachineSprite(eraShowcase.leftAsset)
    val rightHardwareBmp = rememberTimeMachineSprite(eraShowcase.rightAsset)
    val sealBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_SEAL_ARCHIVE)
    val openDesc = stringResource(R.string.tm_a11y_open_link)
    val monthName = arrivedMonth?.let { TimeMachineAlmanac.FULL_MONTH_NAMES[it.coerceIn(1, 12) - 1] }
    val periodLabel = monthName ?: "${almanac.year} Annual"
    val highlightDay = issue.day
    val section = if (spotlightFocus != null) "POCKET WATCH FEATURE" else "GAMING FRONT PAGE"
    val editionBanner = "${issue.editionLabel} · $section"
    val allMonthEvents = wire.monthlyDispatch?.events.orEmpty()

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 540.dp
        val hPad = if (compact) 14.dp else 22.dp
        val feature = musicFocus?.takeIf { it.destination.year == almanac.year && spotlightFocus == null }
        // Stack the ribbon and year below the title before the Menu reservation crowds the larger lettering.
        val stacked = compact || maxWidth - hPad * 2 - (if (chromeCollapsed) 92.dp else 0.dp) < 580.dp
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = hPad, end = hPad, top = 12.dp, bottom = 54.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FrontPageMasthead(almanac, issue, totalPages, editionMode, stacked, chromeCollapsed)

            val world: @Composable () -> Unit = {
                FrontPageWorldNewsLeftRail(
                    almanac, arrivedMonth, highlightDay, periodLabel, allMonthEvents, wire.monthlyDispatch,
                    wire.dailyWireResult, wire.loadingMonthWire, spotlightFocus != null, openDesc, onSelectDetail,
                    Modifier.fillMaxWidth(),
                )
            }
            val headline: @Composable (Boolean) -> Unit = { narrow ->
                FrontPageLeadHeadlineBlock(
                    almanac, editionBanner, narrow, leftHardwareBmp, rightHardwareBmp, eraShowcase.caption, sealBmp,
                )
            }
            val gaming: @Composable () -> Unit = {
                FrontPageGamingCenterColumn(almanac, wire.onlineDispatch, openDesc, onSelectDetail, Modifier.fillMaxWidth())
            }
            val culture: @Composable () -> Unit = {
                FrontPageGamingRightColumn(
                    almanac, periodLabel, wire.monthlyEnt, onSelectDetail, Modifier.fillMaxWidth(),
                    musicFirst = spotlightFocus != null,
                )
            }
            if (feature != null || spotlightFocus != null) {
                val gameFeature = spotlightFocus != null
                SpotlightColumns(
                    stacked = this@BoxWithConstraints.maxWidth - hPad * 2 < 640.dp,
                    left = {
                        if (gameFeature) culture() else {
                            headline(true)
                            gaming()
                        }
                    },
                    center = {
                        if (spotlightFocus != null) {
                            FrontPagePocketWatchSpotlightColumn(
                                focus = spotlightFocus,
                                almanac = almanac,
                                coverBitmap = wire.spotlightCoverBmp,
                                onlineProfile = wire.spotlightProfile,
                                loadingProfile = wire.loadingSpotlightProfile,
                                openDesc = openDesc,
                                onPlayLocalGame = onPlayLocalGame,
                                onToggleLibraryFavorite = onToggleLibraryFavorite,
                                onOpenLink = onOpenLink,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            DoubleInkRule()
                            headline(true)
                            gaming()
                        } else if (feature != null) {
                            FrontPageMusicFeature(feature, compact)
                            DoubleInkRule()
                            culture()
                        }
                    },
                    right = world,
                )
            } else {
                val lead: @Composable () -> Unit = {
                    headline(compact)
                    Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1.06f).widthIn(min = 180.dp)) { gaming() }
                        Column(Modifier.weight(0.94f).widthIn(min = 175.dp)) { culture() }
                    }
                }
                if (compact) {
                    lead()
                    DoubleInkRule()
                    world()
                } else {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(0.78f).widthIn(min = 195.dp)) { world() }
                        Column(Modifier.weight(1.65f).widthIn(min = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) { lead() }
                    }
                }
            }
        }
    }
}

/** Keep the requested story geometrically centered. On narrow panels it becomes the first story. */
@Composable
private fun SpotlightColumns(
    stacked: Boolean,
    left: @Composable () -> Unit,
    center: @Composable () -> Unit,
    right: @Composable () -> Unit,
) {
    val gap = Arrangement.spacedBy(8.dp)
    if (stacked) {
        center()
        DoubleInkRule()
        left()
        DoubleInkRule()
        right()
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(15.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = gap) { left() }
            Column(Modifier.weight(1.55f), verticalArrangement = gap) { center() }
            Column(Modifier.weight(1f), verticalArrangement = gap) { right() }
        }
    }
}

@Composable
private fun FrontPageMusicFeature(focus: com.goldenageretro.launcher.hop.MusicFocus, compact: Boolean) {
    val song = focus.song
    val style = TextStyle(
        color = NewsprintPalette.InkBody, fontFamily = FontFamily.Serif, fontSize = 13.sp, lineHeight = 16.sp,
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText("MUSIC EDITION  ·  POCKET WATCH FEATURE", style = style.copy(
            color = NewsprintPalette.StampCrimson, fontSize = 9.5.sp, letterSpacing = 0.8.sp, fontWeight = FontWeight.Black,
        ))
        BasicText(song.artist.ifBlank { "Artist unknown" }, style = style.copy(
            color = NewsprintPalette.InkBlack, fontSize = if (compact) 19.sp else 20.sp, lineHeight = 24.sp,
            fontWeight = FontWeight.Black,
        ))
        BasicText(listOf(song.title, song.album).filter(String::isNotBlank).distinct().joinToString("  /  "),
            style = style.copy(fontWeight = FontWeight.Bold))
        Box(Modifier.fillMaxWidth(0.65f).height(1.dp).background(NewsprintPalette.RuleDark))
        val credit = style.copy(color = NewsprintPalette.InkMuted, fontSize = 10.sp, lineHeight = 13.sp, fontStyle = FontStyle.Italic)
        for (entry in focus.timeline) {
            BasicText("${entry.year}  ·  ${entry.text}", style = style.copy(fontSize = 12.sp, lineHeight = 16.sp))
            BasicText(entry.source, style = credit)
        }
        if (focus.timeline.isEmpty()) {
            BasicText("No verified artist history in this edition.", style = credit)
        }
        Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
        BasicText("${focus.destinationKind}  ·  ${focus.destination.label}  ·  ${focus.source}",
            style = style.copy(color = NewsprintPalette.InkMuted))
        if (focus.editionDate != null && focus.albumDate != null && focus.editionDate != focus.albumDate) {
            BasicText("This edition  ·  ${focus.editionDate.label}", style = style)
        }
        if (focus.destinationKind != "Single") BasicText(focus.singleDate?.let { "Single release  ·  ${it.label}  ·  MusicBrainz archive" }
            ?: "Separate single release date unconfirmed.", style = style)
        val albums = song.localAlbums.filterNot { it.equals(song.album, ignoreCase = true) }
        if (albums.isNotEmpty()) BasicText("On your shelf today  ·  " + albums.joinToString("  /  "), style = style)
    }
}

@Composable
private fun FrontPageLeadHeadlineBlock(
    almanac: YearInReview,
    editionBanner: String,
    compact: Boolean,
    leftHardwareBmp: androidx.compose.ui.graphics.ImageBitmap?,
    rightHardwareBmp: androidx.compose.ui.graphics.ImageBitmap?,
    hardwareCaption: String,
    sealBmp: androidx.compose.ui.graphics.ImageBitmap?,
) {
    val artBox: @Composable () -> Unit = {
        Column(
            Modifier
                .border(1.dp, NewsprintPalette.RuleDark)
                .background(NewsprintPalette.InkWash)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val imgSz = if (compact) 46.dp else 56.dp
                if (leftHardwareBmp != null) {
                    NewsprintInkSprite(leftHardwareBmp, Modifier.size(imgSz))
                }
                if (rightHardwareBmp != null) {
                    NewsprintInkSprite(rightHardwareBmp, Modifier.size(imgSz))
                }
            }
            BasicText(
                text = hardwareCaption,
                style = TextStyle(
                    color = NewsprintPalette.InkMuted,
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    fontSize = 8.5.sp,
                ),
            )
        }
    }
    val headlineCol: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                text = editionBanner,
                style = TextStyle(
                    color = NewsprintPalette.StampCrimson,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 9.5.sp,
                    letterSpacing = 0.8.sp,
                ),
            )
            BasicText(
                text = almanac.headline,
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = if (compact) 19.sp else 20.sp,
                    lineHeight = if (compact) 23.sp else 24.sp,
                ),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicText(
                    text = "By THE GOLDENAGE RETRO GAMING DESK",
                    style = TextStyle(
                        color = NewsprintPalette.InkMuted,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        letterSpacing = 0.5.sp,
                    ),
                )
                if (sealBmp != null) {
                    NewsprintInkSprite(sealBmp, Modifier.size(24.dp))
                }
            }
        }
    }
    if (compact) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            headlineCol(Modifier.fillMaxWidth())
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { artBox() }
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            artBox()
            headlineCol(Modifier.weight(1f))
        }
    }
}

@Composable
private fun FrontPageWorldNewsLeftRail(
    almanac: YearInReview,
    arrivedMonth: Int?,
    highlightDay: Int?,
    periodLabel: String,
    events: List<String>,
    monthlyDispatch: MonthlyHistoryDispatch?,
    dailyWireResult: DailyWireResult,
    loadingMonthWire: Boolean,
    hasSpotlight: Boolean,
    openDesc: String,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
    modifier: Modifier = Modifier,
) {
    val exactDayDispatch = dailyWireResult.dispatch
    val monthName = arrivedMonth?.let { TimeMachineAlmanac.FULL_MONTH_NAMES[it.coerceIn(1, 12) - 1] }
    val partition = remember(almanac.year, arrivedMonth, highlightDay, monthName, dailyWireResult, events) {
        partitionDailyAndMonthlyNews(
            year = almanac.year,
            month = arrivedMonth,
            day = highlightDay,
            monthName = monthName,
            onThisDayEvents = exactDayDispatch?.events.orEmpty(),
            monthlyEvents = events,
            dailyWireStatus = dailyWireResult.status,
        )
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (arrivedMonth != null) {
            VintageMonthlyCalendarCard(
                year = almanac.year,
                month = arrivedMonth,
                highlightDay = highlightDay,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
        }
        if (partition.exactDayHeading != null) {
            BasicText(
                text = partition.exactDayHeading,
                style = TextStyle(
                    color = NewsprintPalette.StampCrimson,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 13.sp,
                    lineHeight = 16.5.sp,
                ),
            )
            Box(Modifier.fillMaxWidth(0.55f).height(1.dp).background(NewsprintPalette.StampCrimson))
            when {
                partition.exactDayEvents.isNotEmpty() -> {
                    val daySourceName = exactDayDispatch?.sourceName
                        ?: monthlyDispatch?.sourceName
                        ?: "Wikipedia (${periodLabel} ${almanac.year})"
                    val daySourceUrl = exactDayDispatch?.sourceUrl
                        ?: monthlyDispatch?.sourceUrl
                        ?: "https://en.wikipedia.org/wiki/${almanac.year}"
                    val syntheticDispatch = MonthlyHistoryDispatch(
                        year = almanac.year,
                        month = arrivedMonth ?: 1,
                        monthName = periodLabel,
                        leadHeadline = partition.exactDayHeading,
                        events = partition.exactDayEvents,
                        sourceName = daySourceName,
                        sourceUrl = daySourceUrl,
                        fromCache = exactDayDispatch?.fromCache ?: monthlyDispatch?.fromCache ?: true,
                    )
                    MonthlyNewsBulletList(
                        events = partition.exactDayEvents.take(5),
                        monthName = periodLabel,
                        year = almanac.year,
                        monthlyDispatch = syntheticDispatch,
                        onSelectDetail = onSelectDetail,
                    )
                }
                dailyWireResult.status == DailyWireStatus.LOADING -> {
                    BasicText(
                        text = "Checking $periodLabel $highlightDay, ${almanac.year} daily wire…",
                        style = TextStyle(
                            color = NewsprintPalette.InkMuted,
                            fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic,
                            fontSize = 10.8.sp,
                        ),
                    )
                }
                partition.exactDayEmptyNote != null -> {
                    BasicText(
                        text = partition.exactDayEmptyNote,
                        style = TextStyle(
                            color = NewsprintPalette.InkMuted,
                            fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                        ),
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
        }
        BasicText(
            text = partition.monthlyHeading,
            style = TextStyle(
                color = NewsprintPalette.InkBlack,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 13.sp,
                lineHeight = 16.5.sp,
            ),
        )
        Box(Modifier.fillMaxWidth(0.55f).height(1.dp).background(NewsprintPalette.RuleDark))
        when {
            arrivedMonth != null && monthlyDispatch != null && partition.monthlyRoundupEvents.isNotEmpty() -> {
                val limit = if (partition.exactDayEvents.isNotEmpty()) 5 else 8
                MonthlyNewsBulletList(
                    events = partition.monthlyRoundupEvents.take(limit),
                    monthName = periodLabel,
                    year = almanac.year,
                    monthlyDispatch = monthlyDispatch,
                    onSelectDetail = onSelectDetail,
                )
                InteractiveNewsChip(
                    label = "Read $periodLabel ${almanac.year} Archive ↗",
                    subtitle = monthlyDispatch.sourceName,
                    desc = openDesc,
                ) {
                    onSelectDetail(
                        NewspaperClippingDetail(
                            category = "MONTHLY ARCHIVE · ${periodLabel.uppercase()} ${almanac.year}",
                            title = "$periodLabel ${almanac.year} Historical Events",
                            summary = monthlyDispatch.events.joinToString("\n\n"),
                            provenance = "Source: ${monthlyDispatch.sourceName} (${monthlyDispatch.sourceUrl})",
                            actions = listOf(
                                AlmanacLink(
                                    "Open Wikipedia ($periodLabel ${almanac.year})",
                                    "Verified Reference",
                                    monthlyDispatch.sourceUrl,
                                ),
                            ),
                        ),
                    )
                }
            }
            arrivedMonth != null && loadingMonthWire -> {
                BasicText(
                    text = "Receiving $periodLabel ${almanac.year} wire dispatch…",
                    style = TextStyle(
                        color = NewsprintPalette.InkMuted,
                        fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic,
                        fontSize = 11.sp,
                    ),
                )
            }
            else -> {
                FrontPageYearAlmanacLeftColumn(almanac = almanac, hasSpotlight = hasSpotlight)
            }
        }
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(NewsprintPalette.RuleLight))
        BasicText(
            text = "    See Page 2 for ${almanac.year} console prices, gas, pizza, comics & circulars, " +
                "and Page 4+ for playable titles.",
            style = TextStyle(
                color = NewsprintPalette.InkMuted,
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                fontSize = 10.5.sp,
                lineHeight = 14.5.sp,
            ),
        )
    }
}

@Composable
private fun FrontPageYearAlmanacLeftColumn(
    almanac: YearInReview,
    hasSpotlight: Boolean,
) {
    val priceRows = remember(almanac.prices) {
        listOf(
            "Gas (Gal)" to almanac.prices.gasGallon,
            "Movie Ticket" to almanac.prices.movieTicket,
            "New Game" to almanac.prices.newGame,
            "Pizza" to almanac.prices.pizza,
            "Comic Book" to almanac.prices.comic,
            "Album / LP" to almanac.prices.album,
            "Arcade Play" to almanac.prices.arcadePlay,
        ).filter { it.second.isNotBlank() && it.second != "—" }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (hasSpotlight) {
            if (almanac.industryOut.isNotBlank()) {
                BasicText(
                    text = "    ${almanac.industryOut}",
                    style = TextStyle(
                        color = NewsprintPalette.InkBody,
                        fontFamily = FontFamily.Serif,
                        fontSize = 11.sp,
                        lineHeight = 15.5.sp,
                    ),
                )
            }
            if (almanac.industryUpcoming.isNotBlank()) {
                BasicText(
                    text = "ON THE HORIZON",
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 9.5.sp,
                        letterSpacing = 0.7.sp,
                    ),
                )
                BasicText(
                    text = "    ${almanac.industryUpcoming}",
                    style = TextStyle(
                        color = NewsprintPalette.InkBody,
                        fontFamily = FontFamily.Serif,
                        fontSize = 10.8.sp,
                        lineHeight = 15.sp,
                    ),
                )
            }
        } else if (almanac.eraTag.isNotBlank()) {
            BasicText(
                text = almanac.eraTag.uppercase(),
                style = TextStyle(
                    color = NewsprintPalette.StampCrimson,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 9.5.sp,
                    letterSpacing = 0.7.sp,
                ),
            )
            if (almanac.musicVibe.isNotBlank()) {
                BasicText(
                    text = "    ${almanac.musicVibe}",
                    style = TextStyle(
                        color = NewsprintPalette.InkBody,
                        fontFamily = FontFamily.Serif,
                        fontSize = 10.8.sp,
                        lineHeight = 15.2.sp,
                    ),
                )
            }
        }
        if (priceRows.isNotEmpty()) {
            if (hasSpotlight || almanac.eraTag.isNotBlank()) {
                Box(Modifier.fillMaxWidth().height(0.6.dp).background(NewsprintPalette.RuleLight))
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(0.8.dp, NewsprintPalette.RuleDark)
                    .background(NewsprintPalette.InkWash)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                BasicText(
                    text = "${almanac.year} PRICES AT A GLANCE",
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 9.2.sp,
                        letterSpacing = 0.6.sp,
                    ),
                )
                priceRows.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        BasicText(
                            text = label,
                            style = TextStyle(
                                color = NewsprintPalette.InkMuted,
                                fontFamily = FontFamily.Serif,
                                fontSize = 10.sp,
                            ),
                        )
                        BasicText(
                            text = value,
                            style = TextStyle(
                                color = NewsprintPalette.InkBlack,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FrontPageGamingCenterColumn(
    almanac: YearInReview,
    dispatch: OnlineYearDispatch?,
    openDesc: String,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        BasicText(
            text = "Era Spotlight — ${almanac.eraTag}",
            style = TextStyle(
                color = NewsprintPalette.InkBlack,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 13.5.sp,
            ),
        )
        Box(Modifier.fillMaxWidth(0.55f).height(1.dp).background(NewsprintPalette.RuleDark))
        BasicText(
            text = "    ${almanac.industryOut}",
            style = TextStyle(
                color = NewsprintPalette.InkBody,
                fontFamily = FontFamily.Serif,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            ),
        )
        if (almanac.industryUpcoming.isNotBlank()) {
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
            BasicText(
                text = "Coming Soon To Living Rooms",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 13.sp,
                ),
            )
            Box(Modifier.fillMaxWidth(0.45f).height(1.dp).background(NewsprintPalette.RuleDark))
            BasicText(
                text = "    ${almanac.industryUpcoming}",
                style = TextStyle(
                    color = NewsprintPalette.InkBody,
                    fontFamily = FontFamily.Serif,
                    fontSize = 11.3.sp,
                    lineHeight = 15.8.sp,
                ),
            )
        }
        if (dispatch != null) {
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
            BasicText(
                text = "Gaming History Wire — ${almanac.year}",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 12.5.sp,
                ),
            )
            BasicText(
                text = "    ${dispatch.summary}",
                style = TextStyle(
                    color = NewsprintPalette.InkBody,
                    fontFamily = FontFamily.Serif,
                    fontSize = 11.2.sp,
                    lineHeight = 15.5.sp,
                ),
            )
            InteractiveNewsChip("Read ${almanac.year} in Video Games ↗", dispatch.sourceName, openDesc) {
                onSelectDetail(
                    NewspaperClippingDetail(
                        category = "GAMING HISTORY · ${almanac.year}",
                        title = "${almanac.year} in Video Games",
                        summary = dispatch.summary,
                        provenance = "Source: ${dispatch.sourceName} (${dispatch.sourceUrl})",
                        actions = listOf(
                            AlmanacLink("Open Wikipedia Article", "Verified Reference", dispatch.sourceUrl),
                        ),
                    ),
                )
            }
        }
    }
}

@Composable
private fun FrontPageGamingRightColumn(
    almanac: YearInReview,
    monthName: String,
    monthlyEnt: MonthlyEntertainmentDispatch?,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
    modifier: Modifier = Modifier,
    musicFirst: Boolean = false,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (musicFirst) FrontPageEntertainmentBriefs(almanac, monthName, monthlyEnt, onSelectDetail)
        if (almanac.popularSystems.isNotEmpty()) {
            BasicText(
                text = "Systems Defining ${almanac.year}",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 13.sp,
                ),
            )
            Box(Modifier.fillMaxWidth(0.55f).height(1.dp).background(NewsprintPalette.RuleDark))
            almanac.popularSystems.forEach { sys ->
                BasicText(
                    text = "• ${sys.name} — Explore hardware history & catalog ▸",
                    style = TextStyle(
                        color = NewsprintPalette.InkBody,
                        fontFamily = FontFamily.Serif,
                        fontSize = 11.3.sp,
                        lineHeight = 15.6.sp,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectDetail(TimeMachineAlmanac.detailForSystem(sys, almanac.year)) }
                        .padding(vertical = 1.dp),
                )
            }
        }
        if (!musicFirst) FrontPageEntertainmentBriefs(almanac, monthName, monthlyEnt, onSelectDetail)
    }
}

@Composable
private fun MonthlyNewsBulletList(
    events: List<String>,
    monthName: String,
    year: Int,
    monthlyDispatch: MonthlyHistoryDispatch,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    events.forEachIndexed { idx, line ->
        val datePart = line.substringBefore(" — ", "")
        val bodyPart = if (datePart.isNotEmpty() && line.contains(" — ")) line.substringAfter(" — ") else line
        Column(
            Modifier
                .fillMaxWidth()
                .clickable {
                    onSelectDetail(
                        NewspaperClippingDetail(
                            category = "WORLD NEWS · ${monthName.uppercase()} $year",
                            title = if (datePart.isNotEmpty()) "$datePart, $year" else "$monthName $year",
                            summary = bodyPart,
                            provenance = "Source: ${monthlyDispatch.sourceName} (${monthlyDispatch.sourceUrl})",
                            actions = listOf(
                                AlmanacLink("Read $monthName $year on Wikipedia", "Full Historical Timeline", monthlyDispatch.sourceUrl),
                            ),
                        ),
                    )
                }
                .padding(vertical = 1.dp),
        ) {
            BasicText(
                text = if (datePart.isNotEmpty()) "• $datePart — $bodyPart" else "• $bodyPart",
                style = TextStyle(color = NewsprintPalette.InkBody, fontFamily = FontFamily.Serif, fontSize = 11.3.sp, lineHeight = 15.5.sp),
            )
        }
        if (idx < events.lastIndex) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(NewsprintPalette.RuleLight.copy(alpha = 0.55f)))
        }
    }
}

@Composable
private fun FrontPageEntertainmentBriefs(
    almanac: YearInReview,
    monthName: String,
    monthlyEnt: MonthlyEntertainmentDispatch?,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val monthMovies = monthlyEnt?.movies.orEmpty()
    val monthSongs = monthlyEnt?.songs.orEmpty()
    val displayMovies = monthMovies.ifEmpty { almanac.boxOfficeMovies }
    val displaySongs = monthSongs.ifEmpty { almanac.hitSongs }

    if (displaySongs.isNotEmpty()) {
        val crateTracks = rememberCachedHopCrateTracks()
        val openHopWithDeck = com.goldenageretro.launcher.hop.LocalOpenHopWithDeck.current
        val openHopFallback = com.goldenageretro.launcher.hop.LocalOpenHopForTrack.current
        Box(Modifier.fillMaxWidth().height(0.7.dp).background(NewsprintPalette.RuleLight))
        BasicText(
            text = if (monthSongs.isNotEmpty()) "Billboard #1 Hits ($monthName ${almanac.year})" else "On The Radio (${almanac.year})",
            style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 12.5.sp),
        )
        displaySongs.take(4).forEach { song ->
            val localMatch = rememberDiscoverSongMatch(crateTracks, song, almanac.year)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BasicText(
                    text = "♪ $song  ▸",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = NewsprintPalette.InkBody, fontFamily = FontFamily.Serif, fontSize = 11.2.sp, lineHeight = 15.5.sp),
                    modifier = Modifier.weight(1f).clickable { onSelectDetail(TimeMachineAlmanac.detailForSong(song, almanac.year)) },
                )
                if (localMatch != null && (openHopWithDeck != null || openHopFallback != null)) {
                    DiscoverInlinePlayTag(localMatch) { verifiedTrack ->
                        if (openHopWithDeck != null) openHopWithDeck(verifiedTrack, localMatch.deckMode)
                        else openHopFallback?.invoke(verifiedTrack)
                    }
                }
            }
        }
    }
    if (displayMovies.isNotEmpty()) {
        Box(Modifier.fillMaxWidth().height(0.7.dp).background(NewsprintPalette.RuleLight))
        BasicText(
            text = if (monthMovies.isNotEmpty()) "#1 In Theaters ($monthName ${almanac.year})" else "At Theaters (${almanac.year})",
            style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 12.5.sp),
        )
        displayMovies.take(4).forEachIndexed { idx, movie ->
            BasicText(
                text = "${idx + 1}. $movie  ▸",
                style = TextStyle(color = NewsprintPalette.InkBody, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 11.2.sp, lineHeight = 15.5.sp),
                modifier = Modifier.fillMaxWidth().clickable { onSelectDetail(TimeMachineAlmanac.detailForMovie(movie, almanac.year)) }.padding(vertical = 1.dp),
            )
        }
    }
}

/** PAGE 2 — RETRO SHOPPING CIRCULAR: SYSTEMS & COMMON PRICES PRINTED DIRECTLY INTO THE NEWSPRINT. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewspaperShoppingPage(
    almanac: YearInReview,
    chromeCollapsed: Boolean,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val starburstBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_TAG_STARBURST)
    val bannerBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_BANNER_GAZETTE)
    val openDesc = stringResource(R.string.tm_a11y_open_link)

    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = if (chromeCollapsed) 38.dp else 12.dp, bottom = 54.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                BasicText(
                    text = "SECTION B · RETRO SHOPPING CIRCULAR & COMMON PRICES",
                    style = TextStyle(color = NewsprintPalette.StampCrimson, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 10.5.sp, letterSpacing = 1.2.sp),
                )
                BasicText(
                    text = "Gaming Systems & Everyday Prices in ${almanac.year} (Tap Any Price Tag)",
                    style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 17.sp),
                )
            }
            if (bannerBmp != null) Image(bannerBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.height(30.dp))
        }
        DoubleInkRule()

        if (almanac.popularSystems.isNotEmpty()) {
            BasicText(
                text = "HOT GAMING SYSTEMS & ORIGINAL RETAIL PRICES",
                style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 11.sp, letterSpacing = 0.9.sp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                almanac.popularSystems.forEach { sys ->
                    var focused by remember { mutableStateOf(false) }
                    val sysAsset = remember(sys.name) { NewspaperConsoleArt.assetPathForSystemName(sys.name) }
                    val sysBmp = rememberTimeMachineSprite(sysAsset)
                    Row(
                        Modifier
                            .background(if (focused) NewsprintPalette.InkWashWarm else NewsprintPalette.InkWash)
                            .border(
                                width = if (focused) 2.dp else 1.2.dp,
                                color = if (focused) NewsprintPalette.FocusOutline else NewsprintPalette.RuleDark,
                            )
                            .onFocusChanged { focused = it.isFocused }
                            .clickable(role = Role.Button) {
                                onSelectDetail(TimeMachineAlmanac.detailForSystem(sys, almanac.year))
                            }
                            .semantics { contentDescription = openDesc }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (sysBmp != null) {
                            NewsprintInkSprite(sysBmp, Modifier.size(44.dp))
                        }
                        Column(Modifier.weight(1f, fill = false)) {
                            BasicText(
                                text = sys.name,
                                style = TextStyle(
                                    color = NewsprintPalette.InkBlack,
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            BasicText(
                                text = "Specs · Ads · Games ▸",
                                style = TextStyle(
                                    color = NewsprintPalette.InkMuted,
                                    fontSize = 9.sp,
                                    fontStyle = FontStyle.Italic,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(Modifier.size(width = 76.dp, height = 42.dp), contentAlignment = Alignment.Center) {
                            if (starburstBmp != null) {
                                Image(starburstBmp, null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                            }
                            BasicText(
                                text = sys.price,
                                style = TextStyle(color = NewsprintPalette.StampCrimson, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 11.sp),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        NewspaperDividerRule()

        BasicText(
            text = "COMMON PRICES AROUND TOWN (${almanac.year} · ${almanac.prices.priceBasis.uppercase()})",
            style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 11.sp, letterSpacing = 0.8.sp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val p = almanac.prices
            val cards = listOf(
                Triple("GASOLINE (GAL)", p.gasGallon, TimeMachineAssetKeys.NP_ILLUS_GAS),
                Triple("LARGE PIZZA", p.pizza, TimeMachineAssetKeys.NP_ILLUS_PIZZA),
                Triple("SODA / POP", p.soda, TimeMachineAssetKeys.NP_ILLUS_SODA),
                Triple("COMIC BOOK", p.comic, TimeMachineAssetKeys.NP_ILLUS_COMIC),
                Triple("NEW GAME", p.newGame, TimeMachineAssetKeys.NP_ILLUS_JOYSTICK),
                Triple("ARCADE PLAY", p.arcadePlay, TimeMachineAssetKeys.NP_ILLUS_ARCADE),
                Triple("COLOR TV", p.colorTv, TimeMachineAssetKeys.NP_ILLUS_CRT_TV),
                Triple("STEREO / BOOMBOX", p.stereo, TimeMachineAssetKeys.NP_ILLUS_BOOMBOX),
            )
            cards.forEach { (label, value, key) ->
                ManilaPriceCard(label, value, key, {
                    onSelectDetail(TimeMachineAlmanac.detailForPrice(label, value, p.priceBasis, almanac.year))
                })
            }
        }
    }
}

/** Compact broadsheet teaser banner shown above matching games so users can flip to the newspaper in one tap. */
@Composable
internal fun YearInReviewTeaserStrip(
    almanac: YearInReview,
    isSpotlightEdition: Boolean = false,
    hasExactDay: Boolean = false,
    onOpenAlmanac: () -> Unit,
) {
    val tabDesc = stringResource(R.string.tm_a11y_almanac_tab)
    val sealBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_SEAL_ARCHIVE)
    val editionPrefix = when {
        isSpotlightEdition && hasExactDay -> "${almanac.year} DAILY NEWS"
        isSpotlightEdition -> "${almanac.year} GAMING GAZETTE"
        else -> "${almanac.year} YEAR IN REVIEW GAZETTE"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(NewsprintPalette.PaperBase)
            .border(1.5.dp, NewsprintPalette.RuleDark)
            .semantics {
                role = Role.Button
                contentDescription = tabDesc
            }
            .clickable(onClick = onOpenAlmanac)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (sealBmp != null) NewsprintInkSprite(sealBmp, Modifier.size(30.dp))
        Column(Modifier.weight(1f)) {
            BasicText(
                text = "$editionPrefix · ${almanac.headline}",
                style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 12.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(
                text = "Gas ${almanac.prices.gasGallon} · Pizza ${almanac.prices.pizza} · Album ${almanac.prices.album} · Top Film: ${almanac.boxOfficeMovies.firstOrNull().orEmpty()}",
                style = TextStyle(color = NewsprintPalette.InkMuted, fontFamily = FontFamily.Serif, fontSize = 10.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicText(
            text = "OPEN PAPER →",
            style = TextStyle(color = NewsprintPalette.StampCrimson, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 11.sp),
        )
    }
}
