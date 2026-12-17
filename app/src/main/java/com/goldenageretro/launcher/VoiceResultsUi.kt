/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.goldenageretro.hardware.ShownResults
import com.goldenageretro.hardware.VoiceChoice
import com.goldenageretro.hardware.VoiceChoiceState
import com.goldenageretro.hardware.VoiceChoiceStep
import com.goldenageretro.hardware.VoiceDecision
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.SearchPool
import com.goldenageretro.persistence.SearchIntent
import com.goldenageretro.persistence.SearchQuery
import com.goldenageretro.persistence.GenreSearchCoverage
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.pluralStringResource
import com.goldenageretro.persistence.SearchResult
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.res.Resources
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalConfiguration
import com.goldenageretro.hardware.NetworkChoice
import androidx.compose.foundation.gestures.PressGestureScope
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.TalkSession
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.TalkStep
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryPlatformRefusal
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibraryEffectiveVoiceRead
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.SearchMatcher
import com.goldenageretro.persistence.SearchPage
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.goldenageretro.launcher.launch.RouteFormats
import com.goldenageretro.persistence.MixedLaunchChoiceCommand

/** The most of a narrow screen's height the talk panel takes; past it the panel scrolls (INV-495). */
internal const val TALK_SHARE = 0.5f

/** Android's compact-height boundary; the available Voice viewport may be shorter still after shell chrome. */
internal val SHORT_VOICE = 480.dp

/**
 * The Results panel: every match in one scrolling list, numbered through the list (Doug, 2026-09-27: "that whole list
 * should be scrollable as they are games"). The games list is the one thing that scrolls (INV-175); a selected game's
 * card is on the left, and its number stays its place in this list for choosing by number (INV-163).
 */
@Composable
internal fun VoiceResultsPane(theme: Theme, outcome: VoiceOutcome?,
    // Its place on the screen: half the width beside the talk panel, or the height under it when stacked (INV-495).
    modifier: Modifier = Modifier,
    onChoose: ((SearchGame) -> Unit)? = null, message: String? = null, onMore: ((SearchGame) -> Unit)? = null,
    onFocus: ((SearchGame) -> Unit)? = null, primaryRow: Boolean = false, selected: String? = null,
    onSelect: ((SearchGame) -> Unit)? = null, list: LazyListState? = null, revealedId: String? = null,
    reveal: FocusRequester? = null, onLookUp: (() -> Unit)? = null,
    // The same words' pages, settings and help (baseline 248): after the numbered games, unnumbered, never counted
    // here.
    local: LocalSection? = null,
    // The search's scope and its chips (baseline 248 C1), shown while there are words; none by default.
    scope: LocalSearchScope? = null, onScope: ((LocalSearchScope) -> Unit)? = null) {
    val results = (outcome as? VoiceOutcome.Results)?.all
    val genreResult = outcome as? VoiceOutcome.Results
    val coverage = genreResult?.genres as? GenreSearchCoverage.Coverage.Counted
    val missingOnly = genreResult != null && coverage != null && coverage.missing > 0 &&
        coverage.missing == coverage.eligible && genreResult.all.isEmpty()
    Pane(theme, stringResource(R.string.voice_results), modifier, scroll = false, trailing = {
        if (!results.isNullOrEmpty()) Copy(pluralStringResource(R.plurals.voice_count, results.size,
            NumberFormat.getIntegerInstance().format(results.size)), theme, MetricRole.CAPTION, ColorRole.MUTED,
                maxLines = 1)
    }) {
        if (missingOnly) {
            MissingGenrePane(theme, local) {
                if (scope != null && onScope != null) ScopeChips(theme, scope, onScope)
                val returned = if (requireNotNull(genreResult).returned)
                    stringResource(R.string.voice_returned) else null
                (message ?: returned)?.let { Copy(it, theme, color = ColorRole.ACCENT) }
                genreDetails(theme, genreResult, onLookUp)
            }
            return@Pane
        }
        if (scope != null && onScope != null) ScopeChips(theme, scope, onScope)
        when (outcome) {
            is VoiceOutcome.Results -> {
                // Back from a game: said as such, never as a search the user made or the list they chose from.
                val returned = if (outcome.returned) stringResource(R.string.voice_returned) else null
                (message ?: returned)?.let { Copy(it, theme, color = ColorRole.ACCENT) }
                // An unanswerable genre search is explained in place of "no games match", which would be untrue.
                val explained = genreDetails(theme, outcome, onLookUp)
                if (!explained) VoiceResults(outcome.all, outcome.page.query.heard, theme, onChoose, onMore, onFocus,
                    primaryRow, selected, onSelect, list, revealedId, reveal, local)
                else PlacesList(theme, local)
            }
            // Pages, settings and help need no game library: they are still listed when it is empty or unreadable.
            VoiceOutcome.NoLibrary -> {
                Copy(stringResource(R.string.voice_no_library), theme, color = ColorRole.ACCENT)
                PlacesList(theme, local)
            }
            VoiceOutcome.Unavailable -> {
                Copy(stringResource(R.string.voice_library_unavailable), theme, color = ColorRole.ACCENT)
                PlacesList(theme, local)
            }
            VoiceOutcome.ReturnMissing ->
                Copy(stringResource(R.string.voice_return_missing), theme, color = ColorRole.ACCENT)
            // No game search (nothing said yet, or a pages, settings or help scope): only the places found, if any.
            null -> if (local != null && local.entries.isNotEmpty()) PlacesList(theme, local)
                else Copy(stringResource(R.string.voice_results_later), theme, color = ColorRole.MUTED)
        }
    }
}

