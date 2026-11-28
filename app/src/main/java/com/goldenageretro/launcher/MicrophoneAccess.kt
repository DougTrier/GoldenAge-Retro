/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.hardware.VoiceInput

/**
 * One hold-to-talk screen's access to the microphone (Voice search and every screen with its own search): Android's
 * permission, asked once by a press and, once Android stops asking, reached only through the app's own settings page
 * (INV-164); and the audio-device watch that tells a microphone gone or back (baseline 537). While the watch is not
 * registered the microphone's state is unknown, never assumed. Memory only, per screen.
 */
internal class MicrophoneAccess {
    /** A press has asked Android for the permission on this screen. */
    var asked by mutableStateOf(false)
        private set

    /** Android has stopped asking: Allow opens the app's settings page instead. */
    var blocked by mutableStateOf(false)
        private set

    /** The audio-device watch is registered. */
    var registered by mutableStateOf(false)
        private set

    /** True the first time a press needs the permission: only that press asks Android. */
    fun askOnce(): Boolean {
        if (asked) return false
        asked = true
        return true
    }

    /**
     * The permission was refused; [rationale] is whether Android would still explain it (null without an activity).
     * Android saying no explanation is due means it has stopped asking.
     */
    fun refused(rationale: Boolean?) {
        blocked = rationale == false
    }

    /** Registers the watch through [attempt] unless it is registered: its result, or null when nothing was tried. */
    fun register(attempt: () -> Boolean): Boolean? {
        if (registered) return null
        registered = attempt()
        return registered
    }

    /** Unregisters the watch through [release] if it is registered. */
    fun unregister(release: () -> Unit) {
        if (!registered) return
        release()
        registered = false
    }

    /** The microphone's state for a press: from [check] while the watch is registered, else unknown. */
    fun input(check: () -> VoiceInput): VoiceInput = if (registered) check() else VoiceInput.Unknown

    companion object {
        /** Why listening stopped when a microphone went away and the input is now [input]. */
        fun lostReason(input: VoiceInput): Unavailability = when (input) {
            VoiceInput.Missing -> Unavailability.NoMicrophone
            VoiceInput.Muted -> Unavailability.MicrophoneMuted
            VoiceInput.Unknown -> Unavailability.MicrophoneUnknown
            VoiceInput.Available -> Unavailability.MicrophoneDisconnected
        }

        /**
         * True when [talk] says the microphone was unavailable and [recheck], asked only then, finds it available
         * again: the screen dismisses the refusal. Other refusals are never lifted this way.
         */
        fun liftsOnRecheck(talk: TalkState, recheck: () -> VoiceInput): Boolean {
            val reason = (talk as? TalkState.Unavailable)?.reason ?: return false
            return reason in MICROPHONE_REASONS && recheck() == VoiceInput.Available
        }

        private val MICROPHONE_REASONS = setOf(Unavailability.NoMicrophone, Unavailability.MicrophoneMuted,
            Unavailability.MicrophoneUnknown, Unavailability.MicrophoneDisconnected)
    }
}
