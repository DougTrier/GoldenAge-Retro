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
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

@Composable
internal fun ImageArchiveHistory1016(theme: Theme, status: ImageStatus1013, control: ImageControl1014) {
    val details = status.snapshot.archiveDetails
    if (details == null || details.entries.isEmpty()) return
    Copy(stringResource(R.string.image1016_historical), theme, MetricRole.CAPTION, ColorRole.MUTED)
    for (entry in details.entries) {
        Copy(entry.name, theme, MetricRole.CAPTION, ColorRole.ACCENT)
        val kind = when (entry.kind) {
            ImageArchiveKind1016.Receipt -> R.string.image1016_receipt
            ImageArchiveKind1016.Discarded -> R.string.image1016_discarded
            ImageArchiveKind1016.Namespace -> R.string.image1016_namespace
        }
        Copy(stringResource(kind), theme, MetricRole.CAPTION)
        ImageArchiveRecord1016(theme, entry.record)
        ImageKeptStart1029(theme, status, entry, entry.kept1029, control)
        ImageNamespaceView1025(theme, status, entry, control)
        if (ImageArchiveRestoreChecks1024.admits(status.snapshot, entry)) {
            Copy(stringResource(R.string.image1024_scope), theme, MetricRole.CAPTION, ColorRole.MUTED)
            ImageAction1014(theme, status, R.string.image1024_restore) { control.restore1024(status, entry) }
        }
        if (ImageReclaimChecks1018.admits(status.snapshot, entry)) {
            Copy(stringResource(R.string.image1018_scope), theme, MetricRole.CAPTION, ColorRole.MUTED)
            ImageAction1014(theme, status, R.string.image1018_clean) { control.reclaim(status, entry) }
        }
    }
    ImageKeptView1029(theme, status, control)
    ImageHistoryNavigation1019(theme, status, control)
}

@Composable
internal fun ImageArchiveRecord1016(theme: Theme, record: ImageJournalRecord1007?) {
    if (record == null) {
        Copy(stringResource(R.string.image1016_unverified), theme, MetricRole.CAPTION)
        return
    }
    Copy(stringResource(if (record.phase == ImageJournalPhase1007.Completed) R.string.image1016_completed
        else R.string.image1016_unfinished), theme, MetricRole.CAPTION)
    Copy(stringResource(R.string.image1015_image_file, record.plan.image.name), theme, MetricRole.CAPTION)
    Copy(stringResource(R.string.image1015_credits_file, record.plan.credits.name), theme, MetricRole.CAPTION)
}