/** Scroll an oversized genre explanation while reserving one themed action for the separate local-results list. */
@Composable
internal fun ColumnScope.MissingGenrePane(theme: Theme, local: LocalSection?,
    content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        val reserve = if (local != null && local.entries.isNotEmpty())
            theme.metric(MetricRole.ACTION).dp + theme.tight() else 0.dp
        val explanationHeight = (maxHeight - reserve).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Column(Modifier.fillMaxWidth().heightIn(max = explanationHeight).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(theme.tight()), content = content)
            PlacesList(theme, local)
        }
    }
}

/** A local section's rows in their own lazy list, where there is no game list to follow (baseline 248). */
@Composable
internal fun ColumnScope.PlacesList(theme: Theme, local: LocalSection?) {
    if (local == null || local.entries.isEmpty()) return
    LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        localItems(theme, local)
    }
}

/**
 * What a genre search could not check (baseline 118; INV-332): when games in its scope have no genre details, says so
 * and how many, with Look up details beside the count when [onLookUp] is given. Says nothing for a title or system
 * search, an ambiguous library or complete genres. True when every game in scope lacks details and none matched: then
 * this explanation stands in place of "no games match".
 */
@Composable
internal fun ColumnScope.genreDetails(theme: Theme, outcome: VoiceOutcome.Results, onLookUp: (() -> Unit)?): Boolean {
    val counted = outcome.genres as? GenreSearchCoverage.Coverage.Counted
    val missing = counted?.missing ?: 0
    if (missing == 0) return false
    val count = NumberFormat.getIntegerInstance().format(missing)
    val unknown = outcome.all.isEmpty() && missing == counted?.eligible
    if (unknown) {
        Copy(stringResource(R.string.voice_genre_none), theme, MetricRole.HEAD, weight = 600)
        Copy(pluralStringResource(R.plurals.voice_genre_all_missing, missing, count), theme)
    } else {
        Copy(pluralStringResource(R.plurals.voice_genre_some_missing, missing, count), theme, MetricRole.CAPTION,
            ColorRole.MUTED)
    }
    // Opens Settings only; nothing is fetched, scraped or signed in to from here.
    onLookUp?.let { Action(stringResource(R.string.voice_look_up_details), theme, compact = true, action = it) }
    return unknown
}

/**
 * VS-02 rows in [SearchMatcher] order, as one lazily drawn scrolling list; or, with no match, what was searched and
 * what
 * to try. With [onSelect], a touch shows the game's card and the card plays it; a controller's A plays the highlighted
 * game, whose card already follows the highlight. Without it, choosing a row plays it.
 */
