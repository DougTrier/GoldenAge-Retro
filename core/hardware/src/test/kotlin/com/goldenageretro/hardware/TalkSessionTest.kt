/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Push-to-talk capture rules (IMPLEMENTATION-BASELINE-29; INV-161, INV-163, INV-164, INV-376). */
class TalkSessionTest {
    private fun hold(
        now: Long = 0,
        recognizer: Recognizer = Recognizer.OnDevice,
        choice: NetworkChoice = NetworkChoice.Unasked,
        permitted: Boolean = true,
        input: VoiceInput = VoiceInput.Available,
    ) = TalkSession.press(TalkState.Idle, 1, now, permitted, recognizer, choice, input)

    @Test fun holdListensReleaseStopsAndTheResultIsHeard() {
        val start = hold(now = 100)
        assertEquals(TalkState.Listening(1, 100, true), start.state)
        assertEquals(listOf(TalkEffect.Start(1, true)), start.effects)
        val stop = TalkSession.release(start.state, start.nextSession, 900)
        assertEquals(listOf(TalkEffect.Stop(1)), stop.effects)
        assertEquals(TalkState.Heard("play mario cart"), TalkSession.result(stop.state, stop.nextSession, 1, "  play mario cart ").state)
    }

    @Test fun theTenSecondLimitStopsWithoutARelease() {
        val start = hold(now = 0)
        assertEquals(start.state, TalkSession.tick(start.state, 2, TalkSession.LIMIT_MS - 1).state)
        val limit = TalkSession.tick(start.state, 2, TalkSession.LIMIT_MS)
        assertEquals(listOf(TalkEffect.Stop(1)), limit.effects)
        assertTrue(limit.state is TalkState.Finishing)
    }

    @Test fun aResultForAnyOtherTalkChangesNothing() {
        val first = hold()
        val cancelled = TalkSession.cancel(first.state, first.nextSession)
        val second = TalkSession.press(cancelled.state, cancelled.nextSession, 50, true, Recognizer.OnDevice, NetworkChoice.Unasked, VoiceInput.Available)
        assertEquals(2L, (second.state as TalkState.Listening).session)
        assertEquals(second.state, TalkSession.result(second.state, second.nextSession, 1, "late words").state)
        assertEquals(second.state, TalkSession.error(second.state, second.nextSession, 1).state)
        assertEquals(TalkState.Idle, TalkSession.result(cancelled.state, cancelled.nextSession, 1, "late words").state)
    }

    @Test fun leavingWhileListeningOrFinishingClosesTheMicrophone() {
        val listening = hold()
        assertEquals(TalkStep(TalkState.Idle, listOf(TalkEffect.Cancel(1)), 2), TalkSession.cancel(listening.state, listening.nextSession))
        val finishing = TalkSession.release(listening.state, listening.nextSession, 10)
        assertEquals(listOf(TalkEffect.Cancel(1)), TalkSession.cancel(finishing.state, finishing.nextSession).effects)
        assertEquals(emptyList<TalkEffect>(), TalkSession.cancel(TalkState.Heard("x"), 2).effects)
    }

    @Test fun withoutPermissionOrRecognizerNothingListens() {
        assertEquals(TalkStep(TalkState.NeedsPermission, nextSession = 1), hold(permitted = false))
        assertEquals(TalkStep(TalkState.Unavailable(Unavailability.NoRecognizer), nextSession = 1), hold(recognizer = Recognizer.None))
    }

    @Test fun withoutMicrophoneOrWhenMutedNothingListens() {
        assertEquals(TalkStep(TalkState.Unavailable(Unavailability.NoMicrophone), nextSession = 1), hold(input = VoiceInput.Missing))
        assertEquals(TalkStep(TalkState.Unavailable(Unavailability.MicrophoneMuted), nextSession = 1), hold(input = VoiceInput.Muted))
        assertEquals(TalkStep(TalkState.Unavailable(Unavailability.MicrophoneUnknown), nextSession = 1), hold(input = VoiceInput.Unknown))
    }

    @Test fun inputUnavailabilityPrecedesPermissionAndRecognizer() {
        assertEquals(TalkStep(TalkState.Unavailable(Unavailability.NoMicrophone), nextSession = 1),
            hold(permitted = false, recognizer = Recognizer.None, input = VoiceInput.Missing))
        assertEquals(TalkStep(TalkState.Unavailable(Unavailability.MicrophoneMuted), nextSession = 1),
            hold(permitted = false, recognizer = Recognizer.None, input = VoiceInput.Muted))
        assertEquals(TalkStep(TalkState.Unavailable(Unavailability.MicrophoneUnknown), nextSession = 1),
            hold(permitted = false, recognizer = Recognizer.None, input = VoiceInput.Unknown))
    }

    @Test fun aNetworkRecognizerIsUsedOnlyAfterTheUserChoseIt() {
        assertEquals(TalkStep(TalkState.NeedsNetworkChoice, nextSession = 1), hold(recognizer = Recognizer.NetworkOnly))
        assertEquals(TalkStep(TalkState.Unavailable(Unavailability.NetworkDeclined), nextSession = 1),
            hold(recognizer = Recognizer.NetworkOnly, choice = NetworkChoice.Declined))
        assertEquals(listOf(TalkEffect.Start(1, false)), hold(recognizer = Recognizer.NetworkOnly, choice = NetworkChoice.Accepted).effects)
    }

    @Test fun noFinalResultFailsAndCancels() {
        val finishing = TalkSession.release(hold().state, 2, 1_000)
        assertEquals(finishing.state, TalkSession.tick(finishing.state, 2, 1_000 + TalkSession.FINISH_MS - 1).state)
        assertEquals(TalkStep(TalkState.Failed(TalkFailure.NoResult), listOf(TalkEffect.Cancel(1)), 2),
            TalkSession.tick(finishing.state, 2, 1_000 + TalkSession.FINISH_MS))
        assertEquals(TalkState.Failed(TalkFailure.NoResult), TalkSession.result(finishing.state, 2, 1, "   ").state)
    }

    @Test fun audioErrorFailsWithAudioError() {
        val start = hold()
        val failed = TalkSession.error(start.state, start.nextSession, 1, TalkFailure.AudioError)
        assertEquals(TalkState.Failed(TalkFailure.AudioError), failed.state)
    }

    @Test fun holdingAgainWhileOpenStartsNothingNew() {
        val listening = hold()
        assertEquals(TalkStep(listening.state, nextSession = 2),
            TalkSession.press(listening.state, 2, 5, true, Recognizer.OnDevice, NetworkChoice.Unasked, VoiceInput.Available))
    }

    @Test fun theSameInputsAlwaysGiveTheSameSteps() {
        fun run(): List<TalkStep> {
            val a = hold(now = 7)
            val b = TalkSession.tick(a.state, a.nextSession, 10_007)
            val c = TalkSession.result(b.state, b.nextSession, 1, "racing games on snes")
            return listOf(a, b, c)
        }
        assertEquals(run(), run())
    }
}
