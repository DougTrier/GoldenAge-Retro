/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.rememberKeyboardShown
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

internal enum class AppearanceSection872(@StringRes val label: Int) {
    Elements(R.string.theming1052_elements), Words(R.string.theming1052_words),
    Colours(R.string.look_colours), Sizes(R.string.look_sizes), Fonts(R.string.look_fonts),
    Background(R.string.look_background), Icons(R.string.look_icon_packs),
    Named(R.string.look_named), Share(R.string.look_share),
    // Appended (baseline 1083, IMP-32.08): background music, off by default.
    Sound(R.string.sound1083_section),
}

/** Wide pages use their width; each reader has a finite independent viewport. Large text stays readable. */
@Composable
internal fun AppearanceShell872(theme: Theme, owner: Any, header: @Composable (AppearanceSection872) -> Unit,
    keyboardVisible: Boolean = rememberKeyboardShown(),
    body: @Composable (AppearanceSection872) -> Unit) {
    var sectionName by rememberSaveable { mutableStateOf(AppearanceSection872.Elements.name) }
    val section = AppearanceSection872.entries.firstOrNull { it.name == sectionName } ?: AppearanceSection872.Elements
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= (theme.metric(MetricRole.ACTION) * WIDE_ACTIONS).dp &&
            LocalDensity.current.fontScale <= NORMAL_TEXT
        val tightInput = keyboardVisible && maxHeight < (theme.metric(MetricRole.ACTION) * INPUT_ACTIONS).dp
        CompositionLocalProvider(LocalAppearanceInputTight872 provides tightInput) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            if (!tightInput) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                Copy(stringResource(R.string.look_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
                LookDropdown872(theme, stringResource(section.label),
                    AppearanceSection872.entries.map { LookOption872(it.name, stringResource(it.label)) },
                    section.name, owner) { sectionName = it }
            }
            if (wide) Row(Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                Column(Modifier.weight(HEADER_SHARE).verticalScroll(rememberScrollState())) { header(section) }
                Column(Modifier.weight(1f - HEADER_SHARE).verticalScroll(rememberScrollState())) { body(section) }
            } else Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(theme.tight())) { header(section); body(section) }
        }
        }
    }
}

private const val WIDE_ACTIONS = 12
private const val NORMAL_TEXT = 1.1f
private const val HEADER_SHARE = 0.34f

private const val INPUT_ACTIONS = 3
