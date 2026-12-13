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
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.ControllerButtons
import com.goldenageretro.hardware.ControllerQuestionDismiss
import com.goldenageretro.hardware.ControllerQuestionPress
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo

/**
 * Learns each controller's Y button once (Doug, 2026-09-27: "Ask once"; INV-179) and swaps X and Y for a controller that
 * sends them the other way round, before any screen sees the key. The question is drawn in the app's own window, not a
 * dialog, so the controller's answer still reaches the activity.
 */
internal class ControllerLearning private constructor(
    private val scope: CoroutineScope,
    private val access: ControllerLearningAccess,
    private val device: (KeyEvent) -> ControllerLearningDevice?,
    private val commandDevice: (KeyEvent) -> Int?,
    restored: Bundle?
) {
    constructor(context: Context, scope: CoroutineScope, restored: Bundle? = null) : this(
        scope,
        controllerLearningAccess(context),
        ::controllerLearningDevice,
        ::controllerQuestionCommandDevice,
        restored
    )

    private val buttons = ControllerButtons(KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y)
    private val persistence = ControllerLearningState1203(scope, access, restored)
    private val known: Map<String, Int> get() = persistence.known
    private var declined = false

    private class ActiveQuestion(
        val digest: String,
        val deviceId: Int,
        val press: ControllerQuestionPress,
        val dismiss: ControllerQuestionDismiss,
        val openedAt: Long,
    ) {
        val scroll = ScrollState(0)
    }
    private var activeQuestionState = mutableStateOf<ActiveQuestion?>(null)
    private var activeQuestion: ActiveQuestion?
        get() = activeQuestionState.value
        set(value) { activeQuestionState.value = value }

    private var isDrawn = false

    /** The controller being asked, while the question is shown. */
    val asking: String? get() = activeQuestion?.digest

    val questionToken: Any? get() = activeQuestion
    val questionScroll: ScrollState? get() = activeQuestion?.scroll

    private val allowedDismissKeys = setOf(
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_SPACE
    )

    private fun checkMainThread() = require(android.os.Looper.getMainLooper() == android.os.Looper.myLooper())

    internal val initialRead: Job get() = persistence.initialRead
    val feedback: ControllerFeedback1203? get() = persistence.feedback
    val canRetryPersistence: Boolean get() = persistence.canRetry
    fun retryPersistence() = persistence.retry()
    fun saveInstanceState(): Bundle = persistence.snapshot()

    /** Translate known layouts on either display. Only a window able to show the question can start learning. */
    fun translate(event: KeyEvent, canAsk: () -> Boolean = { true }): KeyEvent? {
        checkMainThread()
        val deviceData = device(event)
        val isXY = event.keyCode == KeyEvent.KEYCODE_BUTTON_X || event.keyCode == KeyEvent.KEYCODE_BUTTON_Y

        if (deviceData == null || !isXY) {
            val controllerDigest = deviceData?.digest
            val decision = buttons.decide(controllerDigest, event.keyCode, event.action == KeyEvent.ACTION_DOWN,
                controllerDigest?.let(known::get), null, declined)
            if (decision is ControllerButtons.Decision.Pass) {
                return if (decision.keyCode == event.keyCode) event else KeyEvent(event.downTime,
                    event.eventTime, event.action, decision.keyCode, event.repeatCount, event.metaState, event.deviceId,
                    event.scanCode, event.flags, event.source)
            }
            return event
        }

        val digest = deviceData.digest
        val active = activeQuestion
        if (active != null) {
            if (active.digest != digest) return null
            val ans = active.press.event(event.deviceId, event.keyCode, event.action, event.downTime, event.repeatCount, event.isCanceled)
            if (ans != null) {
                persistence.accept(digest, ans)
                retireQuestion()
            }
            return null
        }

        val decision = buttons.decide(digest, event.keyCode, event.action == KeyEvent.ACTION_DOWN, known[digest], null, declined)
        return when (decision) {
            is ControllerButtons.Decision.Pass -> {
                if (decision.keyCode == event.keyCode) event else KeyEvent(event.downTime,
                    event.eventTime, event.action, decision.keyCode, event.repeatCount, event.metaState, event.deviceId,
                    event.scanCode, event.flags, event.source)
            }
            is ControllerButtons.Decision.Ask -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled && canAsk()) {
                    val press = ControllerQuestionPress(event.deviceId, event.keyCode, event.downTime, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y)
                    val dismiss = ControllerQuestionDismiss(event.downTime, allowedDismissKeys)
                    activeQuestion = ActiveQuestion(digest, event.deviceId, press, dismiss, event.downTime)
                    isDrawn = false
                }
                null
            }
            is ControllerButtons.Decision.Learned -> null
            ControllerButtons.Decision.Swallow -> null
        }
    }

    fun dismiss(event: KeyEvent): Boolean {
        checkMainThread()
        val active = activeQuestion ?: return false
        val cmdDevice = commandDevice(event) ?: return false
        if (cmdDevice != event.deviceId) return false

        val dismissed = active.dismiss.event(event.deviceId, event.keyCode, event.action, event.downTime, event.repeatCount, event.isCanceled)
        if (dismissed) {
            notNow(active)
            return true
        }
        // This question owns directional events before Compose. Page only the currently drawn instructions.
        if (isDrawn && event.action == KeyEvent.ACTION_DOWN && !event.isCanceled && event.downTime > active.openedAt) {
            val direction = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                KeyEvent.KEYCODE_DPAD_UP -> -1
                else -> return false
            }
            active.scroll.dispatchRawDelta(direction * active.scroll.viewportSize / 2f)
        }
        return false
    }

    fun shown(expected: Any) {
        checkMainThread()
        val active = activeQuestion
        if (active === expected) {
            active.press.visible()
            active.dismiss.visible()
            isDrawn = true
        }
    }

    fun retireQuestion(deviceId: Int? = null) {
        checkMainThread()
        val active = activeQuestion ?: return

        active.dismiss.invalidate(deviceId ?: active.deviceId)

        if (deviceId == null || deviceId == active.deviceId) {
            active.press.retire()
            active.dismiss.retire()
            activeQuestion = null
            isDrawn = false
        }
    }

    fun notNow(expected: Any) {
        checkMainThread()
        if (activeQuestion === expected && isDrawn) {
            notNow()
        }
    }

    /** Not now: this session keeps the controller's keys as Android names them, and asks again next time. */
    fun notNow() {
        checkMainThread()
        declined = true
        retireQuestion()
    }

    companion object {
        internal fun forTesting(scope: CoroutineScope, access: ControllerLearningAccess,
            device: (KeyEvent) -> ControllerLearningDevice?,
            commandDevice: (KeyEvent) -> Int? = ::controllerQuestionCommandDevice) =
            ControllerLearning(scope, access, device, commandDevice, null)
    }
}

