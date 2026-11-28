/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import androidx.room.execSQL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Durable user genre choices (`metadata.genre.user`, baseline 124; INV-36–41/47/89–96/166/332): an explicit choice,
 * including an explicitly empty one, is stored apart from any source; null resets it to inherit while keeping its
 * revision; every write is admitted through the store's one caller-bound writer with generation, epoch, identity,
 * publication, revision and exact operation-receipt authority, and is acknowledged only after it has committed.
 * Uniquely named disposable stores with synthetic games only; schema 54 sources are built from the exported schema.
 */
@RunWith(AndroidJUnit4::class)
class UserGameGenresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun resetProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    /** A store whose library publishes [roots] synthetic games, each a canonical local-library identity. */
    private fun withGames(roots: Int = 1, test: suspend (LibraryScanFixture, List<Game>) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            // Separate providers, as other multi-root publication fixtures use: no folder can contain another.
            fixture.separateAuthorities = roots > 1
            fixture.roots(roots)
            publish(fixture)
            val cards = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as LibraryBrowseRead.Page).cards
            assertEquals(roots, cards.size)
            val games = cards.map { card -> Game(card.gameId, link(fixture.store, card.gameId)) }
            test(fixture, games)
        }
    }

    private suspend fun request(store: DurableStore, game: Game, expected: Long, ids: Collection<String>?,
        operation: UUID = UUID.randomUUID(), epoch: Long? = null, at: Long = 5_000): UserGenreRequest {
        val snapshot = store.snapshot()
        return UserGenreRequest(snapshot.generation, epoch ?: snapshot.epoch, operation, game.id, game.link, expected,
            GenreWords.VERSION, ids, at)
    }

    // Values.

    @Test fun aGameWithoutAChoiceReadsAbsent() = withGames { fixture, (game) ->
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(game.id))
        assertEquals(listOf(null, emptyList<String>(), 0L), rows(fixture.store, game.id))
        // A malformed stored choice is unreadable, never absent, empty or a reset, and no write replaces it (C1).
        val link = game.link
        val corrupt = listOf(
            "2,1,$link,3,5000" to emptyList(), "1,4294967297,$link,3,5000" to emptyList(),
            "'yes',1,$link,3,5000" to emptyList(), "1,1,$link,2.5,5000" to emptyList(),
            "1,1,$link,3,X'01'" to emptyList(), "1,1,$link,'soon',5000" to emptyList(),
            "1,1,0,3,5000" to emptyList(), "1,1,$link,3,0" to emptyList(), "1,1,$link,0,5000" to emptyList(),
            "1,2,$link,3,5000" to emptyList(), "1,1,$link,3,5000" to listOf("sci-fi"),
            "0,1,$link,3,5000" to listOf("racing"),
            // C2: a BLOB whose bytes spell "racing" is not the genre racing.
            "1,1,$link,3,5000" to listOf(RACING_BLOB))
        for ((values, members) in corrupt) {
            storeRaw(fixture.store, game.id, values, members)
            val before = rawRow(fixture.store, game.id)
            if (RACING_BLOB in members) {
                assertEquals("stored as a BLOB, exactly", listOf("1,1,$link,3,5000", "X'726163696E67'"), before)
            }
            val metaBefore = meta(fixture.store)
            assertEquals(values, UserGenreRead.Unreadable, genres(fixture.store).read(game.id))
            val attempt = request(fixture.store, game, 3, listOf("puzzle"))
            val outcome = runCatching { genres(fixture.store).set(attempt) }
            assertFalse("$values: no Durable over malformed authority: $outcome",
                outcome.getOrNull() is UserGenreWrite.Durable)
            assertEquals("$values: the stored row is kept exactly", before, rawRow(fixture.store, game.id))
            assertEquals(values, metaBefore.revision, meta(fixture.store).revision)
            assertNull(values, genres(fixture.store).receipt(attempt))
            clearRaw(fixture.store, game.id)
        }
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(game.id))
    }

    @Test fun oneGenreIsDurableAndReadBack() = withGames { fixture, (game) ->
        val before = meta(fixture.store)
        val result = genres(fixture.store).set(request(fixture.store, game, 0, listOf("racing")))
        assertEquals(UserGenreWrite.Durable(before.revision + 1), result)
        assertEquals(choice(listOf("racing"), before.revision + 1, game.link), genres(fixture.store).read(game.id))
        assertEquals(before.revision + 1, meta(fixture.store).revision)
    }

    @Test fun severalGenresAreStoredSorted() = withGames { fixture, (game) ->
        val result = genres(fixture.store)
            .set(request(fixture.store, game, 0, listOf("shooter", "action", "kart-racing")))
        val revision = (result as UserGenreWrite.Durable).revision
        assertEquals(choice(listOf("action", "kart-racing", "shooter"), revision, game.link),
            genres(fixture.store).read(game.id))
        assertEquals(listOf("action", "kart-racing", "shooter"), rows(fixture.store, game.id)[1])
    }

    @Test fun anExplicitEmptyChoiceIsPresentNotAbsent() = withGames { fixture, (game) ->
        val revision = (genres(fixture.store).set(request(fixture.store, game, 0, emptyList()))
            as UserGenreWrite.Durable).revision
        assertEquals(choice(emptyList(), revision, game.link), genres(fixture.store).read(game.id))
        assertEquals(1L, (rows(fixture.store, game.id)[0] as List<*>)[0])
    }

    @Test fun nullResetsToInheritAndKeepsItsRevision() = withGames { fixture, (game) ->
        val store = fixture.store
        val first = (genres(store).set(request(store, game, 0, listOf("puzzle"))) as UserGenreWrite.Durable).revision
        val reset = (genres(store).set(request(store, game, first, null)) as UserGenreWrite.Durable).revision
        assertTrue(reset > first)
        assertEquals("a reset is a tombstone, not absence", choice(null, reset, game.link), genres(store).read(game.id))
        val master = rows(store, game.id)
        assertEquals(0L, (master[0] as List<*>)[0])
        assertEquals("no members after a reset", emptyList<String>(), master[1])
    }

    @Test fun aChoiceSurvivesReopeningTheStore() = runBlocking {
        val name = "persistence-test-user-genres-${UUID.randomUUID()}.db"
        var fixture = LibraryScanFixture(DurableStore.open(context, name), name)
        try {
            fixture.roots(1); publish(fixture)
            val card = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as LibraryBrowseRead.Page)
                .cards.single()
            val game = Game(card.gameId, link(fixture.store, card.gameId))
            val revision = (genres(fixture.store).set(request(fixture.store, game, 0, listOf("music", "party")))
                as UserGenreWrite.Durable).revision
            fixture.store.close()
            fixture = LibraryScanFixture(DurableStore.open(context, name), name)
            assertEquals(choice(listOf("music", "party"), revision, game.link), genres(fixture.store).read(game.id))
        } finally { fixture.store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun repeatingTheSameValueStillAdvancesTheRevision() = withGames { fixture, (game) ->
        val store = fixture.store
        val first = (genres(store).set(request(store, game, 0, listOf("racing"))) as UserGenreWrite.Durable).revision
        val second = (genres(store).set(request(store, game, first, listOf("racing")))
            as UserGenreWrite.Durable).revision
        assertTrue(second > first)
        assertEquals(choice(listOf("racing"), second, game.link), genres(store).read(game.id))
    }

    @Test fun aStaleExpectedRevisionConflicts() = withGames { fixture, (game) ->
        val store = fixture.store
        val first = (genres(store).set(request(store, game, 0, listOf("racing"))) as UserGenreWrite.Durable).revision
        val before = rows(store, game.id)
        assertEquals(UserGenreWrite.Conflict(first), genres(store).set(request(store, game, 0, listOf("puzzle"))))
        assertEquals("nothing written", before, rows(store, game.id))
    }

    @Test fun concurrentWritersFromOneRevisionHaveOneWinner() = withGames { fixture, (game) ->
        val store = fixture.store
        val requests = listOf(request(store, game, 0, listOf("racing")), request(store, game, 0, listOf("puzzle")))
        val results = coroutineScope { requests.map { async(Dispatchers.IO) { genres(store).set(it) } }.awaitAll() }
        val winner = results.filterIsInstance<UserGenreWrite.Durable>().single()
        assertEquals(listOf(UserGenreWrite.Conflict(winner.revision)),
            results.filterIsInstance<UserGenreWrite.Conflict>())
        val read = genres(store).read(game.id) as UserGenreRead.Choice
        assertEquals(requests[results.indexOf(winner)].genreIds?.toList(), read.genreIds)
    }

    @Test fun separateGamesKeepSeparateChoices() = withGames(roots = 2) { fixture, games ->
        val store = fixture.store
        val a = (genres(store).set(request(store, games[0], 0, listOf("racing"))) as UserGenreWrite.Durable).revision
        val b = (genres(store).set(request(store, games[1], 0, emptyList())) as UserGenreWrite.Durable).revision
        assertEquals(choice(listOf("racing"), a, games[0].link), genres(store).read(games[0].id))
        assertEquals(choice(emptyList(), b, games[1].link), genres(store).read(games[1].id))
        assertEquals("each game's own revision", UserGenreWrite.Conflict(a),
            genres(store).set(request(store, games[0], b, listOf("puzzle"))))
    }

    // Store authority.

    @Test fun aWrongGenerationIsRefused() = withGames { fixture, (game) ->
        val wrong = request(fixture.store, game, 0, listOf("racing")).copy(generation = UUID.randomUUID())
        assertEquals(UserGenreWrite.WrongGeneration, genres(fixture.store).set(wrong))
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(game.id))
    }

    @Test fun aRetiredEpochIsRefused() = withGames { fixture, (game) ->
        val store = fixture.store
        val old = meta(store).epoch
        store.assetTransaction {
            usePrepared("UPDATE store_meta SET epoch=?, retiredThrough=? WHERE id=1") {
                it.bindLong(1, old + 1); it.bindLong(2, old); it.step()
            }
        }
        val retired = request(store, game, 0, listOf("racing"), epoch = old)
        assertEquals(UserGenreWrite.OutcomeExpired, genres(store).set(retired))
        assertEquals(UserGenreRead.Absent, genres(store).read(game.id))
        assertNull(store.assetTransaction { OperationReceipts.find(this, retired.operationId) })
    }

    @Test fun aFutureEpochIsRefused() = withGames { fixture, (game) ->
        val store = fixture.store
        val future = request(store, game, 0, listOf("racing"), epoch = meta(store).epoch + 1)
        assertEquals(UserGenreWrite.OutcomeExpired, genres(store).set(future))
        assertEquals(UserGenreRead.Absent, genres(store).read(game.id))
        assertNull(store.assetTransaction { OperationReceipts.find(this, future.operationId) })
    }

    @Test fun aMissingIdentityIsRefused() = withGames { fixture, (game) ->
        val missing = Game(UUID.randomUUID(), game.link)
        assertEquals(UserGenreWrite.IdentityChanged,
            genres(fixture.store).set(request(fixture.store, missing, 0, listOf("racing"))))
        assertEquals(listOf(null, emptyList<String>(), 0L), rows(fixture.store, missing.id))
    }

    @Test fun anAliasIdentityIsRefused() = withGames { fixture, (game) ->
        val alias = identity(fixture.store, canonical = game.id.toString())
        assertEquals(UserGenreWrite.IdentityChanged,
            genres(fixture.store).set(request(fixture.store, alias, 0, listOf("racing"))))
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(alias.id))
    }

    @Test fun aTombstonedIdentityIsRefused() = withGames { fixture, _ ->
        val gone = identity(fixture.store, tombstoned = 1)
        assertEquals(UserGenreWrite.IdentityChanged,
            genres(fixture.store).set(request(fixture.store, gone, 0, listOf("racing"))))
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(gone.id))
    }

    @Test fun aWrongLinkRevisionIsRefusedAndAStoredChoiceKeepsItsLink() = withGames { fixture, (game) ->
        val store = fixture.store
        val stale = game.copy(link = game.link + 1)
        assertEquals(UserGenreWrite.IdentityChanged, genres(store).set(request(store, stale, 0, listOf("racing"))))
        val revision = (genres(store).set(request(store, game, 0, listOf("racing"))) as UserGenreWrite.Durable).revision
        assertEquals(UserGenreWrite.IdentityChanged, genres(store).set(request(store, stale, revision, null)))
        assertEquals(choice(listOf("racing"), revision, game.link), genres(store).read(game.id))
    }

    @Test fun anUnpublishedGameIsRefused() = withGames { fixture, _ ->
        val unpublished = identity(fixture.store)
        assertEquals(UserGenreWrite.NotPublished,
            genres(fixture.store).set(request(fixture.store, unpublished, 0, listOf("racing"))))
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(unpublished.id))
    }

    @Test fun aBrowsePublishedByAnotherGenerationDoesNotAdmit() = withGames { fixture, (game) ->
        val store = fixture.store
        store.assetTransaction {
            usePrepared("UPDATE library_browse_build SET ownerGeneration=? WHERE phase='published'") {
                it.bindText(1, UUID.randomUUID().toString()); it.step()
            }
        }
        assertEquals(UserGenreWrite.NotPublished, genres(store).set(request(store, game, 0, listOf("racing"))))
        assertEquals(UserGenreRead.Absent, genres(store).read(game.id))
    }

    // Command validation, before any admission.

    @Test fun aWrongCatalogVersionIsInvalid() = withGames { fixture, (game) ->
        val store = fixture.store
        for (catalog in listOf(GenreWords.VERSION - 1, GenreWords.VERSION + 1)) {
            val wrong = request(store, game, 0, listOf("racing")).copy(catalogVersion = catalog)
            assertEquals("$catalog", UserGenreWrite.InvalidCommand, genres(store).set(wrong))
        }
        assertEquals(UserGenreRead.Absent, genres(store).read(game.id))
    }

    @Test fun oneUnknownIdRefusesTheWholeChoice() = withGames { fixture, (game) ->
        val store = fixture.store
        val before = meta(store)
        for (bad in listOf("Racing", "racer", "", "sci-fi")) {
            assertEquals(bad, UserGenreWrite.InvalidCommand,
                genres(store).set(request(store, game, 0, listOf("puzzle", bad))))
        }
        assertEquals(UserGenreRead.Absent, genres(store).read(game.id))
        assertEquals("nothing was admitted", before, meta(store))
    }

    @Test fun aDuplicateIdRefusesTheWholeChoice() = withGames { fixture, (game) ->
        assertEquals(UserGenreWrite.InvalidCommand,
            genres(fixture.store).set(request(fixture.store, game, 0, listOf("racing", "puzzle", "racing"))))
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(game.id))
    }

    @Test fun exactlyTheWholeCatalogIsAccepted() = withGames { fixture, (game) ->
        val all = GenreWords.IDS.sorted()
        assertEquals(45, all.size)
        val revision = (genres(fixture.store).set(request(fixture.store, game, 0, all.reversed()))
            as UserGenreWrite.Durable).revision
        assertEquals(choice(all, revision, game.link), genres(fixture.store).read(game.id))
    }

    @Test fun aCollectionReportingTooManyIdsIsRefusedBeforeReading() = withGames { fixture, (game) ->
        val lying = Lying(reported = 1_000, offered = listOf("racing"))
        assertEquals(UserGenreWrite.InvalidCommand, genres(fixture.store).set(request(fixture.store, game, 0, lying)))
        assertEquals("not one ID was read", 0, lying.visits)
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(game.id))
    }

    @Test fun aCollectionHidingTooManyIdsIsReadOnlyOnePastTheCatalog() = withGames { fixture, (game) ->
        val all = GenreWords.IDS.sorted()
        val lying = Lying(reported = 1, offered = all + List(955) { "racing" })
        assertEquals(UserGenreWrite.InvalidCommand, genres(fixture.store).set(request(fixture.store, game, 0, lying)))
        assertTrue("at most forty six are taken: ${lying.visits}", lying.visits <= all.size + 1)
        assertEquals(UserGenreRead.Absent, genres(fixture.store).read(game.id))
    }

    @Test fun changingTheCallersListAfterFreezingChangesNothing() = withGames { fixture, (game) ->
        val store = fixture.store
        val ids = mutableListOf("racing", "puzzle")
        val pending = request(store, game, 0, ids)
        var result: UserGenreWrite? = null
        coroutineScope {
            store.holdWriterForTesting()
            val job = try {
                // Undispatched: the request is frozen and waits for the held writer before this returns.
                launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { result = genres(store).set(pending) }
                    .also { ids.clear(); ids += listOf("shooter", "music", "party") }
            } finally { store.releaseWriterForTesting() }
            job.join()
        }
        val revision = (result as UserGenreWrite.Durable).revision
        ids += "sports"
        assertEquals(choice(listOf("puzzle", "racing"), revision, game.link), genres(store).read(game.id))
        assertTrue("the same request replays its frozen receipt", genres(store).receipt(
            pending.copy(genreIds = listOf("racing", "puzzle"))) == UserGenreWrite.Durable(revision))
    }

    @Test fun theDigestIgnoresIdOrder() = withGames { fixture, (game) ->
        val base = request(fixture.store, game, 0, listOf("racing", "puzzle", "action"))
        val forward = UserGameGenreCommands.freeze(base)!!
        val backward = UserGameGenreCommands.freeze(base.copy(genreIds = listOf("action", "puzzle", "racing")))!!
        assertEquals(forward.digest(), backward.digest())
        assertEquals(listOf("action", "puzzle", "racing"), forward.genreIds)
    }

    @Test fun theDigestBindsPresenceTargetAndEveryAuthorityField() = withGames { fixture, (game) ->
        val base = request(fixture.store, game, 3, listOf("racing"))
        val digest = UserGameGenreCommands.freeze(base)!!.digest()
        val variants = listOf(base.copy(genreIds = null), base.copy(genreIds = emptyList()),
            base.copy(genreIds = listOf("puzzle")), base.copy(genreIds = listOf("racing", "puzzle")),
            base.copy(generation = UUID.randomUUID()), base.copy(epoch = base.epoch + 1),
            base.copy(operationId = UUID.randomUUID()), base.copy(gameId = UUID.randomUUID()),
            base.copy(identityLinkRevision = base.identityLinkRevision + 1), base.copy(expectedGenreRevision = 4),
            base.copy(committedAtMillis = base.committedAtMillis + 1))
        val digests = variants.map { UserGameGenreCommands.freeze(it)!!.digest() }
        assertFalse("every field changes the digest", digests.contains(digest))
        assertEquals("and no two variants share one", digests.size, digests.toSet().size)
        assertNotEquals("null and empty differ", digests[0], digests[1])
        assertTrue(digest.matches(Regex("[0-9a-f]{64}")))
    }

    // Exact operation receipts.

    @Test fun anExactRetryReplaysItsReceiptWithoutWritingAgain() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, listOf("racing"))
        val first = genres(store).set(command) as UserGenreWrite.Durable
        val before = rows(store, game.id)
        val metaBefore = meta(store)
        assertEquals(first, genres(store).set(command))
        assertEquals(before, rows(store, game.id))
        assertEquals("no new receipt or revision", metaBefore, meta(store))
        assertEquals(first, genres(store).receipt(command))
    }

    @Test fun aReusedOperationIdForAnotherCommandIsRefused() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, listOf("racing"))
        val first = genres(store).set(command) as UserGenreWrite.Durable
        val before = rows(store, game.id)
        assertEquals(UserGenreWrite.OperationIdReused, genres(store).set(command.copy(genreIds = listOf("puzzle"))))
        assertEquals(UserGenreWrite.OperationIdReused, genres(store).set(command.copy(genreIds = null)))
        assertEquals(before, rows(store, game.id))
        assertNull(genres(store).receipt(command.copy(genreIds = listOf("puzzle"))))
        assertEquals(first, genres(store).receipt(command))
    }

    @Test fun aReceiptStillAcknowledgesItsOwnRevisionAfterALaterEdit() = withGames { fixture, (game) ->
        val store = fixture.store
        val first = request(store, game, 0, listOf("racing"))
        val firstResult = genres(store).set(first) as UserGenreWrite.Durable
        val later = genres(store).set(request(store, game, firstResult.revision, listOf("puzzle")))
            as UserGenreWrite.Durable
        assertEquals("the original revision, never the current one", firstResult, genres(store).set(first))
        assertEquals(firstResult, genres(store).receipt(first))
        assertEquals("the later edit stays", choice(listOf("puzzle"), later.revision, game.link),
            genres(store).read(game.id))
    }

    @Test fun aPrunedReceiptKeepsTheChoiceAndNeverResurrectsItsRequest() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, listOf("racing"))
        val result = genres(store).set(command) as UserGenreWrite.Durable
        store.assetTransaction {
            usePrepared("DELETE FROM operation_receipt WHERE operationId=?") {
                it.bindText(1, command.operationId.toString()); it.step()
            }
        }
        assertEquals("the typed receipt went with its global one", 0L, rows(store, game.id)[2])
        assertEquals(choice(listOf("racing"), result.revision, game.link), genres(store).read(game.id))
        assertNull(genres(store).receipt(command))
        assertEquals("the old request is now stale, not replayed", UserGenreWrite.Conflict(result.revision),
            genres(store).set(command))
    }

    @Test fun sharedReceiptRotationRemovesTypedReceiptsButNeverChoices() = withGames { fixture, (game) ->
        val store = fixture.store
        val result = genres(store).set(request(store, game, 0, listOf("racing"))) as UserGenreWrite.Durable
        val epoch = meta(store).epoch
        store.assetTransaction { execSQL("UPDATE store_meta SET receiptCount=50000 WHERE id=1") }
        assertEquals("the full receipt store rotates", UserGenreWrite.OutcomeExpired,
            genres(store).set(request(store, game, result.revision, listOf("puzzle"))))
        val after = meta(store)
        assertEquals(epoch + 1, after.epoch)
        assertEquals(0L, after.receiptCount)
        assertEquals(0L, rows(store, game.id)[2])
        assertEquals(choice(listOf("racing"), result.revision, game.link), genres(store).read(game.id))
        assertTrue(genres(store).set(request(store, game, result.revision, listOf("puzzle"))) is UserGenreWrite.Durable)
    }

    @Test fun aResetStopsAnOlderRequestFromComingBack() = withGames { fixture, (game) ->
        val store = fixture.store
        val first = (genres(store).set(request(store, game, 0, listOf("racing"))) as UserGenreWrite.Durable).revision
        val reset = (genres(store).set(request(store, game, first, null)) as UserGenreWrite.Durable).revision
        for (expected in listOf(0L, first)) {
            assertEquals("$expected", UserGenreWrite.Conflict(reset),
                genres(store).set(request(store, game, expected, listOf("racing"))))
        }
        assertEquals(choice(null, reset, game.link), genres(store).read(game.id))
    }

    // Schema 54 to 55.

    @Test fun schema54MigrationKeepsEveryExistingRowAndStartsGenresEmpty() {
        val name = "migration-test-user-genres-${UUID.randomUUID()}.db"
        try {
            val game = UUID.randomUUID()
            val source = legacy54(context, name, UUID.randomUUID(), game)
            val bytes = source.readBytes()
            val fingerprint = DatabaseGenerations.fingerprint(source, 54)
            val before = existingRows(source)
            assertEquals(5, before.size)
            val active = migrated(context, name)
            assertEquals(54L, version(source))
            assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
            assertArrayEquals("the source is kept unchanged", bytes, source.readBytes())
            assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 54))
            assertEquals(before, existingRows(active))
            assertEquals("schema59 adds unknown route fields without changing the legacy choice",
                listOf(listOf<String?>(null, null)), providerUpgradeRows(active,
                    "SELECT routeFingerprint,askEveryTime FROM game_emulator_choice ORDER BY gameId"))
            for (table in NEW_TABLES) assertEquals(table, 0L, count(active, table))
        } finally { runBlocking { deleteTestDatabase(context, name) } }
    }

    @Test fun freshAndMigratedSchema55HaveTheSameGenreTablesAndKeys() {
        val legacyName = "migration-test-user-genres-${UUID.randomUUID()}.db"
        val freshName = "persistence-test-user-genres-${UUID.randomUUID()}.db"
        try {
            legacy54(context, legacyName, UUID.randomUUID(), UUID.randomUUID())
            val migratedFile = migrated(context, legacyName)
            val freshFile = migrated(context, freshName)
            for (table in NEW_TABLES) {
                val fresh = shape(freshFile, table)
                assertTrue("$table exists", fresh.any { it.startsWith("PRAGMA table_info") })
                assertEquals(table, fresh, shape(migratedFile, table))
            }
            assertEquals("the version 55 inventory reads the new tables", 64,
                DatabaseGenerations.fingerprint(freshFile, 55).length)
        } finally { runBlocking { deleteTestDatabase(context, legacyName); deleteTestDatabase(context, freshName) } }
    }

    @Test fun migratedGamesHaveNoGuessedGenre() {
        val name = "migration-test-user-genres-${UUID.randomUUID()}.db"
        try {
            val game = UUID.randomUUID()
            legacy54(context, name, UUID.randomUUID(), game)
            runBlocking {
                val store = DurableStore.open(context, name)
                try {
                    store.snapshot()
                    assertEquals(UserGenreRead.Absent, genres(store).read(game))
                } finally { store.close() }
            }
            val active = DatabaseGenerations.activeFile(context, name)
            for (table in NEW_TABLES) assertEquals(table, 0L, count(active, table))
        } finally { runBlocking { deleteTestDatabase(context, name) } }
    }

    // Faults and cancellation.

    @Test fun aFaultAfterTheMasterWriteRollsBack() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, listOf("racing"))
        val before = meta(store)
        failAt(TransactionStep.AfterFieldWrite, "fixture fault after master write")
        val failure = runCatching { genres(store).set(command) }.exceptionOrNull()
        resetProbe()
        assertEquals("fixture fault after master write", failure?.message)
        assertNothingWritten(store, game, command, before)
        assertTrue(genres(store).set(command) is UserGenreWrite.Durable)
    }

    @Test fun anAbortedMemberWriteRollsBack() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, listOf("racing", "puzzle"))
        val before = meta(store)
        store.assetTransaction {
            execSQL("CREATE TRIGGER abort_genre_member BEFORE INSERT ON user_game_genre_member " +
                "WHEN NEW.genreId='puzzle' BEGIN SELECT RAISE(ABORT, 'fixture member abort'); END")
        }
        val failure = runCatching { genres(store).set(command) }.exceptionOrNull()
        assertTrue("$failure", failure?.message.orEmpty().contains("fixture member abort"))
        assertNothingWritten(store, game, command, before)
        store.assetTransaction { execSQL("DROP TRIGGER abort_genre_member") }
        assertTrue(genres(store).set(command) is UserGenreWrite.Durable)
    }

    @Test fun aFaultAfterTheReceiptWriteRollsBack() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, listOf("racing"))
        val before = meta(store)
        failAt(TransactionStep.AfterReceiptWrite, "fixture receipt fault")
        val failure = runCatching { genres(store).set(command) }.exceptionOrNull()
        resetProbe()
        assertEquals("fixture receipt fault", failure?.message)
        assertNothingWritten(store, game, command, before)
    }

    @Test fun aFaultJustBeforeCommitRollsBack() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, emptyList())
        val before = meta(store)
        failAt(TransactionStep.BeforeCommit, "fixture fault before commit")
        val failure = runCatching { genres(store).set(command) }.exceptionOrNull()
        resetProbe()
        assertEquals("fixture fault before commit", failure?.message)
        assertNothingWritten(store, game, command, before)
    }

    @Test fun aLostReplyAfterCommitIsReconciledByItsReceipt() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, listOf("racing"))
        val before = meta(store)
        failAt(TransactionStep.AfterCommitBeforeReply, "fixture lost reply")
        val failure = runCatching { genres(store).set(command) }.exceptionOrNull()
        resetProbe()
        assertEquals("no acknowledgment was given", "fixture lost reply", failure?.message)
        val committed = UserGenreWrite.Durable(before.revision + 1)
        assertEquals("the exact receipt says it committed", committed, genres(store).receipt(command))
        assertEquals(committed, genres(store).set(command))
        assertEquals(choice(listOf("racing"), committed.revision, game.link), genres(store).read(game.id))
    }

    /**
     * Runs [command] on Default, cancelling its caller when the store reaches [step]. The caller is a supervised
     * child (C2): its cancellation still propagates as cancellation, while a real failure it observes is recorded
     * for the test to assert instead of failing this scope before the rollback checks run.
     */
    private suspend fun cancelledAt(store: DurableStore, command: UserGenreRequest, step: TransactionStep): Caller =
        supervisorScope {
            val caller = Caller()
            caller.job = launch(Dispatchers.Default, CoroutineStart.LAZY) {
                try { caller.delivered = genres(store).set(command) }
                catch (cancelled: CancellationException) { caller.thrown = cancelled; throw cancelled }
                catch (failure: Exception) { caller.thrown = failure }
            }
            val armed = AtomicBoolean(true)
            TransactionProbe.onStep = { reached, _ ->
                if (reached == step && armed.compareAndSet(true, false)) caller.job.cancel()
            }
            try { caller.job.start(); caller.job.join() } finally { resetProbe() }
            assertFalse("the store reached the step", armed.get())
            caller
        }

    @Test fun aCallerCancelledBeforeBeginWritesNothing() = withGames { fixture, (game) ->
        val store = fixture.store
        val command = request(store, game, 0, listOf("racing"))
        val before = meta(store)
        val caller = cancelledAt(store, command, TransactionStep.BeforeBegin)
        assertTrue("cancellation propagates: ${caller.thrown}", caller.thrown is CancellationException)
        assertNull(caller.delivered)
        assertNothingWritten(store, game, command, before)
    }

    @Test fun aBegunWriteFinishesForACancelledCallerOrRollsBackOnItsOwnFailure() =
        withGames(roots = 2) { fixture, games ->
        val store = fixture.store
        val kept = request(store, games[0], 0, listOf("racing"))
        val caller = cancelledAt(store, kept, TransactionStep.AfterFieldWrite)
        assertTrue("the cancelled caller is told so: ${caller.thrown}", caller.thrown is CancellationException)
        assertNull("and never receives the result", caller.delivered)
        val committed = genres(store).receipt(kept)
        assertTrue("the retained receipt shows the begun write completed: $committed",
            committed is UserGenreWrite.Durable)
        assertEquals(choice(listOf("racing"), committed!!.revision, games[0].link), genres(store).read(games[0].id))
        val failing = request(store, games[1], 0, listOf("puzzle"))
        val before = meta(store)
        store.assetTransaction {
            execSQL("CREATE TRIGGER abort_genre_member BEFORE INSERT ON user_game_genre_member " +
                "BEGIN SELECT RAISE(ABORT, 'fixture member abort'); END")
        }
        val failed = cancelledAt(store, failing, TransactionStep.AfterFieldWrite)
        val chain = generateSequence(failed.thrown) { it.cause }.toList()
        assertTrue("the trigger's own SQLite failure ends it, not a cancellation: $chain",
            failed.thrown !is CancellationException && chain.any {
                it is androidx.sqlite.SQLiteException && it.message.orEmpty().contains("fixture member abort")
            })
        assertNull(failed.delivered)
        assertNothingWritten(store, games[1], failing, before)
        store.assetTransaction { execSQL("DROP TRIGGER abort_genre_member") }
    }

    private companion object {
        val NEW_TABLES = listOf("user_game_genre", "user_game_genre_member", "user_game_genre_receipt")

        /** The UTF-8 bytes of "racing" as an SQL BLOB literal (C2). */
        const val RACING_BLOB = "X'726163696e67'"
    }
}

