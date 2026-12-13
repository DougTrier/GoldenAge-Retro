/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/** Only explicit commands: ordinary game titles and local go-to navigation keep their existing owner. */
internal class SettingsVoiceCommand(aliases: List<String>, private val allowed: () -> Boolean,
    private val open: () -> Boolean, private val refused: () -> Unit) {
    private val commands = aliases.map(::normal).toSet()
    fun consume(words: String): Boolean {
        if (normal(words) !in commands) return false
        // Recognized but retired commands are consumed, never replayed as a game query or launch.
        if (allowed() && !open()) refused()
        return true
    }
    private fun normal(words: String) = words.trim().trimEnd('.', '!', '?').lowercase(Locale.ROOT)
        .split(Regex("\\s+")).joinToString(" ")
}

/** Final recognizer results only; null outside the normal shell (including safe recovery and standalone tests). */
internal val LocalGlobalVoiceCommand = compositionLocalOf<((String) -> Boolean)?> { null }

/** Public capability-first Android Settings dispatch. A true return means accepted dispatch only. */
private fun openAndroidSettings(context: Context): Boolean = try {
    val request = Intent(Settings.ACTION_SETTINGS)
    val activity = context.packageManager.resolveActivity(request, 0)?.activityInfo
    if (activity == null || !activity.enabled || !activity.exported) false else {
        request.component = ComponentName(activity.packageName, activity.name)
        com.goldenageretro.launcher.CompanionLaunches.start(context, request)
        true
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: RuntimeException) {
    false
}

internal class GlobalSettingsVoice(val command: (String) -> Boolean, val allowed: () -> Boolean, val message: String?)

/** Current native Main focus and lifecycle own commands; other windows cannot borrow that authority. */
@Composable
internal fun rememberGlobalSettingsVoice(page: String): GlobalSettingsVoice {
    val context = LocalContext.current
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var message by remember(page) { mutableStateOf<String?>(null) }
    val liveAllowed by rememberUpdatedState<() -> Boolean> {
        window.isWindowFocused && view.hasWindowFocus() &&
            (context as? Activity)?.hasWindowFocus() == true &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }
    val aliases = stringArrayResource(R.array.global416_settings_commands).toList()
    val failed = stringResource(R.string.global416_settings_failed)
    // A companion focus change can recompose the shell. Check ownership at dispatch without
    // replacing every page's command or rebuilding the localized aliases on each focus change.
    val allowed: () -> Boolean = remember { { liveAllowed() } }
    val command = remember(page, context, aliases, failed) {
        SettingsVoiceCommand(aliases, allowed, { openAndroidSettings(context) }, { message = failed })::consume
    }
    return remember(command, message) { GlobalSettingsVoice(command, allowed, message) }
}

/** Existing translated Y reaches this only on pages that have no page-specific capture owner. */
internal fun Modifier.globalVoiceKeys(hold: TalkHold?): Modifier = if (hold == null) this
else onPreviewKeyEvent { event ->
    if (event.nativeKeyEvent.keyCode != android.view.KeyEvent.KEYCODE_BUTTON_Y) false else {
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) hold.down()
        if (event.type == KeyEventType.KeyUp) hold.controller.release()
        true
    }
}

/** No permanent extra Library row: global-only pages show the existing capture/question feedback while needed. */
@Composable
internal fun GlobalVoiceFeedback(theme: Theme, hold: TalkHold?, message: String?) {
    message?.let { Copy(it, theme, color = ColorRole.ACCENT) }
    val talk = hold?.controller?.talk ?: return
    when {
        talk.asking() -> androidx.compose.foundation.layout.Column {
            TalkQuestion(theme, talk, hold.controller, hold.allow)
        }
        talk is TalkState.Listening || talk is TalkState.Finishing ->
            Copy(stringResource(R.string.browser_listening), theme, color = ColorRole.ACCENT)
        talk == TalkState.Unavailable(Unavailability.NoRecognizer) ->
            Copy(stringResource(R.string.voice_no_recognizer), theme, color = ColorRole.ACCENT)
        talk is TalkState.Failed -> Copy(stringResource(R.string.voice_error), theme, color = ColorRole.ACCENT)
        talk is TalkState.Heard -> Copy(stringResource(R.string.global416_hint), theme, color = ColorRole.MUTED)
        else -> Unit
    }
}
