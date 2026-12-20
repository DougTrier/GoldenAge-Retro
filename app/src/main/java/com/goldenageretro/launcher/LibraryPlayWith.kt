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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launch.StandaloneRecovery
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Job

/** Where a Library Play with sheet was opened from, so focus returns there exactly (baseline 260). */
internal enum class PlayWithOrigin { DETAILS, OPTIONS }

/**
 * The exact Library authority a Play with entry was rendered under (baseline 260 C2): the view occurrence, the words and
 * whether they were heard, the search scope, the chosen platform view, the reload and exclusions read, and the
 * microphone's capture revision. Captured in composition when the entry's callbacks are built and compared with the
 * live state at admission and after every suspension; any difference, also A, B, then A again (a fresh view occurrence),
 * makes it stale. Never re-stamped from a later state.
 */
internal class PlayWithAuthority(val view: Any, val words: String, val heard: Boolean, val scope: LocalSearchScope,
    val choice: PlatformLibraryView?, val reload: Int, val exclusions: Set<String>?, val capture: Long) {
    /** True when [live] is exactly this authority: identities for the view and exclusions read, values for the rest. */
    fun matches(live: PlayWithAuthority): Boolean = view === live.view && exclusions === live.exclusions &&
        words == live.words && heard == live.heard && scope == live.scope && choice == live.choice &&
        reload == live.reload && capture == live.capture
}

/** One read, save or send of a sheet (baseline 260 C2); compared by identity, so a late completion never publishes. */
internal class PlayWithOperation

/** What the Library's Play with sheet shows now (baseline 260); typed, so an unreadable list is never an empty one. */
internal sealed interface LibraryPlayWithState {
    data class Provider(val value: ProviderPlayWithState) : LibraryPlayWithState
    /** The installed emulators are being read. */
    data object Loading : LibraryPlayWithState
    /** They could not be read; nothing was changed. Retry reads them again. */
    data object Unavailable : LibraryPlayWithState
    /** A complete read: [options] may truly be empty (no emulator installed for this system). */
    data class Ready(val choices: RouteChoices) : LibraryPlayWithState
    /** Settings are a confirmation of one rendered route, not a silently persisted draft. */
    data class Review(val choices: RouteChoices, val option: RouteOption, val scope: LaunchChoiceScope,
        val askEveryTime: Boolean) : LibraryPlayWithState
    /** [option] is being saved as this game's route; nothing is sent until it is saved. */
    data class PendingChoice(val option: RouteOption, val choices: RouteChoices,
        val command: LaunchChoiceCommand) : LibraryPlayWithState
    /** Saving [option] could not be confirmed: nothing was sent; Retry resolves the exact original command. */
    data class ChoiceFailed(val option: RouteOption, val choices: RouteChoices,
        val command: LaunchChoiceCommand) : LibraryPlayWithState
    /** The old command cannot be accepted; refresh and obtain a new explicit choice. Nothing was sent. */
    data object ChoiceChanged : LibraryPlayWithState
    /**
     * [option] was saved durably (it stays saved, never rolled back), but the game was not sent because the page was no
     * longer in front when the save finished (260 C3). A new Play revalidates its stored receipt before sending.
     */
    data class SavedNotSent(val option: RouteOption, val choices: RouteChoices,
        val confirmation: RouteConfirmation) : LibraryPlayWithState
    /** [option] was saved and the game is being handed to it. */
    data class Dispatching(val option: RouteOption, val choices: RouteChoices,
        val confirmation: RouteConfirmation) : LibraryPlayWithState
}

/**
 * One opening of the Library's Play with sheet (baseline 260) for exactly the rendered [game] on [platformId], under the
 * exact [authority] its entry was rendered with. Compared by identity; memory only, never saved. Main thread only.
 * Every rendered action, Close included, carries [token]; any state change or admitted press replaces it, so a duplicate,
 * repeated, queued or older press never acts again. [operation] names the one current read, save or send, and [job] is
 * its coroutine. Once [retired], nothing it began may change the sheet.
 */
