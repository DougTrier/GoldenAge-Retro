/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.R as BbsR

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import com.goldenageretro.bbs.android.PcmSource
import com.goldenageretro.bbs.android.RATE
import com.goldenageretro.bbs.android.VoiceLeftovers
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.StartupLevel
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.launcher.recovery.StartupGuard
import com.goldenageretro.launcher.recovery.StartupOnce
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * QA-09.15, AV-12 (INV-323, INV-161, INV-162, INV-140, INV-212, INV-295; IMPLEMENTATION-BASELINE-540): Android ends
 * Goldenage while voice search listens or while a voice mail greeting records, and the next start is truthful.
 *
 * Runner contract (`scripts/Test-ProcessEndRecovery.ps1`, owned disposable emulator only). The host selects one method
 * and its phase, case, disruption and session by instrumentation arguments. Phase one starts the listen or recording,
 * writes its marker, reports ARMED with its process id and waits. The host then ends that process: SIGKILL of the pid
 * (as the low-memory killer does), `am force-stop` (as a battery manager does), `pm revoke` of the microphone (as
 * Settings does) or `pm install -r` of the same APK (an update over a running session). The host runs the matching
 * phase two in a new instrumentation, which proves a new process and checks the start: no safe mode or crash, nothing
 * half-saved shown as complete, the microphone message when it was revoked, nothing heard kept, and a working retry.
 *
 * A method the host did not select is skipped before anything starts and is never restart proof. Phase two without
 * phase one's marker, with another session's, or in the same process fails. Phase one fails if the listen or recording
 * ends before the host's disruption, or if the disruption leaves this process running.
 */
