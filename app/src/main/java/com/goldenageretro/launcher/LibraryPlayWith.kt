/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.StandaloneRecovery
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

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
 * The rendering a Back press on a Library dialog window went down on, for its dismissal only (260 C4). The window's own
 * input callback ([LibraryDialogInput]) records the [rendering] at an unrepeated Back, B or Escape key-down before it is
 * dispatched and forgets it after the release was dispatched; Android's dialog turns that release into the dismissal
 * synchronously inside the same dispatch (framework key handling, not a Compose click). A back gesture that arrives
 * without key events is a current explicit action and carries the token it was rendered with. The sheet's controls
 * never use this: each owns its own press ([OwnedPress]). Main thread only.
 */
internal class DialogPress(private val rendering: () -> Any) {
    private var down: Any? = null
    /** The dialog window's view, while its input callback is installed. */
    var host: View? = null
    fun began() { down = rendering() }
    fun ended() { down = null }
    /**
     * The token a dismissal acting now carries: the rendering its Back key went down on, else [rendered]. Null while
     * this dialog's window is not actually in front, so nothing acts from a window that does not own input.
     */
    fun token(rendered: Any): Any? = if (host?.hasWindowFocus() == true) down ?: rendered else null
}

/**
 * One control's press for exactly one rendered [occurrence] (260 C4): the sheet's rendered token, an options opening, a
 * game view's occurrence or a manual reader's. Remembered per control *keyed on the occurrence*, so a replaced
 * occurrence is a new holder: the old one's key arm is dropped and its pointer gesture (keyed on the holder) is
 * cancelled, and an old release can never activate the new control. Holds only the armed confirm key: device, source,
 * down time and key code of an unrepeated key-down; a repeat, focus loss or any non-matching or cancelled release
 * retires it. [action] is the control's newest callback for this same occurrence (kept current like
 * `rememberUpdatedState`), so a gesture that outlives a recomposition acts with current values, never with another
 * occurrence. Main thread only; memory only.
 */
internal class OwnedPress(occurrence: Any) {
    /**
     * The occurrence this control acts for, from its latest composition. A re-read can hand an equal but new object, which
     * keeps this press (remembered by equality) while the row's handler now holds the new one; acting for the old object
     * made every identity check in that handler refuse the press (INV-426, found 2026-10-10).
     */
    var occurrence: Any = occurrence
        internal set
    private var arm: KeyArm? = null
    var action: (Any) -> Unit = {}
    private var alive = true
    var host: View? = null
    var generation: Any = Any()
        private set

    fun retire() { arm = null; generation = Any() }
    fun close() { alive = false; host = null; retire() }

    /** Retirement cannot be reversed by focus returning; callers also check the rendered occurrence. */
    fun act(owner: Any = generation) {
        if (alive && owner === generation && host?.hasWindowFocus() == true) action(occurrence)
    }

    /**
     * Handles a confirm key on this control (after MainActivity's shared press policy has translated it), acting for
     * [occurrence] on a matching uncancelled release of an armed press. True when the key is a confirm key, so no other
     * handler acts on it.
     */
    fun key(event: KeyEvent): Boolean = acceptedKey(event, CONFIRM_KEYS)

    /** Help's explicit Back delivery uses the same owned release policy without translating its physical key. */
    fun backKey(event: KeyEvent): Boolean = acceptedKey(event, BACK_KEYS)

    private fun acceptedKey(event: KeyEvent, accepted: Set<Int>): Boolean {
        if (event.keyCode !in accepted) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> arm = if (alive && host?.hasWindowFocus() == true && event.repeatCount == 0 &&
                event.flags and KeyEvent.FLAG_CANCELED == 0) KeyArm(event.deviceId, event.source, event.downTime,
                event.keyCode, generation) else null
            KeyEvent.ACTION_UP -> {
                val armed = arm
                arm = null
                if (armed != null && armed.device == event.deviceId && armed.source == event.source &&
                    armed.downTime == event.downTime && armed.code == event.keyCode &&
                    event.flags and KeyEvent.FLAG_CANCELED == 0) act(armed.generation)
            }
        }
        return true
    }
}

private class KeyArm(val device: Int, val source: Int, val downTime: Long, val code: Int, val generation: Any)