@Composable
internal fun ColumnScope.VoiceResults(results: List<SearchResult>, heard: String, theme: Theme,
    onChoose: ((SearchGame) -> Unit)? = null,
    onMore: ((SearchGame) -> Unit)? = null, onFocus: ((SearchGame) -> Unit)? = null, primaryRow: Boolean = false,
    selected: String? = null, onSelect: ((SearchGame) -> Unit)? = null, list: LazyListState? = null,
        revealedId: String? = null,
    reveal: FocusRequester? = null, local: LocalSection? = null) {
    if (results.isEmpty()) {
        // One list: what was searched scrolls with the places under it, so a short pane never leaves the places no
        // height (INV-495; baseline 568, where these lines above a separate list took all of a stacked pane).
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            item(key = "nomatch:head") { Copy(stringResource(R.string.voice_no_match), theme, MetricRole.HEAD,
                weight = 600) }
            item(key = "nomatch:line") { Copy(stringResource(R.string.voice_no_match_line, heard), theme) }
            local?.let { localItems(theme, it) }
        }
        return
    }
    val numbers = NumberFormat.getIntegerInstance()
    val input = LocalInputModeManager.current
    // The screen's own list state when it reveals rows by voice ("more"); a list of its own otherwise.
    val own = rememberLazyListState()
    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list ?: own,
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        item(key = "games:header") {
            Copy(stringResource(R.string.search_group_games, numbers.format(results.size)), theme,
                MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
        }
        itemsIndexed(results, key = { _, r -> r.game.gameId }) { i, result ->
            val game = result.game
            val releaseName = releaseSelectionName(GameTitles.release(game.title, game.title), result.number.toLong())
            val press: (() -> Unit)? = onChoose?.let { choose -> {
                if (onSelect == null || input.inputMode == InputMode.Keyboard) choose(game) else onSelect(game)
            } }
            // The row "more" revealed takes a controller's focus; the wrapper adds no size or look of its own.
            Box(if (reveal != null && game.gameId == revealedId) Modifier.focusRequester(reveal) else Modifier) {
                // With the card shown, the first result is where a controller user's first D-pad press lands.
                InsetRow(theme, onClick = press, onMore = onMore?.let { { it(game) } },
                    onFocused = onFocus?.let { { it(game) } }, primary = primaryRow && i == 0,
                        selected = game.gameId == selected) {
                    Copy(numbers.format(result.number), theme, color = ColorRole.ACCENT, weight = 600)
                    // Title and system share the available width; a long system never crowds out the title (118 C3).
                    Column(Modifier.weight(1f).semantics { contentDescription = releaseName }) {
                        // The column's own finite width for the title's text and paragraph alike (118 C5).
                        Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
                            Copy(game.title, theme, maxLines = 2)
                        }
                        Copy(SearchLibrary.systemName(game.platformId), theme, MetricRole.CAPTION, ColorRole.MUTED,
                            maxLines = 1)
                    }
                }
            }
        }
        // After every game row, so a game's number and "more" keep their places in the list (VoiceChoice, INV-163).
        local?.let { localItems(theme, it) }
    }
}

/**
 * Hold to talk: touch and hold, or hold Y on a controller while it has focus. The control keeps one accessible name
 * while
 * its label changes to Listening, so it is the same control throughout a hold.
 */
/**
 * The microphone and network questions, in compact type with their answers wrapping, so they are always in view on the
 * smallest screen (INV-44, INV-175). Shared by Voice search and the game browser so both ask the same way. [allow]
 * opens
 * the permission request, or the app's settings page once Android has stopped asking (INV-164).
 */
