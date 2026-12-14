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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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

/** Composes ANY 4-digit historical or future year using the real engraved newspaper digit sprites (`0`..`9`). */
@Composable
internal fun EngravedYearNumerals(year: Int, modifier: Modifier = Modifier, digitHeight: Dp = 32.dp) {
    val digits = year.coerceIn(1958, 9999).toString().padStart(4, '0')
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (ch in digits) {
            val d = (ch - '0').coerceIn(0, 9)
            val bmp = rememberTimeMachineSprite(TimeMachineAssetKeys.npDigit(d))
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = ContentScale.FillHeight,
                    modifier = Modifier.height(digitHeight),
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

/** Vintage printed monthly calendar for the exact historical [year] & [month] printed directly into the paper. */
@Composable
internal fun VintageMonthlyCalendarCard(
    year: Int,
    month: Int,
    modifier: Modifier = Modifier,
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
            Row(Modifier.fillMaxWidth()) {
                week.forEachIndexed { idx, day ->
                    BasicText(
                        text = day?.toString().orEmpty(),
                        style = TextStyle(
                            color = if (idx == 0 || idx == 6) NewsprintPalette.StampCrimson.copy(alpha = 0.85f) else NewsprintPalette.InkBody,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 9.5.sp,
                            textAlign = TextAlign.Center,
                        ),
                        modifier = Modifier.weight(1f),
                    )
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
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = openDesc
            }
            .clickable(onClick = onClick)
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
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val vinylBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_ILLUS_VINYL)
    val cassetteBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_ILLUS_CASSETTE)
    val movieBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_ILLUS_MOVIE)
    val sealBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_SEAL_HIGHLIGHTS)
    val vertBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_RULE_VERT)
    val openDesc = stringResource(R.string.tm_a11y_open_link)
    val monthName = arrivedMonth?.let { TimeMachineAlmanac.FULL_MONTH_NAMES[it.coerceIn(1, 12) - 1] }
    val periodLabel = if (monthName != null) "$monthName ${almanac.year}" else "${almanac.year}"
    val monthSongs = monthlyEnt?.songs.orEmpty()
    val monthMovies = monthlyEnt?.movies.orEmpty()
    val displaySongs = monthSongs.ifEmpty { almanac.hitSongs }
    val displayMovies = monthMovies.ifEmpty { almanac.boxOfficeMovies }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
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
                    InteractiveNewsRow(
                        badge = "♪",
                        title = song,
                        subtitle = if (monthSongs.isNotEmpty()) "Billboard Hot 100 #1 ($monthName ${almanac.year}) · Listen & History" else "Listen on YouTube · MusicBrainz · History",
                        desc = openDesc,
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

            if (vertBmp != null) {
                Image(vertBmp, null, contentScale = ContentScale.FillHeight, modifier = Modifier.width(8.dp).fillMaxHeight())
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
    openDesc: String,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val rows = (music.take(4) + films.take(4) + mediaRefs.take(2))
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
            InteractiveNewsRow(badge = badge, title = rec.readableTitle(), subtitle = sub, desc = openDesc) {
                onSelectDetail(TimeMachineAlmanac.detailForArchiveRecord(rec))
            }
        }
    }
}

