/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ExecutionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TestName
import org.junit.runner.RunWith
import com.goldenageretro.bbs.android.R as BbsR

/** Actual corruption, failed native rename, recovery and UI; no original data or permission changes (baseline103). */
@RunWith(AndroidJUnit4::class)
class BbsDiagnosticsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var storage: AndroidBbsTestStorage.Lease
    private lateinit var originals: Map<String, String>
    private var identity: ((android.content.Context) -> IdentityKey?)? = null
    private var relay: TestRelay? = null
    private val damaged = "test-only-unreadable-bbs".toByteArray()
    private lateinit var boardId: String

    @get:Rule(order = 0) val name = TestName()
    @get:Rule(order = 1) val fixture = object : ExternalResource() {
        override fun before() {
            originals = manifest()
            storage = AndroidBbsTestStorage.open(context)
            val dir = File(storage.directory, "bbs").apply { mkdirs() }
            when {
                name.methodName.startsWith("storageUnavailable") -> {
                    assertTrue(dir.delete())
                    dir.writeBytes(damaged)
                }
                name.methodName.startsWith("unreadable") -> {
                    BbsStateStore.SLOTS.forEach { File(dir, it).writeBytes(damaged) }
                }
                name.methodName.startsWith("audioAndBoards") -> {
                    val store = store(dir)
                    val first = BbsState.open(store, System::currentTimeMillis)
                    first.name = "Preserved fixture"
                    boardId = first.boards.create("Preserved board", false).id
                    first.boards.addPost(boardId, "Fixture", "11".repeat(32), "Owned post")
                    first.persist()
                    val loaded = store.load() as BbsStateStore.Load.Loaded
                    val form = loaded.state.toMutableMap()
                    // A checksummed saved reference to absent audio is an actual recovery case.
                    form["voice"] = mapOf("on" to true, "greeting" to "22".repeat(32), "messages" to emptyList<Any>())
                    store.save(form)
                    File(dir, "board-$boardId.json").writeBytes(damaged)
                }
            }
        }
        override fun after() {
            await("fixture quiescent after activity disposal") {
                !AndroidBbs.inFront && BbsService.current == null && AndroidBbs.call == null
            }
            storage.close()
            assertEquals("personal BBS data changed", originals, manifest())
        }
    }
    @get:Rule(order = 2) val ui = createAndroidComposeRule<MainActivity>()

    @Before fun prepareOwnedScreen() {
        relay = TestRelay()
        identity = BbsService.identity
        ui.activityRule.scenario.onActivity {
            it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    @After fun endOwnedService() {
        BbsService.identity = identity
        BbsService.turnOff(context)
        await("owned BBS ended") { BbsService.current == null && !BbsService.finishing }
        BbsService.factory = null
        relay?.close()
        relay = null
    }
    private fun store(dir: File = File(storage.directory, "bbs")) =
        BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder)
    private fun manifest(): Map<String, String> = listOf("bbs", "bbs-calls")
        .flatMap { File(context.noBackupFilesDir, it).walkTopDown().filter { f -> f.isFile }.toList() }
        .associate { it.relativeTo(context.noBackupFilesDir).invariantSeparatorsPath to
            MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b -> "%02x".format(b) } }
    private fun text(id: Int) = context.getString(id)
    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        // The shell draws first and fills its page when startup is ready (INV-23), so the first case's first press can
        // come before the tab is shown (October 14, API 37): wait for it, scrolling to it as needed.
        ui.waitUntil(15_000) { runCatching { node.performScrollTo() }; runCatching { node.assertIsDisplayed() }.isSuccess }
        node.assertIsDisplayed().performClick()
    }
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { what }
            Thread.sleep(25)
        }
    }
    private fun home() {
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_off)) }
    }

    private fun unavailableHome() {
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_storage_unavailable)) }
        ui.onAllNodesWithText(text(BbsR.string.bbs_storage_recovery)).onFirst().assertIsDisplayed()
        assertFalse("unavailable is not a default BBS", present(text(BbsR.string.bbs_default_name)))
        assertFalse("unavailable data cannot be edited", present(text(BbsR.string.bbs_manage)))
        assertFalse("unavailable data cannot start a BBS", present(text(BbsR.string.bbs_turn_on)))
        assertFalse("unavailable data cannot be acknowledged", present(text(BbsR.string.bbs_got_it)))
        assertFalse("unavailable is not saved", present(text(BbsR.string.bbs_saved)))
        assertTrue(ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
        assertArrayEquals(damaged, File(storage.directory, "bbs").readBytes())
        assertTrue(AndroidBbs.view(context).storageProblem is java.nio.file.NotDirectoryException)
        assertNull(BbsService.current)
        assertNull(AndroidBbs.call)
    }

    /** Repair only the owned obstruction, then publish real native state for the existing reader. */
    private fun repairUnavailableFixture(): Map<String, List<Byte>> {
        val dir = File(storage.directory, "bbs")
        assertArrayEquals(damaged, dir.readBytes())
        assertTrue(dir.delete())
        assertTrue(dir.mkdir())
        val state = BbsState.open(store(dir), System::currentTimeMillis)
        assertTrue(state.rename("Recovered BBS", "Preserved welcome"))
        boardId = state.boards.create("Preserved board", false).id
        state.boards.addPost(boardId, "Fixture", "11".repeat(32), "Preserved post")
        state.persist()
        File(dir, "unreadable-1-state-a").writeBytes(damaged)
        return dir.listFiles()!!.filter { it.isFile }.associate { it.name to it.readBytes().toList() }
    }

    @Test fun storageUnavailablePageSurvivesNavigationMashingAndRecreationThenReadsPreservedData() {
        unavailableHome()
        picture("storage-unavailable")
        repeat(3) { press("Library"); unavailableHome() }
        ui.activityRule.scenario.recreate()
        unavailableHome()
        press("Library")
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        assertFalse(AndroidBbs.inFront)
        val preserved = synchronized(AndroidBbs.lock) { repairUnavailableFixture() }
        AndroidBbs.retryPendingWrite()
        assertNull("hidden repair never starts a BBS", BbsService.current)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        home()
        ui.waitUntil(10_000) { present("Recovered BBS") }
        assertFalse("a retained valid BBS must not be described as empty", present("Your BBS starts empty"))
        assertNull(AndroidBbs.view(context).storageProblem)
        assertFalse(present(text(BbsR.string.bbs_storage_unavailable)))
        assertTrue(AndroidBbs.view(context).notices.single() is BbsState.Notice.Unreadable)
        picture("storage-recovered")
        preserved.forEach { (name, bytes) -> assertEquals(bytes, File(storage.directory, "bbs/$name").readBytes().toList()) }
        val owner = AndroidBbs.state(context)
        press(text(BbsR.string.bbs_boards))
        ui.waitUntil(10_000) { present("Preserved board") }
        assertEquals(1, AndroidBbs.view(context).posts[boardId]?.size)
        assertSame(owner, AndroidBbs.state(context))
        assertNull(BbsService.current)
        assertNull(AndroidBbs.call)
    }

    @Test fun storageUnavailableServiceRefusesConstructionAndRepairRequiresExplicitTurnOn() {
        unavailableHome()
        var constructions = 0
        BbsService.factory = { constructions++; ownedEngine() }
        assertTrue(BbsService.turnOn(context))
        await("owned service reports construction failure") {
            synchronized(AndroidBbs.lock) { constructions == 1 && BbsService.problem != null }
        }
        assertEquals("storage failure must not become an identity failure", BbsService.Problem.STORAGE_UNAVAILABLE, BbsService.problem)
        assertEquals(1, constructions)
        assertNull(BbsService.current)
        assertNull(AndroidBbs.call)
        unavailableHome()
        val preserved = synchronized(AndroidBbs.lock) { repairUnavailableFixture() }
        ui.waitUntil(10_000) { present("Recovered BBS") && present(text(BbsR.string.bbs_turn_on)) }
        assertNull(BbsService.current)
        assertEquals("repair must not retry service construction", 1, constructions)
        assertFalse(present(text(BbsR.string.bbs_identity_unavailable)))
        assertTrue(present(text(BbsR.string.bbs_start_storage_failed)))
        press(text(BbsR.string.bbs_turn_on))
        await("new explicit request starts owned engine") { BbsService.current != null }
        assertEquals(2, constructions)
        assertNull(BbsService.problem)
        assertEquals("Recovered BBS", BbsService.current!!.host.name)
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_on)) }
        preserved.forEach { (name, bytes) -> assertEquals(bytes, File(storage.directory, "bbs/$name").readBytes().toList()) }
    }
    private fun picture(label: String) {
        assertTrue("BBS diagnostic activity must own window focus", screenHasFocus())
        ui.waitForIdle()
        val bitmap = ui.onMainRoot().captureToImage().asAndroidBitmap()
        try {
            assertTrue("BBS diagnostic activity must own window focus", screenHasFocus())
            File(storage.directory, "$label.png").outputStream().use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
    private fun screenHasFocus(): Boolean {
        var focused = false
        ui.activityRule.scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
    }
    private fun ownedEngine(): BbsEngine = BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
        AndroidBbs.state(context), listOf(checkNotNull(relay).uri), "Owned fixture", "Welcome", System::currentTimeMillis,
        candidates = { emptyList() })

    @Test fun unreadableCopiesAreExplainedKeptAsideAndAcknowledgedAcrossRecreation() {
        home()
        val message = context.resources.getQuantityString(BbsR.plurals.bbs_state_unreadable, 2, 2)
        ui.waitUntil(10_000) { present(message) }
        ui.onAllNodesWithText(message).onFirst().performScrollTo().assertIsDisplayed()
        picture("unreadable")
        val aside = File(storage.directory, "bbs").listFiles()!!.filter { it.name.startsWith("unreadable-") }
        assertEquals(2, aside.size)
        aside.forEach { assertArrayEquals(damaged, it.readBytes()) }
        val stale = AndroidBbs.view(context).notices.toList()
        AndroidBbs.acknowledgeNotices(stale)
        assertEquals("a copied/stale list has no acknowledgment authority", 1, AndroidBbs.view(context).notices.size)
        val mainWrite = AtomicBoolean(false)
        lateinit var previousPolicy: android.os.StrictMode.ThreadPolicy
        ui.activityRule.scenario.onActivity {
            previousPolicy = android.os.StrictMode.getThreadPolicy()
            android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder(previousPolicy)
                .detectDiskWrites().penaltyListener(java.util.concurrent.Executor { it.run() }) { violation ->
                    if (violation.stackTrace.any { frame -> frame.className == BbsStateStore::class.java.name &&
                            frame.methodName == "writeFile" }) mainWrite.set(true)
                }.build())
        }
        try {
            press(text(BbsR.string.bbs_got_it))
            ui.waitUntil(10_000) { !present(message) }
            assertFalse("the real recovery journal cannot be written on the UI thread", mainWrite.get())
        } finally {
            ui.activityRule.scenario.onActivity { android.os.StrictMode.setThreadPolicy(previousPolicy) }
        }
        assertTrue("the real button acknowledgment survives a new native state/store",
            BbsState.open(store(), System::currentTimeMillis).notices.none { it is BbsState.Notice.Unreadable })
        AndroidBbs.acknowledgeNotices(stale)
        assertTrue("a stale acknowledgment cannot undo the current one", AndroidBbs.view(context).notices.isEmpty())
        ui.activityRule.scenario.recreate()
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_off)) }
        assertFalse(present(message))
        assertTrue(AndroidBbs.view(context).notices.isEmpty())
        aside.forEach { assertArrayEquals(damaged, it.readBytes()) }
        assertNull(BbsService.current)
    }

    @Test fun unreadableAcknowledgmentWhileOffShowsBusyFailureAndRetriesOnlyInFront() {
        home()
        val state = AndroidBbs.state(context)
        val shown = state.notices
        val before = File(storage.directory, "bbs").listFiles()!!.filter { it.name.startsWith("unreadable-") }
            .associate { it.name to it.readBytes().toList() }
        val receipt = File(storage.directory, "bbs/recovery-b").apply { assertTrue(mkdir()) }
        val keep = File(receipt, "owned").apply { writeText("receipt obstruction") }
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Thread {
            synchronized(AndroidBbs.lock) { held.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
        }.apply { isDaemon = true; start() }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        try {
            press(text(BbsR.string.bbs_got_it))
            val busy = text(BbsR.string.bbs_acknowledging)
            ui.waitUntil(5_000) { present(busy) }
            ui.onAllNodesWithText(busy).onFirst().assertIsNotEnabled().performTouchInput {
                repeat(4) { click() }
            }
            press("Library") // An admitted blocking write must retain its exact intent after leaving this box.
        } finally { release.countDown(); worker.join(5_000) }
        await("failed receipt after leaving") { state.acknowledgmentProblem != null }
        assertSame(shown, state.notices)
        assertFalse(AndroidBbs.view(context).writeFailed)
        assertTrue(AndroidBbs.view(context).acknowledgmentFailed)
        state.name = "Ordinary data can be saved"
        state.persist()
        assertTrue("ordinary success cannot clear the receipt failure", AndroidBbs.view(context).acknowledgmentFailed)
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_write_failed)) }
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Saved with failed receipt")
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_saved)) }
        assertTrue("Saved belongs to the ordinary name, not the failed receipt", AndroidBbs.view(context).acknowledgmentFailed)
        press("Library")
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        assertFalse(AndroidBbs.inFront)
        synchronized(AndroidBbs.lock) {
            assertTrue(keep.delete()); assertTrue(receipt.delete())
            AndroidBbs.retryPendingWrite()
            assertNotNull(state.acknowledgmentProblem)
            assertFalse("no hidden journal publication", receipt.exists())
        }
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        ui.waitUntil(15_000) { state.acknowledgmentProblem == null && state.notices.isEmpty() }
        assertNull(BbsService.current)
        assertNull(AndroidBbs.call)
        assertTrue(BbsState.open(store(), System::currentTimeMillis).notices.isEmpty())
        before.forEach { (name, bytes) -> assertEquals(bytes, File(storage.directory, "bbs/$name").readBytes().toList()) }
    }

    @Test fun unreadableAcknowledgmentWhileOnKeepsOrdinarySavedAuthorityAndRetriesThroughItsActor() {
        home()
        val state = AndroidBbs.state(context)
        state.name = "Saved before receipt"
        state.welcome = "Welcome"
        state.persist()
        val before = File(storage.directory, "bbs").listFiles()!!.filter { it.name.startsWith("unreadable-") }
            .associate { it.name to it.readBytes().toList() }
        val receipt = File(storage.directory, "bbs/recovery-b").apply { assertTrue(mkdir()) }
        val keep = File(receipt, "owned").apply { writeText("receipt obstruction") }
        BbsService.factory = { ownedEngine() }
        press(text(BbsR.string.bbs_turn_on))
        await("owned engine started") { BbsService.current != null }
        val engine = checkNotNull(BbsService.current)
        press(text(BbsR.string.bbs_got_it))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_write_failed)) && state.acknowledgmentProblem != null }
        assertTrue(AndroidBbs.view(context).acknowledgmentFailed)
        assertFalse(AndroidBbs.view(context).writeFailed)
        assertTrue(engine.rename("Saved despite receipt", "Welcome"))
        assertNotNull("ordinary actor save cannot clear the failed receipt", state.acknowledgmentProblem)
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("UI saved despite receipt")
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_saved)) }
        assertTrue(keep.delete()); assertTrue(receipt.delete())
        ui.waitUntil(15_000) { state.acknowledgmentProblem == null && state.notices.isEmpty() }
        assertSame(engine, BbsService.current)
        assertTrue(engine.isOn)
        assertFalse(AndroidBbs.view(context).acknowledgmentFailed)
        val reopened = BbsState.open(store(), System::currentTimeMillis)
        assertTrue(reopened.notices.isEmpty())
        assertEquals("UI saved despite receipt", reopened.name)
        before.forEach { (name, bytes) -> assertEquals(bytes, File(storage.directory, "bbs/$name").readBytes().toList()) }
    }

    @Test fun audioAndBoardsRecoveryReportsBothWithoutLosingTheBoardOrName() {
        home()
        val audio = context.resources.getQuantityString(BbsR.plurals.bbs_audio_skipped, 1, 1)
        val posts = context.resources.getQuantityString(BbsR.plurals.bbs_posts_lost, 1, 1)
        ui.waitUntil(10_000) { present(audio) && present(posts) }
        ui.onAllNodesWithText(posts).onFirst().performScrollTo().assertIsDisplayed()
        picture("audio-posts")
        val state = AndroidBbs.state(context)
        assertEquals("Preserved fixture", state.name)
        assertEquals("Preserved board", state.boards.all().single().name)
        assertTrue(state.boards.posts(boardId).isEmpty())
        assertFalse(state.voice.on)
        assertTrue("damaged board bytes remain retained after immutable relocation",
            File(storage.directory, "bbs").listFiles()!!.any { it.isFile && it.readBytes().contentEquals(damaged) })
        press(text(BbsR.string.bbs_got_it))
        ui.waitUntil(10_000) { !present(audio) && !present(posts) }
        ui.activityRule.scenario.recreate()
        assertTrue(AndroidBbs.view(context).notices.isEmpty())
    }

    @Test fun audioAndBoardsUnseenIncidentsSurviveNewPostsNavigationAndRecreation() {
        home()
        val state = AndroidBbs.state(context)
        assertEquals(2, state.notices.size)
        val retained = File(storage.directory, "bbs").listFiles()!!.filter { it.name.startsWith("lost-") }
            .associate { it.name to it.readBytes().toList() }
        state.boards.addPost(boardId, "New author", "33".repeat(32), "New valid post")
        state.name = "New saved name"
        state.persist()
        repeat(3) { press("Library"); home() }
        ui.activityRule.scenario.recreate()
        await("both unseen incidents remain") { AndroidBbs.view(context).notices.size == 2 }
        val fresh = BbsState.open(store(), System::currentTimeMillis)
        assertEquals(2, fresh.notices.size)
        assertEquals("New saved name", fresh.name)
        assertEquals("New valid post", fresh.boards.posts(boardId).single().text)
        retained.forEach { (name, bytes) -> assertEquals(bytes, File(storage.directory, "bbs/$name").readBytes().toList()) }
        assertNull(BbsService.current); assertNull(AndroidBbs.call)
    }

    @Test fun audioAndBoardsGotItIsDurableAcrossRecreationWithoutMainStateReplacement() {
        home()
        await("both payload notices loaded") { AndroidBbs.view(context).notices.size == 2 }
        val dir = File(storage.directory, "bbs")
        val main = BbsStateStore.SLOTS.filter { File(dir, it).isFile }.associateWith { File(dir, it).readBytes().toList() }
        val kept = dir.listFiles()!!.filter { it.name.startsWith("lost-") }.associate { it.name to it.readBytes().toList() }
        press(text(BbsR.string.bbs_got_it))
        await("shown payload incidents acknowledged") { AndroidBbs.view(context).notices.isEmpty() }
        assertTrue("receipt must survive a new native owner", BbsState.open(store(), System::currentTimeMillis).notices.isEmpty())
        ui.activityRule.scenario.recreate()
        await("recreated page reads acknowledged state") { AndroidBbs.view(context).notices.isEmpty() }
        main.forEach { (name, bytes) -> assertEquals("Got it must not replace main state", bytes, File(dir, name).readBytes().toList()) }
        kept.forEach { (name, bytes) -> assertEquals(bytes, File(dir, name).readBytes().toList()) }
        assertNull(BbsService.current); assertNull(AndroidBbs.call)
    }

    @Test fun audioAndBoardsFailedReceiptStaysVisibleThroughOrdinarySaveUntilRepair() {
        home()
        await("both payload notices loaded") { AndroidBbs.view(context).notices.size == 2 }
        val obstruction = File(storage.directory, "bbs/recovery-b").apply { assertTrue(mkdir()) }
        press(text(BbsR.string.bbs_got_it))
        await("failed receipt remains pending") { AndroidBbs.view(context).acknowledgmentFailed }
        val state = AndroidBbs.state(context)
        val shown = state.notices
        state.name = "Ordinary saved name"; state.persist()
        assertSame(shown, state.notices)
        assertNotNull(state.acknowledgmentProblem)
        ui.activityRule.scenario.recreate()
        await("recreation keeps failed payload receipt") {
            AndroidBbs.view(context).acknowledgmentFailed && AndroidBbs.view(context).notices.size == 2
        }
        assertTrue("new native owner still observes unacknowledged incidents",
            BbsState.open(store(), System::currentTimeMillis).notices.size == 2)
        assertTrue(obstruction.delete())
        // The retry belongs to a Compose effect: its normal test clock must advance as we await the receipt.
        ui.waitUntil("foreground retries the accepted exact receipt", 15_000) { AndroidBbs.view(context).notices.isEmpty() }
        val fresh = BbsState.open(store(), System::currentTimeMillis)
        assertTrue(fresh.notices.isEmpty())
        assertEquals("Ordinary saved name", fresh.name)
        assertNull(BbsService.current); assertNull(AndroidBbs.call)
    }

    @Test fun failedNativeWriteRemainsVisibleAndReadableUntilDurableRetrySucceeds() {
        home()
        AndroidBbs.state(context).persist() // first slot is state-b; next rename targets state-a.
        val obstruction = File(storage.directory, "bbs/state-a")
        assertTrue(obstruction.mkdir())
        val keep = File(obstruction, "owned-obstruction").apply { writeText("test-only-obstruction") }
        BbsService.factory = { ownedEngine() }
        press(text(BbsR.string.bbs_turn_on))
        await("owned engine started") { BbsService.current != null }
        val engine = checkNotNull(BbsService.current)
        try {
            engine.rename("Pending fixture", "Pending welcome")
            fail("a failed native rename must not report durable success")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is IOException)
        }
        assertNotNull("failed action published immediately", engine.writeProblem)
        assertEquals("Pending fixture", engine.inspect { _, host -> host.name })
        val failure = text(BbsR.string.bbs_write_failed)
        ui.waitUntil(10_000) { present(failure) && present(text(BbsR.string.bbs_state_on)) }
        assertSame(engine, BbsService.current)
        ui.onAllNodesWithText(failure).onFirst().performScrollTo().assertIsDisplayed()
        picture("write-failed")
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_write_pending)) }
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("UI pending fixture")
        ui.waitUntil(10_000) { present(failure) && engine.inspect { _, host -> host.name } == "UI pending fixture" }
        assertFalse("failed edit is not labeled saved", present(text(BbsR.string.bbs_saved)))
        assertTrue("pending marker cannot be acknowledged by reading", AndroidBbs.view(context).writeFailed)
        assertTrue(keep.delete())
        assertTrue(obstruction.delete())
        await("native timed retry durable") { engine.writeProblem == null }
        ui.waitUntil(10_000) { !present(text(BbsR.string.bbs_write_pending)) }
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_saved)) && !present(failure) }
        assertEquals("UI pending fixture", (store().load() as BbsStateStore.Load.Loaded).state["name"])
        assertTrue(engine.isOn)
    }

    @Test fun unusableIdentityIsExplainedAndOnlyAnExplicitRetryStartsTheBbs() {
        home()
        BbsService.identity = null
        BbsService.factory = null
        press(text(BbsR.string.bbs_turn_on))
        val message = text(BbsR.string.bbs_identity_unavailable)
        ui.waitUntil(10_000) { present(message) }
        assertNull(BbsService.current)
        assertEquals(BbsService.Problem.NO_IDENTITY, BbsService.problem)
        ui.onAllNodesWithText(message).onFirst().performScrollTo().assertIsDisplayed()
        picture("identity-unavailable")
        BbsService.identity = identity
        BbsService.factory = { ownedEngine() }
        // Merely restoring availability never starts the service.
        assertNull(BbsService.current)
        press(text(BbsR.string.bbs_turn_on))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_on)) && !present(message) }
        assertNull(BbsService.problem)
        assertTrue(checkNotNull(BbsService.current).isOn)
    }

    @Test fun failedWriteStaysPendingAfterTurnOffAndNewerOffStateFieldsBecomeDurable() {
        home()
        AndroidBbs.state(context).persist()
        val obstruction = File(storage.directory, "bbs/state-a")
        assertTrue(obstruction.mkdir())
        val keep = File(obstruction, "owned-obstruction").apply { writeText("test-only-obstruction") }
        var starts = 0
        BbsService.factory = { starts++; ownedEngine() }
        press(text(BbsR.string.bbs_turn_on))
        await("owned engine started") { BbsService.current != null }
        val engine = checkNotNull(BbsService.current)
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Pending before off")
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_write_failed)) }
        press(text(BbsR.string.bbs_back))
        press(text(BbsR.string.bbs_back))
        press(text(BbsR.string.bbs_turn_off))
        await("BBS ended despite failed save") { BbsService.current == null && !BbsService.finishing }
        ui.waitUntil(10_000) {
            present(text(BbsR.string.bbs_state_off)) && present(text(BbsR.string.bbs_write_pending))
        }
        assertTrue("failed write survives engine shutdown", AndroidBbs.view(context).writeFailed)
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        val relayDraft = checkNotNull(AndroidBbs.relayPolicyForUi()).draft
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("  Off latest fixture  ")
        ui.onAllNodes(hasSetTextAction()).filter(hasText(AndroidBbs.view(context).welcome))
            .assertCountEquals(1).onFirst().performTextReplacement("Latest welcome")
        // A timeout names both halves (October 14), so a red says which one is missing.
        runCatching {
            ui.waitUntil(10_000) {
                present(text(BbsR.string.bbs_write_failed)) && AndroidBbs.state(context).welcome == "Latest welcome"
            }
        }.onFailure {
            throw AssertionError("off-state edit: write failed shown=${present(text(BbsR.string.bbs_write_failed))}, " +
                "welcome=${AndroidBbs.state(context).welcome}, pending=${present(text(BbsR.string.bbs_write_pending))}, " +
                "saving=${present(text(BbsR.string.bbs_saving))}", it)
        }
        assertFalse("failed off-state edit is not saved", present(text(BbsR.string.bbs_saved)))
        assertEquals("ordinary edits leave the relay draft unchanged", relayDraft,
            checkNotNull(AndroidBbs.relayPolicyForUi()).draft)
        picture("write-failed-off")
        assertTrue(keep.delete())
        assertTrue(obstruction.delete())
        // The retry and the page's next read each wait a second of the test clock, which a waiting loop advances in small
        // steps: on the API 37 AVD that took over 10 s of real time (October 14), and the store was already saved.
        runCatching {
            ui.waitUntil(30_000) { present(text(BbsR.string.bbs_saved)) && !present(text(BbsR.string.bbs_write_pending)) }
        }.onFailure {
            throw AssertionError("after the obstruction went: saved=${present(text(BbsR.string.bbs_saved))}, " +
                "pending=${present(text(BbsR.string.bbs_write_pending))}, failed=${present(text(BbsR.string.bbs_write_failed))}, " +
                "inFront=${AndroidBbs.inFront}, writeFailed=${AndroidBbs.view(context).writeFailed}", it)
        }
        val durable = (store().load() as BbsStateStore.Load.Loaded).state
        assertEquals("Off latest fixture", durable["name"])
        assertEquals("Latest welcome", durable["welcome"])
        assertEquals("retry must not start another service", 1, starts)
        assertFalse(engine.isOn)
        assertNull(BbsService.current)
    }

    @Test fun offStateRetryIsWithdrawnWhileHiddenAndResumesOnTheLibraryWithoutStartingTheBbs() {
        home()
        AndroidBbs.state(context).persist()
        val obstruction = File(storage.directory, "bbs/state-a")
        assertTrue(obstruction.mkdir())
        val keep = File(obstruction, "owned-obstruction").apply { writeText("test-only-obstruction") }
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Library retry fixture")
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_write_failed)) && AndroidBbs.view(context).writeFailed }
        press(text(BbsR.string.bbs_back))
        press(text(BbsR.string.bbs_settings_appearance))
        press(text(BbsR.string.bbs_look_green))
        ui.waitUntil(10_000) { AndroidBbs.state(context).green }
        assertTrue(AndroidBbs.view(context).writeFailed)
        press("Library")
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        assertFalse(AndroidBbs.inFront)
        synchronized(AndroidBbs.lock) {
            assertTrue(keep.delete())
            assertTrue(obstruction.delete())
            AndroidBbs.retryPendingWrite()
            // No view read or lifecycle callback is permitted to secretly save while hidden.
            assertTrue(AndroidBbs.view(context).writeFailed)
            assertFalse(File(storage.directory, "bbs/state-a").exists())
        }
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        assertTrue("Library is in front after resume", AndroidBbs.inFront)
        // The retry belongs to a Compose effect: its normal test clock must advance as we await the native write.
        ui.waitUntil(15_000) { !AndroidBbs.view(context).writeFailed }
        assertNull(BbsService.current)
        val durable = (store().load() as BbsStateStore.Load.Loaded).state
        assertEquals("Library retry fixture", durable["name"])
        assertEquals(true, durable["green"])
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present("Library retry fixture") && present(text(BbsR.string.bbs_state_off)) }
        assertFalse(present(text(BbsR.string.bbs_write_pending)))
    }

    @Test fun aBlockingNativeDialogRefusesCaptureUntilTheActivityRegainsWindowFocus() {
        home()
        ui.waitUntil(10_000) { screenHasFocus() }
        lateinit var dialog: android.app.AlertDialog
        ui.activityRule.scenario.onActivity { activity ->
            dialog = android.app.AlertDialog.Builder(activity)
                .setTitle("Owned blocking fixture").setMessage("Test-only native focus boundary").create()
            dialog.show()
        }
        try {
            ui.waitUntil(10_000) { !screenHasFocus() }
            try {
                picture("blocked-focus")
                throw AssertionError("a blocking native dialog must refuse diagnostic capture")
            } catch (e: AssertionError) {
                assertEquals("BBS diagnostic activity must own window focus", e.message)
            }
            assertFalse("a refused capture must not publish an image", File(storage.directory, "blocked-focus.png").exists())
        } finally {
            ui.activityRule.scenario.onActivity { dialog.dismiss() }
        }
        ui.waitUntil(10_000) { screenHasFocus() }
        picture("unblocked-focus")
        assertTrue(File(storage.directory, "unblocked-focus.png").isFile)
    }

    @Test fun aNativeFolderFlushFailureKeepsItsActualCauseAsAnIoFailure() {
        try {
            // Our own proc directory supports opening, not durable fsync; no personal/system file is changed.
            AndroidBbs.syncFolder(File("/proc/self"))
            fail("a non-durable native folder flush must fail")
        } catch (e: IOException) {
            assertTrue("native failure cause was lost", e.cause is android.system.ErrnoException)
            assertEquals(android.system.OsConstants.EINVAL, (e.cause as android.system.ErrnoException).errno)
        }
        assertNull(BbsService.current)
    }
}
