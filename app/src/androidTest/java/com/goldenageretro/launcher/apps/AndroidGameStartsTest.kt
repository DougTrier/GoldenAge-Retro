/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.ActivityNotFoundException
import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.persistence.providers.AndroidGameLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-501 (baseline 569 slice 5): an installed game starts only while Goldenage is in front, its exact component is
 * checked again immediately before Android is asked, and Android's refusals come back as results, never as a crash.
 * The platform case hands Goldenage's own launcher activity to LauncherApps, as a game's would be.
 */
class AndroidGameStartsTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = AndroidGameLocator(context.packageName, MainActivity::class.java.name,
        (context.getSystemService(Context.USER_SERVICE) as UserManager).getSerialNumberForUser(Process.myUserHandle()))

    /** Records every call in order; what it answers and throws is set by the test. */
    private class RecordingPort(var startable: Boolean = true, var thrown: Exception? = null) : AndroidGameStartPort {
        val calls = mutableListOf<String>()
        override fun startable(locator: AndroidGameLocator): Boolean { calls += "check"; return startable }
        override fun start(locator: AndroidGameLocator) { calls += "start"; thrown?.let { throw it } }
    }

    @Test fun aGameStartsOnlyWhileGoldenageIsInFront() {
        val port = RecordingPort()
        assertEquals(AndroidGameStart.Refused(AndroidGameRefusal.NOT_IN_FRONT),
            AndroidGameStarts(port) { false }.start(own))
        assertEquals("nothing checked or started", emptyList<String>(), port.calls)
    }

    @Test fun theComponentIsCheckedAgainImmediatelyBeforeStarting() {
        val gone = RecordingPort(startable = false)
        assertEquals(AndroidGameStart.Refused(AndroidGameRefusal.UNAVAILABLE), AndroidGameStarts(gone) { true }.start(own))
        assertEquals("checked, never started", listOf("check"), gone.calls)
        val present = RecordingPort()
        assertEquals(AndroidGameStart.HandoffSent, AndroidGameStarts(present) { true }.start(own))
        assertEquals("checked, then started", listOf("check", "start"), present.calls)
    }

    @Test fun androidsRefusalsAreReturnedNotThrown() {
        val cases = mapOf(
            SecurityException("not allowed") to AndroidGameRefusal.NOT_ALLOWED,
            ActivityNotFoundException("gone") to AndroidGameRefusal.UNAVAILABLE,
            IllegalStateException("failed") to AndroidGameRefusal.FAILED,
        )
        for ((thrown, reason) in cases) {
            assertEquals(thrown.javaClass.simpleName, AndroidGameStart.Refused(reason),
                AndroidGameStarts(RecordingPort(thrown = thrown)) { true }.start(own))
        }
    }

    @Test fun androidStartsTheExactInstalledActivityAndRefusesWhatCannotStart() {
        val starts = AndroidGameStarts(PlatformAndroidGameStartPort(context)) { true }
        val missing = AndroidGameLocator("games.not.installed", "games.not.installed.Main", own.userSerial)
        assertEquals("an app that is not installed", AndroidGameStart.Refused(AndroidGameRefusal.UNAVAILABLE),
            starts.start(missing))
        assertEquals("another profile is never started", AndroidGameStart.Refused(AndroidGameRefusal.UNAVAILABLE),
            starts.start(own.copy(userSerial = own.userSerial + 1)))
        assertEquals("an activity that is not its launcher entry", AndroidGameStart.Refused(AndroidGameRefusal.UNAVAILABLE),
            starts.start(own.copy(activityName = "com.goldenageretro.launcher.NoSuchActivity")))
        // Another package's launcher entry stands in for a game: starting Goldenage itself here would end mid-start with
        // the test and count against its own start guard.
        val settings = AndroidGameLocator(SETTINGS, "$SETTINGS.Settings", own.userSerial)
        try {
            assertEquals(AndroidGameStart.HandoffSent, starts.start(settings))
            assertTrue("Android brought the exact activity to the front", resumed(settings))
        } finally {
            shell("input keyevent KEYCODE_HOME")
        }
    }

    private fun resumed(locator: AndroidGameLocator): Boolean {
        val end = SystemClock.elapsedRealtime() + 10_000
        val shortName = locator.activityName.removePrefix(locator.packageName)
        while (SystemClock.elapsedRealtime() < end) {
            if (shell("dumpsys activity activities").lines().any {
                    it.contains("ResumedActivity") && it.contains("${locator.packageName}/") &&
                        (it.contains(shortName) || it.contains(locator.activityName))
                }) return true
            SystemClock.sleep(200)
        }
        return false
    }

    private companion object {
        const val SETTINGS = "com.android.settings"
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
        .bufferedReader().use { it.readText() }
}
