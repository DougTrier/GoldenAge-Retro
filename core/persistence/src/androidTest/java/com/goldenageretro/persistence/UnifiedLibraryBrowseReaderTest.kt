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
import androidx.room.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real disposable-store unified reader sessions (baseline 301): no view versus a genuine empty view; provider-only
 * cards with no fabricated ROM fields, unresolved or availability state; one shared UUID with its exact local fields;
 * canonical Favorite/Hide with explicit false and reset; exact retro-platform, provider-kind, unresolved and
 * collection selection; every current source/choice/collection/head/output/store change refusing an old
 * continuation while a later incomplete staging keeps the complete head readable for a new read; damaged output,
 * guards, birth, head and choices refusing whole, including rows the filter excludes; a removed local folder keeping
 * only its retained provider copy; close, cancellation, Busy and the beforeRead hook; and reads that change nothing.
 * Games and choices are written through the actual provider, scan, publication, choice and collection writers;
 * expectations come from known UUIDs and independent raw SQL, never from the reader or counts under review.
 * Synthetic sources only; no installed app, ROM, launch or availability claim. AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryBrowseReaderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun noViewIsDistinctFromAPublishedEmptyView() = withStore { f ->
        val store = f.store
        assertEquals(UnifiedLibraryBrowseRead.NoView, reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL))
        val indexId = publish(store)
        val page = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals(indexId, page.pin.head.indexId)
        assertEquals(UnifiedLibraryBrowseTotals(0, 0, 0), page.totals)
        assertTrue(page.cards.isEmpty()); assertNull(page.nextToken); assertTrue(page.letterFound)
        assertEquals(false, page.pin.updatePending)
    }

    @Test fun publicationVerificationRejectsASupersededHeadAfterTheSnapshot() = withStore { f ->
        val store = f.store
        providerGames(store, listOf("Verified title"))
        val oldHead = publish(store)
        val verified = reader(store).verifyPublished() as UnifiedLibraryBrowseRead.Page
        assertEquals(oldHead, verified.pin.head.indexId)
        assertEquals(1L, verified.totals.games)

        var laterHead: String? = null
        val displaced = reader(store).verifyPublished {
            laterHead = publish(store)
        }
        assertNotEquals(oldHead, laterHead)
        assertEquals(UnifiedLibraryBrowseRead.Changed, displaced)
        val current = reader(store).verifyPublished() as UnifiedLibraryBrowseRead.Page
        assertEquals(laterHead, current.pin.head.indexId)
    }

    @Test fun pinnedPublicationReaderAllowsAnIndependentWriter() = withStore { f ->
        val store = f.store
        providerGames(store, listOf("Pinned title"))
        val old = publish(store)
        coroutineScope {
            val pinned = CompletableDeferred<Unit>()
            val newer = CompletableDeferred<String>()
            val observing = async {
                store.libraryPublicationRead { _, live ->
                    assertEquals(old, UnifiedLibraryQueries.head(this)?.indexId)
                    pinned.complete(Unit)
                    val later = kotlinx.coroutines.withTimeout(15_000) { newer.await() }
                    assertNotEquals(old, later)
                    live()
                    assertEquals(old, UnifiedLibraryQueries.head(this)?.indexId)
                }
            }
            kotlinx.coroutines.withTimeout(15_000) { pinned.await() }
            newer.complete(kotlinx.coroutines.withTimeout(15_000) { publish(store) })
            observing.await()
        }
    }

    @Test fun providerOnlyCardsCarryNoFabricatedRomUnresolvedOrAvailability() = withStore { f ->
        val store = f.store
        val games = providerGames(store, listOf("Provider One", "Provider Two"))
        publish(store)
        val page = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals(UnifiedLibraryBrowseTotals(2, 0, 0), page.totals)
        assertEquals(games.map { it.toString() }.toSet(), page.cards.map { it.entry.gameId }.toSet())
        for (card in page.cards) {
            val game = UUID.fromString(card.entry.gameId)
            val entry = card.entry
            assertEquals("provider", entry.origin)
            assertNull(entry.originBuildId); assertNull(entry.sourceGenerationId); assertNull(entry.sourceDocumentId)
            assertNull("No retro platform is invented", entry.platformId)
            assertNull("No availability is invented", entry.unavailable)
            assertEquals("provider-library", entry.classification)
            assertEquals(link(store, game), entry.identityLinkRevision)
            assertEquals(birth(store, game), entry.firstSeenMillis)
            assertEquals(1L, entry.providerKindCount)
            assertEquals(listOf(GameProviderKind.ANDROID.wire), card.providerKinds)
            assertEquals(false, card.localShown)
            assertNull(card.favorite); assertNull(card.hidden)
            assertEquals(0L, card.favoriteRevision); assertEquals(0L, card.hiddenRevision)
        }
        for (scope in listOf(UnifiedLibraryChoiceScope.UNAVAILABLE, UnifiedLibraryChoiceScope.UNRESOLVED)) {
            val none = reader(store).begin(scope) as UnifiedLibraryBrowseRead.Page
            assertEquals("$scope", UnifiedLibraryBrowseTotals(0, 0, 0), none.totals)
            assertTrue("$scope", none.cards.isEmpty())
        }
        for (selector in listOf(UnifiedLibrarySelector.UnresolvedLocal,
            UnifiedLibrarySelector.RetroPlatform(GameProviderKind.ANDROID.wire))) {
            val none = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL, selector) as UnifiedLibraryBrowseRead.Page
            assertEquals("$selector", 0L, none.totals.games); assertTrue("$selector", none.cards.isEmpty())
        }
    }

    @Test fun sharedUuidAppearsOnceWithItsExactLocalFieldsAndProviderKind() = withStore { f ->
        f.roots(1); publishSource(f); publishBrowse(f)
        val store = f.store
        val local = UUID.fromString(rows(store, LOCAL_GAMES).single()[0])
        val source = UUID.randomUUID(); val configured = configure(store, source)
        write(store, ProviderAction.Observe(source, configured.revision, listOf(observation(local, link(store, local)))))
        val providerOnly = UUID.randomUUID()
        write(store, ProviderAction.Admit(source, configured.revision, providerOnly, "group-only", 0, 0,
            listOf(birthTarget("Provider Only"))), at = 2000)
        val indexId = publish(store)
        val page = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals("One canonical card per UUID", listOf(local.toString(), providerOnly.toString()).sorted(),
            page.cards.map { it.entry.gameId }.sorted())
        val shared = page.cards.single { it.entry.gameId == local.toString() }
        val browse = rows(store, "SELECT e.originBuildId,e.sourceGenerationId,e.sourceDocumentId,e.platformId," +
            "e.classification,e.unavailable,e.displayTitle FROM library_browse_head h JOIN library_browse_entry e " +
            "ON e.browseId=h.browseId WHERE h.scopeKind='local_library' AND e.gameId=?", local.toString()).single()
        assertEquals("local", shared.entry.origin)
        assertEquals(browse, listOf(shared.entry.originBuildId, shared.entry.sourceGenerationId,
            shared.entry.sourceDocumentId, shared.entry.platformId, shared.entry.classification,
            shared.entry.unavailable?.toString(), shared.entry.displayTitle))
        assertEquals(listOf(GameProviderKind.ANDROID.wire), shared.providerKinds)
        assertEquals(true, shared.localShown)

        val unresolved = rows(store, "SELECT gameId FROM unified_library_entry WHERE indexId=? AND origin='local' " +
            "AND platformId IS NULL ORDER BY gameId", indexId).map { it[0]!! }
        assertEquals(unresolved.size.toLong(), page.totals.unresolvedLocal)
        assertEquals(2L, page.totals.games)
        val kind = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL,
            UnifiedLibrarySelector.ProviderKind(GameProviderKind.ANDROID)) as UnifiedLibraryBrowseRead.Page
        assertEquals("A shared game is selected once by its provider kind",
            listOf(local.toString(), providerOnly.toString()).sorted(), kind.cards.map { it.entry.gameId }.sorted())
        assertEquals(2L, kind.totals.games)
        val moonlight = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL,
            UnifiedLibrarySelector.ProviderKind(GameProviderKind.MOONLIGHT)) as UnifiedLibraryBrowseRead.Page
        assertEquals(0L, moonlight.totals.games); assertTrue(moonlight.cards.isEmpty())
        val local0 = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL,
            UnifiedLibrarySelector.UnresolvedLocal) as UnifiedLibraryBrowseRead.Page
        assertEquals(unresolved, local0.cards.map { it.entry.gameId }.sorted())
        assertEquals(unresolved.size.toLong(), local0.totals.games)
    }

    @Test fun canonicalChoicesSelectOncePerUuidWithExplicitFalseAndReset() = withStore { f ->
        val store = f.store
        val (a, b, c, d, e) = providerGames(store, listOf("Game A", "Game B", "Game C", "Game D", "Game E"))
        publish(store)
        val aFavorite = choose(store, a, GameStateField.Favorite, 0, true)
        choose(store, b, GameStateField.Favorite, 0, true)
        val bHidden = choose(store, b, GameStateField.Hidden, 0, true)
        choose(store, c, GameStateField.Hidden, 0, true)
        val dFalse = choose(store, d, GameStateField.Favorite, 0, false)
        val eTrue = choose(store, e, GameStateField.Favorite, 0, true)
        val eReset = choose(store, e, GameStateField.Favorite, eTrue, null)
        val expected = mapOf(
            UnifiedLibraryChoiceScope.SOURCE_ALL to listOf(a, b, c, d, e),
            UnifiedLibraryChoiceScope.LIBRARY_VISIBLE to listOf(a, d, e),
            UnifiedLibraryChoiceScope.FAVORITES to listOf(a, b),
            UnifiedLibraryChoiceScope.FAVORITES_VISIBLE to listOf(a),
            UnifiedLibraryChoiceScope.HIDDEN to listOf(b, c),
            UnifiedLibraryChoiceScope.UNAVAILABLE to emptyList(),
            UnifiedLibraryChoiceScope.UNRESOLVED to emptyList(),
        )
        for ((scope, games) in expected) {
            val page = reader(store).begin(scope) as UnifiedLibraryBrowseRead.Page
            assertEquals("$scope", games.map { it.toString() }.sorted(), page.cards.map { it.entry.gameId }.sorted())
            assertEquals("$scope", UnifiedLibraryBrowseTotals(games.size.toLong(), 0, 0), page.totals)
            assertEquals("$scope", scope, page.scope)
        }
        val all = (reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page)
            .cards.associateBy { UUID.fromString(it.entry.gameId) }
        assertEquals(true, all.getValue(a).favorite); assertNull(all.getValue(a).hidden)
        assertEquals(aFavorite, all.getValue(a).favoriteRevision)
        assertEquals(true, all.getValue(b).hidden); assertEquals(bHidden, all.getValue(b).hiddenRevision)
        assertEquals("False is an explicit choice, not absence", false, all.getValue(d).favorite)
        assertEquals(dFalse, all.getValue(d).favoriteRevision)
        assertNull("A reset is no choice", all.getValue(e).favorite)
        assertEquals(eReset, all.getValue(e).favoriteRevision)
    }

    @Test fun retroPlatformProviderKindAndUnresolvedSelectorsStayDistinct() = withStore { f ->
        f.extraDescriptors = mapOf("Other.m3u" to f.data); f.roots(1)
        publishSource(f) {
            f.store.assetTransaction { execSQL("INSERT INTO platform VALUES ('psx',1)") }
            f.mapping(f.currentCandidates().first(), ManualMappingScope.ContentSet, "psx")
        }
        publishBrowse(f)
        val store = f.store
        val provider = providerGames(store, listOf("Provider Game")).single()
        val indexId = publish(store)
        suspend fun ids(sql: String) = rows(store, sql, indexId).map { it[0]!! }.sorted()
        val psx = ids("SELECT gameId FROM unified_library_entry WHERE indexId=? AND origin='local' AND platformId='psx'")
        assertEquals("Precondition: one mapped local game", 1, psx.size)
        val unresolved = ids("SELECT gameId FROM unified_library_entry WHERE indexId=? AND origin='local' AND " +
            "platformId IS NULL")
        val android = ids("SELECT gameId FROM unified_library_kind WHERE indexId=? AND kind='android-game'")
        val localEmulator = ids("SELECT gameId FROM unified_library_kind WHERE indexId=? AND kind='local-emulator'")
        val everything = ids("SELECT gameId FROM unified_library_entry WHERE indexId=?")
        assertEquals(listOf(provider.toString()), android)

        val cases = listOf(
            UnifiedLibrarySelector.All to everything,
            UnifiedLibrarySelector.RetroPlatform("psx") to psx,
            UnifiedLibrarySelector.RetroPlatform("snes") to emptyList(),
            UnifiedLibrarySelector.RetroPlatform(GameProviderKind.ANDROID.wire) to emptyList(),
            UnifiedLibrarySelector.ProviderKind(GameProviderKind.ANDROID) to android,
            UnifiedLibrarySelector.ProviderKind(GameProviderKind.LOCAL) to localEmulator,
            UnifiedLibrarySelector.UnresolvedLocal to unresolved,
        )
        for ((selector, expected) in cases) {
            val page = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL, selector) as UnifiedLibraryBrowseRead.Page
            assertEquals("$selector", expected, page.cards.map { it.entry.gameId }.sorted())
            assertEquals("$selector", expected.size.toLong(), page.totals.games)
            assertEquals("$selector", selector, page.selector)
        }
        val whole = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals(UnifiedLibraryBrowseTotals(everything.size.toLong(), 0, unresolved.size.toLong()), whole.totals)
        val platform = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL,
            UnifiedLibrarySelector.RetroPlatform("psx")) as UnifiedLibraryBrowseRead.Page
        assertEquals("psx", platform.cards.single().entry.platformId)
        assertEquals(UnifiedLibraryBrowseTotals(1, 0, 0), platform.totals)
    }

    @Test fun unavailableIsOnlyACurrentLocalFactAndProviderNullsNeverCount() = withStore { f ->
        f.roots(1); publishSource(f)
        f.omittedDocumentIds = setOf("root-0-bin"); publishSource(f); publishBrowse(f)
        val store = f.store
        val provider = providerGames(store, listOf("Provider Game")).single()
        val indexId = publish(store)
        val unavailable = rows(store, "SELECT gameId FROM unified_library_entry WHERE indexId=? AND origin='local' " +
            "AND unavailable=1", indexId).map { it[0]!! }
        assertEquals("Precondition: the omitted file left one unavailable local game", 1, unavailable.size)
        val page = reader(store).begin(UnifiedLibraryChoiceScope.UNAVAILABLE) as UnifiedLibraryBrowseRead.Page
        assertEquals(unavailable, page.cards.map { it.entry.gameId })
        assertEquals(1L, page.totals.games); assertEquals(1L, page.totals.unavailable)
        val all = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals(1L, all.totals.unavailable)
        assertNull(all.cards.single { it.entry.gameId == provider.toString() }.entry.unavailable)
        assertEquals(1L, all.cards.single { it.entry.gameId == unavailable.single() }.entry.unavailable)
    }

    @Test fun collectionScopesExactMembersAndAMissingCollectionRefuses() = withStore { f ->
        val store = f.store
        val (twinA, twinB, other) = providerGames(store, listOf("Twin", "Twin", "Other"))
        publish(store)
        val collection = UUID.randomUUID()
        assertTrue(collections(store).execute(collectionCommand(store, collection, CollectionAction.CREATE, 0,
            name = "Picks", position = 0)) is CollectionWrite.Durable)
        for (game in listOf(twinA, other)) assertTrue(collections(store).execute(collectionCommand(store, collection,
            CollectionAction.MEMBER, 0, game = game, present = true, link = link(store, game))) is CollectionWrite.Durable)
        val selector = LibraryCollectionSelector(collection)
        val page = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL, collection = selector)
            as UnifiedLibraryBrowseRead.Page
        assertEquals("Only exact members; an equal-title release stays out",
            listOf(twinA, other).map { it.toString() }.sorted(), page.cards.map { it.entry.gameId }.sorted())
        assertEquals(UnifiedLibraryBrowseTotals(2, 0, 0), page.totals)
        assertEquals(collection, page.pin.collection?.collectionId)
        val letter = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL, letter = "T", collection = selector)
            as UnifiedLibraryBrowseRead.Page
        assertTrue(letter.letterFound)
        assertEquals(listOf(twinA.toString()), letter.cards.map { it.entry.gameId })
        assertTrue(letter.cards.none { it.entry.gameId == twinB.toString() })
        assertEquals("A missing collection is a refusal, never an empty page", UnifiedLibraryBrowseRead.Changed,
            reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL,
                collection = LibraryCollectionSelector(UUID.randomUUID())))
    }

    @Test fun everyCurrentChangeBetweenPagesRefusesTheOldContinuation() = runBlocking {
        val changes: List<Pair<String, suspend (LibraryScanFixture, List<UUID>) -> Unit>> = listOf(
            "choice" to { f, games -> choose(f.store, games.first(), GameStateField.Hidden, 0, true) },
            "source" to { f, _ -> configure(f.store, UUID.randomUUID()) },
            "head" to { f, _ -> publish(f.store) },
            "store epoch" to { f, _ -> damage(f, "store_meta", "UPDATE store_meta SET epoch=epoch+1 WHERE id=1") },
        )
        val expected = mapOf("choice" to UnifiedLibraryBrowseRead.Changed, "source" to UnifiedLibraryBrowseRead.Changed,
            "head" to UnifiedLibraryBrowseRead.Changed, "store epoch" to UnifiedLibraryBrowseRead.StoreChanged)
        for ((label, change) in changes) withLibraryScanFixture { f ->
            val games = providerGames(f.store, List(49) { "Game %02d".format(it) })
            val oldHead = publish(f.store)
            val reader = reader(f.store)
            val first = reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
            val token = requireNotNull(first.nextToken)
            change(f, games)
            assertEquals(label, expected.getValue(label), reader.next(token))
            assertEquals("$label ends the session", UnifiedLibraryBrowseRead.Closed, reader.next(token))
            if (label == "head") {
                val current = reader(f.store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
                assertNotEquals(oldHead, current.pin.head.indexId)
            }
        }
    }

    @Test fun collectionChangeBetweenPagesRefusesTheOldContinuation() = withStore { f ->
        val store = f.store
        val games = providerGames(store, List(49) { "Member %02d".format(it) })
        publish(store)
        val collection = UUID.randomUUID()
        val created = collections(store).execute(collectionCommand(store, collection, CollectionAction.CREATE, 0,
            name = "All Members", position = 0)) as CollectionWrite.Durable
        for (game in games) assertTrue(collections(store).execute(collectionCommand(store, collection,
            CollectionAction.MEMBER, 0, game = game, present = true, link = link(store, game))) is CollectionWrite.Durable)
        val reader = reader(store)
        val first = reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL, collection = LibraryCollectionSelector(collection))
            as UnifiedLibraryBrowseRead.Page
        assertEquals(48, first.cards.size); assertEquals(49L, first.totals.games)
        val renamed = collections(store).execute(collectionCommand(store, collection, CollectionAction.NAME,
            created.revision, name = "Renamed"))
        assertTrue("$renamed", renamed is CollectionWrite.Durable)
        assertEquals(UnifiedLibraryBrowseRead.Changed, reader.next(requireNotNull(first.nextToken)))
    }

    @Test fun laterIncompleteStagingKeepsTheCompleteHeadForANewReadOnly() = withStore { f ->
        val store = f.store
        val games = providerGames(store, List(49) { "Staged %02d".format(it) })
        val head = publish(store)
        val old = reader(store)
        val first = old.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals(UnifiedLibraryPublication.SourceChanged, UnifiedLibraryPublicationProgress.forStore(store, "en-US") {
            if (it == 1) configure(store, UUID.randomUUID())
        }.publish())
        assertEquals("Precondition: a staged candidate exists", 1, rows(store,
            "SELECT indexId FROM unified_library_build WHERE activeSlot IS NOT NULL").size)
        assertEquals(listOf(listOf(head)), rows(store, "SELECT indexId FROM unified_library_head"))
        assertEquals(UnifiedLibraryBrowseRead.Changed, old.next(requireNotNull(first.nextToken)))

        val fresh = reader(store)
        val pages = drain(fresh, fresh.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page)
        assertEquals(head, pages.first().pin.head.indexId)
        assertEquals(true, pages.first().pin.updatePending)
        assertEquals(UnifiedLibraryBrowseTotals(49, 0, 0), pages.first().totals)
        assertEquals(games.map { it.toString() }.sorted(), pages.flatMap { p -> p.cards.map { it.entry.gameId } }.sorted())
        assertTrue("No staged-only row leaks", pages.flatMap { it.cards }.all { it.entry.indexId == head })
    }

    @Test fun damagedOutputGuardsBirthHeadAndChoicesRefuseWholeEvenWhenFilteredOut() = runBlocking {
        val cases: List<Pair<String, suspend (LibraryScanFixture, UUID) -> Unit>> = listOf(
            "altered title key" to { f, _ -> damage(f, "unified_library_entry", "UPDATE unified_library_entry SET sortKey=X'0102'") },
            "missing kind row" to { f, a -> damage(f, "unified_library_kind", "DELETE FROM unified_library_kind WHERE gameId='$a'") },
            "missing provider birth" to { f, a -> damage(f, "game_library_birth", "DELETE FROM game_library_birth WHERE gameId='$a'") },
            "broken provider guard" to { f, _ -> dropTrigger(f, "SELECT name FROM sqlite_master WHERE type='trigger' AND " +
                "name GLOB 'provider_library_guard_*' ORDER BY name LIMIT 1") },
            "broken output clock" to { f, _ -> dropTrigger(f, "SELECT name FROM sqlite_master WHERE type='trigger' AND " +
                "name GLOB 'unified_library_clock_*' ORDER BY name LIMIT 1") },
            "output ahead of clock" to { f, _ -> damage(f, "unified_library_build", "UPDATE unified_library_build SET " +
                "outputRevision=(SELECT revision+1 FROM unified_library_epoch WHERE id=1) WHERE phase='published'") },
            "head without build" to { f, _ -> damage(f, "unified_library_head",
                "UPDATE unified_library_head SET indexId='${UUID.randomUUID()}'") },
            "excluded entry typing" to { f, a -> damage(f, "unified_library_entry",
                "UPDATE unified_library_entry SET identityLinkRevision='broken' WHERE gameId='$a'") },
            "excluded hidden choice" to { f, a ->
                choose(f.store, a, GameStateField.Hidden, 0, true)
                damage(f, "library_game_state", "UPDATE library_game_state SET favorite=7 WHERE gameId='$a'")
            },
        )
        for ((label, damageIt) in cases) withLibraryScanFixture { f ->
            val (a, _) = providerGames(f.store, listOf("Alpha", "Beta"))
            publish(f.store)
            damageIt(f, a)
            val reader = reader(f.store)
            assertEquals(label, UnifiedLibraryBrowseRead.InvalidView, reader.begin(UnifiedLibraryChoiceScope.LIBRARY_VISIBLE))
            assertEquals("$label ends the session", UnifiedLibraryBrowseRead.Closed, reader.next(UUID.randomUUID()))
        }
    }

    @Test fun aWellTypedWrongSortKeyOnAnUnmatchedVisibleGameRefusesTheView() = withStore { f ->
        val (wanted, other) = providerGames(f.store, listOf("Alpha", "Zebra"))
        publish(f.store)
        val scope = UnifiedLibraryChoiceScope.LIBRARY_VISIBLE
        val first = reader(f.store).begin(scope) as UnifiedLibraryBrowseRead.Page
        val games = first.cards.map { SearchGame(it.entry.gameId, it.entry.displayTitle.orEmpty(), "") }
        val query = SearchInterpreter.parse("Alpha", games.map(SearchGame::title))
        assertEquals(listOf(wanted.toString()), SearchMatcher.all(query, games).map { it.game.gameId })

        damage(f, "unified_library_entry", "UPDATE unified_library_entry SET sortKey=X'0102' WHERE gameId='$other'")
        val typeCheckedCount = f.store.assetTransaction { meta ->
            val pin = checkNotNull(UnifiedLibraryViewAuthority.read(this, meta, LibraryBrowseTitles("en-US"), null))
            UnifiedLibraryBrowseCounts.read(this, pin, scope, UnifiedLibrarySelector.All, null) {}.games
        }
        assertEquals("type/shape counts cannot detect this exact collation error", 2L, typeCheckedCount)
        assertEquals(UnifiedLibraryBrowseRead.InvalidView, reader(f.store).begin(scope))
    }

    @Test fun removedLocalFolderKeepsOnlyItsRetainedProviderCopy() = withStore { f ->
        f.extraOrdinaryDocuments = 1; f.roots(1); publishSource(f); publishBrowse(f)
        val store = f.store
        val ids = rows(store, LOCAL_GAMES).map { UUID.fromString(it[0]) }
        assertEquals(2, ids.size)
        val kept = ids.first(); val localOnly = ids.last()
        val source = UUID.randomUUID(); val configured = configure(store, source)
        write(store, ProviderAction.Observe(source, configured.revision, listOf(observation(kept, link(store, kept)))))
        val head = publish(store)
        val before = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals(listOf(kept, localOnly).map { it.toString() }.sorted(), before.cards.map { it.entry.gameId }.sorted())

        assertTrue(selection(f).remove(rootId(f, "root-0")))
        val page = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals("The complete head stays pinned", head, page.pin.head.indexId)
        val card = page.cards.single()
        assertEquals("Only the retained game remains, as the same UUID", kept.toString(), card.entry.gameId)
        assertEquals("The historical local presentation is kept, not rewritten", "local", card.entry.origin)
        assertEquals(false, card.localShown)
        assertEquals(listOf(GameProviderKind.ANDROID.wire), card.providerKinds)
        assertEquals("A removed folder's game is neither unresolved nor unavailable", UnifiedLibraryBrowseTotals(1, 0, 0),
            page.totals)
        val unresolved = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL,
            UnifiedLibrarySelector.UnresolvedLocal) as UnifiedLibraryBrowseRead.Page
        assertTrue(unresolved.cards.isEmpty()); assertEquals(0L, unresolved.totals.games)

        publish(store)
        val republished = reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertEquals(kept.toString(), republished.cards.single().entry.gameId)
        assertEquals("provider", republished.cards.single().entry.origin)
    }

    @Test fun fixedSearchSeedMatchesStrictPagesWhenHiddenAndRemovedGamesShareProviderTargets() = withStore { f ->
        val size = UnifiedLibraryBrowseReader.PAGE_SIZE
        f.extraOrdinaryDocuments = size + 1
        f.roots(1)
        publishSource(f)
        publishBrowse(f)
        val store = f.store
        val local = rows(store, "SELECT gameId FROM library_browse_entry ORDER BY unknownOrder,sortKey,gameId")
            .map { UUID.fromString(it[0]) }
        assertEquals(size + 2, local.size)
        val hidden = local.first()
        val retained = local.last()
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        write(store, ProviderAction.Observe(source, configured.revision,
            listOf(observation(hidden, link(store, hidden)), observation(retained, link(store, retained)))))
        val provider = UUID.randomUUID()
        write(store, ProviderAction.Admit(source, configured.revision, provider, "group-only", 0, 0,
            listOf(birthTarget("Provider Only"))), at = 2000)
        publish(store)
        choose(store, hidden, GameStateField.Hidden, 0, true)
        val favoriteRevision = choose(store, retained, GameStateField.Favorite, 0, true)
        val first = reader(store).begin() as UnifiedLibraryBrowseRead.Page
        val pages = matchingSeeds(store, first)
        assertEquals(listOf(size, 2), pages.map { it.cards.size })
        val cards = pages.flatMap { it.cards }
        assertEquals((local.drop(1) + provider).toSet(), cards.map { UUID.fromString(it.entry.gameId) }.toSet())
        val shared = pages.last().cards.single { it.entry.gameId == retained.toString() }
        assertTrue(shared.localShown)
        assertEquals(listOf(GameProviderKind.ANDROID.wire), shared.providerKinds)
        assertEquals(favoriteRevision, shared.favoriteRevision)
        assertNull(cards.single { it.entry.gameId == provider.toString() }.effectiveUnavailable)

        assertTrue(selection(f).remove(rootId(f, "root-0")))
        assertEquals(false, seed(store, first, fixed = true) { error("Emitted a stale folder selection") })
        val removed = reader(store).begin() as UnifiedLibraryBrowseRead.Page
        assertEquals(first.pin.head, removed.pin.head)
        assertEquals(UnifiedLibraryBrowseTotals(2, 0, 0), removed.totals)
        val kept = matchingSeeds(store, removed).single().cards
        assertEquals(setOf(retained, provider), kept.map { UUID.fromString(it.entry.gameId) }.toSet())
        assertTrue(kept.none { it.localShown })
        assertEquals("local", kept.single { it.entry.gameId == retained.toString() }.entry.origin)

        publish(store)
        val current = reader(store).begin() as UnifiedLibraryBrowseRead.Page
        assertEquals(removed.totals, current.totals)
        assertEquals(false, seed(store, removed, fixed = true) { error("Emitted the previous head") })
        val republished = matchingSeeds(store, current).single().cards
        assertEquals(setOf(retained, provider), republished.map { UUID.fromString(it.entry.gameId) }.toSet())
        assertTrue(republished.all { it.entry.origin == "provider" && it.effectiveUnavailable == null })
    }

    @Test fun fixedSearchSeedRejectsReobservedPinAndCorruptTargetEvenWhenShownLocally() = withStore { f ->
        f.roots(1)
        publishSource(f)
        publishBrowse(f)
        val store = f.store
        val local = UUID.fromString(rows(store, LOCAL_GAMES).single()[0])
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val target = observation(local, link(store, local))
        val observed = write(store, ProviderAction.Observe(source, configured.revision, listOf(target)))
        publish(store)
        val old = reader(store).begin() as UnifiedLibraryBrowseRead.Page
        val changed = target.copy(observedLabel = "Updated", expectedObservationRevision = observed.revision)
        write(store, ProviderAction.Observe(source, configured.revision, listOf(changed)))
        val first = reader(store).begin() as UnifiedLibraryBrowseRead.Page
        assertEquals(old.pin.head, first.pin.head)
        assertEquals(old.totals, first.totals)
        assertEquals(false, seed(store, old, fixed = true) { error("Emitted a stale target") })
        assertTrue(matchingSeeds(store, first).single().cards.single().localShown)

        // Keep the pin and target count identical. Existence alone cannot validate a retained target.
        for ((change, reason) in listOf(
            "locatorDigest='${"0".repeat(64)}'" to "Corrupt locatorDigest mismatch",
            // The provider reader projects a wrong-length digest as SQL NULL.
            "locatorDigest='short'" to "Corrupt types or bounds in game_provider_target",
        )) {
            damage(f, "game_provider_target",
                "UPDATE game_provider_target SET $change WHERE targetId='${target.targetId}'")
            for (fixed in listOf(false, true)) {
                try {
                    seed(store, first, fixed) { throw AssertionError("Emitted a damaged target, fixed=$fixed") }
                    throw AssertionError("Skipped target validation, fixed=$fixed")
                } catch (failure: IllegalStateException) {
                    assertEquals(reason, failure.message)
                }
            }
        }
    }

    @Test fun beforeReadHookPrecedesThePinInsideTheTransaction() = withStore { f ->
        val store = f.store
        val (a, b) = providerGames(store, listOf("Alpha", "Beta"))
        publish(store)
        val reader = UnifiedLibraryBrowseReader.forTesting(store, "en-US") {
            choose(store, a, GameStateField.Hidden, 0, true)
        }
        val page = reader.begin(UnifiedLibraryChoiceScope.LIBRARY_VISIBLE) as UnifiedLibraryBrowseRead.Page
        assertEquals(listOf(b.toString()), page.cards.map { it.entry.gameId })
        assertEquals(UnifiedLibraryBrowseTotals(1, 0, 0), page.totals)
    }

    @Test fun closeAndCancellationEndTheSessionButNeverTheSharedStore() = withStore { f ->
        val store = f.store
        val games = providerGames(store, List(49) { "Game %02d".format(it) })
        publish(store)
        lateinit var closing: UnifiedLibraryBrowseReader
        closing = UnifiedLibraryBrowseReader.forTesting(store, "en-US") { closing.close() }
        assertEquals(UnifiedLibraryBrowseRead.Cancelled, closing.begin(UnifiedLibraryChoiceScope.SOURCE_ALL))
        assertEquals(UnifiedLibraryBrowseRead.Closed, closing.begin(UnifiedLibraryChoiceScope.SOURCE_ALL))

        var scope: CoroutineScope? = null
        val cancelling = UnifiedLibraryBrowseReader.forTesting(store, "en-US") { requireNotNull(scope).cancel() }
        var result: UnifiedLibraryBrowseRead? = null
        try {
            coroutineScope { scope = this; result = cancelling.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) }
        } catch (_: CancellationException) {}
        assertEquals(UnifiedLibraryBrowseRead.Cancelled, result)
        assertEquals(UnifiedLibraryBrowseRead.Closed, cancelling.next(UUID.randomUUID()))

        val between = reader(store)
        val first = between.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        between.close()
        assertEquals(UnifiedLibraryBrowseRead.Closed, between.next(requireNotNull(first.nextToken)))
        val fresh = reader(store)
        val again = drain(fresh, fresh.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page)
        assertEquals("The shared store still serves new sessions", games.size,
            again.sumOf { it.cards.size })
    }

    @Test fun aRunningReadMakesOverlappingCallsBusyWithoutSpendingTheSession() = withStore { f ->
        val store = f.store
        val games = providerGames(store, List(49) { "Game %02d".format(it) })
        publish(store)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val reader = UnifiedLibraryBrowseReader.forTesting(store, "en-US") { entered.complete(Unit); release.await() }
        val first = coroutineScope {
            val running = async { reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) }
            entered.await()
            assertEquals(UnifiedLibraryBrowseRead.Busy, reader.next(UUID.randomUUID()))
            assertEquals(UnifiedLibraryBrowseRead.Busy, reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL))
            release.complete(Unit)
            running.await()
        } as UnifiedLibraryBrowseRead.Page
        assertEquals(48, first.cards.size)
        val last = reader.next(requireNotNull(first.nextToken)) as UnifiedLibraryBrowseRead.Page
        assertEquals(games.map { it.toString() }.sorted(),
            (first.cards + last.cards).map { it.entry.gameId }.sorted())
    }

    @Test fun localeAndStoreGenerationChangesRefuseByName() = withStore { f ->
        val store = f.store
        providerGames(store, listOf("Alpha"))
        publish(store)
        assertEquals(UnifiedLibraryBrowseRead.LocaleChanged,
            UnifiedLibraryBrowseReader.forStore(store, "ja-JP").begin(UnifiedLibraryChoiceScope.SOURCE_ALL))
        val reader = reader(store)
        damage(f, "store_meta", "UPDATE store_meta SET generation='${UUID.randomUUID()}' WHERE id=1")
        assertEquals(UnifiedLibraryBrowseRead.StoreChanged, reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL))
    }

    @Test fun readsRefusalsAndSeeksChangeNothing() = withStore { f ->
        val store = f.store
        val games = providerGames(store, List(60) { "Game %02d".format(it) })
        publish(store)
        choose(store, games[0], GameStateField.Favorite, 0, true)
        choose(store, games[1], GameStateField.Hidden, 0, true)
        val collection = UUID.randomUUID()
        assertTrue(collections(store).execute(collectionCommand(store, collection, CollectionAction.CREATE, 0,
            name = "Kept", position = 0)) is CollectionWrite.Durable)
        assertTrue(collections(store).execute(collectionCommand(store, collection, CollectionAction.MEMBER, 0,
            game = games[2], present = true, link = link(store, games[2]))) is CollectionWrite.Durable)
        val before = everything(store)

        val reader = reader(store)
        val pages = drain(reader, reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page)
        assertEquals(60, pages.sumOf { it.cards.size })
        assertEquals(UnifiedLibraryBrowseRead.Changed, reader(store).next(UUID.randomUUID()))
        reader(store).begin(UnifiedLibraryChoiceScope.FAVORITES, letter = "G")
        reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL, letter = "Q")
        reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL, collection = LibraryCollectionSelector(collection))
        reader(store).begin(UnifiedLibraryChoiceScope.SOURCE_ALL,
            collection = LibraryCollectionSelector(UUID.randomUUID()))
        assertEquals("Reads write, repair and publish nothing", before, everything(store))
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }

    private suspend fun reader(store: DurableStore) = UnifiedLibraryBrowseReader.forStore(store, "en-US")

    private suspend fun seed(store: DurableStore, first: UnifiedLibraryBrowseRead.Page, fixed: Boolean,
        accept: (UnifiedLibraryBrowseRead.Page) -> Unit): Boolean {
        val reader = UnifiedLibraryBrowseReader.forStore(store, "en-US", effectiveStamp(store))
        return try {
            reader.searchSeed(first.pin, first.totals, shareSource = fixed, setBased = fixed,
                proveNoTargets = false, accept = accept)
        } finally { reader.close() }
    }

    private suspend fun matchingSeeds(store: DurableStore, first: UnifiedLibraryBrowseRead.Page):
        List<UnifiedLibraryBrowseRead.Page> {
        val strict = mutableListOf<UnifiedLibraryBrowseRead.Page>()
        val fixed = mutableListOf<UnifiedLibraryBrowseRead.Page>()
        assertTrue(seed(store, first, fixed = false) { strict += it })
        assertTrue(seed(store, first, fixed = true) { fixed += it })
        assertEquals(strict.size, fixed.size)
        for ((expected, actual) in strict.zip(fixed)) {
            assertEquals(expected.copy(cards = emptyList(), nextToken = null), actual.copy(cards = emptyList()))
            assertEquals(expected.cards.size, actual.cards.size)
            assertEquals(actual.cards.map { UUID.fromString(it.entry.gameId) }.toSet(),
                checkNotNull(actual.effectiveGenres).keys)
            for ((a, b) in expected.cards.zip(actual.cards)) {
                // Compare the serialized collation key by value, then every remaining card field.
                assertEquals(a.entry.sortKey?.toList(), b.entry.sortKey?.toList())
                assertEquals(a, b.copy(entry = b.entry.copy(sortKey = a.entry.sortKey)))
            }
        }
        return fixed
    }

    private suspend fun drain(reader: UnifiedLibraryBrowseReader,
        first: UnifiedLibraryBrowseRead.Page): List<UnifiedLibraryBrowseRead.Page> {
        val pages = mutableListOf(first)
        var token = first.nextToken
        while (token != null) {
            val next = reader.next(token)
            assertTrue("$next", next is UnifiedLibraryBrowseRead.Page)
            pages += next as UnifiedLibraryBrowseRead.Page
            token = next.nextToken
        }
        return pages
    }

    private suspend fun publish(store: DurableStore): String {
        val published = UnifiedLibraryPublicationProgress.forStore(store, "en-US").publish()
        assertTrue("$published", published is UnifiedLibraryPublication.Published)
        return (published as UnifiedLibraryPublication.Published).indexId.toString()
    }

    /** One choice through the actual store writer; returns its durable field revision. */
    private suspend fun choose(store: DurableStore, game: UUID, field: GameStateField, expected: Long,
        value: Boolean?): Long {
        val snapshot = store.snapshot()
        val result = store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
            field, link(store, game), expected, value))
        assertTrue("$result", result is GameStateWrite.Durable)
        return (result as GameStateWrite.Durable).revision
    }

    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = store.assetTransaction { it }
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }

    private suspend fun configure(store: DurableStore, source: UUID): ProviderWrite.Durable = write(store,
        ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android profile"), 0))

    private fun birthTarget(label: String): ProviderBirthTarget {
        val target = UUID.randomUUID()
        return ProviderBirthTarget(target, "item-$target", label, AndroidGameLocator("games.sample", "games.sample.Main", 0), 0)
    }

    private fun observation(game: UUID, link: Long): ProviderObservation {
        val target = UUID.randomUUID()
        return ProviderObservation(target, game, link, "item-$target", "Local title",
            AndroidGameLocator("games.local", "games.local.Main", 0), 0)
    }

    /** Provider-born games through the actual provider command writer, one source and one group per game. */
    private suspend fun providerGames(store: DurableStore, labels: List<String>): List<UUID> {
        val source = UUID.randomUUID(); val configured = configure(store, source)
        return labels.mapIndexed { index, label ->
            UUID.randomUUID().also { game ->
                write(store, ProviderAction.Admit(source, configured.revision, game, "group-$index", 0, 0,
                    listOf(birthTarget(label))), at = 1000L + index)
            }
        }
    }

    private fun collections(store: DurableStore) = LibraryCollections.forTesting(store)

    private suspend fun collectionCommand(store: DurableStore, id: UUID, action: CollectionAction, expected: Long,
        name: String? = null, position: Long? = null, game: UUID? = null, present: Boolean? = null,
        link: Long? = null): CollectionCommand {
        val snapshot = store.snapshot()
        return CollectionCommand(snapshot.generation, snapshot.epoch, UUID.randomUUID(), id, action, expected, 7_000,
            name, position, null, game, link, present)
    }

    /** The actual source publication, as LibraryBrowseReaderTest uses it, with its optional pre-preparation step. */
    private suspend fun publishSource(f: LibraryScanFixture, beforePreparation: suspend () -> Unit = {}) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished, f.controller(preparation = {
            beforePreparation(); LibraryPreparationCoordinator.forStore(f.store, verifier)
        }).scanGames())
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

    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }

    private class FolderProvider : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) =
            parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = emptyList<Pair<String, String>>()
    }

    private class FolderGrants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { persisted -= uri }
    }

    /** The actual folder selection boundary, as UnifiedLibraryPublicationProgressTest removes a folder. */
    private fun selection(f: LibraryScanFixture) = LibraryFolderSelection.forTesting(
        FolderGrants(), StoreLibraryFolderRoots(f.store), LibraryFolderScopes(f.store, FolderProvider())) { "personal" }

    private suspend fun rootId(f: LibraryScanFixture, tree: String) = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
    }

    private suspend fun link(store: DurableStore, game: UUID): Long =
        rows(store, "SELECT linkRevision FROM game_identity WHERE gameId=?", game.toString()).single()[0]!!.toLong()

    private suspend fun birth(store: DurableStore, game: UUID): Long? =
        rows(store, "SELECT firstSeenMillis FROM game_library_birth WHERE gameId=?", game.toString())
            .singleOrNull()?.get(0)?.toLong()

    /** Every owner a read could touch, compared whole: metadata, clocks, output, identity, choices and collections. */
    private suspend fun everything(store: DurableStore): List<List<List<String?>>> = listOf(
        rows(store, "SELECT generation,revision,epoch,retiredThrough,receiptCount,receiptBytes FROM store_meta"),
        rows(store, "SELECT revision FROM unified_library_epoch"),
        rows(store, "SELECT revision FROM library_game_state_epoch"),
        rows(store, "SELECT scopeKind,indexId,revision FROM unified_library_head"),
        rows(store, "SELECT indexId,phase,activeSlot,buildRevision,outputRevision,gameCount FROM unified_library_build " +
            "ORDER BY indexId"),
        rows(store, "SELECT indexId,gameId,identityLinkRevision,origin,hex(sortKey) FROM unified_library_entry " +
            "ORDER BY indexId,gameId"),
        rows(store, "SELECT indexId,gameId,kind FROM unified_library_kind ORDER BY indexId,gameId,kind"),
        rows(store, "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity ORDER BY gameId"),
        rows(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth ORDER BY gameId"),
        rows(store, "SELECT gameId,favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision,stateRevision " +
            "FROM library_game_state ORDER BY gameId"),
        rows(store, "SELECT collectionId,gameId,identityLinkRevision,present,revision FROM library_collection_member " +
            "ORDER BY collectionId,gameId"),
        rows(store, "SELECT targetId,gameId,observationRevision FROM game_provider_target ORDER BY targetId"),
        rows(store, "SELECT operationId,digest,revision FROM operation_receipt ORDER BY operationId"),
    )

    /** Controlled damage only in this disposable database; every exact trigger is restored before the read. */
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

    /** A guard deliberately left broken: the read must refuse rather than trust the unguarded owner. */
    private suspend fun dropTrigger(fixture: LibraryScanFixture, select: String) {
        val name = rows(fixture.store, select).single()[0]!!
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
            db.execSQL("DROP TRIGGER \"$name\"")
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

    private companion object {
        const val LOCAL_GAMES = "SELECT e.gameId FROM library_browse_head h JOIN library_browse_entry e " +
            "ON e.browseId=h.browseId WHERE h.scopeKind='local_library' ORDER BY e.gameId"
    }
}
