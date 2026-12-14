/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * A text field on a controller-first launcher opens the on-screen keyboard only when the person asks for it (INV-307): A or
 * the D-pad's centre on the field, or a touch. Focus arriving by itself — at start, or while moving with the D-pad — lands
 * on the field's box, which shows the text but does not type, so no keyboard opens. Found on the Odin and the Flip 2
 * (2026-09-29): the Library's search took focus as Goldenage opened and the keyboard came up over the page and stayed on the
 * next tab, pushing its top off the screen. (Compose's `showKeyboardOnFocus = false` did not stop a D-pad focus opening it.)
 *
 * Put [keyboardHost] on the box around the field and [keyboardField] on the text field itself.
 */
class KeyboardOnRequest internal constructor(internal val requester: FocusRequester, internal val box: FocusRequester) {
    /** Whether the person asked to type: only then can the text field take focus. */
    var typing by mutableStateOf(false)
        internal set

    internal var hadFocus = false

    /** Puts the on-screen keyboard away; set by [rememberKeyboardOnRequest]. */
    internal var hide: () -> Unit = {}

    /** Ends typing at the person's request: the keyboard goes and focus returns to the field's box (INV-911). */
    internal fun endTyping() {
        typing = false
        hide()
        runCatching { box.requestFocus() }
    }
}

/** The field's box: focusable by the D-pad, and A, the centre or a touch starts typing (INV-307). */
fun Modifier.keyboardHost(entry: KeyboardOnRequest): Modifier = this
    .focusRequester(entry.box)
    .focusProperties { canFocus = !entry.typing }
    .onKeyEvent { e ->
        if (!entry.typing && e.type == KeyEventType.KeyDown && (e.key == Key.ButtonA || e.key == Key.DirectionCenter || e.key == Key.Enter)) {
            entry.typing = true; true
        } else false
    }
    // A touch anywhere on the box, the text included, starts typing: watched before the text field sees it.
    .pointerInput(entry) {
        awaitPointerEventScope {
            while (true) {
                if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) entry.typing = true
            }
        }
    }
    .semantics {
        onClick {
            entry.typing = true
            true
        }
    }
    .focusable()

/** The text field: focusable only while typing; leaving it, or B, ends typing (INV-307, INV-911). */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.keyboardField(entry: KeyboardOnRequest): Modifier = this
    .focusRequester(entry.requester)
    .focusProperties { canFocus = entry.typing }
    // B ends typing before the on-screen keyboard sees it (INV-911). The keyboard gets every key first, and on the Thor
    // Gboard's full-screen keyboard kept B, so Android never made its Back fallback and a controller could not leave
    // the field (November 8, 2026). The press and its release are both kept here; typing ends on the release.
    .onInterceptKeyBeforeSoftKeyboard { e ->
        if (e.key != Key.ButtonB || !entry.typing) false
        else { if (e.type == KeyEventType.KeyUp) entry.endTyping(); true }
    }
    // Typing ends only when the field had focus and then lost it, never on the focus system's first look at it.
    .onFocusChanged { if (it.isFocused) entry.hadFocus = true else if (entry.hadFocus) { entry.hadFocus = false; entry.typing = false } }

/**
 * Whether the on-screen keyboard is shown, read from the window's own insets on each layout pass (INV-557). Compose's
 * `WindowInsets.ime` reads 0 on these devices: Goldenage is not drawn edge to edge, so the window's frame consumes the
 * keyboard's inset (found on the Odin, October 14, 2026, when the BBS header never stepped aside).
 */
