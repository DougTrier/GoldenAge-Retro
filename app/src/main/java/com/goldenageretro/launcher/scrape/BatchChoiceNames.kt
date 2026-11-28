/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.SCRAPE_ORDER
import com.goldenageretro.launcher.kindName
import com.goldenageretro.persistence.ScrapeRunProvider

/** Names come only from this admitted job's immutable options; rendering starts no work. */
@Composable
internal fun batchChoiceNames(run: BatchProgress): String {
    val options = run.choices
    return when {
        options == null -> stringResource(if (run.state == BatchState.RUNNING)
            R.string.batch_choices_loading else R.string.batch_choices_unavailable)
        options.provider != ScrapeRunProvider.SCREEN_SCRAPER -> stringResource(R.string.batch_choices_unavailable)
        else -> {
            val choice = remember(options) { ScrapeRunChoices.choice(options) }
            val names = SCRAPE_ORDER.filter { it in choice.kinds }.map { kindName(it) } +
                listOfNotNull(stringResource(R.string.scrape_details_short).takeIf { choice.details })
            names.joinToString(", ")
        }
    }
}