@Composable
internal fun ColumnScope.TalkQuestion(theme: Theme, talk: TalkState, controller: VoiceController, allow: () -> Unit) {
    val scope = rememberCoroutineScope()
    // The answer to the network question: remembering the approval, and whether it failed (baseline 417, INV-869).
    val answer = remember(controller) { NetworkApprovalAnswer() }
    val promptWindow = LocalWindowInfo.current
    val promptView = LocalView.current
    val promptLifecycle = LocalLifecycleOwner.current.lifecycle
    fun ownsQuestion() = controller.talk == talk && promptWindow.isWindowFocused && promptView.hasWindowFocus() &&
        promptLifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    if (talk == TalkState.NeedsPermission) {
        Copy(stringResource(R.string.voice_unavailable), theme, weight = 600)
        Copy(stringResource(R.string.voice_permission_off), theme, MetricRole.CAPTION)
        Copy(stringResource(R.string.voice_only_listens), theme, MetricRole.CAPTION, ColorRole.MUTED)
        // Android 11+'s "Only this time" is taken back whenever a game starts, so the question came back again and
        // again
        // (Doug on the Odin 2026-09-28: "I was constantly prompted to accept"); "While using the app" is asked once.
        Copy(stringResource(R.string.voice_choose_while_using), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Action(stringResource(R.string.voice_allow), theme, primary = true, compact = true, action = allow)
            Action(stringResource(R.string.voice_not_now), theme, compact = true) { controller.dismiss() }
        }
        return
    }
    val refusalRes = when (talk) {
        TalkState.Unavailable(Unavailability.NoMicrophone) -> R.string.voice_no_microphone
        TalkState.Unavailable(Unavailability.MicrophoneMuted) -> R.string.voice_microphone_muted
        TalkState.Unavailable(Unavailability.MicrophoneUnknown) -> R.string.voice_microphone_unknown
        TalkState.Unavailable(Unavailability.MicrophoneDisconnected) -> R.string.voice_microphone_disconnected
        TalkState.Failed(TalkFailure.AudioError) -> R.string.voice_audio_error
        else -> null
    }
    if (refusalRes != null) {
        Copy(stringResource(R.string.voice_unavailable), theme, weight = 600)
        Copy(stringResource(refusalRes), theme, MetricRole.CAPTION)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Action(stringResource(R.string.voice_not_now), theme, compact = true) { controller.dismiss() }
        }
        return
    }
    // Declined before: that answer takes the heading's place, so the longer form still fits (INV-175).
    if (talk != TalkState.NeedsNetworkChoice) Copy(stringResource(R.string.voice_network_declined), theme,
        color = ColorRole.ACCENT, weight = 600)
    else Copy(stringResource(R.string.voice_network_title), theme, weight = 600)
    Copy(stringResource(R.string.voice_network_body), theme, MetricRole.CAPTION)
    if (answer.remembering) Copy(stringResource(R.string.voice417_remembering), theme, color = ColorRole.ACCENT)
    if (answer.failed) Copy(stringResource(R.string.voice417_remember_failed), theme, color = ColorRole.ACCENT)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        Action(stringResource(R.string.voice_network_use), theme, primary = true, compact = true) {
            if (answer.approve(ownsQuestion())) {
                scope.launch {
                    try {
                        val remembered = controller.rememberNetworkApproval()
                        if (answer.remembered(remembered, ownsQuestion())) controller.dismiss()
                    } finally { answer.ended() }
                }
            }
        }
        Action(stringResource(R.string.voice_not_now), theme, compact = true) {
            if (answer.canAnswer(ownsQuestion())) { controller.choice = NetworkChoice.Declined; controller.dismiss() }
        }
    }
}

/** Whether [talk] is a question or refusal the screen must answer or explain before listening. */
internal fun TalkState.asking() = this == TalkState.NeedsPermission || this == TalkState.NeedsNetworkChoice ||
    this == TalkState.Unavailable(Unavailability.NetworkDeclined) ||
    this == TalkState.Unavailable(Unavailability.NoMicrophone) ||
    this == TalkState.Unavailable(Unavailability.MicrophoneMuted) ||
    this == TalkState.Unavailable(Unavailability.MicrophoneUnknown) ||
    this == TalkState.Unavailable(Unavailability.MicrophoneDisconnected) ||
    this == TalkState.Failed(TalkFailure.AudioError)

/**
 * Hold-to-talk for a screen with its own search (the game browser, baseline 55 slice B): the same talk session,
 * permission
 * request and lifecycle as Voice search; what is heard goes to [onHeard]. Y held while no control took the key
 * reaches it
 * through MainActivity.unhandledY. The microphone closes on release, after 10 seconds, or when the screen or app goes.
 */
internal class TalkHold(val controller: VoiceController, val down: () -> Unit, val allow: () -> Unit)

/**
 * Android's microphone permission request for a hold-to-talk screen: granted, the question goes; refused, [microphone]
 * learns whether Android still asks (INV-164).
 */
@Composable
internal fun rememberMicrophonePermission(controller: VoiceController, microphone: MicrophoneAccess):
    androidx.activity.result.ActivityResultLauncher<String> {
    val context = LocalContext.current
    return rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) controller.dismiss()
        else microphone.refused(
            (context as? ComponentActivity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
    }
}

