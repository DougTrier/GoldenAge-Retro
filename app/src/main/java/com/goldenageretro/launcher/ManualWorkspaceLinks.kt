/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

/**
 * Which Manual topic explains which Settings section (IMP-13.02, MANUAL.md "Go to setting"): a topic with a section
 * offers Go to; a section opened in the Settings pane opens its topic under Follow settings. Only sections the
 * workspace's Settings pane shows in place are named, so Go to never leaves the workspace.
 */
internal object ManualSettingLinks {
    private val TOPIC_TO_SECTION = linkedMapOf(
        "manual.arrange" to "arrange",
        "manual.scraper" to "scraper",
        "manual.cover_style" to "cover-style",
        "manual.panels" to "panels",
        "manual.achievements" to "retroachievements",
        "manual.steam" to "steam",
    )
    private val SECTION_TO_TOPIC = TOPIC_TO_SECTION.entries.associate { (topic, section) -> section to topic }

    fun section(topicId: String?): String? = topicId?.let { TOPIC_TO_SECTION[it] }
    fun topic(section: String): String? = SECTION_TO_TOPIC[section]

    /** The Settings sections the workspace pane shows in place; any other opens the full Settings page. */
    val IN_PLACE = setOf("arrange", "advanced", "scraper", "cover-style", "history", "graphics", "panels",
        "retroachievements", "steam", "storage")

    /** A setting's name for "Go to …", when it has a short one. */
    fun label(section: String): Int = when (section) {
        "arrange" -> R.string.arrange_title
        "scraper" -> R.string.scraper_title
        "cover-style" -> R.string.cover_style_tile_title_283
        "panels" -> R.string.panels_title
        "retroachievements" -> R.string.ra_title
        "steam" -> R.string.steam_title
        else -> R.string.settings
    }
}

/** Which pane has the controller. */
internal enum class WorkspacePane { MANUAL, SETTINGS }

/**
 * The workspace's own state (IMP-13.02, IMP-13.03): each pane's history, the active pane, Follow settings and the origin
 * of the last Settings change, so Go to and Follow cannot echo each other into a loop (MANUAL.md: a manual-originated
 * Go to moves Settings; the reciprocal help event does not reload the page that sent it).
 */
internal class ManualWorkspaceState(follow: Boolean) {
    private val arrival = ManualFollowArrival()
    /** The Settings pane's route, newest last; empty is the Settings overview. Independent of the Manual's own history. */
    var settingsRoute by mutableStateOf(listOf<String>())
        private set
    var active by mutableStateOf(WorkspacePane.MANUAL)
    var follow by mutableStateOf(follow)
    /** The topic open in the Manual pane, as it reports it. */
    var openTopic by mutableStateOf<String?>(null)
    /** Whether the Settings pane was reached by Go to, so Return to instructions is offered. */
    var fromGoTo by mutableStateOf(false)
        private set
    /** A topic Follow settings asks the Manual to open, taken once. */
    var followRequest by mutableStateOf<ManualTopicRequest?>(null)

    val section: String get() = settingsRoute.lastOrNull().orEmpty()

    /** Go to setting from the Manual: Settings moves, the Manual does not reload (origin token: the manual). */
    fun goTo(section: String) {
        arrival.cancel()
        followRequest = null
        if (section == this.section) { active = WorkspacePane.SETTINGS; fromGoTo = true; return }
        settingsRoute = settingsRoute + section
        active = WorkspacePane.SETTINGS
        fromGoTo = true
    }

    /** The person opened [section] in the Settings pane: under Follow settings the Manual shows its topic once. */
    fun opened(section: String) {
        settingsRoute = settingsRoute + section
        fromGoTo = false
        val topic = ManualSettingLinks.topic(section)
        arrival.opened(section.takeIf { topic != null && topic != openTopic })
        followRequest = if (follow && !arrival.waiting) {
            topic?.takeIf { it != openTopic }?.let(::ManualTopicRequest)
        } else null
    }

    /** Back inside the Settings pane; false at its entry route, where Back closes the workspace. */
    fun back(): Boolean {
        arrival.cancel()
        followRequest = null
        if (settingsRoute.isEmpty()) return false
        settingsRoute = settingsRoute.dropLast(1)
        if (settingsRoute.isEmpty()) fromGoTo = false
        return true
    }

    fun returnToInstructions() { active = WorkspacePane.MANUAL }

    fun switchPane() { active = if (active == WorkspacePane.MANUAL) WorkspacePane.SETTINGS else WorkspacePane.MANUAL }

    /** Restores the Settings pane's history and pane after recreation or rotation. */
    private fun restore(route: List<String>, goTo: Boolean, pane: WorkspacePane) {
        settingsRoute = route; fromGoTo = goTo; active = pane
    }

