/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.os.StrictMode
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-856: composing the streaming settings reads the destinations' file off the main thread. StrictMode reports
 * every disk read on the main thread while the panel composes; none may come from [StreamDestinations]. Nothing is
 * written: the test only opens the panel.
 */
@RunWith(AndroidJUnit4::class)
class StreamingMainThreadTest {
    @get:Rule val ui = createComposeRule()

    @Test fun composingTheStreamingSettingsReadsNoFileOnTheMainThread() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val fromStore = CopyOnWriteArrayList<String>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var previous: StrictMode.ThreadPolicy
        instrumentation.runOnMainSync {
            previous = StrictMode.getThreadPolicy()
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder(previous).detectDiskReads().detectDiskWrites()
                .penaltyListener({ it.run() }) { violation ->
                    if (violation.stackTrace.any { it.className.startsWith(StreamDestinations::class.java.name) }) {
                        fromStore += violation.javaClass.simpleName
                    }
                }.build())
        }
        try {
            ui.setContent {
                val content = rememberStreamingContent874(theme) { }
                content.destinations()
            }
            ui.waitForIdle()
        } finally {
            instrumentation.runOnMainSync { StrictMode.setThreadPolicy(previous) }
        }
        assertTrue("the destinations' file was read on the main thread: $fromStore", fromStore.isEmpty())
    }
}
