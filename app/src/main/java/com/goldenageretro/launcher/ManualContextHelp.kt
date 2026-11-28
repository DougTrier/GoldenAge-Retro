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
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

private val LocalManualContextHelp = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/** Only workspace section content receives help; ordinary Settings retains its existing layout. */
@Composable
internal fun ManualContextHelpHost(theme: Theme, state: ManualWorkspaceState, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalManualContextHelp provides { ManualContextHelp(theme, state) }) { content() }
}

/** Explicitly placed once in the first panel of each section without a specific reviewed article. */
@Composable
internal fun ManualContextHelpSlot() { LocalManualContextHelp.current?.invoke() }

/** Missing specific help is explained in Settings without moving the Manual reader or controller focus. */
@Composable
internal fun ManualContextHelp(theme: Theme, state: ManualWorkspaceState) {
    val hasSpecific = state.section.isEmpty() || ManualSettingLinks.topic(state.section) != null
    if (!state.follow || state.fromGoTo || hasSpecific) return
    val ticket = ManualRelatedHelp(state)
    DisposableEffect(ticket) { onDispose { ticket.retire() } }
    val gap = theme.metric(MetricRole.GAP).dp
    Column(Modifier.padding(vertical = gap), verticalArrangement = Arrangement.spacedBy(gap)) {
        Copy(stringResource(R.string.manual801_no_specific_help), theme)
        if (ticket.topicId != null) {
            Action(stringResource(R.string.manual801_related_copies), theme, compact = true) { ticket.open() }
        }
    }
}

/** A related category is explicit, scoped to this exact route, and cannot be revived by A→B→A navigation. */
internal class ManualRelatedHelp(private val state: ManualWorkspaceState) {
    private val route = state.settingsRoute
    private var current = true
    val topicId: String? = if (route.lastOrNull() == "storage") "manual.copies" else null

    fun retire() { current = false }

    fun open(): Boolean {
        val allowed = topicId != null && eligible()
        if (allowed) state.followRequest = ManualTopicRequest(checkNotNull(topicId))
        return allowed
    }

    private fun eligible(): Boolean {
        val sameContext = state.settingsRoute === route && state.follow && !state.fromGoTo
        val needsHelp = ManualSettingLinks.topic(state.section) == null && state.openTopic != topicId &&
            state.followRequest?.topicId != topicId
        return current && sameContext && needsHelp
    }
}
