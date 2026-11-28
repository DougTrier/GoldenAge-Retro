/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** Which speech recognizer the device offers (VOICE-SEARCH.md "Recognition"). */
enum class Recognizer { OnDevice, NetworkOnly, None }

/** The user's answer to "this device's recognizer uses the network"; asked once per app session. */
enum class NetworkChoice { Unasked, Accepted, Declined }

/** Microphone input availability for voice capture (INV-376). */
enum class VoiceInput { Available, Missing, Muted, Unknown }

/** Why push-to-talk cannot listen right now. */
enum class Unavailability { NoRecognizer, NetworkDeclined, NoMicrophone, MicrophoneMuted, MicrophoneUnknown, MicrophoneDisconnected }

/** Why a push-to-talk capture ended without words. */
enum class TalkFailure { RecognizerError, NoResult, AudioError }

/** What the talk control shows. [Listening] and [Finishing] are the only states with the microphone open. */
sealed interface TalkState {
    data object Idle : TalkState
    data object NeedsPermission : TalkState
    data object NeedsNetworkChoice : TalkState
    data class Unavailable(val reason: Unavailability) : TalkState
    data class Listening(val session: Long, val since: Long, val onDevice: Boolean) : TalkState
    data class Finishing(val session: Long, val since: Long, val onDevice: Boolean) : TalkState
    /** The recognizer's best text, shown as "Heard: …" and passed to search; kept in memory only (INV-162). */
    data class Heard(val text: String) : TalkState
    data class Failed(val reason: TalkFailure) : TalkState
}

/** What the Android adapter must do to the recognizer. */
sealed interface TalkEffect {
    data class Start(val session: Long, val onDevice: Boolean) : TalkEffect
    /** Stop listening and deliver the final result. */
    data class Stop(val session: Long) : TalkEffect
    /** Close the microphone and discard anything pending. */
    data class Cancel(val session: Long) : TalkEffect
}

/** The talk state after one event, what the recognizer must do, and the next session number. */
data class TalkStep(val state: TalkState, val effects: List<TalkEffect> = emptyList(), val nextSession: Long)

/**
 * Push-to-talk capture (IMPLEMENTATION-BASELINE-29, INV-161/163/164/376). Pure and deterministic: the same inputs from the
 * same state always give the same state and effects. The microphone is open only in [TalkState.Listening] and
 * [TalkState.Finishing]; release or [LIMIT_MS] stops it, and results for any other session are ignored.
 */
object TalkSession {
    const val LIMIT_MS: Long = 10_000
    const val FINISH_MS: Long = 5_000

    fun press(
        state: TalkState,
        nextSession: Long,
        now: Long,
        permitted: Boolean,
        recognizer: Recognizer,
        choice: NetworkChoice,
        input: VoiceInput,
    ): TalkStep {
        if (state is TalkState.Listening || state is TalkState.Finishing) return TalkStep(state, nextSession = nextSession)
        return when {
            input == VoiceInput.Missing -> TalkStep(TalkState.Unavailable(Unavailability.NoMicrophone), nextSession = nextSession)
            input == VoiceInput.Muted -> TalkStep(TalkState.Unavailable(Unavailability.MicrophoneMuted), nextSession = nextSession)
            input == VoiceInput.Unknown -> TalkStep(TalkState.Unavailable(Unavailability.MicrophoneUnknown), nextSession = nextSession)
            !permitted -> TalkStep(TalkState.NeedsPermission, nextSession = nextSession)
            recognizer == Recognizer.None -> TalkStep(TalkState.Unavailable(Unavailability.NoRecognizer), nextSession = nextSession)
            recognizer == Recognizer.NetworkOnly && choice == NetworkChoice.Unasked -> TalkStep(TalkState.NeedsNetworkChoice, nextSession = nextSession)
            recognizer == Recognizer.NetworkOnly && choice == NetworkChoice.Declined ->
                TalkStep(TalkState.Unavailable(Unavailability.NetworkDeclined), nextSession = nextSession)
            else -> {
                val onDevice = recognizer == Recognizer.OnDevice
                TalkStep(TalkState.Listening(nextSession, now, onDevice), listOf(TalkEffect.Start(nextSession, onDevice)), nextSession + 1)
            }
        }
    }

    fun release(state: TalkState, nextSession: Long, now: Long): TalkStep =
        if (state is TalkState.Listening) stop(state, now, nextSession) else TalkStep(state, nextSession = nextSession)

    /** Called by the adapter's clock: enforces the 10-second limit and the wait for a final result. */
    fun tick(state: TalkState, nextSession: Long, now: Long): TalkStep = when {
        state is TalkState.Listening && now - state.since >= LIMIT_MS -> stop(state, now, nextSession)
        state is TalkState.Finishing && now - state.since >= FINISH_MS ->
            TalkStep(TalkState.Failed(TalkFailure.NoResult), listOf(TalkEffect.Cancel(state.session)), nextSession)
        else -> TalkStep(state, nextSession = nextSession)
    }

    fun result(state: TalkState, nextSession: Long, session: Long, text: String): TalkStep {
        if (session != openSession(state)) return TalkStep(state, nextSession = nextSession)
        val heard = text.trim()
        return if (heard.isEmpty()) TalkStep(TalkState.Failed(TalkFailure.NoResult), nextSession = nextSession)
        else TalkStep(TalkState.Heard(heard), nextSession = nextSession)
    }

    fun error(state: TalkState, nextSession: Long, session: Long, failure: TalkFailure = TalkFailure.RecognizerError): TalkStep =
        if (session != openSession(state)) TalkStep(state, nextSession = nextSession)
        else TalkStep(TalkState.Failed(failure), nextSession = nextSession)

    /** Back, leaving the screen, the app hidden or a game starting: the microphone closes and nothing pending counts. */
    fun cancel(state: TalkState, nextSession: Long): TalkStep {
        val open = openSession(state) ?: return TalkStep(TalkState.Idle, nextSession = nextSession)
        return TalkStep(TalkState.Idle, listOf(TalkEffect.Cancel(open)), nextSession)
    }

    private fun stop(state: TalkState.Listening, now: Long, nextSession: Long) =
        TalkStep(TalkState.Finishing(state.session, now, state.onDevice), listOf(TalkEffect.Stop(state.session)), nextSession)

    private fun openSession(state: TalkState): Long? = when (state) {
        is TalkState.Listening -> state.session
        is TalkState.Finishing -> state.session
        else -> null
    }
}
