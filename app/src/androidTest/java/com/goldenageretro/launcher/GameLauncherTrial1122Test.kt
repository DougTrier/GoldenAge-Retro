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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LaunchSource
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-32.22, INV-796: a game the library has no system for is refused by an ordinary launch, and a trial from Needs
 * review sends it once under the system the person is trying, through every other check as ever; the trial returns to
 * Needs review and saves no choice. The emulator is a recorder; the journal is this test's own.
 */
@RunWith(AndroidJUnit4::class)
class GameLauncherTrial1122Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal = CapabilityJournal280(context)
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ARoms"
    private val game = UUID.randomUUID().toString()
    private val sent = mutableListOf<Intent>()

    @After fun dispose() = runBlocking { journal.delete() }

    /** One PSP route installed; the game's file is ready but the library has no system for it (null platform). */
    private fun launcher(): GameLauncher {
        val absent = LaunchPreference(null, null, null, 0)
        val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, game, "psp", UUID.randomUUID(), 1, absent, absent)
        return GameLauncher(context, journal.launches, installedVersion = { "1.18.1" }, start = { sent += it },
            routes = { system -> EmulatorRoutes.forSystem(system).filter { it.id == "ppsspp.view" } },
            now = { 1_000L }, sourceOf = { LaunchSource.Ready(tree, "1234-ABCD:Roms/Mystery.iso", "Mystery", null) },
            later = { _, _ -> }, installationIdentity = { "owned-trial1122-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true }, readPreferences = { _, _ -> snapshot },
            readTrialPreferences = { _, _ -> snapshot })
    }

    @Test fun aGameWithNoSystemIsSentOnlyAsTheTrialThePersonAskedFor1122() = runBlocking {
        val target = LaunchTarget(game, "psp")
        assertEquals("an ordinary launch never picks a system", LaunchOutcome.Refused(LaunchOutcome.Reason.Unavailable),
            launcher().launch(target, RETURN_VOICE, null))
        assertEquals(0, sent.size)
        val trial = launcher().trial(target)
        assertTrue("$trial", trial is LaunchOutcome.Sent)
        assertEquals("sent once, to the tried system's emulator", "org.ppsspp.ppsspp", sent.single().component?.packageName)
        val record = journal.launches.latest()!!
        assertEquals("psp", record.platformId)
        assertEquals("back to Needs review", GameLauncher.RETURN_TRIAL, record.returnSurface)
        assertEquals("no emulator choice is saved for the trial", null, journal.launches.choice(game))
    }

    @Test fun aTrialNamingAnEmulatorThatIsNotInstalledSendsNothing1122() = runBlocking {
        val outcome = launcher().trial(LaunchTarget(game, "psp"), routeId = "no.such.route")
        assertTrue("$outcome", outcome is LaunchOutcome.NeedsChoice)
        assertEquals(0, sent.size)
    }
}
