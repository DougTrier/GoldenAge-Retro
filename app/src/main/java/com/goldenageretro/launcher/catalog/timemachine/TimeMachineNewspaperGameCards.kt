/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.content.Context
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Truthful locally scraped metadata for owned library cards on the current broadsheet page (zero fabrication). */
internal data class LocalCardMeta(
    val summary: String? = null,
    val genre: String? = null,
    val players: String? = null,
    val publisher: String? = null,
)

private val CARD_ROM_EXT_RE = Regex(
    """\.(?:nes|fds|sfc|smc|n64|z64|v64|gb|gbc|gba|nds|3ds|cia|cci|nsp|xci|rvz|gcm|iso|xiso|wbfs|wua|wud|wux|""" +
        """chd|cso|pbp|bin|cue|img|mdf|gdi|cdi|nrg|m3u|md|gen|smd|sms|gg|sg|pce|col|a26|a52|a78|lnx|j64|z80|""" +
        """tap|tzx|dsk|adf|ps3folder|vpk|pkg|swf|dosz|scummvm|p8|tic|zip|7z|rar)$""",
    RegexOption.IGNORE_CASE,
)
private val CARD_DUMP_BRACKETS_RE = Regex(
    """\s*\[(?:!|[abcfhopt]\d*|t[+-][^]]*|bios|unl|unlicensed|hack[^]]*|""" +
        """proto[^]]*|beta[^]]*|demo[^]]*|sample[^]]*|pd)\]""",
    RegexOption.IGNORE_CASE,
)
private val CARD_TRAILING_PAREN_RE = Regex("""(?:\s*\([^)]*\))+$""")

internal fun localCardMetaKeys(pageItems: List<TemporalGameMatch>): List<UUID> =
    pageItems.mapNotNull { it.localGame?.gameId }

/** Deterministic responsive column count for vintage broadsheet game cards (no nested SubcomposeLayout). */
internal fun newspaperCardGridColumns(availableWidthDp: Float): Int = when {
    availableWidthDp >= 460f -> 3
    availableWidthDp >= 290f -> 2
    else -> 1
}

/** Strips ROM extensions, dump flags (`[a1]`, `[!]`), and trailing `(1982)`/`(USA)` tags for clean newspaper print. */
internal fun cleanNewspaperGameTitle(raw: String): String {
    val noExt = raw.trim().replace(CARD_ROM_EXT_RE, "")
    val noBrackets = noExt.replace(CARD_DUMP_BRACKETS_RE, "").trim()
    val cleaned = noBrackets.replace(CARD_TRAILING_PAREN_RE, "").trim()
    return cleaned.takeIf { it.length >= 2 } ?: noBrackets.ifBlank { raw.trim() }
}

private suspend fun loadLocalCardMeta(
    context: Context,
    pageItems: List<TemporalGameMatch>,
): Map<UUID, LocalCardMeta> = withContext(Dispatchers.IO) {
    val dir = File(context.applicationContext.filesDir, "scraped")
    if (!dir.isDirectory) return@withContext emptyMap()
    val out = HashMap<UUID, LocalCardMeta>(pageItems.size)
    for (item in pageItems) {
        val id = item.localGame?.gameId ?: continue
        val file = File(File(dir, id.toString()), "details.json")
        if (!file.isFile || file.length() !in 1L..65_536L) continue
        val meta = runCatching {
            val obj = ScreenScraperJson.parseObject(file.readText())
            val desc = obj.optString("description").trim()
                .ifEmpty { obj.optString("summary").trim() }
                .replace(Regex("\\s+"), " ")
                .take(110)
                .takeIf { it.isNotEmpty() }
            val genre = obj.optString("genre").trim().substringBefore(',').substringBefore('/').trim()
                .takeIf { it.isNotEmpty() }
            val players = obj.optString("players").trim().takeIf { it.isNotEmpty() }
            val pub = obj.optString("publisher").trim().takeIf { it.isNotEmpty() }
            LocalCardMeta(summary = desc, genre = genre, players = players, publisher = pub)
        }.getOrNull()
        if (meta != null) out[id] = meta
    }
    out
}

