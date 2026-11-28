/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.LibraryEffectiveVoiceInput
import com.goldenageretro.persistence.LibraryEffectiveVoiceRead
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.ScreenScraperGenreMap
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreRequest
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline455 read ownership and publication for global voice's effective input over a unique synthetic
 * GenreEditorFixture store. Before a production result is published, a fresh effective authority must equal the one
 * the input was read under; a completed list is history, not a live subscription, and the next read revalidates.
 * There is no observer, timer, focus or modal change to prove here: the screen gains none. No microphone, network or
 * launch; the onChosen seam replaces launch and the effect sink replaces the recognizer.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveVoiceOwnershipTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var fixture: GenreEditorFixture? = null
    private var sourceOwner: ProviderStore? = null
    private val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
    private val chosen = Collections.synchronizedList(mutableListOf<String>())
    private val request = mutableStateOf<LocalReturn?>(null)

    @After fun releaseOwnedStore() {
        ui.runOnUiThread { ui.activity.setContent {} }
        ui.waitForIdle()
        runBlocking { sourceOwner?.close() }
        fixture?.close()
    }

    private fun owned() = GenreEditorFixture(3).also {
        fixture = it
        sourceOwner = ProviderStore.open(it.context, "goldenage-retro.db")
    }

    private fun preference(enabled: Boolean) = runBlocking {
        val source = checkNotNull(sourceOwner).sourceGenres()
        val before = source.state()
        assertTrue(source.control(SourceGenreControl(before.generation, before.receiptEpoch, UUID.randomUUID(),
            before.sourceEpoch, before.providerRevision, enabled, 4_000)) is SourceGenreWrite.Durable)
    }

    private fun source(owned: GenreEditorFixture, index: Int, ids: Set<Int>) = runBlocking {
        val source = checkNotNull(sourceOwner).sourceGenres()
        val game = owned.games[index]
        val scope = checkNotNull(source.scope(game.gameId, game.identityLinkRevision))
        assertTrue(source.set(SourceGenreRequest(scope, UUID.randomUUID(), ScreenScraperGenreMap.map(ids), 5_000))
            is SourceGenreWrite.Durable)
    }

    private fun ready(owned: GenreEditorFixture): LibraryEffectiveVoiceRead.Ready = runBlocking {
        val read = LibraryEffectiveVoiceInput.read(owned.context)
        read as? LibraryEffectiveVoiceRead.Ready ?: throw AssertionError("expected an effective read, got $read")
    }

    private fun ids(outcome: VoiceOutcome) =
        (outcome as? VoiceOutcome.Results ?: throw AssertionError("expected Results, got $outcome")).all.map { it.game.gameId }

    /**
     * The actual production screen; a later [request] value is a new search on the same screen, as Back hands back.
     * [matched] is the screen's no-op-by-default observation after a production match and before its verification.
     */
    private fun show(owned: GenreEditorFixture, matched: suspend () -> Unit = {}) {
        FrontWindow.require(ui.activity, "showing the effective-source Voice ownership fixture")
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(LocalContext provides owned.context,
                    LocalActivityResultRegistryOwner provides ui.activity) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        VoiceScreen(theme, permittedCheck = { true }, recognizerCheck = { Recognizer.OnDevice },
                            inputCheck = { VoiceInput.Available }, effects = { effects += it },
                            restoreQuery = "racing games", restoreRequest = request.value,
                            onChosen = { game, _ -> chosen += game.gameId }, onLookUpDetails = {},
                            effectiveMatched = matched)
                    }
                }
            }
        }
    }

    /**
     * Holds the first production match at the observation until [release], recording entry in [entered]; later
     * matches pass straight through. Bounded: a gate never released ends the held run as a test failure, counted in
     * [timedOut] so it is never mistaken for an owner's cancellation ([cancelled]). The hold stays cancellable.
     */
    private class FirstMatchGate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val cancelled = AtomicInteger()
        val timedOut = AtomicInteger()
        val observe: suspend () -> Unit = {
            if (calls.incrementAndGet() == 1) {
                entered.complete(Unit)
                try { withTimeout(GATE_MS) { release.await() } }
                catch (gone: CancellationException) {
                    if (gone is TimeoutCancellationException) timedOut.incrementAndGet() else cancelled.incrementAndGet()
                    throw gone
                }
            }
        }
    }

    /**
     * ENTRY stage (C2): waits with the Compose test rule itself, which advances the main test clock and frames, so the
     * screen's LaunchedEffect can run its real read and match. Blocking the test thread on [FirstMatchGate.entered]
     * (C1) never advanced that clock, and timed out before the effect began.
     */
    private fun awaitEntered(gate: FirstMatchGate) {
        try { ui.waitUntil(GATE_MS) { gate.entered.isCompleted } }
        catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("ENTRY: the production match never reached the observation; calls=${gate.calls.get()}, " +
                "cancelled=${gate.cancelled.get()}, timedOut=${gate.timedOut.get()}", failure)
        }
        assertEquals("ENTRY: exactly the first production match is held", 1, gate.calls.get())
        assertEquals("ENTRY: the held run is still owned", 0, gate.cancelled.get())
    }

    /** HELD-RELEASE stage: the hold ended by its release or its owner, never by the gate's own bound. */
    private fun assertNoHoldTimeout(gate: FirstMatchGate) =
        assertEquals("HELD-RELEASE: the gate's own bound expired", 0, gate.timedOut.get())

    /** FINAL stage: [label] is shown; a timeout names the stage and every text observed. */
    private fun awaitFinal(label: String) {
        try { ui.waitUntil(30_000) { present(label) } }
        catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val observed = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            throw AssertionError("FINAL: expected '$label'; observed $observed", failure)
        }
    }

    private fun quiet() = repeat(5) { Thread.sleep(100); ui.waitForIdle() }

    private fun nothingStarted() {
        assertEquals("no game was chosen", emptyList<String>(), chosen.toList())
        assertTrue("no capture started", effects.none { it is TalkEffect.Start })
    }

    private fun present(text: String) = ui.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun plural(owned: GenreEditorFixture, id: Int, n: Int) = owned.context.resources.getQuantityString(id, n, "$n")
    private fun title(owned: GenreEditorFixture, index: Int) = checkNotNull(owned.games[index].title)

    private fun await(label: String) {
        try { ui.waitUntil(30_000) { present(label) } }
        catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val observed = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            throw AssertionError("expected '$label'; observed $observed", failure)
        }
    }

    /**
     * The publication fence alone: a read whose own matching still finds the source racing game is no longer current
     * once a source-only observation or preference changes, and a fresh read is current again with the new truth.
     */
    @Test fun aSourceOnlyChangeAfterTheReadFailsThePublicationFenceUntilANewRead() {
        val owned = owned()
        preference(true)
        source(owned, 0, setOf(2884))
        val first = ready(owned)
        assertTrue(runBlocking { EffectiveVoiceSearch.current(owned.context, first) })
        source(owned, 0, emptySet())
        assertEquals("the stale read alone would still match", listOf(owned.games[0].gameId.toString()),
            ids(EffectiveVoiceSearch.search("racing games", first)))
        assertFalse("a source-only observation change fails the fence", runBlocking { EffectiveVoiceSearch.current(owned.context, first) })
        val second = ready(owned)
        assertTrue(runBlocking { EffectiveVoiceSearch.current(owned.context, second) })
        assertEquals(emptyList<String>(), ids(EffectiveVoiceSearch.search("racing games", second)))
        preference(false)
        assertFalse("a source-only preference change fails the fence", runBlocking { EffectiveVoiceSearch.current(owned.context, second) })
    }

    /**
     * Historical publication: a shown list does not change by itself when the source changes (no observer or timer),
     * and the next search on the same screen reads again and shows the current truth: a known empty game and two
     * unknown ones, so no match with two counted missing.
     */
    @Test fun aShownListIsNotALiveSubscriptionAndTheNextSearchRevalidates() {
        val owned = owned()
        preference(true)
        source(owned, 0, setOf(2884))
        show(owned)
        await(plural(owned, R.plurals.voice_count, 1))
        await(title(owned, 0))
        source(owned, 0, emptySet())
        repeat(5) { Thread.sleep(100); ui.waitForIdle() }
        assertTrue("the completed list stays as it was shown", present(title(owned, 0)))
        ui.runOnUiThread { request.value = LocalReturn("LIBRARY", "", "racing games", heard = true, scope = LocalSearchScope.GAMES) }
        await(owned.context.getString(R.string.voice_no_match))
        assertTrue(present(plural(owned, R.plurals.voice_genre_some_missing, 2)))
        assertEquals(0, ui.onAllNodes(hasText(title(owned, 0))).fetchSemanticsNodes().size)
        assertEquals(emptyList<String>(), chosen.toList())
        assertTrue("no capture started", effects.none { it is TalkEffect.Start })
    }

    /** Malformed stored source data is the screen's truthful Unavailable, never a count or an empty success. */
    @Test fun aMalformedSourceRowShowsUnavailableNeverAnEmptySuccess() {
        val owned = owned()
        preference(true)
        source(owned, 0, setOf(2884))
        owned.database().use { it.execSQL("UPDATE source_game_genre SET mappingVersion=99") }
        assertEquals(LibraryEffectiveVoiceRead.Refused(com.goldenageretro.persistence.LibraryPlatformRefusal.UNAVAILABLE),
            runBlocking { LibraryEffectiveVoiceInput.read(owned.context) })
        show(owned)
        await(owned.context.getString(R.string.voice_library_unavailable))
        assertFalse(present(owned.context.getString(R.string.voice_no_match)))
        assertFalse(present(owned.context.getString(R.string.voice_genre_none)))
        assertEquals(0, ui.onAllNodes(hasText(title(owned, 0))).fetchSemanticsNodes().size)
    }

    @Test fun cancellationPropagatesThroughTheReadAndTheFence() {
        val owned = owned()
        val input = ready(owned)
        val caught = mutableListOf<Throwable?>()
        runBlocking {
            launch {
                cancel()
                try { LibraryEffectiveVoiceInput.read(owned.context); caught += null } catch (c: CancellationException) { caught += c }
                try { EffectiveVoiceSearch.current(owned.context, input); caught += null } catch (c: CancellationException) { caught += c }
            }.join()
        }
        assertEquals(2, caught.size)
        assertTrue("both stayed cancellation, never a refusal or false: $caught", caught.all { it is CancellationException })
    }

    /**
     * The actual publication fence on the actual screen (455 C1). The real production read and match find the source
     * racing game; held at the observation, a source-only observation change lands before publication; released,
     * the screen must show Unavailable, never the stale list. Omitting VoicePanel's effective-current check must make
     * this test fail: the stale count and title would then be shown.
     */
    @Test fun aSourceOnlyChangeBeforePublicationShowsUnavailableOnTheActualScreen() {
        val owned = owned()
        preference(true)
        source(owned, 0, setOf(2884))
        val gate = FirstMatchGate()
        show(owned, gate.observe)
        awaitEntered(gate)
        // Nothing is shown while the real read and match are held; the source-only change lands now.
        assertFalse(present(plural(owned, R.plurals.voice_count, 1)))
        source(owned, 0, emptySet())
        gate.release.complete(Unit)
        awaitFinal(owned.context.getString(R.string.voice_library_unavailable))
        assertNoHoldTimeout(gate)
        quiet()
        assertFalse("no stale count", present(plural(owned, R.plurals.voice_count, 1)))
        assertEquals("no stale row or card", 0, ui.onAllNodes(hasText(title(owned, 0))).fetchSemanticsNodes().size)
        assertFalse("never an empty success", present(owned.context.getString(R.string.voice_no_match)))
        assertEquals("one production match was observed", 1, gate.calls.get())
        assertEquals("the held run was published, not cancelled", 0, gate.cancelled.get())
        nothingStarted()
    }

    /**
     * A newer run owns publication (455 C1). The first production run is held after its real read and match; the source
     * then changes and a new search arrives on the same screen. The older run is cancelled by its owner and never
     * publishes: the newer run's current truth (no match, two unknown counted) stays, and releasing the old hold
     * changes nothing.
     */
    @Test fun aHeldOlderRunNeverOverwritesTheNewerRun() {
        val owned = owned()
        preference(true)
        source(owned, 0, setOf(2884))
        val gate = FirstMatchGate()
        show(owned, gate.observe)
        awaitEntered(gate)
        source(owned, 0, emptySet())
        ui.runOnUiThread { request.value = LocalReturn("LIBRARY", "", "racing games", heard = true, scope = LocalSearchScope.GAMES) }
        awaitFinal(owned.context.getString(R.string.voice_no_match))
        assertTrue(present(plural(owned, R.plurals.voice_genre_some_missing, 2)))
        assertEquals("the older run's owner cancelled it", 1, gate.cancelled.get())
        assertNoHoldTimeout(gate)
        gate.release.complete(Unit)
        quiet()
        assertTrue("the newer outcome stays", present(owned.context.getString(R.string.voice_no_match)))
        assertFalse("the older racing list never appears", present(plural(owned, R.plurals.voice_count, 1)))
        assertEquals(0, ui.onAllNodes(hasText(title(owned, 0))).fetchSemanticsNodes().size)
        assertEquals("the newer run passed the observation too", 2, gate.calls.get())
        nothingStarted()
    }

    private companion object {
        /** Bound for every test hold; a hold that is never released fails the test instead of hanging it. */
        const val GATE_MS = 20_000L
    }
}