/** One published synthetic game: its ID and current identity link revision. */
private data class Game(val id: UUID, val link: Long)

private suspend fun link(store: DurableStore, game: UUID): Long = store.assetTransaction {
    usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
        it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
    }
}

private fun genres(store: DurableStore) = UserGameGenres.forTesting(store)

/** The master row, its members and the typed receipts for [game], exactly as SQL holds them. */
private suspend fun rows(store: DurableStore, game: UUID): List<Any?> = store.assetTransaction {
    val master = usePrepared("SELECT present,catalogVersion,identityLinkRevision,genreRevision,committedAtMillis " +
        "FROM user_game_genre WHERE gameId=?") { s ->
        s.bindText(1, game.toString())
        if (s.step()) (0 until 5).map { s.getLong(it) } else null
    }
    val members = usePrepared("SELECT genreId FROM user_game_genre_member WHERE gameId=? ORDER BY genreId") { s ->
        s.bindText(1, game.toString()); buildList { while (s.step()) add(s.getText(0)) }
    }
    val receipts = usePrepared("SELECT COUNT(*) FROM user_game_genre_receipt WHERE gameId=?") { s ->
        s.bindText(1, game.toString()); s.step(); s.getLong(0)
    }
    listOf(master, members, receipts)
}

/** Stores a raw master row ([values] as SQL literals after gameId) and [members] directly, bypassing the writer. */
private suspend fun storeRaw(store: DurableStore, game: UUID, values: String, members: List<String>) =
    store.assetTransaction {
        execSQL("INSERT INTO user_game_genre(gameId,present,catalogVersion,identityLinkRevision,genreRevision," +
            "committedAtMillis) VALUES ('$game',$values)")
        // A member written as a BLOB literal (X'…') is stored as raw bytes; every other member as text.
        members.forEach {
            val literal = if (it.startsWith("X'")) it else "'$it'"
            execSQL("INSERT INTO user_game_genre_member(gameId,genreId) VALUES ('$game',$literal)")
        }
    }

