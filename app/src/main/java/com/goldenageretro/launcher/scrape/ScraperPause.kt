/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.R

/**
 * When a paused provider may be asked again, as this device shows a time in its own format (baseline 519, INV-434): the
 * time alone today, with the date when the pause runs into another day (a pause lasts at most one day).
 */
internal fun pauseTime(context: Context, untilMillis: Long): String = DateUtils.formatDateTime(context, untilMillis,
    if (DateUtils.isToday(untilMillis)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE)

/** "ScreenScraper asked Goldenage to wait until …. Nothing was sent." for a request that was not sent. */
@Composable
internal fun pausedLine(result: ScraperResult.Paused): String =
    stringResource(R.string.scraper519_paused, pauseTime(LocalContext.current, result.untilMillis))
