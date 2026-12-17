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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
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
import com.goldenageretro.persistence.LibraryGamePreview
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lifts warm cream/parchment sprite halos (`rgb ~220, 195, 158`) cleanly to pure white (`255, 255, 255`)
 * while keeping dark charcoal ink deep, so drawing with [BlendMode.Multiply] absorbs ONLY the ink
 * directly into the underlying newsprint paper fibers with zero rectangular sticker border.
 */
private val NEWSPRINT_INK_SPRITE_FILTER: ColorFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            1.28f, 0f, 0f, 0f, -18f,
            0f, 1.44f, 0f, 0f, -20f,
            0f, 0f, 1.78f, 0f, -22f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

/**
 * Converts full-color modern game box art into warm high-contrast grayscale newsprint ink so
 * [BlendMode.Multiply] prints the artwork authentically into the aged broadsheet fibers
 * (matching 1980s/90s Bradlees & Dixons newspaper ads).
 */
private val NEWSPRINT_HALFTONE_ART_FILTER: ColorFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            0.38f, 0.72f, 0.14f, 0f, -10f,
            0.35f, 0.68f, 0.13f, 0f, -14f,
            0.31f, 0.60f, 0.12f, 0f, -20f,
            0f, 0f, 0f, 0.94f, 0f,
        ),
    ),
)

/**
 * Draws a parchment-backed newspaper sprite directly into the broadsheet fibers using white-point lift
 * plus [BlendMode.Multiply], eliminating the pasted-sticker halo around mastheads, ribbons, and numerals.
 * Optional [srcTopFraction]/[srcBottomFraction] crops a horizontal slice (e.g. just "GoldenAge Retro").
 */
@Composable
internal fun NewsprintInkSprite(
    bitmap: ImageBitmap,
    modifier: Modifier = Modifier,
    srcTopFraction: Float = 0f,
    srcBottomFraction: Float = 1f,
) {
    Canvas(modifier) {
        val srcTop = (bitmap.height * srcTopFraction.coerceIn(0f, 0.98f)).roundToInt()
        val srcBottom = (bitmap.height * srcBottomFraction.coerceIn(0.02f, 1f)).roundToInt()
        val srcH = (srcBottom - srcTop).coerceAtLeast(1)
        val srcW = bitmap.width.coerceAtLeast(1)
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        val scale = min(size.width / srcW.toFloat(), size.height / srcH.toFloat())
        val dstW = (srcW * scale).roundToInt().coerceAtLeast(1)
        val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)
        val dstX = ((size.width - dstW) * 0.5f).roundToInt()
        val dstY = ((size.height - dstH) * 0.5f).roundToInt()
        drawImage(
            image = bitmap,
            srcOffset = IntOffset(0, srcTop),
            srcSize = IntSize(srcW, srcH),
            dstOffset = IntOffset(dstX, dstY),
            dstSize = IntSize(dstW, dstH),
            colorFilter = NEWSPRINT_INK_SPRITE_FILTER,
            blendMode = BlendMode.Multiply,
        )
    }
}

/**
 * Broadsheet masthead flag for Pocket Watch game editions: keeps the genuine Blackletter "GoldenAge Retro"
 * logotype blended straight into the paper and replaces "Year in Review" with "DAILY NEWS" (exact day)
 * or "GAMING GAZETTE" (month/year edition).
 */
