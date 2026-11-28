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

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.bbs.android.MAX_RECORD_MS
import com.goldenageretro.bbs.android.R
import com.goldenageretro.bbs.android.VoiceRecorder

/**
 * One voice recording on a BBS screen (baselines 81 and 82): the greeting on the Voice screen, or the one message left
 * while waiting for the SYSOP. The recorder in progress, how long it has run, and the note that says what came of it.
 * The microphone is open only while recording (INV-295); hidden, the recording ends and nothing of it is kept or sent
 * (baseline 548, INV-161). Memory only; the screen opens the microphone and keeps or sends what was recorded.
 */
internal class VoiceNoteRecording {
    /** The recording in progress, or null. */
    var recorder by mutableStateOf<VoiceRecorder?>(null)
        private set

    /** How long the recording in progress has run, in milliseconds. */
    var elapsed by mutableLongStateOf(0L)
        private set

    /** What came of the last recording, as its words, or null. */
    @get:StringRes
    var note by mutableStateOf<Int?>(null)
        private set

    /** [next] begins: from no time at all, with no older note (INV-878). */
    fun started(next: VoiceRecorder) {
        recorder = next
        elapsed = 0L
        note = null
    }

    /** [following] has run [elapsedMs]; false once it is no longer the recording in progress. */
    fun follow(following: VoiceRecorder, elapsedMs: Long): Boolean {
        if (recorder !== following) return false
        elapsed = elapsedMs
        return true
    }

    /** The whole seconds the recording in progress has left, never below zero. */
    fun secondsLeft(): Int = ((MAX_RECORD_MS - elapsed) / MILLIS_PER_SECOND).coerceAtLeast(0).toInt()

    /** Goldenage was hidden: the recording ends and keeps nothing (baseline 548). */
    fun hidden() {
        recorder?.cancel()
    }

    /** The screen went away: the recording ends at once, and what was recorded is checked (INV-295). */
    fun leftPage() {
        recorder?.stop()
    }

    /** The microphone was refused, or there is none. */
    fun noMicrophone() {
        note = R.string.bbs_no_microphone
    }

    /**
     * The recording ended with [result] (null when no microphone opened). Anything but a recording is said at once, a
     * refusal in the screen's own [refused] words; a recording is returned for the screen to keep or send, then [kept].
     */
    fun ended(result: VoiceRecorder.Result?, @StringRes refused: Int): VoiceRecorder.Result.Recorded? {
        recorder = null
        when (result) {
            is VoiceRecorder.Result.Recorded -> return result
            null -> note = R.string.bbs_no_microphone
            VoiceRecorder.Result.Cancelled -> note = R.string.bbs_recording_hidden
            else -> note = refused
        }
        return null
    }

    /** What keeping or sending the recording came to, as its words, or null when nothing need be said. */
    fun kept(@StringRes said: Int?) {
        note = said
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
    }
}
