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
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-08.
/**
 * Real disposable-store unified title paging and alphabet seek (baseline 301): at least 100 equal-title distinct
 * UUIDs cross the 48/49 boundaries in exact binary UUID order; 48, 49, 96 and 97 games page exactly with the
 * lookahead returned on the next page rather than skipped; literal collation-key bytes order unsigned with UUID ties
 * and unknown titles last; letter seek finds a group beyond the first loaded page over the whole selected scope and an
 * absent letter is a truthful empty page; the private single-use token refuses replay, a wrong token and another
 * reader. Games are born through the actual provider command writer or the actual scan/projection/browse
 * publishers; every expected order is computed from raw SQL (`hex(sortKey)`, `alphaGroup`, known UUIDs), never from
 * the reader under review. Synthetic sources only; no ROM, availability or launch claim. AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryBrowsePagingTest {
    @Test fun hundredEqualTitleReleasesPageInExactUuidOrderAcrossBothBoundaries() = withStore { f ->
        val store = f.store
        val games = providerGames(store, List(100) { "Same Title" })
        val indexId = publish(store)
        assertEquals("Precondition: one shared title key", 1,
            rows(store, "SELECT DISTINCT unknownOrder,hex(sortKey) FROM unified_library_entry WHERE indexId=?",
                indexId).size)
        val expected = games.map { it.toString() }.sorted()
        assertEquals("Independent raw-SQL order is the binary UUID tie break", expected, expectedOrder(store, indexId))

        val reader = UnifiedLibraryBrowseReader.forStore(store, "en-US")
        val first = reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        val pages = drain(reader, first)
        assertEquals(listOf(48, 48, 4), pages.map { it.cards.size })
        assertEquals(listOf(true, true, false), pages.map { it.nextToken != null })
        assertEquals(expected, pages.flatMap { page -> page.cards.map { it.entry.gameId } })
        assertEquals("Equal labels are never merged", 100, pages.sumOf { it.cards.size })
        for (page in pages) {
            assertEquals(first.pin, page.pin)
            assertEquals(UnifiedLibraryBrowseTotals(100, 0, 0), page.totals)
            assertTrue(page.letterFound)
            assertTrue(page.cards.all { it.entry.displayTitle == "Same Title" && it.entry.indexId == indexId })
        }
        assertEquals(UnifiedLibraryBrowseRead.Closed, reader.next(requireNotNull(pages[1].nextToken)))
    }

    @Test fun fortyEightFortyNineNinetySixAndNinetySevenGamesPageAtExactBoundaries() = runBlocking {
        val shapes = mapOf(48 to listOf(48), 49 to listOf(48, 1), 96 to listOf(48, 48), 97 to listOf(48, 48, 1))
        for ((count, sizes) in shapes) withLibraryScanFixture { f ->
            val store = f.store
            providerGames(store, List(count) { "Boundary %03d".format(it) })
            val indexId = publish(store)
            val expected = expectedOrder(store, indexId)
            assertEquals(count, expected.size)
            val reader = UnifiedLibraryBrowseReader.forStore(store, "en-US")
            val pages = drain(reader, reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page)
            assertEquals("$count games", sizes, pages.map { it.cards.size })
            assertNull("$count games: the final page has no token", pages.last().nextToken)
            assertEquals("$count games: the lookahead row opens the next page, never skipped or repeated",
                expected, pages.flatMap { page -> page.cards.map { it.entry.gameId } })
            assertEquals(UnifiedLibraryBrowseTotals(count.toLong(), 0, 0), pages.last().totals)
        }
    }

    @Test fun literalCollationBytesOrderUnsignedWithUuidTiesAcrossPages() = withStore { f ->
        val store = f.store
        val labels = listOf("alpha", "Alpha", "ALPHA", "Ångström", "Zeta", "zeta", "Émile", "日本語", "中文", "Ωmega",
            "Ñandú", "Œuvre", "123", "9 lives", "#hash", "~tilde", "Tie", "Tie", "Tie") +
            List(50) { "Filler %02d".format(it) }
        providerGames(store, labels)
        val indexId = publish(store)
        val raw = rows(store, "SELECT gameId,unknownOrder,hex(sortKey) FROM unified_library_entry WHERE indexId=?",
            indexId)
        val expected = expectedOrder(store, indexId)
        val signed = raw.sortedWith(Comparator { a, b ->
            val left = bytes(a[2]!!); val right = bytes(b[2]!!)
            for (i in 0 until minOf(left.size, right.size)) if (left[i] != right[i]) return@Comparator left[i] - right[i]
            if (left.size != right.size) left.size - right.size else a[0]!!.compareTo(b[0]!!)
        }).map { it[0]!! }
        assertTrue("Precondition: some key byte is at least 0x80",
            raw.any { row -> bytes(row[2]!!).any { it < 0 } })
        assertNotEquals("Precondition: signed byte order would differ, so this case discriminates", signed, expected)

        val reader = UnifiedLibraryBrowseReader.forStore(store, "en-US")
        val pages = drain(reader, reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page)
        assertEquals(listOf(48, labels.size - 48), pages.map { it.cards.size })
        assertEquals(expected, pages.flatMap { page -> page.cards.map { it.entry.gameId } })
        val ties = pages.flatMap { it.cards }.filter { it.entry.displayTitle == "Tie" }.map { it.entry.gameId }
        assertEquals("Equal keys tie on the binary UUID", ties.sorted(), ties)
        assertEquals(3, ties.size)
    }

    @Test fun unknownTitlesSortLastAfterEveryKnownSourceLabel() = withStore { f ->
        f.entryDisplayName = ""; f.roots(1); publishSource(f); publishBrowse(f)
        val store = f.store
        providerGames(store, listOf("Zzz Last Known", "Aaa First Known"))
        val indexId = publish(store)
        val raw = rows(store, "SELECT gameId,titleOrigin FROM unified_library_entry WHERE indexId=? AND unknownOrder=1",
            indexId)
        assertTrue("Precondition: the empty local label published as an unknown title", raw.isNotEmpty())
        assertTrue(raw.all { it[1] == "unknown" })
        val expected = expectedOrder(store, indexId)
        val reader = UnifiedLibraryBrowseReader.forStore(store, "en-US")
        val page = reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        assertNull(page.nextToken)
        assertEquals(expected, page.cards.map { it.entry.gameId })
        val unknown = page.cards.takeLast(raw.size)
        assertEquals(raw.map { it[0]!! }.sorted(), unknown.map { it.entry.gameId })
        for (card in unknown) {
            assertEquals("unknown", card.entry.titleOrigin); assertNull(card.entry.displayTitle)
            assertNull(card.entry.sortKey); assertNull(card.entry.alphaGroup); assertEquals(1L, card.entry.unknownOrder)
        }
        assertTrue(page.cards.dropLast(raw.size).all { it.entry.unknownOrder == 0L })
    }

    @Test fun letterSeekSearchesTheWholeSelectedScopeBeyondTheFirstLoadedPage() = withStore { f ->
        val store = f.store
        val labels = List(60) { "Alpha %02d".format(it) } + listOf("Mango") + List(5) { "Zulu $it" } +
            listOf("7 Wonders", "¡Hola")
        val games = providerGames(store, labels)
        val mango = games[60]
        val indexId = publish(store)
        val expected = expectedOrder(store, indexId)
        val groups = rows(store, "SELECT gameId,alphaGroup FROM unified_library_entry WHERE indexId=?", indexId)
            .associate { it[0]!! to it[1] }
        assertEquals("Precondition: Mango lies beyond the first 48 cards", true,
            expected.indexOf(mango.toString()) >= 48)

        for (letter in listOf("A", "M", "Z", "7", "#")) {
            val start = expected.indexOfFirst { groups[it] == letter }
            assertTrue("Precondition: group $letter exists", start >= 0)
            val reader = UnifiedLibraryBrowseReader.forStore(store, "en-US")
            val first = reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL, letter = letter) as UnifiedLibraryBrowseRead.Page
            assertTrue(letter, first.letterFound)
            assertEquals("$letter totals stay whole-scope", UnifiedLibraryBrowseTotals(labels.size.toLong(), 0, 0),
                first.totals)
            val pages = drain(reader, first)
            assertEquals("$letter continues in exact order from its first key", expected.drop(start),
                pages.flatMap { page -> page.cards.map { it.entry.gameId } })
        }
        assertEquals(mango.toString(), ((UnifiedLibraryBrowseReader.forStore(store, "en-US")
            .begin(UnifiedLibraryChoiceScope.SOURCE_ALL, letter = "M") as UnifiedLibraryBrowseRead.Page)
            .cards.first().entry.gameId))

        val absentReader = UnifiedLibraryBrowseReader.forStore(store, "en-US")
        val absent = absentReader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL, letter = "Q") as UnifiedLibraryBrowseRead.Page
        assertFalse(absent.letterFound); assertTrue(absent.cards.isEmpty()); assertNull(absent.nextToken)
        assertEquals(UnifiedLibraryBrowseTotals(labels.size.toLong(), 0, 0), absent.totals)
        assertEquals("An absent letter ends its session", UnifiedLibraryBrowseRead.Closed,
            absentReader.next(UUID.randomUUID()))

        // The seek uses the selected choice scope, not the unfiltered head.
        hide(store, mango)
        val hidden = UnifiedLibraryBrowseReader.forStore(store, "en-US")
            .begin(UnifiedLibraryChoiceScope.LIBRARY_VISIBLE, letter = "M") as UnifiedLibraryBrowseRead.Page
        assertFalse(hidden.letterFound); assertTrue(hidden.cards.isEmpty())
        assertEquals(labels.size - 1L, hidden.totals.games)
        val onlyHidden = UnifiedLibraryBrowseReader.forStore(store, "en-US")
            .begin(UnifiedLibraryChoiceScope.HIDDEN, letter = "M") as UnifiedLibraryBrowseRead.Page
        assertTrue(onlyHidden.letterFound)
        assertEquals(listOf(mango.toString()), onlyHidden.cards.map { it.entry.gameId })
        assertEquals(true, onlyHidden.cards.single().hidden)
        assertEquals(UnifiedLibraryBrowseTotals(1, 0, 0), onlyHidden.totals)
    }

    @Test fun privateSingleUseTokenRefusesReplayWrongTokenAndAnotherReader() = withStore { f ->
        val store = f.store
        providerGames(store, List(100) { "Token %03d".format(it) })
        val indexId = publish(store)
        val expected = expectedOrder(store, indexId)
        val reader = UnifiedLibraryBrowseReader.forStore(store, "en-US")
        val first = reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL) as UnifiedLibraryBrowseRead.Page
        val firstToken = requireNotNull(first.nextToken)
        assertEquals(UnifiedLibraryBrowseRead.Changed, reader.next(UUID.randomUUID()))
        assertEquals("Another reader never accepts this reader's token", UnifiedLibraryBrowseRead.Changed,
            UnifiedLibraryBrowseReader.forStore(store, "en-US").next(firstToken))
        val second = reader.next(firstToken) as UnifiedLibraryBrowseRead.Page
        val secondToken = requireNotNull(second.nextToken)
        assertNotEquals(firstToken, secondToken)
        assertEquals("A consumed token never replays its page", UnifiedLibraryBrowseRead.Changed,
            reader.next(firstToken))
        val third = reader.next(secondToken) as UnifiedLibraryBrowseRead.Page
        assertNull(third.nextToken)
        assertEquals("Refused tokens neither restart nor mix pages", expected,
            (first.cards + second.cards + third.cards).map { it.entry.gameId })
        assertEquals(UnifiedLibraryBrowseRead.Closed, reader.next(secondToken))
        assertEquals("A session begins once", UnifiedLibraryBrowseRead.Closed,
            reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL))
    }

    @Test fun mostPlayedIsGlobalStableAcrossPagesAndLimitedToDefaultBrowse() = withStore { f ->
        val store = f.store
        providerGames(store, List(117) { "Boundary %03d".format(it) })
        val titleOrder = expectedOrder(store, publish(store))
        val history = PlayHistory(store)
        suspend fun play(game: String, duration: Long) {
            fun point(ms: Long) = PlayPoint(1L, ms, ms, ms, "play-order", true)
            val session = UUID.randomUUID().toString()
            assertTrue(history.start(PlayStart(session, game, "android", null, "test.player", point(0L))))
            assertTrue(history.end(session, point(duration)))
        }
        suspend fun open() = UnifiedLibraryBrowseReader.forStore(store, "en-US", rankAllPlatforms = true)
        suspend fun all(reader: UnifiedLibraryBrowseReader, first: UnifiedLibraryBrowseRead) =
            drain(reader, first as UnifiedLibraryBrowseRead.Page).flatMap { page -> page.cards.map { it.entry.gameId } }

        // Freeze an empty history too. The later sessions should only affect new visits.
        val initial = open()
        val initialPage = initial.begin()
        val ranked = titleOrder.takeLast(50).reversed()
        ranked.forEachIndexed { i, id -> play(id, 100_000L - i * 1000L) }
        play(titleOrder[0], 50_000L)
        play(titleOrder[1], 25_000L)
        play(titleOrder[1], 25_000L)
        assertEquals(titleOrder, all(initial, initialPage))
        val expected = ranked + titleOrder.dropLast(50)
        val reader = open()
        val first = reader.begin()
        play(titleOrder[45], 250_000L)
        assertEquals(expected, all(reader, first))
        val fresh = open()
        assertEquals(listOf(titleOrder[45]) + (expected - titleOrder[45]), all(fresh, fresh.begin()))
        val letter = open()
        assertEquals(titleOrder, all(letter, letter.begin(letter = "B")))
        val normal = UnifiedLibraryBrowseReader.forStore(store, "en-US")
        assertEquals(titleOrder, all(normal, normal.begin()))
        history.record(false, history.recording().revision)
        val off = open()
        assertEquals(titleOrder, all(off, off.begin()))
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }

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

    /** Raw SQL oracle: unknownOrder, unsigned bytes (uppercase hex text order), then the binary UUID text. */
    private suspend fun expectedOrder(store: DurableStore, indexId: String): List<String> =
        rows(store, "SELECT gameId,unknownOrder,hex(sortKey) FROM unified_library_entry WHERE indexId=?", indexId)
            .sortedWith(compareBy<List<String?>>({ it[1]!!.toLong() }, { it[2] ?: "" }, { it[0]!! }))
            .map { it[0]!! }

    private fun bytes(hex: String): ByteArray = ByteArray(hex.length / 2) { index ->
        hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private suspend fun publish(store: DurableStore): String {
        val published = UnifiedLibraryPublicationProgress.forStore(store, "en-US").publish()
        assertTrue("$published", published is UnifiedLibraryPublication.Published)
        return (published as UnifiedLibraryPublication.Published).indexId.toString()
    }

    private suspend fun hide(store: DurableStore, game: UUID) {
        val snapshot = store.snapshot()
        val result = store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
            GameStateField.Hidden, link(store, game), 0, true))
        assertTrue("$result", result is GameStateWrite.Durable)
    }

    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = store.assetTransaction { it }
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }

    /** Provider-born games through the actual provider command writer, one source and one group per game. */
    private suspend fun providerGames(store: DurableStore, labels: List<String>): List<UUID> {
        val source = UUID.randomUUID()
        val configured = write(store, ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID,
            "Android profile"), 0))
        return labels.mapIndexed { index, label ->
            UUID.randomUUID().also { game ->
                val target = UUID.randomUUID()
                write(store, ProviderAction.Admit(source, configured.revision, game, "group-$index", 0, 0,
                    listOf(ProviderBirthTarget(target, "item-$target", label,
                        AndroidGameLocator("games.sample", "games.sample.Main", 0), 0))), at = 1000L + index)
            }
        }
    }

    /** The actual source publication, as LibraryBrowseReaderTest and UnifiedLibraryPublicationProgressTest use it. */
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

    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }

    private suspend fun link(store: DurableStore, game: UUID): Long =
        rows(store, "SELECT linkRevision FROM game_identity WHERE gameId=?", game.toString()).single()[0]!!.toLong()

    private suspend fun rows(store: DurableStore, sql: String, vararg args: String): List<List<String?>> =
        store.assetTransaction {
            usePrepared(sql) { s ->
                args.forEachIndexed { index, value -> s.bindText(index + 1, value) }
                buildList {
                    while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
                }
            }
        }
}
