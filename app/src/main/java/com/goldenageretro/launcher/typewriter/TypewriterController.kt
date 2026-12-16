/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/** Bounded presentation event for a swinging steel typebar arm. */
internal data class TypebarStrike(
    val id: Long,
    val basketSlot: Float,
    val startedAtMs: Long,
)

/**
 * Pure detector for sensitive / password fields that MUST bypass the mechanical typewriter
 * and delegate straight to Android's system IME (INV-921).
 */
internal fun isSensitiveEditorInput(inputType: Int): Boolean {
    val klass = inputType and InputType.TYPE_MASK_CLASS
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (klass) {
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

/**
 * Authoritative session coordinator for the GoldenAge Retro Mechanical Typewriter Keyboard.
 *
 * Critical architectural invariant:
 * Text mutations commit synchronously into [activeInputConnection] BEFORE any animation,
 * sound, or haptic feedback runs. Presentation queues are strictly bounded ([MAX_ACTIVE_STRIKES]).
 */
@Stable
internal class TypewriterController(
    private val context: Context,
    private val onRequestVoice: (() -> Unit)? = null,
) : AutoCloseable {

    private var audio: TypewriterAudioEngine? = null
    private var nextStrikeId = 1L
    private var lastShiftTapMs = 0L

    @Volatile private var activeInputConnection: InputConnection? = null
    @Volatile private var pendingFallbackSwitch: CompletableDeferred<Unit>? = null
    @Volatile private var dismissHookOwner: Any? = null
    @Volatile private var onSessionDismissed: ((restoreHostFocus: Boolean) -> Unit)? = null
    @Volatile private var onDismissFallback: (() -> Unit)? = null
    private val nextSessionCounter = java.util.concurrent.atomic.AtomicLong(1L)

    /** Monotonic token identifying the currently bound text-input session (prevents stale teardown/repeat). */
    @Volatile var activeSessionId: Long = 0L
        private set

    /** Ordered stack of mounted [TypewriterDialogHost] tokens so only the topmost dialog renders the overlay. */
    private val dialogHostStack = mutableStateListOf<Any>()

    val dialogHostCount: Int get() = dialogHostStack.size

    fun enterDialogHost(token: Any = Any()) {
        if (token !in dialogHostStack) dialogHostStack.add(token)
    }

    fun exitDialogHost(token: Any) {
        dialogHostStack.remove(token)
    }

    fun isTopDialogHost(token: Any?): Boolean = token != null && dialogHostStack.lastOrNull() === token

    /** Tracks whether [paperText]/[paperCursor] came from full [InputConnection.getExtractedText] vs a ±256 window. */
    @Volatile private var hasExactExtractedText = false

    /** Tracks active gamepad press ownership `(deviceId, sessionId, keyCode)` so canceled/unplugged keys never fire. */
    private val pressTracker = TypewriterPressTracker()

    /** Current rendered key rows published by the active surface for exact D-pad navigation. */
    @Volatile var currentRows: List<List<TypewriterKeySpec>> = emptyList()

    /** True whenever the custom typewriter is actively intercepting a non-sensitive text field. */
    var active by mutableStateOf(false)
        private set

    /** True while the typewriter is routed to the secondary display rather than the primary overlay. */
    var hostedOnSecondary by mutableStateOf(false)

    /** Live mirrored paper preview text read directly from the authoritative InputConnection. */
    var paperText by mutableStateOf("")
        private set

    /** Live cursor index inside [paperText]. */
    var paperCursor by mutableIntStateOf(0)
        private set

    /** Live selection start/end inside [paperText]. */
    var selectionStart by mutableIntStateOf(0)
        private set
    var selectionEnd by mutableIntStateOf(0)
        private set

    var imeOptions by mutableIntStateOf(EditorInfo.IME_ACTION_SEARCH)
        private set

    var multiline by mutableStateOf(false)
        private set

    var layer by mutableStateOf(TypewriterLayer.ALPHA)
        private set

    var shiftState by mutableStateOf(TypewriterShiftState.OFF)
        private set

    var editToolsOpen by mutableStateOf(false)
        private set

    /** Currently depressed key ID for visual depression state. */
    var pressedKeyId by mutableStateOf<String?>(null)

    /** Controller D-pad cursor coordinates (row, col) when navigating keys with a gamepad. */
    var focusRow by mutableIntStateOf(1)
    var focusCol by mutableIntStateOf(4)
    var controllerFocusActive by mutableStateOf(false)

    /** Bounded list of active swinging steel typebars (at most [MAX_ACTIVE_STRIKES]). */
    val activeStrikes = mutableStateListOf<TypebarStrike>()

    /** Monotonic timestamps driving non-blocking ribbon lift, carriage return, and bell animations. */
    var lastStrikeAtMs by mutableLongStateOf(0L)
        private set
    var lastCarriageReturnAtMs by mutableLongStateOf(0L)
        private set
    var lastBellAtMs by mutableLongStateOf(0L)
        private set

    /** True when user tapped "USE ANDROID KEYBOARD" for the active input session. */
    @Volatile private var sessionUsesAndroidFallback = false

    val voiceAvailable: Boolean get() = onRequestVoice != null

    private fun ensureAudio(): TypewriterAudioEngine {
        return audio ?: TypewriterAudioEngine(context).also { audio = it }
    }

    /**
     * Intercepts a Compose `BasicTextField` platform text-input session.
     * Sensitive fields, disabled typewriter mode, or user-chosen Android fallback pass cleanly
     * through to [nextHandler] with zero interference.
     */
    suspend fun handlePlatformSession(
        request: PlatformTextInputMethodRequest,
        nextHandler: PlatformTextInputSession,
    ): Nothing {
        val cfg = TypewriterSettingsStore.config(context)
        if (!cfg.typewriterEnabled || sessionUsesAndroidFallback) {
            // Consume one-shot fallback immediately so another field focused before this session closes isn't hijacked.
            if (sessionUsesAndroidFallback) sessionUsesAndroidFallback = false
            nextHandler.startInputMethod(request)
        }
        val editorInfo = EditorInfo()
        val ic = request.createInputConnection(editorInfo)

        if (isSensitiveEditorInput(editorInfo.inputType)) {
            runCatching { ic.closeConnection() }
            nextHandler.startInputMethod(request)
        }

        val sessionId = nextSessionCounter.getAndIncrement()
        val fallbackSignal = CompletableDeferred<Unit>()
        openSession(sessionId, ic, editorInfo, fallbackSignal, cfg)
        val switchedToAndroid = try {
            fallbackSignal.await()
            true
        } finally {
            closeSessionInternal(expectedSessionId = sessionId, playSound = !sessionUsesAndroidFallback)
        }

        if (switchedToAndroid) {
            sessionUsesAndroidFallback = false
            nextHandler.startInputMethod(request)
        }
        awaitCancellation()
    }

    private fun openSession(
        sessionId: Long,
        ic: InputConnection,
        editorInfo: EditorInfo,
        fallbackSignal: CompletableDeferred<Unit>,
        cfg: TypewriterConfig,
    ) {
        activeSessionId = sessionId
        activeInputConnection = ic
        pendingFallbackSwitch = fallbackSignal
        imeOptions = editorInfo.imeOptions
        multiline = (editorInfo.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        layer = TypewriterLayer.ALPHA
        shiftState = TypewriterShiftState.OFF
        editToolsOpen = false
        controllerFocusActive = false
        activeStrikes.clear()
        pressTracker.clearAll()
        syncPaperFromConnection()
        active = true
        playSound(TypewriterSoundEvent.OPEN, cfg)
    }

    private fun closeSessionInternal(expectedSessionId: Long? = null, playSound: Boolean) {
        if (expectedSessionId != null && activeSessionId != expectedSessionId) return
        val wasActive = active
        activeSessionId = 0L
        activeInputConnection = null
        pendingFallbackSwitch = null
        pressTracker.clearAll()
        hasExactExtractedText = false
        active = false
        pressedKeyId = null
        paperText = ""
        paperCursor = 0
        selectionStart = 0
        selectionEnd = 0
        activeStrikes.clear()
        if (wasActive && playSound) {
            audio?.play(TypewriterSoundEvent.CLOSE, TypewriterSettingsStore.config(context))
        }
    }

    /** Switches cleanly to Android's system IME while preserving text, cursor, selection, and focus. */
    fun switchToAndroidKeyboard() {
        // Guard against rapid second tap during exit animation killing the newly handed-off system IME (DEEPSEEK-030).
        if (!active || sessionUsesAndroidFallback) return
        val signal = pendingFallbackSwitch ?: return
        if (signal.isCompleted) return
        sessionUsesAndroidFallback = true
        signal.complete(Unit)
    }

    /** Dismisses the custom typewriter cleanly and notifies any active host callback. */
    fun dismiss(
        restoreHostFocus: Boolean = true,
        playSound: Boolean = true,
        expectedSessionId: Long? = null,
    ) {
        if (expectedSessionId != null && activeSessionId != expectedSessionId) return
        val cb = onSessionDismissed
        closeSessionInternal(expectedSessionId = expectedSessionId, playSound = playSound)
        if (cb != null) {
            cb.invoke(restoreHostFocus)
            // When restoreHostFocus == false (e.g. ON_STOP / Submit), also clear focus so the BasicTextField
            // session doesn't stay parked without any keyboard on resume (CLAUDE-014).
            if (!restoreHostFocus) onDismissFallback?.invoke()
        } else {
            onDismissFallback?.invoke()
        }
    }

    fun registerDismissHook(owner: Any, hook: (restoreHostFocus: Boolean) -> Unit) {
        dismissHookOwner = owner
        onSessionDismissed = hook
    }

    fun unregisterDismissHook(owner: Any) {
        if (dismissHookOwner === owner) {
            dismissHookOwner = null
            onSessionDismissed = null
        }
    }

    fun registerDismissFallback(fallback: (() -> Unit)?) {
        onDismissFallback = fallback
    }

    /** Authoritative key press execution: commits text first, then fires async visual/audio/haptic cues. */
    fun pressKey(spec: TypewriterKeySpec, view: View?) {
        val cfg = TypewriterSettingsStore.config(context)
        val ic = activeInputConnection
        val now = SystemClock.uptimeMillis()

        // 1. Authoritative text/control mutation (synchronous, zero animation blocking)
        when (val action = spec.action) {
            is TypewriterKeyAction.Text -> {
                ic?.commitText(action.value, 1)
                shiftState = TypewriterLayouts.nextShiftAfterCharacter(shiftState)
                syncPaperFromConnection()
                fireMechanicalStrike(spec.basketSlot, now, cfg)
                playSound(TypewriterSoundEvent.CHAR_IMPACT, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_KEY, cfg)
                checkMarginBell(now, cfg, view)
            }
            TypewriterKeyAction.Space -> {
                ic?.commitText(" ", 1)
                syncPaperFromConnection()
                lastStrikeAtMs = now
                playSound(TypewriterSoundEvent.SPACEBAR, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_SPACE, cfg)
                checkMarginBell(now, cfg, view)
            }
            TypewriterKeyAction.Backspace -> {
                if (ic != null) {
                    syncPaperFromConnection()
                    val hasSelection = hasLiveSelection(ic)
                    if (hasSelection) {
                        ic.commitText("", 1)
                    } else {
                        deleteCodePointBefore(ic)
                    }
                }
                syncPaperFromConnection()
                playSound(TypewriterSoundEvent.BACKSPACE, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_BACKSPACE, cfg)
            }
            TypewriterKeyAction.ForwardDelete -> {
                if (ic != null) {
                    syncPaperFromConnection()
                    val hasSelection = hasLiveSelection(ic)
                    if (hasSelection) {
                        ic.commitText("", 1)
                    } else {
                        deleteCodePointAfter(ic)
                    }
                }
                syncPaperFromConnection()
                playSound(TypewriterSoundEvent.BACKSPACE, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_BACKSPACE, cfg)
            }
            TypewriterKeyAction.Shift -> {
                val doubleTap = (now - lastShiftTapMs) in 1L..DOUBLE_TAP_MS && shiftState == TypewriterShiftState.SHIFT_ONCE
                lastShiftTapMs = now
                shiftState = TypewriterLayouts.nextShiftOnTap(shiftState, doubleTap)
                playSound(
                    if (shiftState == TypewriterShiftState.CAPS_LOCK) TypewriterSoundEvent.CAPS_LOCK else TypewriterSoundEvent.SHIFT,
                    cfg,
                )
                pulseHaptic(view, HapticCue.TYPEWRITER_KEY, cfg)
            }
            TypewriterKeyAction.CapsLock -> {
                shiftState = if (shiftState == TypewriterShiftState.CAPS_LOCK) TypewriterShiftState.OFF else TypewriterShiftState.CAPS_LOCK
                playSound(TypewriterSoundEvent.CAPS_LOCK, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_KEY, cfg)
            }
            TypewriterKeyAction.PrimarySubmit -> {
                triggerCarriageReturn(ic, now, cfg, view)
            }
            is TypewriterKeyAction.SwitchLayer -> {
                layer = action.target
                playSound(TypewriterSoundEvent.SHIFT, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_KEY, cfg)
            }
            TypewriterKeyAction.CursorLeft -> {
                moveCursor(ic, -1)
                playSound(TypewriterSoundEvent.KEY_RELEASE, cfg)
                pulseHaptic(view, HapticCue.DPAD_NAV, cfg)
            }
            TypewriterKeyAction.CursorRight -> {
                moveCursor(ic, +1)
                playSound(TypewriterSoundEvent.KEY_RELEASE, cfg)
                pulseHaptic(view, HapticCue.DPAD_NAV, cfg)
            }
            TypewriterKeyAction.ToggleEditTools -> {
                editToolsOpen = !editToolsOpen
                playSound(TypewriterSoundEvent.SHIFT, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_KEY, cfg)
            }
            TypewriterKeyAction.SelectAll -> {
                ic?.performContextMenuAction(android.R.id.selectAll)
                syncPaperFromConnection()
                playSound(TypewriterSoundEvent.KEY_RELEASE, cfg)
            }
            TypewriterKeyAction.Copy -> {
                copyFromConnection(ic)
                playSound(TypewriterSoundEvent.KEY_RELEASE, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_KEY, cfg)
            }
            TypewriterKeyAction.Cut -> {
                syncPaperFromConnection()
                val hadSelection = hasLiveSelection(ic)
                if (hadSelection && copyFromConnection(ic)) {
                    ic?.commitText("", 1)
                }
                syncPaperFromConnection()
                playSound(TypewriterSoundEvent.BACKSPACE, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_BACKSPACE, cfg)
            }
            TypewriterKeyAction.Paste -> {
                pasteToConnection(ic)
                syncPaperFromConnection()
                lastStrikeAtMs = now
                playSound(TypewriterSoundEvent.SPACEBAR, cfg)
                pulseHaptic(view, HapticCue.TYPEWRITER_SPACE, cfg)
            }
            TypewriterKeyAction.Voice -> {
                dismiss()
                onRequestVoice?.invoke()
            }
            TypewriterKeyAction.UseAndroidKeyboard -> {
                playSound(TypewriterSoundEvent.CLOSE, cfg)
                switchToAndroidKeyboard()
            }
            TypewriterKeyAction.Dismiss -> {
                pulseHaptic(view, HapticCue.BACK_CANCEL, cfg)
                dismiss()
            }
        }
    }

    private fun triggerCarriageReturn(ic: InputConnection?, now: Long, cfg: TypewriterConfig, view: View?) {
        lastCarriageReturnAtMs = now
        val actionCode = imeOptions and EditorInfo.IME_MASK_ACTION
        val isSearchOrDone = actionCode == EditorInfo.IME_ACTION_SEARCH ||
            actionCode == EditorInfo.IME_ACTION_SEND ||
            actionCode == EditorInfo.IME_ACTION_GO ||
            actionCode == EditorInfo.IME_ACTION_DONE
        if (multiline && !isSearchOrDone) {
            ic?.commitText("\n", 1)
            syncPaperFromConnection()
        } else if (actionCode != EditorInfo.IME_ACTION_NONE && actionCode != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic?.performEditorAction(actionCode)
        } else {
            ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        playSound(TypewriterSoundEvent.CARRIAGE_RETURN, cfg)
        if (cfg.bellEnabled) {
            lastBellAtMs = now
            playSound(TypewriterSoundEvent.BELL, cfg)
            pulseHaptic(view, HapticCue.TYPEWRITER_BELL, cfg)
        } else {
            pulseHaptic(view, HapticCue.TYPEWRITER_RETURN, cfg)
        }
        if (isSearchOrDone) {
            dismiss(restoreHostFocus = false)
        }
    }

    private fun hasLiveSelection(ic: InputConnection?): Boolean {
        if (ic == null) return false
        val liveSelected = runCatching { ic.getSelectedText(0) }.getOrNull()
        if (!liveSelected.isNullOrEmpty()) return true
        return hasExactExtractedText && selectionStart != selectionEnd
    }

    private fun deleteCodePointBefore(ic: InputConnection) {
        val ok = runCatching { ic.deleteSurroundingTextInCodePoints(1, 0) }.getOrDefault(false)
        if (!ok) {
            val units = if (paperCursor > 0 && paperCursor <= paperText.length) {
                Character.charCount(Character.codePointBefore(paperText, paperCursor))
            } else 1
            ic.deleteSurroundingText(units, 0)
        }
    }

    private fun deleteCodePointAfter(ic: InputConnection) {
        val ok = runCatching { ic.deleteSurroundingTextInCodePoints(0, 1) }.getOrDefault(false)
        if (!ok) {
            val units = if (paperCursor in 0 until paperText.length) {
                Character.charCount(Character.codePointAt(paperText, paperCursor))
            } else 1
            ic.deleteSurroundingText(0, units)
        }
    }

    private fun moveCursor(ic: InputConnection?, delta: Int) {
        if (ic == null) return
        syncPaperFromConnection()
        if (!hasExactExtractedText) {
            // Avoid corrupting absolute cursor position when getExtractedText() returned null (ASTRA-IN-04).
            val keyCode = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            syncPaperFromConnection()
            return
        }
        val target = stepCursorCodePoint(paperText, paperCursor, delta)
        ic.setSelection(target, target)
        syncPaperFromConnection()
    }

    private fun copyFromConnection(ic: InputConnection?): Boolean {
        val selected = ic?.getSelectedText(0)?.toString()?.takeIf { it.isNotEmpty() } ?: paperText
        if (selected.isEmpty()) return false
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        return runCatching {
            cm.setPrimaryClip(ClipData.newPlainText("GoldenAge Retro", selected))
            true
        }.getOrDefault(false)
    }

    private fun pasteToConnection(ic: InputConnection?) {
        if (ic == null) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val text = runCatching {
            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull() ?: return
        if (text.isNotEmpty()) {
            ic.commitText(safeTruncateUtf16(text, MAX_PASTE_CHARS), 1)
        }
    }

    /** Refreshes [paperText] and [paperCursor] from the authoritative [InputConnection]. */
    fun syncPaperFromConnection() {
        val ic = activeInputConnection ?: return
        val extracted = runCatching { ic.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
        if (extracted?.text != null) {
            val raw = extracted.text.toString()
            hasExactExtractedText = true
            paperText = raw
            val s = extracted.selectionStart.coerceIn(0, raw.length)
            val e = extracted.selectionEnd.coerceIn(0, raw.length)
            selectionStart = minOf(s, e)
            selectionEnd = maxOf(s, e)
            paperCursor = e
            return
        }
        hasExactExtractedText = false
        val before = runCatching { ic.getTextBeforeCursor(256, 0)?.toString() }.getOrNull().orEmpty()
        val after = runCatching { ic.getTextAfterCursor(256, 0)?.toString() }.getOrNull().orEmpty()
        paperText = before + after
        paperCursor = before.length
        selectionStart = before.length
        selectionEnd = before.length
    }

    private fun fireMechanicalStrike(basketSlot: Float, now: Long, cfg: TypewriterConfig) {
        lastStrikeAtMs = now
        if (!cfg.animationsEnabled) return
        while (activeStrikes.size >= MAX_ACTIVE_STRIKES) {
            activeStrikes.removeAt(0)
        }
        activeStrikes.add(TypebarStrike(nextStrikeId++, basketSlot, now))
    }

    fun pruneExpiredStrikes(nowMs: Long) {
        var i = 0
        while (i < activeStrikes.size) {
            if (nowMs - activeStrikes[i].startedAtMs > STRIKE_LIFETIME_MS) {
                activeStrikes.removeAt(i)
            } else {
                i++
            }
        }
    }

    private fun checkMarginBell(now: Long, cfg: TypewriterConfig, view: View?) {
        if (!cfg.bellEnabled) return
        val currentLineLen = paperText.substringAfterLast('\n').length
        if (currentLineLen > 0 && currentLineLen % MARGIN_BELL_COLUMN == 0 && now - lastBellAtMs > 1200L) {
            lastBellAtMs = now
            playSound(TypewriterSoundEvent.BELL, cfg)
            pulseHaptic(view, HapticCue.TYPEWRITER_BELL, cfg)
        }
    }

    private fun playSound(event: TypewriterSoundEvent, cfg: TypewriterConfig) {
        if (!cfg.soundEnabled || cfg.soundVolume <= 0.01f) return
        ensureAudio().play(event, cfg)
    }

    private fun pulseHaptic(view: View?, cue: HapticCue, cfg: TypewriterConfig) {
        if (!cfg.hapticsEnabled) return
        HapticFeedbackEngine.emitWithIntensity(view, context, cue, cfg.hapticIntensity)
    }

    /**
     * Handles physical hardware gamepad navigation when the typewriter has control focus (`INV-GB-03`).
     * Separates directional navigation presses from discrete confirmation presses and verifies
     * `(deviceId, activeSessionId, keyCode)` before clearing so overlapping D-pad / confirm releases
     * or unrelated controllers never drop a pending character commit.
     */
    fun handleControllerKey(event: KeyEvent, rows: List<List<TypewriterKeySpec>>, view: View?): Boolean {
        if (!active || rows.isEmpty()) return false
        val keyCode = event.keyCode
        val action = event.action
        val deviceId = event.deviceId
        val canceled = event.isCanceled || (event.flags and KeyEvent.FLAG_CANCELED) != 0
        val cfg = TypewriterSettingsStore.config(context)

        if (action == KeyEvent.ACTION_UP) {
            val outcome = pressTracker.onKeyUp(
                deviceId = deviceId,
                sessionId = activeSessionId,
                keyCode = keyCode,
                canceled = canceled,
            )
            if (outcome.clearedActionPress) {
                pressedKeyId = null
            }
            if (!outcome.shouldCommit) {
                return isTypewriterControllerKey(keyCode) || keyCode == KeyEvent.KEYCODE_ESCAPE
            }
            when (keyCode) {
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE -> {
                    dismiss(expectedSessionId = activeSessionId)
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> {
                    controllerFocusActive = true
                    val r = focusRow.coerceIn(0, rows.lastIndex)
                    val c = focusCol.coerceIn(0, rows[r].lastIndex)
                    pressKey(rows[r][c], view)
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_X -> {
                    rows.flatten().firstOrNull { it.action == TypewriterKeyAction.Backspace }
                        ?.let { pressKey(it, view) }
                    return true
                }
                // INV-VOICE-TYPEWRITER-001: Never swallow KEYCODE_BUTTON_Y as Space — Y is reserved for global
                // "Hold Y to talk" Voice Search so holding Y never advances the typewriter carriage!
                KeyEvent.KEYCODE_BUTTON_Y -> return false
                KeyEvent.KEYCODE_BUTTON_L1 -> {
                    rows.flatten().firstOrNull { it.action == TypewriterKeyAction.Shift }?.let { pressKey(it, view) }
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_R1 -> {
                    rows.flatten().firstOrNull { it.action == TypewriterKeyAction.PrimarySubmit }
                        ?.let { pressKey(it, view) }
                    return true
                }
                else -> return isTypewriterControllerKey(keyCode)
            }
        }
        if (action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount > 0) {
            if (!cfg.keyRepeatEnabled) {
                return isTypewriterControllerKey(keyCode) || keyCode == KeyEvent.KEYCODE_ESCAPE
            }
            if (!pressTracker.matchesRepeat(deviceId, activeSessionId, keyCode)) {
                return isTypewriterControllerKey(keyCode) || keyCode == KeyEvent.KEYCODE_ESCAPE
            }
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (event.repeatCount == 0) pressTracker.onKeyDown(deviceId, activeSessionId, keyCode)
                controllerFocusActive = true
                focusRow = (focusRow - 1 + rows.size) % rows.size
                focusCol = focusCol.coerceIn(0, rows[focusRow].lastIndex)
                pulseHaptic(view, HapticCue.DPAD_NAV, cfg)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.repeatCount == 0) pressTracker.onKeyDown(deviceId, activeSessionId, keyCode)
                controllerFocusActive = true
                focusRow = (focusRow + 1) % rows.size
                focusCol = focusCol.coerceIn(0, rows[focusRow].lastIndex)
                pulseHaptic(view, HapticCue.DPAD_NAV, cfg)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event.repeatCount == 0) pressTracker.onKeyDown(deviceId, activeSessionId, keyCode)
                controllerFocusActive = true
                val r = focusRow.coerceIn(0, rows.lastIndex)
                focusRow = r
                focusCol = (focusCol - 1 + rows[r].size) % rows[r].size
                pulseHaptic(view, HapticCue.DPAD_NAV, cfg)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.repeatCount == 0) pressTracker.onKeyDown(deviceId, activeSessionId, keyCode)
                controllerFocusActive = true
                val r = focusRow.coerceIn(0, rows.lastIndex)
                focusRow = r
                focusCol = (focusCol + 1) % rows[r].size
                pulseHaptic(view, HapticCue.DPAD_NAV, cfg)
                return true
            }
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> {
                controllerFocusActive = true
                val r = focusRow.coerceIn(0, rows.lastIndex)
                val c = focusCol.coerceIn(0, rows[r].lastIndex)
                val spec = rows[r][c]
                pressedKeyId = spec.id
                if (event.repeatCount == 0) {
                    pressTracker.onKeyDown(deviceId, activeSessionId, keyCode)
                } else {
                    pressKey(spec, view)
                }
                return true
            }
            KeyEvent.KEYCODE_BUTTON_X -> {
                if (event.repeatCount == 0) {
                    pressTracker.onKeyDown(deviceId, activeSessionId, keyCode)
                } else {
                    rows.flatten().firstOrNull { it.action == TypewriterKeyAction.Backspace }
                        ?.let { pressKey(it, view) }
                }
                return true
            }
            // INV-VOICE-TYPEWRITER-001: Pass KEYCODE_BUTTON_Y straight through to global Hold-Y Voice Search.
            KeyEvent.KEYCODE_BUTTON_Y -> return false
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_ESCAPE -> {
                if (event.repeatCount == 0) {
                    pressTracker.onKeyDown(deviceId, activeSessionId, keyCode)
                }
                return true
            }
            else -> return false
        }
    }

    /** Convenience overload for synthetic callers/tests without an Android [KeyEvent] wrapper. */
    fun handleControllerKey(keyCode: Int, action: Int, rows: List<List<TypewriterKeySpec>>, view: View?): Boolean =
        handleControllerKey(KeyEvent(action, keyCode), rows, view)

    private fun isTypewriterControllerKey(keyCode: Int): Boolean =
        isControllerKeyReservedByTypewriter(keyCode)

    override fun close() {
        closeSessionInternal(playSound = false)
        audio?.close()
        audio = null
    }

    companion object {
        const val MAX_ACTIVE_STRIKES = 4

        /**
         * INV-VOICE-TYPEWRITER-001: Returns true only for controller keys owned by typewriter navigation/editing.
         * `KEYCODE_BUTTON_Y` is explicitly excluded so "Hold Y to talk" Voice Search works even while the
         * mechanical typewriter is open and never advances the carriage with spaces.
         */
        internal fun isControllerKeyReservedByTypewriter(keyCode: Int): Boolean = keyCode in setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1,
        )
        const val STRIKE_LIFETIME_MS = 160L
        private const val DOUBLE_TAP_MS = 380L
        private const val MARGIN_BELL_COLUMN = 26
        private const val MAX_PASTE_CHARS = 2048

        /** Truncates [text] to at most [maxUnits] UTF-16 code units without splitting surrogates. */
        internal fun safeTruncateUtf16(text: String, maxUnits: Int = MAX_PASTE_CHARS): String {
            if (maxUnits <= 0 || text.isEmpty()) return ""
            if (text.length <= maxUnits) return text
            var end = maxUnits
            if (end > 0 && text[end - 1].isHighSurrogate()) end--
            return text.substring(0, end)
        }

        /** Advances or rewinds a UTF-16 cursor by one whole Unicode code point without landing mid-surrogate. */
        internal fun stepCursorCodePoint(text: String, cursor: Int, delta: Int): Int {
            val clamped = cursor.coerceIn(0, text.length)
            return when {
                delta < 0 && clamped > 0 -> {
                    val step = Character.charCount(Character.codePointBefore(text, clamped))
                    (clamped - step).coerceAtLeast(0)
                }
                delta > 0 && clamped < text.length -> {
                    val step = Character.charCount(Character.codePointAt(text, clamped))
                    (clamped + step).coerceAtMost(text.length)
                }
                else -> clamped
            }
        }
    }
}

internal val LocalTypewriterController = staticCompositionLocalOf<TypewriterController?> { null }

/**
 * Wraps [content] with Compose's [InterceptPlatformTextInput] so every supported `BasicTextField`
 * inside [content] seamlessly routes to [controller] (while sensitive fields pass directly to Android IME).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TypewriterTextInputInterceptor(
    controller: TypewriterController,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && controller.active) {
                controller.dismiss(
                    restoreHostFocus = false,
                    playSound = false,
                    expectedSessionId = controller.activeSessionId,
                )
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(controller.active) {
        if (controller.active) {
            TypewriterSprites.preloadEssential(context)
        }
    }
    LaunchedEffect(controller.active, controller.activeStrikes.size) {
        while (controller.active && controller.activeStrikes.isNotEmpty()) {
            delay(32L)
            controller.pruneExpiredStrikes(SystemClock.uptimeMillis())
        }
    }
    val interceptor = remember(controller) {
        PlatformTextInputInterceptor { request, nextHandler ->
            controller.handlePlatformSession(request, nextHandler)
        }
    }
    CompositionLocalProvider(LocalTypewriterController provides controller) {
        InterceptPlatformTextInput(interceptor = interceptor, content = content)
    }
}

@Composable
internal fun rememberTypewriterController(onRequestVoice: (() -> Unit)? = null): TypewriterController {
    val context = LocalContext.current.applicationContext
    val controller = remember(context) { TypewriterController(context, onRequestVoice) }
    DisposableEffect(controller) {
        onDispose { controller.close() }
    }
    return controller
}

/**
 * Pure-Kotlin controller key-press tracker for Typewriter (`INV-GB-03`).
 *
 * Separates directional navigation presses from discrete confirmation/action presses and verifies
 * `(deviceId, sessionId, keyCode)` before retiring any press so an unrelated release (e.g. rolling
 * D-pad Right-up while holding A, or a second controller's release) NEVER consumes a pending confirmation.
 */
internal class TypewriterPressTracker {
    data class OwnedPress(val deviceId: Int, val sessionId: Long, val keyCode: Int)
    data class KeyUpOutcome(val shouldCommit: Boolean, val clearedActionPress: Boolean)

    private var directionPress: OwnedPress? = null
    private var actionPress: OwnedPress? = null

    val hasPendingActionPress: Boolean get() = actionPress != null

    fun onKeyDown(deviceId: Int, sessionId: Long, keyCode: Int) {
        val press = OwnedPress(deviceId, sessionId, keyCode)
        if (isDirectionalKey(keyCode)) {
            directionPress = press
        } else {
            actionPress = press
        }
    }

    fun matchesRepeat(deviceId: Int, sessionId: Long, keyCode: Int): Boolean {
        val slot = if (isDirectionalKey(keyCode)) directionPress else actionPress
        return slot != null &&
            slot.deviceId == deviceId &&
            slot.sessionId == sessionId &&
            slot.keyCode == keyCode
    }

    fun onKeyUp(deviceId: Int, sessionId: Long, keyCode: Int, canceled: Boolean): KeyUpOutcome {
        if (isDirectionalKey(keyCode)) {
            val dir = directionPress
            if (dir != null && dir.deviceId == deviceId && dir.sessionId == sessionId && dir.keyCode == keyCode) {
                directionPress = null
            }
            return KeyUpOutcome(shouldCommit = false, clearedActionPress = false)
        }
        val act = actionPress ?: return KeyUpOutcome(shouldCommit = false, clearedActionPress = false)
        val matches = act.deviceId == deviceId && act.sessionId == sessionId && act.keyCode == keyCode
        if (!matches) {
            return KeyUpOutcome(shouldCommit = false, clearedActionPress = false)
        }
        actionPress = null
        return KeyUpOutcome(shouldCommit = !canceled, clearedActionPress = true)
    }

    fun clearAll() {
        directionPress = null
        actionPress = null
    }

    companion object {
        fun isDirectionalKey(keyCode: Int): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            -> true
            else -> false
        }
    }
}