/** Allow: Android's question, or the app's own settings page once Android has stopped asking (INV-164). */
internal fun allowMicrophone(context: android.content.Context, microphone: MicrophoneAccess,
    permission: androidx.activity.result.ActivityResultLauncher<String>) {
    if (microphone.blocked) {
        CompanionLaunches.start(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)))
    } else {
        permission.launch(Manifest.permission.RECORD_AUDIO)
    }
}

/**
 * Wiring-test hooks for the shell's own holds (baseline 537): the permission check, recognizer lookup and input check,
 * an effect sink in place of the recognizer, and [onController], which hands a test each hold's controller so final
 * words go through its own session check (INV-163), as VoiceScreen's hooks already allow. Production passes none.
 */
internal class TalkHooks(val permitted: () -> Boolean, val recognizer: () -> Recognizer, val input: () -> VoiceInput,
    val effects: (TalkEffect) -> Unit, val onController: (VoiceController) -> Unit)

@Composable
internal fun rememberTalkHold(
    clock: () -> Long = SystemClock::elapsedRealtime,
    // Wiring-test hooks only: the real permission check, recognizer lookup and recognizer by default.
    permittedCheck: (() -> Boolean)? = null,
    recognizerCheck: (() -> Recognizer)? = null,
    inputCheck: (() -> VoiceInput)? = null,
    observer: AudioDeviceObserver = DefaultAudioDeviceObserver,
    effects: ((TalkEffect) -> Unit)? = null,
    // Retire the caller's pending navigation synchronously on every press route, including unhandled Y.
    beforePress: () -> Unit = {},
    // Live modal admission belongs to the calling page; default callers retain existing capture behavior.
    enabled: () -> Boolean = { true },
    localOnly: Boolean = false,
    onHeard: (String) -> Unit,
): TalkHold {
    val context = LocalContext.current
    val controller = remember { VoiceController(context.applicationContext, clock, effects, inputCheck) }
    val currentBeforePress by rememberUpdatedState(beforePress)
    val currentEnabled by rememberUpdatedState(enabled)
    val microphone = remember { MicrophoneAccess() }
    val permission = rememberMicrophonePermission(controller, microphone)
    val allow = allow@{
        if (!currentEnabled()) return@allow
        allowMicrophone(context, microphone, permission)
    }
    val down = down@{
        if (!currentEnabled()) return@down
        if (!VoiceSwitch.on(context)) return@down
        currentBeforePress()
        val permitted = permittedCheck?.invoke() ?:
            (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val input = inputCheck?.invoke() ?: microphone.input { VoiceInputCapability.check(context) }
        controller.press(permitted, recognizerCheck?.invoke() ?: VoiceCapture.available(context), input)
        if (controller.talk == TalkState.NeedsPermission && microphone.askOnce()) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    DisposableEffect(controller, observer) {
        val lifecycle = (context as? ComponentActivity)?.lifecycle
        var observing = false
        val listener = object : AudioDeviceListener {
            override fun onAudioDevicesRemoved(devices: List<AudioDeviceDescription>) {
                if (!observing) return
                val hasMicRemoved = devices.any { it.isEligibleMicrophone }
                if (hasMicRemoved && (controller.talk is TalkState.Listening ||
                    controller.talk is TalkState.Finishing)) {
                    val input = inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    controller.disconnectMicrophone(MicrophoneAccess.lostReason(input))
                }
            }
            override fun onAudioDevicesAdded(devices: List<AudioDeviceDescription>) {
                if (!observing) return
                val hasMicAdded = devices.any { it.isEligibleMicrophone }
                if (hasMicAdded && MicrophoneAccess.liftsOnRecheck(controller.talk) {
                        inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    }) controller.dismiss()
            }
        }
        fun registerCallback() {
            val result = microphone.register { observer.register(context, listener) } ?: return
            observing = result
            if (!result) controller.supervisionFailed()
        }
        fun unregisterCallback() {
            observing = false
            microphone.unregister { observer.unregister(context, listener) }
        }
        if (lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) {
            registerCallback()
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                registerCallback()
                if (MicrophoneAccess.liftsOnRecheck(controller.talk) {
                        inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    }) controller.dismiss()
            }
            if (event == Lifecycle.Event.ON_STOP) {
                controller.cancel()
                unregisterCallback()
            }
        }
        lifecycle?.addObserver(lifecycleObserver)
        onDispose {
            lifecycle?.removeObserver(lifecycleObserver)
            unregisterCallback()
            controller.cancel()
            controller.capture.close()
        }
    }
    val talk = controller.talk
    val open = talk is TalkState.Listening || talk is TalkState.Finishing
    LaunchedEffect(open) { while (open) { delay(100); controller.tick() } }
    val heard by rememberUpdatedState(onHeard)
    val globalCommand by rememberUpdatedState(LocalGlobalVoiceCommand.current)
    LaunchedEffect(talk) {
        if (talk is TalkState.Heard && currentEnabled() && controller.talk === talk) {
            if (localOnly) {
                controller.dismiss()
                heard(talk.text)
            } else if (globalCommand?.invoke(talk.text) != true) heard(talk.text)
        }
    }
    val hold = remember(controller) { TalkHold(controller, down, allow) }
    if (!localOnly) DisposableEffect(context) {
        val activity = context as? MainActivity
        val handler: (Boolean) -> Unit = { pressed -> if (pressed) hold.down() else controller.release() }
        activity?.unhandledY = handler
        // A retiring page must not clear the next page's capture subscription.
        onDispose { if (activity?.unhandledY === handler) activity.unhandledY = null }
    }
    EndsOnWithheldRelease { controller.release() }
    return hold
}

@Composable
internal fun TalkButton(theme: Theme, listening: Boolean, down: () -> Unit, up: () -> Unit, compact: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    val name = stringResource(R.string.voice_hold)
    val ink = theme.ink(if (focused || listening) ColorRole.FOCUS else ColorRole.ACCENT)
    val label = if (listening) ColorRole.FOCUS else ColorRole.TEXT
    Box(
        // Stacked on a narrow screen it is one action tall, as the approved design shows, leaving the results the room.
        Modifier.fillMaxWidth().defaultMinSize(minHeight = (theme.metric(MetricRole.ACTION) * if (compact) 1 else 2).dp)
            .border(theme.metric(MetricRole.OUTLINE).dp, ink, RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .primaryFocus(LocalPrimary.current)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent {
                if (it.key != Key.ButtonY) return@onKeyEvent false
                if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) down()
                if (it.type == KeyEventType.KeyUp) up()
                true
            }
            .focusable()
            .pointerInput(Unit) { detectTapGestures(onPress = { down(); tryAwaitRelease(); up() }) }
            .semantics { role = Role.Button; contentDescription = name }
            .padding(theme.metric(MetricRole.GAP).dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(theme.metric(MetricRole.COMPACT).dp).border(theme.metric(MetricRole.OUTLINE).dp,
                theme.ink(label), CircleShape),
                contentAlignment = Alignment.Center) { Copy(stringResource(R.string.voice_y), theme, color = label,
                    weight = 600) }
            Copy(stringResource(if (listening) R.string.voice_listening else R.string.voice_hold), theme,
                MetricRole.HEAD, label, weight = 600)
        }
    }
}

