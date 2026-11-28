/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ImageKeptStart1029(theme: Theme, status: ImageStatus1013, entry: ImageArchiveEntry1016,
    location: ImageKeptLocation1029?, control: ImageControl1014) {
    if (ImageKeptOps1029.admits(status.snapshot, ImageOperation1013.BrowseKept, entry, location, null))
        ImageAction1014(theme, status, R.string.image1029_review) {
            control.operate(status, ImageOperation1013.BrowseKept, entry, keptLocation1029 = location)
        }
}

@Composable
internal fun ImageKeptView1029(theme: Theme, status: ImageStatus1013, control: ImageControl1014) {
    val review = status.snapshot.keptReview1029 ?: return
    Copy(stringResource(R.string.image1029_title), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    Copy(stringResource(R.string.image1029_scope), theme, MetricRole.CAPTION, ColorRole.MUTED)
    if (review.failed) Copy(stringResource(R.string.image1029_failed), theme, MetricRole.CAPTION)
    else if (review.entries.isEmpty()) Copy(stringResource(R.string.image1029_empty), theme, MetricRole.CAPTION)
    for (entry in review.entries) ImageKeptItem1029(theme, status, review, entry, control)
    AppearanceButtons872(theme) {
        for ((operation, label) in actions1029) {
            if (ImageKeptOps1029.admits(status.snapshot, operation, null, review.location, null))
                ImageAction1014(theme, status, label) {
                    control.operate(status, operation, keptLocation1029 = review.location)
                }
        }
    }
}

@Composable
private fun ImageKeptItem1029(theme: Theme, status: ImageStatus1013, review: ImageKeptReview1029,
    item: ImageKeptObservation1029, control: ImageControl1014) {
    val choice = item.choice
    val role = when (imageKeptRole1029(item.name)) {
        "payload" -> R.string.image1029_image
        "credits.json" -> R.string.image1029_credits
        "insert-image" -> R.string.image1029_image_note
        else -> R.string.image1029_credits_note
    }
    Copy(stringResource(role), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    if (choice == null) Copy(stringResource(R.string.image1029_unavailable), theme, MetricRole.CAPTION)
    else {
        val count = choice.file.bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        Copy(pluralStringResource(R.plurals.image1029_bytes, count, choice.file.bytes), theme, MetricRole.CAPTION)
        val modified = DateFormat.getDateTimeInstance().format(Date(choice.file.modified * MILLIS1029))
        Copy(modified, theme, MetricRole.CAPTION)
        if (ImageKeptOps1029.admits(status.snapshot, ImageOperation1013.DiscardKept, null, review.location, choice))
            ImageAction1014(theme, status, R.string.image1029_discard) {
                control.operate(status, ImageOperation1013.DiscardKept, keptLocation1029 = review.location,
                    keptChoice1029 = choice)
            }
    }
}

private val actions1029 = listOf(ImageOperation1013.RefreshKept to R.string.image1029_refresh,
    ImageOperation1013.PreviousKept to R.string.image1029_previous,
    ImageOperation1013.NextKept to R.string.image1029_next,
    ImageOperation1013.EarlierKept to R.string.image1027_earlier,
    ImageOperation1013.LaterKept to R.string.image1027_later)
private const val MILLIS1029 = 1000L
