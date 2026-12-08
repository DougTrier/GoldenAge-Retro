/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.TalkHold
import com.goldenageretro.launcher.TalkQuestion
import com.goldenageretro.launcher.asking
import com.goldenageretro.launcher.glass
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.CoroutineScope

/** Header title, count, actions dropdown, and Refresh button for [AppsPage]. */
@Composable
internal fun AppsHeaderBar(
    theme: Theme,
    apps: List<AppEntry>?,
    numbers: NumberFormat,
    oneLine: Boolean,
    manage: FocusRequester,
    sources: FocusRequester,
    homeControl: FocusRequester,
    onToggleChoosing: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenHomeChooser: () -> Unit,
    onHomeSettings: () -> Unit,
    onRefresh: () -> Unit,
) {
    val title: @Composable () -> Unit = {
        Copy(stringResource(R.string.apps_title), theme, color = ColorRole.ACCENT, weight = 600, maxLines = 1)
    }
    val count: @Composable () -> Unit = {
        apps?.let {
            Copy(
                pluralStringResource(R.plurals.apps_count, it.size, numbers.format(it.size)),
                theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1,
            )
        }
    }
    val menuItems = listOf(
        AppsMenuItem(
            stringResource(R.string.apps_actions_choose),
            stringResource(R.string.apps_actions_choose_name),
            onPick = onToggleChoosing,
        ),
        AppsMenuItem(
            stringResource(R.string.apps_sources),
            stringResource(R.string.apps_sources_name),
            onPick = onOpenSources,
        ),
        AppsMenuItem(stringResource(R.string.apps_home_open), onPick = onOpenHomeChooser),
        AppsMenuItem(stringResource(R.string.apps_home_settings), onPick = onHomeSettings),
    )
    val actions: @Composable () -> Unit = {
        AppsActionsDropdown(
            theme, menuItems,
            Modifier.focusRequester(manage).focusRequester(sources).focusRequester(homeControl),
        )
        Action(
            stringResource(R.string.apps_refresh), theme, primary = apps.isNullOrEmpty(),
            compact = true, action = onRefresh,
        )
    }
    if (oneLine) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag(APPS_ACTIONS),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) { title(); count(); actions() }
    } else {
        FlowRow(
            Modifier.fillMaxWidth().defaultMinSize(minHeight = 32.dp).testTag(APPS_ACTIONS),
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { title(); Spacer(Modifier.weight(1f)); count(); actions() }
    }
}

/** Main grid/placeholder/voice-question viewport for [AppsPage]. */
@Composable
internal fun AppsGridViewport(
    theme: Theme,
    talk: TalkState,
    voice: TalkHold,
    view: AppsView,
    apps: List<AppEntry>?,
    management: AppManagement,
    iconPx: Int,
    refreshes: Int,
    occurrence: Any,
    pressEpoch: Int,
    getPressEpoch: () -> Int,
    choosing: Boolean,
    grid: LazyGridState,
    tileFocus: FocusRequester,
    focusTileKey: String?,
    onFocusedApp: (AppEntry) -> Unit,
    onOpenActions: (AppEntry, Any, Int) -> Unit,
    onOpen: (AppEntry, Any, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().clipToBounds()) {
        when {
            talk.asking() -> Column(
                Modifier.fillMaxSize()
                    .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                    .padding(theme.metric(MetricRole.GAP).dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { TalkQuestion(theme, talk, voice.controller, voice.allow) }
            apps == null -> Copy(
                stringResource(
                    if (view.status == AppsStatus.Unavailable) R.string.apps_unavailable else R.string.apps_loading,
                ),
                theme, color = ColorRole.MUTED,
            )
            apps.isEmpty() -> Copy(
                stringResource(
                    if (view.status == AppsStatus.Complete) R.string.apps_none else R.string.apps_none_readable,
                ),
                theme, color = ColorRole.MUTED,
            )
            else -> LazyVerticalGrid(
                GridCells.Adaptive(TILE_MIN),
                Modifier.fillMaxSize().testTag(APPS_GRID),
                state = grid,
                contentPadding = PaddingValues(bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(apps, key = { _, app -> tileKey(app) }) { index, app ->
                    val rendered = occurrence
                    val renderedEpoch = pressEpoch
                    AppTile(
                        theme, app, management, iconPx, refreshes, primary = index == 0, rendered = rendered,
                        focus = tileFocus.takeIf { tileKey(app) == focusTileKey }, epoch = getPressEpoch,
                        onFocused = { onFocusedApp(app) },
                        onActions = { onOpenActions(app, rendered, renderedEpoch) },
                    ) {
                        onFocusedApp(app)
                        if (choosing) onOpenActions(app, rendered, renderedEpoch)
                        else onOpen(app, rendered, renderedEpoch)
                    }
                }
            }
        }
    }
}

/** Modal host for Obtainium sources, App actions, and Android home chooser dialogs. */
@Composable
internal fun AppsModalsHost(
    theme: Theme,
    modal: AppsModal?,
    installed: InstalledApps,
    management: AppManagement,
    bridge: ObtainiumBridge,
    scope: CoroutineScope,
    getOccurrence: () -> Any,
    foreground: () -> Boolean,
    listed: (AppEntry) -> Boolean,
    onClearMessage: () -> Unit,
    onCloseModal: (AppsModal) -> Unit,
) {
    val actionsModal = (modal as? AppsModal.Actions)?.modal
    val actionsLabel by produceState<Pair<AppActionsModal, String?>?>(null, actionsModal) {
        value = null
        val shown = actionsModal ?: return@produceState
        value = shown to presentationOrNull { management.label(shown.entry) }
    }
    when (val current = modal) {
        is AppsModal.Sources -> ObtainiumSourcesDialog(
            theme, current.modal,
            onSend = {
                if (modal === current && foreground()) sendToObtainium(current.modal, bridge, scope, foreground)
            },
            onWebsite = {
                if (modal === current && current.modal.pending == null && foreground()) {
                    current.modal.website(bridge.openWebsite())
                }
            },
            onClose = { onCloseModal(current) },
        )
        is AppsModal.Actions -> {
            val actions = current.modal
            AppActionsDialog(
                theme, actions, actionsLabel?.takeIf { it.first === actions }?.second,
                onOpen = { rendered ->
                    if (modal === current && foreground() && listed(actions.entry) &&
                        actions.admit(rendered, getOccurrence())
                    ) {
                        if (installed.open(actions.entry)) { onClearMessage(); onCloseModal(current) }
                        else actions.openFailed()
                    }
                },
                onInfo = { rendered ->
                    if (modal === current && foreground() && listed(actions.entry) &&
                        actions.admit(rendered, getOccurrence())
                    ) {
                        openAppInfo(actions, management, scope, getOccurrence, { listed(actions.entry) }, foreground)
                    }
                },
                onClose = { onCloseModal(current) },
            )
        }
        is AppsModal.Home -> {
            val home = current.modal
            AndroidHomeDialog(
                theme, home,
                onChoose = { rendered, target ->
                    if (modal === current && foreground() && home.admitChoice(rendered, target)) {
                        home.answered(management.openHome(target))
                    }
                },
                onReadAgain = { rendered ->
                    if (modal === current && foreground() && home.admitAction(rendered)) {
                        readHomes(home, management, scope, foreground)
                    }
                },
                onSettings = { rendered ->
                    if (modal === current && foreground() && home.admitAction(rendered)) {
                        home.answered(management.homeSettings())
                    }
                },
                onClose = { onCloseModal(current) },
            )
        }
        null -> Unit
    }
}
