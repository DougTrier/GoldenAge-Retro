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
import android.view.ViewTreeObserver
import android.view.Window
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The rendering a Back press on a Library dialog window went down on, for its dismissal only (260 C4). The window's own
 * input callback ([LibraryDialogInput]) records the [rendering] at an unrepeated Back, B or Escape key-down before it
 * is dispatched and forgets it after the release was dispatched; Android's dialog turns that release into the dismissal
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
 * game view's occurrence or a manual reader's. Remembered per control keyed on the occurrence, so a replaced
 * occurrence is a new holder: the old one's key arm is dropped and its pointer gesture (keyed on the holder) is
 * cancelled, and an old release can never activate the new control.
 */
internal class OwnedPress(occurrence: Any) {
    /**
     * The occurrence this control acts for, from its latest composition (INV-426).
     */
    var occurrence: Any = occurrence
        internal set
    private var arm: KeyArm? = null
    var action: (Any) -> Unit = {}
    private var alive = true
    var host: View? = null
    /** Window-ownership predicate; defaults to this host window's focus, overridable for cross-display leases. */
    var inFront: () -> Boolean = { host?.hasWindowFocus() == true }
    var generation: Any = Any()
        private set

    fun retire() { arm = null; generation = Any() }
    fun close() { alive = false; host = null; retire() }

    /** Retirement cannot be reversed by focus returning; callers also check the rendered occurrence. */
    fun act(owner: Any = generation) {
        if (alive && owner === generation && inFront()) action(occurrence)
    }

    /** Handles a confirm key on this control, acting for [occurrence] on a matching uncancelled release. */
    fun key(event: KeyEvent): Boolean = acceptedKey(event, CONFIRM_KEYS)

    /** Help's explicit Back delivery uses the same owned release policy without translating its physical key. */
    fun backKey(event: KeyEvent): Boolean = acceptedKey(event, BACK_KEYS)

    private fun acceptedKey(event: KeyEvent, accepted: Set<Int>): Boolean {
        if (event.keyCode !in accepted) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> arm = if (
                alive && inFront() && event.repeatCount == 0 &&
                event.flags and KeyEvent.FLAG_CANCELED == 0
            ) KeyArm(event.deviceId, event.source, event.downTime, event.keyCode, generation) else null
            KeyEvent.ACTION_UP -> {
                val armed = arm
                arm = null
                if (armed != null && armed.device == event.deviceId && armed.source == event.source &&
                    armed.downTime == event.downTime && armed.code == event.keyCode &&
                    event.flags and KeyEvent.FLAG_CANCELED == 0
                ) act(armed.generation)
            }
        }
        return true
    }
}

private class KeyArm(val device: Int, val source: Int, val downTime: Long, val code: Int, val generation: Any)

/** The keys that confirm a focused control, as Compose's own click keys plus the controller's A. */
private val CONFIRM_KEYS = setOf(
    KeyEvent.KEYCODE_DPAD_CENTER,
    KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_NUMPAD_ENTER,
    KeyEvent.KEYCODE_SPACE,
    KeyEvent.KEYCODE_BUTTON_A,
)

/**
 * The press holder of one control for [occurrence], with [onPress] as its current action; a new occurrence is a new
 * holder (260 C4).
 */
@Composable
internal fun rememberOwnedPress(occurrence: Any, onPress: (Any) -> Unit): OwnedPress =
    rememberOwnedPress(occurrence, inFront = null, onPress = onPress)

@Composable
internal fun rememberOwnedPress(
    occurrence: Any,
    inFront: (() -> Boolean)? = null,
    onPress: (Any) -> Unit,
): OwnedPress {
    val host = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current as? MainActivity
    val press = remember(occurrence, host, lifecycle, activity) { OwnedPress(occurrence) }
    SideEffect {
        press.action = onPress
        press.occurrence = occurrence
        press.inFront = inFront ?: { press.host?.hasWindowFocus() == true }
    }
    DisposableEffect(press, activity) {
        press.host = host
        val canceled: () -> Unit = { press.retire() }
        activity?.canceledPresses?.add(canceled)
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it && !press.inFront()) press.retire() }
        val state = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) press.retire()
        }
        host.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(state)
        onDispose {
            press.close()
            activity?.canceledPresses?.remove(canceled)
            if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(state)
        }
    }
    return press
}

