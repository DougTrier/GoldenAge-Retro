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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.MostPlayed
import com.goldenageretro.persistence.PlayHistory
import com.goldenageretro.persistence.PlayPeriod
import com.goldenageretro.persistence.PlayPeriods
import com.goldenageretro.persistence.PlayRecording
import com.goldenageretro.persistence.PlayRecordingWrite
import com.goldenageretro.persistence.PlayWindow
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What happened to the last clear. */
internal enum class PlayHistoryNotice { Cleared, ClearFailed }

/**
 * What the play history page shows (baseline 497). [recording] is the last durable choice read or acknowledged, and
 * [saving] the choice being written; [notSaved] and [changed] say a write failed or met a newer choice, so a pending or
 * failed choice is never shown as kept (INV-90). [played] is My most played for [window]: measured time only, with
 * incomplete sessions counted separately (INV-34). Every change is a new instance, so a press rendered for an older
 * one does nothing.
 */
internal data class PlayHistoryView(
    val period: PlayPeriod = PlayPeriod.Week,
    val recording: PlayRecording? = null,
    val saving: Boolean? = null,
    val notSaved: Boolean = false,
    val changed: Boolean = false,
    val window: PlayWindow? = null,
    val played: MostPlayed? = null,
    val unavailable: Boolean = false,
    val selected: String? = null,
    val confirmAll: Boolean = false,
    val notice: PlayHistoryNotice? = null,
)

/** The page's actions; each is taken only from the view instance it was rendered for. */
internal class PlayHistoryActions(val record: (Boolean) -> Unit, val period: (PlayPeriod) -> Unit,
    val select: (String?) -> Unit, val clearGame: (String) -> Unit, val askClearAll: (Boolean) -> Unit,
    val clearAll: () -> Unit, val retry: () -> Unit)

/**
 * Settings › Play history (IMP-10.03, D42): the recording choice, My most played by period with its quality, and
 * scoped clearing. Reads and writes go to the launcher's shared store; nothing here is needed for a game to launch,
 * and clearing removes history only (INV-35).
 */
@Composable
internal fun PlayHistoryPage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val locale = LocalConfiguration.current.locales[0]
    val history = remember(context) { GameLaunches.open(context).history() }
    val scope = rememberCoroutineScope()
    var periodName by rememberSaveable { mutableStateOf(PlayPeriod.Week.name) }
    val period = PlayPeriod.entries.firstOrNull { it.name == periodName } ?: PlayPeriod.Week
    var reads by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf(PlayHistoryView(period)) }
    LaunchedEffect(history, period, reads, locale) {
        view = view.copy(period = period, window = null, played = null, unavailable = false)
        val window = PlayPeriods.window(period, System.currentTimeMillis(), ZoneId.systemDefault(), locale)
        try {
            val recording = history.recording()
            val played = history.mostPlayed(window, RANKED)
            // A read never replaces a newer acknowledged choice; revisions only move forward.
            val newest = view.recording?.takeIf { it.revision > recording.revision } ?: recording
            view = view.copy(recording = newest, window = window, played = played)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            view = view.copy(unavailable = true)
        }
    }
    val actions = PlayHistoryActions(
        record = { on -> view.recording?.let { current -> record(history, current, on, view, scope) { view = it(view) } } },
        period = { chosen -> view = view.copy(selected = null, confirmAll = false, notice = null); periodName = chosen.name },
        select = { game -> view = view.copy(selected = game, confirmAll = false, notice = null) },
        clearGame = { game -> clear(history, game, scope, { view = it(view) }) { reads++ } },
        askClearAll = { ask -> view = view.copy(confirmAll = ask, selected = null, notice = null) },
        clearAll = { clear(history, null, scope, { view = it(view) }) { reads++ } },
        retry = { reads++ },
    )
    PlayHistoryViewport(theme, view, locale, actions)
}

