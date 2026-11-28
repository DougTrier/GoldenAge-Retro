/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoute
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.startWithPath
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** One fault of the Faulty Emulator (tools/faulty-emulator), chosen by the entry point its route names. */
internal enum class Fault(private val activity: String, val receipt: String, val process: String) {
    ExitsAtOnce("ExitsAtOnceActivity", "exits", EmulatorFaultHarness.FIXTURE),
    Crashes("CrashesActivity", "crashes", EmulatorFaultHarness.FIXTURE + ":crashes"),
    Hangs("HangsActivity", "hangs", EmulatorFaultHarness.FIXTURE + ":hangs"),
    Waits("WaitsActivity", "waits", EmulatorFaultHarness.FIXTURE),
    Refuses("RefusesActivity", "refuses", EmulatorFaultHarness.FIXTURE);

    val component get() = ComponentName(EmulatorFaultHarness.FIXTURE, EmulatorFaultHarness.FIXTURE + "." + activity)

    /** A "view this file" route to this entry point: the shape every direct emulator route has (EmulatorRoutes). */
    val route get() = EmulatorRoute("fault529." + name.lowercase(), EmulatorFaultHarness.FIXTURE, component.className,
        setOf(EmulatorFaultHarness.SYSTEM))
}

/** A game of the test's own: its stable identity and the token its file name carries into the emulator's receipt. */
internal data class FaultGame(val target: LaunchTarget, val token: String) {
    /** The file under the launcher's own documents provider, the one source whose per-file grant it can always give. */
    fun source(context: Context) = LaunchSource.Ready(
        DocumentsContract.buildTreeDocumentUri(context.packageName + ".ownedfolders", FOLDER).toString(),
        "$FOLDER/$token.iso", "Fault $token", EmulatorFaultHarness.SYSTEM)

    /**
     * The player's saved emulator choice for this game: none, so its system's one route is used (SingleRoute). The
     * product reads it from the published library (LaunchChoiceRows.snapshot), which a test's own journal does not
     * have: there the read fails with "No current library" and the press ends Refused(Unavailable) before any route is
     * looked at (baseline 529, first device run). One value per game, so the recheck at the send compares equal reads.
     */
    val noChoice = LaunchChoiceSnapshot(UUID.randomUUID(), 1, target.gameId, target.platformId, UUID.randomUUID(), 1,
        NONE, NONE)

    private companion object {
        const val FOLDER = "shared-primary:Fault529"
        val NONE = LaunchPreference(null, null, null, 0)
    }
}

/**
 * The refusal case at the send: whether the launcher reached it at all, and, if the test shell could not take the
 * entry point away there, what it answered. The two are told apart so a press that never got that far is never read
 * as a broken shell, nor the reverse.
 */
internal class RefusalAtSend(private val faults: EmulatorFaultHarness) {
    @Volatile private var reached = false
    @Volatile private var failure: String? = null

    /** Runs on the main thread inside the launcher's send, after its last check and before Android's start. */
    fun takeEntryPointAway() {
        reached = true
        failure = faults.disableRefusal()
    }

    fun assertSetUp(outcome: LaunchOutcome) {
        assertTrue("the press never reached the send, so nothing could be refused there: $outcome", reached)
        assertNull("PRECONDITION_NOT_MET: the test shell could not disable the entry point at the send: $failure",
            failure)
    }
}

/**
 * The launcher's side of handing games to the Faulty Emulator (IMPLEMENTATION-BASELINE-529, INV-177), on the real
 * activity in [scenario].
 *
 * Everything from the route to the emulator is the product's own: the launcher reads the installed fixture through the
 * package manager (version, identity, entry point), builds the request with EmulatorRoutes, records it before the send
 * and starts it with startWithPath from the real activity. Four inputs are given, each on Goldenage's own side of the
 * hand-off and tested elsewhere: the route table (the product's is a closed list of real emulators), the game's
 * library entry, the player's saved emulator choice (none; [FaultGame.noChoice]), and the launcher's own folder grant
 * and file presence (INV-418, GameLauncherTest). What the emulator then does is observed only from outside: its
 * receipt line, its processes and what Android shows in front.
 */
internal class EmulatorFaultHarness(private val scenario: () -> ActivityScenario<MainActivity>) {
    val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    val context: Context = instrumentation.targetContext