/** The master row and members of [game] as SQL literals: every value with its stored type. */
private suspend fun rawRow(store: DurableStore, game: UUID): List<String> = store.assetTransaction {
    val master = usePrepared("SELECT quote(present)||','||quote(catalogVersion)||','||" +
        "quote(identityLinkRevision)||','||quote(genreRevision)||','||quote(committedAtMillis) " +
        "FROM user_game_genre WHERE gameId=?") { s ->
        s.bindText(1, game.toString()); if (s.step()) s.getText(0) else "absent"
    }
    val members = usePrepared(
        "SELECT quote(genreId) FROM user_game_genre_member WHERE gameId=? ORDER BY genreId") { s ->
        s.bindText(1, game.toString()); buildList { while (s.step()) add(s.getText(0)) }
    }
    listOf(master) + members
}

private suspend fun clearRaw(store: DurableStore, game: UUID) = store.assetTransaction {
    execSQL("DELETE FROM user_game_genre WHERE gameId='$game'")
}

private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { meta -> meta }

private fun choice(ids: List<String>?, revision: Long, link: Long, at: Long = 5_000) =
    UserGenreRead.Choice(ids, GenreWords.VERSION, link, revision, at)

/** A synthetic identity inserted directly: not published by any browse. */
private suspend fun identity(store: DurableStore, canonical: String? = null, link: Long = 1,
    tombstoned: Int = 0): Game {
    val id = UUID.randomUUID()
    store.assetTransaction {
        usePrepared("INSERT INTO game_identity VALUES (?,'local_library',?,?,?)") {
            it.bindText(1, id.toString())
            if (canonical == null) it.bindNull(2) else it.bindText(2, canonical)
            it.bindLong(3, link); it.bindLong(4, tombstoned.toLong()); it.step()
        }
    }
    return Game(id, link)
}

