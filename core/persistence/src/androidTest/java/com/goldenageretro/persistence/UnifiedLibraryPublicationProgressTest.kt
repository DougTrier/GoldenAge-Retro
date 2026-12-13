/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real disposable-store unified Library publication (baseline 299): genuine empty, provider-only and local views,
 * equal labels kept apart, original birth and exact local fields, a legacy local identity kept only by retained
 * targets (including after its folder is removed) with its unknown birth left unknown while a true provider identity
 * without a valid birth still refuses (Root clarification 299-C1), 48+1 bounded pages with exact clock arithmetic, an
 * older complete head kept through source change, cancellation, final uncertainty, missing/stale restart and
 * malformed clocks/candidates, and source/user state left untouched. Expectations come from the commands written and
 * independent SQL, never from the publisher or reader under review. Synthetic sources only; no installed app, ROM,
 * availability or launch claim. AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryPublicationProgressTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val titles = LibraryBrowseTitles("en-US")

    @After fun clearProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    @Test fun emptyStorePublishesAGenuineEmptyCompleteViewOnceWithoutTouchingSourceOrUserState() = withStore { f ->
        val store = f.store
        val before = meta(store); val state = sources(store); val start = clock(store)
        val expectedStamp = (page(store) as UnifiedLibrarySourceRead.Page).stamp
        val publisher = publisher(store)
        val published = publisher.publish() as UnifiedLibraryPublication.Published
        assertEquals(0L, published.gameCount); assertEquals(expectedStamp, published.source)
        val id = published.indexId.toString()
        assertEquals(listOf(listOf("unified_library", id, "1")), head(store))
        assertEquals(listOf("published", null, null, "2", (start + 3).toString(), "0", "0", "0", "0"), build(store, id))
        assertEquals(start + 3, clock(store))
        assertTrue(entries(store, id).isEmpty()); assertTrue(kinds(store, id).isEmpty())
        assertEquals(before, meta(store)); assertEquals(state, sources(store))
        assertEquals("A publication session is one-shot", UnifiedLibraryPublication.Closed, publisher.publish())
        assertEquals(listOf(listOf("unified_library", id, "1")), head(store))
    }

    @Test fun providerOnlyGamesPublishExactTuplesAndEqualLabelsStayDistinct() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val first = UUID.randomUUID(); val second = UUID.randomUUID()
        val firstTarget = birthTarget("Same Title"); val secondTarget = birthTarget("Same Title", "games.sample.Other")
        val extra = birthTarget("Same Title", "games.sample.Editor")
        val born = write(store, admit(source, configured.revision, first, "group-a", 0, 0, listOf(firstTarget, extra)), at = 1000)
        write(store, admit(source, configured.revision, second, "group-b", 0, 0, listOf(secondTarget)), at = 2000)
        write(store, admit(source, configured.revision, first, "group-a", born.revision, born.revision,
            listOf(firstTarget.copy(observedLabel = "Same Title", expectedObservationRevision = born.revision),
                extra.copy(expectedObservationRevision = born.revision))), at = 9000)
        val before = meta(store); val state = sources(store)
        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        val id = published.indexId.toString()
        assertEquals(2L, published.gameCount)
        val title = titles.source("Same Title")
        val expected = listOf(first to 1000L, second to 2000L).sortedBy { it.first.toString() }.map { (game, birth) ->
            listOf(game.toString(), link(store, game).toString(), "provider", null, null, null, birth.toString(), "1",
                null, "provider-library", null, title.display, title.origin, title.normalized, title.alphaGroup,
                title.unknownOrder.toString(), hex(requireNotNull(title.sortKey)))
        }
        assertEquals("Equal labels are two games; the original birth survives reaffirmation", expected, entries(store, id))
        assertEquals("Two targets of one kind are one distinct kind row",
            listOf(first, second).map { it.toString() }.sorted().map { listOf(it, GameProviderKind.ANDROID.wire) },
            kinds(store, id))
        assertEquals(listOf("published", null, expected.last()[0], "2", clock(store).toString(), "2", "0", "2", "2"),
            build(store, id))
        assertEquals(before, meta(store)); assertEquals(state, sources(store))
    }

    @Test fun fortyNineGamesPublishAcrossTwoPagesWithExactCountsClockAndRetainedHistory() = withStore { f ->
        val store = f.store
        val games = providerGames(store, 49).map { it.toString() }.sorted()
        val start = clock(store)
        val pages = mutableListOf<Int>()
        val published = publisher(store) { pages += it }.publish() as UnifiedLibraryPublication.Published
        assertEquals(listOf(0, 1), pages); assertEquals(49L, published.gameCount)
        val id = published.indexId.toString()
        // Seed, 49 entries, 49 kinds, two candidate updates and one head swap: each advances the clock exactly once.
        val after = start + 1 + 49 + 49 + 2 + 1
        assertEquals(after, clock(store))
        assertEquals(listOf("published", null, games.last(), "3", after.toString(), "49", "0", "49", "49"), build(store, id))
        assertEquals(games, entries(store, id).map { it[0] })
        assertEquals(listOf(listOf("unified_library", id, "1")), head(store))

        val again = publisher(store).publish() as UnifiedLibraryPublication.Published
        val next = again.indexId.toString()
        assertTrue(next != id)
        assertEquals(listOf(listOf("unified_library", next, "2")), head(store))
        assertEquals(games, entries(store, next).map { it[0] })
        assertEquals("The older complete view is retained, not eagerly removed", "published", build(store, id)[0])
        assertEquals(games, entries(store, id).map { it[0] })
    }

    @Test fun providerOnlyRefreshesRetainExactlyThePreviousAndNewOutputs() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val first = UUID.randomUUID()
        write(store, admit(source, configured.revision, first, "first", 0, 0, listOf(birthTarget("First"))))
        val oldest = publishPage(store, revision = 1, games = 1, kinds = 1, retired = 0)
        val original = entries(store, oldest)
        val originalKinds = kinds(store, oldest)
        val second = UUID.randomUUID()
        write(store, admit(source, configured.revision, second, "second", 0, 0,
            listOf(birthTarget("Second", "games.sample.Second"))))
        val before = meta(store)
        val state = sources(store)
        val previous = publishPage(store, revision = 2, games = 2, kinds = 2, retired = 0)
        assertEquals(original, entries(store, oldest))
        assertEquals(originalKinds, kinds(store, oldest))
        val expected = entries(store, previous)
        val expectedKinds = kinds(store, previous)
        val ids = listOf(first.toString(), second.toString()).sorted()
        assertEquals(ids, expected.map { it.first() })
        assertEquals(ids.map { listOf(it, GameProviderKind.ANDROID.wire) }, expectedKinds)
        val third = publishPage(store, revision = 3, games = 2, kinds = 2, retired = 2)
        assertTrue(entries(store, oldest).isEmpty() && kinds(store, oldest).isEmpty())
        assertEquals("published", build(store, oldest).first())
        assertEquals(expected, entries(store, previous))
        assertEquals(expectedKinds, kinds(store, previous))
        val fourth = publishPage(store, revision = 4, games = 2, kinds = 2, retired = 4)
        assertTrue(entries(store, previous).isEmpty() && kinds(store, previous).isEmpty())
        for (id in listOf(third, fourth)) {
            assertEquals(expected, entries(store, id))
            assertEquals(expectedKinds, kinds(store, id))
        }
        assertEquals(4L, buildCount(store))
        assertEquals(before, meta(store))
        assertEquals(state, sources(store))
    }

    @Test fun supersededOutputFromAnotherBrowseSourceRemainsIntact() = withStore { f ->
        val store = f.store
        providerGames(store, 1)
        val unscoped = publishPage(store, revision = 1, games = 1, kinds = 1, retired = 0)
        val held = entries(store, unscoped)
        val heldKinds = kinds(store, unscoped)
        f.roots(1)
        publishSource(f)
        publishBrowse(f)
        val before = meta(store)
        val state = sources(store)
        val first = publishPage(store, revision = 2, games = 2, kinds = 1, retired = 0)
        val second = publishPage(store, revision = 3, games = 2, kinds = 1, retired = 0)
        val third = publishPage(store, revision = 4, games = 2, kinds = 1, retired = 3)
        assertEquals(held, entries(store, unscoped))
        assertEquals(heldKinds, kinds(store, unscoped))
        assertTrue(entries(store, first).isEmpty() && kinds(store, first).isEmpty())
        assertEquals(entries(store, second), entries(store, third))
        assertEquals(kinds(store, second), kinds(store, third))
        assertEquals(before, meta(store))
        assertEquals(state, sources(store))
    }

    @Test fun refusedFinalHeadSwapRollsBackRetirementCandidateAndClockTogether() = withStore { f ->
        val store = f.store
        providerGames(store, 2)
        val obsolete = publishPage(store, revision = 1, games = 2, kinds = 2, retired = 0)
        val live = publishPage(store, revision = 2, games = 2, kinds = 2, retired = 0)
        val expected = entries(store, live)
        val expectedKinds = kinds(store, live)
        val before = meta(store)
        val state = sources(store)
        val oldHead = head(store)
        val start = clock(store)
        // Refuse the final swap only after both obsolete tables have been cleared on this writer.
        // Leave all production clock triggers in place and check their definitions before publishing.
        store.assetTransaction {
            usePrepared(
                "CREATE TRIGGER refuse_test_head BEFORE UPDATE OF indexId ON unified_library_head " +
                    "WHEN NOT EXISTS (SELECT 1 FROM unified_library_entry WHERE indexId='$obsolete') " +
                    "AND NOT EXISTS (SELECT 1 FROM unified_library_kind WHERE indexId='$obsolete') " +
                    "BEGIN SELECT RAISE(IGNORE); END"
            ) { it.step() }
            assertEquals(start, UnifiedLibraryEpoch.current(this))
        }
        try {
            assertEquals(UnifiedLibraryPublication.InvalidSnapshot, publisher(store).publish())
        } finally {
            store.assetTransaction { usePrepared("DROP TRIGGER refuse_test_head") { it.step() } }
        }
        assertEquals(start, clock(store))
        assertEquals(oldHead, head(store))
        assertEquals(2L, buildCount(store))
        for (id in listOf(obsolete, live)) {
            assertEquals(expected, entries(store, id))
            assertEquals(expectedKinds, kinds(store, id))
        }
        val next = publishPage(store, revision = 3, games = 2, kinds = 2, retired = 4)
        assertTrue(entries(store, obsolete).isEmpty() && kinds(store, obsolete).isEmpty())
        assertEquals(expected, entries(store, next))
        assertEquals(expectedKinds, kinds(store, next))
        assertEquals(before, meta(store))
        assertEquals(state, sources(store))
    }

    /** Independent clock arithmetic for single-page fixtures, including the seed, update and head swap. */
    private suspend fun publishPage(
        store: DurableStore, revision: Long, games: Long, kinds: Long, retired: Long,
    ): String {
        val stamp = (page(store) as UnifiedLibrarySourceRead.Page).stamp
        val start = clock(store)
        val result = publisher(store).publish() as UnifiedLibraryPublication.Published
        val id = result.indexId.toString()
        assertEquals(stamp, result.source)
        assertEquals(games, result.gameCount)
        assertEquals(listOf(listOf("unified_library", id, revision.toString())), head(store))
        val expectedClock = start + 3 + games + kinds + retired
        assertEquals(expectedClock, clock(store))
        assertEquals(expectedClock.toString(), build(store, id)[4])
        assertEquals(listOf(stamp.provider.generation.toString(), stamp.provider.epoch.toString(),
            stamp.provider.storeRevision.toString(), stamp.browseId?.toString(), stamp.browseHeadRevision?.toString(),
            stamp.browseClock.toString(), stamp.membershipRevision.toString()), rows(store,
            "SELECT ownerGeneration,sourceEpoch,sourceStoreRevision,sourceBrowseId,sourceBrowseHeadRevision," +
                "sourceBrowseClock,sourceMembershipRevision FROM unified_library_build WHERE indexId=?", id).single())
        assertTrue(rows(store, "PRAGMA foreign_key_check").isEmpty())
        return id
    }

    @Test fun scanKindProbeRejectsHiddenRowsOnlyForTheExactIndexAndRequestedGames() = withStore { f ->
        f.extraOrdinaryDocuments = 1
        f.roots(1)
        publishSource(f)
        publishBrowse(f)
        val store = f.store
        val previous = (publisher(store).publish() as UnifiedLibraryPublication.Published).indexId
        val scan = UnifiedLibraryPublicationProgress.forScan(
            store, "en-US", UnifiedLibraryLeftOut.NONE, AtomicBoolean(),
        )
        val id = (scan.publish() as UnifiedLibraryPublication.Published).indexId
        val rows = entries(store, id.toString())
        assertEquals(2, rows.size)
        assertEquals(entries(store, previous.toString()), rows)
        assertTrue(rows.all { it[7] == "0" })
        assertTrue(kinds(store, id.toString()).isEmpty())
        val games = rows.map { UUID.fromString(it[0]) }
        val game = games.last()
        val missing = List(UnifiedLibrarySourceQueries.PAGE_SIZE) { UUID(0L, it.toLong()) }
        assertTrue(missing.none { it in games })
        val page = missing.dropLast(1) + game
        store.assetTransaction {
            assertFalse(UnifiedLibraryQueries.hasAnyKinds(this, id, games))
            val error = runCatching { UnifiedLibraryQueries.hasAnyKinds(this, id, missing + game) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            // The entry still claims no kinds. Even an unreadable row must invalidate the empty-list shortcut.
            for (kind in listOf("'steam'", "'unrecognized'", "X'00'", "zeroblob(65)")) {
                usePrepared("INSERT INTO unified_library_kind VALUES ('$id','$game',$kind)") { it.step() }
                val before = UnifiedLibraryEpoch.current(this)
                assertTrue(UnifiedLibraryQueries.hasAnyKinds(this, id, games))
                assertTrue(UnifiedLibraryQueries.hasAnyKinds(this, id, page))
                assertFalse(UnifiedLibraryQueries.hasAnyKinds(this, previous, games))
                assertFalse(UnifiedLibraryQueries.hasAnyKinds(this, id, games.take(1)))
                assertFalse(UnifiedLibraryQueries.hasAnyKinds(this, id, missing))
                assertFalse(UnifiedLibraryQueries.hasAnyKinds(this, id, emptyList()))
                val exact = runCatching { UnifiedLibraryQueries.kinds(this, id, game) }
                if (kind == "'steam'") assertEquals(listOf("steam"), exact.getOrThrow())
                else assertTrue(exact.exceptionOrNull() is ObservedOutcomeInvalid)
                assertEquals(before, UnifiedLibraryEpoch.current(this))
                usePrepared("DELETE FROM unified_library_kind WHERE indexId='$id'") { it.step() }
            }
            assertFalse(UnifiedLibraryQueries.hasAnyKinds(this, id, games))
        }
    }

    @Test fun shownLocalAndSharedUuidGamesKeepExactLocalFieldsBirthAndKinds() = withStore { f ->
        f.extraOrdinaryDocuments = 1; f.roots(1); publishSource(f); publishBrowse(f)
        val shown = browseRows(f.store)
        assertEquals(2, shown.size)
        val shared = UUID.fromString(shown.first()[0])
        val source = UUID.randomUUID(); val configured = configure(f.store, source)
        write(f.store, ProviderAction.Observe(source, configured.revision,
            listOf(observation(shared, "games.local.Main", link(f.store, shared)))))
        val before = meta(f.store); val state = sources(f.store)
        val published = publisher(f.store).publish() as UnifiedLibraryPublication.Published
        val id = published.indexId.toString()
        assertEquals(2L, published.gameCount)
        val expected = shown.map { row ->
            val game = UUID.fromString(row[0])
            listOf(row[0], link(f.store, game).toString(), "local", row[1], row[2], row[3], birthMillis(f.store, game),
                if (game == shared) "1" else "0") + row.drop(4)
        }
        assertEquals("One canonical UUID, whatever its sources, with its exact local fields", expected, entries(f.store, id))
        assertEquals(listOf(listOf(shared.toString(), GameProviderKind.ANDROID.wire)), kinds(f.store, id))
        assertEquals(listOf("published", null, shown.last()[0], "2", clock(f.store).toString(), "2", "2", "0", "1"),
            build(f.store, id))
        // A single shared game keeps this page on exact per-game kind verification during a scan.
        val scan = UnifiedLibraryPublicationProgress.forScan(
            f.store, "en-US", UnifiedLibraryLeftOut.NONE, AtomicBoolean(),
        )
        val scanned = (scan.publish() as UnifiedLibraryPublication.Published).indexId.toString()
        assertEquals(expected, entries(f.store, scanned))
        assertEquals(listOf(listOf(shared.toString(), GameProviderKind.ANDROID.wire)), kinds(f.store, scanned))
        assertEquals(before, meta(f.store)); assertEquals(state, sources(f.store))
    }

    @Test fun sourceChangeKeepsTheOlderHeadAndLeavesAnExplicitlyRestartableCandidate() = withStore { f ->
        val store = f.store
        providerGames(store, 49)
        val old = (publisher(store).publish() as UnifiedLibraryPublication.Published).indexId.toString()
        val oldHead = head(store); val oldEntries = entries(store, old); val builds = buildCount(store)

        assertEquals(UnifiedLibraryPublication.SourceChanged,
            publisher(store) { if (it == 0) configure(store, UUID.randomUUID()) }.publish())
        assertEquals("A first-page source change creates no candidate", builds, buildCount(store))
        assertEquals(oldHead, head(store))

        assertEquals(UnifiedLibraryPublication.SourceChanged,
            publisher(store) { if (it == 1) configure(store, UUID.randomUUID()) }.publish())
        assertEquals(oldHead, head(store)); assertEquals(oldEntries, entries(store, old))
        val active = activeCandidate(store)
        val activeId = UUID.fromString(active[0])
        assertEquals(listOf(activeId.toString(), "building", "1", "2", "48"), active)

        assertEquals("Never silently resumed or abandoned",
            UnifiedLibraryPublication.RestartRequired(activeId, 2), publisher(store).publish())
        for (stale in listOf(UnifiedLibraryRestart(activeId, 3), UnifiedLibraryRestart(UUID.randomUUID(), 2))) {
            assertEquals(UnifiedLibraryPublication.Changed, publisher(store).publish(stale))
            assertEquals(active, activeCandidate(store)); assertEquals(oldHead, head(store))
        }
        val restarted = publisher(store).publish(UnifiedLibraryRestart(activeId, 2)) as UnifiedLibraryPublication.Published
        assertEquals(listOf(listOf("unified_library", restarted.indexId.toString(), "2")), head(store))
        assertEquals(listOf("abandoned", null, "3"), build(store, activeId.toString()).let { listOf(it[0], it[1], it[3]) })
        assertEquals("Abandoned output is not eagerly deleted", 48, entries(store, activeId.toString()).size)
        assertEquals(oldEntries, entries(store, old))
    }

    @Test fun cancellationBeforeACommitIsCancelledAndKeepsTheHead() = withStore { f ->
        val store = f.store
        providerGames(store, 49)
        val old = (publisher(store).publish() as UnifiedLibraryPublication.Published).indexId.toString()
        val oldHead = head(store); val oldEntries = entries(store, old); val builds = buildCount(store)
        assertEquals(UnifiedLibraryPublication.Cancelled, cancelledAt(store, 0))
        assertEquals(builds, buildCount(store)); assertEquals(oldHead, head(store))
        assertEquals(UnifiedLibraryPublication.Cancelled, cancelledAt(store, 1))
        assertEquals(oldHead, head(store)); assertEquals(oldEntries, entries(store, old))
        assertEquals("The first page stays as an explicitly restartable candidate", listOf("building", "1", "2", "48"),
            activeCandidate(store).drop(1))
    }

    @Test fun cancellationInsideTheFinalTransactionIsReportedUncertainNotCancelled() = withStore { f ->
        val store = f.store
        providerGames(store, 2)
        val old = (publisher(store).publish() as UnifiedLibraryPublication.Published).indexId.toString()
        val oldHead = head(store); val builds = buildCount(store)
        val armed = AtomicBoolean(false)
        var scope: CoroutineScope? = null
        TransactionProbe.onStep = { reached, _ ->
            if (reached == TransactionStep.BeforeBegin && armed.compareAndSet(true, false)) requireNotNull(scope).cancel()
        }
        val publisher = publisher(store) { if (it == 0) armed.set(true) }
        var result: UnifiedLibraryPublication? = null
        try { coroutineScope { scope = this; result = publisher.publish() } } catch (_: CancellationException) {}
        clearProbe()
        assertEquals(UnifiedLibraryPublication.PublicationUncertain, result)
        // The cancelled final transaction rolled back before writing: the older head is still complete and current.
        assertEquals(oldHead, head(store)); assertEquals(builds, buildCount(store))
        assertEquals(2, entries(store, old).size)
    }

    @Test fun missingRestartTargetIsChangedAndCreatesNothing() = withStore { f ->
        val store = f.store
        providerGames(store, 1)
        assertEquals(UnifiedLibraryPublication.Changed,
            publisher(store).publish(UnifiedLibraryRestart(UUID.randomUUID(), 1)))
        assertEquals(0L, buildCount(store)); assertTrue(head(store).isEmpty())
    }

    @Test fun alteredOutputGuardRefusesAndKeepsTheHead() = withStore { f ->
        val store = f.store
        providerGames(store, 2)
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val oldHead = head(store); val builds = buildCount(store)
        val guard = rows(store, "SELECT name FROM sqlite_master WHERE type='trigger' AND " +
            "name GLOB 'unified_library_clock_*' ORDER BY name LIMIT 1").single()[0]!!
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, f.name).path).use { db ->
            db.execSQL("DROP TRIGGER \"$guard\"")
        }
        assertEquals(UnifiedLibraryPublication.InvalidSnapshot, publisher(store).publish())
        assertEquals(oldHead, head(store)); assertEquals(builds, buildCount(store))
    }

    @Test fun counterAtItsLastSuccessorRefusesWithoutWrappingOrResetting() = withStore { f ->
        val store = f.store
        providerGames(store, 1)
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val oldHead = head(store); val builds = buildCount(store)
        damage(f, "unified_library_epoch", "UPDATE unified_library_epoch SET revision=${Long.MAX_VALUE - 1}")
        assertEquals(UnifiedLibraryPublication.InvalidSnapshot, publisher(store).publish())
        assertEquals(Long.MAX_VALUE - 1, clock(store))
        assertEquals(oldHead, head(store)); assertEquals(builds, buildCount(store))
    }

    @Test fun malformedActiveCandidateRefusesRestartAndChangesNothing() = runBlocking {
        val damages = listOf(
            "UPDATE unified_library_build SET gameCount=gameCount+1 WHERE activeSlot=1" to UnifiedLibraryPublication.InvalidSnapshot,
            "UPDATE unified_library_build SET activeSlot=2 WHERE activeSlot=1" to UnifiedLibraryPublication.InvalidSnapshot,
            "UPDATE unified_library_build SET outputRevision=outputRevision+5 WHERE activeSlot=1" to UnifiedLibraryPublication.Changed,
        )
        for ((sql, refusal) in damages) withLibraryScanFixture { f ->
            val store = f.store
            providerGames(store, 49)
            assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
            assertEquals(UnifiedLibraryPublication.SourceChanged,
                publisher(store) { if (it == 1) configure(store, UUID.randomUUID()) }.publish())
            val activeId = UUID.fromString(activeCandidate(store)[0])
            damage(f, "unified_library_build", sql)
            val oldHead = head(store); val damaged = build(store, activeId.toString()); val start = clock(store)
            assertEquals(sql, refusal, publisher(store).publish(UnifiedLibraryRestart(activeId, 2)))
            assertEquals(oldHead, head(store)); assertEquals(damaged, build(store, activeId.toString()))
            assertEquals(start, clock(store))
        }
    }

    @Test fun favoriteStateAndStoreRevisionSurviveOutputOnlyPublication() = withStore { f ->
        f.roots(1); publishSource(f); publishBrowse(f)
        val game = UUID.fromString(browseRows(f.store).single()[0])
        val snapshot = f.store.snapshot()
        assertTrue(f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
            game, GameStateField.Favorite, link(f.store, game), 0, true)) is GameStateWrite.Durable)
        val userState = rows(f.store, USER_STATE)
        assertEquals(1, userState.size)
        val before = meta(f.store); val state = sources(f.store)
        val published = publisher(f.store).publish() as UnifiedLibraryPublication.Published
        assertEquals(1L, published.gameCount)
        assertEquals(userState, rows(f.store, USER_STATE))
        assertEquals(before, meta(f.store)); assertEquals(state, sources(f.store))
    }

    @Test fun historicalLocalIdentityWithRetainedTargetsPublishesOnceWithItsUnknownBirthKeptUnknown() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val local = localIdentity(store)
        write(store, ProviderAction.Observe(source, configured.revision,
            listOf(observation(local, "games.local.Main"), observation(local, "games.local.Editor"))))
        assertTrue(rows(store, "SELECT gameId FROM game_library_birth WHERE gameId=?", local.toString()).isEmpty())
        val before = meta(store); val state = sources(store)
        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        val id = published.indexId.toString()
        assertEquals(1L, published.gameCount)
        val title = titles.source("Local title")
        assertEquals("The same UUID, provider-origin presentation, unknown birth never invented",
            listOf(listOf(local.toString(), "1", "provider", null, null, null, null, "1", null, "provider-library",
                null, title.display, title.origin, title.normalized, title.alphaGroup, title.unknownOrder.toString(),
                hex(requireNotNull(title.sortKey)))), entries(store, id))
        assertEquals(listOf(listOf(local.toString(), GameProviderKind.ANDROID.wire)), kinds(store, id))
        assertEquals(listOf("published", null, local.toString(), "2", clock(store).toString(), "1", "0", "1", "1"),
            build(store, id))
        assertNull(birthMillis(store, local))
        assertEquals(before, meta(store)); assertEquals(state, sources(store))
    }

    @Test fun removedLocalFolderKeepsTheRetainedGameAsTheSameUuidWithItsBirthUnchanged() = withStore { f ->
        f.extraOrdinaryDocuments = 1; f.roots(1); publishSource(f); publishBrowse(f)
        val ids = browseRows(f.store).map { UUID.fromString(it[0]) }
        assertEquals(2, ids.size)
        val kept = ids.first(); val localOnly = ids.last()
        val source = UUID.randomUUID(); val configured = configure(f.store, source)
        val keptLink = link(f.store, kept)
        write(f.store, ProviderAction.Observe(source, configured.revision,
            listOf(observation(kept, "games.local.Main", keptLink))))
        val shown = (publisher(f.store).publish() as UnifiedLibraryPublication.Published).indexId.toString()
        assertEquals(listOf("local", "local"), entries(f.store, shown).map { it[2] })
        val birth = birthMillis(f.store, kept)

        assertTrue(selection(f, FolderProvider()).remove(rootId(f, "root-0")))
        val userState = rows(f.store, USER_STATE); val before = meta(f.store); val state = sources(f.store)
        val published = publisher(f.store).publish() as UnifiedLibraryPublication.Published
        val id = published.indexId.toString()
        assertEquals(1L, published.gameCount)
        val entry = entries(f.store, id).single()
        assertEquals("The removed folder's local-only game leaves; the retained game stays the same game",
            kept.toString(), entry[0])
        assertTrue(localOnly.toString() != entry[0])
        assertEquals(listOf(keptLink.toString(), "provider", null, null, null), entry.subList(1, 6))
        assertEquals("No birth is invented or dropped", birth, entry[6])
        assertEquals(birth, birthMillis(f.store, kept))
        assertEquals(listOf(listOf(kept.toString(), GameProviderKind.ANDROID.wire)), kinds(f.store, id))
        assertEquals(listOf(listOf("unified_library", id, "2")), head(f.store))
        assertEquals("The older complete view is retained", 2, entries(f.store, shown).size)
        assertEquals(userState, rows(f.store, USER_STATE))
        assertEquals(before, meta(f.store)); assertEquals(state, sources(f.store))
    }

    @Test fun trueProviderIdentityWithMissingOrMalformedBirthStillRefuses() = runBlocking {
        for (sql in listOf("DELETE FROM game_library_birth", "UPDATE game_library_birth SET firstSeenMillis=-5",
            "UPDATE game_library_birth SET firstSeenMillis='broken'")) withLibraryScanFixture { f ->
            val store = f.store
            providerGames(store, 1)
            assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
            val oldHead = head(store); val builds = buildCount(store); val start = clock(store)
            damage(f, "game_library_birth", sql)
            val before = meta(store); val state = sources(store)
            assertEquals(sql, UnifiedLibraryPublication.InvalidSnapshot, publisher(store).publish())
            assertEquals(oldHead, head(store)); assertEquals(builds, buildCount(store)); assertEquals(start, clock(store))
            assertEquals(before, meta(store)); assertEquals(state, sources(store))
        }
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }

    /** A pre-existing local identity, seeded the way the existing provider fixtures seed one. */
    private suspend fun localIdentity(store: DurableStore): UUID {
        val game = UUID.randomUUID()
        store.assetTransaction { usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)") {
            it.bindText(1, game.toString()); it.step()
        } }
        return game
    }

    private class FolderProvider(val folders: List<Pair<String, String>> = emptyList()) : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) =
            parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = folders
    }

    private class FolderGrants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { persisted -= uri }
    }

    private fun selection(f: LibraryScanFixture, provider: FolderProvider) = LibraryFolderSelection.forTesting(
        FolderGrants(), StoreLibraryFolderRoots(f.store), LibraryFolderScopes(f.store, provider)) { "personal" }

    private suspend fun rootId(f: LibraryScanFixture, tree: String) = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
    }
    private fun publisher(store: DurableStore, beforeCommit: suspend (Int) -> Unit = {}) =
        UnifiedLibraryPublicationProgress.forStore(store, "en-US", beforeCommit)

    /** The caller's own scope is cancelled from beforeCommit; the scope's own failure is expected and swallowed here. */
    private suspend fun cancelledAt(store: DurableStore, pageNumber: Int): UnifiedLibraryPublication? {
        var scope: CoroutineScope? = null
        var result: UnifiedLibraryPublication? = null
        val publisher = publisher(store) { if (it == pageNumber) requireNotNull(scope).cancel() }
        try { coroutineScope { scope = this; result = publisher.publish() } } catch (_: CancellationException) {}
        return result
    }

    private suspend fun page(store: DurableStore): UnifiedLibrarySourceRead =
        store.assetTransaction { meta -> UnifiedLibrarySourceQueries.page(this, meta, titles, null) }
    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }
    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = meta(store)
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }
    private suspend fun configure(store: DurableStore, source: UUID): ProviderWrite.Durable = write(store,
        ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android profile"), 0))
    private fun admit(source: UUID, configuration: Long, game: UUID, group: String, binding: Long, link: Long,
        targets: List<ProviderBirthTarget>) = ProviderAction.Admit(source, configuration, game, group, binding, link, targets)
    private fun birthTarget(label: String, activity: String = "games.sample.Main"): ProviderBirthTarget {
        val target = UUID.randomUUID()
        return ProviderBirthTarget(target, "item-$target", label, AndroidGameLocator("games.sample", activity, 0), 0)
    }
    private fun observation(game: UUID, activity: String, link: Long = 1): ProviderObservation {
        val target = UUID.randomUUID()
        return ProviderObservation(target, game, link, "item-$target", "Local title",
            AndroidGameLocator("games.local", activity, 0), 0)
    }

    /** Provider-born games through the actual provider command writer, one source and group per game. */
    private suspend fun providerGames(store: DurableStore, count: Int): List<UUID> {
        val source = UUID.randomUUID(); val configured = configure(store, source)
        return (1..count).map { index ->
            UUID.randomUUID().also { game ->
                write(store, admit(source, configured.revision, game, "group-$index", 0, 0,
                    listOf(birthTarget("Game $index"))), at = 1000L + index)
            }
        }
    }

    /** LibraryBrowseReaderTest's actual source publication: real scan, preparation and projection writer. */
    private suspend fun publishSource(f: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
        val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = 2)
        try {
            var result = writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (state.phase == "published") return
                result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
            }
            error("Source publication did not finish")
        } finally { writer.close() }
    }

    /** The actual browse publisher, as LibraryBrowseReaderTest and LibraryFolderScopeTest use it. */
    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }

    /** The current local head's entries, in the unified entry's local column order, read independently. */
    private suspend fun browseRows(store: DurableStore) = rows(store, "SELECT e.gameId,e.originBuildId," +
        "e.sourceGenerationId,e.sourceDocumentId,e.platformId,e.classification,e.unavailable,e.displayTitle," +
        "e.titleOrigin,e.normalizedTitle,e.alphaGroup,e.unknownOrder,hex(e.sortKey) FROM library_browse_head h " +
        "JOIN library_browse_entry e ON e.browseId=h.browseId WHERE h.scopeKind='local_library' ORDER BY e.gameId")

    private suspend fun head(store: DurableStore) = rows(store, "SELECT scopeKind,indexId,revision FROM unified_library_head")
    private suspend fun build(store: DurableStore, id: String) = rows(store, "SELECT phase,activeSlot,afterGameId," +
        "buildRevision,outputRevision,gameCount,localCount,providerOnlyCount,providerKindCount FROM unified_library_build " +
        "WHERE indexId=?", id).single()
    private suspend fun buildCount(store: DurableStore) =
        rows(store, "SELECT COUNT(*) FROM unified_library_build").single()[0]!!.toLong()
    private suspend fun activeCandidate(store: DurableStore) = rows(store, "SELECT indexId,phase,activeSlot," +
        "buildRevision,gameCount FROM unified_library_build WHERE activeSlot IS NOT NULL").single()
    private suspend fun entries(store: DurableStore, id: String) = rows(store, "SELECT gameId,identityLinkRevision," +
        "origin,originBuildId,sourceGenerationId,sourceDocumentId,firstSeenMillis,providerKindCount,platformId," +
        "classification,unavailable,displayTitle,titleOrigin,normalizedTitle,alphaGroup,unknownOrder,hex(sortKey) " +
        "FROM unified_library_entry WHERE indexId=? ORDER BY gameId", id)
    private suspend fun kinds(store: DurableStore, id: String) =
        rows(store, "SELECT gameId,kind FROM unified_library_kind WHERE indexId=? ORDER BY gameId,kind", id)
    private suspend fun clock(store: DurableStore) =
        rows(store, "SELECT revision FROM unified_library_epoch").single()[0]!!.toLong()

    private suspend fun link(store: DurableStore, game: UUID): Long =
        rows(store, "SELECT linkRevision FROM game_identity WHERE gameId=?", game.toString()).single()[0]!!.toLong()
    private suspend fun birthMillis(store: DurableStore, game: UUID): String? =
        rows(store, "SELECT firstSeenMillis FROM game_library_birth WHERE gameId=?", game.toString()).singleOrNull()?.get(0)

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02X".format(it.toInt() and 255) }

    /** Controlled damage only in this disposable database; every exact trigger is restored before the publish. */
    private fun damage(fixture: LibraryScanFixture, table: String, sql: String) {
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
            val guards = db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND tbl_name=?").use {
                it.bindText(1, table)
                buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
            }
            db.execSQL("PRAGMA foreign_keys=OFF")
            try {
                guards.forEach { (name, _) -> db.execSQL("DROP TRIGGER \"$name\"") }
                db.execSQL(sql)
            } finally {
                // The live store may already have put a missing guard back (found October 15, 2026: "trigger ... already
                // exists"); the exact original replaces whatever stands there.
                guards.forEach { (name, definition) -> db.execSQL("DROP TRIGGER IF EXISTS \"$name\""); db.execSQL(definition) }
            }
        }
    }

    private suspend fun rows(store: DurableStore, sql: String, vararg args: String): List<List<String?>> =
        store.assetTransaction {
            usePrepared(sql) { s ->
                args.forEachIndexed { index, value -> s.bindText(index + 1, value) }
                buildList {
                    while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
                }
            }
        }

    /** Every source and user owner an output-only publication must leave alone; compared whole. */
    private suspend fun sources(store: DurableStore): List<List<List<String?>>> = listOf(
        rows(store, "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity ORDER BY gameId"),
        rows(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth ORDER BY gameId"),
        rows(store, "SELECT instanceId,gameItemId,gameId,bindingRevision FROM game_provider_library_binding " +
            "ORDER BY instanceId,gameItemId"),
        rows(store, "SELECT targetId,gameId,instanceId,itemId,observedLabel,hex(locator),locatorDigest," +
            "configurationRevision,observationRevision FROM game_provider_target ORDER BY targetId"),
        rows(store, "SELECT instanceId,kind,label,configurationRevision FROM game_provider_instance ORDER BY instanceId"),
        rows(store, "SELECT gameId,targetId,identityLinkRevision,choiceRevision FROM game_provider_preference ORDER BY gameId"),
        rows(store, "SELECT browseId,gameId FROM library_browse_entry ORDER BY browseId,gameId"),
        rows(store, "SELECT scopeKind,browseId,revision FROM library_browse_head ORDER BY scopeKind"),
        rows(store, "SELECT operationId,digest,epoch,revision,encodedBytes FROM operation_receipt ORDER BY operationId"),
        rows(store, USER_STATE),
    )

    private companion object {
        const val USER_STATE = "SELECT gameId,favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision," +
            "stateRevision FROM library_game_state ORDER BY gameId"
    }
}