/** The keys that confirm a focused control, as Compose's own click keys plus the controller's A. */
private val CONFIRM_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
    KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A)

/**
 * The press holder of one control for [occurrence], with [onPress] as its current action; a new occurrence is a new
 * holder (260 C4). The action is refreshed at every composition, as `rememberUpdatedState` refreshes its value.
 */
@Composable
internal fun rememberOwnedPress(occurrence: Any, onPress: (Any) -> Unit): OwnedPress {
    val host = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current as? MainActivity
    val press = remember(occurrence, host, lifecycle, activity) { OwnedPress(occurrence) }
    SideEffect { press.action = onPress; press.occurrence = occurrence }
    DisposableEffect(press, activity) {
        press.host = host
        val canceled: () -> Unit = { press.retire() }
        activity?.canceledPresses?.add(canceled)
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) press.retire() }
        val state = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) press.retire()
        }
        host.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(state)
        onDispose {
            press.close()
            activity?.canceledPresses?.remove(canceled)
            host.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(state)
        }
    }
    return press
}

/**
 * Makes this a focusable control whose every activation carries [press]'s exact occurrence (260 C4): a touch or mouse
 * gesture acts at its own release inside the gesture (cancelled by scrolling, consumption or a pointer cancel, and by a
 * replaced occurrence, whose new holder restarts the keyed gesture); a confirm key acts through [OwnedPress.key]; an
 * accessibility click is a separate current semantic action with the occurrence rendered now. The action still checks
 * that the occurrence is the live one and its window owns input; this only binds the occurrence to the gesture.
 */
internal fun Modifier.ownedPress(press: OwnedPress, role: Role): Modifier = this
    .semantics(mergeDescendants = true) {
        this.role = role
        onClick { press.act(); true }
    }
    .onFocusChanged { if (!it.isFocused) press.retire() }
    .onKeyEvent { press.key(it.nativeKeyEvent) }
    .pointerInput(press) {
        awaitEachGesture {
            awaitFirstDown()
            val owner = press.generation
            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
            up.consume()
            press.act(owner)
        }
    }
    .focusable()

/**
 * A themed button whose press is owned by [occurrence] (260 C4): the frozen [Action]'s look, from the same theme roles
 * (touch target at least the action height, compact or full face, accent outline or fill, focus colour), with its press
 * from [ownedPress] instead of a Compose click. [onPress] receives the occurrence the press belongs to.
 */
/** How long a press on a chooser waits for its window to come to the front (INV-844). */
internal const val FRONT_SETTLE_MS = 500L

/**
 * Runs [act] for a press on [host]'s window once that window is in front (INV-844): at once when it has window focus,
 * else as soon as focus arrives within [FRONT_SETTLE_MS], and only if [current] still holds then. A chooser is drawn and
 * touchable a moment before Android gives its window focus; on the Thor a touch on Close in that moment did nothing, and
 * the next one worked (2026-11-05; reproduced 2026-11-06 by a real touch right after the chooser appeared). A press on a
 * window that does not come to the front within the settle still does nothing.
 */
internal fun CoroutineScope.whenInFront(host: View, current: () -> Boolean, act: () -> Unit) {
    if (host.hasWindowFocus()) {
        act()
        return
    }
    launch {
        val focused = withTimeoutOrNull(FRONT_SETTLE_MS) { awaitWindowFocus(host) } != null
        if (focused && host.hasWindowFocus() && current()) act()
    }
}

/** Resumes once [view]'s window has focus; the listener is removed on resume and on cancellation. */
private suspend fun awaitWindowFocus(view: View) = suspendCancellableCoroutine { done ->
    val listener = object : ViewTreeObserver.OnWindowFocusChangeListener {
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!hasFocus || !done.isActive) return
            view.viewTreeObserver.removeOnWindowFocusChangeListener(this)
            done.resume(Unit)
        }
    }
    view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
    done.invokeOnCancellation { view.post { view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) } }
    if (view.hasWindowFocus()) listener.onWindowFocusChanged(true)
}