@Composable
fun rememberKeyboardShown(): Boolean {
    val view = LocalView.current
    val typewriter = com.goldenageretro.launcher.typewriter.LocalTypewriterController.current
    var shown by remember { mutableStateOf(false) }
    DisposableEffect(view) {
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            shown = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        listener.onGlobalLayout()
        view.viewTreeObserver.addOnGlobalLayoutListener(listener)
        onDispose { view.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
    }
    return shown || (typewriter != null && typewriter.active && !typewriter.hostedOnSecondary)
}

/**
 * Puts the on-screen keyboard away for this window (INV-845). A typed "go to" that opens another page ends the typing
 * that found it: the field it was typed in is gone, but Android kept the keyboard up, and the BBS, which steps its header
 * aside for the keyboard (INV-556), then opened with no tabs (QA-01.08, 2026-11-06).
 */
fun putKeyboardAway(view: android.view.View) {
    view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        ?.hideSoftInputFromWindow(view.windowToken, 0)
}

/** One field's keyboard-on-request state; typing starts by focusing the field and opening the keyboard. */
@Composable
fun rememberKeyboardOnRequest(): KeyboardOnRequest {
    val requester = remember { FocusRequester() }
    val box = remember { FocusRequester() }
    val state = remember { KeyboardOnRequest(requester, box) }
    val keyboard = LocalSoftwareKeyboardController.current
    val typewriter = com.goldenageretro.launcher.typewriter.LocalTypewriterController.current
    SideEffect {
        state.hide = {
            keyboard?.hide()
            if (typewriter != null && typewriter.active) typewriter.dismiss()
        }
    }
    LaunchedEffect(state.typing, typewriter) {
        if (state.typing) {
            typewriter?.registerDismissHook(state) { restoreHostFocus ->
                state.typing = false
                if (restoreHostFocus) runCatching { box.requestFocus() }
            }
            runCatching { requester.requestFocus() }
            keyboard?.show()
        } else {
            typewriter?.unregisterDismissHook(state)
        }
    }
    DisposableEffect(typewriter, state) {
        onDispose { typewriter?.unregisterDismissHook(state) }
    }
    // The keyboard put away (Back, or the keyboard's own close) ends typing and hands focus back to the box, so the D-pad
    // moves on instead of only moving the cursor (found on the Flip 2, 2026-09-29).
    val view = LocalView.current
    // Watched on the window's own layout pass, which runs whenever the keyboard shows or goes (not on a timer).
    DisposableEffect(view) {
        // A hide is believed only once it lasts (issue 1041, INV-607): while the keyboard is still appearing, Android 17
        // reports one layout pass with it hidden, and ending typing on that pass took focus away and closed it for real.
        val hides = ImeHideFilter(IME_HIDE_SETTLE_MS)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        fun up() = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        val confirm = Runnable {
            if (hides.dismissNow(state.typing, up(), android.os.SystemClock.uptimeMillis())) {
                state.typing = false
                runCatching { box.requestFocus() }
            }
        }
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            handler.removeCallbacks(confirm)
            if (hides.observe(state.typing, up(), android.os.SystemClock.uptimeMillis())) handler.postDelayed(confirm, IME_HIDE_SETTLE_MS)
        }
        view.viewTreeObserver.addOnGlobalLayoutListener(listener)
        onDispose {
            handler.removeCallbacks(confirm)
            view.viewTreeObserver.removeOnGlobalLayoutListener(listener)
        }
    }
    return state
}

private const val IME_HIDE_SETTLE_MS = 250L

/**
 * Whether the keyboard was really put away while typing (issue 1041, INV-607): only after it was seen up, and only once
 * it has stayed hidden for [settleMs]. A hidden layout pass that the keyboard's own showing reports is followed by it
 * up again within that time, and never ends typing.
 */
internal class ImeHideFilter(private val settleMs: Long) {
    private var wasUp = false
    private var hiddenSince: Long? = null

    /** One layout pass. True when a hide began and must be confirmed [settleMs] later. */
    fun observe(typing: Boolean, up: Boolean, now: Long): Boolean {
        if (!typing) { wasUp = false; hiddenSince = null; return false }
        if (up) { wasUp = true; hiddenSince = null; return false }
        if (!wasUp) return false
        if (hiddenSince == null) hiddenSince = now
        return true
    }

    /** Whether typing ends now: still typing, seen up before, hidden since at least [settleMs] ago and still hidden. */
    fun dismissNow(typing: Boolean, up: Boolean, now: Long): Boolean {
        val since = hiddenSince
        if (!typing || up || !wasUp || since == null || now - since < settleMs) return false
        wasUp = false
        hiddenSince = null
        return true
    }
}