internal class LibraryPlayWithSheet(val game: LibraryGamePreview, val platformId: String, val authority: PlayWithAuthority,
    val origin: PlayWithOrigin) {
    /** Exact provider half of a mixed chooser; retained while reviewing its local half. */
    var mixedProviders: ProviderPlayOptions? = null
    var mixedCommand: com.goldenageretro.persistence.MixedLaunchChoiceCommand? = null
    var state by mutableStateOf<LibraryPlayWithState>(LibraryPlayWithState.Loading)
        private set
    /** After a game came straight back last time, the sheet says so (the launcher's quick-return note). */
    var quick by mutableStateOf(false)
        private set
    var token by mutableStateOf(Any())
        private set
    var operation: PlayWithOperation? = null
        private set
    var job: Job? = null
    var retired = false
        private set
    /** The Back press dismissing this sheet's window, and that window itself (260 C4). */
    val press = DialogPress { token }

    /** True while this sheet's own window is actually in front (it owns input now). */
    fun inFront(): Boolean = press.host?.hasWindowFocus() == true

    /** Starts a new operation shown as [next]; any older operation can no longer publish. */
    fun begin(next: LibraryPlayWithState): PlayWithOperation {
        val op = PlayWithOperation()
        operation = op
        state = next
        token = Any()
        return op
    }

    /** True while [op] is still this live sheet's current operation and the sheet still shows what [op] began. */
    fun owns(op: PlayWithOperation, showing: (LibraryPlayWithState) -> Boolean): Boolean =
        !retired && operation === op && showing(state)

    /** Publishes [next] for [op] only while [op] is current; the operation stays current (a send may follow a save). */
    fun publish(op: PlayWithOperation, next: LibraryPlayWithState) {
        if (retired || operation !== op) return
        state = next
        token = Any()
    }

    /** Ends [op] with [next] shown; nothing of it can publish again. */
    fun finish(op: PlayWithOperation, next: LibraryPlayWithState) {
        if (retired || operation !== op) return
        operation = null
        state = next
        token = Any()
    }

    fun quickReturn(op: PlayWithOperation, value: Boolean) { if (!retired && operation === op) quick = value }

    /** Admits a press carrying [rendered], retiring that rendering at once; false for an old or repeated press. */
    fun admit(rendered: Any): Boolean {
        if (retired || rendered !== token) return false
        token = Any()
        return true
    }

    /** The emulator options the sheet currently offers for a choice: a ready list, or the list kept after a save. */
    fun choosable(): List<RouteOption>? = when (val now = state) {
        is LibraryPlayWithState.Ready -> now.choices.options
        is LibraryPlayWithState.Review -> now.choices.options
        else -> null
    }

    fun retire() { retired = true; operation = null; token = Any() }
}

/**
 * The Library's Play with sheet (baseline 260; the frozen Voice sheet is its working pattern): the installed emulators for
 * one game with the current one marked, and what is happening, said truthfully. Choosing one saves it as the game's
 * route first and hands the game over only once it is saved (INV-148, INV-13). Every row and button, Close included, is
 * an owned control on the rendered token (260 C4): its touch gesture, confirm key or accessibility click carries the
 * token of the rendering it belongs to, and acts only while this sheet's window is in front; the parent still admits
 * only the current token, operation and authority. Back dismisses with the token its key went down on ([DialogPress]);
 * a touch outside does not dismiss (Close is pinned). Close is always pinned below the scroller; the title is pinned
 * above it only when the measured viewport has room for it at the current text size, and otherwise scrolls with the
 * rest, so neither large text nor a short screen pushes Close away (260 C3). Its window routes controller presses
 * through MainActivity's shared press policy.
 */
