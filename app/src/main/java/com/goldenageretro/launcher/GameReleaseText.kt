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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * Renders a game's release title for the Library grid and shared views (baseline 282, INV-374).
 *
 * When [ordinal] is null or non-positive, preserves the old title rendering without a row wrapper.
 * When [ordinal] is positive, renders the ordinal in a separate non-ellipsized [Copy] before the
 * title text, with remaining width bounded for the title text, using existing theme roles and gap.
 * Neither the row nor the text attach click, focus, or key handlers.
 */
@Composable
internal fun ReleaseTitle(
    theme: Theme,
    text: String,
    ordinal: Long?,
    size: MetricRole = MetricRole.BODY,
    color: ColorRole = ColorRole.TEXT,
    weight: Int? = null,
    scale: Float = 1f,
    maxLines: Int = Int.MAX_VALUE,
    centred: Boolean = false
) {
    if (ordinal == null || ordinal <= 0L) {
        Copy(
            text = text,
            theme = theme,
            size = size,
            color = color,
            weight = weight,
            scale = scale,
            maxLines = maxLines,
            centred = centred
        )
        return
    }

    val gap = (theme.metric(MetricRole.GAP) * 0.5f).dp
    val alignment = if (maxLines == 1) Alignment.CenterVertically else Alignment.Top
    val arrangement = if (centred) Arrangement.spacedBy(gap, Alignment.CenterHorizontally) else Arrangement.spacedBy(gap)
    Row(
        horizontalArrangement = arrangement,
        verticalAlignment = alignment
    ) {
        Copy(
            text = stringResource(R.string.release282_ordinal, ordinal),
            theme = theme,
            size = size,
            color = color,
            weight = weight,
            scale = scale,
            maxLines = Int.MAX_VALUE,
            centred = false
        )
        Box(modifier = Modifier.weight(1f, fill = false)) {
            Copy(
                text = text,
                theme = theme,
                size = size,
                color = color,
                weight = weight,
                scale = scale,
                maxLines = maxLines,
                centred = centred
            )
        }
    }
}

/**
 * Supplies a localized full title/source label and optional view number for existing consumer
 * semantics (baseline 282, INV-374).
 *
 * Preserves all qualifier and source text without ellipsis, parser guesses, or private directories.
 * This name is descriptive and is not an action target.
 */
@Composable
internal fun releaseSelectionName(label: ReleaseLabel, ordinal: Long? = null): String {
    val description = when {
        !label.qualifiers.isNullOrBlank() && label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
            stringResource(R.string.release282_selection_full, label.title, label.qualifiers, label.sourceLabel)
        !label.qualifiers.isNullOrBlank() ->
            stringResource(R.string.release282_selection_qualifiers, label.title, label.qualifiers)
        label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
            stringResource(R.string.release282_selection_source, label.title, label.sourceLabel)
        else ->
            label.title
    }
    return if (ordinal != null && ordinal > 0L) {
        stringResource(R.string.release282_selection_numbered, ordinal, description)
    } else {
        description
    }
}