/** A finite collection that reports [reported] items but offers [offered], counting each one handed out. */
private class Lying(private val reported: Int, private val offered: List<String>) : AbstractCollection<String>() {
    var visits = 0
        private set
    override val size: Int get() = reported
    override fun iterator(): Iterator<String> = object : Iterator<String> {
        private var next = 0
        override fun hasNext() = next < offered.size
        override fun next(): String {
            if (!hasNext()) throw NoSuchElementException()
            visits++
            return offered[next++]
        }
    }
}

/** A schema-54 store built from the exported schema, with existing user content in it. */
private fun legacy54(context: Context, name: String, generation: UUID, game: UUID): File {
    val file = context.getDatabasePath(name)
    requireNotNull(file.parentFile).mkdirs()
    val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/54.json")
        .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
    BundledSQLiteDriver().open(file.path).use { db ->
        db.execSQL("PRAGMA journal_mode = WAL")
        db.execSQL("PRAGMA synchronous = FULL")
        val tables = schema.getJSONArray("entities")
        for (index in 0 until tables.length()) {
            val table = tables.getJSONObject(index)
            val tableName = table.getString("tableName")
            db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", tableName))
            val indices = table.optJSONArray("indices") ?: org.json.JSONArray()
            for (position in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(position).getString("createSql")
                    .replace("\${TABLE_NAME}", tableName))
            }
        }
        val queries = schema.getJSONArray("setupQueries")
        for (index in 0 until queries.length()) db.execSQL(queries.getString(index))
        db.execSQL("PRAGMA user_version = 54")
        db.prepare("INSERT INTO store_meta VALUES (1, ?, 2, 1, 0, 1, 124)").use {
            it.bindText(1, generation.toString()); it.step()
        }
        db.prepare("INSERT INTO operation_receipt VALUES (?, ?, 1, 1, 124)").use {
            it.bindText(1, UUID.randomUUID().toString()); it.bindText(2, "a".repeat(64)); it.step()
        }
        RootRegistryEpoch.install(db)
        ProjectionEvidenceEpoch.install(db, 44)
        LocalLibraryBindingGuards.install(db)
        LibraryProjectionEpoch.install(db, 39)
        LibraryBrowseEpoch.install(db)
        LibraryGameStateEpoch.install(db)
        existing(db, game)
    }
    return file
}