/** Writes the recording choice [on] at [current]'s revision; the store's answer alone makes it kept. */
private fun record(history: PlayHistory, current: PlayRecording, on: Boolean, shown: PlayHistoryView,
    scope: kotlinx.coroutines.CoroutineScope, update: ((PlayHistoryView) -> PlayHistoryView) -> Unit) {
    if (shown.saving != null || (current.chosen && current.on == on && !shown.notSaved)) return
    update { it.copy(saving = on, notSaved = false, changed = false, notice = null) }
    scope.launch {
        val result = try { history.record(on, current.revision) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        update {
            when (result) {
                is PlayRecordingWrite.Durable -> it.copy(recording = result.recording, saving = null)
                is PlayRecordingWrite.Conflict -> it.copy(recording = result.current, saving = null, changed = true)
                null -> it.copy(saving = null, notSaved = true)
            }
        }
    }
}

/** Clears [game]'s history, or all of it when null, then reads again; a failed clear removed nothing. */
private fun clear(history: PlayHistory, game: String?, scope: kotlinx.coroutines.CoroutineScope,
    update: ((PlayHistoryView) -> PlayHistoryView) -> Unit, reread: () -> Unit) {
    update { it.copy(selected = null, confirmAll = false, notice = null) }
    scope.launch {
        val cleared = try {
            if (game == null) history.clearAll() else history.clear(game)
            true
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
        update { it.copy(notice = if (cleared) PlayHistoryNotice.Cleared else PlayHistoryNotice.ClearFailed) }
        reread()
    }
}

/** The page itself, drawn from [view] only; presses act only while [view] is the one shown. */
@Composable
internal fun PlayHistoryPanel(theme: Theme, view: PlayHistoryView, locale: Locale, actions: PlayHistoryActions) =
    Panel(theme) {
        fun owned(token: Any, act: () -> Unit) { if (token === view) act() }
        Copy(stringResource(R.string.history497_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
        ManualContextHelpSlot()
        Copy(stringResource(R.string.history497_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (view.unavailable) {
            Copy(stringResource(R.string.history497_unavailable), theme, color = ColorRole.ACCENT)
            OwnedAction(stringResource(R.string.history497_retry), theme, view, primary = true) { owned(it) { actions.retry() } }
            return@Panel
        }
        val recording = view.recording
        if (recording == null) {
            Copy(stringResource(R.string.history497_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
            return@Panel
        }
        HistoryRecordingControls(theme, view, actions)
        HistoryPeriodControls(theme, view, locale, actions)
        HistoryRankedGames(theme, view, actions)
        HistoryAllClear(theme, view, actions)
        HistoryClearNotice(theme, view)
    }

/** Recording status and controls shared by the wide and linear layouts. */
@Composable
internal fun HistoryRecordingControls(theme: Theme, view: PlayHistoryView, actions: PlayHistoryActions) {
    fun owned(token: Any, act: () -> Unit) { if (token === view) act() }
    val recording = view.recording ?: return
    val state = stringResource(if (recording.on) R.string.history497_state_on else R.string.history497_state_off)
    Copy(when {
        view.saving != null -> stringResource(R.string.history497_saving)
        view.notSaved -> stringResource(R.string.history497_not_saved, state)
        else -> state
    }, theme, color = if (view.notSaved || view.saving != null) ColorRole.ACCENT else ColorRole.TEXT)
    if (view.changed) Copy(stringResource(R.string.history497_changed), theme, MetricRole.CAPTION, ColorRole.MUTED)
    val desired = view.saving ?: recording.on
    Choices(theme) {
        OwnedAction(stringResource(R.string.history497_record_on), theme, view, primary = desired) {
            owned(it) { actions.record(true) }
        }
        OwnedAction(stringResource(R.string.history497_record_off), theme, view, primary = !desired) {
            owned(it) { actions.record(false) }
        }
    }
}

/** The selected period and its exact recorded-session window. */
@Composable
internal fun HistoryPeriodControls(theme: Theme, view: PlayHistoryView, locale: Locale, actions: PlayHistoryActions) {
    fun owned(token: Any, act: () -> Unit) { if (token === view) act() }
    Copy(stringResource(R.string.history497_most_played), theme, color = ColorRole.ACCENT, weight = 600)
    Choices(theme) {
        PERIODS.forEach { (period, name) ->
            OwnedAction(stringResource(name), theme, view, compact = true, primary = period == view.period) {
                owned(it) { actions.period(period) }
            }
        }
    }
    val first = view.window?.first
    Copy(if (first == null) stringResource(R.string.history497_period_everything)
        else stringResource(R.string.history497_period_since,
            DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(first)),
        theme, MetricRole.CAPTION, ColorRole.MUTED)
}

/** Ranked data retains its complete measured-time and quality labels in its own bounded viewport. */
@Composable
internal fun HistoryRankedGames(theme: Theme, view: PlayHistoryView, actions: PlayHistoryActions) {
    fun owned(token: Any, act: () -> Unit) { if (token === view) act() }
    val played = view.played
    if (played == null) {
        Copy(stringResource(R.string.history497_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
    } else {
        if (played.games.isEmpty()) Copy(stringResource(R.string.history497_empty), theme, MetricRole.CAPTION, ColorRole.MUTED)
        played.games.forEachIndexed { index, game ->
            val title = game.title ?: stringResource(R.string.history497_untitled)
            val chosen = view.selected == game.gameId
            OwnedRow(theme, view, onPress = { owned(it) { actions.select(if (chosen) null else game.gameId) } },
                primary = chosen) {
                Column {
                    Copy(stringResource(R.string.history497_rank, index + 1, title), theme, weight = 600)
                    Copy(pluralStringResource(R.plurals.history497_sessions, game.sessions, duration(game.activeMillis),
                        game.sessions), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    Copy(if (game.incompleteSessions == 0) stringResource(R.string.history497_quality_measured)
                        else pluralStringResource(R.plurals.history497_quality_incomplete, game.incompleteSessions,
                            game.incompleteSessions), theme, MetricRole.CAPTION,
                        if (game.incompleteSessions == 0) ColorRole.MUTED else ColorRole.ACCENT)
                }
            }
            if (chosen) {
                Copy(stringResource(R.string.history497_clear_game_prompt, title), theme, MetricRole.CAPTION)
                HistoryConfirmationActions(theme, view, stringResource(R.string.history497_clear_game),
                    onConfirm = { token -> owned(token) { actions.clearGame(game.gameId) } },
                    onKeep = { token -> owned(token) { actions.select(null) } })
            }
        }
        if (played.incompleteSessions > 0) {
            Copy(pluralStringResource(R.plurals.history497_period_incomplete, played.incompleteSessions,
                played.incompleteSessions), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}

/** Global clear remains explicit and separate from each game's confirmation. */
@Composable
internal fun HistoryAllClear(theme: Theme, view: PlayHistoryView, actions: PlayHistoryActions, beside: Boolean = false) {
    fun owned(token: Any, act: () -> Unit) { if (token === view) act() }
    if (view.confirmAll) {
        val question: @Composable () -> Unit = {
            Copy(stringResource(R.string.history497_clear_all_prompt), theme, MetricRole.CAPTION)
        }
        val buttons: @Composable () -> Unit = {
            HistoryConfirmationActions(theme, view, stringResource(R.string.history497_clear_all_confirm),
                onConfirm = { token -> owned(token) { actions.clearAll() } },
                onKeep = { token -> owned(token) { actions.askClearAll(false) } })
        }
        if (beside) Row(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
                question()
                HistoryClearNotice(theme, view)
            }
            buttons()
        } else {
            question()
            buttons()
        }
    } else {
        OwnedAction(stringResource(R.string.history497_clear_all), theme, view) { owned(it) { actions.askClearAll(true) } }
    }
}

/** Reveal only a newly opened confirmation; unrelated status publications never take the user's scroll position. */
@Composable
private fun HistoryConfirmationActions(theme: Theme, view: PlayHistoryView, label: String,
    onConfirm: (Any) -> Unit, onKeep: (Any) -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(view.selected, view.confirmAll) { requester.bringIntoView() }
    Box(Modifier.bringIntoViewRequester(requester)) {
        Choices(theme) {
            OwnedAction(label, theme, view, primary = true, onPress = onConfirm)
            OwnedAction(stringResource(R.string.history497_keep), theme, view, onPress = onKeep)
        }
    }
}

/** A wrapping row of actions, so enlarged text moves a button to the next line instead of clipping it (INV-44). */
@Composable
private fun Choices(theme: Theme, content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        content()
    }

/** Measured time as hours and minutes; under a minute is said as such, never rounded up to one. */
@Composable
private fun duration(millis: Long): String {
    val minutes = millis / 60_000
    return when {
        minutes < 1 -> stringResource(R.string.history497_under_minute)
        minutes < 60 -> stringResource(R.string.history497_minutes, minutes.toInt())
        else -> stringResource(R.string.history497_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
    }
}

/** Most games My most played lists at once. */
private const val RANKED = 20

private val PERIODS = listOf(PlayPeriod.Week to R.string.history497_period_week,
    PlayPeriod.Month to R.string.history497_period_month, PlayPeriod.All to R.string.history497_period_all)
