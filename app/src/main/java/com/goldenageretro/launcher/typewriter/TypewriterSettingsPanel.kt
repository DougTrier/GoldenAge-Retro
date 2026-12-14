/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.HapticIntensity
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.keyboardField
import com.goldenageretro.launcher.keyboardHost
import com.goldenageretro.launcher.rememberCompanionSurface
import com.goldenageretro.launcher.rememberKeyboardOnRequest
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlin.math.roundToInt

/**
 * `Settings › Device & Controls › Keyboard` configuration panel for the GoldenAge Retro
 * Mechanical Typewriter Keyboard and Android System IME fallback.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TypewriterSettingsPanel(
    theme: Theme,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val cfg = rememberTypewriterConfig()
    val companion = com.goldenageretro.launcher.LocalCompanionSurface.current
    val hasSecondaryDisplay = companion?.display != null
    val panelShape = elementShape(theme, theme.element(ThemeElement.PANEL).round)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Copy("Mechanical Typewriter Keyboard", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 1)
                Copy(
                    "Application-native vintage mechanical typewriter with instant Android system keyboard fallback.",
                    theme,
                    MetricRole.CAPTION,
                    ColorRole.MUTED,
                    maxLines = 2,
                )
            }
            Action("Back", theme, compact = true, action = onBack)
        }

        // Core Engine & Presentation Card
        Column(
            Modifier
                .fillMaxWidth()
                .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), panelShape)
                .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.30f), panelShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Copy("Keyboard Mode & Layout", theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1)
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val engineLabel = when (cfg.engineMode) {
                    KeyboardEngineMode.TYPEWRITER -> "Default: GoldenAge Typewriter"
                    KeyboardEngineMode.ANDROID_SYSTEM -> "Default: Android Keyboard"
                }
                Action(engineLabel, theme, compact = true) {
                    TypewriterSettingsStore.update(context) { it.copy(engineMode = it.engineMode.next()) }
                }

                val presLabel = when (cfg.presentation) {
                    TypewriterPresentation.AUTO -> "View: Automatic"
                    TypewriterPresentation.COMPACT -> "View: Compact"
                    TypewriterPresentation.FULL_MECHANICAL -> "View: Full Mechanical"
                    TypewriterPresentation.KEYS_ONLY -> "View: Keys Only"
                }
                Action(presLabel, theme, compact = true) {
                    TypewriterSettingsStore.update(context) { it.copy(presentation = it.presentation.next()) }
                }

                if (hasSecondaryDisplay) {
                    val placeLabel = when (cfg.placement) {
                        TypewriterPlacement.AUTO -> "Display: Automatic (Lower)"
                        TypewriterPlacement.SECONDARY -> "Display: Secondary Screen"
                        TypewriterPlacement.PRIMARY -> "Display: Primary Screen"
                    }
                    Action(placeLabel, theme, compact = true) {
                        TypewriterSettingsStore.update(context) { it.copy(placement = it.placement.next()) }
                    }
                }

                val sizeLabel = when (cfg.size) {
                    TypewriterSize.SMALL -> "Size: Compact"
                    TypewriterSize.MEDIUM -> "Size: Medium"
                    TypewriterSize.LARGE -> "Size: Large"
                }
                Action(sizeLabel, theme, compact = true) {
                    TypewriterSettingsStore.update(context) { it.copy(size = it.size.next()) }
                }
            }
        }

        // Mechanics, Audio & Haptics Card
        Column(
            Modifier
                .fillMaxWidth()
                .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), panelShape)
                .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.30f), panelShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Copy("Mechanics, Sound & Haptics", theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1)
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Action(
                    if (cfg.animationsEnabled) "Mechanical Animation: On" else "Mechanical Animation: Off",
                    theme,
                    compact = true,
                ) {
                    TypewriterSettingsStore.update(context) { it.copy(animationsEnabled = !it.animationsEnabled) }
                }
                Action(
                    if (cfg.respectReducedMotion) "Reduced Motion: Respect" else "Reduced Motion: Override",
                    theme,
                    compact = true,
                ) {
                    TypewriterSettingsStore.update(context) { it.copy(respectReducedMotion = !it.respectReducedMotion) }
                }
                Action(
                    if (cfg.soundEnabled) "Typewriter Sound: On" else "Typewriter Sound: Off",
                    theme,
                    compact = true,
                ) {
                    TypewriterSettingsStore.update(context) { it.copy(soundEnabled = !it.soundEnabled) }
                }
                val volPct = (cfg.soundVolume * 100f).roundToInt()
                Action("Sound Volume: $volPct%", theme, compact = true) {
                    val nextVol = when {
                        cfg.soundVolume < 0.35f -> 0.50f
                        cfg.soundVolume < 0.65f -> 0.75f
                        cfg.soundVolume < 0.90f -> 1.00f
                        else -> 0.25f
                    }
                    TypewriterSettingsStore.update(context) { it.copy(soundVolume = nextVol) }
                }
                Action(
                    if (cfg.bellEnabled) "Carriage Bell: On" else "Carriage Bell: Off",
                    theme,
                    compact = true,
                ) {
                    TypewriterSettingsStore.update(context) { it.copy(bellEnabled = !it.bellEnabled) }
                }
                Action(
                    if (cfg.hapticsEnabled) "Keyboard Haptics: On" else "Keyboard Haptics: Off",
                    theme,
                    compact = true,
                ) {
                    TypewriterSettingsStore.update(context) { it.copy(hapticsEnabled = !it.hapticsEnabled) }
                }
                val hLabel = when (cfg.hapticIntensity) {
                    HapticIntensity.OFF -> "Haptic Strength: Off"
                    HapticIntensity.LIGHT -> "Haptic Strength: Light"
                    HapticIntensity.MEDIUM -> "Haptic Strength: Medium"
                    HapticIntensity.STRONG -> "Haptic Strength: Strong"
                }
                Action(hLabel, theme, compact = true) {
                    TypewriterSettingsStore.update(context) { it.copy(hapticIntensity = it.hapticIntensity.next()) }
                }
                Action(
                    if (cfg.keyRepeatEnabled) "Key Repeat: On" else "Key Repeat: Off",
                    theme,
                    compact = true,
                ) {
                    TypewriterSettingsStore.update(context) { it.copy(keyRepeatEnabled = !it.keyRepeatEnabled) }
                }
            }
        }

        // Live Scratchpad so the player can test sound, bell, haptics & Android fallback right here
        TypewriterTestBenchCard(theme, panelShape)
    }
}

@Composable
private fun TypewriterTestBenchCard(
    theme: Theme,
    panelShape: androidx.compose.ui.graphics.Shape,
) {
    var sample by remember { mutableStateOf("") }
    val entry = rememberKeyboardOnRequest()
    val keyboard = LocalSoftwareKeyboardController.current
    val fieldShape = elementShape(theme, theme.element(ThemeElement.SEARCH_FIELD).round)
    Column(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), panelShape)
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.30f), panelShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Copy("Test Your Typewriter", theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1)
        Copy(
            "Select the box below to feel the mechanical keys, typebars, bell, and Android keyboard switch. Password fields always stay on your Android keyboard.",
            theme,
            MetricRole.CAPTION,
            ColorRole.MUTED,
            maxLines = 2,
        )
        Box(
            Modifier
                .fillMaxWidth()
                .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.72f), fieldShape)
                .border(1.dp, theme.ink(ColorRole.ACCENT).copy(alpha = 0.65f), fieldShape)
                .keyboardHost(entry)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (sample.isEmpty()) {
                Copy("Tap or press A here to type…", theme, MetricRole.BODY, ColorRole.MUTED, maxLines = 1)
            }
            BasicTextField(
                value = sample,
                onValueChange = { sample = it.take(120) },
                singleLine = true,
                cursorBrush = SolidColor(theme.ink(ColorRole.ACCENT)),
                textStyle = TextStyle(color = theme.ink(ColorRole.TEXT), fontSize = 16.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    entry.typing = false
                    keyboard?.hide()
                }),
                modifier = Modifier.fillMaxWidth().keyboardField(entry),
            )
        }
    }
}