    /**
     * The fixture must be installed and visible to the launcher, or every refusal below would only be its absence.
     * Visibility comes from installing it with `--force-queryable`; nothing in the launcher's manifest names it.
     */
    fun requireFixture() {
        val installed = try {
            context.packageManager.getPackageInfo(FIXTURE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        assertTrue("PRECONDITION_NOT_MET: the Faulty Emulator ($FIXTURE) is not installed, or not visible to the " +
            "launcher. Install it with: adb shell pm install -r -t --force-queryable <faulty-emulator-debug.apk>",
            installed)
        enableRefusal()
    }

    fun newGame() = FaultGame(LaunchTarget(UUID.randomUUID().toString(), SYSTEM), UUID.randomUUID().toString())

    /**
     * The real launcher on [journal], built on the real activity, sending [game] through [route] only. [starts] counts
     * every start the launcher makes; [atSend] runs on the main thread after the launcher's last check and before
     * Android's start, which is where the refusal case takes the entry point away.
     */
    fun launcher(journal: CapabilityJournal280, route: EmulatorRoute, game: FaultGame, starts: AtomicInteger,
        atSend: () -> Unit = {}): GameLauncher {
        lateinit var made: GameLauncher
        scenario().onActivity { activity ->
            made = GameLauncher(activity, journal.launches,
                start = { intent -> starts.incrementAndGet(); atSend(); startWithPath(activity, intent) },
                routes = { system -> listOf(route).filter { system in it.systems } },
                sourceOf = { id -> if (id == game.target.gameId) game.source(activity) else LaunchSource.NotInLibrary },
                readPreferences = { _, _ -> game.noChoice },
                holdsAccess = { true }, documentExists = { _, _ -> true })
        }
        return made
    }

    /** A press for a game whose emulator is not installed: admitted (never Busy), refused before anything is sent. */
    fun nextPress(journal: CapabilityJournal280): LaunchOutcome {
        val game = newGame()
        val starts = AtomicInteger()
        val outcome = runBlocking { launcher(journal, ABSENT, game, starts).launch(game.target, RETURN_LIBRARY, PLACE) }
        assertEquals("a press for a missing emulator sends nothing", 0, starts.get())
        return outcome
    }

    fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).let { fd ->
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes().decodeToString() }
    }

    /**
     * Every receipt line the fixture wrote for [token]: one per hand-off it actually received. Read from the fixture's
     * own provider, so a receipt that cannot be read fails here rather than reading as nothing delivered.
     */
    fun receipts(token: String): List<String> {
        val rows = checkNotNull(context.contentResolver.query(RECEIPTS, null, null, null, null)) {
            "PRECONDITION_NOT_MET: the Faulty Emulator's receipts could not be read"
        }
        val lines = rows.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        return lines.filter { it.startsWith("received ") && token in it }
    }

    fun awaitReceipt(token: String): String {
        check(within(RECEIPT_MS) { receipts(token).isNotEmpty() }) { "the Faulty Emulator never received the game" }
        return receipts(token).first()
    }

    fun pidOf(process: String): String = shell("pidof $process").trim()

    /** Every resumed activity Android lists, on every display (the Android 11 and 13 spellings; OdinRouteCheck). */
    fun front(): String = shell("dumpsys activity activities").lines()
        .filter { "ResumedActivity" in it || it.trimStart().startsWith("Resumed:") }.joinToString("\n")

    fun fixtureInFront(): Boolean = front().contains("$FIXTURE/")

    /** Android's own "isn't responding" or "has stopped" dialog for the fixture, answered; its window line, or null. */
    fun dismissFixtureDialog(): String? {
        val window = shell("dumpsys window windows").lines().firstOrNull {
            "Application Not Responding: $FIXTURE" in it || "Application Error: $FIXTURE" in it
        }?.trim() ?: return null
        // Answered as a person would, with the dialog's own control: Wait on a not-responding dialog (the hung process
        // keeps running, as Back left it on the emulator), Close app on a crash dialog. Android 11 on the Odin ignores
        // Back on both, and keeps a crashing process alive until its dialog is answered (INV-506; baseline 569).
        val id = if ("Application Not Responding" in window) "android:id/aerr_wait" else "android:id/aerr_close"
        val button = instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByViewId(id)?.firstOrNull()
        if (button == null) shell("input keyevent KEYCODE_BACK")
        else {
            val bounds = android.graphics.Rect().also { button.getBoundsInScreen(it) }
            shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        }
        return window
    }

    /** Ends the fixture's every process, the way Settings' Force stop does. Only ever the test's own fixture. */
    fun forceStopFixture() {
        shell("am force-stop $FIXTURE")
    }

    /** The refusal case's entry point, enabled again: a run that stopped midway must not leave it disabled. */
    fun enableRefusal() {
        shell("pm enable " + Fault.Refuses.component.flattenToShortString())
    }

