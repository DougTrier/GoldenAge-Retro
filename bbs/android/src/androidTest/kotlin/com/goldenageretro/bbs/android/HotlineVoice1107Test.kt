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

package com.goldenageretro.bbs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The hotline speaks on a device with Android's speech engine (INV-755). Found on the Thor, 2026-11-03: Google's engine
 * is installed and visible, yet the call said "This device has no speech voice". On a disposable emulator with the
 * same engine; the message here is short.
 */
@RunWith(AndroidJUnit4::class)
class HotlineVoice1107Test {
    @Test fun theHotlineSpeaksWithTheDevicesEngine() {
        val voice = HotlineVoice(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertTrue("the hotline found no voice", runBlocking { voice.speak("This is the Goldenage Retro hotline.") })
        } finally {
            voice.release()
        }
    }

    /**
     * INV-756: an engine Android would not pick by itself is still used. On the Thor, Google's engine came from Play, none
     * was preinstalled and no default was set, so Android's own choice found nothing; here that choice is skipped.
     */
    @Test fun theHotlineSpeaksWithAnInstalledEngineWhenAndroidPicksNone() {
        val voice = HotlineVoice(InstrumentationRegistry.getInstrumentation().targetContext, androidPicksFirst = false)
        try {
            assertTrue("no installed engine was tried", runBlocking { voice.speak("This is the Goldenage Retro hotline.") })
        } finally {
            voice.release()
        }
    }
}