/** Existing user content a migration must keep: identity, game state, launch, emulator choice and controller. */
private fun existing(db: SQLiteConnection, game: UUID) {
    db.prepare("INSERT INTO game_identity VALUES (?,'local_library',NULL,3,0)").use {
        it.bindText(1, "$game"); it.step()
    }
    db.prepare("INSERT INTO library_game_state VALUES (?,1,0,3,7,8,8)").use { it.bindText(1, "$game"); it.step() }
    db.prepare("INSERT INTO launch_record(launchId,gameId,platformId,emulatorPackage,emulatorVersion,route,state," +
        "failure,returnSurface,returnQuery,createdMillis,sequence,returnedMillis) " +
        "VALUES (?,?,'snes','com.retroarch','1.19.1','retroarch.snes','returned',NULL,'library'," +
        "'Star ✓',1000,1,2000)").use {
        it.bindText(1, "${UUID.randomUUID()}"); it.bindText(2, "$game"); it.step()
    }
    db.prepare("INSERT INTO game_emulator_choice(gameId,routeId,revision) VALUES (?,'snes9x.boot',2)").use {
        it.bindText(1, "$game"); it.step()
    }
    db.execSQL("INSERT INTO controller_layout(controllerDigest,yKeyCode,revision) " +
        "VALUES ('${"b".repeat(64)}',100,3)")
}

