/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.goldenageretro.launcher.keys.RaGameLookup
import com.goldenageretro.launcher.keys.RaRecentGame
import com.goldenageretro.launcher.keys.raLine
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LibraryRecentGames
import com.goldenageretro.persistence.RecentLibraryGame
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** The launcher's own optional panels (IMP-26.07); each is off until the person turns it on. */

/** One game a panel offers: started through the normal Play path from its row. */
private data class PanelGame(val gameId: String, val platformId: String, val title: String)

/**
 * The panels at the top of the Library's platform list (IMP-26.07): Continue playing (the games played most recently),
 * Recently added (the newest games still visible) and the clock with the battery. Each row is an ordinary focusable row,
 * so a controller reaches it like the platforms. They read only while the Library is shown and stop when it is not
 * (lifecycle STARTED), so they are idle while hidden or while a game is in front.
 */
@Composable
internal fun LibraryPanels(theme: Theme, row: @Composable (label: String, onClick: () -> Unit) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val resources = LocalResources.current
    val choices = remember(app) { PanelChoice(app) }
    var on by remember { mutableStateOf<Set<LibraryPanel>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var recent by remember { mutableStateOf<List<PanelGame>>(emptyList()) }
    var added by remember { mutableStateOf<List<RecentLibraryGame>?>(emptyList()) }
    var clock by remember { mutableStateOf<String?>(null) }
    var achieved by remember { mutableStateOf<List<RaRecentGame>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(choices, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            choices.changes.map {
                withContext(Dispatchers.IO) {
                    try { choices.read() }
                    catch (_: IOException) { null }
                    catch (_: SecurityException) { null }
                }
            }.distinctUntilChanged().collectLatest { selected ->
                on = selected
                loaded = true
                recent = emptyList(); added = emptyList(); achieved = emptyList(); clock = null
                if (selected == null) return@collectLatest
                if (LibraryPanel.ContinuePlaying in selected) recent = withContext(Dispatchers.IO) {
                    try {
                        GameLaunches.open(app).history().recentlyPlayed(PANEL_SIZE).mapNotNull { game ->
                            val platform = game.platformId ?: return@mapNotNull null
                            PanelGame(game.gameId, platform, game.title ?: return@mapNotNull null)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
                }
                if (LibraryPanel.RecentlyAdded in selected) added = withContext(Dispatchers.IO) {
                    try { LibraryRecentGames.read(app, PANEL_SIZE) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
                // RetroAchievements' recently played games, once each time the Library is shown (IMP-26.06).
                if (LibraryPanel.Achievements in selected) achieved = try {
                    RaGameLookup.recent(app)
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
                while (LibraryPanel.ClockAndBattery in selected) {
                    val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        ?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) }
                    val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
                    clock = if (battery != null && battery >= 0) resources.getString(R.string.panels_clock_battery, time, battery)
                        else time
                    delay(CLOCK_TICK_MS)
                }
            }
        }
    }
    if (loaded && on == null) {
        Copy(stringResource(R.string.panels818_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
    if (!loaded || on?.isEmpty() != false) return
    val launcher = remember { GameLauncher.open(context) }
    DisposableEffect(launcher) { onDispose { launcher.close() } }
    fun play(game: PanelGame) {
        scope.launch {
            val outcome = launcher.launch(LaunchTarget(game.gameId, game.platformId), RETURN_LIBRARY, null)
            status = when (outcome) {
                is LaunchOutcome.NeedsChoice -> resources.getString(R.string.reel_needs_choice)
                is LaunchOutcome.Sent -> null
                else -> launchMessage(resources, outcome, game.platformId)
            }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        clock?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED) }
        if (recent.isNotEmpty()) {
            Copy(stringResource(R.string.panels_continue), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            recent.forEach { game -> row(game.title) { play(game) } }
        }
        RecentlyAddedPanel(theme, added, row, ::play)
        if (achieved.isNotEmpty()) {
            Copy(stringResource(R.string.panels_achievements), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            achieved.forEach { game -> Copy(raLine(game), theme, MetricRole.CAPTION, maxLines = 2) }
        }
        status?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
    }
}

/** Recent rows share the ordinary themed actions, with explicit legacy/failed-read captions. */
@Composable
private fun RecentlyAddedPanel(theme: Theme, additions: List<RecentLibraryGame>?,
    row: @Composable (String, () -> Unit) -> Unit, play: (PanelGame) -> Unit) {
    if (additions == null) {
        Copy(stringResource(R.string.panels821_unavailable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    } else if (additions.isNotEmpty()) {
        Copy(stringResource(R.string.panels_added), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        if (additions.any { !it.orderKnown }) Copy(stringResource(R.string.panels821_older), theme,
            MetricRole.CAPTION, ColorRole.MUTED)
        additions.forEach { game ->
            val title = game.title ?: stringResource(R.string.history497_untitled)
            row(title) { play(PanelGame(game.gameId.toString(), game.platformId, title)) }
        }
    }
}

/** Settings, Panels: one switch per panel, kept as soon as it is pressed. */
@Composable
internal fun PanelsPage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val editor = remember(context) { PanelChoiceEditor.open(context) }
    val view by editor.state.collectAsState()
    val labels = listOf(stringResource(R.string.panels_continue), stringResource(R.string.panels_added),
        stringResource(R.string.panels_clock), stringResource(R.string.panels_achievements))
    var confirm by remember(view.id) { mutableStateOf(false) }
    PanelsLayout870(theme, view.loaded && view.reviewDesired,
        choices = { twoColumns -> PanelChoices870(theme, view, labels, twoColumns, editor::toggle) },
        information = {
            if (!view.loaded) Copy(stringResource(R.string.panels818_reading), theme)
            else PanelChoiceStatus(theme, view, labels)
        },
        actions = {
            if (view.loaded) {
                PanelChoiceActions(theme, view, editor)
                PanelChoiceRecoveryAction(theme, view, editor, confirm) { confirm = it }
            }
            // What the second screen shows while nothing else is open there (IMP-32.06, baseline 1088).
            val wall = CompanionWall.rememberOn()
            Action(stringResource(if (wall) R.string.wall1088_on else R.string.wall1088_off), theme, compact = true) {
                CompanionWall.set(context, !wall)
            }
        })
}

@Composable
private fun PanelChoiceStatus(theme: Theme, view: PanelChoiceView, labels: List<String>) {
    PanelRecoveryStatus(theme, view)
    if (view.pending) Copy(stringResource(R.string.manual798_pending), theme, MetricRole.CAPTION, ColorRole.MUTED)
    val message = when {
        view.unreadable -> R.string.panels818_unreadable
        view.conflict -> R.string.panels818_conflict
        view.clearFailed -> R.string.manual798_clear_failed
        view.failed -> R.string.panels_not_saved
        else -> null
    }
    message?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
    if (view.recovered) Copy(stringResource(R.string.manual798_recovered), theme,
        MetricRole.CAPTION, ColorRole.ACCENT)
    val unretained = view.failed && !view.retained && !view.clearFailed
    if (unretained && !view.unreadable && !view.conflict) {
        Copy(stringResource(R.string.manual798_unretained), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
    PanelChoiceSavedStatus(theme, view, labels)
}

@Composable
private fun PanelRecoveryStatus(theme: Theme, view: PanelChoiceView) {
    if (view.recoveryDone) Copy(stringResource(R.string.panels819_ready), theme,
        MetricRole.CAPTION, ColorRole.MUTED)
    if (view.recoveryFailed) Copy(stringResource(R.string.panels819_failed), theme,
        MetricRole.CAPTION, ColorRole.ACCENT)
}

@Composable
private fun PanelChoiceRecoveryAction(theme: Theme, view: PanelChoiceView, editor: PanelChoiceEditor,
    confirm: Boolean, changeConfirm: (Boolean) -> Unit) {
    if (!view.recoverable || view.pending) return
    if (confirm) {
        Copy(stringResource(R.string.panels819_confirm), theme)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Action(stringResource(R.string.panels819_start), theme, compact = true) { editor.reset(view.id) }
            Action(stringResource(R.string.panels819_keep), theme, compact = true) { changeConfirm(false) }
        }
    } else Action(stringResource(R.string.panels819_reset), theme) { changeConfirm(true) }
}

@Composable
private fun PanelChoiceSavedStatus(theme: Theme, view: PanelChoiceView, labels: List<String>) {
    if (view.failed || view.pending || view.recovered) view.saved?.let { saved ->
        val names = saved.sortedBy { it.ordinal }.joinToString(", ") { labels[it.ordinal] }
        val label = if (names.isEmpty()) stringResource(R.string.panels818_none) else names
        Copy(stringResource(R.string.panels818_saved, label), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}

@Composable
private fun PanelChoiceActions(theme: Theme, view: PanelChoiceView, editor: PanelChoiceEditor) {
    if ((view.failed || view.recovered) && !view.pending) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            if (!view.conflict) Action(stringResource(R.string.manual798_retry), theme, compact = true) {
                editor.retry(view.id)
            }
            if (view.saved != null) Action(stringResource(R.string.manual798_use_saved), theme, compact = true) {
                editor.useSaved(view.id)
            }
        }
    }
}

private const val PANEL_SIZE = 5
private const val CLOCK_TICK_MS = 30_000L