/**
 * PAGE 4+ — AUTHENTIC VINTAGE LETTERPRESS GAME PAGES (12 TRANSPARENT-INTERIOR SCALLOPED CARDS PER PAGE)
 * Modeled directly on GoldenAge Retro's vintage broadsheet print layout using genuine RGBA sprites.
 */
@Composable
internal fun NewspaperGamesAndSourcesPage(
    almanac: YearInReview,
    destLabel: String,
    items: List<TemporalGameMatch>,
    isLoadingGames: Boolean,
    gamePageIndex: Int,
    gamePageCount: Int,
    chromeCollapsed: Boolean,
    favorites: Set<String>,
    eraBundle: HistoricalEraBundle,
    selectedPlatform: String?,
    fetchingPlatform: String?,
    dispatch: OnlineYearDispatch?,
    onFetchPlatform: (String) -> Unit,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleCatalogFavorite: (String) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    onTurnNextPage: () -> Unit,
    onOpenLink: (AlmanacLink) -> Unit,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
    isSpotlightEdition: Boolean = false,
    hasExactDay: Boolean = false,
    arrivedMonth: Int? = null,
) {
    val context = LocalContext.current
    val openDesc = stringResource(R.string.tm_a11y_open_link)
    val ownedCount = remember(items) { items.count { it.inLibrary } }
    val pageItems = remember(items, gamePageIndex) {
        items.drop(gamePageIndex * NEWSPAPER_GAMES_PER_PAGE).take(NEWSPAPER_GAMES_PER_PAGE)
    }
    val ownedOnPage = remember(pageItems) { pageItems.count { it.inLibrary } }
    val isLastGamePage = gamePageIndex >= (gamePageCount - 1).coerceAtLeast(0)
    // Games pages list monthly/annual releases; never claim every title released on a single spotlight day.
    val gamesPeriodLabel = if (hasExactDay && arrivedMonth != null) {
        val mName = TimeMachineAlmanac.FULL_MONTH_NAMES[arrivedMonth.coerceIn(1, 12) - 1]
        "$mName ${almanac.year}"
    } else {
        destLabel
    }
    val localMetaKeys = remember(pageItems) { localCardMetaKeys(pageItems) }
    var localMeta by remember(localMetaKeys) { mutableStateOf<Map<UUID, LocalCardMeta>>(emptyMap()) }
    LaunchedEffect(localMetaKeys) {
        localMeta = loadLocalCardMeta(context, pageItems)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 54.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        InnerGamesBroadsheetHeader(
            almanac = almanac,
            destLabel = gamesPeriodLabel,
            ownedCount = ownedCount,
            ownedOnPage = ownedOnPage,
            totalItems = items.size,
            pageItemsSize = pageItems.size,
            gamePageIndex = gamePageIndex,
            gamePageCount = gamePageCount,
            chromeCollapsed = chromeCollapsed,
            isSpotlightEdition = isSpotlightEdition,
            hasExactDay = hasExactDay,
        )

        if (pageItems.isNotEmpty()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val showLeftRail = maxWidth >= 640.dp
                val gridWidth = if (showLeftRail) maxWidth - 164.dp else maxWidth
                val cols = newspaperCardGridColumns(gridWidth.value)
                if (showLeftRail) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                val ruleX = 148.dp.toPx() + 8.dp.toPx()
                                drawLine(
                                    color = NewsprintPalette.RuleLight,
                                    start = Offset(ruleX, 0f),
                                    end = Offset(ruleX, size.height),
                                    strokeWidth = 1.dp.toPx(),
                                )
                            },
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        InnerGamesEditorialLeftRail(
                            almanac = almanac,
                            destLabel = gamesPeriodLabel,
                            pageItemsCount = pageItems.size,
                            ownedOnPage = ownedOnPage,
                            modifier = Modifier.width(148.dp),
                        )
                        NewspaperGameCardGrid(
                            pageItems = pageItems,
                            cols = cols,
                            localMeta = localMeta,
                            favorites = favorites,
                            openDesc = openDesc,
                            onPlayLocalGame = onPlayLocalGame,
                            onToggleCatalogFavorite = onToggleCatalogFavorite,
                            onToggleLibraryFavorite = onToggleLibraryFavorite,
                            onSelectDetail = onSelectDetail,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    NewspaperGameCardGrid(
                        pageItems = pageItems,
                        cols = cols,
                        localMeta = localMeta,
                        favorites = favorites,
                        openDesc = openDesc,
                        onPlayLocalGame = onPlayLocalGame,
                        onToggleCatalogFavorite = onToggleCatalogFavorite,
                        onToggleLibraryFavorite = onToggleLibraryFavorite,
                        onSelectDetail = onSelectDetail,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (!isLastGamePage) {
                InnerGamesBottomRibbon(
                    destLabel = gamesPeriodLabel,
                    allOwnedOnPage = ownedOnPage == pageItems.size,
                    nextPageNum = gamePageIndex + 5,
                    onTurnNextPage = onTurnNextPage,
                )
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
                    text = if (isLoadingGames) {
                        "Loading games for $gamesPeriodLabel…"
                    } else {
                        "No games matched $gamesPeriodLabel yet. Tap any active ${almanac.year} console below " +
                            "to pull verified releases offline:"
                    },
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
private fun InnerGamesBroadsheetHeader(
    almanac: YearInReview,
    destLabel: String,
    ownedCount: Int,
    ownedOnPage: Int,
    totalItems: Int,
    pageItemsSize: Int,
    gamePageIndex: Int,
    gamePageCount: Int,
    chromeCollapsed: Boolean,
    isSpotlightEdition: Boolean = false,
    hasExactDay: Boolean = false,
) {
    val badgeBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_BADGE_ARCHIVE)
    val mastheadBmp = rememberTimeMachineSprite(
        if (isSpotlightEdition) TimeMachineAssetKeys.NP_MASTHEAD_LARGE else TimeMachineAssetKeys.NP_MASTHEAD_COMPACT,
    )
    val ribbonBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_RIBBON_CURVED)
    val laurelL = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_LAUREL_LEFT)
    val laurelR = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_LAUREL_RIGHT)
    val pageHeadline = when {
        totalItems == 0 -> "$destLabel — Games Archive"
        ownedOnPage > 0 && ownedOnPage == pageItemsSize -> "$destLabel — Games in Your Library"
        ownedCount > 0 -> "$destLabel — Library & Era Releases"
        else -> "$destLabel — Historical Releases"
    }
    val subDeck = when {
        totalItems == 0 -> "NO MATCHING TITLES YET — FETCH SYSTEMS BELOW"
        ownedCount > 0 ->
            "$ownedCount IN YOUR LIBRARY  •  $totalItems ERA RELEASES  •  PAGE ${gamePageIndex + 1} OF $gamePageCount"
        else ->
            "$totalItems VERIFIED RELEASES · ${destLabel.uppercase()} · PAGE ${gamePageIndex + 1} OF $gamePageCount"
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 540.dp
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            InnerGamesMastheadBanner(
                badgeBmp = badgeBmp,
                mastheadBmp = mastheadBmp,
                ribbonBmp = ribbonBmp,
                gamePageIndex = gamePageIndex,
                gamePageCount = gamePageCount,
                compact = compact,
                chromeCollapsed = chromeCollapsed,
                isSpotlightEdition = isSpotlightEdition,
                hasExactDay = hasExactDay,
            )

            Box(Modifier.fillMaxWidth().height(1.2.dp).background(NewsprintPalette.InkBlack))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BasicText(
                    text = "VOL. ${almanac.year}",
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 8.5.sp,
                    ),
                    maxLines = 1,
                )
                if (!compact) {
                    BasicText(
                        text = "RETRO GAMES  •  CLASSIC SYSTEMS  •  LIBRARY COLLECTION",
                        style = TextStyle(
                            color = NewsprintPalette.InkMuted,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 8.5.sp,
                            letterSpacing = 0.6.sp,
                        ),
                        maxLines = 1,
                    )
                }
                BasicText(
                    text = destLabel.uppercase(),
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 8.5.sp,
                    ),
                    maxLines = 1,
                )
            }
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleDark))

            // Laurel-framed vintage headline matching the broadsheet mockup
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                val laurelSz = if (compact) 20.dp else 26.dp
                if (laurelL != null) {
                    Image(laurelL, null, contentScale = ContentScale.Fit, modifier = Modifier.size(laurelSz))
                }
                BasicText(
                    text = pageHeadline,
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontStyle = FontStyle.Italic,
                        fontSize = if (compact) 16.sp else 20.sp,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = if (compact) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(horizontal = 6.dp),
                )
                if (laurelR != null) {
                    Image(laurelR, null, contentScale = ContentScale.Fit, modifier = Modifier.size(laurelSz))
                }
            }
            Box(Modifier.fillMaxWidth().height(0.7.dp).background(NewsprintPalette.RuleLight))
            BasicText(
                text = subDeck,
                style = TextStyle(
                    color = NewsprintPalette.InkBody,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 8.5.sp,
                    letterSpacing = 0.8.sp,
                    textAlign = TextAlign.Center,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            DoubleInkRule()
        }
    }
}