@RunWith(AndroidJUnit4::class)
class ProcessEndPhaseTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val session get() = requireNotNull(arguments.getString(SESSION))
    private val disruption get() = requireNotNull(arguments.getString(DISRUPTION))
    private val markerFile get() = File(File(context.filesDir, MARKER_DIRECTORY), "$session.marker")
    private val fixture get() = "${instrumentation.context.packageName}/${ProcessEndRecognitionFixture::class.java.name}"
    private var lease: AndroidBbsTestStorage.Lease? = null
    private var marker: ProcessEndMarker? = null

    /**
     * Before the activity: runs only the host's selected phase, on an owned emulator, then owns the BBS fixture storage
     * (a new one for phase one; phase one's own for phase two). Its clean-up runs only while this process lives.
     */
    @get:Rule(order = 0) val selection = TestRule { base, description ->
        object : Statement() {
            override fun evaluate() {
                val chosen = PHASES[description.methodName]
                assumeTrue("only the host's selected phase runs", chosen != null &&
                    arguments.getString(PHASE) == chosen.first && arguments.getString(CASE) == chosen.second)
                val (phase, case) = checkNotNull(chosen)
                assertEquals("the host's owned-emulator harness", HARNESS_VALUE, arguments.getString(HARNESS))
                assertTrue("owned emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
                assertTrue("a session id", UUID_FORMAT.matches(session))
                assertTrue("a known disruption", disruption in DISRUPTIONS)
                try {
                    if (phase == START) {
                        File(context.filesDir, MARKER_DIRECTORY).deleteRecursively()
                        if (case == VOICE_MAIL) lease = AndroidBbsTestStorage.open(context)
                    } else {
                        val read = ProcessEndMarker.read(markerFile)
                        marker = read
                        assertEquals("phase one's marker is this session's", session, read.session)
                        assertEquals("phase one ran this case", case, read.case)
                        assertEquals("phase one armed this disruption", disruption, read.disruption)
                        if (case == VOICE_MAIL) lease = AndroidBbsTestStorage.resume(context, read.fixture)
                    }
                    base.evaluate()
                } finally {
                    cleanUp()
                }
            }
        }
    }

    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    // ---- Voice search ----

    /** Phase one: a finished listen, then a hold the host ends while the recognizer still listens for this process. */
    @Test fun voiceSearchListensWhenTheHostEndsTheProcess() {
        keepScreenOn()
        ownStartVerified()
        voicePrerequisites()
        assertEquals("the host allowed the microphone, as the person did", PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        openVoiceSearch()
        // Words heard and shown in this process; the next one must neither show nor keep them (INV-162).
        holdUntilListening()
        liftFinger()
        ui.waitUntil(15_000) { present(ProcessEndRecognitionFixture.WORDS) }
        val pressed = holdUntilListening()
        arm(greeting = NONE, fixtureName = NONE, partialBytes = 0)
        awaitTheHostsDisruption("the listen (held ${SystemClock.elapsedRealtime() - pressed} ms)") {
            present(R.string.voice_listening)
        }
    }

    /** Phase two: a normal start, idle and silent; the permission message if revoked; nothing heard kept; a new listen. */
    @Test fun voiceSearchNextStartIsTruthful() {
        val before = checkNotNull(marker)
        val fresh = provenNewProcess(before)
        keepScreenOn()
        normalStart()
        val exit = endedWithoutACrash(before)
        voicePrerequisites()
        assertFalse("no recognizer still listens for the ended process (INV-161)", fixtureListening())
        reinstalledIfAsked(before)
        openVoiceSearch()
        assertTrue("the talk control is idle", present(R.string.voice_hold))
        assertFalse("not listening", present(R.string.voice_listening))
        assertFalse("no error claimed for the ended listen", present(R.string.voice_error))
        assertFalse("the earlier process's heard words are not shown (INV-162)", present(ProcessEndRecognitionFixture.WORDS))
        if (disruption == REVOKE) {
            assertEquals("the microphone was revoked", PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
            ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center); up() }
            answerThePermissionRequestNo()
            ui.waitUntil(10_000) { present(R.string.voice_permission_off) }
            assertTrue("the person can allow it from here", present(R.string.voice_allow))
            assertFalse("nothing listens", present(R.string.voice_listening) || fixtureListening())
            // The person allows the microphone again (as Android's dialog or Settings would) and leaves the question.
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
            press(text(R.string.voice_not_now))
            ui.waitUntil(10_000) { present(R.string.voice_hold) && !present(R.string.voice_permission_off) }
        } else {
            assertEquals("the microphone permission is unchanged", PackageManager.PERMISSION_GRANTED,
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        }
        // The person tries again: a new listen opens, hears and shows its words.
        holdUntilListening()
        liftFinger()
        ui.waitUntil(15_000) { present(ProcessEndRecognitionFixture.WORDS) }
        waitUntil(10_000, "the recognizer closed after the listen") { !fixtureListening() }
        val scanned = heardWordsKeptNowhere()
        verified(before, fresh, exit, "scanned=$scanned")
    }

    // ---- Voice mail ----

    /** Phase one: the BBS on, a complete greeting kept, then a second recording the host ends while it records. */
    @Test fun voiceMailRecordsWhenTheHostEndsTheProcess() {
        keepScreenOn()
        ownStartVerified()
        allowNotifications()
        TestRelay().use { relay ->
            BbsService.factory = { c ->
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), AndroidBbs.state(c), listOf(relay.uri),
                    "GoldenAge Retro BBS", "Welcome to my BBS.", System::currentTimeMillis,
                    candidates = { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) },
                    allowLoopback = true, poolSettings = FAST)
            }
            ui.waitUntil(20_000) { ui.onAllNodesWithText(text(R.string.bbs_tab)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            press(text(R.string.bbs_tab))
            ui.waitUntil(10_000) { present(BbsR.string.bbs_state_off) || present(BbsR.string.bbs_state_on) }
            press(text(BbsR.string.bbs_turn_on))
            ui.waitUntil(15_000) { present(BbsR.string.bbs_state_on) }
            press(text(BbsR.string.bbs_voice))
            ui.waitUntil(10_000) { present(BbsR.string.bbs_no_greeting) }
            // A complete greeting first: the durable one the cut recording must never replace.
            AndroidBbs.pcmForTesting = { ProcessEndTone(1_500) }
            press(text(BbsR.string.bbs_record))
            ui.waitUntil(20_000) { present(BbsR.string.bbs_greeting_saved) }
            ui.waitUntil(10_000) { !present(BbsR.string.bbs_no_greeting) }
            val kept = checkNotNull(AndroidBbs.view(context).greeting) { "the first greeting was kept" }
            val long = ProcessEndTone(30_000)
            AndroidBbs.pcmForTesting = { long }
            press(text(BbsR.string.bbs_record))
            val partial = File(context.cacheDir, VoiceLeftovers.RECORDING)
            ui.waitUntil(15_000) { (secondsLeft() ?: 30) <= 27 && partial.exists() }
            assertTrue("the BBS is on while it records", BbsService.current?.isOn == true)
            arm(greeting = sha256(kept), fixtureName = checkNotNull(lease).directory.name, partialBytes = partial.length(),
                bbsOn = true)
            awaitTheHostsDisruption("the recording") { !long.closed && secondsLeft() != null }
        }
    }

    /** Phase two: a normal start; the BBS off with its note; the complete greeting kept; nothing cut kept; a new recording. */
    @Test fun voiceMailNextStartIsTruthful() {
        val before = checkNotNull(marker)
        val fresh = provenNewProcess(before)
        keepScreenOn()
        normalStart()
        // The start itself removed what the ended recording left, before any page opened (INV-162, INV-323).
        assertFalse("a cut recording of the person's voice was left behind",
            File(context.cacheDir, VoiceLeftovers.RECORDING).exists())
        assertFalse("a copy of played audio was left behind", File(context.cacheDir, VoiceLeftovers.PLAYING).exists())
        val exit = endedWithoutACrash(before)
        reinstalledIfAsked(before)
        assertNull("the BBS did not turn itself back on (INV-140)", BbsService.current)
        val notices = context.getSystemService(NotificationManager::class.java).activeNotifications
        assertTrue("no notification still says the BBS is on", notices.none { it.notification.channelId == BbsService.CHANNEL })
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(BbsR.string.bbs_state_off) || present(BbsR.string.bbs_state_on) }
        assertTrue("the BBS is off", present(BbsR.string.bbs_state_off))
        ui.onAllNodesWithText(text(BbsR.string.bbs_off_note)).onFirst().assertIsDisplayed()
        press(text(BbsR.string.bbs_voice))
        ui.waitUntil(10_000) { present(BbsR.string.bbs_record) }
        val view = AndroidBbs.view(context)
        val greeting = checkNotNull(view.greeting) { "the complete greeting from before is still kept" }
        assertEquals("the kept greeting is the complete one, never the cut recording", before.greeting, sha256(greeting))
        assertTrue("its own length is shown", present(text(BbsR.string.bbs_greeting_length, view.greetingMs / 1000 / 60,
            view.greetingMs / 1000 % 60)))
        assertNull("no recording is claimed to be running", secondsLeft())
        assertFalse("the cut recording is not claimed saved", present(BbsR.string.bbs_greeting_saved))
        if (disruption == REVOKE) {
            assertEquals("the microphone was revoked", PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
            // The real route: no test sound, so Record asks Android, and the person says no.
            AndroidBbs.pcmForTesting = null
            press(text(BbsR.string.bbs_record))
            answerThePermissionRequestNo()
            ui.waitUntil(10_000) { present(BbsR.string.bbs_no_microphone) }
            assertNull("nothing records", secondsLeft())
            assertFalse("nothing was written", File(context.cacheDir, VoiceLeftovers.RECORDING).exists())
            // The person allows it again; the test sound is in place first, so no real microphone ever opens (INV-295).
            AndroidBbs.pcmForTesting = { ProcessEndTone(1_500) }
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        } else {
            AndroidBbs.pcmForTesting = { ProcessEndTone(1_500) }
        }
        // The person tries again: a new greeting records and is kept, and a finished recording leaves nothing behind.
        press(text(BbsR.string.bbs_record))
        ui.waitUntil(20_000) { present(BbsR.string.bbs_greeting_saved) }
        assertFalse("a finished recording leaves nothing", File(context.cacheDir, VoiceLeftovers.RECORDING).exists())
        verified(before, fresh, exit, "partialBytes=${before.partialBytes}")
    }

    // ---- Phases ----

    private fun arm(greeting: String, fixtureName: String, partialBytes: Long, bbsOn: Boolean = false) {
        val case = requireNotNull(arguments.getString(CASE))
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        ProcessEndMarker.write(markerFile, ProcessEndMarker(listOf(session, case, disruption, Process.myPid().toString(),
            Process.getStartElapsedRealtime().toString(), installed.toString(), System.currentTimeMillis().toString(),
            greeting, fixtureName, partialBytes.toString(), if (bbsOn) "1" else "0")))
        status("ARMED;session=$session;case=$case;disruption=$disruption;pid=${Process.myPid()}")
    }

    /** Waits for the host to end this process; [inProgress] must hold until then, or the case proves nothing. */
    private fun awaitTheHostsDisruption(what: String, inProgress: () -> Boolean): Nothing {
        val end = SystemClock.elapsedRealtime() + ARMED_WAIT_MS
        while (SystemClock.elapsedRealtime() < end) {
            check(inProgress()) { "$what ended on its own before the host's $disruption ended this process" }
            Thread.sleep(100)
        }
        throw AssertionError("the host's $disruption did not end this process within $ARMED_WAIT_MS ms")
    }

    private fun provenNewProcess(before: ProcessEndMarker): Int {
        assertNotEquals("phase two runs in a new process", before.pid, Process.myPid())
        assertNotEquals("a new process start", before.processStart, Process.getStartElapsedRealtime())
        return Process.myPid()
    }

    /**
     * Phase one's own start is verified before anything else: the case is a process end mid-operation, not mid-start.
     * An unverified start would count as a failed one (INV-23), so a case that stops before its phase two (a refused
     * disruption) would change the next case's start level. A first start after an install takes about 24 s to
     * verify on the API 30 AVD (baseline 540 root run, 2026-10-12).
     */
    private fun ownStartVerified() {
        // This start's level is set only after it was counted, so a zero read before it is the previous start's. The
        // start runs from composition, so the wait lets Compose advance rather than only sleeping.
        val guard = StartupGuard(context.noBackupFilesDir)
        val end = SystemClock.elapsedRealtime() + 60_000
        while (!(StartupOnce.level != null && guard.read() == 0)) {
            check(SystemClock.elapsedRealtime() < end) {
                "phase one's own start verified before the operation did not happen " +
                    "(level ${StartupOnce.level}, failed starts ${guard.read()})"
            }
            ui.waitForIdle()
            Thread.sleep(250)
        }
    }

    /** The app started normally: the shell, not the safe-mode screen, and its start verified (INV-23). */
    private fun normalStart() {
        val settings = hasText(text(R.string.settings)) and hasClickAction()
        ui.waitUntil(20_000) { ui.onAllNodes(settings).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("not the safe-mode screen", present(R.string.recovery_title))
        assertEquals("a normal start level", StartupLevel.Normal, StartupOnce.level)
        waitUntil(15_000, "the start verified with no failed start counted") {
            StartupGuard(context.noBackupFilesDir).read() == 0
        }
    }

    /**
     * How Android ended phase one's process, which must not be a crash or a hang, and no crash of the app since then (no
     * crash loop). An update may start the app's exit history afresh; every other way is recorded by Android.
     */
    private fun endedWithoutACrash(before: ProcessEndMarker): String {
        val manager = context.getSystemService(ActivityManager::class.java)
        val since = manager.getHistoricalProcessExitReasons(context.packageName, 0, 0).filter { it.timestamp >= before.armedAt }
        assertTrue("no crash or hang of the app since phase one armed: ${since.filter { it.reason in CRASHES }
            .joinToString { "${it.pid} ${it.reason} ${it.description}" }}", since.none { it.reason in CRASHES })
        val exit = manager.getHistoricalProcessExitReasons(context.packageName, before.pid, 0).firstOrNull { it.pid == before.pid }
        if (exit == null) {
            assertEquals("Android recorded how process ${before.pid} ended", REINSTALL, before.disruption)
            return "none"
        }
        return "${exit.reason}/${exit.status}"
    }

    private fun reinstalledIfAsked(before: ProcessEndMarker) {
        if (before.disruption != REINSTALL) return
        val now = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        assertTrue("the app was installed again over the running session", now > before.installed)
    }

    private fun verified(before: ProcessEndMarker, fresh: Int, exit: String, detail: String) =
        status("VERIFIED;session=$session;case=${before.case};disruption=$disruption;killedPid=${before.pid};" +
            "freshPid=$fresh;exit=$exit;$detail")

    private fun status(value: String) = instrumentation.sendStatus(STATUS_CODE, Bundle().apply { putString(STATUS_KEY, value) })

    /** Reached only while this process lives: phase two, or a phase one the host never ended (a failure). */
    private fun cleanUp() {
        AndroidBbs.pcmForTesting = null
        if (BbsService.current != null) {
            BbsService.turnOff(context)
            waitUntil(10_000, "the BBS off") { BbsService.current == null }
        }
        BbsService.factory = null
        lease?.let { owned ->
            waitUntil(10_000, "the BBS fixture quiescent") { !AndroidBbs.inFront && BbsService.current == null && AndroidBbs.call == null }
            owned.close()
            owned.directory.deleteRecursively()
        }
        // Phase one's fixture that phase two could not take up again: only that exact folder in the cache.
        marker?.fixture?.takeIf { lease == null && it != NONE }?.let { File(context.cacheDir, it) }
            ?.takeIf { Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) }?.deleteRecursively()
        lease = null
        markerFile.delete()
    }

    // ---- Voice search helpers ----

    private fun voicePrerequisites() {
        assertEquals("the host selected the canary recognizer", fixture,
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service"))
        assertTrue("voice is on in Settings", VoiceSwitch.on(context))
        // API 30: the route the test-owned recognizer stands in for (baseline 405); later APIs prefer on-device.
        assertEquals("the recognizer route", Recognizer.NetworkOnly, VoiceCapture.available(context))
        assertEquals("production input admission", VoiceInput.Available, VoiceInputCapability.check(context))
    }

    private fun openVoiceSearch() {
        val settings = hasText(text(R.string.settings)) and hasClickAction()
        ui.waitUntil(20_000) { ui.onAllNodes(settings).fetchSemanticsNodes().isNotEmpty() }
        if (present(R.string.voice_hold_hint)) return
        ui.onAllNodes(settings).onFirst().scrollIfNeeded().performClick()
        ui.onNodeWithText(text(R.string.voice_title)).performScrollTo().performClick()
        ui.waitUntil(15_000) { present(R.string.voice_hold_hint) }
    }

    /** Touches and holds the talk control until the recognizer listens; answers the network question once if asked. */
    private fun holdUntilListening(): Long {
        repeat(2) {
            val pressed = SystemClock.elapsedRealtime()
            ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
            ui.waitUntil(10_000) { present(R.string.voice_listening) || present(R.string.voice_network_use) }
            if (!present(R.string.voice_network_use)) {
                waitUntil(10_000, "the recognizer listening for this hold") { fixtureListening() }
                return pressed
            }
            // Android's recognizer here may use the network, which the screen asks about first; the person agrees.
            liftFinger()
            ui.onAllNodesWithText(text(R.string.voice_network_use)).filter(hasClickAction()).onFirst().performClick()
            ui.waitUntil(10_000) { !present(R.string.voice_network_use) && present(R.string.voice_hold) }
        }
        throw AssertionError("the network question came back after it was answered")
    }

    private fun liftFinger() {
        ui.onMainRoot().performTouchInput { up() }
        ui.waitForIdle()
    }

    private fun fixtureListening(): Boolean = shell("dumpsys activity service $fixture").contains("QA0915_LISTENING=1")

    /** INV-162: the canary words are in no file of the app's own storage (databases, preferences, files, cache). */
    private fun heardWordsKeptNowhere(): Int {
        val words = ProcessEndRecognitionFixture.WORDS
        val patterns = listOf(words.toByteArray(Charsets.UTF_8), words.toByteArray(Charsets.UTF_16LE))
        val root = context.dataDir
        var scanned = 0
        root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
            .filter { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            .forEach { file ->
                // A cache file removed while the walk runs was not kept.
                val found = try { containsAny(file, patterns) } catch (_: java.io.FileNotFoundException) { return@forEach }
                scanned++
                assertFalse("heard words kept in ${file.relativeTo(root)}", found)
            }
        assertTrue("the app's storage was scanned", scanned > 0)
        return scanned
    }

    /** Whether any of [patterns] occurs in [file], in one read of blocks overlapping by the longest pattern less one. */
    private fun containsAny(file: File, patterns: List<ByteArray>): Boolean {
        val overlap = patterns.maxOf { it.size } - 1
        val buffer = ByteArray(64 * 1024 + overlap + 1)
        file.inputStream().use { input ->
            var kept = 0
            var read = input.read(buffer, kept, buffer.size - kept)
            while (read >= 0) {
                val end = kept + read
                for (i in 0 until end) {
                    for (pattern in patterns) {
                        if (i + pattern.size <= end && pattern.indices.all { buffer[i + it] == pattern[it] }) return true
                    }
                }
                kept = minOf(overlap, end)
                System.arraycopy(buffer, end - kept, buffer, 0, kept)
                read = input.read(buffer, kept, buffer.size - kept)
            }
        }
        return false
    }

    // ---- Voice mail helpers ----

    /** The seconds-left count of a running recording, or null when none is shown. */
    private fun secondsLeft(): Int? {
        val shown = ui.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes()
            .flatMap { it.config.getOrElseNullable(SemanticsProperties.Text) { null }.orEmpty().map { line -> line.text } }
            .toSet()
        return (0..30).firstOrNull { n -> context.resources.getQuantityString(BbsR.plurals.bbs_recording_left, n, n) in shown }
    }

    /** Presses the first control with [label], scrolled into view first as a person would. */
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.assertIsDisplayed()
        node.performClick()
    }

    /**
     * The person allowed the BBS's notifications and, on Android 17+, its local network access; without the latter,
     * turning the BBS on raises Android's own request over the app (baseline 540 root run, 2026-10-12).
     */
    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) instrumentation.uiAutomation
            .grantRuntimePermission(context.packageName, LocalNetworkAccess.PERMISSION)
    }

    // ---- Shared helpers ----

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun present(id: Int) = present(text(id))

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!condition()) { check(SystemClock.elapsedRealtime() < end) { "$what did not happen" }; Thread.sleep(250) }
    }

    private fun keepScreenOn() {
        ui.activityRule.scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /**
     * Android's microphone request was launched: waits for it to pause the app, declines a dialog still on top after a
     * second with one Back, and waits for the app to be resumed (VoiceSearchTest's route; after earlier denials Android
     * answers without showing anything).
     */
    private fun answerThePermissionRequestNo() {
        val paused = SystemClock.elapsedRealtime() + 10_000
        while (ui.activityRule.scenario.state == Lifecycle.State.RESUMED) {
            check(SystemClock.elapsedRealtime() < paused) { "The permission request never paused the app" }
            Thread.sleep(100)
        }
        waitForResumed(allowOnTop = true)
        waitForResumed(allowOnTop = false)
    }

    /** Read through accessibility, never `dumpsys window`, whose lock polling once let the emulator's watchdog kill it. */
    private fun dialogOnTop() =
        instrumentation.uiAutomation.rootInActiveWindow?.packageName?.contains("permissioncontroller") == true

    private fun waitForResumed(allowOnTop: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var onTopSince = 0L
        var sentBack = false
        while (ui.activityRule.scenario.state != Lifecycle.State.RESUMED) {
            check(SystemClock.elapsedRealtime() < deadline) { "Goldenage never came back after the permission request" }
            if (allowOnTop && !sentBack && dialogOnTop()) {
                if (onTopSince == 0L) onTopSince = SystemClock.elapsedRealtime()
                if (SystemClock.elapsedRealtime() - onTopSince > 1_000) {
                    // Once only: a second Back after a slow dialog exit would close Goldenage itself.
                    instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); sentBack = true
                }
            } else onTopSince = 0L
            Thread.sleep(200)
        }
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    internal companion object {
        const val HARNESS = "qa0915Harness"
        const val HARNESS_VALUE = "owned-avd-v1"
        const val PHASE = "qa0915Phase"
        const val CASE = "qa0915Case"
        const val DISRUPTION = "qa0915Disruption"
        const val SESSION = "qa0915Session"
        const val START = "start"
        const val VERIFY = "verify"
        const val VOICE = "voice"
        const val VOICE_MAIL = "voicemail"
        const val REVOKE = "revoke"
        const val REINSTALL = "reinstall"
        val DISRUPTIONS = setOf("kill", "forcestop", REVOKE, REINSTALL)
        const val NONE = "none"
        const val STATUS_KEY = "qa0915"
        const val STATUS_CODE = 915
        const val MARKER_DIRECTORY = "qa0915"
        /** Longer than a 10-second listen and shorter than the 30-second recording's remainder. */
        const val ARMED_WAIT_MS = 25_000L
        val UUID_FORMAT = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val PHASES = mapOf(
            "voiceSearchListensWhenTheHostEndsTheProcess" to (START to VOICE),
            "voiceSearchNextStartIsTruthful" to (VERIFY to VOICE),
            "voiceMailRecordsWhenTheHostEndsTheProcess" to (START to VOICE_MAIL),
            "voiceMailNextStartIsTruthful" to (VERIFY to VOICE_MAIL),
        )
        val CRASHES = setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE)
        val FAST = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
            idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    }
}

