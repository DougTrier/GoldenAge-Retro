/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.VinylState

private val Brass = Color(0xFFFFD88F)
private val Walnut = Color(0xFF170F09)
private val Focus = Color(0xFF81F6FF)
private val KeyShape = RoundedCornerShape(7.dp)

internal data class HopConsoleLayout(val portrait: Boolean, val stackTransport: Boolean)

internal fun hopConsoleLayout(width: Float, height: Float, fontScale: Float): HopConsoleLayout {
    val portrait = height > width
    return HopConsoleLayout(portrait, portrait || width < 640f * fontScale.coerceAtLeast(1f))
}

@Composable
internal fun DeckKey(
    label: String,
    modifier: Modifier = Modifier,
    lit: Boolean = false,
    action: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val cap = if (lit) listOf(Brass, Color(0xFFD7A34B)) else listOf(Color(0xFF443329), Color(0xFF211811))
    Box(
        modifier.heightIn(min = 48.dp).onFocusChanged { focused = it.isFocused }
            .clip(KeyShape).clickable(role = Role.Button, onClick = action).padding(vertical = 4.dp)
            .background(Brush.verticalGradient(cap), KeyShape)
            .border(if (focused) 3.dp else 1.dp, if (focused) Focus else Color(0xFFB28B56), KeyShape)
            .padding(horizontal = 3.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            label, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(
                color = if (lit) Walnut else Color(0xFFFFEDCE),
                fontWeight = FontWeight.Bold, fontSize = 13.sp, textAlign = TextAlign.Center,
            ),
        )
    }
}

@Composable
internal fun HopSingleConsole(
    table: HopTurntable,
    media: HopMediaSession,
    onPress: (HopControl) -> Unit,
    onFlip: () -> Unit,
    onFolder: () -> Unit,
    onNetwork: () -> Unit,
    onSearch: () -> Unit,
    onGames: () -> Unit,
    content: @Composable (portrait: Boolean) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val browse = { onPress(HopControl.CRATE) }
    val label = when (table.settings.deckMode) {
        HopDeckMode.VINYL -> "Crate"
        HopDeckMode.CD -> "CDs"
        HopDeckMode.TAPE -> "Tapes"
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Walnut)) {
        val (portrait, stacked) = hopConsoleLayout(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
        Column(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
            Row(
                Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                DeckKey("Controls ▾", Modifier.weight(1.45f)) { expanded = true }
                DeckKey(label, Modifier.weight(1f), table.record == null, browse)
                if (!stacked) Transport(table, media, Modifier.weight(5.2f), browse)
                if (table.record != null) PocketWatchButton { table.onPocketWatch?.invoke() }
                DeckKey("Search", Modifier.weight(1.12f), action = onSearch)
                DeckKey("Games", Modifier.weight(1.08f), action = onGames)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { content(portrait) }
            if (stacked) Transport(table, media, Modifier.fillMaxWidth(), browse)
        }
    }
    if (expanded) {
        DeckOptions(table, onPress, onFlip, onFolder, onNetwork) { expanded = false }
    }
}

@Composable
private fun Transport(table: HopTurntable, media: HopMediaSession, modifier: Modifier, browse: () -> Unit) {
    val playing = table.motor && table.armMode == ArmMode.DOWN
    val cdHold = table.settings.deckMode == HopDeckMode.CD && table.cdMachine.holdLocked
    @Suppress("UNUSED_EXPRESSION") // Subscribe Compose to CD HOLD lock transitions.
    table.cdMachine.stateRevision
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        if (table.record == null) {
            DeckKey("Choose music", Modifier.weight(1f), action = browse)
        } else {
            DeckKey("Previous", Modifier.weight(1.25f), action = media.onPrevious)
            DeckKey(if (playing) "Pause" else "Play", Modifier.weight(1f), true) {
                if (!cdHold) {
                    if (playing) media.onPause() else media.onPlay()
                }
            }
            DeckKey("Stop", Modifier.weight(1f)) {
                if (!cdHold) media.onStop()
            }
            DeckKey("Next", Modifier.weight(1f), action = media.onNext)
        }
    }
}

@Composable
private fun DeckOptions(
    table: HopTurntable,
    onPress: (HopControl) -> Unit,
    onFlip: () -> Unit,
    onFolder: () -> Unit,
    onNetwork: () -> Unit,
    close: () -> Unit,
) {
    val deck = table.settings.deckMode
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.padding(12.dp).widthIn(max = 420.dp).fillMaxWidth().clip(KeyShape)
                .background(Walnut).border(1.dp, Brass, KeyShape).padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText("Controls", Modifier.weight(1f), style = TextStyle(Brass,
                    21.sp, FontWeight.Bold, fontFamily = FontFamily.Serif))
                DeckKey("Close", Modifier.width(82.dp), action = close)
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    fun choose(mode: HopDeckMode) {
                        if (deck != mode) table.updateSettings(table.settings.copy(deckMode = mode))
                        close()
                    }
                    DeckKey("Vinyl", Modifier.weight(1f), deck == HopDeckMode.VINYL) { choose(HopDeckMode.VINYL) }
                    DeckKey("CD", Modifier.weight(1f), deck == HopDeckMode.CD) { choose(HopDeckMode.CD) }
                    DeckKey("Tape", Modifier.weight(1f), deck == HopDeckMode.TAPE) { choose(HopDeckMode.TAPE) }
                }
                if (deck == HopDeckMode.VINYL) {
                    VinylOptions(table, onPress) { close(); onFlip() }
                } else if (deck == HopDeckMode.TAPE) {
                    DeckKey("Flip cassette", Modifier.fillMaxWidth()) { close(); onFlip() }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DeckKey("Music folder", Modifier.weight(1f)) { close(); onFolder() }
                    DeckKey("Network", Modifier.weight(1f)) { close(); onNetwork() }
                }
                DeckKey(table.settings.qualityMode.label, Modifier.fillMaxWidth()) {
                    table.updateSettings(table.settings.copy(qualityMode = table.performanceGovernor.cycleMode()))
                }
            }
        }
    }
}

