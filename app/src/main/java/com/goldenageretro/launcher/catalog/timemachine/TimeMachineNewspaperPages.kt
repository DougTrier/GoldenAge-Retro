/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary

internal object NewsprintPalette {
    val PaperBase = Color(0xFFEADBC0)
    val PaperCard = Color(0xFFF3E7CC)
    val InkWash = Color(0x142A1C0E)
    val InkWashWarm = Color(0x1F5E3F1A)
    val InkBlack = Color(0xFF1A120A)
    val InkBody = Color(0xFF281D12)
    val InkMuted = Color(0xFF564430)
    val RuleDark = Color(0xFF342618)
    val RuleLight = Color(0x66342618)
    val StampCrimson = Color(0xFF8B2219)
    val FocusOutline = Color(0xFFC88614)
}

/** Composes ANY 4-digit historical or future year using real engraved newspaper digit sprites blended into paper. */
@Composable
internal fun EngravedYearNumerals(year: Int, modifier: Modifier = Modifier, digitHeight: Dp = 32.dp) {
    val digits = year.coerceIn(1958, 9999).toString().padStart(4, '0')
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        for (ch in digits) {
            val d = (ch - '0').coerceIn(0, 9)
            val bmp = rememberTimeMachineSprite(TimeMachineAssetKeys.npDigit(d))
            if (bmp != null) {
                val aspect = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 0.95f)
                NewsprintInkSprite(
                    bitmap = bmp,
                    modifier = Modifier.size(width = digitHeight * aspect, height = digitHeight),
                )
            } else {
                BasicText(
                    text = ch.toString(),
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = (digitHeight.value * 0.85f).sp,
                    ),
                )
            }
        }
    }
}

/**
 * Vintage printed monthly calendar for the exact historical [year] & [month] printed directly into the paper.
 * When [highlightDay] is a verified exact release day, stamps that date with a vintage crimson ink circle.
 */
