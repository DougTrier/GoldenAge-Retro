/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.recovery.StartupShedding
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.StartupLevel
import com.goldenageretro.launcher.recovery.RecoveryScreen
import com.goldenageretro.launcher.recovery.StartupGuard
import com.goldenageretro.launcher.recovery.StartupOnce
import com.goldenageretro.launcher.recovery.StartupPreparation
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The start-up safety net (INV-23, IMPLEMENTATION-BASELINE-54): the counter and the minimal screen. */
@RunWith(AndroidJUnit4::class)
class StartupGuardTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "startup-test-${UUID.randomUUID()}")

    @After fun cleanUp() { directory.deleteRecursively() }

    /**
     * This activity's own counted start has finished: the shell is drawn and its verified start has reset the count. A
     * start counts itself before its shell can draw, so a zero read after that frame is this start's verification, not
     * an earlier value (baseline 538: written before that, a test's count could be reset under it).
     */
    private fun awaitThisStartVerified(real: StartupGuard) {
        ui.waitUntil(30_000) { ui.onAllNodes(hasText(context.getString(R.string.settings))).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10_000) { real.read() == 0 }
    }

    /**
     * A new app process, as far as start-up can tell (baseline 538). Since 9502eda1 a start's preparation is kept for the
     * whole process in StartupPreparation beside StartupOnce, so recreating an activity is by design not a new start
     * (INV-23: the first activity of a process counts a start; later ones in it do not), and resetting StartupOnce alone
     * no longer reaches a new start. The instrumentation cannot restart its own process, so this forgets exactly that
     * per-process state, under the preparation's own lock so no preparation, retry or verification is in flight, and
     * fails by name if the preparation holds a per-process variable this does not know about. Test-only reflection; the
     * product offers no reset and gains none.
     */
    private fun forgetThisProcessStart() {
        val type = StartupPreparation::class.java
        val variables = type.declaredFields.filter {
            !it.isSynthetic && java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                !java.lang.reflect.Modifier.isFinal(it.modifiers)
        }.map { it.name }.toSet()
        assertEquals("prerequisite: the per-process start state forgotten here is all of it", PER_PROCESS, variables)
        val lock = type.getDeclaredField("lock").apply { isAccessible = true }.get(null) as Mutex
        runBlocking {
            lock.withLock {
                for (name in variables) type.getDeclaredField(name).apply { isAccessible = true }.set(null, null)
                StartupOnce.level = null
                StartupOnce.restored = false
            }
        }
    }

    @Test fun eachFailedStartIsCountedAndTheFifthOpensTheMinimalScreen() {
        val guard = StartupGuard(directory)
        val levels = (1..6).map { guard.begin() }
        assertEquals(listOf(StartupLevel.Normal, StartupLevel.Normal, StartupLevel.NoTheme, StartupLevel.NoProjection,
            StartupLevel.LastKnownGood, StartupLevel.Minimal), levels)
        assertEquals(6, guard.read())
    }

    @Test fun onlyAVerifiedStartEndsTheRun() {
        val guard = StartupGuard(directory)
        repeat(4) { guard.begin() }
        assertTrue(guard.succeeded())
        assertEquals(0, guard.read())
        assertEquals(StartupLevel.Normal, guard.begin())
    }

    @Test fun tryAgainAllowsOneAttemptBeforeTheMinimalScreenReturns() {
        val guard = StartupGuard(directory)
        repeat(6) { guard.begin() }
        assertTrue(guard.oneMoreTry())
        assertEquals("the one more try runs", StartupLevel.LastKnownGood, guard.begin())
        assertEquals("a further failure is straight back to the minimal screen", StartupLevel.Minimal, guard.begin())
    }

    @Test fun anUnreadableOrUnwritableCountOpensTheMinimalScreen() {
        directory.mkdirs()
        File(directory, "startup-failures").writeText("not a number")
        assertEquals("unreadable", StartupLevel.Minimal, StartupGuard(directory).begin())
        File(directory, "startup-failures").delete()
        File(directory, "startup-failures").mkdirs()
        assertEquals("a folder where the count belongs", StartupLevel.Minimal, StartupGuard(directory).begin())
        val blocked = File(context.cacheDir, "startup-blocked-${UUID.randomUUID()}").apply { writeText("a file, not a folder") }
        try {
            assertEquals("nowhere to keep the count", StartupLevel.Minimal, StartupGuard(File(blocked, "inside")).begin())
        } finally { blocked.delete() }
    }

    /** The minimal screen shows its way out at the Odin's size, and Try again is the first choice. */
    @Test fun theMinimalScreenAlwaysOffersAWayOut() {
        var tried = 0
        ui.activityRule.scenario.onActivity { it.setContent { Box(Modifier.requiredSize(832.dp, 426.dp).testTag("screen")) {
            RecoveryScreen(tryAgain = { tried++ }) } } }
        ui.waitForIdle()
        val area = ui.onNodeWithTag("screen").fetchSemanticsNode()
        for (id in listOf(R.string.recovery_try_again, R.string.recovery_change_home, R.string.recovery_android_settings, R.string.recovery_app_info)) {
            val node = ui.onNodeWithText(context.getString(id)).fetchSemanticsNode()
            assertTrue("${context.getString(id)} in view", node.positionInRoot.y + node.size.height <= area.positionInRoot.y + area.size.height)
        }
        ui.onNode(hasText(context.getString(R.string.recovery_try_again))).performClick()
        ui.waitForIdle()
        assertEquals(1, tried)
    }

    /**
     * Level 2 (baseline 56): after three failed starts the app opens with the library paused, reads none of it, keeps Apps
     * and Settings, verifies the start, and the next start loads the library again.
     */
    @Test fun afterThreeFailedStartsTheLibraryIsPausedForOneStart() {
        val real = StartupGuard(context.noBackupFilesDir)
        try {
            awaitThisStartVerified(real)
            File(context.noBackupFilesDir, "startup-failures").writeText("3")
            forgetThisProcessStart()
            ui.activityRule.scenario.recreate()
            ui.waitUntil(10_000) { ui.onAllNodes(hasText(context.getString(R.string.paused_title))).fetchSemanticsNodes().isNotEmpty() }
            assertTrue("the browser is not shown", ui.onAllNodes(hasText(context.getString(R.string.browser_search))).fetchSemanticsNodes().isEmpty())
            assertTrue("Apps and Settings stay", ui.onAllNodes(hasText(context.getString(R.string.apps))).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodes(hasText(context.getString(R.string.settings))).fetchSemanticsNodes().isNotEmpty())
            ui.waitUntil(10_000) { real.read() == 0 }
            forgetThisProcessStart()
            ui.activityRule.scenario.recreate()
            ui.waitUntil(10_000) { ui.onAllNodes(hasText(context.getString(R.string.browser_search))).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            real.succeeded(); forgetThisProcessStart()
        }
    }

    /**
     * Level 3 (baseline 56): after four failed starts the last good generation is restored when a newer one replaced it
     * (here none has, so nothing changes), the app opens with the library paused, and the verified start records the
     * generation in use as known good.
     */
    @Test fun afterFourFailedStartsLevelThreeRunsAndTheStartRecordsTheKnownGoodGeneration() {
        val real = StartupGuard(context.noBackupFilesDir)
        val active = com.goldenageretro.persistence.KnownGoodGeneration.active(context)
        try {
            awaitThisStartVerified(real)
            File(context.noBackupFilesDir, "known-good-generation").delete()
            File(context.noBackupFilesDir, "startup-failures").writeText("4")
            forgetThisProcessStart()
            ui.activityRule.scenario.recreate()
            ui.waitUntil(20_000) { ui.onAllNodes(hasText(context.getString(R.string.paused_title))).fetchSemanticsNodes().isNotEmpty() }
            assertEquals("nothing older, so the generation is unchanged", active, com.goldenageretro.persistence.KnownGoodGeneration.active(context))
            ui.waitUntil(10_000) { real.read() == 0 }
            ui.waitUntil(10_000) { com.goldenageretro.persistence.KnownGoodGeneration.recorded(context.noBackupFilesDir) == active }
        } finally {
            real.succeeded(); forgetThisProcessStart()
        }
    }

    @Test fun eachLevelShedsOnlyWhatItShould() {
        assertEquals(false, StartupShedding.libraryPaused(StartupLevel.Normal))
        assertEquals(false, StartupShedding.libraryPaused(StartupLevel.NoTheme))
        assertEquals(true, StartupShedding.libraryPaused(StartupLevel.NoProjection))
        assertEquals(true, StartupShedding.libraryPaused(StartupLevel.LastKnownGood))
    }

    /** The whole app: after five failed starts it opens the minimal screen, and Try again opens the normal app once more. */
    @Test fun afterFiveFailedStartsTheAppOpensTheMinimalScreen() {
        val real = StartupGuard(context.noBackupFilesDir)
        try {
            awaitThisStartVerified(real)
            File(context.noBackupFilesDir, "startup-failures").writeText("5")
            forgetThisProcessStart()
            ui.activityRule.scenario.recreate()
            ui.waitUntil(10_000) { ui.onAllNodes(hasText(context.getString(R.string.recovery_title))).fetchSemanticsNodes().isNotEmpty() }
            assertTrue("nothing of the normal app is shown", ui.onAllNodes(hasText(context.getString(R.string.settings))).fetchSemanticsNodes().isEmpty())
            ui.onNode(hasText(context.getString(R.string.recovery_try_again))).performClick()
            ui.waitUntil(10_000) { ui.onAllNodes(hasText(context.getString(R.string.settings))).fetchSemanticsNodes().isNotEmpty() }
            // The normal app then verifies its start and ends the run.
            ui.waitUntil(10_000) { real.read() == 0 }
        } finally {
            real.succeeded(); forgetThisProcessStart()
        }
    }

    private companion object {
        /** StartupPreparation's per-process variables (9502eda1): the prepared start and the verified one. */
        val PER_PROCESS = setOf("prepared", "verified")
    }
}
