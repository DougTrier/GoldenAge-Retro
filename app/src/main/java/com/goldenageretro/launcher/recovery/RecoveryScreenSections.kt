/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.content.Context
import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.DatabaseUpgradeStatus

/** Renders the top status heading and explanation for [RecoveryScreen]. */
@Composable
internal fun RecoveryHeaderSection(
    resources: Resources,
    restoring: Boolean,
    starting: Boolean,
    upgrading: DatabaseUpgradeStatus.Phase?,
    retryPending: Boolean,
    retryFailed: Boolean,
) {
    when {
        restoring -> {
            Line(
                text = safeString(
                    resources, R.string.restoring_title, "Restoring your library from the last good start",
                ),
                size = 22, color = RecoveryPalette.Accent, bold = true,
            )
            Line(
                text = safeString(
                    resources, R.string.restoring_body,
                    "Goldenage had trouble starting several times in a row, so it is going back to your " +
                        "library as it was the last time it started well. The newer copy is kept. This can " +
                        "take a minute on a large library.",
                ),
                size = 15, color = RecoveryPalette.Text,
            )
        }
        starting && upgrading != null -> {
            Line(
                safeString(resources, R.string.recovery_updating_title, "Applying a library update"),
                size = 22, color = RecoveryPalette.Accent, bold = true,
            )
            Line(
                safeString(
                    resources, R.string.recovery_updating_body,
                    "This update happens once. Your library is being prepared for this version of Goldenage. " +
                        "Your game files and saves stay unchanged.",
                ),
                size = 15, color = RecoveryPalette.Text,
            )
            val phase = when (upgrading) {
                DatabaseUpgradeStatus.Phase.Checking ->
                    safeString(resources, R.string.recovery_update_checking, "Checking your library…")
                DatabaseUpgradeStatus.Phase.Copying ->
                    safeString(resources, R.string.recovery_update_copying, "Making a recovery copy…")
                DatabaseUpgradeStatus.Phase.Updating ->
                    safeString(resources, R.string.recovery_update_applying, "Updating your library…")
                DatabaseUpgradeStatus.Phase.Verifying ->
                    safeString(resources, R.string.recovery_update_verifying, "Checking the updated library…")
                DatabaseUpgradeStatus.Phase.Finishing ->
                    safeString(resources, R.string.recovery_update_finishing, "Finishing the update…")
            }
            Box(Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
                Line(phase, size = 15, color = RecoveryPalette.Accent)
            }
        }
        starting -> {
            Line(
                text = safeString(resources, R.string.recovery_starting_title, "Starting Goldenage Retro…"),
                size = 22, color = RecoveryPalette.Accent, bold = true,
            )
            Line(
                text = safeString(
                    resources, R.string.recovery_starting_body,
                    "Preparing to start. If startup takes a while or stops, safe recovery options remain available.",
                ),
                size = 15, color = RecoveryPalette.Text,
            )
        }
        else -> {
            Line(
                text = safeString(resources, R.string.recovery_title, "Goldenage Retro is in safe mode"),
                size = 22, color = RecoveryPalette.Accent, bold = true,
            )
            when {
                retryFailed -> Line(
                    text = safeString(
                        resources, R.string.recovery_retry_failed,
                        "The start request was not acknowledged. Safe mode remains active.",
                    ),
                    size = 14, color = RecoveryPalette.Accent,
                )
                retryPending -> Line(
                    text = safeString(resources, R.string.recovery_retry_pending, "A start attempt is in progress…"),
                    size = 14, color = RecoveryPalette.Muted,
                )
                else -> Line(
                    text = safeString(
                        resources, R.string.recovery_body,
                        "Goldenage had trouble starting normally and opened this safe recovery screen. " +
                            "Safe mode does not delete your game files or saves.",
                    ),
                    size = 15, color = RecoveryPalette.Text,
                )
            }
        }
    }
}

/** Always-reachable system escape controls shared across all recovery sub-views (INV-23). */
@Composable
internal fun RecoveryEscapesBar(
    context: Context,
    resources: Resources,
    retryEnabled: Boolean,
    actionToken: Long,
    viewToken: Long,
    mode: RecoveryMode,
    admitAction: (Long, Long, RecoveryMode) -> Boolean,
    onTryAgain: () -> Unit,
    onStatusMessage: (String?) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Choice(
            label = safeString(resources, R.string.recovery_try_again, "Try Goldenage again"),
            primary = true,
            enabled = retryEnabled,
            actionToken = actionToken,
            viewToken = viewToken,
            mode = mode,
            admitAction = admitAction,
        ) { onTryAgain() }

        Choice(
            label = safeString(resources, R.string.recovery_change_home, "Change Home app"),
            actionToken = actionToken,
            viewToken = viewToken,
            mode = mode,
            admitAction = admitAction,
        ) {
            val homeName = safeString(resources, R.string.recovery_screen_name_home, "Change Home app")
            val outcome = RecoveryEscapes.openHomeSettings(context)
            onStatusMessage(
                formatEscapeMessage(resources, escapeOutcomeMessage(outcome, homeName, supportsFallback = true)),
            )
        }

        Choice(
            label = safeString(resources, R.string.recovery_android_settings, "Android settings"),
            actionToken = actionToken,
            viewToken = viewToken,
            mode = mode,
            admitAction = admitAction,
        ) {
            val settingsName = safeString(resources, R.string.recovery_screen_name_settings, "Android settings")
            val outcome = RecoveryEscapes.openAndroidSettings(context)
            onStatusMessage(
                formatEscapeMessage(resources, escapeOutcomeMessage(outcome, settingsName, supportsFallback = false)),
            )
        }

        Choice(
            label = safeString(resources, R.string.recovery_app_info, "App info"),
            actionToken = actionToken,
            viewToken = viewToken,
            mode = mode,
            admitAction = admitAction,
        ) {
            val appInfoName = safeString(resources, R.string.recovery_screen_name_app_info, "App info")
            val outcome = RecoveryEscapes.openAppInfo(context)
            onStatusMessage(
                formatEscapeMessage(resources, escapeOutcomeMessage(outcome, appInfoName, supportsFallback = true)),
            )
        }
    }
}

/** Main recovery view action row for entering Offline help and Open an app sub-views. */
@Composable
internal fun RecoveryMainChoices(
    resources: Resources,
    helpOrigin: FocusRequester,
    appsOrigin: FocusRequester,
    actionToken: Long,
    viewToken: Long,
    mode: RecoveryMode,
    admitAction: (Long, Long, RecoveryMode) -> Boolean,
    onOpenHelp: () -> Unit,
    onOpenApps: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Choice(
            label = safeString(resources, R.string.recovery_help_choice, "Offline help"),
            modifier = Modifier.focusRequester(helpOrigin),
            actionToken = actionToken,
            viewToken = viewToken,
            mode = mode,
            admitAction = admitAction,
        ) { onOpenHelp() }

        Choice(
            label = safeString(resources, R.string.recovery_apps_choice, "Open an app"),
            modifier = Modifier.focusRequester(appsOrigin),
            actionToken = actionToken,
            viewToken = viewToken,
            mode = mode,
            admitAction = admitAction,
        ) { onOpenApps() }
    }
}