private fun version(file: File): Long = BundledSQLiteDriver().open(file.path).use { db ->
    db.prepare("PRAGMA user_version").use { check(it.step()); it.getLong(0) }
}

/** Every row of the existing user tables a migration must keep, as text. */
private fun existingRows(file: File): List<String> = BundledSQLiteDriver().open(file.path).use { db ->
    listOf("SELECT * FROM game_identity ORDER BY gameId", "SELECT * FROM library_game_state ORDER BY gameId",
        "SELECT * FROM launch_record ORDER BY launchId",
        "SELECT gameId,routeId,revision FROM game_emulator_choice ORDER BY gameId",
        "SELECT * FROM controller_layout ORDER BY controllerDigest").flatMap { query ->
        db.prepare(query).use { s ->
            buildList {
                while (s.step()) add((0 until s.getColumnCount()).joinToString("|") {
                    if (s.isNull(it)) "∅" else s.getText(it)
                })
            }
        }
    }
}

private fun count(file: File, table: String): Long = BundledSQLiteDriver().open(file.path).use { db ->
    db.prepare("SELECT COUNT(*) FROM $table").use { check(it.step()); it.getLong(0) }
}

/** Opens [name] once through the store, which stages any migration, and gives the active file. */
private fun migrated(context: Context, name: String): File = runBlocking {
    val store = DurableStore.open(context, name)
    try { store.snapshot() } finally { store.close() }
    DatabaseGenerations.activeFile(context, name)
}

