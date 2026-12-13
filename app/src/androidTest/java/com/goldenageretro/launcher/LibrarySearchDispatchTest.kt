/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The shipped navigation catalog and the Library's real search state, with no game/provider reads. */
@RunWith(AndroidJUnit4::class)
class LibrarySearchDispatchTest {
    @get:Rule val ui = createComposeRule()

    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
    private val settings get() = resources.getString(R.string.settings)
    private val projection by lazy {
        val built = LocalProjection.build(resources, LocalNavigationAvailability(true, false))
        (built as LocalProjectionBuild.Ready).projection
    }

    private suspend fun LocalSearchOwner.ask(
        text: String,
        session: Long? = null,
        directOnly: Boolean = true,
        scope: LocalSearchScope = LocalSearchScope.ALL,
        evidence: suspend (LocalOccurrence) -> TitleEvidence = { error("Unexpected title check") },
    ): LocalAnswer? {
        val asked = LocalOccurrence(text, scope, projection, session, null)
        made(asked)
        return lookup(asked, settle = false, directOnly = directOnly, evidence = evidence)
    }

    @Test fun ordinaryWordsSkipLocalAnswersAndStillConsumeTheVoiceSession() = runBlocking(Dispatchers.Main) {
        val owner = LocalSearchOwner()
        assertNull(owner.ask("Mario", session = 1))
        assertNull(owner.ask("gotogether"))
        assertNull(owner.ask(settings))
        assertFalse(projection.helpInitialized)
        val ranked = owner.ask(settings, directOnly = false)?.lookup as LocalLookup.Hits
        assertTrue(projection.helpInitialized)
        assertTrue(ranked.pages.any { it.place == LocalPlace.Page(LocalNavigationDestination.SETTINGS_PAGE) })
        val replay = checkNotNull(owner.ask("goto $settings", session = 1) { TitleEvidence.NOT_A_TITLE })
        assertFalse(replay.heard)
        assertTrue(replay.lookup is LocalLookup.GoTo)
    }

    @Test fun onlyRankedHelpAndAllNeedTheShippedManualIndex() = runBlocking(Dispatchers.Main) {
        val owner = LocalSearchOwner()
        val title = resources.getString(R.string.manual1229_random_title)
        assertEquals(title, projection.topicTitle("manual.random_game"))
        assertNull(projection.topicTitle("manual.missing"))
        for (scope in listOf(LocalSearchScope.PAGES, LocalSearchScope.SETTINGS)) {
            val result = owner.ask(settings, directOnly = false, scope = scope)?.lookup as LocalLookup.Hits
            assertTrue(result.help.isEmpty())
            assertFalse(result.helpUnavailable)
        }
        assertTrue(owner.ask("goto $settings") { TitleEvidence.NOT_A_TITLE }?.lookup is LocalLookup.GoTo)
        assertFalse(projection.helpInitialized)
        val lookup = owner.ask("spin the reels", directOnly = false, scope = LocalSearchScope.HELP)
            ?.lookup as LocalLookup.Hits
        assertTrue(projection.helpInitialized)
        assertFalse(lookup.helpUnavailable)
        assertTrue(lookup.help.any { it.place == LocalPlace.Help("manual.random_game", title) })
        val replacement = LocalProjection.build(resources, LocalNavigationAvailability(true, true))
            as LocalProjectionBuild.Ready
        assertFalse(replacement.projection.helpInitialized)
        assertTrue(replacement.projection.generation != projection.generation)
    }

    @Test fun deferredHelpReturnsToTheOwnerAndRejectsReplacementOrRetirement() = runBlocking(Dispatchers.Main) {
        val owner = LocalSearchOwner()
        for (retire in listOf(false, true)) {
            // Run on Main to the dispatcher boundary. Even a fast worker cannot resume Main before this turn ends.
            val previous = async(start = CoroutineStart.UNDISPATCHED) {
                owner.ask("spin the reels", directOnly = false, scope = LocalSearchScope.HELP)
            }
            assertFalse(previous.isCompleted)
            if (retire) owner.retire()
            else owner.made(LocalOccurrence("spin the reels", LocalSearchScope.HELP, projection, null, null))
            assertNull(previous.await())
            assertTrue(projection.helpInitialized)
        }
    }

