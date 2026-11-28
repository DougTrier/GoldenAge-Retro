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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.persistence.ScrapeRunRecord
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.util.UUID

/** No request until a fresh exact-record confirmation; a new revision discards that confirmation. */
@Composable
internal fun ScrapeRetryControls(context: Context, theme: Theme, record: ScrapeRunRecord,
    control: (suspend () -> Boolean) -> Unit, onPrepared: (UUID) -> Unit) {
    var command by remember(record.plan.identity.jobId, record.revision) { mutableStateOf<ScrapeRetryCommand?>(null) }
    val expected = command
    if (expected == null) Action(stringResource(R.string.scrape_jobs_retry), theme) {
        command = ScrapeRetryCommand(UUID.randomUUID(), record)
    } else {
        Copy(pluralStringResource(R.plurals.scrape_jobs_retry_note,
            Math.toIntExact(ScrapeRetryControl.remaining(expected.expected)),
            ScrapeRetryControl.remaining(expected.expected), expected.expected.pending.size), theme, MetricRole.CAPTION)
        Action(stringResource(R.string.scrape_jobs_retry_confirm), theme) {
            command = null
            control {
                val child = ScrapeRetryControl.prepare(context, expected) ?: return@control false
                onPrepared(child.plan.identity.jobId)
                val label = context.getString(if (child.plan.options.provider == ScrapeRunProvider.FREE_ART)
                    R.string.scrape_jobs_free else R.string.scrape_jobs_screen,
                    child.plan.identity.jobId.toString().take(8))
                ScrapeJobControl.resume(context, child, label)
                // Busy providers leave the actual prepared child Paused; no successful-running claim is made.
                true
            }
        }
        Action(stringResource(R.string.scrape_jobs_retry_back), theme) { command = null }
    }
}