@Composable
internal fun LibraryPlayWithDialog(theme: Theme, sheet: LibraryPlayWithSheet, title: String,
    onPick: (Any, RouteOption) -> Unit, onConfirm: (Any) -> Unit,
    onScope: (Any, LaunchChoiceScope) -> Unit, onAsk: (Any) -> Unit,
    onRetryRead: (Any) -> Unit, onInputLost: () -> Unit, onClose: (Any) -> Unit,
    onCoreAccess: ((Any, RetroArchCoreAccessRequest) -> Unit)? = null,
    providerContent: (@Composable (Any) -> Unit)? = null) {
    val rendered = sheet.token
    val primaryAction = remember { FocusRequester() }
    val close = remember { FocusRequester() }
    val press = sheet.press
    CompanionDialog(onDismissRequest = { press.token(rendered)?.let(onClose) },
        dismissOnClickOutside = false) {
        LibraryDialogInput(press, onInputLost)
        val host = LocalView.current
        val scope = rememberCoroutineScope()
        /** Passes a control's own token on only once this sheet's window is actually in front (INV-844). */
        fun inFront(token: Any, act: (Any) -> Unit) = scope.whenInFront(host, { sheet.token === token }) { act(token) }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = theme.metric(MetricRole.PADDING).dp)) {
            val pinTitle = maxHeight >= PINNED_TITLE_ROOM * LocalDensity.current.fontScale
            val cleanHeadingTitle = GameTitles.release(title, null).title.ifBlank { title }
            val heading: @Composable () -> Unit = {
                Copy(stringResource(R.string.play_with_title, cleanHeadingTitle), theme,
                    color = ColorRole.ACCENT, weight = 700, maxLines = 2)
            }
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                .themedSurface(theme)
                .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                if (pinTitle) heading()
                // A new confirmation starts at its first action. Scope/Ask edits within that review keep its position.
                val scroll = key((sheet.state as? LibraryPlayWithState.Review)?.option?.routeId) {
                    rememberScrollState()
                }
                Column(Modifier.weight(1f, fill = false).fadeWhenMoreBelow(scroll).verticalScroll(scroll)
                    .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    if (!pinTitle) heading()
                    if (sheet.quick) Copy(stringResource(R.string.play_with_quick), theme)
                    if (providerContent != null) providerContent(rendered)
                    else PlayWithBody(theme, sheet.state, rendered,
                        primaryFocus = primaryAction,
                        onPick = { token, option -> inFront(token) { onPick(it, option) } },
                        onConfirm = { token -> inFront(token, onConfirm) },
                        onScope = { token, scope -> inFront(token) { onScope(it, scope) } },
                        onAsk = { token -> inFront(token, onAsk) },
                        onRetryRead = { token -> inFront(token, onRetryRead) },
                        onCoreAccess = onCoreAccess?.let { cb -> { token, req -> inFront(token) { cb(it, req) } } })
                }
                OwnedAction(stringResource(R.string.view_close), theme, rendered, modifier = Modifier.focusRequester(close)) {
                    inFront(it, onClose)
                }
            }
        }
        // INV-ONB-02: DialogPress already guards against stale opening presses, so focus the primary CTA when ready.
        val focusTarget = playWithInitialFocusTarget(sheet.state, hasCoreAccess = onCoreAccess != null)
        LaunchedEffect(sheet.token, focusTarget) {
            val target = if (focusTarget == PlayWithFocusTarget.PrimaryAction) primaryAction else close
            focusIfPossible(target)
        }
    }
}

/** Deterministic initial focus target for [LibraryPlayWithDialog] (INV-ONB-02). */
internal enum class PlayWithFocusTarget { PrimaryAction, Close }

