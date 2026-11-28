/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.GameDetailsPreview
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import androidx.compose.ui.platform.LocalContext

/** The actual shared native Details layout in a read-only editor subtree, with Stop/return outside its pixels. */
@Composable
internal fun ThemeDetailsScreen(theme: Theme, host: ThemeContextHost, selection: ThemeDetailsSelection) {
    val context = LocalContext.current.applicationContext
    val gap = theme.metric(MetricRole.GAP).dp
    val label = stringResource(R.string.theme_details_preview_title)
    Column(Modifier.fillMaxSize().padding(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
        DetailsPreviewActions(theme, host)
        Copy(stringResource(R.string.theme_details_read_only), theme, MetricRole.CAPTION, ColorRole.MUTED)
        DetailsSourcePrivacy(host, selection) { privacy, status ->
            ThemeViewSurface(theme, ScreenScope.MAIN, "details", label,
                Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = label }, privacy = privacy) { shown ->
                when (status) {
                    ThemeDetailsSourceStatus.READY -> GameDetailsPreview(shown, selection.game, GameArt.shared(context))
                    ThemeDetailsSourceStatus.CHECKING -> Copy(stringResource(R.string.theme_details_checking), shown)
                    ThemeDetailsSourceStatus.UNAVAILABLE -> Copy(stringResource(R.string.theme_details_unavailable), shown)
                }
            }
        }
    }
}

@Composable
private fun DetailsPreviewActions(theme: Theme, host: ThemeContextHost) {
    @Composable fun Back(modifier: Modifier) = Action(stringResource(R.string.theme_details_back), theme, modifier) {
        host.snapshot()?.let { state ->
            host.request(ThemeContextCommand(state.source, state.turn, ThemeContext.CONTROLS)) { action -> action(); true }
        }
    }
    @Composable fun Stop(modifier: Modifier) = Action(stringResource(R.string.theme_color_stop), theme, modifier,
        primary = true) { ComputerThemeEditor.stop() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 600.dp) Column(verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
            Back(Modifier.fillMaxWidth()); Stop(Modifier.fillMaxWidth())
        } else Row(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
            Back(Modifier.weight(1f)); Stop(Modifier.weight(1f))
        }
    }
}