    @Test fun explicitCommandsKeepNormalizationTitleProtectionAndRefusal() = runBlocking(Dispatchers.Main) {
        val owner = LocalSearchOwner()
        val command = "ＧＯ—ＴＯ $settings"
        val answer = checkNotNull(owner.ask(command, session = 1) { TitleEvidence.NOT_A_TITLE })
        assertTrue(answer.heard)
        assertEquals(LocalPlace.Page(LocalNavigationDestination.SETTINGS_PAGE),
            (answer.lookup as LocalLookup.GoTo).row.place)
        assertNull(owner.ask(command) { TitleEvidence.MAYBE_A_TITLE })
        assertFalse(owner.owns(answer.occurrence))
        assertEquals(LocalLookup.Missing, owner.ask("go to") { TitleEvidence.NOT_A_TITLE }?.lookup)
        assertEquals(LocalLookup.Refused(LocalRefusal.TOO_LONG), owner.ask("a".repeat(257))?.lookup)
    }

    @Test fun onlyTheTypingDeadlineSurvivesAPlatformChange() {
        val initial = LibraryQueryContext("Mario", "nds", reload = 2)
        val request = mutableStateOf(initial)
        val origin = mutableStateOf(false)
        var now = 100L
        var deadline = 0L
        ui.setContent {
            val settled = rememberTypingDeadline(request.value, origin.value) { now }
            SideEffect { deadline = settled }
        }
        fun check(at: Long, input: LibraryQueryContext, expected: Long, heard: Boolean = false) {
            ui.runOnIdle { now = at; request.value = input; origin.value = heard }
            ui.runOnIdle { assertEquals(expected, deadline) }
        }
        check(100, initial, 350)
        check(220, initial.copy(platform = "gba"), 350)
        check(500, initial, 350)
        check(600, initial.copy(words = "Mari"), 850)
        check(710, initial, 960)
        check(980, initial, 1230, heard = true)
        check(1100, initial, 1350)
        check(1500, initial.copy(words = ""), 1750)
        check(1800, initial, 2050)
        check(2100, initial.copy(reload = 3), 2350)
        check(2400, initial.copy(reload = 3, genres = 1), 2650)
    }