@Composable
internal fun PocketWatchDailyMastheadFlag(
    mastheadBmp: ImageBitmap?,
    hasExactDay: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val editionSubtitle = if (hasExactDay) "DAILY NEWS" else "GAMING GAZETTE"
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 2.dp),
    ) {
        if (mastheadBmp != null) {
            NewsprintInkSprite(
                bitmap = mastheadBmp,
                srcTopFraction = 0.02f,
                srcBottomFraction = 0.415f,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (compact) 28.dp else 34.dp),
            )
        } else {
            BasicText(
                text = "GoldenAge Retro",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = if (compact) 18.sp else 22.sp,
                    textAlign = TextAlign.Center,
                ),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.widthIn(min = 18.dp, max = 38.dp).height(1.dp).background(NewsprintPalette.InkBlack))
            BasicText(
                text = editionSubtitle,
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = if (compact) 13.5.sp else 16.sp,
                    letterSpacing = if (compact) 2.2.sp else 3.2.sp,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
            )
            Box(Modifier.widthIn(min = 18.dp, max = 38.dp).height(1.dp).background(NewsprintPalette.InkBlack))
        }
        if (mastheadBmp != null) {
            NewsprintInkSprite(
                bitmap = mastheadBmp,
                srcTopFraction = 0.78f,
                srcBottomFraction = 0.99f,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (compact) 9.dp else 11.dp),
            )
        }
    }
}

/**
 * Renders the game's actual local cover artwork on GPU as an authentic halftone vintage newspaper engraving
 * blended directly into the aged parchment fibers via [BlendMode.Multiply] plus a subtle 45-degree dot screen.
 */