@Composable
internal fun VintageMonthlyCalendarCard(
    year: Int,
    month: Int,
    modifier: Modifier = Modifier,
    highlightDay: Int? = null,
) {
    val safeMonth = month.coerceIn(1, 12)
    val monthNames = remember {
        listOf("JANUARY", "FEBRUARY", "MARCH", "APRIL", "MAY", "JUNE", "JULY", "AUGUST", "SEPTEMBER", "OCTOBER", "NOVEMBER", "DECEMBER")
    }
    val dayHeaders = remember { listOf("S", "M", "T", "W", "T", "F", "S") }
    val (firstDowOffset, daysInMonth) = remember(year, safeMonth) {
        val cal = java.util.GregorianCalendar(year, safeMonth - 1, 1)
        val dow = cal.get(java.util.Calendar.DAY_OF_WEEK) - java.util.Calendar.SUNDAY
        val maxDay = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
        dow to maxDay
    }
    val cells = remember(firstDowOffset, daysInMonth) {
        buildList<Int?> {
            repeat(firstDowOffset) { add(null) }
            for (d in 1..daysInMonth) add(d)
            while (size % 7 != 0) add(null)
        }
    }

    Column(
        modifier
            .background(NewsprintPalette.InkWash)
            .border(1.5.dp, NewsprintPalette.RuleDark)
            .padding(2.dp)
            .border(0.75.dp, NewsprintPalette.RuleLight)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        BasicText(
            text = "${monthNames[safeMonth - 1]} $year",
            style = TextStyle(
                color = NewsprintPalette.StampCrimson,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 10.sp,
                letterSpacing = 1.2.sp,
                textAlign = TextAlign.Center,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(NewsprintPalette.RuleDark.copy(alpha = 0.65f)))
        Row(Modifier.fillMaxWidth()) {
            dayHeaders.forEachIndexed { idx, h ->
                BasicText(
                    text = h,
                    style = TextStyle(
                        color = if (idx == 0 || idx == 6) NewsprintPalette.StampCrimson else NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 9.sp,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        cells.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                week.forEachIndexed { idx, day ->
                    val isStamped = day != null && highlightDay != null && day == highlightDay
                    Box(
                        Modifier
                            .weight(1f)
                            .then(
                                if (isStamped) {
                                    Modifier
                                        .padding(horizontal = 1.dp)
                                        .background(NewsprintPalette.StampCrimson.copy(alpha = 0.14f), CircleShape)
                                        .border(1.3.dp, NewsprintPalette.StampCrimson, CircleShape)
                                        .padding(vertical = 1.dp)
                                } else {
                                    Modifier
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            text = day?.toString().orEmpty(),
                            style = TextStyle(
                                color = when {
                                    isStamped -> NewsprintPalette.StampCrimson
                                    idx == 0 || idx == 6 -> NewsprintPalette.StampCrimson.copy(alpha = 0.85f)
                                    else -> NewsprintPalette.InkBody
                                },
                                fontFamily = FontFamily.Serif,
                                fontWeight = if (isStamped) FontWeight.Black else FontWeight.SemiBold,
                                fontSize = if (isStamped) 10.sp else 9.5.sp,
                                textAlign = TextAlign.Center,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Physical scrollable broadsheet page: the ENTIRE aged newsprint sheet (paper fibers, creases,
 * printed double borders, and ink articles) scrolls together as ONE unified piece of paper!
 * Includes a subtle turned-up bottom-right page corner dog-ear on pages that can flip forward.
 */
@Composable
internal fun ScrollableBroadsheetPage(
    hasNextPage: Boolean,
    isCurrentPage: Boolean,
    zoomState: NewspaperZoomState,
    onTurnNext: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // Use clean borderless aged newsprint (`paper_parchment.webp`) so zero baked-in lines ever cut across columns!
    val paperBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_PAPER_PARCHMENT)
    val tabDesc = stringResource(R.string.tm_a11y_almanac_tab)
    val scrollState = rememberScrollState()

    SideEffect {
        if (isCurrentPage) zoomState.activeScrollState = scrollState
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(2.dp))
            .background(Color(0xFF14100C))
            .onSizeChanged { sz ->
                if (isCurrentPage) zoomState.setViewport(sz.width.toFloat(), sz.height.toFloat())
            }
            .broadsheetPinchPan(zoomState),
    ) {
        val viewportMinH = maxHeight
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = if (isCurrentPage) zoomState.scale else 1f
                    scaleX = s
                    scaleY = s
                    translationX = if (isCurrentPage) zoomState.panX else 0f
                    translationY = if (isCurrentPage) zoomState.panY else 0f
                }
                .verticalScroll(scrollState, enabled = !zoomState.isZoomed),
        ) {
            // The physical sheet of aged newsprint that scrolls AS ONE with all ink printed directly on its fibers
            Box(
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = viewportMinH)
                    .background(NewsprintPalette.PaperBase),
            ) {
                if (paperBmp != null) {
                    Image(
                        bitmap = paperBmp,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        alpha = 0.72f,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                content()
            }
        }

        // Tactile turned-up bottom-right broadsheet dog-ear corner inviting a page flip
        if (hasNextPage) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(40.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = tabDesc
                    }
                    .clickable(onClick = onTurnNext),
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    // Soft cast shadow behind lifted corner onto page below
                    val underShadow = Path().apply {
                        moveTo(w, 0f)
                        lineTo(w, h)
                        lineTo(0f, h)
                        close()
                    }
                    drawPath(
                        path = underShadow,
                        brush = Brush.linearGradient(
                            colors = listOf(Color(0x99201408), Color(0xCC120B05)),
                            start = Offset(w * 0.45f, h * 0.45f),
                            end = Offset(w, h),
                        ),
                    )
                    // Folded-back pale underside of the turning newsprint corner
                    val curlFlap = Path().apply {
                        moveTo(w, 0f)
                        lineTo(w * 0.14f, h * 0.86f)
                        lineTo(0f, h)
                        lineTo(w * 0.72f, h * 0.72f)
                        close()
                    }
                    drawPath(
                        path = curlFlap,
                        brush = Brush.linearGradient(
                            colors = listOf(Color(0xFFF4E8CE), Color(0xFFD2BD95)),
                            start = Offset(w * 0.35f, h * 0.35f),
                            end = Offset(w, 0f),
                        ),
                    )
                    drawLine(
                        color = Color(0x99342618),
                        start = Offset(w, 0f),
                        end = Offset(0f, h),
                        strokeWidth = 1.4f,
                    )
                }
            }
        }
    }
}

/** Ornate vintage horizontal separator rule sprite (`rule_long.webp`). */
@Composable
internal fun NewspaperDividerRule(modifier: Modifier = Modifier) {
    val ruleBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_RULE_LONG)
    if (ruleBmp != null) {
        Image(
            bitmap = ruleBmp,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = modifier.fillMaxWidth().height(12.dp),
        )
    } else {
        Box(modifier.fillMaxWidth().height(1.5.dp).background(NewsprintPalette.RuleDark))
    }
}

/** Hairline classic double-ruled newspaper divider printed directly into the fibers. */
@Composable
internal fun DoubleInkRule(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(Modifier.fillMaxWidth().height(1.5.dp).background(NewsprintPalette.RuleDark))
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(NewsprintPalette.RuleLight))
    }
}

/** Ink-printed price circular entry with woodcut illustration & Manila price tag (no floating rounded card!). */
@Composable
internal fun ManilaPriceCard(
    label: String,
    price: String,
    illusKey: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val illusBmp = rememberTimeMachineSprite(illusKey)
    val tagBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_TAG_MANILA)
    val openDesc = stringResource(R.string.tm_a11y_open_link)
    var focused by remember { mutableStateOf(false) }

    Row(
        modifier
            .background(if (focused) NewsprintPalette.InkWashWarm else Color.Transparent)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) NewsprintPalette.FocusOutline else NewsprintPalette.RuleLight,
            )
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = openDesc
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (illusBmp != null) {
            Image(
                bitmap = illusBmp,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(34.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            BasicText(
                text = label,
                style = TextStyle(
                    color = NewsprintPalette.InkMuted,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.sp,
                    letterSpacing = 0.8.sp,
                ),
                maxLines = 1,
            )
            Box(contentAlignment = Alignment.CenterStart) {
                if (tagBmp != null) {
                    Image(
                        bitmap = tagBmp,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        alpha = 0.42f,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                BasicText(
                    text = price,
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = if (price.length > 14) 10.5.sp else 12.5.sp,
                        lineHeight = 13.sp,
                    ),
                    maxLines = 2,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
    }
}

/** PAGE 3 — ARTS & LEISURE: MUSIC & RECORD STORE + AT THE MOVIES (ink-printed columns directly on paper). */
@OptIn(ExperimentalLayoutApi::class)
/** Bundled offline multi-source historical archive records for a newspaper edition. */
internal data class HistoricalEraBundle(
    val hardware: List<HistoricalArchiveRecord> = emptyList(),
    val music: List<HistoricalArchiveRecord> = emptyList(),
    val films: List<HistoricalArchiveRecord> = emptyList(),
    val prints: List<HistoricalArchiveRecord> = emptyList(),
    val mediaRefs: List<HistoricalArchiveRecord> = emptyList(),
) {
    companion object {
        val EMPTY = HistoricalEraBundle()
    }
}

@Composable
internal fun NewspaperArtsAndMoviesPage(
    almanac: YearInReview,
    arrivedMonth: Int?,
    monthlyEnt: MonthlyEntertainmentDispatch?,
    eraBundle: HistoricalEraBundle = HistoricalEraBundle.EMPTY,
    chromeCollapsed: Boolean = false,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val vinylBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_ILLUS_VINYL)
    val cassetteBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_ILLUS_CASSETTE)
    val movieBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_ILLUS_MOVIE)
    val sealBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_SEAL_HIGHLIGHTS)
    val openDesc = stringResource(R.string.tm_a11y_open_link)
    val monthName = arrivedMonth?.let { TimeMachineAlmanac.FULL_MONTH_NAMES[it.coerceIn(1, 12) - 1] }
    val periodLabel = if (monthName != null) "$monthName ${almanac.year}" else "${almanac.year}"
    val monthSongs = monthlyEnt?.songs.orEmpty()
    val monthMovies = monthlyEnt?.movies.orEmpty()
    val displaySongs = monthSongs.ifEmpty { almanac.hitSongs }
    val displayMovies = monthMovies.ifEmpty { almanac.boxOfficeMovies }
    val crateTracks = rememberCachedHopCrateTracks()
    val openHopWithDeck = com.goldenageretro.launcher.hop.LocalOpenHopWithDeck.current
    val openHopFallback = com.goldenageretro.launcher.hop.LocalOpenHopForTrack.current

    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = if (chromeCollapsed) 38.dp else 12.dp, bottom = 54.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                BasicText(
                    text = "SECTION C · ARTS, MUSIC & MOTION PICTURES — ${periodLabel.uppercase()}",
                    style = TextStyle(color = NewsprintPalette.StampCrimson, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 10.5.sp, letterSpacing = 1.2.sp),
                )
                BasicText(
                    text = "On the Charts & At the Box Office — $periodLabel",
                    style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 18.sp),
                )
            }
            if (sealBmp != null) {
                Image(sealBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(44.dp))
            }
        }
        DoubleInkRule()

        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Left Broadsheet Column: Record Store & Charts printed straight onto paper
            Column(
                Modifier
                    .weight(1f, fill = true)
                    .widthIn(min = 250.dp)
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (vinylBmp != null) Image(vinylBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(38.dp))
                    if (cassetteBmp != null) Image(cassetteBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(38.dp))
                    Column {
                        BasicText(
                            text = if (monthSongs.isNotEmpty()) {
                                "BILLBOARD #1 HITS · ${periodLabel.uppercase()}"
                            } else {
                                "RECORD STORE & CHARTS"
                            },
                            style = TextStyle(
                                color = NewsprintPalette.InkBlack,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Black,
                                fontSize = 12.sp,
                            ),
                        )
                        BasicText(
                            text = if (monthSongs.isNotEmpty()) {
                                "Actual #1 Hot 100 songs in $periodLabel"
                            } else {
                                "Tap any track to listen or explore"
                            },
                            style = TextStyle(
                                color = NewsprintPalette.InkMuted,
                                fontSize = 10.sp,
                                fontStyle = FontStyle.Italic,
                            ),
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(NewsprintPalette.RuleDark.copy(alpha = 0.55f)))
                displaySongs.forEach { song ->
                    val localMatch = rememberDiscoverSongMatch(crateTracks, song, almanac.year)
                    InteractiveNewsRow(
                        badge = "♪",
                        title = song,
                        subtitle = if (monthSongs.isNotEmpty()) "Billboard Hot 100 #1 ($monthName ${almanac.year}) · Listen & History" else "Listen on YouTube · MusicBrainz · History",
                        desc = openDesc,
                        inlineAction = if (localMatch != null && (openHopWithDeck != null || openHopFallback != null)) {
                            {
                                DiscoverInlinePlayTag(localMatch) { verifiedTrack ->
                                    if (openHopWithDeck != null) openHopWithDeck(verifiedTrack, localMatch.deckMode)
                                    else openHopFallback?.invoke(verifiedTrack)
                                }
                            }
                        } else null,
                    ) {
                        onSelectDetail(TimeMachineAlmanac.detailForSong(song, almanac.year))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ManilaPriceCard("ALBUM / LP", almanac.prices.album, TimeMachineAssetKeys.NP_ILLUS_VINYL, {
                        onSelectDetail(TimeMachineAlmanac.detailForPrice("Music Album", almanac.prices.album, almanac.prices.priceBasis, almanac.year))
                    }, Modifier.weight(1f))
                    ManilaPriceCard("TAPE / FORMAT", almanac.prices.cassette, TimeMachineAssetKeys.NP_ILLUS_CASSETTE, {
                        onSelectDetail(TimeMachineAlmanac.detailForPrice("Audio Cassette / Format", almanac.prices.cassette, almanac.prices.priceBasis, almanac.year))
                    }, Modifier.weight(1f))
                }
            }

            // Right Broadsheet Column: At the Movies printed straight onto paper
            Column(
                Modifier
                    .weight(1f, fill = true)
                    .widthIn(min = 250.dp)
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (movieBmp != null) Image(movieBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(42.dp))
                    Column {
                        BasicText(
                            text = if (monthMovies.isNotEmpty()) {
                                "US BOX OFFICE #1 · ${periodLabel.uppercase()}"
                            } else {
                                "AT THE MOVIES · BOX OFFICE"
                            },
                            style = TextStyle(
                                color = NewsprintPalette.InkBlack,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Black,
                                fontSize = 12.sp,
                            ),
                        )
                        val ticketTail = if (monthMovies.isNotEmpty()) {
                            "#1 in theaters during $periodLabel"
                        } else {
                            "Tap any film"
                        }
                        BasicText(
                            text = "Avg. Movie Ticket: ${almanac.prices.movieTicket} · $ticketTail",
                            style = TextStyle(
                                color = NewsprintPalette.StampCrimson,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(NewsprintPalette.RuleDark.copy(alpha = 0.55f)))
                displayMovies.forEachIndexed { idx, movie ->
                    InteractiveNewsRow(
                        badge = "#${idx + 1}",
                        title = movie,
                        subtitle = if (monthMovies.isNotEmpty()) {
                            "US Box Office #1 ($periodLabel) · Trailer · IMDb"
                        } else {
                            "Official Trailer · IMDb · Box Office Info"
                        },
                        desc = openDesc,
                    ) {
                        onSelectDetail(TimeMachineAlmanac.detailForMovie(movie, almanac.year))
                    }
                }
            }
        }
        NewspaperArchiveMediaHighlights(
            music = eraBundle.music,
            films = eraBundle.films,
            mediaRefs = eraBundle.mediaRefs,
            crateTracks = crateTracks,
            openDesc = openDesc,
            onSelectDetail = onSelectDetail,
        )
    }
}

@Composable
private fun NewspaperArchiveMediaHighlights(
    music: List<HistoricalArchiveRecord>,
    films: List<HistoricalArchiveRecord>,
    mediaRefs: List<HistoricalArchiveRecord>,
    crateTracks: List<com.goldenageretro.launcher.hop.HopTrack> = emptyList(),
    openDesc: String,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val openHopWithDeck = com.goldenageretro.launcher.hop.LocalOpenHopWithDeck.current
    val openHopFallback = com.goldenageretro.launcher.hop.LocalOpenHopForTrack.current
    val cleanMusic = music
        .filter { isReadableEnglishDisplay(it.readableTitle()) }
        .distinctBy { it.readableTitle().lowercase() }
        .take(4)
    val cleanFilms = films
        .filter { isReadableEnglishDisplay(it.readableTitle()) }
        .distinctBy { it.readableTitle().lowercase() }
        .take(4)
    val cleanMedia = mediaRefs
        .filter { isReadableEnglishDisplay(it.readableTitle()) }
        .distinctBy { it.readableTitle().lowercase() }
        .take(2)
    val rows = cleanMusic + cleanFilms + cleanMedia
    if (rows.isEmpty()) return
    NewspaperDividerRule()
    BasicText(
        text = "VERIFIED SOUNDTRACKS, CINEMA & ARCHIVAL MEDIA (TAP FOR PROVENANCE)",
        style = TextStyle(
            color = NewsprintPalette.InkBlack,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Black,
            fontSize = 11.sp,
            letterSpacing = 0.8.sp,
        ),
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { rec ->
            val badge = when (rec.category) {
                HistoricalCategory.MUSIC -> "♪"
                HistoricalCategory.FILM_TV -> "▶"
                else -> "◎"
            }
            val sub = "${rec.formattedDate()} · ${rec.primaryProviderName} · ${rec.verificationStatus.badge}"
            val localMatch = if (rec.category == HistoricalCategory.MUSIC) {
                rememberDiscoverSongMatch(crateTracks, rec.readableTitle(), rec.year)
            } else null
            InteractiveNewsRow(
                badge = badge,
                title = rec.readableTitle(),
                subtitle = sub,
                desc = openDesc,
                inlineAction = if (localMatch != null && (openHopWithDeck != null || openHopFallback != null)) {
                    {
                        DiscoverInlinePlayTag(localMatch) { verifiedTrack ->
                            if (openHopWithDeck != null) openHopWithDeck(verifiedTrack, localMatch.deckMode)
                            else openHopFallback?.invoke(verifiedTrack)
                        }
                    }
                } else null,
            ) {
                onSelectDetail(TimeMachineAlmanac.detailForArchiveRecord(rec))
            }
        }
    }
}

@Composable
internal fun NewspaperArchivePrintAndHardware(
    hardware: List<HistoricalArchiveRecord>,
    prints: List<HistoricalArchiveRecord>,
    openDesc: String,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val cleanHw = hardware.filter { isReadableEnglishDisplay(it.readableTitle()) }.take(4)
    val cleanPrints = prints
        .filter { isReadableEnglishDisplay(it.readableTitle()) }
        .distinctBy { it.readableTitle().lowercase() }
        .take(5)
    val rows = cleanHw + cleanPrints
    if (rows.isEmpty()) return
    NewspaperDividerRule()
    BasicText(
        text = "CONTEMPORARY HARDWARE LAUNCHES & VINTAGE GAMING MAGAZINES",
        style = TextStyle(
            color = NewsprintPalette.InkBlack,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Black,
            fontSize = 11.sp,
            letterSpacing = 0.8.sp,
        ),
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { rec ->
            val badge = if (rec.category == HistoricalCategory.HARDWARE) "◆" else "▤"
            val price = rec.originalPrice?.let { " · ${readableHistoricalPrice(it)}" }.orEmpty()
            val sub = "${rec.formattedDate()}$price · ${rec.primaryProviderName} · Inspect Source ▸"
            InteractiveNewsRow(badge = badge, title = rec.readableTitle(), subtitle = sub, desc = openDesc) {
                onSelectDetail(TimeMachineAlmanac.detailForArchiveRecord(rec))
            }
        }
    }
}

private val DiscoverPlayGreen = Color(0xFF167A3A)
private val DiscoverPlayGreenBg = Color(0x1E167A3A)
private val DiscoverPlayGreenBorder = Color(0x88167A3A)

@Composable
internal fun rememberCachedHopCrateTracks(): List<com.goldenageretro.launcher.hop.HopTrack> {
    val ctx = LocalContext.current.applicationContext
    val netMgr = remember(ctx) { com.goldenageretro.launcher.hop.HopNetworkLibraryManager.shared(ctx) }
    val downloader = remember(ctx) { com.goldenageretro.launcher.hop.HopNetworkDownloader.shared(ctx) }
    val netVersion by netMgr.indexVersionFlow.collectAsState()
    val localVersion by downloader.localChangeVersionFlow.collectAsState()
    val folderKey = com.goldenageretro.launcher.hop.HopCrate.savedFolder(ctx)?.toString().orEmpty()
    val tracks by produceState<List<com.goldenageretro.launcher.hop.HopTrack>>(
        initialValue = emptyList(),
        key1 = ctx,
        key2 = "$netVersion|$localVersion|$folderKey",
    ) {
        value = withContext(Dispatchers.IO) {
            com.goldenageretro.launcher.hop.HopCrate.loadCachedIndexSnapshot(ctx)
        }
    }
    return tracks
}

/**
 * Matches a Discover historical song against BOTH cached local tracks AND the full indexed WAL SQLite
 * network music database (75,552+ tracks searched in `< 2 ms`), respecting local-first copies and saved medium prefs!
 */
@Composable
internal fun rememberDiscoverSongMatch(
    crateTracks: List<com.goldenageretro.launcher.hop.HopTrack>,
    songEntry: String,
    historicalYear: Int? = null,
    creatorHint: String = "",
): com.goldenageretro.launcher.hop.HopDiscoverMatch? {
    val ctx = LocalContext.current.applicationContext
    val netMgr = remember(ctx) { com.goldenageretro.launcher.hop.HopNetworkLibraryManager.shared(ctx) }
    val downloader = remember(ctx) { com.goldenageretro.launcher.hop.HopNetworkDownloader.shared(ctx) }
    val netVersion by netMgr.indexVersionFlow.collectAsState()
    val localVersion by downloader.localChangeVersionFlow.collectAsState()
    val mediumVersion by netMgr.mediumStore.versionFlow.collectAsState()
    val match by produceState<com.goldenageretro.launcher.hop.HopDiscoverMatch?>(
        initialValue = null,
        key1 = crateTracks,
        key2 = "$netVersion|$localVersion|$mediumVersion|$songEntry|$historicalYear|$creatorHint",
    ) {
        value = withContext(Dispatchers.IO) {
            val prefs = netMgr.mediumStore.all()
            val netCandidates = netMgr.searchNetworkCandidatesForDiscover(songEntry, creatorHint)
            val combined = if (netCandidates.isEmpty()) {
                crateTracks
            } else {
                val localOnly = crateTracks.filter { !it.isNetwork }
                val existingNet = crateTracks.filter { it.isNetwork }
                val activeTree = com.goldenageretro.launcher.hop.HopCrate.savedFolder(ctx)?.toString()
                val copyRecords = runCatching { downloader.registry.allRecords() }.getOrDefault(emptyMap())
                val mergedNet = (existingNet + netCandidates).distinctBy { it.uri }
                com.goldenageretro.launcher.hop.HopUnifiedLibraryMerger.mergeTracks(
                    localTracks = localOnly,
                    networkTracks = mergedNet,
                    copyRecords = copyRecords,
                    preferLocalInUnified = true,
                    expectedTreeUri = activeTree,
                    verifyLocalContent = { rec, loc, netTrack ->
                        downloader.verifyRecordForBrowse(rec, loc, netTrack, activeTree)
                    },
                )
            }
            com.goldenageretro.launcher.hop.HopCrate.matchDiscoverSong(
                tracks = combined,
                songEntry = songEntry,
                historicalYear = historicalYear,
                creatorHint = creatorHint,
                mediumPrefs = prefs,
            )
        }
    }
    return match
}

/**
 * Compact single-line inline green `▶ Play` tag (`INV-HOP-DISCOVER-001`) that fits strictly inside the
 * song row height without expanding newspaper layout. Tapping launches The Hop on the matched physical
 * deck (`VINYL`, `CD`, or `TAPE`) and plays the song.
 */
@Composable
internal fun DiscoverInlinePlayTag(
    match: com.goldenageretro.launcher.hop.HopDiscoverMatch,
    onPlay: (com.goldenageretro.launcher.hop.HopTrack) -> Unit,
) {
    val ctx = LocalContext.current.applicationContext
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    var unavailableNotice by remember(match.track.uri) { mutableStateOf(false) }
    var probing by remember(match.track.uri) { mutableStateOf(false) }
    val desc = "Play ${match.track.title} on ${match.deckLabel} in The Hop"
    val label = when {
        probing -> "…"
        unavailableNotice || !match.track.sourceAvailable -> "Offline"
        else -> "▶ Play"
    }
    val fg = if (unavailableNotice || !match.track.sourceAvailable) NewsprintPalette.StampCrimson else DiscoverPlayGreen
    Box(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (focused) fg else fg.copy(alpha = 0.12f))
            .border(1.dp, if (focused) NewsprintPalette.FocusOutline else fg.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(enabled = !probing, role = Role.Button) {
                if (!match.track.isNetwork) {
                    onPlay(match.track)
                } else {
                    probing = true
                    scope.launch {
                        try {
                            val mgr = com.goldenageretro.launcher.hop.HopNetworkLibraryManager.shared(ctx)
                            val reachable = mgr.checkRootReachable(match.track.sourceId)
                            if (reachable) {
                                unavailableNotice = false
                                onPlay(match.track.copy(sourceAvailable = true))
                            } else {
                                unavailableNotice = true
                            }
                        } finally {
                            probing = false
                        }
                    }
                }
            }
            .padding(horizontal = 6.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            maxLines = 1,
            style = TextStyle(
                color = if (focused) Color.White else fg,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 10.sp,
                letterSpacing = 0.2.sp,
            ),
        )
    }
}

/** Ink-printed editorial line item with subtle ruled bottom border so articles feel printed onto the paper itself. */
@Composable
internal fun InteractiveNewsRow(
    badge: String,
    title: String,
    subtitle: String,
    desc: String,
    inlineAction: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (focused) NewsprintPalette.InkWashWarm else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, NewsprintPalette.FocusOutline) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(
                text = badge,
                style = TextStyle(color = NewsprintPalette.StampCrimson, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 13.sp),
            )
            Column(Modifier.weight(1f)) {
                BasicText(
                    text = title,
                    style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    text = subtitle,
                    style = TextStyle(color = NewsprintPalette.InkMuted, fontSize = 10.sp, fontStyle = FontStyle.Italic),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (inlineAction != null) {
                inlineAction()
            }
            BasicText("▸", style = TextStyle(color = NewsprintPalette.StampCrimson, fontWeight = FontWeight.Bold, fontSize = 13.sp))
        }
        Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(0.6.dp).background(NewsprintPalette.RuleLight))
    }
}