@Composable
internal fun OwnedAction(label: String, theme: Theme, occurrence: Any, modifier: Modifier = Modifier, primary: Boolean = false,
    compact: Boolean = false, description: String? = null, fill: Boolean = false, onPress: (Any) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onPress)
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val edge = theme.ink(if (focused) ColorRole.FOCUS else ColorRole.ACCENT)
    val touch = theme.metric(MetricRole.ACTION).dp
    Box(modifier.defaultMinSize(minWidth = touch, minHeight = touch)
        .onFocusChanged { focused = it.isFocused }
        .ownedPress(press, Role.Button)
        .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center) {
        // [fill]: the face takes the whole cell, so a grid of actions has one width and height (INV-813); a compact face
        // keeps its compact look inside the full touch height, the difference left as the space between rows.
        val inset = if (fill && compact) ((touch - theme.metric(MetricRole.COMPACT).dp) / 2).coerceAtLeast(0.dp) else 0.dp
        Box(Modifier.then(if (fill) Modifier.fillMaxSize().padding(vertical = inset) else Modifier)
            .defaultMinSize(minWidth = if (compact) theme.metric(MetricRole.COMPACT).dp else touch,
            minHeight = if (compact) theme.metric(MetricRole.COMPACT).dp else touch)
            .then(if (primary) Modifier.background(edge, shape) else Modifier)
            .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
            .padding(horizontal = (theme.metric(MetricRole.GAP) * if (compact) 0.875f else 1.25f).dp),
            contentAlignment = Alignment.Center) {
            Copy(label, theme, size = if (compact) MetricRole.CAPTION else MetricRole.BODY,
                color = if (primary) ColorRole.BACKGROUND else if (focused) ColorRole.FOCUS else ColorRole.TEXT,
                weight = if (primary) 600 else null, scale = if (compact) OWNED_COMPACT_TEXT else 1f)
        }
    }
}

/**
 * A themed full-width row whose press is owned by [occurrence] (260 C4), at least the action height, its content
 * wrapping; with [onPress] null it is shown only (not focusable, no action). [primary] tints it with the accent.
 */