/** The return surface recorded with a launch from voice results (IMPLEMENTATION-BASELINE-52). */
internal const val RETURN_VOICE = "voice"

/**
 * What the user reads after choosing a game. A sent game needs no message (the emulator is in front); a refusal says
 * what
 * happened and whose it was, never blaming Goldenage for the emulator (INV-177), never claiming the game ran (INV-18).
 */
internal fun launchMessage(resources: Resources, outcome: LaunchOutcome, system: String): String? = when (outcome) {
    is LaunchOutcome.NeedsChoice -> resources.getString(R.string.play_with_title, system)
    is LaunchOutcome.Sent -> if (outcome.returnRecorded) null
        else resources.getString(R.string.launch_return_not_recorded, outcome.emulator)
    LaunchOutcome.Busy -> null
    is LaunchOutcome.Refused -> when (outcome.reason) {
        LaunchOutcome.Reason.NoEmulator -> resources.getString(R.string.launch_no_emulator, system)
        LaunchOutcome.Reason.CoreMissing ->
            outcome.emulator?.let { resources.getString(R.string.launch1154_core_missing, system, it) }
            ?: resources.getString(R.string.launch280_core_missing)
        LaunchOutcome.Reason.CoreUnknown -> resources.getString(R.string.launch280_core_unknown)
        LaunchOutcome.Reason.NotInLibrary -> resources.getString(R.string.launch_not_in_library)
        LaunchOutcome.Reason.FolderUnavailable -> resources.getString(R.string.launch_folder_unavailable)
        LaunchOutcome.Reason.ShareAway -> resources.getString(R.string.smb_play_share_away)
        LaunchOutcome.Reason.EmulatorRefused -> resources.getString(R.string.launch_refused, outcome.emulator ?: system)
        LaunchOutcome.Reason.NeedsDeviceStorage -> resources.getString(R.string.launch_needs_device_storage,
            outcome.emulator ?: system)
        LaunchOutcome.Reason.NeedsTitleFolder -> resources.getString(R.string.launch_needs_title_folder,
            outcome.emulator ?: system)
        LaunchOutcome.Reason.NeedsEmulatorPackage -> resources.getString(R.string.launch_needs_emulator_package)
        LaunchOutcome.Reason.NeedsSymbianLaunchFile -> resources.getString(R.string.launch_needs_symbian_file)
        LaunchOutcome.Reason.NeedsConvertedJava -> resources.getString(R.string.launch_needs_converted_java)
        LaunchOutcome.Reason.NeedsJavaJar -> resources.getString(R.string.launch_needs_java_jar)
        LaunchOutcome.Reason.NeedsPandaLibrary -> resources.getString(R.string.launch_needs_panda_library)
        LaunchOutcome.Reason.NeedsNativeTarget -> resources.getString(R.string.launch_needs_native_target)
        LaunchOutcome.Reason.NeedsPs3Folder -> resources.getString(R.string.launch_needs_ps3_folder)
        LaunchOutcome.Reason.Unavailable -> resources.getString(R.string.launch_unavailable)
        LaunchOutcome.Reason.UnsupportedFormat -> formatMessage(resources, outcome.emulator ?: system, outcome.format)
        LaunchOutcome.Reason.Encrypted -> resources.getString(R.string.launch1103_encrypted, outcome.emulator ?: system)
        LaunchOutcome.Reason.TimedOut -> resources.getString(R.string.launch503_timed_out)
        LaunchOutcome.Reason.FileMissing -> resources.getString(R.string.launch504_file_missing)
        LaunchOutcome.Reason.Incomplete -> resources.getString(R.string.launch516_incomplete)
        LaunchOutcome.Reason.GraphicsPaused -> resources.getString(R.string.graphics550_play_paused,
            outcome.emulator ?: "")
        // The file the core needs, by name; never where to get one (INV-630; Doug, 2026-10-28).
        LaunchOutcome.Reason.BiosMissing -> resources.getString(
            if (outcome.format.orEmpty()
                .contains(", ")) R.string.bios1050_missing_one_of else R.string.bios1050_missing,
            outcome.emulator.orEmpty(), outcome.format.orEmpty())
    }
}