@Composable
internal fun InteractiveNewsChip(
    label: String,
    subtitle: String,
    desc: String,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .background(if (focused) NewsprintPalette.InkWashWarm else NewsprintPalette.InkWash)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) NewsprintPalette.FocusOutline else NewsprintPalette.RuleDark.copy(alpha = 0.65f),
            )
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        BasicText(label, style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp), maxLines = 1)
        BasicText(subtitle, style = TextStyle(color = NewsprintPalette.InkMuted, fontSize = 9.sp, fontStyle = FontStyle.Italic), maxLines = 1)
    }
}

/** Vintage parchment clipping modal showing provenance and verified external actions for any tapped item. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewspaperClippingModal(
    detail: NewspaperClippingDetail,
    notice: String?,
    onOpenLink: (AlmanacLink) -> Unit,
    onClose: () -> Unit,
    onPlayLocalGame: ((LibraryGamePreview) -> Unit)? = null,
) {
    val parchmentBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_PAPER_PARCHMENT)
    val openDesc = stringResource(R.string.tm_a11y_open_link)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xAA0A0806))
            .clickable(onClick = onClose)
            .padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .background(NewsprintPalette.PaperCard)
                .border(2.dp, NewsprintPalette.RuleDark)
                .clickable(enabled = false) {},
        ) {
            if (parchmentBmp != null) {
                Image(parchmentBmp, null, contentScale = ContentScale.FillBounds, alpha = 0.50f, modifier = Modifier.matchParentSize())
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText(
                        text = detail.category,
                        style = TextStyle(color = NewsprintPalette.StampCrimson, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 11.sp, letterSpacing = 1.2.sp),
                    )
                    CockpitActionChip("CLOSE", stringResource(R.string.tm_a11y_exit), TimeMachinePalette.WarpRed, onClose)
                }
                BasicText(
                    text = detail.title,
                    style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 19.sp),
                )
                DoubleInkRule()
                BasicText(
                    text = detail.summary,
                    style = TextStyle(color = NewsprintPalette.InkBody, fontFamily = FontFamily.Serif, fontSize = 13.sp, lineHeight = 18.sp),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val local = detail.localGame
                    if (local != null && onPlayLocalGame != null) {
                        CockpitActionChip(
                            label = "▶ PLAY NOW",
                            desc = openDesc,
                            accent = Color(0xFF4CAF50),
                        ) {
                            onPlayLocalGame(local)
                        }
                    }
                    val openHop = com.goldenageretro.launcher.hop.LocalOpenHopForTrack.current
                    val openHopWithDeck = com.goldenageretro.launcher.hop.LocalOpenHopWithDeck.current
                    val ctx = LocalContext.current.applicationContext
                    val clipScope = androidx.compose.runtime.rememberCoroutineScope()
                    var netOfflineNotice by remember(detail.title) { mutableStateOf(false) }
                    val crateTracks = rememberCachedHopCrateTracks()
                    val isMusicCategory = detail.category.contains("MUSIC", ignoreCase = true) ||
                        detail.category.contains("SOUNDTRACK", ignoreCase = true)
                    val localMatch = if (isMusicCategory) {
                        rememberDiscoverSongMatch(crateTracks, detail.title)
                    } else null
                    if (localMatch != null && (openHopWithDeck != null || openHop != null)) {
                        val offline = netOfflineNotice || (localMatch.track.isNetwork && !localMatch.track.sourceAvailable)
                        CockpitActionChip(
                            label = if (offline) "SOURCE OFFLINE" else "▶ PLAY ON ${localMatch.deckLabel.uppercase()}",
                            desc = stringResource(R.string.hop_play_in_hop_sub),
                            accent = if (offline) NewsprintPalette.StampCrimson else Color(0xFF2E8B57),
                        ) {
                            if (!localMatch.track.isNetwork) {
                                onClose()
                                if (openHopWithDeck != null) openHopWithDeck(localMatch.track, localMatch.deckMode)
                                else openHop?.invoke(localMatch.track)
                            } else {
                                clipScope.launch {
                                    val reachable = com.goldenageretro.launcher.hop.HopNetworkLibraryManager
                                        .shared(ctx)
                                        .checkProfileReachable(localMatch.track.profileId)
                                    if (reachable) {
                                        netOfflineNotice = false
                                        val verified = localMatch.track.copy(sourceAvailable = true)
                                        onClose()
                                        if (openHopWithDeck != null) openHopWithDeck(verified, localMatch.deckMode)
                                        else openHop?.invoke(verified)
                                    } else {
                                        netOfflineNotice = true
                                    }
                                }
                            }
                        }
                    }
                    detail.actions.forEach { act ->
                        InteractiveNewsChip(
                            label = "${act.label} ↗",
                            subtitle = if (act.isSearchAction) "${act.subtitle} (Search)" else act.subtitle,
                            desc = openDesc,
                        ) {
                            onOpenLink(act)
                        }
                    }
                }
                if (notice != null) {
                    BasicText(notice, style = TextStyle(color = NewsprintPalette.StampCrimson, fontWeight = FontWeight.Bold, fontSize = 11.sp))
                }
                BasicText(
                    text = detail.provenance,
                    style = TextStyle(color = NewsprintPalette.InkMuted, fontSize = 10.sp, fontStyle = FontStyle.Italic, textAlign = TextAlign.Start),
                )
            }
        }
    }
}
