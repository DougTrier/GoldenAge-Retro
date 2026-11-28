/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real disposable-store tests for unified library user genre choices (baseline 300).
 * Covers provider-only genres, empty/reset choices, offline retention, search batch lookups,
 * guarded trigger damage, and receipt replays.
 * Sources AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryGenresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun clearProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    @Test fun providerGenrePresentFalseResetKnownIdsSearchLookupReadback() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        val admitted = write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Genre Game"))), at = 1000)
        assertTrue(admitted.revision > 0)

        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        assertEquals(1L, published.gameCount)
        val linkRev = link(store, game)
        assertTrue(linkRev > 0)

        // 1. Explicitly write known IDs: "action" and "puzzle"
        val knownIds = listOf("action", "puzzle")
        val req1 = request(store, game, linkRev, 0, knownIds)
        val res1 = genres(store).set(req1) as UserGenreWrite.Durable
        assertTrue(res1.revision > 0)

        // Independently assert stored rows
        val storedRows1 = genreRows(store, game)
        assertEquals(true, storedRows1.present)
        assertEquals(knownIds, storedRows1.members)
        assertEquals(linkRev, storedRows1.linkRevision)
        assertEquals(res1.revision, storedRows1.genreRevision)

        // Readback via facade
        val read1 = genres(store).read(game)
        assertEquals(UserGenreRead.Choice(knownIds, GenreWords.VERSION, linkRev, res1.revision, 5000), read1)

        // Search lookup batch
        val stamp1 = UserGenreSearch.stamp(store)
        val batch1 = UserGenreSearch.batch(store, stamp1, listOf(UserGenreLookup(game, linkRev)))
        assertTrue("Genre batch must be Ready", batch1 is UserGenreBatch.Ready)
        (batch1 as UserGenreBatch.Ready).let { batch1 ->
            assertEquals(setOf("action", "puzzle"), batch1.genres[game])
        }

        // 2. Explicit empty choice
        val emptyIds = emptyList<String>()
        val req2 = request(store, game, linkRev, res1.revision, emptyIds)
        val res2 = genres(store).set(req2) as UserGenreWrite.Durable
        assertTrue(res2.revision > res1.revision)

        val storedRows2 = genreRows(store, game)
        assertEquals(true, storedRows2.present)
        assertEquals(emptyList<String>(), storedRows2.members)
        assertEquals(res2.revision, storedRows2.genreRevision)

        val read2 = genres(store).read(game)
        assertEquals(UserGenreRead.Choice(emptyIds, GenreWords.VERSION, linkRev, res2.revision, 5000), read2)

        val stamp2 = UserGenreSearch.stamp(store)
        val batch2 = UserGenreSearch.batch(store, stamp2, listOf(UserGenreLookup(game, linkRev)))
        assertTrue("Genre batch must be Ready", batch2 is UserGenreBatch.Ready)
        (batch2 as UserGenreBatch.Ready).let { batch2 ->
            assertEquals(emptySet<String>(), batch2.genres[game])
        }

        // 3. Null reset choice (inherits, present=false)
        val req3 = request(store, game, linkRev, res2.revision, null)
        val res3 = genres(store).set(req3) as UserGenreWrite.Durable
        assertTrue(res3.revision > res2.revision)

        val storedRows3 = genreRows(store, game)
        assertEquals(false, storedRows3.present)
        assertEquals(emptyList<String>(), storedRows3.members)
        assertEquals(res3.revision, storedRows3.genreRevision)

        val read3 = genres(store).read(game)
        assertEquals(UserGenreRead.Choice(null, GenreWords.VERSION, linkRev, res3.revision, 5000), read3)

        val stamp3 = UserGenreSearch.stamp(store)
        val batch3 = UserGenreSearch.batch(store, stamp3, listOf(UserGenreLookup(game, linkRev)))
        assertTrue("Genre batch must be Ready", batch3 is UserGenreBatch.Ready)
        (batch3 as UserGenreBatch.Ready).let { batch3 ->
            assertEquals(emptySet<String>(), batch3.genres[game])
        }
    }

    @Test fun retainedOfflineGenresAfterRemoteOmission() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Retained Game"))), at = 1000)

        publisher(store).publish()
        val linkRev = link(store, game)

        val initial = genres(store).set(request(store, game, linkRev, 0, listOf("racing"))) as UserGenreWrite.Durable
        assertTrue(initial.revision > 0)

        // Provider omits game and republishes unified library (baseline450): the SAME source's next genuine, nonempty
        // observation advertises a DIFFERENT admitted game and omits the original. An empty Observe is an invalid
        // command (1..64 observations), never an omission.
        val other = UUID.randomUUID()
        write(store, admit(source, configured.revision, other, "group-2", 0, 0, listOf(birthTarget("Other Game"))), at = 2000)
        val otherLink = link(store, other)
        val retainedTargets = targetIds(store, game)
        val retainedIdentity = identityRow(store, game)
        assertEquals("prerequisite: the original game has its one birth target", 1, retainedTargets.size)
        val seen = UUID.randomUUID()
        val omission = listOf(ProviderObservation(seen, other, otherLink, "item-$seen", "Other Game",
            AndroidGameLocator("games.sample", "games.sample.Other", 0), 0))
        assertTrue("the observation omits the original game", omission.none { it.gameId == game })
        write(store, ProviderAction.Observe(source, configured.revision, omission), at = 3000)
        assertEquals("the original target is retained after omission", retainedTargets, targetIds(store, game))
        assertEquals("the original identity is unchanged after omission", retainedIdentity, identityRow(store, game))
        val republished = publisher(store).publish()
        assertTrue("prerequisite: republication ($republished)", republished is UnifiedLibraryPublication.Published)
        assertEquals("the retained original plus the advertised game", 2L,
            (republished as UnifiedLibraryPublication.Published).gameCount)
        assertEquals("the original link is unchanged", linkRev, link(store, game))

        // Retained offline genre edits continue to succeed
        val updated = genres(store).set(request(store, game, linkRev, initial.revision, listOf("role-playing"))) as UserGenreWrite.Durable
        assertTrue(updated.revision > initial.revision)

        val read = genres(store).read(game)
        assertEquals(UserGenreRead.Choice(listOf("role-playing"), GenreWords.VERSION, linkRev, updated.revision, 5000), read)
    }

    @Test fun unpublishedAndMissingProviderIdentityRefuseGenreWriteWithoutMutation() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Unpublished Game"))), at = 1000)

        val linkRev = link(store, game)
        val beforeMeta = meta(store)
        val beforeReceipts = count(store, "user_game_genre_receipt")
        val beforeGenres = count(store, "user_game_genre")

        // 1. Configured and admitted, but not yet published
        val result = genres(store).set(request(store, game, linkRev, 0, listOf("racing")))
        assertEquals(UserGenreWrite.NotPublished, result)
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeReceipts, count(store, "user_game_genre_receipt"))
        assertEquals(beforeGenres, count(store, "user_game_genre"))

        // 2. Unadmitted / missing identity
        val unknownGame = UUID.randomUUID()
        val unknownResult = genres(store).set(request(store, unknownGame, 1L, 0, listOf("racing")))
        assertEquals(UserGenreWrite.IdentityChanged, unknownResult)
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeReceipts, count(store, "user_game_genre_receipt"))
        assertEquals(beforeGenres, count(store, "user_game_genre"))
    }

    @Test fun missingProviderBirthThrowsAndMutatesNothing() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("No Birth Game"))), at = 1000)
        publisher(store).publish()
        val linkRev = link(store, game)

        // Delete birth row using private disposable-database damage helper
        damage(f, "game_library_birth", "DELETE FROM game_library_birth WHERE gameId='$game'")

        val beforeMeta = meta(store)
        val beforeReceipts = count(store, "user_game_genre_receipt")
        val beforeGenres = count(store, "user_game_genre")

        val attempt = runCatching {
            genres(store).set(request(store, game, linkRev, 0, listOf("racing")))
        }
        assertTrue("Missing provider birth must throw: ${attempt.exceptionOrNull()}", attempt.exceptionOrNull() is IllegalStateException)
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeReceipts, count(store, "user_game_genre_receipt"))
        assertEquals(beforeGenres, count(store, "user_game_genre"))
    }

    @Test fun aliasTombstoneAndLinkMismatchRefuseWithoutMutation() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Check Game"))), at = 1000)
        publisher(store).publish()
        val linkRev = link(store, game)

        val beforeMeta = meta(store)
        val beforeReceipts = count(store, "user_game_genre_receipt")
        val beforeGenres = count(store, "user_game_genre")

        // 1. Link mismatch
        assertEquals(UserGenreWrite.IdentityChanged, genres(store).set(request(store, game, linkRev + 1, 0, listOf("racing"))))
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeReceipts, count(store, "user_game_genre_receipt"))
        assertEquals(beforeGenres, count(store, "user_game_genre"))

        // 2. Alias identity
        val alias = identity(store, canonical = game.toString())
        assertEquals(UserGenreWrite.IdentityChanged, genres(store).set(request(store, alias.id, alias.link, 0, listOf("racing"))))
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeReceipts, count(store, "user_game_genre_receipt"))
        assertEquals(beforeGenres, count(store, "user_game_genre"))

        // 3. Tombstone identity
        val tombstoned = identity(store, tombstoned = 1)
        assertEquals(UserGenreWrite.IdentityChanged, genres(store).set(request(store, tombstoned.id, tombstoned.link, 0, listOf("racing"))))
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeReceipts, count(store, "user_game_genre_receipt"))
        assertEquals(beforeGenres, count(store, "user_game_genre"))
    }

    @Test fun exactReceiptReplayAfterLaterEditsSourceChangesAndOperationReuse() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Replay Game"))), at = 1000)
        publisher(store).publish()
        val linkRev = link(store, game)

        val opId = UUID.randomUUID()
        val cmd = request(store, game, linkRev, 0, listOf("action"), operation = opId)
        val firstResult = genres(store).set(cmd) as UserGenreWrite.Durable
        assertTrue(firstResult.revision > 0)

        // Later edit advances store revision
        val laterEdit = genres(store).set(request(store, game, linkRev, firstResult.revision, listOf("puzzle"))) as UserGenreWrite.Durable
        assertTrue(laterEdit.revision > firstResult.revision)

        // Source observation change advances source revision
        val newTarget = birthTarget("Replay Game Extra")
        write(store, ProviderAction.Observe(source, configured.revision, listOf(ProviderObservation(newTarget.targetId, game, linkRev, newTarget.itemId, newTarget.observedLabel, newTarget.locator, 0))))

        // Exact replay re-answers with original revision
        val replay = genres(store).set(cmd)
        assertEquals(firstResult, replay)
        assertEquals(firstResult, genres(store).receipt(cmd))

        // Operation ID reuse with different payload refuses
        val reusedCmd = cmd.copy(genreIds = listOf("shooter"))
        val reusedResult = genres(store).set(reusedCmd)
        assertEquals(UserGenreWrite.OperationIdReused, reusedResult)
        assertNull(genres(store).receipt(reusedCmd))
    }

    // Helpers

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking {
        withLibraryScanFixture(test)
    }

    private fun publisher(store: DurableStore) = UnifiedLibraryPublicationProgress.forStore(store, "en-US")

    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = store.assetTransaction { it }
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

    private suspend fun request(store: DurableStore, game: UUID, link: Long, expected: Long, ids: Collection<String>?,
        operation: UUID = UUID.randomUUID(), epoch: Long? = null, at: Long = 5_000): UserGenreRequest {
        val snapshot = store.snapshot()
        return UserGenreRequest(snapshot.generation, epoch ?: snapshot.epoch, operation, game, link, expected,
            GenreWords.VERSION, ids, at)
    }

    private fun genres(store: DurableStore) = UserGameGenres.forTesting(store)

    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }

    private suspend fun link(store: DurableStore, game: UUID): Long = store.assetTransaction {
        usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
            it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
        }
    }

    private suspend fun count(store: DurableStore, table: String): Long = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) }
    }

    private data class StoredGenreData(val present: Boolean, val linkRevision: Long, val genreRevision: Long, val members: List<String>)

    private suspend fun genreRows(store: DurableStore, game: UUID): StoredGenreData = store.assetTransaction {
        val master = usePrepared("SELECT present,identityLinkRevision,genreRevision FROM user_game_genre WHERE gameId=?") { s ->
            s.bindText(1, game.toString())
            check(s.step()) { "Missing user_game_genre row" }
            Triple(s.getLong(0) == 1L, s.getLong(1), s.getLong(2))
        }
        val members = usePrepared("SELECT genreId FROM user_game_genre_member WHERE gameId=? ORDER BY genreId") { s ->
            s.bindText(1, game.toString())
            buildList { while (s.step()) add(s.getText(0)) }
        }
        StoredGenreData(master.first, master.second, master.third, members)
    }

    /** Every retained provider target of [game], in ID order. */
    private suspend fun targetIds(store: DurableStore, game: UUID): List<String> = store.assetTransaction {
        usePrepared("SELECT targetId FROM game_provider_target WHERE gameId=? ORDER BY targetId") { s ->
            s.bindText(1, game.toString()); buildList { while (s.step()) add(s.getText(0)) }
        }
    }

    /** [game]'s identity row exactly as stored. */
    private suspend fun identityRow(store: DurableStore, game: UUID): List<String?> = store.assetTransaction {
        usePrepared("SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity WHERE gameId=?") { s ->
            s.bindText(1, game.toString()); check(s.step())
            (0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) }
        }
    }

    private data class SyntheticGame(val id: UUID, val link: Long)

    private suspend fun identity(store: DurableStore, canonical: String? = null, link: Long = 1, tombstoned: Int = 0): SyntheticGame {
        val id = UUID.randomUUID()
        store.assetTransaction {
            usePrepared("INSERT INTO game_identity VALUES (?,'local_library',?,?,?)") {
                it.bindText(1, id.toString())
                if (canonical == null) it.bindNull(2) else it.bindText(2, canonical)
                it.bindLong(3, link); it.bindLong(4, tombstoned.toLong()); it.step()
            }
        }
        return SyntheticGame(id, link)
    }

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
}
