/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * The Manual's bundled help (baseline 167): Make yourself at home and Leaving a game as before, then how to arrange the
 * screens and recover when a choice is not remembered, the setup topics (baseline 174: folders, scanning, controller,
 * voice, ScreenScraper and appearance), and the platform menu's artwork choices, followed by current Library/Apps/BBS help (baseline259). Plain text in the
 * theme's own panel, read from the app's resources: no web page, link, search or action, so reading it changes nothing.
 * It scrolls with the page, as the Manual always has. [measured] hears where each topic (its title and text, by
 * reading-order position) is placed, so a reading place can be remembered against the topic itself (baseline 178);
 * each topic's two lines keep the panel's own gap, so nothing moves.
 */
@Composable
internal fun ManualTopicsPanel(theme: Theme, embedded: Boolean = false,
    measured: (Int, LayoutCoordinates) -> Unit = { _, _ -> }) {
    val body: @Composable ColumnScope.() -> Unit = {
        Topic(theme, 0, measured) {
            Copy(stringResource(R.string.manual_title), theme, MetricRole.TITLE)
            Copy(stringResource(R.string.manual_message), theme)
        }
        Topic(theme, 1, measured) {
            Copy(stringResource(R.string.manual_leaving_title), theme, MetricRole.TITLE)
            Copy(stringResource(R.string.manual_leaving), theme)
        }
        TOPICS.forEachIndexed { index, (title, bodyRes) ->
            Topic(theme, index + 2, measured) {
                Copy(stringResource(title), theme, MetricRole.HEAD, ColorRole.ACCENT)
                Copy(stringResource(bodyRes), theme)
            }
        }
        ManualAdditionalTopics.ALL.forEachIndexed { index, topic ->
            Topic(theme, TOPICS.size + 2 + index, measured) {
                Copy(stringResource(topic.title), theme, MetricRole.HEAD, ColorRole.ACCENT)
                Copy(stringResource(topic.body), theme)
            }
        }
    }
    if (embedded) {
        Column(verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp), content = body)
    } else Panel(theme, content = body)
}

/** One topic's title and text, the panel's gap apart, reporting where it is placed. */
@Composable
private fun Topic(theme: Theme, position: Int, measured: (Int, LayoutCoordinates) -> Unit,
    content: @Composable ColumnScope.() -> Unit) = Column(Modifier.onGloballyPositioned { measured(position, it) },
    verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp), content = content)

/** Each topic's heading and its text, in reading order. */
private val TOPICS = listOf(
    R.string.manual_arrange_title to R.string.manual_arrange,
    R.string.manual_keep_title to R.string.manual_keep,
    R.string.manual_remembering_title to R.string.manual_remembering,
    R.string.manual_not_remembered_title to R.string.manual_not_remembered,
    R.string.manual_unconfirmed_title to R.string.manual_unconfirmed,
    R.string.manual_unavailable_title to R.string.manual_unavailable,
    R.string.manual_folders_title to R.string.manual_folders,
    R.string.manual_scanning_title to R.string.manual_scanning,
    R.string.manual_controller_title to R.string.manual_controller,
    R.string.manual_voice_title to R.string.manual_voice,
    R.string.manual_scraper_title to R.string.manual_scraper,
    R.string.manual_appearance_title to R.string.manual_appearance,
    R.string.manual_artwork_title to R.string.manual_artwork,
)
