/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule

/**
 * Live proof on a real device (IMPLEMENTATION-BASELINE-52 decision 4): our side only. It chooses the first game of a system
 * from voice results through the real screen, checks the launch was recorded and dispatched to that system's emulator in
 * its own task, then waits while the person plays; they leave the game any way they like and tap the Goldenage icon, and
 * the return is handled once. Skipped wherever the system's games or emulator are missing (every disposable emulator).
 */
internal abstract class OdinLaunchProof(private val system: String, private val query: String, private val emulator: String) {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    protected fun prove() {
        val library = runBlocking { SearchLibrary.read(context) }
        assumeTrue("needs a $system game", library is SearchLibraryRead.Ready &&
            library.games.any { SearchLibrary.canonicalSystem(it.platformId) == system })
        assumeTrue("needs $emulator", runCatching { context.packageManager.getPackageInfo(emulator, 0) }.isSuccess)
        ui.activityRule.scenario.onActivity { it.setContent { VoiceScreen(theme, restoreQuery = query) } }
        ui.waitUntil(30_000) { ui.onAllNodes(hasClickAction() and hasText("1")).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(hasClickAction() and hasText("1"))[0].performClick()
        // The waits pump the test's main dispatcher, which the v2 Compose rule installs in place of the real one.
        try {
            ui.waitUntil(30_000) { ui.activityRule.scenario.state != Lifecycle.State.RESUMED }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            val record = runBlocking { GameLaunches.open(context).latest() }
            throw AssertionError("the emulator never came to the front; record=$record", timeout)
        }
        // Marked sent just after the emulator is started; wait for that mark rather than race it.
        ui.waitUntil(10_000) { runBlocking { GameLaunches.open(context).latest() }?.state == LaunchState.Dispatched }
        val sent = runBlocking { GameLaunches.open(context).latest() }
        assertNotNull(sent)
        assertEquals(LaunchState.Dispatched, sent!!.state)
        assertEquals(emulator, sent.emulatorPackage)
        assertEquals(system, sent.platformId)
        // The person plays, leaves the game any way they like, then taps the Goldenage icon; up to ten minutes.
        ui.waitUntil(600_000) { ui.activityRule.scenario.state == Lifecycle.State.RESUMED }
        val returned = runBlocking { GameLauncher.open(context).returned() }
        assertEquals(sent.launchId, returned?.launchId)
        assertNull("handled once, never replayed", runBlocking { GameLauncher.open(context).returned() })
    }
}