    /** Turning Follow back On synchronizes once to the section shown (MANUAL.md). */
    fun followChanged(on: Boolean) {
        arrival.take()
        follow = on
        val topic = ManualSettingLinks.topic(section)
        followRequest = if (on && topic != null && topic != openTopic) ManualTopicRequest(topic) else null
    }

    /** Admission is initialized before the bar exposes Settings actions. No observable write or I/O here. */
    fun followLoading() { arrival.begin() }

    /** A stored flag authorizes only the latest explicit arrival, once; restoring a route is not an arrival. */
    fun followLoaded(on: Boolean) {
        val pending = arrival.take()
        follow = on
        if (!on) followRequest = null
        else if (pending == section && !fromGoTo) {
            val topic = ManualSettingLinks.topic(section)
            followRequest = if (topic != null && topic != openTopic) ManualTopicRequest(topic) else null
        }
    }

    /** Keeps legacy histories and, only when needed, a validated pending explicit arrival through recreation. */
    companion object {
        fun saver(follow: Boolean) = listSaver<ManualWorkspaceState, String>(
            save = { ManualWorkspaceSaved.write(it.active, it.fromGoTo, it.settingsRoute, it.arrival.section) },
            restore = { saved ->
                ManualWorkspaceSaved.read(saved)?.let { snapshot ->
                    ManualWorkspaceState(follow).apply {
                        restore(snapshot.route, snapshot.fromGoTo, snapshot.pane)
                        snapshot.arrival?.let(arrival::restore)
                    }
                }
            },
        )
    }
}

/**
 * The workspace's controls, always reachable (MANUAL.md): Switch pane, Go to the open topic's setting, Return to
 * instructions after a Go to, Follow settings On or Off, and Close.
 */
@Composable
internal fun ManualWorkspaceBar(theme: Theme, state: ManualWorkspaceState, followSaved: (Boolean) -> Boolean,
    onClose: () -> Unit) = ManualWorkspaceBar(theme, state, followSaved, true, onClose = onClose)

@Composable
internal fun ManualWorkspaceBar(theme: Theme, state: ManualWorkspaceState, followSaved: (Boolean) -> Boolean,
    showTopicActions: Boolean, bookActions: @Composable () -> Unit = {}, onClose: () -> Unit,
    dualScreen: Boolean = false, glassStrip: Boolean = false) {
    val context = LocalContext.current
    val selection = remember(context.applicationContext) { ManualFollowSelection.open(context) }
    val view by selection.state.collectAsState()
    SideEffect { if (!view.loaded) state.followLoading() }
    LaunchedEffect(selection) { selection.load() }
    LaunchedEffect(state, view.effective, view.loaded) {
        if (view.loaded) state.followLoaded(view.effective)
    }
    if (dualScreen) {
        val showStatus = view.failed || view.unreadable || view.clearFailed || view.recovered ||
            view.unretainedFailure || view.pending
        if (showStatus) {
            ManualGlassStrip(theme) {
                Column(Modifier.fillMaxWidth()) {
                    ManualFollowStatus(theme, view, selection, followSaved, state::followChanged)
                }
            }
        }
        return
    }
    val inner: @Composable () -> Unit = {
        Column {
            ManualToolbar871(theme, state, view, showTopicActions = showTopicActions,
                toggle = { id -> selection.toggle(id, followSaved)?.let(state::followChanged) }, onClose = onClose,
                compactExtras = bookActions) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    Action(stringResource(R.string.workspace_switch_pane), theme, compact = true) { state.switchPane() }
                    ManualSettingLinks.section(state.openTopic)?.takeIf { showTopicActions }?.let { section ->
                        Action(stringResource(R.string.workspace_go_to,
                            stringResource(ManualSettingLinks.label(section))), theme,
                            compact = true, primary = true) { state.goTo(section) }
                    }
                    if (showTopicActions && state.fromGoTo && state.active == WorkspacePane.SETTINGS) {
                        Action(stringResource(R.string.workspace_return), theme, compact = true) {
                            state.returnToInstructions()
                        }
                    }
                    ManualFollowToggle(theme, view, selection, followSaved, state::followChanged)
                    bookActions()
                    Action(stringResource(R.string.workspace_close), theme, compact = true, action = onClose)
                }
            }
            ManualFollowStatus(theme, view, selection, followSaved, state::followChanged)
        }
    }
    if (glassStrip) {
        val style = theme.element(ThemeElement.PANEL)
        val baseFill = Color(style.fill ?: theme.color(ColorRole.SURFACE))
        val shape = RoundedCornerShape(14.dp)
        val rim = theme.ink(ColorRole.FOCUS).copy(alpha = 0.36f)
        Box(Modifier.fillMaxWidth()
            .background(baseFill.copy(alpha = (style.opacity ?: 0.78f).coerceAtMost(0.82f)), shape)
            .border(1.dp, rim, shape).padding(horizontal = 10.dp, vertical = 6.dp)) { inner() }
    } else inner()
}
