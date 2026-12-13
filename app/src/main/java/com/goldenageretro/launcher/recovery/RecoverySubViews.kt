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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.ManualTopic
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.AppsStatus

/** Bounded offline-help items rendered inside the [RecoveryScreen] lazy list. */
internal fun LazyListScope.recoveryHelpItems(
    resources: Resources?,
    helpTopics: List<ManualTopic>?,
    helpLoading: Boolean,
    selectedTopic: ManualTopic?,
    currentActionToken: Long,
    currentViewToken: Long,
    currentMode: RecoveryMode,
    admitAction: (Long, Long, RecoveryMode) -> Boolean,
    onReturnToMain: () -> Unit,
    onSelectTopic: (ManualTopic?) -> Unit,
) {
    if (helpTopics?.any { it.id == RecoveryHelp.FALLBACK_TOPIC.id } == true) {
        item(key = "help_fallback_note") {
            Line(
                safeString(
                    resources,
                    R.string.recovery_help_error,
                    "The offline help catalog could not be loaded. Showing basic safe mode guidance.",
                ),
                14,
                RecoveryPalette.Accent,
            )
        }
    }
    item(key = "help_header") {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Line(
                text = safeString(resources, R.string.recovery_help_title, "Safe mode help"),
                size = 18,
                color = RecoveryPalette.Accent,
                bold = true,
            )
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Choice(
                label = mirrorBackArrow(safeString(resources, R.string.recovery_back_to_safe, "◀ Safe mode menu"), rtl),
                actionToken = currentActionToken,
                viewToken = currentViewToken,
                mode = currentMode,
                admitAction = admitAction,
                action = onReturnToMain,
            )
        }
    }

    if (helpTopics == null || helpLoading) {
        item(key = "help_loading") {
            Line(
                text = safeString(resources, R.string.recovery_help_loading, "Loading offline help topics…"),
                size = 14,
                color = RecoveryPalette.Muted,
            )
        }
    } else if (selectedTopic != null) {
        item(key = "help_topic_detail") {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Line(selectedTopic.title, 16, RecoveryPalette.Accent, bold = true)
                Line(selectedTopic.body, 14, RecoveryPalette.Text)
            }
        }
        item(key = "help_topic_back") {
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Choice(
                label = mirrorBackArrow(safeString(resources, R.string.recovery_back_to_topics, "◀ Back to topics"), rtl),
                actionToken = currentActionToken,
                viewToken = currentViewToken,
                mode = currentMode,
                admitAction = admitAction,
                action = { onSelectTopic(null) },
            )
        }
    } else {
        items(helpTopics, key = { "help_topic_${it.id}" }) { topic ->
            Choice(
                label = topic.title,
                actionToken = currentActionToken,
                viewToken = currentViewToken,
                mode = currentMode,
                admitAction = admitAction,
                action = { onSelectTopic(topic) },
            )
        }
    }
}