/**
 * Makes this a focusable control whose every activation carries [press]'s exact occurrence (260 C4).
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

/** How long a press on a chooser waits for its window to come to the front (INV-844). */
internal const val FRONT_SETTLE_MS = 500L

/**
 * Runs [act] for a press on [host]'s window once that window is in front (INV-844): at once when it has window focus,
 * else as soon as focus arrives within [FRONT_SETTLE_MS], and only if [current] still holds then.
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
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(this)
            done.resume(Unit)
        }
    }
    view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
    done.invokeOnCancellation {
        view.post {
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
    }
    if (view.hasWindowFocus()) listener.onWindowFocusChanged(true)
}

/** A themed button whose press is owned by [occurrence] (260 C4). */
@Composable
internal fun OwnedAction(
    label: String,
    theme: Theme,
    occurrence: Any,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    compact: Boolean = false,
    description: String? = null,
    fill: Boolean = false,
    inFront: (() -> Boolean)? = null,
    onPress: (Any) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val host = LocalView.current
    val press = rememberOwnedPress(occurrence, inFront = inFront) { token ->
        HapticFeedbackEngine.emit(host, host.context, HapticCue.BUTTON_CLICK)
        onPress(token)
    }
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val edge = theme.ink(if (focused) ColorRole.FOCUS else ColorRole.ACCENT)
    val touch = theme.metric(MetricRole.ACTION).dp
    Box(
        modifier.defaultMinSize(minWidth = touch, minHeight = touch)
            .onFocusChanged { focused = it.isFocused }
            .ownedPress(press, Role.Button)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        // [fill]: the face takes the whole cell, so a grid of actions has one width and height (INV-813).
        val inset = if (fill && compact) {
            ((touch - theme.metric(MetricRole.COMPACT).dp) / 2).coerceAtLeast(0.dp)
        } else 0.dp
        Box(
            Modifier.then(if (fill) Modifier.fillMaxSize().padding(vertical = inset) else Modifier)
                .defaultMinSize(
                    minWidth = if (compact) theme.metric(MetricRole.COMPACT).dp else touch,
                    minHeight = if (compact) theme.metric(MetricRole.COMPACT).dp else touch,
                )
                .then(if (primary) Modifier.background(edge, shape) else Modifier)
                .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
                .padding(horizontal = (theme.metric(MetricRole.GAP) * if (compact) 0.875f else 1.25f).dp),
            contentAlignment = Alignment.Center,
        ) {
            Copy(
                label, theme,
                size = if (compact) MetricRole.CAPTION else MetricRole.BODY,
                color = if (primary) ColorRole.BACKGROUND else if (focused) ColorRole.FOCUS else ColorRole.TEXT,
                weight = if (primary) 600 else null,
                scale = if (compact) OWNED_COMPACT_TEXT else 1f,
            )
        }
    }
}

/** A themed full-width row whose press is owned by [occurrence] (260 C4). */
@Composable
internal fun OwnedRow(
    theme: Theme,
    occurrence: Any,
    onPress: ((Any) -> Unit)?,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onPress ?: {})
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    Row(
        modifier.fillMaxWidth().heightIn(min = theme.metric(MetricRole.ACTION).dp)
            .background(theme.ink(if (primary) ColorRole.ACCENT else ColorRole.TEXT).copy(alpha = ROW_TINT), shape)
            .border(
                theme.metric(MetricRole.OUTLINE).dp,
                if (focused) theme.ink(ColorRole.FOCUS) else Color.Transparent,
                shape,
            )
            .onFocusChanged { focused = it.isFocused }
            .then(if (onPress != null) Modifier.ownedPress(press, Role.Button) else Modifier)
            .padding(horizontal = theme.metric(MetricRole.GAP).dp, vertical = theme.tight()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        content = content,
    )
}

/** Routes a Library dialog window's controller/Back presses through MainActivity's shared press policy (260 C4). */
/** Marker for a dialog window callback that already routes through [MainActivity.dispatchControllerInput]. */
internal interface LibraryDialogKeyCallback : Window.Callback