@Composable
internal fun NewsprintHalftoneBoxArt(
    coverBitmap: ImageBitmap?,
    title: String,
    platformName: String,
    releaseDateDisplay: String,
    modifier: Modifier = Modifier,
    platformId: String? = null,
) {
    val consoleAsset = remember(platformId, platformName) {
        NewspaperConsoleArt.assetPathForPlatform(platformId = platformId, platformName = platformName)
    }
    val fallbackConsole = rememberTimeMachineSprite(consoleAsset)
    val aspect = remember(coverBitmap) {
        if (coverBitmap != null && coverBitmap.height > 0) {
            (coverBitmap.width.toFloat() / coverBitmap.height.toFloat()).coerceIn(0.68f, 1.45f)
        } else {
            1.15f
        }
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 220.dp)
                .border(1.3.dp, NewsprintPalette.RuleDark)
                .padding(2.dp)
                .border(0.6.dp, NewsprintPalette.RuleLight)
                .background(NewsprintPalette.InkWash)
                .padding(5.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (coverBitmap != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clipToBounds()
                        .drawWithCache {
                            val tilePx = 3.2.dp.toPx().roundToInt().coerceIn(4, 16)
                            val dotRadius = (tilePx * 0.21f).coerceAtLeast(0.9f)
                            val tileBitmap = ImageBitmap(tilePx, tilePx, ImageBitmapConfig.Argb8888)
                            val tileCanvas = ComposeCanvas(tileBitmap)
                            val dotPaint = Paint().apply {
                                color = NewsprintPalette.InkBlack.copy(alpha = 0.13f)
                                isAntiAlias = true
                            }
                            tileCanvas.drawCircle(Offset(tilePx * 0.25f, tilePx * 0.25f), dotRadius, dotPaint)
                            tileCanvas.drawCircle(Offset(tilePx * 0.75f, tilePx * 0.75f), dotRadius, dotPaint)
                            val halftoneBrush = ShaderBrush(
                                ImageShader(tileBitmap, TileMode.Repeated, TileMode.Repeated),
                            )
                            onDrawBehind {
                                if (size.width <= 1f || size.height <= 1f) return@onDrawBehind
                                val srcW = coverBitmap.width.coerceAtLeast(1)
                                val srcH = coverBitmap.height.coerceAtLeast(1)
                                val scale = min(size.width / srcW.toFloat(), size.height / srcH.toFloat())
                                val dstW = (srcW * scale).roundToInt().coerceAtLeast(1)
                                val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)
                                val dstX = ((size.width - dstW) * 0.5f).roundToInt()
                                val dstY = ((size.height - dstH) * 0.5f).roundToInt()

                                drawImage(
                                    image = coverBitmap,
                                    dstOffset = IntOffset(dstX, dstY),
                                    dstSize = IntSize(dstW, dstH),
                                    colorFilter = NEWSPRINT_HALFTONE_ART_FILTER,
                                    blendMode = BlendMode.Multiply,
                                )
                                drawRect(
                                    brush = halftoneBrush,
                                    topLeft = Offset(dstX.toFloat(), dstY.toFloat()),
                                    size = Size(dstW.toFloat(), dstH.toFloat()),
                                )
                            }
                        },
                )
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (fallbackConsole != null) {
                        NewsprintInkSprite(fallbackConsole, Modifier.height(64.dp).fillMaxWidth(0.55f))
                    }
                    BasicText(
                        text = platformName.uppercase(),
                        style = TextStyle(
                            color = NewsprintPalette.InkMuted,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.5.sp,
                            letterSpacing = 0.8.sp,
                        ),
                    )
                }
            }
        }
        BasicText(
            text = "$title — $platformName ($releaseDateDisplay)",
            style = TextStyle(
                color = NewsprintPalette.InkMuted,
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                fontSize = 8.8.sp,
                lineHeight = 11.5.sp,
                textAlign = TextAlign.Center,
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Center broadsheet column shown ONLY when the newspaper is opened from a Game Card's Antique Brass Pocket Watch.
 * Replaces ONLY [FrontPageGamingCenterColumn], keeping the left news/calendar rail, right column, and Pages 2..N intact.
 */
@Composable
internal fun FrontPagePocketWatchSpotlightColumn(
    focus: PocketWatchGameFocus,
    almanac: YearInReview,
    coverBitmap: ImageBitmap?,
    onlineProfile: PocketWatchOnlineProfile?,
    loadingProfile: Boolean,
    openDesc: String,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onToggleLibraryFavorite: (LibraryGamePreview) -> Unit,
    onOpenLink: (AlmanacLink) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isFavorite = focus.game.favorite == true
    val metaBits = remember(focus) {
        buildList {
            add(focus.platformName)
            add(focus.releaseDateDisplay)
            focus.publisher?.takeIf { it.isNotBlank() }?.let { add(it) }
            focus.genre?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.joinToString("  ·  ")
    }
    val refLinks = remember(focus, onlineProfile) {
        buildSpotlightReferenceLinks(focus, onlineProfile)
    }
    val storyText = remember(focus, onlineProfile, almanac) {
        when {
            onlineProfile != null && onlineProfile.summary.isNotBlank() -> onlineProfile.summary
            !focus.localDescription.isNullOrBlank() -> focus.localDescription
            focus.isEraEstimate -> "No verified game history is available for this title. ${focus.releaseDateDisplay}."
            focus.archiveRecord != null -> {
                val rec = focus.archiveRecord
                val reg = rec.region.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                val prep = if (focus.hasExactDay) "on" else "in"
                "${focus.displayTitle} arrived on ${focus.platformName} $prep ${focus.releaseDateDisplay}$reg. " +
                    almanac.industryOut
            }
            else -> "${focus.displayTitle} on ${focus.platformName} (${focus.releaseDateDisplay}). " +
                almanac.industryOut
        }
    }
    val storySourceNote = remember(focus, onlineProfile, almanac.year) {
        when {
            onlineProfile != null -> if (onlineProfile.fromCache) {
                "Archive Wire: Wikipedia (cached locally in SQLite)"
            } else {
                "Archive Wire: Wikipedia"
            }
            !focus.localDescription.isNullOrBlank() -> "From your local game library notes"
            focus.archiveRecord != null -> "Verified release record: ${focus.archiveRecord.primaryProviderName}"
            else -> "GoldenAge Retro Historical Almanac (${almanac.year})"
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        BasicText(
            text = "POCKET WATCH FEATURE  ·  ${focus.platformName.uppercase()}",
            style = TextStyle(
                color = NewsprintPalette.StampCrimson,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 9.5.sp,
                letterSpacing = 0.8.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (focus.isEraEstimate) {
            BasicText("Release date unknown · browsing ${almanac.year}", style = TextStyle(
                color = NewsprintPalette.InkMuted, fontFamily = FontFamily.Serif, fontSize = 11.sp,
            ))
        }
        BasicText(
            text = focus.displayTitle,
            style = TextStyle(
                color = NewsprintPalette.InkBlack,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 16.5.sp,
                lineHeight = 20.sp,
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Box(Modifier.fillMaxWidth(0.65f).height(1.2.dp).background(NewsprintPalette.RuleDark))

        BasicText(
            text = "    $storyText",
            style = TextStyle(
                color = NewsprintPalette.InkBody,
                fontFamily = FontFamily.Serif,
                fontSize = 11.3.sp,
                lineHeight = 15.8.sp,
            ),
        )
        BasicText(
            text = if (loadingProfile && onlineProfile == null) {
                "$storySourceNote · Checking archive desk…"
            } else {
                storySourceNote
            },
            style = TextStyle(
                color = NewsprintPalette.InkMuted,
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                fontSize = 9.2.sp,
                lineHeight = 12.5.sp,
            ),
        )

        NewsprintHalftoneBoxArt(
            coverBitmap = coverBitmap,
            title = focus.displayTitle,
            platformName = focus.platformName,
            releaseDateDisplay = focus.releaseDateDisplay,
            platformId = focus.platformId,
        )

        BasicText(
            text = metaBits,
            style = TextStyle(
                color = NewsprintPalette.InkMuted,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 9.5.sp,
                lineHeight = 13.sp,
            ),
        )

        val playDesc = stringResource(R.string.tm_a11y_spotlight_play, focus.displayTitle)
        val favDesc = stringResource(
            if (isFavorite) R.string.tm_a11y_spotlight_fav_remove else R.string.tm_a11y_spotlight_fav_add,
            focus.displayTitle,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SpotlightLetterpressButton(
                label = "▶ PLAY NOW",
                desc = playDesc,
                filled = true,
                onClick = { onPlayLocalGame(focus.game) },
                modifier = Modifier.weight(1f),
            )
            SpotlightLetterpressButton(
                label = if (isFavorite) "★ FAVORITED" else "☆ FAVORITE",
                desc = favDesc,
                filled = false,
                highlighted = isFavorite,
                onClick = { onToggleLibraryFavorite(focus.game) },
                modifier = Modifier.weight(1f),
            )
        }

        Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))

        if (refLinks.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(NewsprintPalette.RuleLight))
            BasicText(
                text = "REFERENCE LINKS & ARCHIVES",
                style = TextStyle(
                    color = NewsprintPalette.InkBlack,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 10.sp,
                    letterSpacing = 0.7.sp,
                ),
            )
            refLinks.forEach { link ->
                InteractiveNewsChip(
                    label = "${link.label} ↗",
                    subtitle = link.subtitle,
                    desc = openDesc,
                    onClick = { onOpenLink(link) },
                )
            }
        }
    }
}

@Composable
private fun SpotlightLetterpressButton(
    label: String,
    desc: String,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        filled && focused -> NewsprintPalette.StampCrimson
        filled -> NewsprintPalette.InkBlack
        focused -> NewsprintPalette.InkWashWarm
        highlighted -> NewsprintPalette.InkWashWarm
        else -> NewsprintPalette.InkWash
    }
    val fg = when {
        filled -> NewsprintPalette.PaperCard
        highlighted -> NewsprintPalette.StampCrimson
        else -> NewsprintPalette.InkBlack
    }
    val border = if (focused) NewsprintPalette.FocusOutline else NewsprintPalette.RuleDark
    Box(
        modifier
            .background(bg)
            .border(width = if (focused) 2.dp else 1.2.dp, color = border)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = fg,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 10.sp,
                letterSpacing = 0.6.sp,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
