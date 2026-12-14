/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui.modem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.bbs.ModemLedState
import com.goldenageretro.bbs.ModemPhase
import com.goldenageretro.bbs.ModemPresentationMode
import com.goldenageretro.bbs.ModemPresentationSnapshot
import com.goldenageretro.bbs.ModemTimingProfile
import com.goldenageretro.bbs.android.R
import com.goldenageretro.bbs.android.ui.Term
import com.goldenageretro.bbs.android.ui.TermButton
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlin.math.roundToInt

private object ModemPalette {
    val BrushedTop = Color(0xFF9EA3A8)
    val BrushedDark = Color(0xFF3E4247)
    val FaceplateBlack = Color(0xFF0E1013)
    val GlassBg = Color(0xFF0A0F0E)
    val GlassBorder = Color(0xFF474E54)
    val PhosphorGreen = Color(0xFF6EF5A8)
    val PhosphorAmber = Color(0xFFFFC95C)
    val PhosphorRed = Color(0xFFFF6860)
    val LedRedBright = Color(0xFFFF2424)
    val LedRedDark = Color(0xFF3A0C0C)
    val TextMuted = Color(0xFFA8B3BC)
}

/**
 * Full photorealistic brushed-aluminum Hayes Smartmodem unit for the AYN Thor / Retroid Pocket Duo
 * lower Command Center deck and roomy overlays.
 * Single base housing + 7 independently controlled LED overlays + live blank glass status readout.
 */
@Composable
internal fun FullSmartmodemUnit(
    snapshot: ModemPresentationSnapshot,
    muted: Boolean,
    onToggleMute: () -> Unit,
    onConnectOrSkip: (() -> Unit)?,
    onHangUp: (() -> Unit)?,
    modifier: Modifier = Modifier,
    compactHeight: Boolean = false,
) {
    val housing = rememberModemSprite(ModemAssetManifest.HOUSING_FULL_DARK)
    val ledLit = rememberModemSprite(ModemAssetManifest.LED_RED_LIT)
    val ledGlow = rememberModemSprite(ModemAssetManifest.LED_RED_GLOW)
    val statusBg = rememberModemSprite(ModemAssetManifest.STATUS_BLANK)
    val speakerBmp = rememberModemSprite(ModemAssetManifest.BTN_SPEAKER)
    val connectBmp = rememberModemSprite(ModemAssetManifest.BTN_CONNECT)
    val hangupBmp = rememberModemSprite(ModemAssetManifest.BTN_HANGUP)
    val statusIcon = rememberModemSprite(statusIconAssetFor(snapshot.phase))
    val unitDesc = stringResource(R.string.modem_a11y_unit)

    Column(
        modifier
            .fillMaxWidth()
            .semantics { contentDescription = unitDesc },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compactHeight) 4.dp else 6.dp),
    ) {
        // 1. Live Blank Glass Status Display + Hardware Speaker/Connect/Hang-Up Bar
        Row(
            Modifier.fillMaxWidth().height(if (compactHeight) 32.dp else 38.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ModemStatusDisplay(
                snapshot = snapshot,
                glassBg = statusBg,
                icon = statusIcon,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            ModemHardwareButton(
                bitmap = speakerBmp,
                fallbackLabel = if (muted) "MUTE" else "SPKR",
                description = stringResource(R.string.modem_a11y_speaker),
                dimmed = muted,
                onClick = onToggleMute,
                modifier = Modifier.width(if (compactHeight) 46.dp else 54.dp).fillMaxHeight(),
            )
            if (onConnectOrSkip != null && !snapshot.connected) {
                ModemHardwareButton(
                    bitmap = connectBmp,
                    fallbackLabel = "DIAL",
                    description = stringResource(R.string.modem_a11y_connect),
                    dimmed = false,
                    onClick = onConnectOrSkip,
                    modifier = Modifier.width(if (compactHeight) 74.dp else 88.dp).fillMaxHeight(),
                )
            }
            if (onHangUp != null && (snapshot.activeCall || snapshot.connected)) {
                ModemHardwareButton(
                    bitmap = hangupBmp,
                    fallbackLabel = "HANG UP",
                    description = stringResource(R.string.modem_a11y_hangup),
                    dimmed = false,
                    onClick = onHangUp,
                    modifier = Modifier.width(if (compactHeight) 78.dp else 92.dp).fillMaxHeight(),
                )
            }
        }

        // 2. Photorealistic Brushed-Aluminum Smartmodem Housing with 7 Synchronized Independent LEDs
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (compactHeight) 104.dp else 148.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                Modifier
                    .aspectRatio(ModemAssetManifest.FULL_ASPECT_RATIO)
                    .fillMaxSize(),
            ) {
                if (housing != null) {
                    drawImage(
                        image = housing,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                } else {
                    drawProceduralModemHousing()
                }
                drawSevenLeds(
                    leds = snapshot.leds,
                    anchors = ModemAssetManifest.FULL_LEDS,
                    ledWFrac = ModemAssetManifest.FULL_LED_W_FRAC,
                    ledHFrac = ModemAssetManifest.FULL_LED_H_FRAC,
                    litSprite = ledLit,
                    glowSprite = ledGlow,
                )
            }
        }
    }
}

