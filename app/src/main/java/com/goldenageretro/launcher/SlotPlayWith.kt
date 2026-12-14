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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Job

/**
 * The slot machine's Play with (INV-841; Doug, 2026-11-05: "The Slot machine should use the emulator the user has set
 * up but for one that are not se we can have a choose emulator option"). A landed game whose emulator is not chosen
 * opens the Library's own chooser body over the cabinet: the same rows, notes (missing or unverified RetroArch cores),
 * this-game or whole-system scope and Ask every time, and the same order: the choice is saved durably first, then the
 * game is sent with that confirmation. Every state gets a fresh [token]; a press rendered under an older state is
 * ignored, so nothing is chosen or sent by a stale press (as the Library's sheet, 260 C4).
 */
internal class SlotPlayWith(val game: ReelGame, choices: RouteChoices, val originSpins: Int = 0) {
    var state by mutableStateOf<LibraryPlayWithState>(LibraryPlayWithState.Ready(choices))
        private set
    var token by mutableStateOf(Any())
        private set
    var job: Job? = null

    fun show(next: LibraryPlayWithState) {
        state = next
        token = Any()
    }

    /** The choice a press made under [rendered] reviews, or null when the press is stale or nothing is offered. */
    fun pick(rendered: Any, option: RouteOption): LibraryPlayWithState.Review? {
        if (rendered !== token) return null
        val choices = when (val now = state) {
            is LibraryPlayWithState.Ready -> now.choices
            is LibraryPlayWithState.Review -> now.choices
            else -> return null
        }
        if (choices.options.none { it === option } || option.fingerprint == null) return null
        return LibraryPlayWithState.Review(choices, option, choices.initialScope, choices.preferences.askEveryTime)
    }
}

/** Saves [sheet]'s reviewed (or retried) choice, then sends its game; what to show next comes back through [done]. */
internal suspend fun confirmSlotChoice(sheet: SlotPlayWith, rendered: Any,
    choose: suspend (LaunchChoiceCommand) -> LaunchChoiceResult,
    send: suspend (RouteOption, RouteConfirmation) -> LaunchOutcome, done: (LaunchOutcome?) -> Unit) {
    if (rendered !== sheet.token) return
    val (option, choices, command) = when (val now = sheet.state) {
        is LibraryPlayWithState.Review -> Triple(now.option, now.choices,
            now.choices.command(now.option, now.scope, now.askEveryTime) ?: return)
        is LibraryPlayWithState.ChoiceFailed -> Triple(now.option, now.choices, now.command)
        else -> return
    }
    sheet.show(LibraryPlayWithState.PendingChoice(option, choices, command))
    val result = choose(command)
    if (result !is LaunchChoiceResult.Durable) {
        sheet.show(if (result is LaunchChoiceResult.Unknown) LibraryPlayWithState.ChoiceFailed(option, choices, command)
            else LibraryPlayWithState.ChoiceChanged)
        return
    }
    val confirmation = RouteConfirmation(command, result)
    sheet.show(LibraryPlayWithState.Dispatching(option, choices, confirmation))
    val sent = send(option, confirmation)
    if (sent is LaunchOutcome.NeedsChoice && sent.choices.options.isNotEmpty()) {
        // The chosen emulator changed meanwhile: offered again from a fresh read, never substituted (INV-148).
        sheet.show(LibraryPlayWithState.Ready(sent.choices))
        return
    }
    done(sent)
}

/** The chooser over the cabinet; Close takes focus first, so the press that opened it chooses nothing. */
@Composable
internal fun SlotPlayWithDialog(theme: Theme, title: String, sheet: SlotPlayWith, onPick: (Any, RouteOption) -> Unit,
    onConfirm: (Any) -> Unit, onScope: (Any, LaunchChoiceScope) -> Unit, onAsk: (Any) -> Unit,
    onRetryRead: (Any) -> Unit, onCoreAccess: (Any) -> Unit, onClose: () -> Unit) {
    val close = remember { FocusRequester() }
    CompanionDialog(onDismissRequest = onClose, dismissOnClickOutside = false) {
        LibraryDialogInput()
        val host = LocalView.current
        val scope = rememberCoroutineScope()
        fun inFront(token: Any, act: (Any) -> Unit) = scope.whenInFront(host, { sheet.token === token }) { act(token) }
        Column(Modifier.fillMaxWidth().padding(horizontal = theme.metric(MetricRole.PADDING).dp).themedSurface(theme)
            .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Copy(stringResource(R.string.play_with_title, title), theme, color = ColorRole.ACCENT, weight = 600, maxLines = 2)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                PlayWithBody(theme, sheet.state, sheet.token,
                    onPick = { token, option -> inFront(token) { onPick(it, option) } },
                    onConfirm = { token -> inFront(token, onConfirm) },
                    onScope = { token, scope -> inFront(token) { onScope(it, scope) } },
                    onAsk = { token -> inFront(token, onAsk) },
                    onRetryRead = { token -> inFront(token, onRetryRead) },
                    showSetup = false,
                    // The note offers Verify cores, so its row is drawn here too (seen on the Thor, 2026-11-05: the note
                    // named a row that was not there); it hands over to the Library, where Android's picker is asked.
                    onCoreAccess = { token, _ -> inFront(token, onCoreAccess) })
            }
            OwnedAction(stringResource(R.string.view_close), theme, sheet.token, modifier = Modifier.focusRequester(close)) {
                token -> inFront(token) { onClose() }
            }
        }
        LaunchedEffect(close) { focusIfPossible(close) }
    }
}