/**
 * Phase one's record for phase two: exactly these fields in this order, each bounded, written atomically before ARMED.
 * Anything else is refused, never repaired.
 */
internal class ProcessEndMarker(private val values: List<String>) {
    init {
        require(values.size == FIELDS.size && FIELDS.indices.all { FIELDS[it].second.matches(values[it]) }) {
            "a malformed QA-09.15 marker"
        }
    }

    val session get() = values[0]
    val case get() = values[1]
    val disruption get() = values[2]
    val pid get() = values[3].toInt()
    val processStart get() = values[4].toLong()
    val installed get() = values[5].toLong()
    val armedAt get() = values[6].toLong()
    val greeting get() = values[7]
    val fixture get() = values[8]
    val partialBytes get() = values[9].toLong()

    fun encoded() = FIELDS.indices.joinToString("") { "${FIELDS[it].first}=${values[it]}\n" }

    companion object {
        private val FIELDS = listOf(
            "session" to ProcessEndPhaseTest.UUID_FORMAT,
            "case" to Regex("voice|voicemail"),
            "disruption" to Regex("kill|forcestop|revoke|reinstall"),
            "pid" to Regex("[1-9][0-9]{0,6}"),
            "processStart" to Regex("[0-9]{1,18}"),
            "installed" to Regex("[0-9]{1,18}"),
            "armedAt" to Regex("[0-9]{1,18}"),
            "greeting" to Regex("[0-9a-f]{64}|none"),
            "fixture" to Regex("bbs-fixture-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|none"),
            "partialBytes" to Regex("[0-9]{1,12}"),
            "bbsOn" to Regex("[01]"),
        )
        private const val MAX_BYTES = 1_024

        /** Written whole and flushed before ARMED is reported: the host may end the process the moment it reads that. */
        fun write(file: File, marker: ProcessEndMarker) {
            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()) { "no marker directory" }
            val atomic = AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(marker.encoded().toByteArray(Charsets.US_ASCII))
                atomic.finishWrite(stream)
            } catch (failure: Exception) {
                atomic.failWrite(stream)
                throw failure
            }
        }

        fun read(file: File): ProcessEndMarker {
            assertTrue("prerequisite: phase one ran first and left its marker", file.isFile)
            val bytes = AtomicFile(file).readFully()
            assertTrue("prerequisite: a marker of bounded size", bytes.size <= MAX_BYTES)
            val lines = String(bytes, Charsets.US_ASCII).split('\n')
            assertTrue("prerequisite: a complete marker", lines.size == FIELDS.size + 1 && lines.last().isEmpty())
            val values = FIELDS.indices.map { i ->
                val prefix = "${FIELDS[i].first}="
                assertTrue("prerequisite: marker field ${FIELDS[i].first}", lines[i].startsWith(prefix))
                lines[i].removePrefix(prefix)
            }
            return try { ProcessEndMarker(values) } catch (malformed: IllegalArgumentException) {
                throw AssertionError("prerequisite: ${malformed.message}", malformed)
            }
        }
    }
}

/** A 440 Hz tone standing in for the microphone at real time: no test ever opens a real microphone (INV-295). */
private class ProcessEndTone(private val ms: Int) : PcmSource {
    @Volatile var closed = false
    private var sent = 0
    override fun read(into: ShortArray): Int {
        val total = RATE * ms / 1000
        if (closed || sent >= total) return -1
        val n = minOf(into.size, total - sent)
        for (i in 0 until n) into[i] = (kotlin.math.sin(2 * Math.PI * 440 * (sent + i) / RATE) * 8_000).toInt().toShort()
        sent += n
        Thread.sleep(n * 1000L / RATE)
        return n
    }
    override fun close() { closed = true }
}
