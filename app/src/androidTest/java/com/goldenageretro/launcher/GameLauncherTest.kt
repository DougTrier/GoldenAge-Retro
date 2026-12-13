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
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.launch.CorePresence
import com.goldenageretro.launcher.launch.EmulatorRoute
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchReports
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.launcher.launch.Handoff
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.PREPARATION_BUDGET_MS
import com.goldenageretro.launcher.launch.SHARE_ANSWER_MS
import com.goldenageretro.launcher.launch.keptCopyProof
import com.goldenageretro.launcher.storage.CopyStart
import com.goldenageretro.launcher.storage.GameCopies
import com.goldenageretro.launcher.storage.keptCopiesOffered
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.setup.PreLaunchGateDecision
import com.goldenageretro.launcher.setup.PreLaunchReview
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import java.io.File
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Launching a game (IMPLEMENTATION-BASELINE-52): one deliberate dispatch through the emulator's public route, recorded
 * before it is sent; every failure stays inside the launcher and is attributed honestly (INV-177, INV-18, INV-21).
 * The emulator is replaced by a recorder of what would be started; the launch record is a real store of this test's own.
 */
@RunWith(AndroidJUnit4::class)
class GameLauncherTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    // This test's own journal, never the app's: a record another test or a real launch left must never decide a result.
    private val journal = CapabilityJournal280(context)
    private val launches get() = journal.launches
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ARoms"
    private val psp = LaunchTarget(UUID.randomUUID().toString(), "psp")
    private val ready: suspend (String) -> LaunchSource =
        { LaunchSource.Ready(tree, "1234-ABCD:Roms/PSP/Star Racer.iso", "Star Racer", "psp") }

    @After fun dispose() = runBlocking { journal.delete() }


    @Test fun uae4armRefusalsDescribeTheSelectedFileInsteadOfAnotherEmulatorsPackage() = runBlocking {
        val target = LaunchTarget(UUID.randomUUID().toString(), "amiga")
        var started = 0
        for ((extension, reason) in listOf("uae" to LaunchOutcome.Reason.NeedsDeviceStorage,
            "adf" to LaunchOutcome.Reason.UnsupportedFormat, "unknown" to LaunchOutcome.Reason.UnsupportedFormat)) {
            val source = LaunchSource.Ready("content://fixture.cloud/tree/games", "games/Amiga.$extension",
                "Amiga", "amiga")
            val outcome = launcher(installed = { if (it == "atua.anddev.uae4arm") "1.0" else null },
                source = { source }, choice = "uae4arm.uae", target = target, start = { started++ })
                .launch(target, RETURN_VOICE, null)
            assertEquals(extension, reason, (outcome as LaunchOutcome.Refused).reason)
            assertEquals("nothing sent", 0, started)
            assertNull("nothing prepared", launches.latest())
        }
    }

    /** A RetroArch core read as present: its own cores directory and a full-bytes digest, never a real device's core. */
    private fun verifiedCore(route: EmulatorRoute): CorePresence = (route.handoff as? Handoff.RetroArchCore)?.let {
        CorePresence.Verified("/data/user/0/${route.packageName}/cores/${it.fileName}", "a".repeat(64))
    } ?: CorePresence.Unknown

    /** True once this test's journal holds a prepared, unsent launch: the window between preparing and sending. */
    private suspend fun preparing() = launches.latest()?.state == LaunchState.Preparing

    /**
     * The launcher as a game reaches it (baseline 264): every emulator [installed] answers for is installed with an
     * available entry point, RetroArch's cores are present, and the game's emulator is [choice], saved with the
     * fingerprint its installation has now, as the Play-with sheet saves it. With several installed emulators and none
     * chosen the player is asked, so the cases below that send a game first have one chosen. Nothing is read from an
     * emulator actually installed on the test device.
     */
    private suspend fun launcher(installed: (String) -> String? = { "1.18.1" }, start: (Intent) -> Unit = {},
        source: suspend (String) -> LaunchSource = ready, choice: String? = "ppsspp.view", target: LaunchTarget = psp,
        reports: LaunchReports? = null, later: (Long, () -> Unit) -> Unit = { _, _ -> }, preferences: LaunchChoiceSnapshot? = null,
        budget: Long = PREPARATION_BUDGET_MS, resolve: (suspend (LaunchChoiceCommand) -> LaunchChoiceResult)? = null,
        entry: (EmulatorRoute) -> Boolean = { true }, access: (String) -> Boolean = { true },
        present: (String, String) -> Boolean? = { _, _ -> true },
        preferencesNow: (suspend (LaunchChoiceSnapshot) -> LaunchChoiceSnapshot)? = null,
        // No kept copy unless a case gives one (baseline 617), so every other case reads its original as before.
        copy: (String, String, String, Boolean?) -> Pair<String, String>? = { _, _, _, _ -> null },
        // A kept copy a case gives is still the one verified unless the case says not (Codex re-audit 8).
        copyStill: (String, Pair<String, String>) -> Boolean = { _, _ -> true },
        graphics: suspend (EmulatorRoute) -> Boolean = { false },
        // Not on a network share unless a case says so (baseline 1141), and a share answers unless a case says not.
        onShare: (String, String) -> Boolean = { _, _ -> false },
        answers: (String, String) -> Boolean = { _, _ -> true },
        // One screen unless a case gives a games screen; a start on a screen is recorded as the case says.
        screen: suspend (String, String) -> Int? = { _, _ -> null },
        startOn: (Intent, Int) -> Unit = { intent, _ -> start(intent) },
        // A trial reads the same choices as an ordinary launch unless a case says otherwise.
        trialChoices: (suspend (LaunchChoiceSnapshot) -> LaunchChoiceSnapshot)? = null): GameLauncher {
        fun build(snapshot: LaunchChoiceSnapshot) = GameLauncher(context, launches, installedVersion = installed, start = start,
            routes = EmulatorRoutes::forSystem, now = { 1_000L }, sourceOf = source, later = later,
            installationIdentity = { name -> installed(name)?.let { "owned-launch52-$name" } }, holdsAccess = access,
            documentExists = present, entryPointAvailable = entry,
            corePresence = { verifiedCore(it) }, readPreferences = { _, _ -> preferencesNow?.invoke(snapshot) ?: snapshot },
            resolveChoice = resolve, preparationBudgetMs = budget, copyFor = copy,
            // The copy check reads the copy record and storage, never on the main thread (Codex release re-audit 10).
            copyUnchanged = { game, kept ->
                check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                    "the kept-copy check ran on the main thread"
                }
                copyStill(game, kept)
            },
            reports = reports, graphicsPause = graphics, shareGame = onShare, shareAnswers = answers, gamesScreen = screen,
            startOn = startOn, readTrialPreferences = { _, _ -> trialChoices?.invoke(snapshot) ?: snapshot })
        if (preferences != null) return build(preferences)
        val absent = LaunchPreference(null, null, null, 0)
        val none = LaunchChoiceSnapshot(UUID.randomUUID(), 1, target.gameId, target.platformId, UUID.randomUUID(), 1, absent, absent)
        if (choice == null) return build(none)
        val offered = (build(none).readOptions(target) as? OptionsOutcome.Ready)?.choices?.options.orEmpty()
        // A chosen emulator no longer installed keeps the fingerprint it was saved with; it can never match a current one.
        val fingerprint = offered.singleOrNull { it.routeId == choice }?.fingerprint ?: "launch52-removed-installation"
        return build(none.copy(game = LaunchPreference(choice, fingerprint, false, 1)))
    }

    /**
     * The two refusal cases below provide the current choice/capability prerequisites explicitly (398). Their
     * original source, durable journal and refusal/no-send assertions remain; no real installed emulator is inferred.
     */
    private fun refusalFixture(installed: (String) -> String?, start: (Intent) -> Unit): GameLauncher {
        val absent = LaunchPreference(null, null, null, 0)
        val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, psp.gameId, psp.platformId, UUID.randomUUID(), 1, absent, absent)
        return GameLauncher(context, launches, installedVersion = installed, start = start,
            routes = { system -> EmulatorRoutes.forSystem(system).filter { it.id == "ppsspp.view" } },
            now = { 1_000L }, sourceOf = ready, later = { _, _ -> },
            installationIdentity = { "owned-refusal398-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true },
            readPreferences = { _, _ -> snapshot })
    }

    private val gamecube = LaunchTarget(UUID.randomUUID().toString(), "gamecube")

    /** Baseline890: the graphics stop precedes durable launch preparation and any recorder handoff. */
    @Test fun aGraphicsPausePreparesAndDispatchesNothing() = runBlocking {
        var started = 0
        var checked = 0
        val before = launches.latest()
        val outcome = launcher(start = { started++ }, graphics = {
            checked++
            assertEquals("ppsspp.view", it.id)
            true
        }).launch(psp, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Refused &&
            outcome.reason == LaunchOutcome.Reason.GraphicsPaused)
        assertEquals(1, checked)
        assertEquals(0, started)
        assertEquals(before, launches.latest())
    }

    /** An absent graphics stop leaves the existing route, identity and single dispatch intact. */
    @Test fun anUnpausedGraphicsCheckStillDispatchesTheExactGameOnce() = runBlocking {
        val sent = mutableListOf<Intent>()
        var checked = 0
        val outcome = launcher(start = { sent += it }, graphics = { checked++; false })
            .launch(psp, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        assertEquals(1, checked)
        assertEquals("org.ppsspp.ppsspp", sent.single().component?.packageName)
        assertEquals(DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree),
            "1234-ABCD:Roms/PSP/Star Racer.iso"), sent.single().data)
        assertEquals(psp.gameId, launches.latest()!!.gameId)
        assertEquals(LaunchState.Dispatched, launches.latest()!!.state)
    }

    /**
     * Baseline 498: Dolphin as the only installed route, a GameCube game stored as [document], and an optional per-game
     * choice of [chosen]. Installation and entry point are given; nothing is inferred from a real emulator.
     */
    private fun formatFixture(document: String, chosen: String? = null, start: (Intent) -> Unit): GameLauncher {
        val absent = LaunchPreference(null, null, null, 0)
        val game = if (chosen == null) absent else LaunchPreference(chosen, "format498-fingerprint", false, 1)
        val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, gamecube.gameId, gamecube.platformId, UUID.randomUUID(), 1,
            game, absent)
        return GameLauncher(context, launches, installedVersion = { "2412" }, start = start,
            routes = { system -> EmulatorRoutes.forSystem(system).filter { it.id == "dolphin.autostart" } },
            now = { 1_000L }, sourceOf = { LaunchSource.Ready(tree, document, "Format Test", "gamecube") },
            later = { _, _ -> }, installationIdentity = { "owned-format498-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true },
            readPreferences = { _, _ -> snapshot })
    }

    /** INV-395: Dolphin cannot open a .7z, so nothing is prepared or sent and the message names it and the file type. */
    @Test fun aFileTypeNoOfferedEmulatorOpensIsRefusedBeforeAnythingIsSent() = runBlocking {
        var started = 0
        val before = launches.latest()?.launchId
        val outcome =
            formatFixture("1234-ABCD:Roms/GameCube/Format Test.7z") { started++ }.launch(gamecube, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Refused && outcome.reason == LaunchOutcome.Reason.UnsupportedFormat)
        outcome as LaunchOutcome.Refused
        assertEquals("7z", outcome.format)
        assertTrue("the emulator is named", outcome.emulator!!.isNotEmpty())
        assertEquals("nothing sent", 0, started)
        assertEquals("no launch was prepared", before, launches.latest()?.launchId)
        assertEquals(context.getString(R.string.launch498_cannot_open_archive, outcome.emulator, "7z"),
            launchMessage(context.resources, outcome, "GameCube"))
    }

    /** INV-395: the same route is offered and sent a file type it opens. */
    @Test fun aFileTypeTheEmulatorOpensIsOfferedAndSent() = runBlocking {
        val choices = (formatFixture("1234-ABCD:Roms/GameCube/Format Test.rvz") { }.readOptions(gamecube)
            as OptionsOutcome.Ready).choices
        assertEquals(listOf("dolphin.autostart"), choices.options.map { it.routeId })
        assertNull("nothing left out", choices.formatRefusal)
    }

    /** A recorded route that cannot open this game is said as such, never as a missing emulator, and is not offered. */
    @Test fun aChosenEmulatorThatCannotOpenTheFileIsSaidSoNotCalledMissing() = runBlocking {
        val choices = (formatFixture("1234-ABCD:Roms/GameCube/Format Test.zip", chosen = "dolphin.autostart") { }
            .readOptions(gamecube) as OptionsOutcome.Ready).choices
        assertEquals(RouteChoiceReason.ChosenCannotOpen, choices.reason)
        assertTrue(choices.options.isEmpty())
        assertEquals("zip", choices.formatRefusal?.extension)
    }

    /** The request is the route's own activity, the file as a content link, and read permission for that one file. */
    @Test fun oneChoiceSendsTheGameThroughTheRouteOnce() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val outcome = launcher(start = { sent += it }).launch(psp, RETURN_VOICE, "star racer")
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        val intent = sent.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("org.ppsspp.ppsspp", intent.component?.packageName)
        assertTrue("read permission for the one file", intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue("the emulator opens in its own task, so our icon always opens Goldenage",
            intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue("the document under the folder's grant", intent.data.toString().startsWith(tree))
        val record = launches.latest()!!
        assertEquals(LaunchState.Dispatched, record.state); assertEquals(psp.gameId, record.gameId)
        // INV-162: the journal rejects spoken text even when this caller hands it a query (baseline115).
        assertNull("a voice launch never stores its caller's words", record.returnQuery)
    }

    @Test fun directSetupUsesTheVerifiedPackageBeforeTheJournalAndResumesThroughFreshChecks() = runBlocking {
        var reads = 0
        var reviewed = 0
        var started = 0
        val pkg = "org.ppsspp.ppsspp"
        val player = launcher(installed = { if (it == pkg) "1.18.1" else null }, start = { started++ },
            choice = null, preferencesNow = { reads++; it })
        val paused = player.launchReviewed(psp, RETURN_LIBRARY, null, { true }) { choices, identity ->
            reviewed++
            assertEquals(RouteChoiceReason.SingleEmulator, choices.reason)
            assertEquals(pkg, choices.directPlayOption?.packageName)
            assertEquals("owned-launch52-$pkg", identity)
            false
        } as LaunchOutcome.NeedsChoice
        assertEquals(1, reviewed)
        assertEquals("no second chooser read just for setup", 1, reads)
        assertEquals(0, started)
        assertNull(launches.latest())
        val resumed = PreLaunchReview(paused.choices)
        val sent = player.launchReviewed(psp, RETURN_LIBRARY, { preparing() }, { true }) { choices, _ ->
            resumed.allows(choices) { error("offered again") }
        }
        assertTrue("$sent", sent is LaunchOutcome.Sent)
        assertEquals(1, started)
        assertEquals("fresh preparation and dispatch", 3, reads)
        assertEquals(LaunchState.Dispatched, launches.latest()!!.state)
    }

    @Test fun directSetupNeverRunsForAnUnresolvedChoiceOrFailedPreflight() = runBlocking {
        var reviewed = 0
        var started = 0
        val ambiguous = launcher(start = { started++ }, choice = null)
        val needs = ambiguous.launchReviewed(psp, RETURN_LIBRARY, null, { true }) { _, _ -> reviewed++; true }
        assertTrue("$needs", needs is LaunchOutcome.NeedsChoice)
        val blocked = launcher(start = { started++ }, graphics = { true })
        val result = blocked.launchReviewed(psp, RETURN_LIBRARY, null, { true }) { _, _ -> reviewed++; true }
        assertEquals(LaunchOutcome.Reason.GraphicsPaused, (result as LaunchOutcome.Refused).reason)
        assertEquals(0, reviewed)
        assertEquals(0, started)
        assertNull(launches.latest())
    }

    @Test fun aRememberedRouteStillChecksMixedPolicyAfterAnUninterruptedReview() = runBlocking {
        var started = 0
        val player = launcher(start = { started++ })
        val result = player.launchReviewed(psp, RETURN_LIBRARY, { false }, { true }) { choices, _ ->
            assertEquals(RouteChoiceReason.Current, choices.reason)
            assertEquals("org.ppsspp.ppsspp", choices.directPlayOption?.packageName)
            true
        }
        assertTrue("$result", result is LaunchOutcome.NeedsChoice)
        assertEquals(0, started)
        assertEquals(LaunchState.Refused, launches.latest()!!.state)
    }

    private val dolphinSource: suspend (String) -> LaunchSource = {
        LaunchSource.Ready(tree, "1234-ABCD:Roms/GameCube/Format Test.rvz", "Format Test", "gamecube")
    }
    private val dolphins: (String) -> String? = { if (it.startsWith("org.dolphinemu.")) "2606" else null }

    private suspend fun pickDolphin(ask: Boolean): Pair<RouteOption, RouteConfirmation> {
        val chooser = launcher(installed = dolphins, choice = null, target = gamecube, source = dolphinSource)
        val shown = chooser.use { (it.readOptions(gamecube) as OptionsOutcome.Ready).choices }
        assertEquals(RouteChoiceReason.Unchosen, shown.reason)
        val picked = shown.options.single { it.routeId == "dolphin.autostart" }
        val command = checkNotNull(shown.command(picked, LaunchChoiceScope.Game, ask))
        val saved = shown.preferences.copy(game = LaunchPreference(picked.routeId, picked.fingerprint, ask, 1))
        return picked to RouteConfirmation(command, LaunchChoiceResult.Durable(saved, command.operationId))
    }

    @Test fun firstExplicitDolphinChoiceCanPauseThenPlayOnceWithoutChangingAskEveryTime() = runBlocking {
        val (picked, receipt) = pickDolphin(ask = true)
        var checks = 0
        var offers = 0
        val sent = mutableListOf<Intent>()
        val player = launcher(installed = dolphins, target = gamecube, source = dolphinSource,
            start = { sent += it }, preferences = receipt.saved.snapshot, resolve = {
                assertTrue(it === receipt.command)
                checks++
                receipt.saved
            })
        val review = PreLaunchReview()
        val paused = player.launchConfirmedReviewed(
            gamecube, RETURN_LIBRARY, picked.routeId, receipt, null, { true },
        ) { choices, identity ->
            assertEquals(RouteChoiceReason.AskEveryTime, choices.reason)
            assertNull(choices.directPlayOption)
            review.allowsConfirmed(choices, picked) { pkg ->
                offers++
                val spec = checkNotNull(EmulatorMappingProfiles.specForPackage(pkg))
                PreLaunchGateDecision.OfferFirstLaunchMapping(spec, EmulatorAutomationRecord(pkg), identity)
            }
        } as LaunchOutcome.NeedsChoice
        assertTrue(review.offerFor(paused.choices) is PreLaunchGateDecision.OfferFirstLaunchMapping)
        assertNull(launches.latest())
        assertTrue(sent.isEmpty())
        val resumed = player.launchConfirmedReviewed(gamecube, RETURN_LIBRARY, picked.routeId, receipt, null,
            ownsInput = { true }, review = null)
        assertTrue("$resumed", resumed is LaunchOutcome.Sent)
        assertEquals(3, checks)
        assertEquals(1, offers)
        assertEquals(picked.packageName, sent.single().component?.packageName)
        val next = player.launch(gamecube, RETURN_LIBRARY, null) as LaunchOutcome.NeedsChoice
        assertEquals(RouteChoiceReason.AskEveryTime, next.choices.reason)
        assertEquals(1, sent.size)
    }

    @Test fun confirmedSetupNeverSendsAfterAMixedOrLocalReceiptChanges() = runBlocking {
        val (picked, receipt) = pickDolphin(ask = false)
        var started = 0
        var resolves = true
        val player = launcher(installed = dolphins, target = gamecube, source = dolphinSource,
            start = { started++ }, preferences = receipt.saved.snapshot, resolve = {
                if (resolves) receipt.saved else LaunchChoiceResult.InvalidCommand
            })
        val paused = player.launchConfirmedReviewed(gamecube, RETURN_LIBRARY, picked.routeId, receipt,
            { true }, { true }) { choices, _ ->
            assertEquals(picked.packageName, choices.directPlayOption?.packageName)
            false
        }
        assertTrue(paused is LaunchOutcome.NeedsChoice)
        resolves = false
        val stale = player.launchConfirmedReviewed(gamecube, RETURN_LIBRARY, picked.routeId, receipt,
            { true }, { true }) { _, _ -> throw AssertionError("stale receipt reached setup") }
        assertTrue(stale is LaunchOutcome.NeedsChoice)
        assertNull(launches.latest())
        resolves = true
        val changed = player.launchConfirmedReviewed(gamecube, RETURN_LIBRARY, picked.routeId, receipt,
            { false }, { true }, review = null)
        assertTrue(changed is LaunchOutcome.NeedsChoice)
        assertEquals(LaunchState.Refused, launches.latest()!!.state)
        assertEquals(0, started)
    }

    /** A changed shared policy refuses at the prepared boundary, without replaying or sending locally. */
    @Test fun aChangedCanonicalChoiceClosesThePreparedLocalLaunchWithoutSending() = runBlocking {
        var started = 0
        var checked = 0
        val outcome = launcher(start = { started++ }).launchCanonical(psp, RETURN_VOICE, null,
            canonicalCurrent = {
                checked++
                assertTrue("canonical policy checked only after durable preparation", preparing())
                false
            })
        assertEquals(1, checked)
        assertTrue("changed choice must be reviewed again: $outcome", outcome is LaunchOutcome.NeedsChoice)
        assertEquals(0, started)
        assertEquals(LaunchState.Refused, launches.latest()!!.state)
    }

    /** The added policy fence permits one owned recorder handoff without weakening the existing launch journal. */
    @Test fun aCurrentCanonicalChoiceSendsOneOwnedLocalRequestAndRecordsIt() = runBlocking {
        val sent = mutableListOf<Intent>()
        var checked = 0
        val outcome = launcher(start = { sent += it }).launchCanonical(psp, RETURN_VOICE, "never persist speech",
            canonicalCurrent = {
                checked++
                assertTrue(preparing())
                true
            })
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        assertEquals(1, checked)
        assertEquals("org.ppsspp.ppsspp", sent.single().component?.packageName)
        assertEquals(LaunchState.Dispatched, launches.latest()!!.state)
        assertNull(launches.latest()!!.returnQuery)
    }

    @Test fun withNoEmulatorInstalledNothingIsSent() = runBlocking {
        var started = 0
        val outcome = refusalFixture(installed = { null }, start = { started++ }).launch(psp, RETURN_VOICE, null)
        // The refusal names the platform problem too (since e4120ac, before this release; Codex re-audit 6).
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator,
            platformProblem = PlatformLaunchProblem.NoEmulator), outcome)
        assertEquals(0, started)
    }

    /** INV-177: the emulator refusing is the emulator's, named as such, and the record never replays. */
    @Test fun anEmulatorThatRefusesIsNamedAndTheRecordIsClosed() = runBlocking {
        val outcome = refusalFixture(installed = { "1.18.1" }, start = { throw ActivityNotFoundException() }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Reason.EmulatorRefused, (outcome as LaunchOutcome.Refused).reason)
        assertTrue("the emulator is named", outcome.emulator!!.isNotEmpty())
        assertEquals(LaunchState.Refused, launches.latest()!!.state)
    }

    /** INV-177: anything unexpected on the way stays inside the launcher: no crash, an honest message, no replay. */
    @Test fun anUnexpectedFailureNeverEscapesTheLauncher() = runBlocking {
        val outcome = launcher(start = { throw IllegalStateException("emulator misbehaved") }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Reason.Unavailable, (outcome as LaunchOutcome.Refused).reason)
        assertEquals(LaunchState.Refused, launches.latest()!!.state)
        assertNull("a refused launch is never returned to", launcher().returned())
    }

    @Test fun aGameNoLongerInTheLibraryOrAMissingFolderIsSaidPlainly() = runBlocking {
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.NotInLibrary),
            launcher(source = { LaunchSource.NotInLibrary }).launch(psp, RETURN_VOICE, null))
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.FolderUnavailable),
            launcher(source = { LaunchSource.FolderUnavailable }).launch(psp, RETURN_VOICE, null))
    }

    /**
     * INV-11 to INV-17: a second choice while one is being sent does nothing. The first send holds the main thread for up
     * to five seconds; the second choice comes from this thread meanwhile. With the gate it is Busy at once; without it, it
     * would queue behind the first send and dispatch a second time once the hold ends.
     */
    @Test fun aSecondChoiceWhileSendingDoesNothing() = runBlocking {
        val inStart = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val first = async(kotlinx.coroutines.Dispatchers.Default) {
            launcher(start = { sent += it; inStart.countDown(); release.await(5, java.util.concurrent.TimeUnit.SECONDS) })
                .launch(psp, RETURN_VOICE, null)
        }
        assertTrue("the first send started", inStart.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val second = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeoutOrNull(3_000) { launcher(start = { sent += it }).launch(psp, RETURN_VOICE, null) }
        }
        release.countDown()
        assertTrue(first.await() is LaunchOutcome.Sent)
        assertEquals(LaunchOutcome.Busy, second)
        assertEquals("one dispatch", 1, sent.size)
    }

    /** INV-21: the return from a dispatched launch is handled once and never replayed. */
    @Test fun theReturnIsHandledOnceAndNeverReplayed() = runBlocking {
        launcher().launch(psp, RETURN_VOICE, "star racer")
        val back = launcher().returned()!!
        assertEquals(psp.gameId, back.gameId); assertEquals(RETURN_VOICE, back.returnSurface)
        assertNull("handled once", launcher().returned())
        assertEquals(LaunchState.Returned, launches.latest()!!.state)
    }

    /** The message names the emulator for a refusal and never claims the game ran. */
    @Test fun messagesAttributeRefusalsAndSaySentGamesNothing() {
        val resources = context.resources
        assertNull(launchMessage(resources, LaunchOutcome.Sent("PPSSPP"), "PSP"))
        assertEquals(context.getString(R.string.launch_refused, "PPSSPP"),
            launchMessage(resources, LaunchOutcome.Refused(LaunchOutcome.Reason.EmulatorRefused, "PPSSPP"), "PSP"))
        assertEquals(context.getString(R.string.launch_no_emulator, "PSP"),
            launchMessage(resources, LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator), "PSP"))
    }

    /** Slice A2: a game's saved emulator is used instead of the system's default. */
    @Test fun aGamesSavedEmulatorIsUsed() = runBlocking {
        val sent = mutableListOf<Intent>()
        val outcome = launcher(start = { sent += it }, choice = "retroarch.aarch64.psp").launch(psp, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        assertEquals("com.retroarch.aarch64", sent.single().component?.packageName)
    }

    /**
     * Slice A2: a route just chosen in "Play with…" wins over the saved one. Since baseline 264 the choice is saved and
     * confirmed before it is sent; the store's own answer for it is given here, and the store is tested in persistence.
     */
    @Test fun aRouteJustChosenWins() = runBlocking {
        val sent = mutableListOf<Intent>()
        val shown = (launcher(choice = "retroarch.aarch64.psp").readOptions(psp) as OptionsOutcome.Ready).choices
        val option = shown.options.single { it.routeId == "ppsspp.view" }
        val command = checkNotNull(shown.command(option, LaunchChoiceScope.Game, askEveryTime = false))
        val saved = shown.preferences.copy(game = LaunchPreference(option.routeId, option.fingerprint, false,
            shown.preferences.game.revision + 1))
        val durable = LaunchChoiceResult.Durable(saved, command.operationId)
        launcher(start = { sent += it }, preferences = saved, resolve = { durable })
            .launch(psp, RETURN_VOICE, null, "ppsspp.view", RouteConfirmation(command, durable))
        assertEquals("org.ppsspp.ppsspp", sent.single().component?.packageName)
    }

    /**
     * INV-133: a saved emulator that is gone is reported, never silently replaced by another. Since baseline 264 the
     * report is the chooser's: the launch asks, saying the chosen emulator is missing, and nothing is sent.
     */
    @Test fun aMissingChosenEmulatorIsReportedNotReplaced() = runBlocking {
        var started = 0
        val outcome = launcher(installed = { if (it == "org.ppsspp.ppsspp") "1.18.1" else null }, start = { started++ },
            choice = "retroarch.aarch64.psp").launch(psp, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.NeedsChoice)
        assertEquals("the missing choice is reported", RouteChoiceReason.ChosenMissing,
            (outcome as LaunchOutcome.NeedsChoice).choices.reason)
        assertEquals("nothing sent to another emulator", 0, started)
    }

    /** "Play with…" lists the installed emulators for the system and marks the game's current one. */
    @Test fun playWithListsInstalledEmulatorsAndMarksTheCurrentOne() = runBlocking {
        val options = launcher(choice = "retroarch.aarch64.psp").options(psp)
        assertEquals(listOf("ppsspp.view", "retroarch.aarch64.psp", "retroarch.ra32.psp",
            "ppsspp-gold.view", "ppsspp-legacy.view", "phobos.uri", "omnidroid.view", "emucorea.view",
            "emucorea-parallel023.view"), options.map { it.routeId })
        assertEquals(listOf("retroarch.aarch64.psp"), options.filter { it.current }.map { it.routeId })
    }

    /**
     * INV-183, RetroArch's contract: from 1.22 it closes itself when a different game arrives and expects the game to be
     * sent again, so the same request goes a second time; before 1.22 a second send does nothing useful and is not made.
     */
    @Test fun retroArchIsSentTheGameAgainFromVersionOnePointTwentyTwo() = runBlocking {
        val nes = LaunchTarget(UUID.randomUUID().toString(), "nes")
        val nesReady: suspend (String) -> LaunchSource = { LaunchSource.Ready("content://com.android.externalstorage.documents/tree/primary%3ARoms",
            "primary:Roms/NES/Game.nes", "Game", "nes") }
        for ((version, sends) in listOf("1.22.2_GIT" to 2, "1.23.0" to 2, "2.0" to 2, "1.16.0_GIT" to 1, "1.21.9" to 1, "unknown" to 1)) {
            val sent = Collections.synchronizedList(mutableListOf<Intent>())
            val launcher = launcher(installed = { version }, start = { sent += it }, source = nesReady,
                choice = "retroarch.aarch64.nes", target = nes, later = { _, send -> send() })
            assertTrue(launcher.launch(nes, RETURN_VOICE, null) is LaunchOutcome.Sent)
            assertEquals("RetroArch $version", sends, sent.size)
            assertTrue("the same request both times", sent.all { it.getStringExtra("ROM") == sent.first().getStringExtra("ROM") })
        }
        // Other emulators are sent once.
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        launcher(installed = { "1.22.2" }, start = { sent += it }, later = { _, send -> send() }).launch(psp, RETURN_VOICE, null)
        assertEquals(1, sent.size)
    }

    /**
     * INV-419 (DOC-22.03): getting a game ready is bounded. A read that never answers ends the press as timed out at the
     * bound, nothing is sent, the player is told, and the next press is admitted rather than Busy.
     */
    @Test fun aPreparationThatNeverAnswersTimesOutAndFreesTheNextPress() = runBlocking {
        var started = 0
        val hung = launcher(start = { started++ }, source = { awaitCancellation() }, choice = null, budget = 300)
        val answer = async(Dispatchers.Default) { hung.launch(psp, RETURN_VOICE, null) }
        val outcome = try { withTimeoutOrNull(5_000) { answer.await() } } finally { answer.cancel() }
        assertEquals("timed out at the bound", LaunchOutcome.Refused(LaunchOutcome.Reason.TimedOut), outcome)
        assertEquals("nothing sent", 0, started)
        assertEquals(context.getString(R.string.launch503_timed_out), launchMessage(context.resources, outcome!!, "PSP"))
        assertTrue("the next press is admitted", launcher(start = { started++ }).launch(psp, RETURN_VOICE, null) is LaunchOutcome.Sent)
    }

    /**
     * INV-419: a read that blocks its thread and ignores cancellation (a cancelled withContext would still wait for it)
     * ends the press at the bound all the same, and its late answer sends nothing.
     */
    @Test fun aReadThatBlocksItsThreadStillEndsThePressAtTheBound() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val stuck = launcher(start = { sent += it }, source = { Thread.sleep(3_000); ready(it) }, choice = null, budget = 300)
        val began = SystemClock.elapsedRealtime()
        val answer = async(Dispatchers.Default) { stuck.launch(psp, RETURN_VOICE, null) }
        val outcome = try { withTimeoutOrNull(2_000) { answer.await() } } finally { answer.cancel() }
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.TimedOut), outcome)
        assertTrue("answered at the bound, not when the read ended", SystemClock.elapsedRealtime() - began < 2_000)
        Thread.sleep(3_500)
        assertTrue("the read's late answer sends nothing", sent.isEmpty())
        assertNull("and prepares nothing", launches.latest())
    }

    /** INV-419: Play with's list is bounded the same way; a read that never answers is unavailable, never an endless wait. */
    @Test fun choicesThatNeverAnswerAreUnavailableAtTheBound() = runBlocking {
        val hung = GameLauncher(context, launches, installedVersion = { "1.18.1" }, start = { },
            routes = EmulatorRoutes::forSystem, now = { 1_000L }, sourceOf = ready, later = { _, _ -> },
            installationIdentity = { "owned-launch503-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true },
            corePresence = { verifiedCore(it) }, readPreferences = { _, _ -> awaitCancellation() },
            preparationBudgetMs = 300)
        val answer = async(Dispatchers.Default) { hung.readOptions(psp) }
        val outcome = try { withTimeoutOrNull(5_000) { answer.await() } } finally { answer.cancel() }
        assertEquals(OptionsOutcome.Unavailable, outcome)
    }

    /**
     * INV-13 (DOC-22.03: "recheck at activation, not from a cached earlier answer"): each thing the send depends on is
     * read again after the launch is prepared. A change in that window sends nothing and closes the prepared record.
     */
    @Test fun aChangeBetweenPreparingAndSendingSendsNothing() = runBlocking {
        val other = LaunchSource.Ready(tree, "1234-ABCD:Roms/PSP/Other.iso", "Other", "psp")
        val cases = listOf<Pair<String, suspend ((Intent) -> Unit) -> GameLauncher>>(
            "the game's file" to { start -> launcher(start = start, source = { if (preparing()) other else ready(it) }) },
            "the saved choice" to { start -> launcher(start = start, preferencesNow = { s ->
                if (preparing()) s.copy(game = s.game.copy(revision = s.game.revision + 1)) else s }) },
            "the emulator's version" to { start -> launcher(start = start,
                installed = { if (runBlocking { preparing() }) "1.19.0" else "1.18.1" }) },
            // IMP-03.03: the emulator uninstalled while the launch is being prepared.
            "the emulator removed" to { start -> launcher(start = start,
                installed = { if (runBlocking { preparing() }) null else "1.18.1" }) },
        )
        for ((change, make) in cases) {
            val sent = Collections.synchronizedList(mutableListOf<Intent>())
            val outcome = make { sent += it }.launch(psp, RETURN_VOICE, null)
            if (change == "the game's file") {
                assertEquals("$change: said as the storage's", LaunchOutcome.Refused(LaunchOutcome.Reason.Unavailable),
                    outcome)
            } else assertTrue("$change: $outcome", outcome is LaunchOutcome.NeedsChoice ||
                outcome == LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator, (outcome as? LaunchOutcome.Refused)?.emulator))
            assertTrue("$change: nothing sent", sent.isEmpty())
            assertEquals("$change: the prepared record is closed", LaunchState.Refused, launches.latest()!!.state)
        }
    }

    /**
     * Codex release re-audit 7 (the pre-release sweep before re-audit 13): a game whose file or folder changed between
     * the press's preparation and its send is refused with the reason a fresh press would give, never sent to the
     * emulator picker, which cannot help; nothing is sent and the prepared record is closed.
     */
    @Test fun aStorageChangeBeforeTheSendIsSaidAsTheStoragesNotAsAChoice() = runBlocking {
        val away = LaunchSource.FolderAway(tree, "1234-ABCD:Roms/PSP/Star Racer.iso", "Star Racer", "psp")
        val moved = LaunchSource.Ready(tree, "1234-ABCD:Roms/PSP/Moved.iso", "Star Racer", "psp")
        for ((now, said) in listOf(LaunchSource.FolderUnavailable to LaunchOutcome.Reason.FolderUnavailable,
            LaunchSource.NotInLibrary to LaunchOutcome.Reason.NotInLibrary,
            LaunchSource.Incomplete to LaunchOutcome.Reason.Incomplete,
            away to LaunchOutcome.Reason.FolderUnavailable, moved to LaunchOutcome.Reason.Unavailable)) {
            val sent = Collections.synchronizedList(mutableListOf<Intent>())
            val outcome = launcher(start = { sent += it }, source = { if (preparing()) now else ready(it) })
                .launch(psp, RETURN_VOICE, null)
            assertEquals("$now", LaunchOutcome.Refused(said), outcome)
            assertTrue("$now: nothing sent", sent.isEmpty())
            assertEquals("$now: the prepared record is closed", LaunchState.Refused, launches.latest()!!.state)
        }
    }

    /**
     * INV-190 (the pre-release sweep before Codex release re-audit 13): RetroArch's second send for a trial from Needs
     * review reads the trial's choices, as the first send did. Read as an ordinary launch's, a game the library has no
     * system for cannot be read at all, and the second send never happened.
     */
    @Test fun aTrialsRetroArchRepeatReadsTheTrialsChoices() = runBlocking<Unit> {
        val nes = LaunchTarget(UUID.randomUUID().toString(), "nes")
        val mystery = LaunchSource.Ready("content://com.android.externalstorage.documents/tree/primary%3ARoms",
            "primary:Roms/Mystery.nes", "Mystery", null)
        var pending: (() -> Unit)? = null
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val retroArch = launcher(installed = { "1.22.2" }, start = { sent += it }, source = { mystery },
            choice = "retroarch.aarch64.nes", target = nes, later = { _, send -> pending = send },
            // An ordinary launch's choices cannot be read for a game with no system once it is sent.
            preferencesNow = { s -> if (sent.isNotEmpty()) error("no system in the library") else s })
        assertTrue(retroArch.trial(nes, "retroarch.aarch64.nes") is LaunchOutcome.Sent)
        checkNotNull(pending) { "the repeat was scheduled" }.invoke()
        kotlinx.coroutines.delay(1_500)
        assertEquals("the trial's game is sent again", 2,
            sent.count { it.component?.packageName == "com.retroarch.aarch64" })
        retroArch.returned()
    }

    /**
     * IMP-05.02 (the pre-release sweep before Codex release re-audit 13): on two screens RetroArch's second send goes
     * to the same games screen as the first, never to the library's.
     */
    @Test fun aRetroArchRepeatGoesToTheSameGamesScreen() = runBlocking<Unit> {
        val nes = LaunchTarget(UUID.randomUUID().toString(), "nes")
        val nesFile = LaunchSource.Ready("content://com.android.externalstorage.documents/tree/primary%3ARoms",
            "primary:Roms/NES/Game.nes", "Game", "nes")
        var pending: (() -> Unit)? = null
        val onScreen = Collections.synchronizedList(mutableListOf<Int>())
        var plain = 0
        val retroArch = launcher(installed = { "1.22.2" }, start = { plain++ }, source = { nesFile },
            choice = "retroarch.aarch64.nes", target = nes, later = { _, send -> pending = send },
            screen = { _, _ -> 7 }, startOn = { _, display -> onScreen += display })
        assertTrue(retroArch.launch(nes, RETURN_VOICE, null) is LaunchOutcome.Sent)
        checkNotNull(pending) { "the repeat was scheduled" }.invoke()
        kotlinx.coroutines.delay(1_500)
        assertEquals("both sends on the games screen", listOf(7, 7), onScreen.toList())
        assertEquals("none on the library's screen", 0, plain)
        retroArch.returned()
    }

    /**
     * INV-12, INV-13: the last check is on the main thread, at the send itself. An installation that no longer answers
     * there, or a screen that no longer owns the input, sends nothing and closes the prepared record.
     */
    @Test fun theLastCheckAtTheSendRefusesALostInstallationOrInput() = runBlocking {
        val onMain = { android.os.Looper.myLooper() == android.os.Looper.getMainLooper() }
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val lost = launcher(start = { sent += it }, entry = { !onMain() }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Reason.Unavailable, (lost as LaunchOutcome.Refused).reason)
        assertEquals(LaunchState.Refused, launches.latest()!!.state)
        val away = launcher(start = { sent += it }).launch(psp, RETURN_VOICE, null, ownsInput = { false })
        assertEquals(LaunchOutcome.Reason.Unavailable, (away as LaunchOutcome.Refused).reason)
        assertEquals(LaunchState.Refused, launches.latest()!!.state)
        assertTrue("nothing sent", sent.isEmpty())
    }

    /**
     * Baseline 249 (deferred until now): RetroArch's second send belongs to its press. A newer press, a return or a
     * changed game file retires it, so it sends nothing; untouched, it sends the same request once more.
     */
    @Test fun aRetroArchRepeatIsRetiredByANewerPressAReturnOrAChangedFile() = runBlocking {
        val nes = LaunchTarget(UUID.randomUUID().toString(), "nes")
        val nesFile = LaunchSource.Ready("content://com.android.externalstorage.documents/tree/primary%3ARoms",
            "primary:Roms/NES/Game.nes", "Game", "nes")
        for ((retire, sends) in listOf("nothing" to 2, "a newer press" to 1, "a return" to 1, "a changed file" to 1)) {
            var pending: (() -> Unit)? = null
            var file: LaunchSource = nesFile
            val sent = Collections.synchronizedList(mutableListOf<Intent>())
            val retroArch = launcher(installed = { "1.22.2" }, start = { sent += it }, source = { file },
                choice = "retroarch.aarch64.nes", target = nes, later = { _, send -> pending = send })
            assertTrue(retire, retroArch.launch(nes, RETURN_VOICE, null) is LaunchOutcome.Sent)
            when (retire) {
                "a newer press" -> assertTrue(launcher().launch(psp, RETURN_VOICE, null) is LaunchOutcome.Sent)
                "a return" -> assertTrue(retroArch.returned() != null)
                "a changed file" -> file = nesFile.copy(documentId = "primary:Roms/NES/Other.nes")
            }
            checkNotNull(pending) { "the repeat was scheduled" }.invoke()
            kotlinx.coroutines.delay(1_500)
            assertEquals("$retire: RetroArch sends", sends, sent.count { it.component?.packageName == "com.retroarch.aarch64" })
            retroArch.returned()
        }
    }

    /**
     * Baseline 249 (deferred until now): a press retired before Android accepts the start ends with nothing sent; once
     * Android has accepted it, it can no longer be retired and the game counts as sent.
     */
    @Test fun aPressRetiredBeforeTheSendSendsNothingAndAnAcceptedOneStaysSent() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val reading = kotlinx.coroutines.CompletableDeferred<Unit>()
        val early = launcher(start = { sent += it }, source = { reading.complete(Unit); awaitCancellation() }, choice = null)
        val pending = async(Dispatchers.Default) { early.launch(psp, RETURN_VOICE, null) }
        withTimeoutOrNull(5_000) { reading.await() } ?: error("the press never started reading")
        assertTrue("an unsent press can be retired", early.retireBeforeDispatch())
        // Retiring cancels the press's own coroutine, here this async, so its end is read where it is awaited.
        val ended = withTimeoutOrNull(5_000) { runCatching { pending.await() } }
        assertTrue("the retired press ended: $ended", ended?.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertTrue("it was the press that was cancelled", pending.isCancelled)
        assertTrue("nothing sent", sent.isEmpty())
        // A stop that arrives while Android is starting the game waits for the start, then finds it accepted.
        val inStart = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val accepted = launcher(start = { sent += it; inStart.countDown(); release.await(5, java.util.concurrent.TimeUnit.SECONDS) })
        val send = async(Dispatchers.Default) { accepted.launch(psp, RETURN_VOICE, null) }
        assertTrue("the send started", inStart.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val retiring = async(Dispatchers.Default) { accepted.retireBeforeDispatch() }
        release.countDown()
        assertEquals("a press Android accepted cannot be retired", false, withTimeoutOrNull(5_000) { retiring.await() })
        assertTrue(send.await() is LaunchOutcome.Sent)
        assertEquals(1, sent.size)
    }

    @Test fun acceptedPressCannotBeRetiredWhileWritingItsReport() = runBlocking {
        val writing = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val directory = File(context.cacheDir, "handoff-report-" + UUID.randomUUID())
        val reports = LaunchReports(directory) {
            writing.countDown()
            check(resume.await(10, java.util.concurrent.TimeUnit.SECONDS))
            1_000L // Match the launcher fixture clock so pruning retains this report.
        }
        val starts = java.util.concurrent.atomic.AtomicInteger()
        try {
            val sender = launcher(reports = reports, start = { starts.incrementAndGet() })
            val pending = async(Dispatchers.Default) { sender.launch(psp, RETURN_VOICE, null) }
            try {
                assertTrue(writing.await(10, java.util.concurrent.TimeUnit.SECONDS))
                assertFalse(sender.retireBeforeDispatch())
            } finally { resume.countDown() }
            assertTrue(pending.await() is LaunchOutcome.Sent)
            assertEquals(1, starts.get())
            assertTrue(reports.forGame(psp.gameId).single().handedOver)
        } finally { directory.deleteRecursively() }
    }

    /** Baseline 249: once Android accepted the start, a journal failure means only that the return is not recorded. */
    @Test fun aJournalFailureAfterTheSendStillReportsTheGameSent() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        // The send closes the store under the launcher, so its next journal write fails.
        val outcome = launcher(start = { sent += it; runBlocking { journal.reopen() } }).launch(psp, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent && !outcome.returnRecorded)
        assertEquals("sent once, never refused", 1, sent.size)
        assertEquals(context.getString(R.string.launch_return_not_recorded, (outcome as LaunchOutcome.Sent).emulator),
            launchMessage(context.resources, outcome, "PSP"))
    }

    /** Baseline 249: a RetroArch repeat that cannot be scheduled leaves the first send standing and frees the gate. */
    @Test fun aRepeatThatCannotBeScheduledLeavesTheFirstSendStanding() = runBlocking {
        val nes = LaunchTarget(UUID.randomUUID().toString(), "nes")
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val outcome = launcher(installed = { "1.22.2" }, start = { sent += it }, choice = "retroarch.aarch64.nes", target = nes,
            source = { LaunchSource.Ready("content://com.android.externalstorage.documents/tree/primary%3ARoms",
                "primary:Roms/NES/Game.nes", "Game", "nes") },
            later = { _, _ -> throw IllegalStateException("no scheduler") }).launch(nes, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        assertEquals(1, sent.size)
        assertTrue("the next press is admitted", launcher().launch(psp, RETURN_VOICE, null) is LaunchOutcome.Sent)
    }

    /**
     * INV-418: Goldenage's own lost access to the game's folder is said as the folder's, never blamed on the emulator.
     * Lost before the press: nothing is prepared. Lost by the time Android refuses the send: the refusal is the folder's.
     * Held while Android refuses: the emulator refused, and it is named.
     */
    @Test fun goldenagesOwnLostFolderAccessIsNeverBlamedOnTheEmulator() = runBlocking {
        var started = 0
        val before = launcher(start = { started++ }, access = { false }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.FolderUnavailable), before)
        assertEquals("nothing sent", 0, started)
        assertNull("nothing prepared", launches.latest())
        assertEquals(context.getString(R.string.launch_folder_unavailable), launchMessage(context.resources, before, "PSP"))
        val lostMeanwhile = launcher(start = { throw SecurityException("UID does not have permission") },
            access = { !runBlocking { preparing() } }).launch(psp, RETURN_VOICE, null)
        assertEquals("our lost access, not the emulator's refusal",
            LaunchOutcome.Refused(LaunchOutcome.Reason.FolderUnavailable), lostMeanwhile)
        assertEquals(LaunchState.Refused, launches.latest()!!.state)
        val theirs = launcher(start = { throw SecurityException("Permission Denial") }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Reason.EmulatorRefused, (theirs as LaunchOutcome.Refused).reason)
        assertTrue("the emulator is named", theirs.emulator!!.isNotEmpty())
    }

    /**
     * INV-418: the real check reads Goldenage's persisted grants. Every folder this app holds answers true, a folder it
     * does not hold answers false, and a source that is not a Storage Access Framework folder is not judged.
     */
    @Test fun theFolderAccessCheckReadsThisAppsOwnGrants() {
        val held = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }
        for (tree in held) assertTrue("held: $tree", com.goldenageretro.launcher.launch.holdsFolderAccess(context, tree))
        assertTrue("a folder never granted", !com.goldenageretro.launcher.launch.holdsFolderAccess(context,
            "content://com.android.externalstorage.documents/tree/primary%3ANeverGranted-${UUID.randomUUID()}"))
        assertTrue("not a folder grant: not judged", com.goldenageretro.launcher.launch.holdsFolderAccess(context,
            "content://media/external/file/1"))
    }

    /**
     * INV-418: a game's file moved or deleted since the last scan is said as such, with the next step, before anything
     * is prepared. An answer that cannot be known never blocks the send.
     */
    @Test fun aMissingGameFileIsSaidAndAnUnknownAnswerNeverBlocks() = runBlocking {
        var started = 0
        val gone = launcher(start = { started++ }, present = { _, _ -> false }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.FileMissing), gone)
        assertEquals("nothing sent", 0, started)
        assertNull("nothing prepared", launches.latest())
        assertEquals(context.getString(R.string.launch504_file_missing), launchMessage(context.resources, gone, "PSP"))
        val unknown = launcher(start = { started++ }, present = { _, _ -> null }).launch(psp, RETURN_VOICE, null)
        assertTrue("an unknown answer is sent: $unknown", unknown is LaunchOutcome.Sent)
        assertEquals(1, started)
    }

    /**
     * INV-418: the real presence check asks the documents provider. In each folder this app holds that is still there,
     * an invented file is missing; a held folder removed since it was granted is not listed (Android's documents
     * provider answers that with no cursor), which is not known, never missing, so it can never refuse a present game.
     * A folder it does not hold, or another kind of source, is not known.
     */
    @Test fun theFilePresenceCheckAsksTheDocumentsProvider() {
        val held = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }
        for (tree in held) {
            val root = android.provider.DocumentsContract.getTreeDocumentId(tree)
            val folder = com.goldenageretro.launcher.launch.documentPresent(context, tree.toString(), root)
            assertTrue("a held folder is never called missing: $root", folder != false)
            if (folder == true) assertEquals("missing under $root", false, com.goldenageretro.launcher.launch.documentPresent(
                context, tree.toString(), "$root/NoSuchGame-${UUID.randomUUID()}.iso"))
        }
        assertNull("a folder not held", com.goldenageretro.launcher.launch.documentPresent(context,
            "content://com.android.externalstorage.documents/tree/primary%3ANeverGranted-${UUID.randomUUID()}",
            "primary:NeverGranted/x.iso"))
        assertNull("not a folder", com.goldenageretro.launcher.launch.documentPresent(context, "content://media/external/file/1", "1"))
    }

    /** INV-14: a document that climbs out of its folder never becomes a device path; nothing is prepared or sent. */
    @Test fun aDocumentThatClimbsOutOfItsFolderIsNeverSent() = runBlocking {
        var started = 0
        val outcome = formatFixture("1234-ABCD:Roms/GameCube/../../../data/Format Test.rvz") { started++ }
            .launch(gamecube, RETURN_VOICE, null)
        assertEquals("$outcome", LaunchOutcome.Reason.NeedsDeviceStorage, (outcome as LaunchOutcome.Refused).reason)
        assertEquals("nothing sent", 0, started)
        assertNull("nothing prepared", launches.latest())
    }

    /**
     * INV-429, INV-418, INV-13: a game the Library last found incomplete is refused before anything is prepared, as its own
     * reason, never sent for the emulator to fail on.
     */
    @Test fun aGameTheLibraryFoundIncompleteIsRefusedBeforeAnythingIsPrepared() = runBlocking {
        val sent = mutableListOf<Intent>()
        val before = launches.latest()
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.Incomplete),
            launcher(source = { LaunchSource.Incomplete }, start = { sent += it }).launch(psp, RETURN_VOICE, null))
        assertEquals("nothing sent", emptyList<Intent>(), sent)
        assertEquals("nothing prepared or recorded", before, launches.latest())
    }
    /** Baseline 617: a share that is away, with no copy kept, is refused as unavailable and nothing is prepared or sent. */
    @Test fun aShareThatIsAwayWithNoCopyIsRefusedAsUnavailable() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val before = launches.latest()
        val away: suspend (String) -> LaunchSource =
            { LaunchSource.FolderAway(tree, "1234-ABCD:Roms/PSP/Star Racer.iso", "Star Racer", "psp") }
        val outcome = launcher(source = away, start = { sent += it }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.FolderUnavailable), outcome)
        assertEquals("nothing sent", emptyList<Intent>(), sent)
        assertEquals("nothing prepared or recorded", before, launches.latest())
    }

    /** Baseline 617: a share that is away plays its verified copy, and the away share itself is never asked. */
    @Test fun aShareThatIsAwayPlaysItsCopyAndIsNeverAsked() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        var asked = 0
        val original = "1234-ABCD:Roms/PSP/Star Racer.iso"
        val copy = "1234-ABCD:Copies/psp-game/Star Racer.iso"
        val away: suspend (String) -> LaunchSource = { LaunchSource.FolderAway(tree, original, "Star Racer", "psp") }
        val outcome = launcher(source = away, start = { sent += it }, present = { _, _ -> asked++; null },
            copy = { _, t, d, present -> if (t == tree && d == original && present == null) tree to copy else null })
            .launch(psp, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        assertEquals("the away share is never asked", 0, asked)
        assertTrue("the copy is sent, not the original: ${sent.single().data}", sent.single().data.toString().contains("Copies"))
    }

    /**
     * INV-830 (the Thor, 2026-11-05): a network share switched off after the scan answers its game "missing". Play sends
     * the verified copy kept on this device, never "the file is no longer where your library last found it".
     */
    @Test fun aShareSwitchedOffSinceTheScanPlaysItsCopy() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val original = "1234-ABCD:Roms/PSP/Star Racer.iso"
        val copy = "1234-ABCD:Copies/psp-game/Star Racer.iso"
        val outcome = launcher(source = { LaunchSource.Ready(tree, original, "Star Racer", "psp") }, start = { sent += it },
            present = { _, _ -> false }, onShare = { _, _ -> true }, answers = { _, _ -> false },
            copy = { _, t, d, present -> if (t == tree && d == original && present == null) tree to copy else null })
            .launch(psp, RETURN_VOICE, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        assertTrue("the copy is sent, not the original: ${sent.single().data}", sent.single().data.toString().contains("Copies"))
    }

    /**
     * Codex release re-audit 8: the kept copy chosen for an away share is looked up once and proven unchanged right
     * before the start. One moved, removed or replaced since its bytes were verified is not sent, and the away
     * original is not sent in its place: the game is refused as away. Control: unchanged, the copy is sent.
     */
    @Test fun aKeptCopyChangedBeforeTheStartIsNotSentNorTheAwayOriginal() = runBlocking {
        val original = "1234-ABCD:Roms/PSP/Star Racer.iso"
        val copy = "1234-ABCD:Copies/psp-game/Star Racer.iso"
        val away: suspend (String) -> LaunchSource = { LaunchSource.FolderAway(tree, original, "Star Racer", "psp") }
        var lookups = 0
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val outcome = launcher(source = away, start = { sent += it }, onShare = { _, _ -> true },
            copy = { _, _, _, _ -> lookups++; tree to copy }, copyStill = { _, _ -> false })
            .launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.ShareAway), outcome)
        assertEquals("nothing sent, neither the copy nor the away original", emptyList<Intent>(), sent)
        assertEquals("the copy is looked up once", 1, lookups)
        val kept = Collections.synchronizedList(mutableListOf<Intent>())
        val control = launcher(source = away, start = { kept += it }, onShare = { _, _ -> true },
            copy = { _, _, _, _ -> tree to copy }).launch(psp, RETURN_VOICE, null)
        assertTrue("$control", control is LaunchOutcome.Sent)
        assertTrue("the copy is sent: ${kept.single().data}", kept.single().data.toString().contains("Copies"))
    }

    /**
     * Codex release re-audit 8: RetroArch's repeat of a kept copy sent for an away original is made while the copy is
     * still the one verified (the original compared as it was, away), and not made once the copy has changed.
     */
    @Test fun retroArchRepeatsAKeptCopyOnlyWhileItIsTheOneVerified() = runBlocking {
        val nes = LaunchTarget(UUID.randomUUID().toString(), "nes")
        val roms = "content://com.android.externalstorage.documents/tree/primary%3ARoms"
        val copies = "content://com.android.externalstorage.documents/tree/primary%3ACopies"
        val away: suspend (String) -> LaunchSource = {
            LaunchSource.FolderAway(roms, "primary:Roms/NES/Game.nes", "Game", "nes")
        }
        for ((stillAtRepeat, sends) in listOf(true to 2, false to 1)) {
            var checks = 0
            val sent = Collections.synchronizedList(mutableListOf<Intent>())
            val outcome = launcher(installed = { "1.22.2_GIT" }, start = { sent += it }, source = away,
                choice = "retroarch.aarch64.nes", target = nes, later = { _, send -> send() },
                copy = { _, _, _, _ -> copies to "primary:Copies/nes-game/Game.nes" },
                copyStill = { _, _ -> checks++ == 0 || stillAtRepeat }).launch(nes, RETURN_VOICE, null)
            assertTrue("$outcome", outcome is LaunchOutcome.Sent)
            assertEquals("still verified at the repeat: $stillAtRepeat", sends, sent.size)
            assertTrue("the kept copy every time", sent.all { "Copies" in it.getStringExtra("ROM").orEmpty() })
        }
    }

    /**
     * Kept copies are not offered in 1.33.0.0 (Doug, November 26, 2026: "Turn it off"). With a valid copy kept and its
     * share away, Play's production lookup offers no copy, nothing is sent and the game is refused as away; no copy run
     * starts. Control: the same copy proves valid when asked directly.
     */
    @Test fun keptCopiesAreNotOfferedSoPlayNeverSendsOne() = runBlocking {
        assertFalse(keptCopiesOffered)
        val share = "content://goldenage.share/tree/roms"
        val copiesTree = "content://com.android.externalstorage.documents/tree/primary%3ACopies"
        val held = RealCopies("Star Racer.iso", "roms/PSP/Star Racer.iso", "primary:Copies/psp-game/Star Racer.iso")
        try {
            val copies = held.copies(psp.gameId, share, copiesTree)
            assertEquals("the copy itself is valid", copiesTree to held.copyDoc,
                GameCopies.forLaunch(copies, psp.gameId, share, held.sourceDoc,
                    null))
            val sent = Collections.synchronizedList(mutableListOf<Intent>())
            val outcome = launcher(source = { LaunchSource.FolderAway(share, held.sourceDoc, "Star Racer", "psp") },
                start = { sent += it }, copy = keptCopyProof(copies), onShare = { _, _ -> true })
                .launch(psp, RETURN_VOICE, null)
            assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.ShareAway), outcome)
            assertEquals("nothing sent", emptyList<Intent>(), sent)
            assertEquals("no copy run starts", CopyStart.OFF,
                GameCopies.start(copies, psp.gameId, "Star Racer", share,
                    held.sourceDoc))
        } finally { held.dispose() }
    }

    /** INV-830: a switched-off share with no copy kept is out of reach, not a deleted file, and nothing is prepared or sent. */
    @Test fun aShareSwitchedOffWithNoCopyIsOutOfReachNotMissing() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val before = launches.latest()
        val outcome = launcher(source = ready, start = { sent += it }, present = { _, _ -> false },
            onShare = { _, _ -> true }, answers = { _, _ -> false }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.ShareAway), outcome)
        assertEquals("nothing sent", emptyList<Intent>(), sent)
        assertEquals("nothing prepared or recorded", before, launches.latest())
    }

    /** INV-830, INV-418: a share that answers still says a file deleted since the scan is missing; its copy is not used. */
    @Test fun aShareThatAnswersStillSaysADeletedFileIsMissing() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val outcome = launcher(source = ready, start = { sent += it }, present = { _, _ -> false },
            onShare = { _, _ -> true }, answers = { _, _ -> true },
            copy = { _, t, _, _ -> tree to "1234-ABCD:Copies/psp-game/Star Racer.iso" }).launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.FileMissing), outcome)
        assertEquals("nothing sent", emptyList<Intent>(), sent)
    }

    /**
     * INV-830, INV-419: a switched-off server can hold a read for its whole socket timeout. The share gets its short
     * answer time, then the copy plays well inside the press's budget, never "timed out".
     */
    @Test fun aShareThatHoldsItsReadPlaysItsCopyInTime() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val original = "1234-ABCD:Roms/PSP/Star Racer.iso"
        val hold: (String, String) -> Boolean? = { _, _ -> Thread.sleep(30_000); true }
        val started = android.os.SystemClock.elapsedRealtime()
        val outcome = launcher(source = { LaunchSource.Ready(tree, original, "Star Racer", "psp") }, start = { sent += it },
            present = hold, onShare = { _, _ -> true }, answers = { _, _ -> Thread.sleep(30_000); true },
            copy = { _, _, _, present ->
                if (present == null) tree to "1234-ABCD:Copies/psp-game/Star Racer.iso" else null
            })
            .launch(psp, RETURN_VOICE, null)
        val took = android.os.SystemClock.elapsedRealtime() - started
        assertTrue("$outcome", outcome is LaunchOutcome.Sent)
        assertTrue("two short answer times, not the press's budget: $took ms", took < 2 * SHARE_ANSWER_MS + 3_000)
    }

    /**
     * Baseline 622 is off in 1.33.0.0 (Doug, 2026-11-25, after Codex's seventh release re-audit): a game whose folder
     * is out of reach is refused as such; no copy the person showed once is sent in its place.
     */
    @Test fun aFolderOutOfReachIsRefusedAndNothingElseIsSent() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        val before = launches.latest()
        val outcome = launcher(source = { LaunchSource.FolderUnavailable }, start = { sent += it })
            .launch(psp, RETURN_VOICE, null)
        assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.FolderUnavailable), outcome)
        assertEquals("nothing sent", emptyList<Intent>(), sent)
        assertEquals("nothing prepared or recorded", before, launches.latest())
    }

    /**
     * A kept copy held for real in this test's own cache folder: its bytes, the record naming it with their true
     * SHA-256, and a storage provider serving it, so the production kept-copy code reads the record and the file as on
     * a device. The game's original on the share reads as unchanged.
     */
    private inner class RealCopies(val name: String, val sourceDoc: String, val copyDoc: String) {
        private val folder = File(context.cacheDir, "realcopies-" + UUID.randomUUID()).also { check(it.mkdir()) }
        private val bytes = ByteArray(64 * 1024) { (it * 31 + 7).toByte() }
        private val file = File(folder, "kept.bin").also { it.writeBytes(bytes) }
        private val modified = 1_700_000_000_000L

        fun copies(gameId: String, share: String, copiesTree: String): android.content.Context {
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            val record = org.json.JSONObject().put("copies", org.json.JSONArray().put(org.json.JSONObject()
                .put("gameId", gameId).put("title", name).put("sourceTree", share).put("sourceDoc", sourceDoc)
                .put("size", bytes.size.toLong()).put("modified", modified).put("sha256", sha)
                .put("copyTree", copiesTree).put("copyDoc", copyDoc).put("lastUsed", 1L).put("pinned", false)
                .put("members", org.json.JSONArray())))
            File(folder, "game-copies.json").writeText(record.toString())
            val provider = object : android.content.ContentProvider() {
                override fun onCreate() = true
                override fun getType(uri: Uri) = "application/octet-stream"
                override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                    selectionArgs: Array<out String>?, sortOrder: String?): android.database.Cursor {
                    val doc = DocumentsContract.getDocumentId(uri)
                    check(doc == copyDoc || doc == sourceDoc) { "unexpected document $doc" }
                    val columns = checkNotNull(projection)
                    return android.database.MatrixCursor(columns).apply {
                        addRow(columns.map { column ->
                            when (column) {
                                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> name
                                DocumentsContract.Document.COLUMN_SIZE -> bytes.size.toLong()
                                DocumentsContract.Document.COLUMN_LAST_MODIFIED -> modified
                                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> doc
                                else -> null
                            }
                        }.toTypedArray<Any?>())
                    }
                }
                override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
                    check(DocumentsContract.getDocumentId(uri) == copyDoc && mode == "r")
                    return android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                }
                override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = error("read only")
                override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?,
                    selectionArgs: Array<out String>?): Int = error("read only")
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
                    error("read only")
            }
            val resolver = android.content.ContentResolver.wrap(provider)
            return object : android.content.ContextWrapper(this@GameLauncherTest.context) {
                override fun getFilesDir(): File = folder
                override fun getApplicationContext(): android.content.Context = this
                override fun getContentResolver(): android.content.ContentResolver = resolver
            }
        }

        fun dispose() { check(folder.deleteRecursively()) }
    }
}