/** PAGE 4+ — PAGINATED VINTAGE NEWSPAPER GAME CARDS (12 PER PAGE) & ARCHIVE DIRECTORY. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewspaperGamesAndSourcesPage(
    almanac: YearInReview,
    destLabel: String,
    items: List<TemporalGameMatch>,
    gamePageIndex: Int = 0,
    gamePageCount: Int = 1,
    favorites: Set<String> = emptySet(),
    libraryFavorites: Map<java.util.UUID, Boolean> = emptyMap(),
    eraBundle: HistoricalEraBundle = HistoricalEraBundle.EMPTY,
    selectedPlatform: String?,
    fetchingPlatform: String?,
    dispatch: OnlineYearDispatch?,
    onFetchPlatform: (String) -> Unit,
    onPlayLocalGame: (LibraryGamePreview) -> Unit = {},
    onToggleCatalogFavorite: (String) -> Unit = {},
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit = {},
    onOpenLink: (AlmanacLink) -> Unit,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val openDesc = stringResource(R.string.tm_a11y_open_link)
    val sealBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_SEAL_ARCHIVE)
    val ownedCount = remember(items) { items.count { it.inLibrary } }
    val pageItems = remember(items, gamePageIndex) {
        items.drop(gamePageIndex * NEWSPAPER_GAMES_PER_PAGE).take(NEWSPAPER_GAMES_PER_PAGE)
    }
    val isLastGamePage = gamePageIndex >= (gamePageCount - 1).coerceAtLeast(0)
    val headlineText = remember(items.size, ownedCount, destLabel, gamePageIndex, gamePageCount) {
        val base = when {
            items.isEmpty() -> "No Titles Found for $destLabel Yet"
            ownedCount == items.size -> "${items.size} Titles in Your Library"
            ownedCount > 0 -> "$ownedCount in Your Library · ${items.size} Era Releases"
            else -> "${items.size} Releases from $destLabel"
        }
        if (gamePageCount > 1) "$base (Page ${gamePageIndex + 1} of $gamePageCount)" else base
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                val secTag = if (gamePageCount > 1) {
                    "SECTION D · GAMES OF ${destLabel.uppercase()} — SHEET ${gamePageIndex + 1} OF $gamePageCount"
                } else {
                    "SECTION D · GAMES OF ${destLabel.uppercase()} & ARCHIVE DIRECTORY"
                }
                BasicText(
                    text = secTag,
                    style = TextStyle(
                        color = NewsprintPalette.StampCrimson,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 10.5.sp,
                        letterSpacing = 1.2.sp,
                    ),
                )
                BasicText(
                    text = headlineText,
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 17.sp,
                    ),
                )
            }
            if (sealBmp != null) Image(sealBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(42.dp))
        }
        DoubleInkRule()

        if (pageItems.isNotEmpty()) {
            NewspaperGameCardGrid(
                pageItems = pageItems,
                favorites = favorites,
                libraryFavorites = libraryFavorites,
                openDesc = openDesc,
                onPlayLocalGame = onPlayLocalGame,
                onToggleCatalogFavorite = onToggleCatalogFavorite,
                onToggleLibraryFavorite = onToggleLibraryFavorite,
                onSelectDetail = onSelectDetail,
            )
            if (!isLastGamePage) {
                val ribbonLabel = if (pageItems.all { it.inLibrary }) {
                    "${destLabel.uppercase()} — LIBRARY COLLECTION"
                } else {
                    "${destLabel.uppercase()} — GAMES EDITION"
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, NewsprintPalette.RuleDark)
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .background(NewsprintPalette.InkBlack)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        BasicText(
                            text = ribbonLabel,
                            style = TextStyle(
                                color = NewsprintPalette.PaperCard,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Black,
                                fontSize = 9.5.sp,
                                letterSpacing = 0.6.sp,
                            ),
                            maxLines = 1,
                        )
                    }
                    BasicText(
                        text = "More $destLabel releases on Page ${gamePageIndex + 5} →",
                        style = TextStyle(
                            color = NewsprintPalette.InkBlack,
                            fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(NewsprintPalette.InkWash)
                    .border(1.dp, NewsprintPalette.RuleLight)
                    .padding(10.dp),
            ) {
                BasicText(
                    text = "No games matched $destLabel yet. Tap any active ${almanac.year} console below " +
                        "to pull verified releases offline:",
                    style = TextStyle(
                        color = NewsprintPalette.InkBody,
                        fontFamily = FontFamily.Serif,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    ),
                )
            }
        }

        if (isLastGamePage) {
            NewspaperDirectoryFooter(
                almanac = almanac,
                eraBundle = eraBundle,
                selectedPlatform = selectedPlatform,
                fetchingPlatform = fetchingPlatform,
                dispatch = dispatch,
                openDesc = openDesc,
                onFetchPlatform = onFetchPlatform,
                onOpenLink = onOpenLink,
                onSelectDetail = onSelectDetail,
            )
        }
    }
}

@Composable
private fun NewspaperGameCardGrid(
    pageItems: List<TemporalGameMatch>,
    favorites: Set<String>,
    libraryFavorites: Map<java.util.UUID, Boolean>,
    openDesc: String,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleCatalogFavorite: (String) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = when {
            maxWidth >= 560.dp -> 3
            maxWidth >= 340.dp -> 2
            else -> 1
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pageItems.chunked(cols).forEach { rowItems ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowItems.forEach { game ->
                        VintageNewspaperGameCard(
                            game = game,
                            catalogFav = game.qid != null && game.qid in favorites,
                            libraryFav = game.localGame?.let {
                                libraryFavorites[it.gameId] ?: (it.favorite == true)
                            } == true,
                            openDesc = openDesc,
                            onOpenDetail = { onSelectDetail(TimeMachineAlmanac.detailForGame(game)) },
                            onPlayLocalGame = onPlayLocalGame,
                            onToggleCatalogFavorite = onToggleCatalogFavorite,
                            onToggleLibraryFavorite = onToggleLibraryFavorite,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(cols - rowItems.size) {
                        Box(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** Ornate double-ruled broadsheet game card with Platform/Year ink bar and Play + Favorite actions. */