    /**
     * Takes the refusal entry point away, as an emulator uninstalled or disabled at that instant would. Null once
     * Android reports it disabled; otherwise what the shell answered and the state Android reports, so a case that was
     * never set up says why.
     */
    fun disableRefusal(): String? {
        val answer = shell("pm disable " + Fault.Refuses.component.flattenToShortString()).trim()
        val state = context.packageManager.getComponentEnabledSetting(Fault.Refuses.component)
        return if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) null
            else "pm answered '$answer'; Android reports state $state"
    }

    fun resumed(): Boolean = scenario().state == Lifecycle.State.RESUMED

    /**
     * Waits up to [byItselfMs] for Goldenage to come back to the front on its own (Android shows the task below an
     * emulator's task when that task ends), then comes back the way the Goldenage icon does. Either way is the player
     * back where they were; which one is logged, never judged: what Android puts in front is Android's.
     */
    fun comeBack(byItselfMs: Long, what: String): String {
        val how = if (within(byItselfMs) { resumed() }) "by itself" else {
            context.startActivity(checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)))
            check(within(BACK_MS) { resumed() }) { "$what: Goldenage did not come back from its icon" }
            "from its icon"
        }
        Log.i(LOG, "$what: Goldenage came back $how")
        return how
    }

    /** The launcher's main thread answers within [ms]: whatever the emulator does, it is never held. */
    fun mainAnswers(ms: Long = ANSWER_MS): Boolean {
        val answered = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post { answered.countDown() }
        return answered.await(ms, TimeUnit.MILLISECONDS)
    }

    /**
     * The library the player sees, as one comparable value: each game's identity, system, title, hidden flag and
     * genres. A read the store says could not be made consistently is tried again, never compared as a change.
     */
    fun libraryDigest(): String {
        repeat(3) {
            when (val read = runBlocking { SearchLibrary.read(context) }) {
                is SearchLibraryRead.Ready -> {
                    val rows = read.games
                        .map { "${it.gameId}|${it.platformId}|${it.title}|${it.hidden}|${it.genreIds.sorted()}" }
                        .sorted().joinToString("\n")
                    val digest = MessageDigest.getInstance("SHA-256").digest(rows.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it.toInt() and 255) }
                    return "ready:${read.games.size}:$digest"
                }
                SearchLibraryRead.NoLibrary -> return "no library"
                SearchLibraryRead.Unavailable -> Thread.sleep(500)
            }
        }
        error("the library could not be read consistently three times")
    }

    fun within(ms: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + ms
        while (!condition()) {
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(POLL_MS)
        }
        return true
    }

    companion object {
        const val FIXTURE = "com.faulty.emulator"
        /** The fixture's application label, which the launcher names it by. */
        const val LABEL = "Faulty Emulator"
        const val SYSTEM = "psp"
        /** Where the player pressed Play: a library place with its words, which a return must give back exactly. */
        const val PLACE = "fault529 place"
        /** The fixture's read-only receipts (tools/faulty-emulator ReceiptsProvider). */
        val RECEIPTS: Uri = Uri.parse("content://$FIXTURE.receipts")
        const val LOG = "GoldenageFaultCheck"
        const val RECEIPT_MS = 20_000L
        const val BACK_MS = 30_000L
        const val ANSWER_MS = 5_000L
        const val POLL_MS = 250L
        /** A route to an emulator not installed: the missing case, and the press that proves the gate is free. */
        val ABSENT = EmulatorRoute("fault529.absent", "$FIXTURE.absent", "$FIXTURE.absent.Missing", setOf(SYSTEM))
    }
}

/**
 * Claims the return on every resume of the real activity, as the shell's resume observer does (MainActivity's
 * rememberVoiceReturn), on the test's own journal instead of the app's. Each claim is kept in resume order with whether
 * the activity had been paused (left for the emulator) before that resume.
 */
internal class ResumeClaims(private val launcher: GameLauncher) : LifecycleEventObserver {
    data class Claim(val resume: Int, val afterLeaving: Boolean, val record: LaunchRecord?)

    private val scope = MainScope()
    private var resumes = 0
    private var left = false
    private val claims = Collections.synchronizedList(mutableListOf<Claim>())
    private lateinit var owner: Lifecycle

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_PAUSE) left = true
        if (event != Lifecycle.Event.ON_RESUME) return
        val resume = resumes++
        val afterLeaving = left
        scope.launch { claims += Claim(resume, afterLeaving, launcher.returned()) }
    }

    /**
     * Starts observing the resumed activity, which claims at once, as a cold start's first resume does, and waits for
     * that first claim to finish, so it can never be mistaken for a later one.
     */
    fun attach(scenario: ActivityScenario<MainActivity>, harness: EmulatorFaultHarness): ResumeClaims {
        scenario.onActivity { owner = it.lifecycle; owner.addObserver(this) }
        check(harness.within(EmulatorFaultHarness.BACK_MS) { all().isNotEmpty() }) {
            "the resumed activity claimed nothing"
        }
        return this
    }

    /** Stops observing; an activity already destroyed by a failed test has nothing left to remove. */
    fun detach(scenario: ActivityScenario<MainActivity>) {
        try {
            scenario.onActivity { owner.removeObserver(this) }
        } catch (_: RuntimeException) {
            // Destroyed: its lifecycle no longer delivers anything to this observer.
        } finally {
            scope.cancel()
        }
    }

    fun all(): List<Claim> = synchronized(claims) { claims.sortedBy { it.resume } }

    /** The claim made by the first resume after the activity was left, once it has finished. */
    fun firstAfterLeaving(harness: EmulatorFaultHarness): Claim {
        check(harness.within(EmulatorFaultHarness.BACK_MS) { all().any { it.afterLeaving } }) {
            "the launcher came back but no resume claimed anything: ${all()}"
        }
        return all().first { it.afterLeaving }
    }
}
