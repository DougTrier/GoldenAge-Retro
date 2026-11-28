/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.PlayLane
import com.goldenageretro.launcher.launch.PlayObserver
import com.goldenageretro.launcher.launch.PlaySessions
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.PlayEnding
import com.goldenageretro.persistence.PlayQuality
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real screen observer (baseline 525; IMP-10.01, INV-34, INV-404): a session opened through [PlaySessions.open], the
 * launcher's own path, over a uniquely named disposable journal, with the device's clocks and its real screen. The
 * screen is turned off and on with Android's sleep and wake keys; both changes must reach the session as marks read at
 * their receipt, and the start, both marks and the return must carry one boot and one process identity, so the
 * session is fully measured. The emulator is replaced by a recorder of what would be started. Nothing on the device
 * changes but its screen, which is left on as it was found; the keyguard is dismissed only where no PIN guards it.
 *
 * Run as its own instrumentation invocation: the observer is registered once per process, for the store of the first
 * dispatch prepared in it, and is never unregistered.
 */
@RunWith(AndroidJUnit4::class)
class PlayObserverScreenTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val power = requireNotNull(context.getSystemService(PowerManager::class.java))
    private val journal = HistoryJournal(context)
    private val sent = Collections.synchronizedList(mutableListOf<Intent>())
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ARoms"
    private val psp = LaunchTarget(UUID.randomUUID().toString(), "psp")

    @After fun restore(): Unit = runBlocking {
        try {
            wake()
            shell("wm dismiss-keyguard")
        } finally {
            PlayLane.settled()
            journal.delete()
        }
    }

    @Test fun theRealObserverMarksTheScreenGoingOffAndOnInOneProcess(): Unit = runBlocking {
        assertFalse("another store already holds this process's screen observer; run this test in a separate " +
            "instrumentation invocation", observerRegistered())
        wake()
        val sessions = PlaySessions.open(context, journal.launches)
        val launcher = launcher(sessions)
        val outcome = launcher.launch(psp, RETURN_LIBRARY, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent && outcome.returnRecorded)
        assertTrue("the launch registered the observer before its reading", observerRegistered())
        assertNotNull("this device gives no boot count, so no session on it can be measured", sessions.now()?.boot)
        val launchId = requireNotNull(journal.launches.latest()).launchId
        val history = journal.launches.history()
        suspend fun marks(): Int? { sessions.settled(); return history.session(launchId)?.marks }
        assertEquals("open, with no marks yet", 0, marks())

        shell("input keyevent KEYCODE_SLEEP")
        assertTrue("the screen went off", within(WAIT) { !power.isInteractive })
        assertTrue("the screen-off reached the session", within(WAIT) { marks() == 1 })
        wake()
        assertTrue("the screen-on reached the session", within(WAIT) { marks() == 2 })

        assertEquals(launchId, launcher.returned()?.launchId)
        sessions.settled()
        val closed = requireNotNull(history.session(launchId))
        assertEquals(PlayEnding.Returned, closed.ending)
        assertFalse(closed.marksLost)
        val credit = requireNotNull(closed.credit)
        // Measured only when the start, both marks and the return share one boot and one process, each mark was read
        // in the state it announces, and the device stayed awake while the screen was on.
        assertEquals("$credit", PlayQuality.Measured, credit.quality)
        assertEquals(0L, credit.uncertainMillis)
        assertTrue("$credit", credit.activeMillis > 0)
        val marks = journal.rows("SELECT kind, interactive, process FROM history_mark WHERE sessionId='$launchId' " +
            "ORDER BY ordinal")
        assertEquals(listOf("screen_off", "screen_on"), marks.map { it[0] })
        assertEquals("each read in the state it announces", listOf("0", "1"), marks.map { it[1] })
        val ends = journal.rows("SELECT startProcess, endProcess FROM history_session WHERE sessionId='$launchId'").single()
        assertEquals("one process identity throughout", setOf(ends[0]), (marks.map { it[2] } + ends).toSet())
    }

    /** The real launcher with every installation fact supplied, so the one PPSSPP route is sent. */
    private fun launcher(sessions: PlaySessions): GameLauncher {
        val absent = LaunchPreference(null, null, null, 0)
        val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, psp.gameId, psp.platformId, UUID.randomUUID(), 1, absent, absent)
        return GameLauncher(context, journal.launches, installedVersion = { "1.18.1" }, start = { sent += it },
            routes = { system -> EmulatorRoutes.forSystem(system).filter { it.id == "ppsspp.view" } },
            now = { 1_000L },
            sourceOf = { LaunchSource.Ready(tree, "1234-ABCD:Roms/PSP/Star Racer.iso", "Star Racer", "psp") },
            later = { _, _ -> }, installationIdentity = { "owned-history525-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true },
            readPreferences = { _, _ -> snapshot }, sessions = sessions)
    }

    /**
     * Turns the screen on: the wake key first, then the power key only while the device is still asleep, because the
     * power key toggles (the Odin ignores the wake key, 2026-10-10).
     */
    private suspend fun wake() {
        if (power.isInteractive) return
        shell("input keyevent KEYCODE_WAKEUP")
        if (!within(3_000) { power.isInteractive }) shell("input keyevent KEYCODE_POWER")
        assertTrue("the screen came on", within(WAIT) { power.isInteractive })
    }

    /** Whether [done] held within [millis] of the clock that counts sleep, checked every tenth of a second. */
    private suspend fun within(millis: Long, done: suspend () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + millis
        while (!done()) {
            if (SystemClock.elapsedRealtime() >= deadline) return false
            delay(100)
        }
        return true
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    /** This process's observer flag, read only: whether some dispatch already registered the screen observer. */
    private fun observerRegistered(): Boolean =
        (PlayObserver::class.java.getDeclaredField("registered").apply { isAccessible = true }.get(null) as AtomicBoolean).get()

    private companion object {
        /** Longest wait for the screen or a mark, on a slow device. */
        const val WAIT = 10_000L
    }
}