@Composable
internal fun LibraryDialogInput(press: DialogPress? = null, onInputLost: (() -> Unit)? = null) {
    RoutedLibraryDialogInput(press, onInputLost, null)
}

@Composable
internal fun RoutedLibraryDialogInput(press: DialogPress?, onInputLost: (() -> Unit)?, localY: ((KeyEvent) -> Unit)?) {
    val yHandler by rememberUpdatedState(localY)
    val activity = LocalActivity.current as? MainActivity
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val lost by rememberUpdatedState(onInputLost)
    DisposableEffect(activity, window, press) {
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { has ->
            if (!has) { press?.ended(); lost?.invoke() }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        val previous = window?.callback
        val installed = if (window != null && previous != null && (activity != null || press != null)) {
            object : LibraryDialogKeyCallback, Window.Callback by previous {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    val back = event.keyCode in BACK_KEYS
                    if (back && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) press?.began()
                    try {
                        return if (activity != null) activity.dispatchControllerInput(event) {
                            if (window.callback !== this) return@dispatchControllerInput true
                        val handler = yHandler
                        if (it.keyCode == KeyEvent.KEYCODE_BUTTON_Y && handler != null) {
                            handler(it)
                            return@dispatchControllerInput true
                        }
                        val handled = previous.dispatchKeyEvent(it)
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

/** Explicit input counter on one surface (260 C3): prevents stale focus returns after user input. */
internal class InputTurn {
    var value by mutableLongStateOf(0L)
        private set
    private var focused = false
    fun bump() { value++ }
    fun focus(has: Boolean) { if (has && !focused) value++; focused = has }
}

/** Counts explicit input on this surface into [turn] (260 C3): observed in the Initial pass and never consumed. */
internal fun Modifier.countsInput(turn: InputTurn): Modifier = this
    .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) turn.bump(); false }
    .pointerInput(turn) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); turn.bump() } }
    }
    .onFocusChanged { turn.focus(it.hasFocus) }

/** True while a screen reader explores by touch: it owns where the person is, so no focus is moved for them. */
internal fun screenReaderNavigating(context: Context): Boolean =
    (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)
        ?.let { it.isEnabled && it.isTouchExplorationEnabled } == true

private enum class ReturnStep { WAIT, READY, LOST }

/** One bounded focus return to [target] (260 C3), shared by game view actions and card sheets. */
internal suspend fun returnFocus(
    target: FocusRequester,
    turn: InputTurn,
    since: Long,
    window: WindowInfo,
    host: View,
    owns: () -> Boolean,
    placed: () -> Boolean,
    bringIntoView: suspend () -> Unit = {},
) {
    fun live(): Boolean = owns() && turn.value == since
    withTimeoutOrNull(FOCUS_RETURN_MS) {
        val owned = snapshotFlow {
            if (!live()) ReturnStep.LOST else if (window.isWindowFocused) ReturnStep.READY else ReturnStep.WAIT
        }.first { it != ReturnStep.WAIT }
        if (owned == ReturnStep.LOST || !host.hasWindowFocus()) return@withTimeoutOrNull
        bringIntoView()
        val laid = snapshotFlow {
            if (!live() || !window.isWindowFocused) ReturnStep.LOST
            else if (placed()) ReturnStep.READY else ReturnStep.WAIT
        }.first { it != ReturnStep.WAIT }
        if (laid == ReturnStep.LOST) return@withTimeoutOrNull
        withFrameNanos { }
        if (live() && window.isWindowFocused && host.hasWindowFocus() && placed() &&
            !screenReaderNavigating(host.context)
        ) {
            focusIfPossible(target)
        }
    }
}

private const val FOCUS_RETURN_MS = 2_000L

/** The viewport height, at the default text size, below which the sheet's title scrolls instead of staying pinned. */
internal val PINNED_TITLE_ROOM = 240.dp

private val BACK_KEYS = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE)
private const val OWNED_COMPACT_TEXT = 16f / 15f
private const val ROW_TINT = 0.06f