@Composable
internal fun OwnedRow(theme: Theme, occurrence: Any, onPress: ((Any) -> Unit)?, modifier: Modifier = Modifier,
    primary: Boolean = false, content: @Composable RowScope.() -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onPress ?: {})
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    Row(modifier.fillMaxWidth().heightIn(min = theme.metric(MetricRole.ACTION).dp)
        .background(theme.ink(if (primary) ColorRole.ACCENT else ColorRole.TEXT).copy(alpha = ROW_TINT), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, if (focused) theme.ink(ColorRole.FOCUS) else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }
        .then(if (onPress != null) Modifier.ownedPress(press, Role.Button) else Modifier)
        .padding(horizontal = theme.metric(MetricRole.GAP).dp, vertical = theme.tight()),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        content = content)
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
                Column(Modifier.weight(1f, fill = false).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    if (!pinTitle) heading()
                    if (sheet.quick) Copy(stringResource(R.string.play_with_quick), theme)
                    if (providerContent != null) providerContent(rendered)
                    else PlayWithBody(theme, sheet.state, rendered,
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
        // Close takes focus first, so nothing is chosen by the press that opened the sheet.
        LaunchedEffect(close) { focusIfPossible(close) }
    }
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
    showSetup: Boolean = true) {
    when (state) {
        is LibraryPlayWithState.Provider -> Copy(stringResource(R.string.provider847_unreadable), theme)
        LibraryPlayWithState.Loading -> Copy(stringResource(R.string.play_with_loading), theme, color = ColorRole.MUTED)
        LibraryPlayWithState.Unavailable -> {
            Copy(stringResource(R.string.play_with_unavailable), theme, color = ColorRole.ACCENT)
            Copy(stringResource(R.string.library260_play_with_unreadable), theme, MetricRole.CAPTION, ColorRole.MUTED)
            OwnedAction(stringResource(R.string.play_with_retry), theme, rendered) { onRetryRead(it) }
        }
        is LibraryPlayWithState.Ready -> {
            // Put playable emulators first so 5+ choices fit above the fold; show notes first only when empty.
            if (state.choices.options.isEmpty()) OptionNotes(theme, state.choices)
            val recommended = state.choices.options.filter { it.recommended }
            val alternatives = if (recommended.isNotEmpty()) state.choices.options.filter { !it.recommended } else state.choices.options

            if (recommended.isNotEmpty()) {
                Copy(stringResource(R.string.emulator280_recommended), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
                recommended.forEach { option ->
                    val onOption = if (option.fingerprint != null) ({ t: Any -> onPick(t, option) }) else null
                    OwnedRow(theme, rendered, onPress = onOption, primary = option.current) {
                        OptionLine(theme, option, if (option.fingerprint != null) ColorRole.TEXT else ColorRole.MUTED)
                    }
                }
            }
            if (alternatives.isNotEmpty()) {
                Copy(stringResource(R.string.emulator280_installed_alternatives), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
                alternatives.forEach { option ->
                    val onOption = if (option.fingerprint != null) ({ t: Any -> onPick(t, option) }) else null
                    OwnedRow(theme, rendered, onPress = onOption, primary = option.current) {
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
                    OwnedRow(theme, rendered, onPress = { onCoreAccess(it, request) }) {
                        Box(Modifier.weight(1f)) {
                            Copy(request.label, theme, color = ColorRole.TEXT, maxLines = 3)
                        }
                        Copy(stringResource(R.string.emulator281_verify_cores), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                    }
                }
                // Android's picker cannot be opened at RetroArch's folder (its provider cannot report a path), so the
                // steps are said here (INV-621).
                Copy(stringResource(R.string.emulator1049_verify_steps, state.choices.coreAccessRequests.first().label),
                    theme, MetricRole.CAPTION, ColorRole.MUTED)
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
            OwnedAction(stringResource(R.string.launch264_confirm, state.option.label), theme, rendered, primary = true) {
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
            OwnedAction(stringResource(R.string.play_with_retry), theme, rendered, primary = true) { onConfirm(it) }
            OwnedAction(stringResource(R.string.launch264_refresh), theme, rendered) { onRetryRead(it) }
        }
        LibraryPlayWithState.ChoiceChanged -> {
            Copy(stringResource(R.string.launch264_changed), theme, color = ColorRole.ACCENT)
            OwnedAction(stringResource(R.string.launch264_refresh), theme, rendered) { onRetryRead(it) }
        }
        is LibraryPlayWithState.SavedNotSent -> {
            Copy(stringResource(R.string.library260_play_with_saved_not_sent, state.option.label), theme, color = ColorRole.ACCENT)
            OwnedAction(stringResource(R.string.launch264_confirm, state.option.label), theme, rendered, primary = true) {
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

/**
 * Owns a Library dialog window's input callback only (the Genre dialog pattern), so its controller presses follow
 * MainActivity's shared press policy (A confirms on release; a cancelled or withheld release never presses); a
 * replacement window's callback is never cleared. With [press] (260 C4) it also records, before dispatch, the rendering
 * an unrepeated Back, B or Escape key-down went down on, and forgets it after any of their releases was dispatched; that
 * binds only the dialog's own Back dismissal. Touch and confirm keys are owned by each control ([ownedPress]). Used by
 * the Play with sheet and the game options dialog.
 */
@Composable
internal fun LibraryDialogInput(press: DialogPress? = null, onInputLost: (() -> Unit)? = null) {
    val activity = LocalActivity.current as? MainActivity
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val lost by androidx.compose.runtime.rememberUpdatedState(onInputLost)
    DisposableEffect(activity, window, press) {
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { has ->
            if (!has) { press?.ended(); lost?.invoke() }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        val previous = window?.callback
        val installed = if (window != null && previous != null && (activity != null || press != null)) {
            object : Window.Callback by previous {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    val back = event.keyCode in BACK_KEYS
                    if (back && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) press?.began()
                    try {
                        return if (activity != null) activity.dispatchControllerInput(event) {
                            val handled = if (window.callback === this) previous.dispatchKeyEvent(it) else true
                            if (!handled && press == null && it.keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
                                activity.dispatchGlobalVoiceY(it)
                            } else handled
                        } else previous.dispatchKeyEvent(event)
                    } finally {
                        if (back && event.action == KeyEvent.ACTION_UP) press?.ended()
                    }
                }
            }
        } else null
        if (window != null && installed != null) window.callback = installed
        if (press != null && activity != null) activity.modalPressDialogCount++
        press?.host = view
        onDispose {
            if (press != null && activity != null) {
                activity.modalPressDialogCount = (activity.modalPressDialogCount - 1).coerceAtLeast(0)
            }
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            if (window != null && installed != null && window.callback === installed) window.callback = previous
            if (press?.host === view) press.host = null
            press?.ended()
        }
    }
}

/**
 * Explicit input on one surface (260 C3): every key-down, every pointer event (touch, mouse or hover) and focus entering
 * the surface advances [value]. A focus return records the value when it is requested and acts only while it is
 * unchanged, so a person who has moved meanwhile, by D-pad, touch or otherwise, keeps the focus they chose. Main thread
 * only; never saved. A plain field: it is read at checks, never observed by composition.
 */
internal class InputTurn {
    var value = 0L
        private set
    private var focused = false
    fun bump() { value++ }
    fun focus(has: Boolean) { if (has && !focused) value++; focused = has }
}

/** Counts explicit input on this surface into [turn] (260 C3): observed in the Initial pass and never consumed. */
internal fun Modifier.countsInput(turn: InputTurn): Modifier = this
    .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) turn.bump(); false }
    .pointerInput(turn) { awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); turn.bump() } } }
    .onFocusChanged { turn.focus(it.hasFocus) }

/** True while a screen reader explores by touch: it owns where the person is, so no focus is moved for them. */
internal fun screenReaderNavigating(context: Context): Boolean =
    (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)
        ?.let { it.isEnabled && it.isTouchExplorationEnabled } == true

private enum class ReturnStep { WAIT, READY, LOST }

/**
 * One bounded focus return to [target] (260 C3), shared by the game view's Play with action and the card a sheet was
 * opened from. [owns] is every owner of the request read live (the request itself, the started page, no modal or inner
 * dialog, the exact authority, owner and origin); it and the unchanged [turn] since [since] must hold throughout, and
 * any failure ends the request at once. It waits only for the surface's own [window] focus; once owned, a stop or a lost
 * window ends it rather than being waited through. Then [bringIntoView] (for a card scrolled away), a wait for the
 * actual laid-out origin ([placed]), one frame, and a recheck of every owner, the window, [host]'s actual window focus
 * and no screen-reader exploration; only then is focus moved. Nothing opens or reopens; the time limit moves nothing.
 */
internal suspend fun returnFocus(target: FocusRequester, turn: InputTurn, since: Long, window: WindowInfo, host: View,
    owns: () -> Boolean, placed: () -> Boolean, bringIntoView: suspend () -> Unit = {}) {
    fun live(): Boolean = owns() && turn.value == since
    withTimeoutOrNull(FOCUS_RETURN_MS) {
        val owned = snapshotFlow {
            if (!live()) ReturnStep.LOST else if (window.isWindowFocused) ReturnStep.READY else ReturnStep.WAIT
        }.first { it != ReturnStep.WAIT }
        if (owned == ReturnStep.LOST || !host.hasWindowFocus()) return@withTimeoutOrNull
        bringIntoView()
        val laid = snapshotFlow {
            if (!live() || !window.isWindowFocused) ReturnStep.LOST else if (placed()) ReturnStep.READY else ReturnStep.WAIT
        }.first { it != ReturnStep.WAIT }
        if (laid == ReturnStep.LOST) return@withTimeoutOrNull
        withFrameNanos { }
        if (live() && window.isWindowFocused && host.hasWindowFocus() && placed() && !screenReaderNavigating(host.context)) {
            focusIfPossible(target)
        }
    }
}

/** How long a focus return may wait for its surface to own input and its origin to be laid out; then it moves nothing. */
private const val FOCUS_RETURN_MS = 2_000L

/** The viewport height, at the default text size, below which the sheet's title scrolls instead of staying pinned. */
internal val PINNED_TITLE_ROOM = 240.dp

/** The raw keys that dismiss a Library dialog (Back, the controller's B, Escape) before the shared policy translates them. */
private val BACK_KEYS = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE)

/** An owned compact button's label scale: the frozen Action's compact text (16 sp at the default theme's 15 sp caption). */
private const val OWNED_COMPACT_TEXT = 16f / 15f

/** An owned row's resting tint over the surface, as the game view's own tabs and checkboxes use. */
private const val ROW_TINT = 0.06f
