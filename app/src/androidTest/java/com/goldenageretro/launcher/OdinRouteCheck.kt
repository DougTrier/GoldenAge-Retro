/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.accessibilityservice.AccessibilityService
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.FormatAnswer
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.GameScreens
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteFormats
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The automatic send check for every route on a real device (IMPLEMENTATION-BASELINE-52): for each installed emulator with a
 * game of its system in the library, send that system's first game through the real launcher, confirm the emulator came to
 * the front and the launch is recorded as sent to it, then leave with Home and come back the way the Goldenage icon does,
 * and confirm the real shell handled the return once without relaunching. Our side only (INV-177). A route passes only if
 * its emulator is still in front after the hand-off (INV-178): an emulator that crashes or closes on our request fails its
 * route. Emulators are never force-stopped; once back, each is closed the way Android reclaims a background app, so no
 * emulator is left holding a game for hours. Skipped where no route can be checked (every disposable emulator).
 *
 * On the Thor it runs under Doug's reviewed exception (INV-737, November 2, 2026): an emulator already running before the
 * run is the player's own session and is never sent a game or closed; only the exact titles the operator names are sent
 * (games with no save of the player's); and each send also reads back the screen the game is on (IMP-05.01) and what
 * the launcher draws and plays while the game runs (IMP-14.04).
 */
/** Apps whose background service runs with no screen while the player is signed in (INV-737, GameNative). */
private val SERVICE_ONLY = setOf("app.gamenative")

@RunWith(AndroidJUnit4::class)
class OdinRouteCheck {
    @get:Rule val scenario = androidx.test.ext.junit.rules.ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun waitFor(timeoutMs: Long, what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) { check(System.currentTimeMillis() < deadline) { what }; Thread.sleep(250) }
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { fd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes().decodeToString() }
        }

    /** The game's file type, from the library's own record of its document. */
    private fun format(game: com.goldenageretro.persistence.SearchGame): String? =
        (runBlocking { GameLaunches.open(context).source(game.gameId) } as? com.goldenageretro.persistence.LaunchSource.Ready)
            ?.let { RouteFormats.extension(it.documentId) }

    /**
     * Every resumed activity the activity manager lists. Android 11 names the line `mResumedActivity`; Android 13 lists
     * `ResumedActivity:` and per-display `Resumed:` lines only, so reading the old name alone failed every route on the
     * Flip 2 (2026-10-10). All are kept, so an emulator resumed on a second display counts too.
     */
    private fun front(): String = shell("dumpsys activity activities").lines()
        .filter { "ResumedActivity" in it || it.trimStart().startsWith("Resumed:") }.joinToString("\n")

    /**
     * Android's own "isn't responding" or "has stopped" dialog for [packageName], found by the window titles AOSP gives them
     * (AppNotRespondingDialog, AppErrorDialog). A hung emulator is still the resumed activity, so being in front alone
     * passed DuckStation while it hung on the Odin (2026-10-10, found only by reviewing the screenshot).
     */
    private fun systemDialogFor(packageName: String): String? = shell("dumpsys window windows").lines().firstOrNull {
        "Application Not Responding: $packageName" in it || "Application Error: $packageName" in it
    }?.trim()

    @Test fun everyInstalledRouteAcceptsItsGameAndTheReturnIsHandledOnce() {
        val library = runBlocking { SearchLibrary.read(context) }
        assumeTrue("needs a library", library is SearchLibraryRead.Ready)
        val listed = (library as SearchLibraryRead.Ready).games
        // Every route this build offers: in a test build that includes the candidates, which this run proves or
        // withdraws (IMP-03.15 to IMP-03.19).
        // An optional "routes" argument (verify.py --test-arg routes=a,b) re-checks named routes alone.
        val only = InstrumentationRegistry.getArguments().getString("routes")?.split(',')?.filter { it.isNotBlank() }?.toSet()
        // An optional "titles" argument (exact titles, separated by |) limits the games sent to those the operator chose:
        // on a person's device, games with no save of theirs, so a proof never opens an existing save (INV-737).
        val titles = InstrumentationRegistry.getArguments().getString("titles")?.split('|')?.filter { it.isNotBlank() }?.toSet()
        val games = listed.filter { titles == null || it.title in titles }
        val checks = EmulatorRoutes.offered().filter { only == null || it.id in only }.mapNotNull { route ->
            val installed = runCatching { context.packageManager.getPackageInfo(route.packageName, 0) }.getOrNull() ?: return@mapNotNull null
            // Two games where there are two: the warm send uses the second (a new game while one runs, PPSSPP #18405).
            // Proved with files the emulator documents it opens (baseline 498); an unknown type only when there is none,
            // and never one it cannot open: a .7z sent to Dolphin measured the format, not the route (2026-10-10).
            val ofSystem = games.filter { SearchLibrary.canonicalSystem(it.platformId) in route.systems }.sortedBy { it.title.lowercase() }
            fun answered(answer: FormatAnswer) = ofSystem.asSequence().filter { route.formats.answer(format(it)) == answer }.take(2).toList()
            val pair = answered(FormatAnswer.Supported).ifEmpty { answered(FormatAnswer.Unknown) }
            if (pair.isEmpty()) return@mapNotNull null
            Triple(route, installed.versionName ?: "unknown", pair)
        }
        assumeTrue("needs at least one installed route with a game", checks.isNotEmpty())
        val results = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val started = mutableSetOf<String>()
        for ((route, version, pair) in checks) {
            // An emulator running before this run started it holds the player's own session: it is never sent a game and
            // never closed (INV-737). Listed, not failed.
            if (route.packageName !in started && running(route.packageName)) {
                val line = "${route.id} ${route.packageName} $version: already running before this run, left alone"
                results += line
                unchecked += line
                Log.i("GoldenageRouteCheck", "DONE $line")
                continue
            }
            started += route.packageName
            // Cold: the emulator is not running (INV-178). Closed the way Android reclaims a background app, never force-stopped.
            // An emulator that survives that (Eden on the Flip 2, 2026-10-10) is not cold, so its send proves nothing cold.
            shell("am kill ${route.packageName}")
            Thread.sleep(1_000)
            val cold = if (running(route.packageName)) {
                Result.failure(IllegalStateException("not cold: still running after Android's background kill"))
            } else runCatching { sendAndReturn(route, pair.first(), "cold") }
            // Warm: the emulator is already running. If the cold send failed, open the emulator itself first, then leave it.
            if (cold.isFailure) openAndLeave(route.packageName)
            val warm = runCatching { sendAndReturn(route, pair.last(), "warm") }
            shell("am kill ${route.packageName}")
            val line = "${route.id} ${route.packageName} $version: cold (${pair.first().title}) ${verdict(cold)}, " +
                "warm (${pair.last().title}) ${verdict(warm)}"
            results += line
            // Written as each route ends, so a run stopped by its limit still says what each finished route did.
            Log.i("GoldenageRouteCheck", "DONE $line")
            // RetroArch's cores cannot be confirmed until the player grants core access on this device (INV-377): such a
            // route is refused before anything is sent, which proves nothing either way, so it is listed, not failed.
            if (listOf(cold, warm).all { "CoreUnknown" in it.exceptionOrNull()?.message.orEmpty() }) unchecked += line
            // A route the launcher does not offer on this device (its entry point is missing, as with Dolphin Handheld
            // 1.2.1 on the Flip 2) is never sent anything, so there is nothing to prove there: listed, not failed.
            else if (listOf(cold, warm).all { it.exceptionOrNull()?.message == "route not offered" }) unchecked += line
            else if (cold.isFailure || warm.isFailure) failures += line
        }
        results.forEach { Log.i("GoldenageRouteCheck", it) }
        unchecked.forEach { Log.i("GoldenageRouteCheck", "NOT CHECKED (core access not granted, or not offered, here): $it") }
        assertTrue("no route could be checked on this device", checks.size > unchecked.size)
        assertTrue("routes that fail INV-178:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    private val unchecked = mutableListOf<String>()

    private fun verdict(result: Result<Unit>): String =
        result.exceptionOrNull()?.let { "FAILED (${it.message})" } ?: "sent, stayed in front, returned once"

    /** Opens [packageName] from its own launcher entry, then comes back to Goldenage, leaving it running. */
    private fun openAndLeave(packageName: String) {
        context.packageManager.getLaunchIntentForPackage(packageName)?.let {
            context.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            Thread.sleep(6_000)
        }
        bringBack()
    }

    private fun bringBack() {
        instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        Thread.sleep(1_500)
        // Where the test build is a Home candidate with no default, Home opens Android's picker. It is closed with Back,
        // never answered, so the player's Home choice is untouched and no picker is left for the next run (the Odin,
        // October 14: verify refused the next run over it).
        if ("ResolverActivity" in shell("dumpsys window").lines().firstOrNull { "mCurrentFocus" in it }.orEmpty()) {
            shell("input keyevent KEYCODE_BACK")
            Thread.sleep(500)
        }
        context.startActivity(requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)))
        waitFor(30_000, "Goldenage did not come back") { scenario.scenario.state == Lifecycle.State.RESUMED }
    }

    /**
     * One send through the real launcher, a settle in front, Home, and the return handled once by the real shell. A
     * screenshot of the settled hand-off is kept for review, because being in front does not show a game rather than the
     * emulator's own menu (Flycast #1584); it is written to the app's external route-proofs folder and pulled by the operator.
     */
    private fun sendAndReturn(route: com.goldenageretro.launcher.launch.EmulatorRoute, game: com.goldenageretro.persistence.SearchGame,
        pass: String) {
        // The launcher is made with the activity, but called from this thread: it sends on the main thread itself.
        lateinit var launcher: GameLauncher
        scenario.scenario.onActivity { launcher = GameLauncher.open(it) }
        val target = LaunchTarget(game.gameId, game.platformId)
        // The screen chosen for this game, read as the launcher reads it, before the send (IMP-05.01): once the emulator
        // runs, the read is no longer the one the launch used.
        val chosen = runBlocking { GameScreens.forGame(context, GameLaunches.open(context).screenOrders(), game.gameId,
            SearchLibrary.canonicalSystem(game.platformId)) }
        val screens = screensRead()
        Log.i("GoldenageRouteCheck", "SCREENS ${route.id} $pass: $screens")
        // Choose this route exactly as the Play-with sheet does (offered option, durable save, confirmed send), then put
        // the game's own preference back: a route proof never leaves a choice behind on the player's device.
        val preferences = GameLaunches.open(context).preferences()
        val before = runBlocking { preferences.read(game.gameId, game.platformId) }
        try {
            val offered = runBlocking { launcher.launch(target, RETURN_VOICE, null, route.id) }
            check(offered is LaunchOutcome.NeedsChoice) { "$offered" }
            val option = offered.choices.options.singleOrNull { it.routeId == route.id } ?: error(
                if (offered.choices.coreInventoryUnknown) "route not offered: CoreUnknown" else "route not offered")
            val command = checkNotNull(offered.choices.command(option, LaunchChoiceScope.Game, askEveryTime = false))
            val saved = runBlocking { launcher.choose(command) }
            check(saved is LaunchChoiceResult.Durable) { "choice not saved: $saved" }
            sendAndReturn(launcher, route, chosen, runBlocking { launcher.launch(target, RETURN_VOICE, null, route.id,
                RouteConfirmation(command, saved)) }, pass)
        } finally {
            val now = runBlocking { preferences.read(game.gameId, game.platformId) }
            if (now.game.routeId != before.game.routeId || now.game.askEveryTime != before.game.askEveryTime) {
                val restored = runBlocking { preferences.choose(LaunchChoiceCommand(java.util.UUID.randomUUID(), now,
                    LaunchChoiceScope.Game, before.game.routeId, before.game.routeFingerprint, before.game.askEveryTime)) }
                check(restored is LaunchChoiceResult.Durable) { "the game's own preference was not restored: $restored" }
            }
        }
    }

    /**
     * Whether [packageName] is running a session of the player's (INV-737). GameNative keeps its Steam service running in
     * the background whenever the player is signed in, with no screen open, so for it only an open screen counts (Doug,
     * 2026-11-03: "Yes, narrow it"); every other app counts as running while its process exists.
     */
    private fun running(packageName: String): Boolean =
        if (packageName in SERVICE_ONLY) "u0 $packageName/" in shell("dumpsys activity activities")
        else shell("pidof $packageName").isNotBlank()

    /** The displays on which [packageName] has a resumed activity, from the per-display sections of the activity dump. */
    private fun resumedDisplays(packageName: String): Set<Int> {
        var display: Int? = null
        val found = mutableSetOf<Int>()
        for (line in shell("dumpsys activity activities").lines()) {
            Regex("^Display #(\\d+)").find(line)?.let { display = it.groupValues[1].toInt() }
            if (line.trimStart().startsWith("Resumed:") && "$packageName/" in line) display?.let { found += it }
        }
        return found
    }

    /** What the screen choice reads (IMP-05.01): the usable screens and whether a confirmed arrangement is saved for them. */
    private fun screensRead(): String = try {
        val usable = UsableSurfaces.usable(AndroidCapabilityObserver(context).observe())
        val ids = usable.map { it.sessionId }
        val key = Arrangement.configurationKey(usable.map(DisplaySignature::of))
        val saved = runBlocking { DisplayArrangements.open(context).read(DisplayArrangements.configurationDigest(key)) } != null
        // The key itself, so a mismatch with the setup screen's can be read (INV-740): display traits only.
        "usable $ids, arrangement saved $saved, key $key"
    } catch (failure: Exception) {
        "unreadable: $failure"
    }

    /** The physical ID `screencap -d` takes for logical display [displayId], from Android's display dump; null if unread. */
    private fun physicalDisplay(displayId: Int): String? = shell("dumpsys display").lines()
        .firstOrNull { "mBaseDisplayInfo" in it && "displayId $displayId\"" in it }
        ?.let { line -> Regex("uniqueId \"local:(\\d+)\"").find(line)?.groupValues?.get(1) }

    /** Frames this app has drawn since it started, as Android's graphics dump counts them; null if unreadable. */
    private fun framesDrawn(): Long? = Regex("Total frames rendered: (\\d+)")
        .find(shell("dumpsys gfxinfo ${context.packageName}"))?.groupValues?.get(1)?.toLongOrNull()

    /** This app's audio players that Android lists as started. */
    private fun startedPlayers(): Int = shell("dumpsys audio").lines()
        .count { "u/pid:${android.os.Process.myUid()}/" in it && "state:started" in it }

    private fun sendAndReturn(launcher: GameLauncher, route: com.goldenageretro.launcher.launch.EmulatorRoute,
        chosen: Int?, outcome: LaunchOutcome, pass: String) {
        try {
            assertTrue("$outcome", outcome is LaunchOutcome.Sent)
            // On two screens the game may open on the other one, where the launcher stays resumed beside it (IMP-05.01).
            waitFor(30_000, "the emulator never came to the front") {
                scenario.scenario.state != Lifecycle.State.RESUMED || resumedDisplays(route.packageName).isNotEmpty()
            }
            waitFor(10_000, "never marked sent") { runBlocking { GameLaunches.open(context).latest() }?.state == LaunchState.Dispatched }
            val sent = runBlocking { GameLaunches.open(context).latest() }!!
            assertEquals(route.packageName, sent.emulatorPackage)
            // Still in front after the hand-off settles: an emulator that crashed or closed on our request fails its route.
            // DuckStation and Redream showed black at 8 s; their proof waits longer (Doug, A6, 2026-09-30).
            Thread.sleep(if (route.id in setOf("duckstation.boot", "redream.view")) 25_000 else 8_000)
            // The proof (INV-178): the whole display as the player sees it, captured in-process and saved with the app's
            // own files, where adb can pull it.
            // On two screens the proof is of the screen the game resumed on (INV-743): Android 13's own screenshot
            // reads the default display only, so another screen is captured by its physical ID.
            val proof = java.io.File(checkNotNull(context.getExternalFilesDir("route-proofs")), "${route.id}-$pass.png")
            val elsewhere = resumedDisplays(route.packageName).firstOrNull { it != android.view.Display.DEFAULT_DISPLAY }
                ?.let(::physicalDisplay)
            if (elsewhere != null) {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    instrumentation.uiAutomation.executeShellCommand("screencap -p -d $elsewhere")).use { input ->
                    proof.outputStream().use { input.copyTo(it) }
                }
                check(proof.length() > 0) { "no screenshot of display $elsewhere" }
            } else {
                val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }
                proof.outputStream().use { shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            systemDialogFor(route.packageName)?.let { dialog ->
                // Dismissed the way Back does, which is "Wait": the emulator is never closed for the player, and the dialog
                // is not left over the next route's proof.
                shell("input keyevent KEYCODE_BACK")
                error("the emulator stopped responding: $dialog")
            }
            // A front the check cannot read is the check's failure, never the emulator's (INV-177).
            val shown = front()
            check(shown.isNotEmpty()) { "the check could not read the resumed activity on this Android version" }
            assertTrue("the emulator did not stay in front with the game", shown.contains("${route.packageName}/"))
            // Two screens (IMP-05.01): the game is on the screen the launcher chose for it, as Android reports it.
            val on = resumedDisplays(route.packageName)
            val where = chosen?.toString() ?: "none (the caller's)"
            Log.i("GoldenageRouteCheck", "SCREEN ${route.id} $pass: chosen $where, resumed on $on")
            if (chosen != null) assertTrue("the game is not on the screen chosen for it ($chosen): $on", chosen in on)
            // While the game plays, what the launcher draws and plays over ten seconds (IMP-14.04), recorded for review.
            val framesBefore = framesDrawn()
            Thread.sleep(10_000)
            val framesAfter = framesDrawn()
            val drawn = if (framesBefore != null && framesAfter != null) (framesAfter - framesBefore).toString() else "unreadable"
            Log.i("GoldenageRouteCheck", "PAUSE ${route.id} $pass: frames drawn $drawn, audio players started ${startedPlayers()}")
            bringBack()
            // The real shell handles the return on resume; it marks this launch returned, once, and starts nothing new.
            waitFor(10_000, "the shell never handled the return") {
                runBlocking { GameLaunches.open(context).latest() }?.state == LaunchState.Returned
            }
            val back = runBlocking { GameLaunches.open(context).latest() }!!
            assertEquals("the return is this launch, and nothing was relaunched", sent.launchId, back.launchId)
            assertEquals("handled once", null, runBlocking { GameLauncher.open(context).returned() })
        } catch (failure: Throwable) {
            // Leave a failed route's crash dialog or screen behind us, and let the shell settle the launch, before the next.
            if (scenario.scenario.state != Lifecycle.State.RESUMED) bringBack()
            throw failure
        }
    }
}