/** Columns, foreign keys and indexes of [table] in [file], in a stable order. */
private fun shape(file: File, table: String): List<String> = BundledSQLiteDriver().open(file.path).use { db ->
    val queries = listOf("PRAGMA table_info($table)", "PRAGMA foreign_key_list($table)",
        "PRAGMA index_list($table)")
    queries.flatMap { query ->
        db.prepare(query).use { s ->
            buildList {
                while (s.step()) add("$query:" + (0 until s.getColumnCount()).joinToString("|") {
                    if (s.isNull(it)) "∅" else s.getText(it)
                })
            }.sorted()
        }
    }
}

/** Throws [message] at [step] once, through the store's own transaction probe. */
private fun failAt(step: TransactionStep, message: String) {
    val armed = AtomicBoolean(true)
    TransactionProbe.onStep = { reached, _ ->
        if (reached == step && armed.compareAndSet(true, false)) error(message)
    }
}

private suspend fun assertNothingWritten(store: DurableStore, game: Game, command: UserGenreRequest,
    before: StoreMeta) {
    assertEquals(UserGenreRead.Absent, genres(store).read(game.id))
    assertEquals(listOf(null, emptyList<String>(), 0L), rows(store, game.id))
    val after = meta(store)
    assertEquals(before.revision, after.revision)
    assertEquals(before.receiptCount, after.receiptCount)
    assertNull(store.assetTransaction { OperationReceipts.find(this, command.operationId) })
    assertNull(genres(store).receipt(command))
}

