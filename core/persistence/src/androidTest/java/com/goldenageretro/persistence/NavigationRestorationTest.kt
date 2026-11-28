/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationRestorationTest {
    private val workspace = UUID.randomUUID()
    private val generation = UUID.randomUUID()
    private fun token(name: String) = NavigationToken(name)
    private fun cursor(kind: CheckpointKind = CheckpointKind.Manual) = NavigationRestoreCursor(NavigationSlot(workspace, NavigationSurface.Primary, kind))
    private fun read(state: NavigationState) = NavigationRead(NavigationStatus(generation, 7, 1), 7, NavigationDecoded.State(state))
    private fun manual(article: String = "manual.current", query: String = "my search") = ManualLocation(token(article), 1, query)
    private fun published(result: RestorationOutcome) = (result as RestorationOutcome.Published).value
    private fun location(result: NavigationRestoration) = (result.destination as RestoredDestination.Pane).location
    private class Availability : NavigationAvailability {
        override val stamp = UUID.randomUUID()
        var current = true
        var calls = 0
        var replyStamp = stamp
        var onManual: suspend (ManualLocation) -> ManualAvailability = { ManualAvailability.Present(it.contentRevision, true, true) }
        var onSettings: suspend (SettingsLocation) -> SettingsAvailability = { SettingsAvailability(true, true, true, true) }
        var onBrowse: suspend (BrowseLocation) -> BrowseAvailability = { BrowseAvailability.Ready(NavigationQuery.from(it), true, true) }
        override fun isCurrent() = current
        override suspend fun manual(location: ManualLocation): AvailabilityEvidence<ManualAvailability> {
            calls++; val result = onManual(location); return AvailabilityEvidence(replyStamp, result)
        }
        override suspend fun settings(location: SettingsLocation): AvailabilityEvidence<SettingsAvailability> {
            calls++; val result = onSettings(location); return AvailabilityEvidence(replyStamp, result)
        }
        override suspend fun browse(location: BrowseLocation): AvailabilityEvidence<BrowseAvailability> {
            calls++; val result = onBrowse(location); return AvailabilityEvidence(replyStamp, result)
        }
    }

    @Test fun validArticleKeepsAnchorLinkQueryAndHistoryWithoutChangingStoredRevision(): Unit = runBlocking {
        val article = manual().copy(anchor = ContentAnchor(token("part.two"), 650), focus = ManualFocus.Link, focusedLink = token("settings.link"))
        val before = read(PaneNavigation(article, listOf(manual("older.topic"))))
        val availability = Availability(); val cursor = cursor()
        val result = published(NavigationResolver.restore(cursor, before, availability))
        assertEquals(before, result.stored); assertEquals(article, location(result)); assertTrue(result.issues.isEmpty())
        assertEquals(listOf(manual("older.topic")), (result.destination as RestoredDestination.Pane).unresolvedHistory)
        assertEquals(result, cursor.current.value.lastResolved); assertFalse(cursor.current.value.pending); assertEquals(1, availability.calls)
    }

    @Test fun changedArticleDropsOnlyUnavailableReadingAndLinkFocusInEffectiveState(): Unit = runBlocking {
        val article = manual().copy(anchor = ContentAnchor(token("old.section"), 700), focus = ManualFocus.Link, focusedLink = token("old.link"))
        val before = read(PaneNavigation(article)); val availability = Availability()
        availability.onManual = { ManualAvailability.Present(2, false, false) }
        val result = published(NavigationResolver.restore(cursor(), before, availability))
        assertEquals(before, result.stored)
        assertEquals(article.copy(contentRevision = 2, anchor = null, focusedLink = null, focus = ManualFocus.Article), location(result))
        assertEquals(setOf(RestoreIssue.ArticleUpdated, RestoreIssue.AnchorMissing, RestoreIssue.LinkMissing), result.issues)
    }

    @Test fun disappearedArticleUsesNewestValidHistoryButKeepsCurrentQueryAndStoredHistory(): Unit = runBlocking {
        val history = listOf(manual("old.one", "old query"), manual("old.two", "another query"), manual("old.missing"))
        val before = read(PaneNavigation(manual(), history)); val availability = Availability()
        availability.onManual = { if (it.article.value == "old.two") ManualAvailability.Present(3, true, true) else ManualAvailability.Missing }
        val result = published(NavigationResolver.restore(cursor(), before, availability))
        assertEquals(before, result.stored); assertEquals(history[1].copy(contentRevision = 3, query = "my search"), location(result))
        assertEquals(listOf(history[0]), (result.destination as RestoredDestination.Pane).unresolvedHistory)
        assertTrue(RestoreIssue.HistoryFallback in result.issues); assertEquals(3, availability.calls)
    }

    @Test fun entirelyMissingHistoryUsesLocalContentsAfterAtMostThirtyThreeLookups(): Unit = runBlocking {
        val before = read(PaneNavigation(manual(), (0 until 32).map { manual("missing.n$it") }))
        val availability = Availability(); availability.onManual = { ManualAvailability.Missing }
        val result = published(NavigationResolver.restore(cursor(), before, availability))
        assertEquals(33, availability.calls); assertEquals(before, result.stored)
        assertEquals(RestoredDestination.Recovery(LocalRecoveryPage.ManualContents, "my search"), result.destination)
    }

    @Test fun unavailableSettingsScopeNeverFallsThroughToGlobalHistory(): Unit = runBlocking {
        val requested = SettingsLocation(SettingsSection.Graphics, NavigationScope.Game(UUID.randomUUID()), query = "driver")
        val before = read(PaneNavigation(requested, listOf(SettingsLocation(SettingsSection.Home))))
        val availability = Availability(); availability.onSettings = { SettingsAvailability(false, true, true, true) }
        val result = published(NavigationResolver.restore(cursor(CheckpointKind.Settings), before, availability))
        assertEquals(RestoredDestination.Recovery(LocalRecoveryPage.SettingsOverview, "driver"), result.destination)
        assertEquals(setOf(RestoreIssue.ScopeUnavailable), result.issues); assertEquals(1, availability.calls); assertEquals(before, result.stored)
    }

    @Test fun settingsHistoryStaysInScopeAndMissingControlsDoNotMutateValues(): Unit = runBlocking {
        val prior = SettingsLocation(SettingsSection.Manual, field = SettingKey.ManualFollow,
            anchor = ContentAnchor(token("follow.control"), 900), focus = SettingsFocus.Control)
        val original = SettingsLocation(SettingsSection.Home, query = "new query")
        val before = read(PaneNavigation(original, listOf(prior))); val availability = Availability()
        availability.onSettings = { SettingsAvailability(true, it.section != SettingsSection.Home, false, false) }
        val result = published(NavigationResolver.restore(cursor(CheckpointKind.Settings), before, availability))
        assertEquals(prior.copy(field = null, anchor = null, focus = SettingsFocus.Sections, query = "new query"), location(result))
        assertTrue(result.issues.containsAll(setOf(RestoreIssue.SectionUnavailable, RestoreIssue.HistoryFallback, RestoreIssue.ControlUnavailable, RestoreIssue.AnchorMissing)))
        assertEquals(before, result.stored)
    }

    @Test fun exactBrowseIdentitiesAndEveryQueryConstraintRemainUnchanged(): Unit = runBlocking {
        val game = UUID.randomUUID()
        val request = BrowseLocation(BrowseTab.Discover, UUID.randomUUID(), "F zero", BrowseSort.TitleAscending,
            LibraryAvailability.StorageOffline, 0, UUID.randomUUID(), game, GameAnchor(game, 400), BrowseFocus.Alphabet,
            AlphabetPosition(AlphabetBucket.F, BrowseSort.CommunityRating))
        val before = read(PaneNavigation(request)); val result = published(NavigationResolver.restore(cursor(CheckpointKind.Browse), before, Availability()))
        assertEquals(request, location(result)); assertEquals(before, result.stored); assertTrue(result.issues.isEmpty())
    }

    @Test fun missingGamesUseIndependentQualifiedNeighborsAndDropSelectedActionFocus(): Unit = runBlocking {
        val request = BrowseLocation(BrowseTab.Favorites, selectedGameId = UUID.randomUUID(),
            anchor = GameAnchor(UUID.randomUUID(), 900), focus = BrowseFocus.SelectedCover)
        val selected = UUID.randomUUID(); val anchor = UUID.randomUUID(); val before = read(PaneNavigation(request))
        val availability = Availability(); availability.onBrowse = { BrowseAvailability.Ready(NavigationQuery.from(it), false, false, selected, anchor) }
        val result = published(NavigationResolver.restore(cursor(CheckpointKind.Browse), before, availability))
        assertEquals(request.copy(selectedGameId = selected, anchor = GameAnchor(anchor, 0), focus = BrowseFocus.Results), location(result))
        assertEquals(setOf(RestoreIssue.SelectionMissing, RestoreIssue.AnchorMissing), result.issues); assertEquals(before, result.stored)
        for (focus in listOf(BrowseFocus.Search, BrowseFocus.Platforms, BrowseFocus.Alphabet)) {
            val preserved = published(NavigationResolver.restore(cursor(CheckpointKind.Browse), read(PaneNavigation(request.copy(focus = focus))), availability))
            assertEquals(focus, (location(preserved) as BrowseLocation).focus)
        }
    }

    @Test fun emptyResultsAndUnavailableQueryNeverWidenFiltersOrChangePlatforms(): Unit = runBlocking {
        val request = BrowseLocation(BrowseTab.Library, UUID.randomUUID(), "wanted", BrowseSort.CriticRating,
            minimumRatingTenths = 90, ratingSourceId = UUID.randomUUID(), selectedGameId = UUID.randomUUID(), focus = BrowseFocus.SelectedDetails)
        val before = read(PaneNavigation(request, listOf(BrowseLocation(BrowseTab.Discover))))
        val availability = Availability(); availability.onBrowse = { BrowseAvailability.Ready(NavigationQuery.from(it), false, false) }
        val empty = published(NavigationResolver.restore(cursor(CheckpointKind.Browse), before, availability))
        assertEquals(request.copy(selectedGameId = null, focus = BrowseFocus.Results), location(empty)); assertEquals(before, empty.stored)
        for (reason in BrowseUnavailable.entries) {
            availability.calls = 0; availability.onBrowse = { BrowseAvailability.Unavailable(reason) }
            val result = published(NavigationResolver.restore(cursor(CheckpointKind.Browse), before, availability))
            assertEquals(RestoredDestination.Recovery(LocalRecoveryPage.BrowseRecovery, "wanted"), result.destination)
            assertEquals(before, result.stored); assertEquals(1, availability.calls)
        }
    }

    @Test fun mismatchedQueryOrContradictoryNeighborEvidenceFailsClosed(): Unit = runBlocking {
        val request = BrowseLocation(BrowseTab.Library, selectedGameId = UUID.randomUUID())
        val before = read(PaneNavigation(request)); val availability = Availability()
        val facts = listOf(
            BrowseAvailability.Ready(NavigationQuery.from(request.copy(tab = BrowseTab.Favorites)), true, true),
            BrowseAvailability.Ready(NavigationQuery.from(request), false, true, request.selectedGameId),
            BrowseAvailability.Ready(NavigationQuery.from(request), true, true, UUID.randomUUID()),
            BrowseAvailability.Ready(NavigationQuery.from(request), true, false, nearestAnchor = UUID.randomUUID()),
        )
        for (fact in facts) {
            availability.onBrowse = { fact }
            val result = published(NavigationResolver.restore(cursor(CheckpointKind.Browse), before, availability))
            assertTrue(result.destination is RestoredDestination.Recovery)
            assertEquals(setOf(RestoreIssue.InvalidEvidence), result.issues); assertEquals(before, result.stored)
        }
    }

    @Test fun firstUseInvalidFutureAndUnavailablePaneNeedNoAvailabilityLookup(): Unit = runBlocking {
        val unavailable = Availability().also { it.current = false }
        val samples = listOf(
            NavigationRead(NavigationStatus(generation, 0, 1), null, null) to RestoreIssue.FirstUse,
            NavigationRead(NavigationStatus(generation, 7, 1), 7, NavigationDecoded.Invalid) to RestoreIssue.InvalidCheckpoint,
            NavigationRead(NavigationStatus(generation, 7, 1), 7, NavigationDecoded.UnsupportedVersion(10)) to RestoreIssue.UnsupportedCheckpoint,
            NavigationRead(NavigationStatus(generation, 7, 1), 8, NavigationDecoded.State(PaneNavigation(manual()))) to RestoreIssue.InvalidCheckpoint,
            read(WorkspaceNavigation(NavigationPane.Settings)) to RestoreIssue.InvalidCheckpoint,
        )
        for ((input, reason) in samples) {
            val result = published(NavigationResolver.restore(cursor(), input, unavailable))
            assertEquals(setOf(reason), result.issues); assertTrue(result.destination is RestoredDestination.Recovery)
        }
        val absent = published(NavigationResolver.restore(cursor(), read(PaneNavigation(manual())), unavailable,
            setOf(NavigationPane.Settings), NavigationPane.Settings))
        assertEquals(setOf(RestoreIssue.PaneUnavailable), absent.issues); assertEquals(0, unavailable.calls)
    }

    @Test fun workspaceFocusRestoresSeparatelyAndUsesOnlyAnExplicitUsableFallback(): Unit = runBlocking {
        val before = read(WorkspaceNavigation(NavigationPane.Settings)); val availability = Availability().also { it.current = false }
        val focus = cursor(CheckpointKind.Workspace)
        val kept = published(NavigationResolver.restore(focus, before, availability))
        assertEquals(RestoredDestination.Workspace(NavigationPane.Settings), kept.destination)
        val missing = published(NavigationResolver.restore(focus, before, availability, setOf(NavigationPane.Manual), NavigationPane.Manual))
        assertEquals(RestoredDestination.Workspace(NavigationPane.Manual), missing.destination); assertEquals(before, missing.stored)
        assertEquals(setOf(RestoreIssue.PaneUnavailable), missing.issues); assertEquals(0, availability.calls)
        try { NavigationResolver.restore(focus, before, availability, emptySet()); fail("Empty usable set") } catch (_: IllegalArgumentException) { }
    }

    @Test fun supersededLookupCannotPublishOverNewerResultOrDisturbAnotherPane(): Unit = runBlocking {
        withTimeout(10_000) {
            val manualCursor = cursor(); val settingsCursor = cursor(CheckpointKind.Settings)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); val availability = Availability()
            availability.onManual = { if (it.article.value == "slow.topic") { entered.complete(Unit); release.await() }; ManualAvailability.Present(1, true, true) }
            val old = async { NavigationResolver.restore(manualCursor, read(PaneNavigation(manual("slow.topic"))), availability) }
            try {
                entered.await()
                val other = published(NavigationResolver.restore(settingsCursor, read(PaneNavigation(SettingsLocation(SettingsSection.Manual))), availability))
                val latest = published(NavigationResolver.restore(manualCursor, read(PaneNavigation(manual("new.topic"))), availability))
                release.complete(Unit); assertEquals(RestorationOutcome.Superseded, old.await())
                assertEquals(latest, manualCursor.current.value.lastResolved); assertEquals(other, settingsCursor.current.value.lastResolved)
            } finally { release.complete(Unit); old.join() }
        }
    }

    @Test fun sourceStampChangeAndLookupFailureReturnRecoveryWithoutUsingStaleFacts(): Unit = runBlocking {
        val input = read(PaneNavigation(manual()))
        for (change in 0..2) {
            val availability = Availability()
            availability.onManual = {
                when (change) { 0 -> availability.replyStamp = UUID.randomUUID(); 1 -> availability.current = false; else -> throw IOException("fixture") }
                ManualAvailability.Present(1, true, true)
            }
            val result = published(NavigationResolver.restore(cursor(), input, availability))
            assertTrue(result.destination is RestoredDestination.Recovery); assertEquals(input, result.stored)
            assertEquals(setOf(if (change == 2) RestoreIssue.LookupFailed else RestoreIssue.SourceChanged), result.issues)
        }
    }

    @Test fun cancellationKeepsLastPublishedResultAndDeadlineReturnsHonestRecovery(): Unit = runBlocking {
        withTimeout(10_000) {
            val cursor = cursor(); val input = read(PaneNavigation(manual())); val availability = Availability()
            val prior = published(NavigationResolver.restore(cursor, input, availability))
            val entered = CompletableDeferred<Unit>(); availability.onManual = { entered.complete(Unit); awaitCancellation() }
            val cancelled = launch { NavigationResolver.restore(cursor, input, availability) }
            entered.await(); assertTrue(cursor.current.value.pending); cancelled.cancelAndJoin()
            assertFalse(cursor.current.value.pending); assertEquals(prior, cursor.current.value.lastResolved)
            val timeout = published(NavigationResolver.restore(cursor, input, availability))
            assertEquals(setOf(RestoreIssue.TimedOut), timeout.issues); assertEquals(input, timeout.stored)
            assertTrue(timeout.destination is RestoredDestination.Recovery); assertFalse(cursor.current.value.pending)
        }
    }

    @Test fun inputHistoryIsFrozenBeforeAwaitAndExplicitInvalidationRejectsPublication(): Unit = runBlocking {
        withTimeout(10_000) {
            val history = mutableListOf<NavigationLocation>(manual("kept.history")); val input = read(PaneNavigation(manual(), history))
            val expected = read(PaneNavigation(manual(), history.toList())); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val availability = Availability(); availability.onManual = { entered.complete(Unit); release.await(); ManualAvailability.Present(1, true, true) }
            val cursor = cursor(); val task = async { NavigationResolver.restore(cursor, input, availability) }
            try {
                entered.await(); history.clear(); release.complete(Unit)
                assertEquals(expected, published(task.await()).stored)
            } finally { release.complete(Unit); task.join() }
            val enteredAgain = CompletableDeferred<Unit>(); val releaseAgain = CompletableDeferred<Unit>()
            availability.onManual = { enteredAgain.complete(Unit); releaseAgain.await(); ManualAvailability.Present(1, true, true) }
            val stale = async { NavigationResolver.restore(cursor, expected, availability) }
            try {
                enteredAgain.await(); cursor.invalidate(); releaseAgain.complete(Unit)
                assertEquals(RestorationOutcome.Superseded, stale.await()); assertFalse(cursor.current.value.pending)
            } finally { releaseAgain.complete(Unit); stale.join() }
        }
    }

    @Test fun resolvingStoredCheckpointDoesNotWriteEffectiveFallbackBackToDatabase(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-restore-${UUID.randomUUID()}.db"; val store = DurableStore.open(context, name)
        try {
            val slot = cursor().slot; val status = store.navigationStatus()
            val command = NavigationCommand(status.generation, status.epoch, UUID.randomUUID(), slot, 0, NavigationAction.Put,
                NavigationCodec.encode(PaneNavigation(manual())))
            assertTrue(store.checkpoint(command) is NavigationResult.Durable)
            val checkpoint = store.navigation(slot); val settings = store.snapshot(); val navigation = store.navigationStatus()
            val unavailable = Availability().also { it.onManual = { ManualAvailability.Missing } }
            val restored = published(NavigationResolver.restore(NavigationRestoreCursor(slot), checkpoint, unavailable))
            assertTrue(restored.destination is RestoredDestination.Recovery)
            assertEquals(checkpoint, store.navigation(slot)); assertEquals(settings, store.snapshot()); assertEquals(navigation, store.navigationStatus())
            assertTrue(store.undoHistory().isEmpty()); assertTrue(store.drafts().isEmpty())
        } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