/**
 * Compact 7-LED Smartmodem faceplate for single-screen handhelds (Flip 2, RG556, S25, RG DS, RG Rotate).
 * Preserves readable AA CD OH RD SD TR MR indicators and status readout without hogging vertical space.
 */
@Composable
internal fun CompactSmartmodemFaceplate(
    snapshot: ModemPresentationSnapshot,
    muted: Boolean,
    onToggleMute: () -> Unit,
    onHangUp: (() -> Unit)?,
    onCollapse: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val faceplate = rememberModemSprite(ModemAssetManifest.FACEPLATE_COMPACT_DARK)
    val ledLit = rememberModemSprite(ModemAssetManifest.LED_RED_LIT)
    val ledGlow = rememberModemSprite(ModemAssetManifest.LED_RED_GLOW)
    val statusBg = rememberModemSprite(ModemAssetManifest.STATUS_BLANK)
    val speakerBmp = rememberModemSprite(ModemAssetManifest.BTN_SPEAKER)
    val minBmp = rememberModemSprite(ModemAssetManifest.BTN_MINIMIZE)
    val statusIcon = rememberModemSprite(statusIconAssetFor(snapshot.phase))

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ModemPalette.FaceplateBlack.copy(alpha = 0.94f))
            .border(1.dp, ModemPalette.GlassBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(30.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ModemStatusDisplay(
                snapshot = snapshot,
                glassBg = statusBg,
                icon = statusIcon,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            ModemHardwareButton(
                bitmap = speakerBmp,
                fallbackLabel = if (muted) "MUTE" else "SPKR",
                description = stringResource(R.string.modem_a11y_speaker),
                dimmed = muted,
                onClick = onToggleMute,
                modifier = Modifier.width(42.dp).fillMaxHeight(),
            )
            if (onHangUp != null && snapshot.activeCall) {
                ModemHardwareButton(
                    bitmap = null,
                    fallbackLabel = "END",
                    description = stringResource(R.string.modem_a11y_hangup),
                    dimmed = false,
                    onClick = onHangUp,
                    modifier = Modifier.width(46.dp).fillMaxHeight(),
                )
            }
            if (onCollapse != null) {
                ModemHardwareButton(
                    bitmap = minBmp,
                    fallbackLabel = "—",
                    description = stringResource(R.string.modem_a11y_minimize),
                    dimmed = false,
                    onClick = onCollapse,
                    modifier = Modifier.width(34.dp).fillMaxHeight(),
                )
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                Modifier
                    .aspectRatio(ModemAssetManifest.COMPACT_ASPECT_RATIO)
                    .fillMaxHeight(),
            ) {
                if (faceplate != null) {
                    drawImage(
                        image = faceplate,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                } else {
                    drawRoundRect(
                        color = ModemPalette.FaceplateBlack,
                        cornerRadius = CornerRadius(12f, 12f),
                    )
                }
                drawSevenLeds(
                    leds = snapshot.leds,
                    anchors = ModemAssetManifest.COMPACT_LEDS,
                    ledWFrac = ModemAssetManifest.COMPACT_LED_W_FRAC,
                    ledHFrac = ModemAssetManifest.COMPACT_LED_H_FRAC,
                    litSprite = ledLit,
                    glowSprite = ledGlow,
                )
            }
        }
    }
}

/** Slim single-line live connection indicator pill for connected single-screen sessions (expandable on tap). */
@Composable
internal fun MinimalModemPill(
    snapshot: ModemPresentationSnapshot,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val expandDesc = stringResource(R.string.modem_a11y_expand)
    val accent = statusColorFor(snapshot.phase)
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(ModemPalette.FaceplateBlack.copy(alpha = 0.88f))
            .border(1.dp, ModemPalette.GlassBorder.copy(alpha = 0.8f), RoundedCornerShape(6.dp))
            .semantics {
                role = Role.Button
                contentDescription = expandDesc
            }
            .clickable(onClick = onExpand)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MiniLedDot("CD", snapshot.leds.cd)
        MiniLedDot("OH", snapshot.leds.oh)
        MiniLedDot("RD", snapshot.leds.rd)
        MiniLedDot("SD", snapshot.leds.sd)
        Spacer(Modifier.width(4.dp))
        BasicText(
            text = snapshot.statusText,
            style = TextStyle(
                color = accent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        BasicText(
            text = "MODEM ▾",
            style = TextStyle(
                color = ModemPalette.TextMuted,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun MiniLedDot(label: String, lit: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (lit) ModemPalette.LedRedBright else ModemPalette.LedRedDark),
        )
        BasicText(
            text = label,
            style = TextStyle(
                color = if (lit) Color.White else ModemPalette.TextMuted,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun ModemStatusDisplay(
    snapshot: ModemPresentationSnapshot,
    glassBg: ImageBitmap?,
    icon: ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    val textColor = statusColorFor(snapshot.phase)
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(ModemPalette.GlassBg)
            .border(1.dp, ModemPalette.GlassBorder, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (glassBg != null) {
            Image(
                bitmap = glassBg,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Row(
            Modifier.fillMaxSize().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                BasicText(
                    text = snapshot.statusText,
                    style = TextStyle(
                        color = textColor,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        letterSpacing = 0.6.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (snapshot.detailText.isNotBlank()) {
                    BasicText(
                        text = snapshot.detailText,
                        style = TextStyle(
                            color = ModemPalette.TextMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModemHardwareButton(
    bitmap: ImageBitmap?,
    fallbackLabel: String,
    description: String,
    dimmed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .alpha(if (dimmed) 0.45f else 1f)
            .then(
                if (bitmap == null) {
                    Modifier
                        .background(ModemPalette.BrushedDark)
                        .border(1.dp, ModemPalette.GlassBorder, RoundedCornerShape(6.dp))
                } else Modifier,
            )
            .semantics {
                role = Role.Button
                contentDescription = description
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            BasicText(
                text = fallbackLabel,
                style = TextStyle(
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                ),
                maxLines = 1,
            )
        }
    }
}

private fun DrawScope.drawSevenLeds(
    leds: ModemLedState,
    anchors: List<ModemLedAnchor>,
    ledWFrac: Float,
    ledHFrac: Float,
    litSprite: ImageBitmap?,
    glowSprite: ImageBitmap?,
) {
    val states = booleanArrayOf(leds.aa, leds.cd, leds.oh, leds.rd, leds.sd, leds.tr, leds.mr)
    val ledW = (size.width * ledWFrac).roundToInt().coerceAtLeast(4)
    val ledH = (size.height * ledHFrac).roundToInt().coerceAtLeast(4)
    val glowW = (ledW * 2.15f).roundToInt()
    val glowH = (ledH * 2.15f).roundToInt()

    for (i in anchors.indices) {
        if (!states[i]) continue
        val anchor = anchors[i]
        val cx = (anchor.cx * size.width).roundToInt()
        val cy = (anchor.cy * size.height).roundToInt()

        if (glowSprite != null) {
            drawImage(
                image = glowSprite,
                dstOffset = IntOffset(cx - glowW / 2, cy - glowH / 2),
                dstSize = IntSize(glowW, glowH),
                alpha = 0.85f,
            )
        }
        if (litSprite != null) {
            drawImage(
                image = litSprite,
                dstOffset = IntOffset(cx - ledW / 2, cy - ledH / 2),
                dstSize = IntSize(ledW, ledH),
            )
        } else {
            drawRoundRect(
                color = ModemPalette.LedRedBright,
                topLeft = Offset((cx - ledW / 2).toFloat(), (cy - ledH / 2).toFloat()),
                size = Size(ledW.toFloat(), ledH.toFloat()),
                cornerRadius = CornerRadius(4f, 4f),
            )
        }
    }
}

private fun DrawScope.drawProceduralModemHousing() {
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(ModemPalette.BrushedTop, ModemPalette.BrushedDark)),
        cornerRadius = CornerRadius(18f, 18f),
    )
    drawRoundRect(
        color = ModemPalette.FaceplateBlack,
        topLeft = Offset(size.width * 0.04f, size.height * 0.36f),
        size = Size(size.width * 0.92f, size.height * 0.54f),
        cornerRadius = CornerRadius(10f, 10f),
    )
}

private fun statusIconAssetFor(phase: ModemPhase): String = when (phase) {
    ModemPhase.OFF_HOOK, ModemPhase.DIALING, ModemPhase.RINGING, ModemPhase.INCOMING_RING -> ModemAssetManifest.ICON_PHONE
    ModemPhase.REMOTE_ANSWER, ModemPhase.NEGOTIATING, ModemPhase.AUTHENTICATING -> ModemAssetManifest.ICON_WAVEFORM
    ModemPhase.CONNECTED -> ModemAssetManifest.ICON_CONNECTED
    else -> ModemAssetManifest.ICON_DISCONNECTED
}

private fun statusColorFor(phase: ModemPhase): Color = when (phase) {
    ModemPhase.CONNECTED -> ModemPalette.PhosphorGreen
    ModemPhase.BUSY, ModemPhase.FAILED, ModemPhase.HANG_UP -> ModemPalette.PhosphorRed
    ModemPhase.STANDBY -> ModemPalette.TextMuted
    else -> ModemPalette.PhosphorAmber
}

/** Integrated Vintage Smartmodem settings block rendered inside BBS `Manage › Appearance`. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModemSettingsSection(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val cfg = ModemSettingsStore.rememberConfig()
    val gap = theme.metric(MetricRole.GAP).dp / 2

    Term(stringResource(R.string.modem_settings_heading), theme, bold = true)
    Term(stringResource(R.string.modem_settings_sub), theme, size = MetricRole.CAPTION)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap / 1.5f),
    ) {
        TermButton(if (cfg.enabled) "Smartmodem: On" else "Smartmodem: Off", theme) {
            ModemSettingsStore.update(context) { it.copy(enabled = !it.enabled) }
        }
        val timingLabel = when (cfg.timingProfile) {
            ModemTimingProfile.AUTHENTIC -> "Timing: Authentic"
            ModemTimingProfile.REDUCED -> "Timing: Reduced"
            ModemTimingProfile.INSTANT -> "Timing: Instant"
            ModemTimingProfile.DISABLED -> "Timing: Disabled"
        }
        TermButton(timingLabel, theme) {
            ModemSettingsStore.update(context) { it.copy(timingProfile = it.timingProfile.next()) }
        }
        val viewLabel = when (cfg.presentation) {
            ModemPresentationMode.AUTO -> "View: Automatic"
            ModemPresentationMode.FULL -> "View: Full Unit"
            ModemPresentationMode.COMPACT -> "View: Compact"
            ModemPresentationMode.CONNECTION_ONLY -> "View: Connect Only"
            ModemPresentationMode.MINIMAL -> "View: Minimal"
        }
        TermButton(viewLabel, theme) {
            ModemSettingsStore.update(context) { it.copy(presentation = it.presentation.next()) }
        }
        val volPct = (cfg.volume * 100f).roundToInt()
        TermButton("Modem Volume: $volPct%", theme) {
            val nextVol = when {
                cfg.volume < 0.35f -> 0.50f
                cfg.volume < 0.65f -> 0.75f
                cfg.volume < 0.90f -> 1.00f
                else -> 0.25f
            }
            ModemSettingsStore.update(context) { it.copy(volume = nextVol) }
        }
        TermButton(if (cfg.incomingRingEnabled) "Incoming Ring: On" else "Incoming Ring: Off", theme) {
            ModemSettingsStore.update(context) { it.copy(incomingRingEnabled = !it.incomingRingEnabled) }
        }
        TermButton(if (cfg.handshakeSoundsEnabled) "Handshake Audio: On" else "Handshake Audio: Off", theme) {
            ModemSettingsStore.update(context) { it.copy(handshakeSoundsEnabled = !it.handshakeSoundsEnabled) }
        }
        TermButton(if (cfg.disconnectSoundsEnabled) "Hang-Up Sound: On" else "Hang-Up Sound: Off", theme) {
            ModemSettingsStore.update(context) { it.copy(disconnectSoundsEnabled = !it.disconnectSoundsEnabled) }
        }
        TermButton(if (cfg.hapticsEnabled) "Modem Haptics: On" else "Modem Haptics: Off", theme) {
            ModemSettingsStore.update(context) { it.copy(hapticsEnabled = !it.hapticsEnabled) }
        }
        TermButton(if (cfg.showWhileConnected) "Show Connected: On" else "Show Connected: Off", theme) {
            ModemSettingsStore.update(context) { it.copy(showWhileConnected = !it.showWhileConnected) }
        }
        TermButton(if (cfg.showRealActivity) "Live RD/SD LEDs: On" else "Live RD/SD LEDs: Off", theme) {
            ModemSettingsStore.update(context) { it.copy(showRealActivity = !it.showRealActivity) }
        }
        TermButton(if (cfg.autoHideSingleScreen) "Single-Screen Auto-Hide: On" else "Single-Screen Auto-Hide: Off", theme) {
            ModemSettingsStore.update(context) { it.copy(autoHideSingleScreen = !it.autoHideSingleScreen) }
        }
    }
}
