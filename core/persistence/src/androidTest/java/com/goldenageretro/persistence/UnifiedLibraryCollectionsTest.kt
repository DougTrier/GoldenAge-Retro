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
 * Real disposable-store tests for unified library collection integration (baseline 300).
 * Tests provider-only and local+provider collection memberships, offline retention,
 * guarded trigger damage, receipt replays, and scope queries.
 * Sources AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryCollectionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun clearProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    @Test fun providerOnlyAddReaffirmRemoveCollection() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        val target = birthTarget("Provider Title")
        val admitted = write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(target)), at = 1000)
        assertTrue(admitted.revision > 0)

        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        assertEquals(1L, published.gameCount)
        val linkRev = link(store, game)
        assertTrue(linkRev > 0)

        val collectionId = UUID.randomUUID()
        val created = collections(store).execute(command(store, collectionId, CollectionAction.CREATE, 0, "Provider Hits", 0)) as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, created.outcome)

        // Add
        val added = collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, 0, game = game, present = true, link = linkRev)) as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, added.outcome)
        assertEquals(listOf(collectionId.toString(), game.toString(), linkRev.toString(), "1", added.revision.toString()), memberRaw(store, collectionId, game))

        // Reaffirm
        val reaffirmed = collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, added.revision, game = game, present = true, link = linkRev)) as CollectionWrite.Durable
        assertTrue(reaffirmed.revision > added.revision)
        assertEquals(CollectionOutcome.APPLIED, reaffirmed.outcome)
        assertEquals(listOf(collectionId.toString(), game.toString(), linkRev.toString(), "1", reaffirmed.revision.toString()), memberRaw(store, collectionId, game))

        // Remove
        val removed = collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, reaffirmed.revision, game = game, present = false, link = linkRev)) as CollectionWrite.Durable
        assertTrue(removed.revision > reaffirmed.revision)
        assertEquals(CollectionOutcome.APPLIED, removed.outcome)
        assertEquals(listOf(collectionId.toString(), game.toString(), linkRev.toString(), "0", removed.revision.toString()), memberRaw(store, collectionId, game))
    }

    @Test fun ordinaryLocalAndSharedUuidGamesCanBeMembers() = withStore { f ->
        f.roots(1)
        publishSource(f)
        publishBrowse(f)

        val cards = (LibraryBrowseReader.forStore(f.store, "en-US").begin() as LibraryBrowseRead.Page).cards
        assertEquals(1, cards.size)
        val localGame = cards.single().gameId
        val localLink = link(f.store, localGame)

        val source = UUID.randomUUID()
        val configured = configure(f.store, source)
        write(f.store, ProviderAction.Observe(source, configured.revision, listOf(observation(localGame, "games.local.Main", localLink))))

        val providerOnlyGame = UUID.randomUUID()
        write(f.store, admit(source, configured.revision, providerOnlyGame, "group-2", 0, 0, listOf(birthTarget("Other"))), at = 2000)

        val published = publisher(f.store).publish() as UnifiedLibraryPublication.Published
        assertEquals(2L, published.gameCount)

        val collectionId = UUID.randomUUID()
        val created = collections(f.store).execute(command(f.store, collectionId, CollectionAction.CREATE, 0, "Mixed Library", 0)) as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, created.outcome)

        val addLocal = collections(f.store).execute(command(f.store, collectionId, CollectionAction.MEMBER, 0, game = localGame, present = true, link = localLink)) as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, addLocal.outcome)
        assertEquals(listOf(collectionId.toString(), localGame.toString(), localLink.toString(), "1", addLocal.revision.toString()), memberRaw(f.store, collectionId, localGame))

        val providerLink = link(f.store, providerOnlyGame)
        val addProvider = collections(f.store).execute(command(f.store, collectionId, CollectionAction.MEMBER, 0, game = providerOnlyGame, present = true, link = providerLink)) as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, addProvider.outcome)
        assertEquals(listOf(collectionId.toString(), providerOnlyGame.toString(), providerLink.toString(), "1", addProvider.revision.toString()), memberRaw(f.store, collectionId, providerOnlyGame))
    }

    @Test fun retainedOfflineMembershipAfterRemoteOmission() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Game A"))), at = 1000)

        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        assertEquals(1L, published.gameCount)
        val linkRev = link(store, game)

        val collectionId = UUID.randomUUID()
        collections(store).execute(command(store, collectionId, CollectionAction.CREATE, 0, "Offline Set", 0))
        val added = collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, 0, game = game, present = true, link = linkRev)) as CollectionWrite.Durable

        // Remote omission (baseline450): the SAME source's next genuine, nonempty observation advertises a DIFFERENT
        // admitted game and omits the original one. An empty Observe is an invalid command (1..64), never an omission.
        val other = UUID.randomUUID()
        write(store, admit(source, configured.revision, other, "group-2", 0, 0, listOf(birthTarget("Game Z"))), at = 2000)
        val otherLink = link(store, other)
        val retainedTargets = targetIds(store, game)
        val retainedIdentity = identityRow(store, game)
        assertEquals("prerequisite: the original game has its one birth target", 1, retainedTargets.size)
        val omission = listOf(observation(other, "games.sample.Other", otherLink))
        assertTrue("the observation omits the original game", omission.none { it.gameId == game })
        write(store, ProviderAction.Observe(source, configured.revision, omission), at = 3000)
        assertEquals("the original target is retained after omission", retainedTargets, targetIds(store, game))
        assertEquals("the original identity is unchanged after omission", retainedIdentity, identityRow(store, game))
        val nextPub = publisher(store).publish() as UnifiedLibraryPublication.Published
        // Oracle correction 1 -> 2: the retained original game plus the independently admitted, advertised game.
        assertEquals(2L, nextPub.gameCount)
        assertEquals("the original link is unchanged", linkRev, link(store, game))

        // Reaffirming and removing work offline
        val reaffirmed = collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, added.revision, game = game, present = true, link = linkRev)) as CollectionWrite.Durable
        assertTrue(reaffirmed.revision > added.revision)
        assertEquals("1", memberRaw(store, collectionId, game)!![3])

        val removed = collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, reaffirmed.revision, game = game, present = false, link = linkRev)) as CollectionWrite.Durable
        assertTrue(removed.revision > reaffirmed.revision)
        assertEquals("0", memberRaw(store, collectionId, game)!![3])
    }

    @Test fun unpublishedAndMissingProviderIdentityRefuseNewlyAddingWithoutMutation() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Game B"))), at = 1000)

        val linkRev = link(store, game)
        val collectionId = UUID.randomUUID()
        collections(store).execute(command(store, collectionId, CollectionAction.CREATE, 0, "Test Coll", 0))

        val beforeMeta = meta(store)
        val beforeMembers = count(store, "library_collection_member")
        val beforeReceipts = count(store, "library_collection_receipt")

        // 1. Configured and admitted, but unpublished: newly adding is refused
        val refusal = collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, 0, game = game, present = true, link = linkRev))
        assertEquals(CollectionWrite.NotPublished, refusal)
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeMembers, count(store, "library_collection_member"))
        assertEquals(beforeReceipts, count(store, "library_collection_receipt"))

        // 2. Unadmitted / missing identity: refused without mutation
        val unknownGame = UUID.randomUUID()
        val unknownRefusal = collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, 0, game = unknownGame, present = true, link = 1L))
        assertEquals(CollectionWrite.IdentityChanged, unknownRefusal)
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeMembers, count(store, "library_collection_member"))
        assertEquals(beforeReceipts, count(store, "library_collection_receipt"))
    }

    @Test fun missingProviderBirthThrowsAndMutatesNothing() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Game C"))), at = 1000)
        publisher(store).publish()
        val linkRev = link(store, game)

        val collectionId = UUID.randomUUID()
        collections(store).execute(command(store, collectionId, CollectionAction.CREATE, 0, "Birth Test", 0))

        // Delete birth via guarded damage helper
        damage(f, "game_library_birth", "DELETE FROM game_library_birth WHERE gameId='$game'")

        val beforeMeta = meta(store)
        val beforeMembers = count(store, "library_collection_member")
        val beforeReceipts = count(store, "library_collection_receipt")

        val attempt = runCatching {
            collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, 0, game = game, present = true, link = linkRev))
        }
        assertTrue("Missing provider birth must throw: ${attempt.exceptionOrNull()}", attempt.exceptionOrNull() is IllegalStateException)
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeMembers, count(store, "library_collection_member"))
        assertEquals(beforeReceipts, count(store, "library_collection_receipt"))
    }

    @Test fun aliasTombstoneAndLinkMismatchRefuseWithoutMutation() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Game D"))), at = 1000)
        publisher(store).publish()
        val linkRev = link(store, game)

        val collectionId = UUID.randomUUID()
        collections(store).execute(command(store, collectionId, CollectionAction.CREATE, 0, "Authority Checks", 0))

        val beforeMeta = meta(store)
        val beforeMembers = count(store, "library_collection_member")
        val beforeReceipts = count(store, "library_collection_receipt")

        // 1. Link mismatch
        assertEquals(CollectionWrite.IdentityChanged, collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, 0, game = game, present = true, link = linkRev + 1)))
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeMembers, count(store, "library_collection_member"))
        assertEquals(beforeReceipts, count(store, "library_collection_receipt"))

        // 2. Alias identity
        val alias = identity(store, canonical = game.toString())
        assertEquals(CollectionWrite.IdentityChanged, collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, 0, game = alias.id, present = true, link = alias.link)))
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeMembers, count(store, "library_collection_member"))
        assertEquals(beforeReceipts, count(store, "library_collection_receipt"))

        // 3. Tombstone identity
        val tombstoned = identity(store, tombstoned = 1)
        assertEquals(CollectionWrite.IdentityChanged, collections(store).execute(command(store, collectionId, CollectionAction.MEMBER, 0, game = tombstoned.id, present = true, link = tombstoned.link)))
        assertEquals(beforeMeta.revision, meta(store).revision)
        assertEquals(beforeMembers, count(store, "library_collection_member"))
        assertEquals(beforeReceipts, count(store, "library_collection_receipt"))
    }

    @Test fun exactReceiptReplayAfterLaterEditsSourceChangesAndOperationReuse() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group-1", 0, 0, listOf(birthTarget("Game E"))), at = 1000)
        publisher(store).publish()
        val linkRev = link(store, game)

        val collectionId = UUID.randomUUID()
        val created = collections(store).execute(command(store, collectionId, CollectionAction.CREATE, 0, "Replay Test", 0)) as CollectionWrite.Durable
        assertEquals("prerequisite: CREATE applied", CollectionOutcome.APPLIED, created.outcome)

        val opId = UUID.randomUUID()
        val addCmd = command(store, collectionId, CollectionAction.MEMBER, 0, game = game, present = true, link = linkRev, operation = opId)
        val firstResult = collections(store).execute(addCmd) as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, firstResult.outcome)

        // Later edit: change collection position. Field revisions are independent: ORDER expects the collection's
        // current ORDER field revision (set by CREATE and untouched by the MEMBER add), never 0 or the member revision.
        val orderRevision = (collections(store).get(collectionId) as CollectionOneRead.Ready).view.orderRevision
        assertEquals("prerequisite: the ORDER field revision is CREATE's", created.revision, orderRevision)
        val positionChange = collections(store).execute(command(store, collectionId, CollectionAction.ORDER, orderRevision, position = 7)) as CollectionWrite.Durable
        assertTrue(positionChange.revision > firstResult.revision)

        // Source observation change: observe a new target
        val newTarget = birthTarget("Game E - Extra")
        write(store, ProviderAction.Observe(source, configured.revision, listOf(ProviderObservation(newTarget.targetId, game, linkRev, newTarget.itemId, newTarget.observedLabel, newTarget.locator, 0))))

        // Exact replay returns original receipt result
        val replay = collections(store).execute(addCmd)
        assertEquals(firstResult, replay)
        assertEquals(firstResult, collections(store).receipt(addCmd))

        // Operation ID reuse with different payload refuses
        val reusedCmd = addCmd.copy(present = false)
        val reusedResult = collections(store).execute(reusedCmd)
        assertEquals(CollectionWrite.OperationIdReused, reusedResult)
        assertNull(collections(store).receipt(reusedCmd))
    }

    @Test fun exactSelectedCollectionSqlIncludesOnlyThatCanonicalUuidLinkAndExcludesAnotherSameLabelRelease() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val gameA = UUID.randomUUID()
        val gameB = UUID.randomUUID()
        write(store, admit(source, configured.revision, gameA, "group-a", 0, 0, listOf(birthTarget("Twin Match"))), at = 1000)
        write(store, admit(source, configured.revision, gameB, "group-b", 0, 0, listOf(birthTarget("Twin Match"))), at = 2000)

        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        assertEquals(2L, published.gameCount)
        val linkA = link(store, gameA)
        val linkB = link(store, gameB)

        val coll1 = UUID.randomUUID()
        val coll2 = UUID.randomUUID()
        collections(store).execute(command(store, coll1, CollectionAction.CREATE, 0, "Collection 1", 0))
        collections(store).execute(command(store, coll2, CollectionAction.CREATE, 0, "Collection 2", 1))

        // Add gameA to coll1 only, gameB to coll2 only
        collections(store).execute(command(store, coll1, CollectionAction.MEMBER, 0, game = gameA, present = true, link = linkA))
        collections(store).execute(command(store, coll2, CollectionAction.MEMBER, 0, game = gameB, present = true, link = linkB))

        val selector1 = LibraryCollectionSelector(coll1)
        val selector2 = LibraryCollectionSelector(coll2)

        val sql1 = "SELECT e.gameId FROM unified_library_entry e JOIN game_identity i ON i.gameId=e.gameId " +
            "WHERE e.indexId=? AND (${LibraryCollectionScopeQueries.predicate(selector1)})"
        val rows1 = store.assetTransaction {
            usePrepared(sql1) { s ->
                s.bindText(1, published.indexId.toString())
                LibraryCollectionScopeQueries.bind(s, 2, selector1)
                buildList { while (s.step()) add(s.getText(0)) }
            }
        }
        assertEquals(listOf(gameA.toString()), rows1)

        val sql2 = "SELECT e.gameId FROM unified_library_entry e JOIN game_identity i ON i.gameId=e.gameId " +
            "WHERE e.indexId=? AND (${LibraryCollectionScopeQueries.predicate(selector2)})"
        val rows2 = store.assetTransaction {
            usePrepared(sql2) { s ->
                s.bindText(1, published.indexId.toString())
                LibraryCollectionScopeQueries.bind(s, 2, selector2)
                buildList { while (s.step()) add(s.getText(0)) }
            }
        }
        assertEquals(listOf(gameB.toString()), rows2)
    }

    @Test fun staleCollectionProofRefusesAfterNormalCommandAdvance() = withStore { f ->
        val store = f.store
        val collectionId = UUID.randomUUID()
        val created = collections(store).execute(command(store, collectionId, CollectionAction.CREATE, 0, "Initial Name", 0)) as CollectionWrite.Durable

        val selector = LibraryCollectionSelector(collectionId)
        val proof = store.assetTransaction { meta ->
            LibraryCollectionScopeQueries.read(this, meta, selector)
        }
        assertNotNull(proof)

        // Advance via a normal command (NAME edit), without touching triggers directly
        val renamed = collections(store).execute(command(store, collectionId, CollectionAction.NAME, created.revision, "Advanced Name")) as CollectionWrite.Durable
        assertTrue(renamed.revision > created.revision)

        // Verify the old proof fails with Changed
        val failure = runCatching {
            store.assetTransaction { meta ->
                LibraryCollectionScopeQueries.verify(this, meta, proof)
            }
        }
        assertTrue(failure.exceptionOrNull() is LibraryCollectionScopeQueries.Changed)
    }

    // Fixture helper methods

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

    private fun observation(game: UUID, activity: String, link: Long = 1): ProviderObservation {
        val target = UUID.randomUUID()
        return ProviderObservation(target, game, link, "item-$target", "Local title", AndroidGameLocator("games.local", activity, 0), 0)
    }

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

    private suspend fun command(store: DurableStore, id: UUID, action: CollectionAction, expected: Long,
        name: String? = null, position: Long? = null, active: Boolean? = null, game: UUID? = null,
        present: Boolean? = null, link: Long? = null, operation: UUID = UUID.randomUUID(),
        epoch: Long? = null, at: Long = 7_000): CollectionCommand {
        val snapshot = store.snapshot()
        return CollectionCommand(snapshot.generation, epoch ?: snapshot.epoch, operation, id, action, expected, at,
            name, position, active, game, link, present)
    }

    private fun collections(store: DurableStore) = LibraryCollections.forTesting(store)

    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }

    private suspend fun link(store: DurableStore, game: UUID): Long = store.assetTransaction {
        usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
            it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
        }
    }

    private suspend fun count(store: DurableStore, table: String): Long = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) }
    }

    private suspend fun memberRaw(store: DurableStore, id: UUID, game: UUID): List<String?>? = store.assetTransaction {
        usePrepared("SELECT collectionId,gameId,identityLinkRevision,present,revision FROM library_collection_member " +
            "WHERE collectionId=? AND gameId=?") { s ->
            s.bindText(1, id.toString()); s.bindText(2, game.toString())
            if (!s.step()) null else (0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) }
        }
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