    @Test fun openAlphabetRestartsPendingReadsOnEachPoolRevision() {
        // Keep the platform, exclusions, filter turn and reload constant. Replace one pool input at a time.
        val initial = LibrarySearchKey(ALL_VIEW, LibraryBrowserUiState(), artRevision = 0L)
        val art = initial.copy(artRevision = 1L)
        val selection = art.copy(selectionRead = 1)
        val revisions = listOf(initial, art, selection, selection.copy(genreReload = 1))
        val index = mutableStateOf(0)
        val started = ConcurrentLinkedQueue<Int>()
        val retired = ConcurrentLinkedQueue<Int>()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val pools = remember {
                OwnedPreparation<LibrarySearchKey, ShelfSearch>(scope)
            }
            val request = index.value
            if (request in revisions.indices) {
                val key = revisions[request]
                LibraryPoolLifecycleEffect(pools, key)
                val letters = rememberBrowseLettersWithGames(
                    exclusions = emptySet(), browseLetters = true, filterTurn = { 0 }, pools = pools,
                    poolKey = key, livePoolKey = { key },
                    poolRead = {
                        {
                            started.add(request)
                            try {
                                awaitCancellation()
                            } finally {
                                retired.add(request)
                            }
                        }
                    },
                )
                SideEffect { assertNull(letters) }
            }
        }
        for (next in revisions.indices) {
            ui.runOnIdle { index.value = next }
            ui.waitUntil(5_000) { next in started && (next == 0 || next - 1 in retired) }
        }
        ui.runOnIdle { index.value = revisions.size }
        ui.waitUntil(5_000) { revisions.lastIndex in retired }
        assertEquals(revisions.indices.toList(), started.toList())
        assertEquals(revisions.indices.toList(), retired.toList())
    }

    @Test fun revisionAdvancedDuringReadCannotPublishFailureBeforeTheNextFrame() {
        val vm = LibraryBrowserViewModel()
        fun live() = LibrarySearchKey(ALL_VIEW, vm.current, artRevision = 0L)
        val initial = live()
        val displayed = mutableStateOf(initial)
        val commits = mutableListOf<LibraryQuery?>()
        var checkedReplacement = false
        ui.setContent {
            val key = displayed.value
            val scope = rememberCoroutineScope()
            val occurrence = remember(key) { QueryOccurrence(LibraryQueryContext("Mario", null, key.reload)) }
            val words = remember {
                LibrarySearchWords(mutableStateOf(""), mutableStateOf(null)).apply { hear("Mario") }
            }
            val result = rememberLibrarySearchedQuery(
                context = LocalContext.current, queryOccurrence = occurrence, words = words.words, searchWords = words,
                exclusions = emptySet(), ordinary = true, liveHiddenRead = { error("Unexpected metadata read") },
                pages = remember { LibraryBrowsePages() },
                pools = remember { OwnedPreparation(scope, Dispatchers.Unconfined) }, poolKey = key,
                livePoolKey = { live().also { if (it != key) checkedReplacement = true } },
                poolRead = { _, _, _ ->
                    {
                        // The live revision advances while composition still holds the previous snapshot.
                        if (key == initial) vm.bumpSelectionRead()
                        error("Read unavailable")
                    }
                },
                filterTurn = { vm.current.filterTurn }, collectionFence = null,
                onCollectionRefused = {}, genreRetryGuard = remember { GenreRetryGuard() },
                onPreparedGenreAuthority = {}, onGenreRetryPending = {},
            )
            SideEffect { commits += result }
        }
        ui.runOnIdle {
            assertTrue(checkedReplacement)
            assertTrue(commits.isNotEmpty() && commits.all { it is LibraryQuery.Loading })
            displayed.value = live()
        }
        ui.runOnIdle { assertTrue(commits.last() is LibraryQuery.Unavailable) }
    }

    @Test fun firstCompositionOwnsTheCurrentQueryEvenOnAnImmediateReturnToTheSameFilter() {
        val requested = mutableStateOf(QueryOccurrence(LibraryQueryContext("Mario", "nds", reload = 0)))
        val commits = mutableListOf<LibraryQuery?>()
        ui.setContent {
            val occurrence = requested.value
            val words = occurrence.context.words
            val scope = rememberCoroutineScope()
            val key = LibrarySearchKey(ALL_VIEW, LibraryBrowserUiState(), artRevision = 0L)
            val result = rememberLibrarySearchedQuery(
                context = LocalContext.current, queryOccurrence = occurrence, words = words,
                searchWords = remember { LibrarySearchWords(mutableStateOf(words), mutableStateOf(null)) },
                exclusions = null, ordinary = true,
                liveHiddenRead = { error("Unexpected metadata read") }, pages = remember { LibraryBrowsePages() },
                pools = remember { OwnedPreparation(scope) }, poolKey = key, livePoolKey = { key },
                poolRead = { _, _, _ -> error("Unexpected pool read") }, filterTurn = { 0 }, collectionFence = null,
                onCollectionRefused = {}, genreRetryGuard = remember { GenreRetryGuard() },
                onPreparedGenreAuthority = {}, onGenreRetryPending = {},
            )
            SideEffect { commits += result }
        }
        fun checkFirstCommit() = ui.runOnIdle {
            val current = requested.value
            val expected = if (current.context.words.isBlank()) null else LibraryQuery.Loading(current)
            assertEquals(expected, commits.first())
            assertTrue(commits.all { it == expected })
            commits.clear()
        }
        checkFirstCommit()
        for (platform in listOf("gba", "nds", null)) {
            val text = if (platform == null) "" else "Mario"
            ui.runOnIdle { requested.value = QueryOccurrence(LibraryQueryContext(text, platform, reload = 0)) }
            checkFirstCommit()
        }
    }
}