@Composable
private fun InnerGamesMastheadBanner(
    badgeBmp: ImageBitmap?,
    mastheadBmp: ImageBitmap?,
    ribbonBmp: ImageBitmap?,
    gamePageIndex: Int,
    gamePageCount: Int,
    compact: Boolean,
    chromeCollapsed: Boolean,
    isSpotlightEdition: Boolean = false,
    hasExactDay: Boolean = false,
) {
    val archiveBadge: @Composable () -> Unit = {
        val sz = if (compact) {
            Modifier.size(width = 74.dp, height = 34.dp)
        } else {
            Modifier.size(width = 78.dp, height = 40.dp)
        }
        Box(sz, contentAlignment = Alignment.Center) {
            if (badgeBmp != null) {
                Image(badgeBmp, null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            }
            BasicText(
                text = "GoldenAge\nArchive",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (compact) 8.sp else 8.5.sp,
                    lineHeight = if (compact) 9.sp else 9.5.sp,
                    textAlign = TextAlign.Center,
                ),
            )
        }
    }
    val pageRibbon: @Composable () -> Unit = {
        val sz = if (compact) {
            Modifier.size(width = 108.dp, height = 34.dp)
        } else {
            Modifier.size(width = 112.dp, height = 38.dp)
        }
        Box(sz, contentAlignment = Alignment.Center) {
            if (ribbonBmp != null) {
                Image(ribbonBmp, null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            }
            BasicText(
                text = "Games Pg ${gamePageIndex + 1}/$gamePageCount",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontStyle = FontStyle.Italic,
                    fontSize = if (compact) 8.5.sp else 9.sp,
                    textAlign = TextAlign.Center,
                ),
                modifier = Modifier.padding(bottom = if (compact) 3.dp else 4.dp),
            )
        }
    }
    if (compact) {
        Column(
            Modifier.fillMaxWidth().padding(top = if (chromeCollapsed) 32.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (isSpotlightEdition) {
                PocketWatchDailyMastheadFlag(
                    mastheadBmp = mastheadBmp,
                    hasExactDay = hasExactDay,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (mastheadBmp != null) {
                NewsprintInkSprite(
                    bitmap = mastheadBmp,
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                )
            } else {
                BasicText(
                    text = "GoldenAge Retro Year in Review",
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                archiveBadge()
                pageRibbon()
            }
        }
    } else {
        Row(
            Modifier.fillMaxWidth().padding(end = if (chromeCollapsed) 92.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            archiveBadge()
            if (isSpotlightEdition) {
                PocketWatchDailyMastheadFlag(
                    mastheadBmp = mastheadBmp,
                    hasExactDay = hasExactDay,
                    compact = true,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
            } else if (mastheadBmp != null) {
                NewsprintInkSprite(
                    bitmap = mastheadBmp,
                    modifier = Modifier.weight(1f).height(44.dp).padding(horizontal = 8.dp),
                )
            } else {
                BasicText(
                    text = "GoldenAge Retro Year in Review",
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 18.sp,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
            pageRibbon()
        }
    }
}

@Composable
private fun InnerGamesEditorialLeftRail(
    almanac: YearInReview,
    destLabel: String,
    pageItemsCount: Int,
    ownedOnPage: Int,
    modifier: Modifier = Modifier,
) {
    val joystickBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_JOYSTICK)
    val flourishBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_FLOURISH)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        BasicText(
            text = "This Era\nin Gaming",
            style = TextStyle(
                color = NewsprintPalette.InkBlack,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontStyle = FontStyle.Italic,
                fontSize = 14.sp,
                lineHeight = 16.sp,
            ),
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(NewsprintPalette.RuleDark))
        BasicText(
            text = "▪ ${almanac.eraTag}: ${almanac.headline}",
            style = TextStyle(
                color = NewsprintPalette.InkBody,
                fontFamily = FontFamily.Serif,
                fontSize = 10.sp,
                lineHeight = 14.sp,
            ),
        )
        if (flourishBmp != null) {
            Image(flourishBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(12.dp))
        } else {
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
        }
        BasicText(
            text = "Library\nFocus",
            style = TextStyle(
                color = NewsprintPalette.InkBlack,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontStyle = FontStyle.Italic,
                fontSize = 14.sp,
                lineHeight = 16.sp,
            ),
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(NewsprintPalette.RuleDark))
        val focusCopy = if (ownedOnPage > 0) {
            "This page lists $pageItemsCount titles from $destLabel ($ownedOnPage ready to play in your library)."
        } else {
            "Showing $pageItemsCount verified releases from $destLabel. Tap any card for guides, videos & provenance."
        }
        BasicText(
            text = focusCopy,
            style = TextStyle(
                color = NewsprintPalette.InkBody,
                fontFamily = FontFamily.Serif,
                fontSize = 10.sp,
                lineHeight = 14.sp,
            ),
        )
        if (joystickBmp != null) {
            Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                Image(joystickBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(64.dp))
            }
        }
        Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
        BasicText(
            text = "Collector's\nNote",
            style = TextStyle(
                color = NewsprintPalette.InkBlack,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontStyle = FontStyle.Italic,
                fontSize = 13.5.sp,
                lineHeight = 15.5.sp,
            ),
        )
        BasicText(
            text = almanac.industryUpcoming.ifBlank { almanac.musicVibe },
            style = TextStyle(
                color = NewsprintPalette.InkBody,
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                fontSize = 9.5.sp,
                lineHeight = 13.5.sp,
            ),
            maxLines = 6,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun NewspaperGameCardGrid(
    pageItems: List<TemporalGameMatch>,
    cols: Int,
    localMeta: Map<UUID, LocalCardMeta>,
    favorites: Set<String>,
    openDesc: String,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleCatalogFavorite: (String) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    onSelectDetail: (NewspaperClippingDetail) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        pageItems.chunked(cols.coerceAtLeast(1)).forEach { rowItems ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { game ->
                    val local = game.localGame
                    VintageNewspaperGameCard(
                        game = game,
                        meta = local?.let { localMeta[it.gameId] },
                        catalogFav = game.qid != null && game.qid in favorites,
                        libraryFav = local?.favorite == true,
                        openDesc = openDesc,
                        onOpenDetail = { onSelectDetail(TimeMachineAlmanac.detailForGame(game)) },
                        onPlayLocalGame = onPlayLocalGame,
                        onToggleCatalogFavorite = onToggleCatalogFavorite,
                        onToggleLibraryFavorite = onToggleLibraryFavorite,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(cols.coerceAtLeast(1) - rowItems.size) {
                    Box(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Authentic transparent-interior 9-slice Victorian scalloped letterpress game card:
 * lets the aged broadsheet paper grain show directly through every card, framed with the real
 * scalloped corner/edge sprites, distressed dark-sepia `Platform | Year` capsule, truthful local/archive
 * metadata, woodcut icons, and real distressed `▶ Play` + `☆/★ Favorite` letterpress stamps.
 */
@Composable
private fun VintageNewspaperGameCard(
    game: TemporalGameMatch,
    meta: LocalCardMeta?,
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
    val tl = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_CORNER_TL)
    val tr = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_CORNER_TR)
    val bl = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_CORNER_BL)
    val br = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_CORNER_BR)
    val edgeH = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_EDGE_H)
    val edgeV = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_EDGE_V)
    val pillDark = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_PILL_DARK)
    val padIcon = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_ICON_GAMEPAD)
    val p1Icon = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_ICON_P1)
    val p2Icon = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_ICON_P2)

    val displayTitle = remember(game.title) { cleanNewspaperGameTitle(game.title) }
    val dateTag = remember(game.releaseYear, game.releaseMonth, game.yearOnlyPrecision) {
        val m = game.releaseMonth?.takeIf { it in 1..12 }
        if (m != null && !game.yearOnlyPrecision) {
            "${TimeMachineAlmanac.FULL_MONTH_NAMES[m - 1].take(3)} ${game.releaseYear}"
        } else {
            "${game.releaseYear}"
        }
    }
    val blurb = remember(game, meta) {
        meta?.summary ?: buildList {
            val rawPub = game.publisher ?: meta?.publisher
            rawPub?.takeIf { it.isNotBlank() }
                ?.let { readableHistoricalPublisher(it, omitUnmappedKanji = true) }
                ?.let(::add)
            game.region?.takeIf { it != "UNSPECIFIED" }?.let { "Region: $it" }?.let(::add)
            game.originalPrice?.takeIf { it.isNotBlank() }
                ?.let { "MSRP ${readableHistoricalPrice(it)}" }
                ?.let(::add)
            if (isEmpty()) {
                val fallback = if (game.inLibrary) {
                    "Ready to play from your GoldenAge Retro library."
                } else {
                    "Documented ${game.releaseYear} release."
                }
                add(fallback)
            }
        }.joinToString(" · ")
    }
    val leftTag = meta?.genre ?: game.primaryProviderName ?: if (game.inLibrary) "Library" else "Archive"
    val rightTag = meta?.players
        ?: game.region?.takeIf { it != "UNSPECIFIED" }
        ?: if (game.inLibrary) "Owned" else "${game.releaseYear}"
    val multiPlayers = meta?.players?.any { it in '2'..'9' } == true

    Box(
        modifier
            .background(if (focused) NewsprintPalette.InkWashWarm else Color.Transparent)
            .drawBehind {
                drawVictorianCardFrame(tl, tr, bl, br, edgeH, edgeV)
            }
            .then(
                if (focused) Modifier.border(1.5.dp, NewsprintPalette.FocusOutline, RoundedCornerShape(4.dp))
                else Modifier,
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = openDesc
            }
            .clickable(onClick = onOpenDetail)
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.fillMaxWidth().height(34.dp), contentAlignment = Alignment.Center) {
                BasicText(
                    text = displayTitle,
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontStyle = FontStyle.Italic,
                        fontSize = 14.sp,
                        lineHeight = 16.sp,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // Tightly centered Platform | Year inside real distressed dark sepia capsule
            Box(
                Modifier.fillMaxWidth().height(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (pillDark != null) {
                    Image(pillDark, null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                } else {
                    Box(Modifier.fillMaxSize().background(Color(0xFF2E2216), RoundedCornerShape(10.dp)))
                }
                BasicText(
                    text = "${game.platformName} | $dateTag",
                    style = TextStyle(
                        color = NewsprintPalette.PaperCard,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 8.8.sp,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
            BasicText(
                text = blurb,
                style = TextStyle(
                    color = NewsprintPalette.InkBody,
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    fontSize = 9.5.sp,
                    lineHeight = 12.5.sp,
                    textAlign = TextAlign.Center,
                ),
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(NewsprintPalette.RuleLight))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (padIcon != null) {
                    Image(padIcon, null, contentScale = ContentScale.Fit, modifier = Modifier.size(13.dp))
                }
                BasicText(
                    text = " $leftTag",
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 8.8.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                BasicText(
                    text = "  |  ",
                    style = TextStyle(color = NewsprintPalette.RuleLight, fontSize = 9.sp),
                )
                val pIcon = if (multiPlayers) p2Icon else p1Icon
                if (pIcon != null) {
                    Image(pIcon, null, contentScale = ContentScale.Fit, modifier = Modifier.size(11.dp))
                }
                BasicText(
                    text = " $rightTag",
                    style = TextStyle(
                        color = NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 8.8.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            VintageCardActionRow(
                local = local,
                qid = game.qid,
                libraryFav = libraryFav,
                catalogFav = catalogFav,
                pillDark = pillDark,
                onPlayLocalGame = onPlayLocalGame,
                onToggleLibraryFavorite = onToggleLibraryFavorite,
                onToggleCatalogFavorite = onToggleCatalogFavorite,
                onOpenDetail = onOpenDetail,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawVictorianCardFrame(
    tl: ImageBitmap?,
    tr: ImageBitmap?,
    bl: ImageBitmap?,
    br: ImageBitmap?,
    edgeH: ImageBitmap?,
    edgeV: ImageBitmap?,
) {
    val w = size.width.roundToInt().coerceAtLeast(1)
    val h = size.height.roundToInt().coerceAtLeast(1)
    if (tl == null || tr == null || bl == null || br == null || edgeH == null || edgeV == null) {
        drawRect(color = NewsprintPalette.RuleDark, style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
        return
    }
    val cw = (22.dp.toPx()).roundToInt().coerceAtMost(w / 2)
    val ch = (20.dp.toPx()).roundToInt().coerceAtMost(h / 2)
    val edgeThickH = (5.dp.toPx()).roundToInt().coerceAtLeast(2)
    val edgeThickV = (5.dp.toPx()).roundToInt().coerceAtLeast(2)
    // Top & bottom connecting horizontal double-ink rules
    val midW = (w - cw * 2).coerceAtLeast(0)
    if (midW > 0) {
        drawImage(edgeH, dstOffset = IntOffset(cw, 0), dstSize = IntSize(midW, edgeThickH))
        drawImage(edgeH, dstOffset = IntOffset(cw, h - edgeThickH), dstSize = IntSize(midW, edgeThickH))
    }
    // Left & right connecting vertical double-ink rules
    val midH = (h - ch * 2).coerceAtLeast(0)
    if (midH > 0) {
        drawImage(edgeV, dstOffset = IntOffset(0, ch), dstSize = IntSize(edgeThickV, midH))
        drawImage(edgeV, dstOffset = IntOffset(w - edgeThickV, ch), dstSize = IntSize(edgeThickV, midH))
    }
    // Four symmetrical scalloped Victorian corner sprites
    drawImage(tl, dstOffset = IntOffset(0, 0), dstSize = IntSize(cw, ch))
    drawImage(tr, dstOffset = IntOffset(w - cw, 0), dstSize = IntSize(cw, ch))
    drawImage(bl, dstOffset = IntOffset(0, h - ch), dstSize = IntSize(cw, ch))
    drawImage(br, dstOffset = IntOffset(w - cw, h - ch), dstSize = IntSize(cw, ch))
}

@Composable
private fun VintageCardActionRow(
    local: LibraryGamePreview?,
    qid: String?,
    libraryFav: Boolean,
    catalogFav: Boolean,
    pillDark: ImageBitmap?,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    onToggleCatalogFavorite: (String) -> Unit,
    onOpenDetail: () -> Unit,
) {
    val playDark = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_BTN_PLAY_DARK)
    val playLight = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_BTN_PLAY_LIGHT)
    val favOff = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_BTN_FAV_OFF)
    val favOn = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_BTN_FAV_ON)
    val favDark = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_BTN_FAV_DARK)

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (local != null) {
            VintageSpriteStampButton(
                normalBmp = playDark,
                focusedBmp = playLight,
                fallbackLabel = "▶ Play",
                filled = true,
                desc = "Play ${local.title}",
                onClick = { onPlayLocalGame(local) },
                modifier = Modifier.weight(1f),
            )
            VintageSpriteStampButton(
                normalBmp = if (libraryFav) favOn else favOff,
                focusedBmp = favDark,
                fallbackLabel = if (libraryFav) "★ Favorite" else "☆ Favorite",
                filled = false,
                desc = if (libraryFav) "Remove from Favorites" else "Add to Favorites",
                onClick = { onToggleLibraryFavorite(local) },
                modifier = Modifier.weight(1f),
            )
        } else {
            VintageTextStampButton(
                label = "◈ Details",
                bgBmp = pillDark,
                filled = true,
                onClick = onOpenDetail,
                modifier = Modifier.weight(1f),
            )
            if (qid != null) {
                VintageTextStampButton(
                    label = if (catalogFav) "★ Saved" else "☆ Save",
                    bgBmp = null,
                    filled = false,
                    accent = catalogFav,
                    onClick = { onToggleCatalogFavorite(qid) },
                    modifier = Modifier.weight(1f),
                )
            } else {
                VintageTextStampButton(
                    label = "◈ Source",
                    bgBmp = null,
                    filled = false,
                    onClick = onOpenDetail,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun VintageSpriteStampButton(
    normalBmp: ImageBitmap?,
    focusedBmp: ImageBitmap?,
    fallbackLabel: String,
    filled: Boolean,
    desc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val activeBmp = if (focused && focusedBmp != null) focusedBmp else normalBmp
    Box(
        modifier
            .height(26.dp)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (activeBmp != null) {
            Image(
                bitmap = activeBmp,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(if (filled) Color(0xFF2E2216) else Color.Transparent, RoundedCornerShape(4.dp))
                    .border(1.dp, NewsprintPalette.RuleDark, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = fallbackLabel,
                    style = TextStyle(
                        color = if (filled) NewsprintPalette.PaperCard else NewsprintPalette.InkBlack,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.5.sp,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun VintageTextStampButton(
    label: String,
    bgBmp: ImageBitmap?,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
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
            .height(26.dp)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .semantics { role = Role.Button }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bgBmp != null) {
            Image(bgBmp, null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        } else {
            val bgColor = when {
                filled -> Color(0xFF2E2216)
                focused -> NewsprintPalette.InkWashWarm
                else -> Color.Transparent
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(bgColor, RoundedCornerShape(4.dp))
                    .border(if (focused) 1.6.dp else 1.dp, border, RoundedCornerShape(4.dp)),
            )
        }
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
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun InnerGamesBottomRibbon(
    destLabel: String,
    allOwnedOnPage: Boolean,
    nextPageNum: Int,
    onTurnNextPage: () -> Unit,
) {
    val ribbonBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_RIBBON_DARK)
    val arrowBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_ARROW_RIGHT)
    val nextDesc = stringResource(R.string.tm_a11y_np_next)
    val ribbonText = if (allOwnedOnPage) {
        "${destLabel.uppercase()} — LIBRARY COLLECTION"
    } else {
        "${destLabel.uppercase()} — GAMES EDITION"
    }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        DoubleInkRule()
        Row(
            Modifier
                .fillMaxWidth()
                .semantics {
                    role = Role.Button
                    contentDescription = nextDesc
                }
                .clickable(onClick = onTurnNextPage)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.height(26.dp), contentAlignment = Alignment.Center) {
                if (ribbonBmp != null) {
                    Image(
                        ribbonBmp,
                        null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.matchParentSize(),
                    )
                } else {
                    Box(Modifier.matchParentSize().background(Color(0xFF2E2216)))
                }
                BasicText(
                    text = ribbonText,
                    style = TextStyle(
                        color = NewsprintPalette.PaperCard,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 9.5.sp,
                        letterSpacing = 0.7.sp,
                    ),
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }
            BasicText(
                text = "More $destLabel releases on Page $nextPageNum",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.5.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (arrowBmp != null) {
                Image(arrowBmp, null, contentScale = ContentScale.Fit, modifier = Modifier.size(14.dp))
            } else {
                BasicText("→", style = TextStyle(color = NewsprintPalette.InkBlack, fontSize = 12.sp))
            }
        }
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
    val ruleFleur = rememberTimeMachineSprite(TimeMachineAssetKeys.NP_CARD_RULE_FLEUR)
    if (ruleFleur != null) {
        Image(ruleFleur, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(18.dp))
    } else {
        NewspaperDividerRule()
    }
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
