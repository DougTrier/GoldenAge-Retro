/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import androidx.compose.runtime.BroadcastFrameClock
import com.goldenageretro.hardware.VoiceDecision
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Coming back to Voice search after a voice launch (IMP-28.03, baseline 116; INV-21/162/177): the returned game is found
 * again by its stable game ID and platform only, never by what was said. Real Compose state and the real shell; saved
 * state is a round trip through a test-owned SaveableStateRegistry into a fresh composition, a simulation of restoring
 * saved state, not a new activity or process death. Only the journal's return, the library read and the launch call are
 * replaced by synthetic fixtures through the screens' narrow hooks. These tests prove which game is shown, focused and
 * chosen, not that a game started, not actual process death, and not what any database holds.
 */
@RunWith(AndroidJUnit4::class)
class VoiceReturnTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val now = AtomicLong(1_000)
    private val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
    private val chosen = Collections.synchronizedList(mutableListOf<String>())
    private val queries = Collections.synchronizedList(mutableListOf<String?>())
    @Volatile private var controller: VoiceController? = null
    @Volatile private var keyboardMode = false
    /** One 60 Hz frame, for the focus probe's test-owned frame clock. */
    private val frameNanos = 16_666_667L
    /** A distinctive synthetic "legacy query": it must never be shown, saved or used. */
    private val canary = "zq-return-canary-41b"

    // Similar titles: only the stable ID and the platform tell the two "Star Racer" games apart.
    private val snes = SearchGame(UUID.randomUUID().toString(), "Star Racer", "snes")
    private val n64 = SearchGame(UUID.randomUUID().toString(), "Star Racer", "n64")
    private val dx = SearchGame(UUID.randomUUID().toString(), "Star Racer DX", "snes")
    private val secret = SearchGame(UUID.randomUUID().toString(), "Secret Racer", "snes", hidden = true)
    private val racers = (1..30).map { SearchGame(UUID.randomUUID().toString(), "Star Racer %02d".format(it), "gba") }
    @Volatile private var read: SearchLibraryRead = SearchLibraryRead.Ready(listOf(snes, n64, dx, secret))
    /** While true, each library read waits for the test to complete it, in the order the reads began. */
    @Volatile private var gating = false
    private val pending = Collections.synchronizedList(mutableListOf<CompletableDeferred<Unit>>())
    private suspend fun libraryRead(): SearchLibraryRead {
        if (gating) CompletableDeferred<Unit>().also { pending += it }.await()
        return read
    }
    private val returned = mutableStateOf<VoiceReturn?>(null)
    private val shown = mutableStateOf(true)

    private fun text(id: Int) = context.getString(id)
    private fun present(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun anywhere(text: String) = ui.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty()
    private fun count(n: Int) = context.resources.getQuantityString(R.plurals.voice_count, n, "$n")

    /**
     * The results list's own scroll position from its semantics (0 at its top). October 14: below 600 dp the panels
     * stack (baseline 568) and about one row shows, so "more" brings row 2, the SNES "Star Racer", to the top; a
     * title on screen no longer tells whether the viewport moved, the list's position does on any width.
     */
    private fun listScrolled(): Float = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo) and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes().single()
        .config[SemanticsProperties.VerticalScrollAxisRange].value()
    private fun system(game: SearchGame) = SearchLibrary.systemName(game.platformId)
    private fun card(title: String) = ui.onAllNodes(hasContentDescription(context.getString(R.string.card_play_game, title))).fetchSemanticsNodes().isNotEmpty()
    private fun returnOf(game: SearchGame, launch: String = "launch-1") = VoiceReturn(launch, game.gameId, game.platformId)
    private fun record(game: SearchGame, surface: String = RETURN_VOICE, query: String? = canary) = LaunchRecord(UUID.randomUUID().toString(),
        game.gameId, game.platformId, "org.ppsspp.ppsspp", "1.18.1", "view-content", LaunchState.Dispatched, null, surface, query, 1_000)
    /** The returned game alone, shown as itself with the truthful returned line, and no words invented. */
    private fun restored(game: SearchGame) = present(text(R.string.voice_returned)) && present(count(1)) && present(system(game)) &&
        card(game.title) && !anywhere("You said")
    private fun missingShown() = present(text(R.string.voice_return_missing)) && !present(count(1))

    private fun expectChosen(expected: List<String>) { ui.waitUntil(5_000) { chosen.size >= expected.size }; assertEquals(expected, chosen.toList()) }
    private fun expectStays(expected: List<String>, message: String) {
        repeat(10) { Thread.sleep(100); ui.waitForIdle(); assertEquals(message, expected, chosen.toList()) }
    }
    private fun complete(index: Int) { pending[index].complete(Unit); ui.waitForIdle() }

    private var previousVoiceOn = true
    @Before fun voiceOn() { previousVoiceOn = VoiceSwitch.on(context); VoiceSwitch.set(context, true) }
    @After fun restoreVoiceSetting() = VoiceSwitch.set(context, previousVoiceOn)

    /**
     * Disposes the earlier composition before installing another inside the same test. Otherwise Compose keeps its
     * remembered state (controller, list, saveable values) and the next screen or shell is not fresh.
     */
    private fun fresh() {
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
    }

    private fun screen() {
        controller = null
        fresh()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column(Modifier.fillMaxSize()) {
                    val mode = LocalInputModeManager.current.inputMode
                    SideEffect { keyboardMode = mode == InputMode.Keyboard }
                    if (shown.value) VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true },
                        recognizerCheck = { Recognizer.OnDevice }, inputCheck = { VoiceInput.Available }, effects = { e -> effects += e }, library = { libraryRead() },
                        onChosen = { game, query -> queries += query; chosen += game.gameId }, onController = { c -> controller = c },
                        returned = returned.value)
                }
            }
        }
        ui.waitUntil(5_000) { controller != null }
    }

    /**
     * The real shell, freshly composed under a test-owned saved-state registry; only the journal return, library read
     * and launch call are fixtures.
     */
    private fun shell(registry: SaveableStateRegistry, returns: suspend () -> LaunchRecord?) {
        fresh()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    FoundationShell(theme, voiceHooks = VoiceShellHooks(returns, { libraryRead() }, { game, query ->
                        queries += query; chosen += game.gameId })) { false }
                }
            }
        }
    }
    private fun registry(saved: Map<String, List<Any?>>? = null) =
        SaveableStateRegistry(saved) { it is java.io.Serializable || it is android.os.Parcelable }

    private fun hold(): Long {
        val before = effects.size
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(true) }
        ui.waitForIdle()
        return effects.drop(before).filterIsInstance<TalkEffect.Start>().single().session
    }
    private fun say(words: String): Long = hold().also { session ->
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(false) }; ui.waitForIdle()
        ui.runOnUiThread { controller!!.deliver(session, words) }; ui.waitForIdle()
    }
    private fun setReturn(value: VoiceReturn?) { ui.runOnIdle { returned.value = value }; ui.waitForIdle() }

    @Test fun aFreshVoiceScreenRestoresTheExactReturnedGameAmongSimilarTitles() {
        screen()
        setReturn(returnOf(n64))
        ui.waitUntil(5_000) { restored(n64) }
        assertFalse("the same title on another platform is not it", present(system(snes)))
        assertFalse(present(dx.title))
        expectStays(emptyList(), "returning starts nothing")
        assertTrue("touch: the restored row is selected, never given a controller's focus",
            ui.onAllNodes(hasText(system(n64)) and isFocused()).fetchSemanticsNodes().isEmpty())
    }

    @Test fun theRestoredRowTakesRealControllerFocusOnceComposed() {
        screen()
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            // Establish Compose's real controller mode after the fresh composition, not only Android's touch flag.
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            instrumentation.waitForIdleSync(); ui.waitForIdle()
            assertTrue("the fixture delivered real controller input before the return", keyboardMode)
            setReturn(returnOf(n64))
            ui.waitUntil(5_000) { ui.onAllNodes(hasClickAction() and hasText(system(n64)) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        } finally { instrumentation.setInTouchMode(priorTouchMode); instrumentation.waitForIdleSync() }
        expectStays(emptyList(), "focus alone starts nothing")
    }

    @Test fun touchShowsTheSameCardAndOnlyAnExplicitPlayReachesTheLaunchWithNoQuery() {
        screen()
        setReturn(returnOf(n64))
        ui.waitUntil(5_000) { restored(n64) }
        ui.onNode(hasText(system(n64)) and hasClickAction()).performClick()
        ui.waitForIdle()
        assertTrue("the same card", card(n64.title))
        expectStays(emptyList(), "a touch selects, it does not start")
        ui.onNode(hasContentDescription(context.getString(R.string.card_play_game, n64.title))).performSemanticsAction(SemanticsActions.OnClick)
        expectChosen(listOf(n64.gameId))
        assertEquals("the launch call is handed no query", listOf<String?>(null), queries.toList())
    }

    @Test fun aMissingGameIsSaidTruthfullyWithoutAReplacement() {
        screen()
        setReturn(VoiceReturn("launch-1", UUID.randomUUID().toString(), "n64"))
        ui.waitUntil(5_000) { missingShown() }
        assertFalse(present(n64.title)); assertFalse(card(n64.title))
        expectStays(emptyList(), "nothing chosen in its place")
    }

    @Test fun aHiddenGameStaysHiddenAndIsNotRestored() {
        screen()
        setReturn(returnOf(secret))
        ui.waitUntil(5_000) { missingShown() }
        assertFalse(anywhere(secret.title))
        expectStays(emptyList(), "a hidden game is never started from a return")
    }

    @Test fun aDuplicatedIdIsRefusedRatherThanPickingOne() {
        read = SearchLibraryRead.Ready(listOf(snes, n64, n64.copy(title = "Star Racer Copy"), dx))
        screen()
        setReturn(returnOf(n64))
        ui.waitUntil(5_000) { missingShown() }
        assertFalse(present(n64.title)); assertFalse(present("Star Racer Copy"))
        expectStays(emptyList(), "no arbitrary occurrence")
    }

    @Test fun anotherPlatformIsRefusedWithoutFallingBackToTheTitle() {
        screen()
        setReturn(VoiceReturn("launch-1", snes.gameId, "n64"))
        ui.waitUntil(5_000) { missingShown() }
        assertFalse(present(snes.title))
        expectStays(emptyList(), "no title fallback")
    }

    @Test fun noLibraryOrAnUnreadableLibraryKeepsItsRecoveryAndSearch() {
        for ((library, message) in listOf(SearchLibraryRead.NoLibrary to R.string.voice_no_library,
            SearchLibraryRead.Unavailable to R.string.voice_library_unavailable)) {
            read = library
            setReturn(null)
            screen()
            setReturn(returnOf(n64, "launch-${library.javaClass.simpleName}"))
            ui.waitUntil(5_000) { present(text(message)) }
            assertTrue("search stays one hold away", present(text(R.string.voice_hold)))
            assertFalse(card(n64.title))
        }
        expectStays(emptyList(), "no replacement and no launch")
    }

    @Test fun aSameTaskReturnKeepsTheLiveSearchListSelectionAndScroll() {
        read = SearchLibraryRead.Ready(listOf(snes, n64, dx) + racers)
        screen()
        say("star racer")
        val all = (voiceSearch("star racer", read) as VoiceOutcome.Results).all
        ui.waitUntil(5_000) { present(count(all.size)) }
        say("more")
        assertTrue("prerequisite: \"more\" moved the list", listScrolled() > 0f)
        val selected = all.map { it.game }.distinctBy { it.title }.single { card(it.title) }
        val scrolled = listScrolled()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        setReturn(returnOf(n64, "launch-2"))
        expectStays(emptyList(), "the return starts nothing")
        assertTrue("the same list", present(count(all.size)))
        assertTrue("the same selection", card(selected.title))
        assertEquals("the same scroll", scrolled, listScrolled())
        assertFalse("not replaced by a restored row", present(text(R.string.voice_returned)))
    }

    @Test fun changedResultsAfterAStopAreReadAgainAndResetTheViewport() {
        read = SearchLibraryRead.Ready(listOf(snes, n64, dx) + racers)
        screen()
        say("star racer")
        ui.waitUntil(5_000) { present(count(33)) }
        say("more")
        assertTrue("the initial viewport has moved before stopping", listScrolled() > 0f)
        gating = true
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // Keep every existing row/key so Compose cannot accidentally reset because the visible item disappeared.
        read = SearchLibraryRead.Ready(listOf(snes, n64, dx) + racers +
            SearchGame(UUID.randomUUID().toString(), "Star Racer ZZZ", "gba"))
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitUntil(5_000) { pending.size == 1 }
        complete(0)
        ui.waitUntil(5_000) { present(count(34)) }
        assertEquals("changed results reset even when every old visible row remains", 0f, listScrolled())
        expectStays(emptyList(), "return only refreshes; it never launches")
    }

    @Test fun aNewIdenticalQueryDoesNotInheritThePriorQueriesViewport() {
        read = SearchLibraryRead.Ready(listOf(snes, n64, dx) + racers)
        screen()
        say("star racer")
        ui.waitUntil(5_000) { present(count(33)) }
        say("more")
        assertTrue("the prior query has moved its viewport", listScrolled() > 0f)
        say("star racer")
        ui.waitUntil(5_000) { listScrolled() == 0f }
        assertTrue("a new query resets even when its result values are equal", present(count(33)))
        expectStays(emptyList(), "a new query does not launch")
    }

    @Test fun savedStateKeepsOnlyTheReturnedGameIdentityAndRestoresItWithoutTheQuery() {
        val first = registry()
        val calls = AtomicInteger()
        shell(first) { if (calls.getAndIncrement() == 0) record(n64) else null }
        ui.waitUntil(10_000) { restored(n64) }
        val saved = first.performSave()
        val flat = saved.toString()
        assertFalse("no spoken or legacy query is saved", flat.contains(canary))
        assertFalse("no title or result list is saved", flat.contains("Star Racer"))
        assertTrue("the returned game's stable ID is saved", flat.contains(n64.gameId))
        // Saved-state simulation: the first composition is disposed and a fresh one is restored from what it saved,
        // after the journal's return was consumed. The saved identity alone brings the game back. Not process death.
        shell(registry(saved)) { null }
        ui.waitUntil(10_000) { restored(n64) }
        assertFalse(anywhere(canary))
        expectStays(emptyList(), "restoration never dispatches")
    }

    @Test fun aNewSearchRevokesADelayedReturnRead() {
        gating = true
        screen()
        setReturn(returnOf(n64))
        ui.waitUntil(5_000) { pending.size == 1 }
        say("star racer dx")
        ui.waitUntil(5_000) { pending.size == 2 }
        complete(1)
        ui.waitUntil(5_000) { present(count(1)) && card(dx.title) }
        complete(0)
        expectStays(emptyList(), "the late return starts nothing")
        assertTrue("the new search stays", card(dx.title))
        assertFalse("the late return did not replace it", present(text(R.string.voice_returned)))
    }

    @Test fun cancelRevokesADelayedReturnRead() {
        gating = true
        screen()
        setReturn(returnOf(n64))
        ui.waitUntil(5_000) { pending.size == 1 }
        say("cancel")
        complete(0)
        expectStays(emptyList(), "cancelled")
        assertTrue(present(text(R.string.voice_results_later)))
        assertFalse(card(n64.title))
    }

    @Test fun hidingOrLeavingRevokesADelayedReturnAndOldSpeech() {
        gating = true
        screen()
        setReturn(returnOf(n64))
        ui.waitUntil(5_000) { pending.size == 1 }
        val heldBeforeHiding = hold()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        complete(0)
        ui.runOnUiThread { controller!!.deliver(heldBeforeHiding, "one") }
        ui.waitForIdle()
        assertFalse("hidden: the late return is not shown", card(n64.title))
        assertTrue(present(text(R.string.voice_results_later)))
        setReturn(returnOf(n64, "launch-2"))
        ui.waitUntil(5_000) { pending.size == 2 }
        val left = controller!!
        ui.runOnIdle { shown.value = false }
        complete(1)
        ui.runOnUiThread { left.deliver(heldBeforeHiding, "one") }
        expectStays(emptyList(), "left or hidden: nothing restored or chosen")

        // The delayed focus move itself (116 C1): the actual VoiceSteps retry, its scroll held at a gate, frames sent by
        // the test. A hide (or any newer operation) begun while the scroll is suspended must leave the older move with
        // nothing to focus; the same probe left alone focuses exactly once, so it can catch a real move.
        assertEquals("unchanged, the move focuses once", 1, focusProbe(changeDuringScroll = false, restore = false))
        assertEquals("changed during the reveal's scroll: no obsolete focus", 0, focusProbe(changeDuringScroll = true, restore = false))
        assertEquals("unchanged, the return's move focuses once", 1, focusProbe(changeDuringScroll = false, restore = true))
        assertEquals("changed during the return's scroll: no obsolete focus", 0, focusProbe(changeDuringScroll = true, restore = true))
    }

    /**
     * Runs the real [VoiceSteps] reveal ("more") or return step on a test-owned frame clock, with its scroll suspended at a
     * gate. With [changeDuringScroll], the operation moves on (as a hide does) while the scroll is suspended. Returns how
     * many times the step asked for focus. Deterministic: the coroutine starts undispatched, and every frame is sent here.
     */
    private fun focusProbe(changeDuringScroll: Boolean, restore: Boolean): Int = runBlocking {
        val clock = BroadcastFrameClock()
        val scrolled = CompletableDeferred<Unit>()
        var operation = 0
        var selected: String? = null
        var focusCalls = 0
        val key = { FocusKey(list = 1, operation = operation, selected = selected, keyboard = true) }
        val focus = { focusCalls++; true }
        val step = launch(clock, start = CoroutineStart.UNDISPATCHED) {
            if (restore) VoiceSteps.restore(returnOf(n64), { SearchLibraryRead.Ready(listOf(n64)) }, { true },
                { _, _ -> selected = n64.gameId; n64 }, { scrolled.await() }, key, focus)
            else VoiceSteps.act(VoiceDecision.Reveal(n64.gameId),
                VoiceSteps.returnOutcome(SearchLibraryRead.Ready(listOf(n64)), returnOf(n64)), search = {}, choose = {},
                reveal = { selected = it.gameId }, scroll = { scrolled.await() }, close = {}, key = key, focus = focus)
        }
        assertEquals("the step is suspended in its scroll with the row selected", n64.gameId, selected)
        if (changeDuringScroll) operation++
        scrolled.complete(Unit)
        repeat(3) { frame -> yield(); clock.sendFrame(frame * frameNanos); yield() }
        assertTrue("the step finished without waiting on the test", step.isCompleted)
        focusCalls
    }

    @Test fun aNewerReturnWinsOverADelayedOlderOne() {
        gating = true
        screen()
        setReturn(returnOf(snes, "launch-1"))
        ui.waitUntil(5_000) { pending.size == 1 }
        setReturn(returnOf(n64, "launch-2"))
        ui.waitUntil(5_000) { pending.size == 2 }
        complete(1)
        ui.waitUntil(5_000) { restored(n64) }
        complete(0)
        expectStays(emptyList(), "no launch")
        assertTrue(restored(n64))
        assertFalse("the older return never shows", present(system(snes)))
    }

    @Test fun repeatedReturnsAndRecompositionNeverResetANewSearchOrDispatch() {
        screen()
        setReturn(returnOf(n64))
        ui.waitUntil(5_000) { restored(n64) }
        say("star racer dx")
        ui.waitUntil(5_000) { card(dx.title) && !present(text(R.string.voice_returned)) }
        for (again in listOf(returnOf(n64), returnOf(n64), null, returnOf(n64), returnOf(n64, "launch-2"), returnOf(snes, "launch-3"))) {
            setReturn(again)
            assertTrue("the new search stays", card(dx.title))
            assertFalse(present(text(R.string.voice_returned)))
        }
        expectStays(emptyList(), "no dispatch from any return")
    }

    @Test fun theShellRestoresByRecordIdentityNeverItsQueryAndNeverReplaysAReturn() {
        val calls = AtomicInteger()
        shell(registry()) { if (calls.getAndIncrement() == 0) record(n64) else null }
        ui.waitUntil(10_000) { restored(n64) }
        assertFalse("the record's legacy query is never used or shown", anywhere(canary))
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitUntil(5_000) { calls.get() >= 2 }
        assertTrue("the handled return is not replayed or reset", restored(n64))
        expectStays(emptyList(), "returning never launches")

        val other = AtomicInteger()
        shell(registry()) { if (other.getAndIncrement() == 0) record(snes, surface = "library") else null }
        ui.waitUntil(5_000) { other.get() >= 1 }
        ui.waitForIdle()
        assertFalse("a non-voice return does not open Voice search", present(text(R.string.voice_say)) || present(text(R.string.voice_returned)))
        assertFalse(anywhere(canary))
        expectStays(emptyList(), "nothing launched")
    }

    /** INV-770: Even an installed external package must not trigger a dismissal or a second dispatch. */
    @Test fun aLibraryReturnLeavesInputFreeOnThisAndSubsequentResumes() {
        val claim = record(n64, surface = "library").copy(emulatorPackage = "com.android.settings")
        val calls = AtomicInteger()
        shell(registry()) { if (calls.getAndIncrement() == 0) claim else null }
        repeat(2) { index ->
            ui.waitUntil(10_000) { calls.get() > index }
            ui.waitForIdle()
            assertTrue("No return dialog", ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
            assertEquals(0, ui.runOnUiThread { ui.activity.localDialogCount })
            if (index == 0) {
                ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
                ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            }
        }
        expectStays(emptyList(), "returning never launches")
    }
}