/** [command]'s write as its own caller job: what it delivered, and what it threw, recorded inside that caller. */
private class Caller {
    lateinit var job: Job
    @Volatile var delivered: UserGenreWrite? = null
    @Volatile var thrown: Throwable? = null
}

private suspend fun publish(fixture: LibraryScanFixture) {
    val verifier = RootScopeProofVerifier { _, _ ->
        RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
    }
    assertEquals(LibraryScanStatus.PreparationFinished,
        fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(fixture.store, verifier) })
            .scanGames())
    val action = (ScanActionMembership.forStore(fixture.store).active() as ScanActionMembershipResult.Found).action
    val source = LibraryProjectionProgress.forTesting(fixture.store, projectionVersion = 2)
    try {
        var result = source.begin(action.actionId)
        repeat(1000) {
            assertTrue("$result", result is LibraryProjectionResult.Found)
            val state = (result as LibraryProjectionResult.Found).state
            if (state.phase == "published") return@repeat
            result = source.advance(UUID.fromString(state.buildId), state.buildRevision)
        }
        assertTrue("$result", result is LibraryProjectionResult.Found && result.state.phase == "published")
    } finally { source.close() }
    assertTrue(LibraryBrowseProgress.forStore(fixture.store, "en-US").publish() is LibraryBrowseResult.Published)
}