/** Bounded installed-apps items rendered inside the [RecoveryScreen] lazy list. */
@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.recoveryAppsItems(
    context: Context,
    resources: Resources?,
    appsSnapshot: RecoveryAppsSnapshot?,
    appsLoading: Boolean,
    currentActionToken: Long,
    currentViewToken: Long,
    currentMode: RecoveryMode,
    admitAction: (Long, Long, RecoveryMode, RecoveryAppsSnapshot?) -> Boolean,
    onRefresh: () -> Unit,
    onReturnToMain: () -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    item(key = "apps_header") {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Line(
                text = safeString(resources, R.string.recovery_apps_title, "Installed applications"),
                size = 18,
                color = RecoveryPalette.Accent,
                bold = true,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(
                    label = safeString(resources, R.string.apps_refresh, "Refresh"),
                    enabled = !appsLoading,
                    actionToken = currentActionToken,
                    viewToken = currentViewToken,
                    mode = currentMode,
                    admitAction = { at, vt, m -> admitAction(at, vt, m, null) },
                    action = onRefresh,
                )
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                Choice(
                    label = mirrorBackArrow(safeString(resources, R.string.recovery_back_to_safe, "◀ Safe mode menu"), rtl),
                    actionToken = currentActionToken,
                    viewToken = currentViewToken,
                    mode = currentMode,
                    admitAction = { at, vt, m -> admitAction(at, vt, m, null) },
                    action = onReturnToMain,
                )
            }
        }
    }

    if (appsLoading && appsSnapshot == null) {
        item(key = "apps_loading") {
            Line(
                text = safeString(resources, R.string.recovery_apps_loading, "Loading installed applications…"),
                size = 14,
                color = RecoveryPalette.Muted,
            )
        }
    } else if (appsSnapshot == null || appsSnapshot.status == AppsStatus.Unavailable) {
        item(key = "apps_unavailable") {
            Line(
                text = safeString(
                    resources,
                    R.string.recovery_apps_unavailable,
                    "Installed applications could not be read. Choose Refresh to try again.",
                ),
                size = 14,
                color = RecoveryPalette.Accent,
            )
        }
    } else {
        val items = appsSnapshot.items
        if (items.isEmpty()) {
            item(key = "apps_empty_state") {
                when (appsSnapshot.status) {
                    AppsStatus.Loading -> Line(
                        safeString(resources, R.string.recovery_apps_loading, "Loading installed applications…"),
                        14,
                        RecoveryPalette.Muted,
                    )
                    AppsStatus.Complete -> Line(
                        safeString(resources, R.string.recovery_apps_empty, "No installed applications found."),
                        14,
                        RecoveryPalette.Muted,
                    )
                    AppsStatus.Partial -> Line(
                        safeString(
                            resources,
                            R.string.recovery_apps_partial_empty,
                            "No apps could be read for this profile right now.",
                        ),
                        14,
                        RecoveryPalette.Muted,
                    )
                    AppsStatus.RefreshFailed -> Line(
                        safeString(
                            resources,
                            R.string.recovery_apps_refresh_failed_empty,
                            "Could not refresh installed applications. No apps are currently listed. " +
                                "Choose Refresh to try again.",
                        ),
                        14,
                        RecoveryPalette.Muted,
                    )
                    AppsStatus.Unavailable -> Line(
                        safeString(
                            resources,
                            R.string.recovery_apps_unavailable,
                            "Installed applications could not be read. Choose Refresh to try again.",
                        ),
                        14,
                        RecoveryPalette.Accent,
                    )
                }
            }
        } else {
            if (appsSnapshot.status == AppsStatus.Partial) {
                item(key = "apps_partial_note") {
                    Line(
                        safeString(
                            resources,
                            R.string.recovery_apps_partial,
                            "Some apps could not be read and may be missing.",
                        ),
                        13,
                        RecoveryPalette.Muted,
                    )
                }
            } else if (appsSnapshot.status == AppsStatus.RefreshFailed) {
                item(key = "apps_refresh_failed_note") {
                    Line(
                        safeString(
                            resources,
                            R.string.apps_refresh_failed,
                            "Couldn't refresh. Showing your apps as they were.",
                        ),
                        13,
                        RecoveryPalette.Muted,
                    )
                }
            }

            items(
                items = items,
                key = { "app_${it.entry.component.flattenToString()}_${it.entry.user}" },
            ) { item ->
                val labelText = if (item.profileTag != null) {
                    "${item.displayLabel} (${item.profileTag})"
                } else {
                    item.displayLabel
                }
                Choice(
                    label = labelText,
                    actionToken = currentActionToken,
                    viewToken = currentViewToken,
                    mode = currentMode,
                    admitAction = { at, vt, m -> admitAction(at, vt, m, appsSnapshot) },
                ) {
                    when (RecoveryApps.open(context, item.entry)) {
                        RecoveryOpenOutcome.Accepted -> {
                            onStatusMessage(
                                safeString(
                                    resources,
                                    R.string.recovery_apps_opened,
                                    "Request to open %1\$s was accepted by Android.",
                                    item.displayLabel,
                                ),
                            )
                            onReturnToMain()
                        }
                        RecoveryOpenOutcome.Failed -> {
                            onStatusMessage(
                                safeString(
                                    resources,
                                    R.string.recovery_apps_open_failed,
                                    "Could not open %1\$s. It may have been uninstalled or disabled.",
                                    item.displayLabel,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun mirrorBackArrow(label: String, rtl: Boolean): String = if (rtl) label.replace("◀", "▶") else label