@Composable
private fun VinylOptions(table: HopTurntable, press: (HopControl) -> Unit, flip: () -> Unit) {
    val closeUp = table.settings.lowAngleView
    val needleActive = table.needleCamera && closeUp && table.record != null &&
        table.armMode in listOf(ArmMode.DOWN, ArmMode.LANDING, ArmMode.CUED, ArmMode.RUNOUT)
    val is45 = table.platterRpm == Rpm.RPM_45
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DeckKey("Overhead", Modifier.weight(1f), !closeUp) {
            table.needleCamera = false
            table.updateSettings(table.settings.copy(lowAngleView = false))
        }
        DeckKey("Close-up", Modifier.weight(1f), closeUp && !table.needleCamera) {
            table.needleCamera = false
            table.updateSettings(table.settings.copy(lowAngleView = true))
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DeckKey(if (table.armMode == ArmMode.DOWN) "Lift arm" else "Lower arm", Modifier.weight(1f)) {
            press(HopControl.CUE)
        }
        DeckKey("Flip record", Modifier.weight(1f), action = flip)
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DeckKey("Needle view", Modifier.weight(1f), needleActive) {
            table.needleCamera = !closeUp || !table.needleCamera
            if (!closeUp) table.updateSettings(table.settings.copy(lowAngleView = true))
        }
        DeckKey(if (expanded) "Speed & FX ▴" else "Speed & FX ▾", Modifier.weight(1f), expanded) {
            expanded = !expanded
        }
    }
    if (!expanded) return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DeckKey("33⅓ RPM", Modifier.weight(1f), !is45) { press(HopControl.SPEED_33) }
        DeckKey("45 RPM", Modifier.weight(1f), is45) { press(HopControl.SPEED_45) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DeckKey("Pitch −", Modifier.weight(1f)) { table.stepPitch(-StrobePhysics.PITCH_STEP_PERCENT) }
        val pitch = "%.1f".format(java.util.Locale.ROOT, table.pitchPercent)
        DeckKey("Reset $pitch%", Modifier.weight(1.35f)) { table.resetPitch() }
        DeckKey("Pitch +", Modifier.weight(1f)) { table.stepPitch(StrobePhysics.PITCH_STEP_PERCENT) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DeckKey("Reverse", Modifier.weight(1f), table.reverse) { press(HopControl.REVERSE) }
        DeckKey("7-inch", Modifier.weight(1f), table.format == HopFormat.SINGLE) { press(HopControl.SINGLE) }
        DeckKey("Vinyl FX", Modifier.weight(1f), table.authentic) { press(HopControl.VINYL) }
    }
}

@Composable
internal fun HopPhoneMeters(art: HopArt, table: HopTurntable, live: () -> VinylState, text: TextMeasurer) {
    val record = table.record
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.fillMaxWidth().height(84.dp)) { drawHopVuMetersBox(art, live(), text) }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            record?.info?.coverFor(table.settings.deckMode)?.let {
                Image(it, null, Modifier.size(64.dp).clip(KeyShape))
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                val title = record?.info?.title?.ifBlank { record.track.title } ?: "Choose music to get started"
                BasicText(title, style = TextStyle(Brass, 18.sp, FontWeight.Bold,
                    fontFamily = FontFamily.Serif, textAlign = TextAlign.Center),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val artist = record?.info?.artist?.ifBlank { record.track.artist.orEmpty() }
                if (!artist.isNullOrBlank()) BasicText(artist, style = TextStyle(Color(0xFFE9D6B9),
                    14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A case and its actions must each have their own usable space, including in a short drawer. */
@Composable
internal fun HopMediaSplit(
    modifier: Modifier,
    album: Boolean = false,
    art: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        if (maxWidth < 460.dp && maxHeight > maxWidth) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(if (album) 0.41f else 0.52f).fillMaxWidth(),
                    contentAlignment = Alignment.Center) { art() }
                Box(Modifier.weight(if (album) 0.59f else 0.48f).fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter) { actions() }
            }
        } else {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(if (album) 0.36f else 0.6f).fillMaxHeight(),
                    contentAlignment = Alignment.Center) { art() }
                Box(Modifier.weight(if (album) 0.64f else 0.4f).fillMaxHeight(),
                    contentAlignment = Alignment.Center) { actions() }
            }
        }
    }
}

@Composable
internal fun HopFolderUnavailable(onDismiss: () -> Unit, onNetwork: (() -> Unit)?) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 420.dp).clip(KeyShape).background(Walnut).border(1.dp, Brass, KeyShape)
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText("Music folders", style = TextStyle(Brass, 20.sp, FontWeight.Bold))
            BasicText(
                "This device has no working folder picker. Local music needs Android folder access.",
                style = TextStyle(Color.White, 15.sp),
            )
            if (onNetwork != null) DeckKey("Network music", Modifier.fillMaxWidth(), action = onNetwork)
            DeckKey("Back to player", Modifier.fillMaxWidth(), action = onDismiss)
        }
    }
}

/** Keep keyboard/remote focus distinct from the brass selected or playing state. */
@Composable
internal fun Modifier.hopRemoteFocus(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(3.dp, Focus, KeyShape) else Modifier)
}