/**
 * An emulator that cannot open a file type, and the next step: extract an archive, or use another emulator (INV-13).
 */
internal fun formatMessage(resources: Resources, emulator: String, format: String?): String = when {
    format == null -> resources.getString(R.string.launch_unavailable)
    format == "3ds" -> resources.getString(R.string.launch_3ds_needs_cci, emulator)
    format in RouteFormats.ARCHIVES ->
        resources.getString(R.string.launch498_cannot_open_archive, emulator, format)
    else -> resources.getString(R.string.launch498_cannot_open, emulator, format)
}

/** A rendered Voice game list's authority; its opaque search token and stop epoch prevent reuse after replacement. */
internal data class VoiceGameOwner(val occurrence: Long, val token: Any, val scope: LocalSearchScope, val stops: Int)

/** Each modal dismissal owns a distinct focus request, even for the same list and game (baseline251 root C3). */
internal class VoiceFocusReturn(val owner: Any, val game: SearchGame, val since: Long)

/** One dialog window across its state transitions; Back retains the rendering it began under. */
internal class VoiceSheetWindow {
    var rendering: Any = Any()
    val press = DialogPress { rendering }
}

/** A memory-only opening with exact list/capture authority; each state transition retires its old rendering. */
internal class VoiceCoreAccess(val sheet: VoicePlayWith, val request: RetroArchCoreAccessRequest,
    val query: Any, val scope: LocalSearchScope, val selected: String?)