@Composable
private fun VintageNewspaperGameCard(
    game: TemporalGameMatch,
    catalogFav: Boolean,
    libraryFav: Boolean,
    openDesc: String,
    onOpenDetail: () -> Unit,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleCatalogFavorite: (String) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    modifier: Modifier = Modifier,
) {
    val local = game.localGame
    var focused by remember { mutableStateOf(false) }
    val dateTag = remember(game.releaseYear, game.releaseMonth, game.yearOnlyPrecision) {
        val m = game.releaseMonth?.takeIf { it in 1..12 }
        if (m != null && !game.yearOnlyPrecision) {
            "${TimeMachineAlmanac.FULL_MONTH_NAMES[m - 1].take(3)} ${game.releaseYear}"
        } else {
            "${game.releaseYear}"
        }
    }
    val subLine = remember(game) {
        buildList {
            if (game.inLibrary) add("In Your Library")
            game.region?.takeIf { it != "UNSPECIFIED" }?.let(::add)
            game.publisher?.takeIf { it.isNotBlank() }?.let(::add)
                ?: game.primaryProviderName?.takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString(" · ").ifBlank { "Verified Release" }
    }

    Box(
        modifier
            .background(if (focused) NewsprintPalette.InkWashWarm else NewsprintPalette.PaperCard.copy(alpha = 0.65f))
            .border(
                width = if (focused) 2.dp else 1.5.dp,
                color = if (focused) NewsprintPalette.FocusOutline else NewsprintPalette.RuleDark,
                shape = RoundedCornerShape(4.dp),
            )
            .padding(2.dp)
            .border(0.75.dp, NewsprintPalette.RuleLight, RoundedCornerShape(3.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = openDesc
            }
            .clickable(onClick = onOpenDetail)
            .padding(horizontal = 7.dp, vertical = 6.dp),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            BasicText(
                text = game.title,
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontStyle = FontStyle.Italic,
                    fontSize = 13.sp,
                    lineHeight = 15.5.sp,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            // Classic dark-ink ribbon banner: Platform | Year
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(NewsprintPalette.InkBlack, RoundedCornerShape(2.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = game.platformName,
                    style = TextStyle(
                        color = NewsprintPalette.PaperCard,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.5.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    text = " | $dateTag",
                    style = TextStyle(
                        color = NewsprintPalette.PaperCard,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.5.sp,
                    ),
                    maxLines = 1,
                )
            }
            BasicText(
                text = subLine,
                style = TextStyle(
                    color = if (game.inLibrary) NewsprintPalette.StampCrimson else NewsprintPalette.InkMuted,
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    fontWeight = if (game.inLibrary) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 9.5.sp,
                    lineHeight = 12.5.sp,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (local != null) {
                    VintageCardButton(
                        label = "▶ Play",
                        filled = true,
                        onClick = { onPlayLocalGame(local) },
                        modifier = Modifier.weight(1f),
                    )
                    VintageCardButton(
                        label = if (libraryFav) "★ Favorite" else "☆ Favorite",
                        filled = false,
                        accent = libraryFav,
                        onClick = { onToggleLibraryFavorite(local) },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    VintageCardButton(
                        label = "◈ Details",
                        filled = true,
                        onClick = onOpenDetail,
                        modifier = Modifier.weight(1f),
                    )
                    if (game.qid != null) {
                        VintageCardButton(
                            label = if (catalogFav) "★ Saved" else "☆ Save",
                            filled = false,
                            accent = catalogFav,
                            onClick = { onToggleCatalogFavorite(game.qid) },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        VintageCardButton(
                            label = "◈ Source",
                            filled = false,
                            onClick = onOpenDetail,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VintageCardButton(
    label: String,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        filled -> NewsprintPalette.InkBlack
        accent -> NewsprintPalette.StampCrimson.copy(alpha = 0.14f)
        else -> NewsprintPalette.PaperBase
    }
    val border = when {
        focused -> NewsprintPalette.FocusOutline
        accent -> NewsprintPalette.StampCrimson
        else -> NewsprintPalette.RuleDark
    }
    val ink = when {
        filled -> NewsprintPalette.PaperCard
        accent -> NewsprintPalette.StampCrimson
        else -> NewsprintPalette.InkBlack
    }
    Box(
        modifier
            .clip(RoundedCornerShape(3.dp))
            .background(bg)
            .border(if (focused) 1.6.dp else 1.dp, border, RoundedCornerShape(3.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .semantics { role = Role.Button }
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = ink,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 9.5.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewspaperDirectoryFooter(
    almanac: YearInReview,
    eraBundle: HistoricalEraBundle,
    selectedPlatform: String?,
    fetchingPlatform: String?,
    dispatch: OnlineYearDispatch?,
    openDesc: String,
    onFetchPlatform: (String) -> Unit,
    onOpenLink: (AlmanacLink) -> Unit,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val eraPlatforms = listOfNotNull(selectedPlatform).ifEmpty { eraPlatformsForYear(almanac.year) }.take(6)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        eraPlatforms.forEach { pId ->
            val busy = fetchingPlatform == pId
            val sysName = SearchLibrary.systemName(pId)
            InteractiveNewsChip(
                label = if (busy) "Fetching $sysName…" else "Fetch $sysName",
                subtitle = if (busy) "Downloading Wikidata Catalog" else "Download Offline Catalog",
                desc = openDesc,
            ) {
                onFetchPlatform(pId)
            }
        }
    }

    NewspaperArchivePrintAndHardware(
        hardware = eraBundle.hardware,
        prints = eraBundle.prints,
        openDesc = openDesc,
        onSelectDetail = onSelectDetail,
    )

    NewspaperDividerRule()

    BasicText(
        text = "ARCHIVE & REFERENCE DIRECTORY (OPENS IN BROWSER)",
        style = TextStyle(
            color = NewsprintPalette.InkBlack,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Black,
            fontSize = 11.sp,
            letterSpacing = 1.0.sp,
        ),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        almanac.links.forEach { link ->
            InteractiveNewsChip(label = "${link.label} ↗", subtitle = link.subtitle, desc = openDesc) {
                onOpenLink(link)
            }
        }
    }
    val provText = buildString {
        append("Provenance: Bundled Offline Multi-Source Historical Archive ")
        append("(GPS GACN CC0, MADB v1.2.22, GameDB CC0, Wikidata CC0, MusicBrainz CC0) + ")
        append("Bundled Almanac (${almanac.year})")
        if (dispatch != null) append(" + ${dispatch.sourceName}")
    }
    BasicText(
        text = provText,
        style = TextStyle(color = NewsprintPalette.InkMuted, fontSize = 10.sp, fontStyle = FontStyle.Italic),
    )
}

@Composable
private fun NewspaperArchivePrintAndHardware(
    hardware: List<HistoricalArchiveRecord>,
    prints: List<HistoricalArchiveRecord>,
    openDesc: String,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
) {
    val rows = hardware.take(4) + prints.take(5)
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
            val price = rec.originalPrice?.let { " · $it" }.orEmpty()
            val sub = "${rec.formattedDate()}$price · ${rec.primaryProviderName} · Inspect Source ▸"
            InteractiveNewsRow(badge = badge, title = rec.readableTitle(), subtitle = sub, desc = openDesc) {
                onSelectDetail(TimeMachineAlmanac.detailForArchiveRecord(rec))
            }
        }
    }
}

/** Ink-printed editorial line item with subtle ruled bottom border so articles feel printed onto the paper itself. */
@Composable
internal fun InteractiveNewsRow(
    badge: String,
    title: String,
    subtitle: String,
    desc: String,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (focused) NewsprintPalette.InkWashWarm else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, NewsprintPalette.FocusOutline) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(onClick = onClick)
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
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(onClick = onClick)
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
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
