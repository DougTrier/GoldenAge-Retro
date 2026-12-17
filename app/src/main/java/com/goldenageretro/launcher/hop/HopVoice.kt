/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.GlobalVoiceFeedback
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.RoutedLibraryDialogInput
import com.goldenageretro.launcher.VoiceSwitch
import com.goldenageretro.launcher.asking
import com.goldenageretro.launcher.rememberTalkHold
import com.goldenageretro.launcher.typewriter.LocalTypewriterController
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val LocalHopVoiceTheme = staticCompositionLocalOf<Theme?> { null }

/** Only the physical press which armed a timer can start or finish that session. */
internal class HopYGesture {
    enum class End { IGNORE, TAP, RELEASE }

    private var press: Press? = null
    private class Press(val device: Int, val down: Long, var talking: Boolean = false)

    fun arm(device: Int, down: Long, onHold: () -> Unit): (() -> Unit)? {
        if (press != null) return null
        val token = Press(device, down)
        press = token
        return {
            if (press === token && !token.talking) {
                token.talking = true
                onHold()
            }
        }
    }

    fun end(device: Int, down: Long, elapsed: Long): End {
        val current = press ?: return End.IGNORE
        if (current.device != device || current.down != down) return End.IGNORE
        press = null
        return when {
            current.talking -> End.RELEASE
            elapsed < HOLD_MS -> End.TAP
            else -> End.IGNORE
        }
    }

    fun cancel() { press = null }
    companion object { const val HOLD_MS = 400L }
}

@Composable
internal fun HopVoiceInput(
    onTap: () -> Unit = {},
    onMusic: (String) -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? MainActivity
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val typewriter = LocalTypewriterController.current
    val scope = rememberCoroutineScope()
    val gesture = remember { HopYGesture() }
    val currentTap by rememberUpdatedState(onTap)
    var disabled by remember { mutableStateOf(false) }
    fun active() = view.isAttachedToWindow && view.hasWindowFocus() &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    val voice = rememberTalkHold(
        localOnly = true,
        enabled = { active() },
        beforePress = { if (typewriter?.active == true) typewriter.dismiss(restoreHostFocus = false) },
        onHeard = onMusic,
    )
    val controller = voice.controller
    fun interrupt() {
        gesture.cancel()
        val state = controller.talk
        if (state is TalkState.Listening || state is TalkState.Finishing || state is TalkState.Heard) controller.cancel()
    }
    DisposableEffect(activity, controller) {
        val cancel: () -> Unit = { interrupt() }
        activity?.canceledPresses?.add(cancel)
        onDispose {
            activity?.canceledPresses?.remove(cancel)
            gesture.cancel()
        }
    }
    RoutedLibraryDialogInput(null, ::interrupt) { key ->
        if (!active() || key.isCanceled) {
            interrupt()
        } else if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
            val begin = gesture.arm(key.deviceId, key.downTime) {
                if (active()) {
                    disabled = !VoiceSwitch.on(context)
                    if (!disabled) voice.down()
                }
            }
            if (begin != null) {
                val remaining = (key.downTime + HopYGesture.HOLD_MS - android.os.SystemClock.uptimeMillis())
                    .coerceIn(0L, HopYGesture.HOLD_MS)
                scope.launch { delay(remaining); begin() }
            }
        } else if (key.action == KeyEvent.ACTION_UP) {
            when (gesture.end(key.deviceId, key.downTime, key.eventTime - key.downTime)) {
                HopYGesture.End.TAP -> if (controller.talk == TalkState.Idle) currentTap() else controller.dismiss()
                HopYGesture.End.RELEASE -> controller.release()
                HopYGesture.End.IGNORE -> Unit
            }
        }
    }
    val talk = controller.talk
    val theme = LocalHopVoiceTheme.current
    LaunchedEffect(talk, disabled) {
        if (disabled || talk is TalkState.Failed || talk is TalkState.Unavailable) {
            delay(3500)
            disabled = false
            if (!talk.asking()) controller.dismiss()
        }
    }
    if (!disabled && (talk == TalkState.Idle || talk is TalkState.Heard)) return
    Box(Modifier.fillMaxSize().padding(14.dp), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 520.dp).background(Color(0xFF19140F), RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val title = when {
                disabled -> "Voice search is turned off in Settings"
                talk is TalkState.Listening -> "Listening for an artist, album or track…"
                talk is TalkState.Finishing -> "Searching your music…"
                else -> "Music voice search"
            }
            BasicText(title, style = TextStyle(color = Color(0xFFFFD58A), fontSize = 16.sp))
            if (!disabled && theme != null && talk !is TalkState.Listening && talk !is TalkState.Finishing) {
                GlobalVoiceFeedback(theme, voice, null)
            }
        }
    }
}
