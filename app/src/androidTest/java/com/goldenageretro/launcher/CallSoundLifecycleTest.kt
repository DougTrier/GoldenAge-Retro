/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.CallSounds
import com.goldenageretro.bbs.ConnectPacing.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** INV-213: actual queued audio work cannot survive the call screen leaving (baseline 96). */
@RunWith(AndroidJUnit4::class)
class CallSoundLifecycleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun queuedPlaybackAfterLeavingCannotRestartAndReleaseCannotBeReopened() {
        val sounds = CallSounds(context)
        val ready = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            sounds.prepare()
            sounds.play(Phase.RINGING)
            val queued = executor.submit {
                ready.countDown()
                check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS))
                repeat(100) { sounds.play(Phase.HANDSHAKE) }
            }
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS))
            sounds.setForeground(false)
            assertEquals(null, CallSounds.nowPlaying)
            resume.countDown()
            queued.get(10, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("late IO work stays silent", null, CallSounds.nowPlaying)
            sounds.setForeground(true)
            sounds.play(Phase.RINGING)
            assertEquals(Phase.RINGING, CallSounds.nowPlaying)
            sounds.release()
            sounds.setForeground(true)
            sounds.play(Phase.HANDSHAKE)
            assertEquals("disposed screen cannot reopen playback", null, CallSounds.nowPlaying)
        } finally {
            resume.countDown()
            executor.shutdownNow()
            sounds.release()
        }
    }

}
