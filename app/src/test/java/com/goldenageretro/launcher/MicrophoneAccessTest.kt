/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.hardware.VoiceInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-164: one hold-to-talk screen's access to the microphone. */
class MicrophoneAccessTest {
    private val access = MicrophoneAccess()

    @Test
    fun onlyTheFirstPressThatNeedsThePermissionAsksAndroid() {
        assertTrue(access.askOnce())
        assertFalse("a later press never asks again", access.askOnce())
        assertTrue(access.asked)
    }

    @Test
    fun allowOpensSettingsOnlyOnceAndroidHasStoppedAsking() {
        access.refused(rationale = true)
        assertFalse("Android still explains, so it still asks", access.blocked)
        access.refused(rationale = null)
        assertFalse("no activity to ask is not a block", access.blocked)
        access.refused(rationale = false)
        assertTrue(access.blocked)
    }

    @Test
    fun theWatchRegistersOnceAndAFailureSaysSo() {
        var attempts = 0
        assertEquals(false, access.register { attempts++; false })
        assertFalse(access.registered)
        assertEquals(true, access.register { attempts++; true })
        assertNull("a registered watch is not registered twice", access.register { attempts++; true })
        assertEquals(2, attempts)
    }

    @Test
    fun theWatchIsReleasedOnlyWhenRegistered() {
        var releases = 0
        access.unregister { releases++ }
        assertEquals("nothing to release", 0, releases)
        access.register { true }
        access.unregister { releases++ }
        access.unregister { releases++ }
        assertEquals(1, releases)
        assertFalse(access.registered)
    }

    @Test
    fun withoutTheWatchTheMicrophoneIsUnknownNeverAssumed() {
        var checks = 0
        assertEquals(VoiceInput.Unknown, access.input { checks++; VoiceInput.Available })
        assertEquals("nothing is checked while unwatched", 0, checks)
        access.register { true }
        assertEquals(VoiceInput.Muted, access.input { checks++; VoiceInput.Muted })
    }

    @Test
    fun aLostMicrophoneSaysWhy() {
        assertEquals(Unavailability.NoMicrophone, MicrophoneAccess.lostReason(VoiceInput.Missing))
        assertEquals(Unavailability.MicrophoneMuted, MicrophoneAccess.lostReason(VoiceInput.Muted))
        assertEquals(Unavailability.MicrophoneUnknown, MicrophoneAccess.lostReason(VoiceInput.Unknown))
        assertEquals("still available means this one was unplugged", Unavailability.MicrophoneDisconnected,
            MicrophoneAccess.lostReason(VoiceInput.Available))
    }

    @Test
    fun onlyAMicrophoneRefusalIsLiftedAndOnlyWhenOneIsBack() {
        for (reason in listOf(Unavailability.NoMicrophone, Unavailability.MicrophoneMuted,
            Unavailability.MicrophoneUnknown, Unavailability.MicrophoneDisconnected)) {
            assertTrue("$reason",
                MicrophoneAccess.liftsOnRecheck(TalkState.Unavailable(reason)) { VoiceInput.Available })
            assertFalse("$reason", MicrophoneAccess.liftsOnRecheck(TalkState.Unavailable(reason)) { VoiceInput.Muted })
        }
        var checks = 0
        assertFalse(MicrophoneAccess.liftsOnRecheck(TalkState.Unavailable(Unavailability.NoRecognizer)) {
            checks++; VoiceInput.Available
        })
        assertFalse(MicrophoneAccess.liftsOnRecheck(TalkState.Unavailable(Unavailability.NetworkDeclined)) {
            checks++; VoiceInput.Available
        })
        assertFalse(MicrophoneAccess.liftsOnRecheck(TalkState.Idle) { checks++; VoiceInput.Available })
        assertEquals("the microphone is checked only for a microphone refusal", 0, checks)
    }
}
