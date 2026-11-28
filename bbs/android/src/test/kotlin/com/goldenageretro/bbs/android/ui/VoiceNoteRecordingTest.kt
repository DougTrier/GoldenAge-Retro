/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui

import com.goldenageretro.bbs.android.R
import com.goldenageretro.bbs.android.VoiceRecorder
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-878, INV-295, INV-161: one voice recording on a BBS screen. */
class VoiceNoteRecordingTest {
    private val recording = VoiceNoteRecording()
    private val cache = Files.createTempDirectory("voice-note").toFile().apply { deleteOnExit() }

    private fun recorder() = VoiceRecorder(cache)

    @Test
    fun aNewRecordingStartsFromNoTimeWithNoOlderNote() {
        val first = recorder()
        recording.started(first)
        recording.follow(first, 29_800)
        recording.ended(VoiceRecorder.Result.Cancelled, R.string.bbs_message_refused)
        val second = recorder()
        recording.started(second)
        assertSame(second, recording.recorder)
        assertNull("the older note is gone", recording.note)
        assertEquals("the first frame of a new recording shows its whole time", 30, recording.secondsLeft())
    }

    @Test
    fun theTimeLeftFollowsOnlyTheRecordingInProgress() {
        val older = recorder()
        val current = recorder()
        recording.started(older)
        recording.started(current)
        assertFalse("an older recording's clock never moves the shown time", recording.follow(older, 20_000))
        assertTrue(recording.follow(current, 12_400))
        assertEquals(17, recording.secondsLeft())
        recording.follow(current, 31_000)
        assertEquals("never below zero", 0, recording.secondsLeft())
    }

    @Test
    fun hiddenCancelsAndLeavingStops() {
        val hidden = recorder()
        recording.started(hidden)
        recording.hidden()
        assertTrue("hidden keeps nothing", hidden.isCancelled)
        val left = recorder()
        recording.started(left)
        recording.leftPage()
        assertFalse("leaving the page stops it; what was recorded is still checked", left.isCancelled)
    }

    @Test
    fun anythingButARecordingIsSaidAtOnceInTheScreensOwnWords() {
        recording.started(recorder())
        assertNull(recording.ended(null, R.string.bbs_greeting_refused))
        assertNull(recording.recorder)
        assertEquals(R.string.bbs_no_microphone, recording.note)
        recording.started(recorder())
        recording.ended(VoiceRecorder.Result.Cancelled, R.string.bbs_greeting_refused)
        assertEquals(R.string.bbs_recording_hidden, recording.note)
        recording.started(recorder())
        recording.ended(VoiceRecorder.Result.Refused, R.string.bbs_greeting_refused)
        assertEquals(R.string.bbs_greeting_refused, recording.note)
        recording.started(recorder())
        recording.ended(VoiceRecorder.Result.Refused, R.string.bbs_message_refused)
        assertEquals(R.string.bbs_message_refused, recording.note)
    }

    @Test
    fun aRecordingIsHandedBackAndItsKeepingIsSaid() {
        recording.started(recorder())
        val made = VoiceRecorder.Result.Recorded(byteArrayOf(1, 2, 3), durationMs = 4_000)
        assertSame(made, recording.ended(made, R.string.bbs_greeting_refused))
        assertNull("the recording has ended", recording.recorder)
        assertNull("nothing is said until it is kept or sent", recording.note)
        recording.kept(R.string.bbs_greeting_saved)
        assertEquals(R.string.bbs_greeting_saved, recording.note)
        recording.kept(null)
        assertNull("a sent message needs no words", recording.note)
    }

    @Test
    fun aRefusedMicrophoneSaysSo() {
        recording.noMicrophone()
        assertEquals(R.string.bbs_no_microphone, recording.note)
        assertNull(recording.recorder)
    }
}