internal data class VoicePlayWith(val game: SearchGame, val state: LibraryPlayWithState, val quick: Boolean,
    val owner: Any, val capture: Long, val window: VoiceSheetWindow = VoiceSheetWindow(),
    val mixedProviders: ProviderPlayOptions? = null,
    val mixedCommand: MixedLaunchChoiceCommand? = null,
    val initial: RouteChoices? = null) {
    init { window.rendering = state }
}

/** The same guarded Play with content as Library, inside Voice's own input window (baseline264). */
@Composable
internal fun PlayWithSheet(theme: Theme, title: String, quick: Boolean, state: LibraryPlayWithState, press: DialogPress,
    onPick: (RouteOption) -> Unit, onConfirm: () -> Unit, onScope: (LaunchChoiceScope) -> Unit, onAsk: () -> Unit,
    onInputLost: () -> Unit, onDismiss: () -> Unit, onRetry: () -> Unit,
    onCoreAccess: ((Any, RetroArchCoreAccessRequest) -> Unit)? = null,
    providerContent: (@Composable (Any) -> Unit)? = null) {
    val rendered: Any = state
    val close = remember(press) { FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = {
        if (press.token(rendered) === rendered) onDismiss()
    }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false,
        dismissOnClickOutside = false)) {
        LibraryDialogInput(press, onInputLost)
        val host = LocalView.current
        fun admit(token: Any, action: () -> Unit) { if (token === rendered && host.hasWindowFocus()) action() }
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.fillMaxWidth().padding(horizontal = theme.metric(MetricRole.PADDING).dp)
        ) {
            val pinTitle = maxHeight >= PINNED_TITLE_ROOM * LocalDensity.current.fontScale
            val heading: @Composable () -> Unit = {
                Copy(stringResource(R.string.play_with_title, title), theme, color = ColorRole.ACCENT, weight = 600,
                    maxLines = 2)
            }
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                .themedSurface(theme)
                .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                if (pinTitle) heading()
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    if (!pinTitle) heading()
                    if (quick) Copy(stringResource(R.string.play_with_quick), theme)
                    if (state !is LibraryPlayWithState.Provider || providerContent == null) PlayWithBody(theme, state,
                        rendered,
                        onPick = { token, option -> admit(token) { onPick(option) } },
                        onConfirm = { token -> admit(token, onConfirm) },
                        onScope = { token, scope -> admit(token) { onScope(scope) } },
                        onAsk = { token -> admit(token, onAsk) },
                        onRetryRead = { token -> admit(token, onRetry) },
                        onCoreAccess = onCoreAccess?.let { access -> { token, request -> admit(token) { access(token,
                            request) } } })
                    providerContent?.invoke(rendered)
                }
                OwnedAction(stringResource(R.string.view_close), theme, rendered,
                    modifier = Modifier.focusRequester(close)) {
                    admit(it, onDismiss)
                }
            }
        }
        LaunchedEffect(press) { com.goldenageretro.launcher.apps.focusIfPossible(close) }
    }
}


/**
 * Voice search's own on/off, kept on the device (Doug 2026-09-28: "they can go to setting to turn it off if they
 * want").
 * On unless the user turns it off; off, Hold Y does nothing anywhere and the microphone is never asked for.
 */
internal object VoiceSwitch {
    private const val FILE = "voice-off"

    fun on(context: android.content.Context): Boolean = !java.io.File(context.filesDir, FILE).exists()

    fun set(context: android.content.Context, on: Boolean) {
        val file = java.io.File(context.filesDir, FILE)
        try { if (on) file.delete() else file.createNewFile() } catch (_: java.io.IOException) { /* stays as it was
        the switch shows it */ }
    }
}

/** Exact current voice dataset key; words themselves never become a stored/logged preparation key. */
internal data class VoicePlatformSource(val token: Any, val rereads: Int, val stops: Int)
internal data class VoiceSearchData(val games: SearchLibraryRead, val platforms: LibraryPlatformRead,
    val effective: LibraryEffectiveVoiceRead.Ready? = null)