internal fun playWithInitialFocusTarget(
    state: LibraryPlayWithState,
    hasCoreAccess: Boolean = true,
): PlayWithFocusTarget = when (state) {
    is LibraryPlayWithState.Ready -> {
        val hasPickable = state.choices.options.any { it.fingerprint != null }
        val hasCoreVerify = hasCoreAccess && state.choices.coreAccessRequests.isNotEmpty()
        if (hasPickable || hasCoreVerify) PlayWithFocusTarget.PrimaryAction else PlayWithFocusTarget.Close
    }
    is LibraryPlayWithState.Review,
    is LibraryPlayWithState.SavedNotSent,
    is LibraryPlayWithState.ChoiceFailed,
    LibraryPlayWithState.ChoiceChanged,
    LibraryPlayWithState.Unavailable -> PlayWithFocusTarget.PrimaryAction
    is LibraryPlayWithState.Provider,
    LibraryPlayWithState.Loading,
    is LibraryPlayWithState.PendingChoice,
    is LibraryPlayWithState.Dispatching -> PlayWithFocusTarget.Close
}

/**
 * The sheet's scrolling content for [state]: explanations, rows and the state's own action. Every control is owned by
 * the [rendered] token (260 C4) and passes the token its press belongs to.
 */
@Composable
internal fun PlayWithBody(theme: Theme, state: LibraryPlayWithState, rendered: Any, onPick: (Any, RouteOption) -> Unit,
    onConfirm: (Any) -> Unit, onScope: (Any, LaunchChoiceScope) -> Unit, onAsk: (Any) -> Unit,
    onRetryRead: (Any) -> Unit,
    onCoreAccess: ((Any, RetroArchCoreAccessRequest) -> Unit)? = null,
    showSetup: Boolean = true,
    primaryFocus: FocusRequester? = null) {
    when (state) {
        is LibraryPlayWithState.Provider -> Copy(stringResource(R.string.provider847_unreadable), theme)
        LibraryPlayWithState.Loading -> Copy(stringResource(R.string.play_with_loading), theme, color = ColorRole.MUTED)
        LibraryPlayWithState.Unavailable -> {
            Copy(stringResource(R.string.play_with_unavailable), theme, color = ColorRole.ACCENT)
            Copy(stringResource(R.string.library260_play_with_unreadable), theme, MetricRole.CAPTION, ColorRole.MUTED)
            val retryMod = primaryFocus?.let { Modifier.focusRequester(it) } ?: Modifier
            OwnedAction(stringResource(R.string.play_with_retry), theme, rendered, modifier = retryMod) {
                onRetryRead(it)
            }
        }
        is LibraryPlayWithState.Ready -> {
            // Put playable emulators first so 5+ choices fit above the fold; show notes first only when empty.
            if (state.choices.options.isEmpty()) OptionNotes(theme, state.choices)
            val recommended = state.choices.options.filter { it.recommended }
            val alternatives = if (recommended.isNotEmpty()) {
                state.choices.options.filter { !it.recommended }
            } else state.choices.options
            var assignedPrimary = false
            fun nextPrimaryModifier(eligible: Boolean): Modifier {
                if (!eligible || assignedPrimary || primaryFocus == null) return Modifier
                assignedPrimary = true
                return Modifier.focusRequester(primaryFocus)
            }

            if (recommended.isNotEmpty()) {
                Copy(stringResource(R.string.emulator280_recommended), theme, MetricRole.CAPTION, ColorRole.FOCUS,
                    weight = 600)
                recommended.forEach { option ->
                    val onOption = if (option.fingerprint != null) ({ t: Any -> onPick(t, option) }) else null
                    OwnedRow(theme, rendered, onPress = onOption, primary = option.current,
                        modifier = nextPrimaryModifier(onOption != null)) {
                        OptionLine(theme, option, if (option.fingerprint != null) ColorRole.TEXT else ColorRole.MUTED)
                    }
                }
            }
            if (alternatives.isNotEmpty()) {
                Copy(stringResource(R.string.emulator280_installed_alternatives), theme, MetricRole.CAPTION,
                    ColorRole.FOCUS, weight = 600)
                alternatives.forEach { option ->
                    val onOption = if (option.fingerprint != null) ({ t: Any -> onPick(t, option) }) else null
                    OwnedRow(theme, rendered, onPress = onOption, primary = option.current,
                        modifier = nextPrimaryModifier(onOption != null)) {
                        OptionLine(theme, option, if (option.fingerprint != null) ColorRole.TEXT else ColorRole.MUTED)
                    }
                }
            }
            if (state.choices.options.isNotEmpty()) {
                Column(Modifier.fillMaxWidth()
                    .background(theme.ink(ColorRole.INSET).copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OptionNotes(theme, state.choices)
                }
            }
            if (onCoreAccess != null && state.choices.coreAccessRequests.isNotEmpty()) {
                state.choices.coreAccessRequests.forEach { request ->
                    OwnedRow(theme, rendered, onPress = { onCoreAccess(it, request) },
                        modifier = nextPrimaryModifier(true)) {
                        Box(Modifier.weight(1f)) {
                            Copy(request.label, theme, color = ColorRole.TEXT, maxLines = 3)
                        }
                        Copy(stringResource(R.string.emulator281_verify_cores), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                    }
                }
                // Android's picker cannot be opened at RetroArch's folder (its provider cannot report a path), so the
                // steps are said here (INV-621).
                val onlyEdition = state.choices.coreAccessRequests.singleOrNull()
                val steps = if (onlyEdition != null) {
                    stringResource(R.string.emulator1049_verify_steps, onlyEdition.label)
                } else {
                    stringResource(R.string.emulator1049_verify_multiple)
                }
                Copy(steps, theme, MetricRole.CAPTION, ColorRole.MUTED)
                Copy(stringResource(R.string.emulator1049_no_cores_folder), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            if (showSetup) StandaloneRecovery(theme, state.choices.preferences.platformId, rendered, onRetryRead)
        }
        is LibraryPlayWithState.Review -> {
            Copy(state.option.label, theme, color = ColorRole.ACCENT)
            com.goldenageretro.launcher.launch.EmulatorNotes.forRoute(state.option.routeId)?.let {
                Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            // Play first (INV-623): below the choices it was out of sight on the Thor's screen, and "Just this game"
            // seemed to do nothing (Oct 27 run). The choices below it apply to this Play.
            val confirmMod = primaryFocus?.let { Modifier.focusRequester(it) } ?: Modifier
            OwnedAction(stringResource(R.string.launch264_confirm, state.option.label), theme, rendered, primary = true,
                modifier = confirmMod) {
                onConfirm(it)
            }
            Copy(stringResource(R.string.emulator280_remember_choice), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
            Copy(stringResource(R.string.library260_play_with_change_note), theme, MetricRole.CAPTION, ColorRole.MUTED)
            OwnedAction(stringResource(R.string.launch264_game_scope), theme, rendered,
                primary = state.scope == LaunchChoiceScope.Game) { onScope(it, LaunchChoiceScope.Game) }
            OwnedAction(stringResource(R.string.launch264_system_scope,
                SearchLibrary.systemName(state.choices.preferences.platformId)), theme, rendered,
                primary = state.scope == LaunchChoiceScope.System) { onScope(it, LaunchChoiceScope.System) }
            OwnedAction(stringResource(if (state.askEveryTime) R.string.launch264_ask_on else R.string.launch264_ask_off),
                theme, rendered) { onAsk(it) }
        }
        is LibraryPlayWithState.PendingChoice -> {
            Copy(stringResource(R.string.play_with_saving, state.option.label), theme, color = ColorRole.MUTED)
            val recommended = state.choices.options.filter { it.recommended }
            val alternatives = if (recommended.isNotEmpty()) state.choices.options.filter { !it.recommended } else state.choices.options

            if (recommended.isNotEmpty()) {
                Copy(stringResource(R.string.emulator280_recommended), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
                recommended.forEach { option ->
                    OwnedRow(theme, rendered, onPress = null) {
                        OptionLine(theme, option, if (option.routeId == state.option.routeId) ColorRole.ACCENT else ColorRole.MUTED)
                    }
                }
            }
            if (alternatives.isNotEmpty()) {
                Copy(stringResource(R.string.emulator280_installed_alternatives), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
                alternatives.forEach { option ->
                    OwnedRow(theme, rendered, onPress = null) {
                        OptionLine(theme, option, if (option.routeId == state.option.routeId) ColorRole.ACCENT else ColorRole.MUTED)
                    }
                }
            }
        }
        is LibraryPlayWithState.ChoiceFailed -> {
            Copy(stringResource(R.string.launch264_uncertain), theme, color = ColorRole.ACCENT)
            val retryMod = primaryFocus?.let { Modifier.focusRequester(it) } ?: Modifier
            OwnedAction(stringResource(R.string.play_with_retry), theme, rendered, primary = true,
                modifier = retryMod) { onConfirm(it) }
            OwnedAction(stringResource(R.string.launch264_refresh), theme, rendered) { onRetryRead(it) }
        }
        LibraryPlayWithState.ChoiceChanged -> {
            Copy(stringResource(R.string.launch264_changed), theme, color = ColorRole.ACCENT)
            val refreshMod = primaryFocus?.let { Modifier.focusRequester(it) } ?: Modifier
            OwnedAction(stringResource(R.string.launch264_refresh), theme, rendered, modifier = refreshMod) {
                onRetryRead(it)
            }
        }
        is LibraryPlayWithState.SavedNotSent -> {
            Copy(stringResource(R.string.library260_play_with_saved_not_sent, state.option.label), theme, color = ColorRole.ACCENT)
            val confirmMod = primaryFocus?.let { Modifier.focusRequester(it) } ?: Modifier
            OwnedAction(stringResource(R.string.launch264_confirm, state.option.label), theme, rendered, primary = true,
                modifier = confirmMod) {
                onConfirm(it)
            }
        }
        is LibraryPlayWithState.Dispatching -> {
            Copy(stringResource(R.string.play_with_starting, state.option.label), theme, color = ColorRole.MUTED)
            Copy(stringResource(R.string.library260_play_with_sent_only), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}

/**
 * What a complete read says beyond its rows (INV-148): none installed (a ready empty list); or, when the typed read marks
 * an explicit unchosen, missing, changed or Ask reason. No current row alone does not prove an uninstalled emulator.
 * With options, changing the route may not carry over per-game saves and controls.
 */
@Composable
private fun OptionNotes(theme: Theme, choices: RouteChoices) {
    val options = choices.options
    val refusal = choices.formatRefusal
    if (options.isEmpty()) {
        // An emulator that cannot open this file type is named beside any RetroArch core note, never instead of it.
        refusal?.let {
            Copy(if (it.encrypted) stringResource(R.string.launch1103_encrypted, it.emulators.joinToString(", "))
                else formatMessage(LocalResources.current, it.emulators.joinToString(", "), it.extension), theme,
                color = ColorRole.ACCENT)
        }
        when {
            choices.coreInventoryUnknown -> {
                Copy(coreUnknownNote(choices), theme, color = ColorRole.ACCENT)
            }
            choices.missingCores -> {
                Copy(coresMissingNote(choices), theme, color = ColorRole.ACCENT)
            }
            refusal == null -> {
                Copy(stringResource(R.string.play_with_none), theme, color = ColorRole.MUTED)
            }
        }
        return
    }
    val reason = when (choices.reason) {
        RouteChoiceReason.ChosenMissing -> R.string.launch_chosen_missing
        RouteChoiceReason.InstallationChanged -> R.string.launch264_installation_changed
        RouteChoiceReason.AskEveryTime -> R.string.launch264_ask_note
        RouteChoiceReason.Unchosen -> R.string.launch264_first_choice
        else -> null
    }
    reason?.let { Copy(stringResource(it), theme, color = ColorRole.ACCENT) }
    choices.automaticDefault?.let { option ->
        Copy(stringResource(R.string.launch_automatic_default, option.label,
            SearchLibrary.systemName(choices.preferences.platformId)), theme, color = ColorRole.ACCENT)
    }
    if (choices.reason == RouteChoiceReason.ChosenCannotOpen && refusal != null) {
        Copy(if (refusal.encrypted) stringResource(R.string.launch1103_chosen_encrypted, refusal.emulators.joinToString(", "))
            else stringResource(R.string.launch498_chosen_cannot_open, refusal.extension), theme, color = ColorRole.ACCENT)
    }
    // The installed emulators left out for this file type are named, so a missing row is never a mystery (INV-13).
    refusal?.let {
        Copy(if (it.encrypted) stringResource(R.string.launch1103_not_offered_encrypted, it.emulators.joinToString(", "))
            else stringResource(R.string.launch498_not_offered, it.emulators.joinToString(", "), it.extension), theme,
            MetricRole.CAPTION, ColorRole.MUTED)
    }
    if (choices.coreInventoryUnknown) {
        Copy(coreUnknownNote(choices), theme, MetricRole.CAPTION, ColorRole.MUTED)
    } else if (choices.missingCores) {
        Copy(coresMissingNote(choices), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    if (options.any { it.fingerprint == null }) {
        Copy(stringResource(R.string.launch264_identity_unavailable), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    Copy(stringResource(R.string.library260_play_with_change_note), theme, MetricRole.CAPTION, ColorRole.MUTED)
}

/**
 * Which RetroArch build cannot be checked yet, by name (INV-622): beside a listed RetroArch core, an unnamed "cannot be
 * verified" read as all of RetroArch (Thor, Oct 27). The general words remain when no name is known.
 */
@Composable
private fun coreUnknownNote(choices: RouteChoices): String = if (choices.unknownCoresIn.isEmpty())
    stringResource(R.string.emulator280_core_inventory_unknown)
    // "Choose Verify cores" only when that row is there: the 32-bit RetroArch on the Thor offers none (Oct 27).
    else if (choices.coreAccessRequests.isEmpty())
        stringResource(R.string.emulator1049_cores_uncheckable, choices.unknownCoresIn.joinToString(", "))
    else stringResource(R.string.emulator1049_cores_unchecked, choices.unknownCoresIn.joinToString(", "))

/** Which RetroArch cores are not installed, each as "build · core" (INV-622). */
@Composable
private fun coresMissingNote(choices: RouteChoices): String = if (choices.missingCoresIn.isEmpty())
    stringResource(R.string.emulator280_missing_cores)
    else stringResource(R.string.emulator1049_cores_missing, choices.missingCoresIn.joinToString(", "))

/** One emulator row's content: its installed name (wrapping), and Current when it is this game's current route. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.OptionLine(theme: Theme, option: RouteOption, color: ColorRole) {
    Box(Modifier.weight(1f)) {
        androidx.compose.foundation.layout.Column {
            Copy(option.label, theme, color = color, maxLines = 3)
            // What this emulator needs set up first, for the few that play only their own library (INV-801).
            com.goldenageretro.launcher.launch.EmulatorNotes.forRoute(option.routeId)?.let {
                Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 4)
            }
        }
    }
    if (option.current) {
        val pillShape = RoundedCornerShape(8.dp)
        Box(Modifier.background(theme.ink(ColorRole.ACCENT).copy(alpha = 0.18f), pillShape)
            .border(1.dp, theme.ink(ColorRole.ACCENT).copy(alpha = 0.7f), pillShape)
            .padding(horizontal = 8.dp, vertical = 3.dp)) {
            Copy(stringResource(R.string.play_with_current), theme, MetricRole.CAPTION,
                ColorRole.ACCENT, weight = 700, maxLines = 1)
        }
    }
}
