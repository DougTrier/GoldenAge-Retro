/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.launcher.launch.LaunchReport
import com.goldenageretro.launcher.launch.LaunchReports
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LaunchSource
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-32.20, INV-782: every launch leaves a report that shows whether it was handed to its emulator, or what stopped it
 * first (Doug, 2026-11-04: "GoldenAge Retro must always be able to demonstrate whether a launch failure occurred before
 * or after emulator handoff"). An unkept report is kept seven days ("We should only allow a 7 day history unless they
 * choose to save one long term"). The reports live in a folder of this test's own; the emulator is a recorder.
 */
@RunWith(AndroidJUnit4::class)
class LaunchReports1118Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "launch-reports-1118-${UUID.randomUUID()}")
    private val journal = CapabilityJournal280(context)
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ARoms"
    private val psp = LaunchTarget(UUID.randomUUID().toString(), "psp")
    private var clock = 10L * LaunchReports.KEEP_MILLIS

    @After fun dispose() = runBlocking { journal.delete(); folder.deleteRecursively(); Unit }

    private fun reports() = LaunchReports(folder) { clock }

    private fun launcher(installed: (String) -> String?, start: (Intent) -> Unit): GameLauncher {
        val absent = LaunchPreference(null, null, null, 0)
        val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, psp.gameId, psp.platformId, UUID.randomUUID(), 1, absent, absent)
        return GameLauncher(context, journal.launches, installedVersion = installed, start = start,
            routes = { system -> EmulatorRoutes.forSystem(system).filter { it.id == "ppsspp.view" } },
            now = { clock },
            sourceOf = { LaunchSource.Ready(tree, "1234-ABCD:Roms/PSP/Star Racer.iso", "Star Racer", "psp") },
            later = { _, _ -> }, installationIdentity = { "owned-report1118-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true },
            readPreferences = { _, _ -> snapshot }, reports = reports())
    }

    @Test fun aHandedOverLaunchSaysSoAndWhenGoldenageWasBack() = runBlocking {
        val outcome = launcher(installed = { "1.18.1" }, start = { }).launch(psp, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        val report = reports().forGame(psp.gameId).single()
        assertTrue("handed over", report.handedOver)
        assertNull(report.reason)
        assertEquals("org.ppsspp.ppsspp", report.packageName)
        assertEquals("1.18.1", report.version)
        assertEquals("ppsspp.view", report.route)
        assertEquals("Star Racer", report.title)
        assertNotNull("the launch it belongs to", report.launchId)
        // What was sent, never where the file is.
        val sent = report.sent!!
        assertTrue(sent, sent.startsWith(Intent.ACTION_VIEW))
        assertFalse(sent, sent.contains("Star Racer") || sent.contains("1234-ABCD") || sent.contains("Roms"))
        clock += 90_000
        assertNotNull(launcher(installed = { "1.18.1" }, start = { }).returned())
        assertEquals(clock, reports().forGame(psp.gameId).single().returnedMillis)
    }

    @Test fun aRefusedLaunchNamesTheCheckThatStoppedItBeforeHandoff() = runBlocking {
        val outcome = launcher(installed = { "1.18.1" }, start = { throw ActivityNotFoundException() }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Reason.EmulatorRefused, (outcome as LaunchOutcome.Refused).reason)
        val report = reports().forGame(psp.gameId).single()
        assertFalse("not handed over", report.handedOver)
        assertEquals(outcome, report.refusal())
        clock += 1_000
        val none = launcher(installed = { null }, start = { }).launch(psp, RETURN_VOICE, null)
        // The refusal names the platform problem too (since e4120ac, before this release), as GameLauncherTest's
        // withNoEmulatorInstalledNothingIsSent expects (Codex re-audit 6).
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator,
            platformProblem = PlatformLaunchProblem.NoEmulator), none)
        assertEquals(LaunchOutcome.Reason.NoEmulator, reports().forGame(psp.gameId).first().refusal()?.reason)
    }

    private fun report(at: Long, kept: Boolean = false) = LaunchReport(LaunchReports.newId(), psp.gameId, "psp", "Star Racer",
        at, true, null, null, "PPSSPP", "org.ppsspp.ppsspp", "1.18.1", "ppsspp.view", null, null, kept = kept)

    /**
     * The pre-audit sweep before Codex release re-audit 15: a report that cannot be read just now, which may be one
     * the person chose to keep, is never pruned; one that reads but is not a report still is.
     */
    @Test fun aReportThatCannotBeReadForNowIsNeverPruned() {
        val store = reports()
        val kept = report(clock - 2 * LaunchReports.KEEP_MILLIS, kept = true)
        assertTrue(store.write(kept))
        val file = File(folder, "${kept.id}.json")
        try {
            check(file.setReadable(false, false))
            org.junit.Assume.assumeTrue("the device refuses the app its own unreadable file", !file.canRead())
            store.prune()
            assertTrue("a report that cannot be read just now stays", file.exists())
        } finally {
            file.setReadable(true, true)
        }
        assertEquals(listOf(kept.id), store.forGame(psp.gameId).map { it.id })
    }

    @Test fun sevenDaysAreKeptUnlessThePersonKeepsOne() {
        val store = reports()
        val old = report(clock - LaunchReports.KEEP_MILLIS - 1)
        val recent = report(clock - LaunchReports.KEEP_MILLIS + 60_000)
        val keptOld = report(clock - 30 * LaunchReports.KEEP_MILLIS, kept = true)
        for (r in listOf(old, recent, keptOld)) assertTrue(store.write(r))
        assertEquals(setOf(recent.id, keptOld.id), store.forGame(psp.gameId).map { it.id }.toSet())
        // Letting the kept one go returns it to the seven days, and it is older than that.
        assertTrue(store.keep(keptOld.id, false))
        assertEquals(listOf(recent.id), store.forGame(psp.gameId).map { it.id })
        // Kept today, it outlives the seven days.
        assertTrue(store.keep(recent.id, true))
        clock += 2 * LaunchReports.KEEP_MILLIS
        assertEquals(listOf(recent.id), store.forGame(psp.gameId).map { it.id })
    }

    @Test fun aBusyWeekNeverFillsTheDrive() {
        val store = reports()
        repeat(LaunchReports.MAX_UNKEPT + 5) { assertTrue(store.write(report(clock - it))) }
        assertEquals(LaunchReports.MAX_UNKEPT, store.forGame(psp.gameId).size)
        assertEquals("the newest are the ones kept", clock, store.forGame(psp.gameId).first().atMillis)
        // A torn write or an unreadable file is cleared, never read as a report.
        File(folder, "torn.next").writeText("{")
        File(folder, "bad.json").writeText("not a report")
        store.prune()
        assertFalse(File(folder, "torn.next").exists() || File(folder, "bad.json").exists())
    }
}
