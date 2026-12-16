/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SrcBgDark = Color(0xFF14100C)
private val SrcGold = Color(0xFFE3C16F)
private val SrcCream = Color(0xFFF3E7D1)
private val SrcMuted = Color(0xFFB59F7E)
private val SrcGreen = Color(0xFF42E87F)
private val SrcTeal = Color(0xFF5AD2C5)
private val SrcSky = Color(0xFF7CB7F2)
private val SrcAmber = Color(0xFFF2B652)
private val SrcRed = Color(0xFFE26658)
private val SrcBorder = Color(0xFF5C462A)

/**
 * Compact, unobtrusive vintage hi-fi indicator identifying every track/album's storage origin:
 * Local Music, SD Card, NAS (+ library name), Network Share (+ library name), Available Offline,
 * or Network Unavailable.
 */
@Composable
internal fun HopSourceBadge(
    info: HopSourceBadgeInfo,
    modifier: Modifier = Modifier,
    compact: Boolean = true,
) {
    val accent = when (info.kind) {
        HopSourceBadgeKind.LOCAL -> SrcMuted
        HopSourceBadgeKind.SD_CARD -> SrcGold
        HopSourceBadgeKind.NAS -> SrcTeal
        HopSourceBadgeKind.NETWORK_SHARE -> SrcSky
        HopSourceBadgeKind.AVAILABLE_OFFLINE -> SrcGreen
        HopSourceBadgeKind.NETWORK_UNAVAILABLE -> SrcRed
    }
    val text = when {
        compact && info.kind == HopSourceBadgeKind.LOCAL -> "LOCAL"
        compact && info.kind == HopSourceBadgeKind.SD_CARD -> "SD CARD"
        compact && info.kind == HopSourceBadgeKind.AVAILABLE_OFFLINE -> "✓ OFFLINE"
        compact && info.kind == HopSourceBadgeKind.NETWORK_UNAVAILABLE -> "UNAVAILABLE"
        compact && info.kind == HopSourceBadgeKind.NAS ->
            if (info.libraryName.isNotBlank()) "NAS · ${info.libraryName.take(18)}" else "NAS"
        compact && info.kind == HopSourceBadgeKind.NETWORK_SHARE ->
            if (info.libraryName.isNotBlank()) "SHARE · ${info.libraryName.take(18)}" else "SHARE"
        else -> info.compactText.uppercase()
    }
    Box(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(SrcBgDark)
            .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
            .padding(horizontal = if (compact) 5.dp else 7.dp, vertical = if (compact) 1.5.dp else 2.5.dp),
    ) {
        BasicText(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = accent,
                fontSize = if (compact) 8.5.sp else 9.5.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 0.3.sp,
            ),
        )
    }
}

/** Compact brushed-brass download progress & status bar with live percentage and explicit cancellation. */
@Composable
internal fun HopDownloadStatusBar(
    status: HopDownloadStatus,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!status.active && status.message.isBlank()) return
    val accent = when {
        status.active -> SrcTeal
        status.partialFailure -> SrcAmber
        status.isError -> SrcRed
        else -> SrcGreen
    }
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(7.dp))
            .background(Color(0xFF1A140E))
            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val pct = if (status.active && !status.cancelling && status.bytesTotal > 0L) " (${(status.fraction * 100f).toInt()}%)" else ""
            BasicText(
                text = "${status.message}$pct",
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = if (status.isError) SrcRed else SrcCream, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
            )
            if (status.active) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(SrcBgDark)
                        .border(1.dp, (if (status.cancelling) SrcBorder else SrcRed).copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                        .clickable(enabled = !status.cancelling, onClick = onCancel)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        if (status.cancelling) "Cancelling…" else "Cancel",
                        style = TextStyle(
                            color = if (status.cancelling) SrcMuted else SrcRed,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
            } else {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(SrcBgDark)
                        .border(1.dp, SrcBorder, RoundedCornerShape(4.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText("OK", style = TextStyle(color = SrcGold, fontSize = 9.5.sp, fontWeight = FontWeight.Bold))
                }
            }
        }
        if (status.active) {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF2D2218))) {
                Box(
                    Modifier
                        .fillMaxWidth(status.fraction.coerceIn(0.05f, 1f))
                        .height(4.dp)
                        .background(SrcTeal),
                )
            }
        }
    }
}

/** Explicit network download controls placed cleanly inside Album Detail & Split Tracklist views. */
@Composable
internal fun HopAlbumDownloadBar(
    album: HopAlbum,
    selectMode: Boolean,
    selectedCount: Int,
    status: HopDownloadStatus,
    onDownloadAlbum: () -> Unit,
    onToggleSelectMode: () -> Unit,
    onDownloadSelected: () -> Unit,
    onCancel: () -> Unit,
    onDismissStatus: () -> Unit,
) {
    val hasDownloadable = album.tracks.any { it.isNetwork && it.sourceAvailable && !it.hasLocalCopy }
    if (!hasDownloadable && !status.active && status.message.isBlank()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (hasDownloadable) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CratePill("⬇ Download Album", active = false, onClick = onDownloadAlbum)
                if (!selectMode) {
                    CratePill("☑ Select Tracks", active = false, onClick = onToggleSelectMode)
                } else {
                    CratePill(
                        text = if (selectedCount > 0) "⬇ Download ($selectedCount)" else "Cancel Select",
                        active = selectedCount > 0,
                        onClick = if (selectedCount > 0) onDownloadSelected else onToggleSelectMode,
                    )
                    if (selectedCount > 0) {
                        CratePill("Done", active = false, onClick = onToggleSelectMode)
                    }
                }
            }
        }
        HopDownloadStatusBar(status = status, onCancel = onCancel, onDismiss = onDismissStatus)
    }
}