/** "Press the button marked Y": over the page, in the app's window, with Not now for someone without a controller to hand. */
@Composable
internal fun ControllerPrompt(theme: Theme, scroll: ScrollState, onNotNow: () -> Unit, onShown: () -> Unit = {},
    focusRequester: FocusRequester? = null, foreground: () -> Boolean = { true }) {
    val window = LocalWindowInfo.current
    var actionPlaced by remember(focusRequester) { mutableStateOf(false) }
    // The page behind is dimmed with the theme's own background, as the approved concept's sheets are.
    Box(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.72f)).drawWithContent { drawContent(); onShown() }) {
        // Pointer shielding background
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    event.changes.forEach { it.consume() }
                }
            }
        })

        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 460.dp).padding(theme.metric(MetricRole.PADDING).dp)
                    .themedSurface(theme)
                    .padding(theme.metric(MetricRole.GAP).dp),
                verticalArrangement = Arrangement.spacedBy(theme.tight()), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(theme.tight()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Copy(stringResource(R.string.controller_title), theme, MetricRole.HEAD, ColorRole.ACCENT,
                        weight = 600, centred = true)
                    val diameter = (theme.metric(MetricRole.ACTION) * 1.4f).dp
                    Box(
                        Modifier.defaultMinSize(minWidth = diameter, minHeight = diameter)
                            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Copy("Y", theme, MetricRole.HEAD, ColorRole.FOCUS, weight = 700)
                    }
                    Copy(stringResource(R.string.controller_body), theme)
                }

                val actionModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester)
                    .focusProperties { canFocus = true }
                    .onGloballyPositioned { actionPlaced = true } else Modifier
                Action(stringResource(R.string.voice_not_now), theme, modifier = actionModifier, compact = true, action = onNotNow)

                if (focusRequester != null) {
                    DisposableEffect(focusRequester) {
                        onDispose { focusRequester.freeFocus() }
                    }
                    // Composition alone is not a placed focus target. One current occurrence owns this request.
                    LaunchedEffect(focusRequester, actionPlaced, window.isWindowFocused) {
                        if (actionPlaced && foreground() && window.isWindowFocused) {
                            focusRequester.requestFocus()
                            focusRequester.captureFocus()
                        }
                    }
                }
            }
        }
    }
}
