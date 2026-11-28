/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Durable custom collection writes (baseline 286; INV-04/07/89–96/117/155/370) through the real facade, store and
 * qualified caller-bound writer: one owned field or member pair per command, independent field revisions, exact
 * typed and shared receipts, stable UUID identities and memberships kept apart from sources and other user state.
 * Uniquely named disposable stores with synthetic games only; expectations are written from the contract.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionWritesTest {
    @After fun resetProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    private fun withStore(test: suspend (DurableStore) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture -> test(fixture.store) }
    }

    /** A store whose library publishes [roots] synthetic games, each a canonical local-library identity. */
    private fun withGames(roots: Int = 1,
        test: suspend (LibraryScanFixture, List<CollectionWriteGame>) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.separateAuthorities = roots > 1
            fixture.roots(roots)
            publish(fixture)
            val cards = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as LibraryBrowseRead.Page).cards
            assertEquals(roots, cards.size)
            test(fixture, cards.map { CollectionWriteGame(it.gameId, link(fixture.store, it.gameId)) })
        }
    }

    private suspend fun command(store: DurableStore, id: UUID, action: CollectionAction, expected: Long,
        name: String? = null, position: Long? = null, active: Boolean? = null, game: CollectionWriteGame? = null,
        present: Boolean? = null, link: Long? = game?.link, operation: UUID = UUID.randomUUID(),
        epoch: Long? = null, at: Long = 7_000): CollectionCommand {
        val snapshot = store.snapshot()
        return CollectionCommand(snapshot.generation, epoch ?: snapshot.epoch, operation, id, action, expected, at,
            name, position, active, game?.id, if (game == null) null else link, present)
    }

    private suspend fun create(store: DurableStore, name: String = "Couch co-op", position: Long = 0,
        id: UUID = UUID.randomUUID()): Pair<UUID, CollectionWrite.Durable> {
        val result = collections(store).execute(command(store, id, CollectionAction.CREATE, 0, name, position))
        return id to (result as CollectionWrite.Durable)
    }

    // Create and names.

    @Test fun collectionsAreDurableAndDuplicateNamesStaySeparateIdentities() = withStore { store ->
        val before = meta(store)
        val (first, one) = create(store, "Favorites of 1998")
        val (second, two) = create(store, "Favorites of 1998", position = 1)
        assertEquals(CollectionWrite.Durable(one.operationId, before.revision + 1, CollectionOutcome.APPLIED), one)
        assertEquals(CollectionWrite.Durable(two.operationId, before.revision + 2, CollectionOutcome.APPLIED), two)
        assertNotEquals(first, second)
        val r1 = before.revision + 1
        assertEquals(listOf("$first", "Favorites of 1998", "Favorites of 1998", "$r1", "$r1", "$r1", "0", "$r1", "1",
            "$r1", "7000"), collectionRaw(store, first))
        assertEquals("Favorites of 1998", collectionRaw(store, second)!![1])
        assertEquals(2L, count(store, "library_collection"))
        assertEquals(2L, count(store, "library_collection_receipt"))
        assertEquals(before.revision + 2, meta(store).revision)
    }

    @Test fun aCollectionIdentityIsNeverReusedEvenWhenInactive() = withStore { store ->
        val (id, created) = create(store)
        assertEquals(CollectionWrite.Conflict(created.revision),
            collections(store).execute(command(store, id, CollectionAction.CREATE, 0, "Again", 3)))
        val off = collections(store).execute(command(store, id, CollectionAction.ACTIVE, created.revision,
            active = false)) as CollectionWrite.Durable
        assertEquals(CollectionWrite.Conflict(off.revision),
            collections(store).execute(command(store, id, CollectionAction.CREATE, 0, "Again", 3)))
        assertEquals("Couch co-op", collectionRaw(store, id)!![1])
    }

    @Test fun malformedCommandsAreRefusedBeforeAnyWrite() = withStore { store ->
        val (id, created) = create(store)
        val before = meta(store)
        val fresh = UUID.randomUUID()
        val invalid = listOf(
            command(store, fresh, CollectionAction.CREATE, 0, "", 0),
            command(store, fresh, CollectionAction.CREATE, 0, "   ", 0),
            command(store, fresh, CollectionAction.CREATE, 0, " Padded", 0),
            command(store, fresh, CollectionAction.CREATE, 0, "Two\nlines", 0),
            command(store, fresh, CollectionAction.CREATE, 0, "Tab\tin", 0),
            command(store, fresh, CollectionAction.CREATE, 0, "x".repeat(257), 0),
            command(store, fresh, CollectionAction.CREATE, 0, "\uD83C", 0),
            command(store, fresh, CollectionAction.CREATE, 0, "Name", null),
            command(store, fresh, CollectionAction.CREATE, 0, "Name", -1),
            command(store, fresh, CollectionAction.CREATE, 0, "Name", Long.MAX_VALUE),
            command(store, fresh, CollectionAction.CREATE, 1, "Name", 0),
            command(store, fresh, CollectionAction.CREATE, 0, "Name", 0, active = true),
            command(store, id, CollectionAction.NAME, created.revision, "\uDC00 lone"),
            command(store, id, CollectionAction.NAME, created.revision, "é".repeat(513)),
            command(store, id, CollectionAction.NAME, created.revision, null),
            command(store, id, CollectionAction.NAME, created.revision, "Ok", position = 1),
            command(store, id, CollectionAction.ORDER, created.revision, position = null),
            command(store, id, CollectionAction.ACTIVE, created.revision),
            command(store, id, CollectionAction.ORDER, -1, position = 1),
            command(store, id, CollectionAction.ORDER, created.revision, position = 1, epoch = 0),
            command(store, id, CollectionAction.ORDER, created.revision, position = 1, at = -1),
        )
        for (request in invalid) {
            assertEquals("$request", CollectionWrite.InvalidCommand, collections(store).execute(request))
            assertNull(collections(store).receipt(request))
        }
        assertEquals(before.revision, meta(store).revision)
        assertEquals(1L, count(store, "library_collection"))
    }

    @Test fun aValidNameIsDurableAndAnInvalidOneOnlyRetainsItsDraft() = withStore { store ->
        val (id, created) = create(store, "Racing")
        val renamed = collections(store).execute(command(store, id, CollectionAction.NAME, created.revision,
            "Racing night")) as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, renamed.outcome)
        var raw = collectionRaw(store, id)!!
        assertEquals(listOf("Racing night", "Racing night", "${renamed.revision}", "${renamed.revision}",
            "${renamed.revision}"), raw.subList(1, 6))
        for (draft in listOf("", "  ", "Half\u0007typed", " trailing ", "two\nlines")) {
            val expected = requireNotNull(collectionRaw(store, id)!![4]) { "stored draft revision" }.toLong()
            val kept = collections(store).execute(command(store, id, CollectionAction.NAME, expected, draft))
                as CollectionWrite.Durable
            assertEquals(draft, CollectionOutcome.DRAFT_RETAINED, kept.outcome)
            raw = collectionRaw(store, id)!!
            assertEquals("the durable name and its revision stay", listOf("Racing night", "${renamed.revision}"),
                listOf(raw[1], raw[3]))
            assertEquals("the raw draft is kept exactly", draft, raw[2])
            assertEquals(listOf("${kept.revision}", "${kept.revision}"), listOf(raw[4], raw[5]))
        }
    }

    // Revisions.

    @Test fun fieldRevisionsAreIndependentAndAStaleOneConflicts() = withStore { store ->
        val (id, created) = create(store)
        val named = collections(store).execute(command(store, id, CollectionAction.NAME, created.revision, "Party"))
            as CollectionWrite.Durable
        // Order and activity still expect their own untouched revisions.
        val ordered = collections(store).execute(command(store, id, CollectionAction.ORDER, created.revision,
            position = 5)) as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, ordered.outcome)
        val raw = collectionRaw(store, id)!!
        assertEquals("name revision untouched by order", "${named.revision}", raw[3])
        assertEquals(listOf("${ordered.revision}", "5", "${ordered.revision}"), listOf(raw[5], raw[6], raw[7]))
        assertEquals("active revision untouched", "${created.revision}", raw[9])
        assertEquals(CollectionWrite.Conflict(named.revision),
            collections(store).execute(command(store, id, CollectionAction.NAME, created.revision, "Stale")))
        assertEquals(CollectionWrite.Conflict(ordered.revision),
            collections(store).execute(command(store, id, CollectionAction.ORDER, created.revision, position = 9)))
        assertEquals("Party", collectionRaw(store, id)!![1])
    }

    @Test fun anExplicitReaffirmationAdvancesItsOwnFieldOnly() = withStore { store ->
        val (id, created) = create(store, "Puzzle", position = 4)
        val again = collections(store).execute(command(store, id, CollectionAction.ORDER, created.revision,
            position = 4)) as CollectionWrite.Durable
        assertTrue(again.revision > created.revision)
        val sameName = collections(store).execute(command(store, id, CollectionAction.NAME, created.revision,
            "Puzzle")) as CollectionWrite.Durable
        val raw = collectionRaw(store, id)!!
        val named = "${sameName.revision}"
        assertEquals(listOf("Puzzle", "Puzzle", named, named, named, "4", "${again.revision}"), raw.subList(1, 8))
    }

    @Test fun aMissingCollectionIsNotFoundNotCreated() = withStore { store ->
        val missing = UUID.randomUUID()
        val before = meta(store)
        assertEquals(CollectionWrite.NotFound,
            collections(store).execute(command(store, missing, CollectionAction.NAME, 1, "Nope")))
        assertEquals(CollectionWrite.NotFound,
            collections(store).execute(command(store, missing, CollectionAction.ORDER, 1, position = 1)))
        assertEquals(before.revision, meta(store).revision)
        assertNull(collectionRaw(store, missing))
    }

    // Generation, epoch and receipts.

    @Test fun aWrongGenerationOrEpochWritesNothing() = withStore { store ->
        val (id, created) = create(store)
        val before = meta(store)
        val order = command(store, id, CollectionAction.ORDER, created.revision, position = 2)
        assertEquals(CollectionWrite.WrongGeneration,
            collections(store).execute(order.copy(generation = UUID.randomUUID())))
        assertEquals(CollectionWrite.OutcomeExpired, collections(store).execute(order.copy(epoch = order.epoch + 1)))
        store.assetTransaction {
            usePrepared("UPDATE store_meta SET epoch=?, retiredThrough=? WHERE id=1") {
                it.bindLong(1, before.epoch + 1); it.bindLong(2, before.epoch); it.step()
            }
        }
        assertEquals("a retired epoch", CollectionWrite.OutcomeExpired, collections(store).execute(order))
        assertEquals("0", collectionRaw(store, id)!![6])
        assertEquals(before.revision, meta(store).revision)
        assertEquals(1L, count(store, "library_collection_receipt"))
    }

    @Test fun anExactReplayIsTheOriginalReceiptAndAChangedCommandIsReuse() = withStore { store ->
        val (id, created) = create(store)
        val order = command(store, id, CollectionAction.ORDER, created.revision, position = 3)
        val first = collections(store).execute(order) as CollectionWrite.Durable
        val later = collections(store).execute(command(store, id, CollectionAction.ORDER, first.revision,
            position = 8)) as CollectionWrite.Durable
        assertEquals("the replay answers with its own revision", first, collections(store).execute(order))
        assertEquals(first, collections(store).receipt(order))
        assertEquals("8", collectionRaw(store, id)!![6])
        assertEquals(CollectionWrite.OperationIdReused, collections(store).execute(order.copy(position = 4)))
        assertEquals(CollectionWrite.OperationIdReused,
            collections(store).execute(order.copy(committedAtMillis = 7_001)))
        assertNull(collections(store).receipt(order.copy(position = 4)))
        assertEquals(later.revision, meta(store).revision)
    }

    @Test fun anotherSubsystemsOperationIsNeverAnsweredAsACollectionReceipt() = withStore { store ->
        val (id, created) = create(store)
        val snapshot = store.snapshot()
        val shared = UUID.randomUUID()
        assertTrue(store.edit(EditCommand(snapshot.generation, snapshot.epoch, shared, "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))) is EditResult.Durable)
        val order = command(store, id, CollectionAction.ORDER, created.revision, position = 1, operation = shared)
        val before = meta(store)
        assertEquals(CollectionWrite.OperationIdReused, collections(store).execute(order))
        assertNull(collections(store).receipt(order))
        assertEquals(before.revision, meta(store).revision)
        assertEquals("0", collectionRaw(store, id)!![6])
    }

    @Test fun sharedReceiptRotationExpiresWithoutAnEditAndRemovesTypedReceipts() = withStore { store ->
        val (id, created) = create(store)
        val epoch = meta(store).epoch
        store.assetTransaction { execSQL("UPDATE store_meta SET receiptCount=50000 WHERE id=1") }
        assertEquals(CollectionWrite.OutcomeExpired, collections(store).execute(command(store, id,
            CollectionAction.ORDER, created.revision, position = 2, epoch = epoch)))
        assertEquals(epoch + 1, meta(store).epoch)
        assertEquals(0L, count(store, "library_collection_receipt"))
        assertEquals("the collection itself is kept", "Couch co-op", collectionRaw(store, id)!![1])
        assertEquals("0", collectionRaw(store, id)!![6])
    }

    // Membership.

    @Test fun membershipAddRemoveAndReaddKeepItsPairRevision() = withGames { fixture, (game) ->
        val store = fixture.store
        val (id, _) = create(store)
        val added = collections(store).execute(command(store, id, CollectionAction.MEMBER, 0, game = game,
            present = true)) as CollectionWrite.Durable
        assertEquals(listOf("$id", "${game.id}", "${game.link}", "1", "${added.revision}"),
            memberRaw(store, id, game.id))
        val removed = collections(store).execute(command(store, id, CollectionAction.MEMBER, added.revision,
            game = game, present = false)) as CollectionWrite.Durable
        assertEquals("an absent pair is retained with its revision",
            listOf("$id", "${game.id}", "${game.link}", "0", "${removed.revision}"), memberRaw(store, id, game.id))
        assertEquals("a stale re-add cannot reset the pair", CollectionWrite.Conflict(removed.revision),
            collections(store).execute(command(store, id, CollectionAction.MEMBER, 0, game = game, present = true)))
        val readded = collections(store).execute(command(store, id, CollectionAction.MEMBER, removed.revision,
            game = game, present = true)) as CollectionWrite.Durable
        assertEquals("1", memberRaw(store, id, game.id)!![3])
        assertEquals(1L, count(store, "library_collection_member"))
        assertTrue(readded.revision > removed.revision)
    }

    @Test fun membershipNeedsTheExactCanonicalLink() = withGames { fixture, (game) ->
        val store = fixture.store
        val (id, _) = create(store)
        val alias = identity(store, canonical = "${game.id}")
        val tombstoned = identity(store, tombstoned = 1)
        val before = meta(store)
        for ((candidate, link) in listOf(game to game.link + 1, alias to alias.link, tombstoned to tombstoned.link,
            CollectionWriteGame(UUID.randomUUID(), 1) to 1L)) {
            assertEquals("$candidate", CollectionWrite.IdentityChanged, collections(store).execute(command(store, id,
                CollectionAction.MEMBER, 0, game = candidate, present = true, link = link)))
        }
        assertEquals(before.revision, meta(store).revision)
        assertEquals(0L, count(store, "library_collection_member"))
    }

    @Test fun addingAGameNeedsItsCurrentPublicationButOfflinePairsStayEditable() = withGames { fixture, (game) ->
        val store = fixture.store
        val (id, _) = create(store)
        val offline = identity(store)
        assertEquals(CollectionWrite.NotPublished, collections(store).execute(command(store, id,
            CollectionAction.MEMBER, 0, game = offline, present = true)))
        // A pair retained from when its source was available, as the root sets it up before the source went away.
        store.assetTransaction {
            usePrepared("INSERT INTO library_collection_member VALUES (?,?,?,1,1)") {
                it.bindText(1, "$id"); it.bindText(2, "${offline.id}"); it.bindLong(3, offline.link); it.step()
            }
        }
        val reaffirmed = collections(store).execute(command(store, id, CollectionAction.MEMBER, 1, game = offline,
            present = true)) as CollectionWrite.Durable
        val removed = collections(store).execute(command(store, id, CollectionAction.MEMBER, reaffirmed.revision,
            game = offline, present = false)) as CollectionWrite.Durable
        assertEquals(listOf("0", "${removed.revision}"), memberRaw(store, id, offline.id)!!.subList(3, 5))
        assertEquals("re-adding needs current publication", CollectionWrite.NotPublished,
            collections(store).execute(command(store, id, CollectionAction.MEMBER, removed.revision, game = offline,
                present = true)))
        assertTrue(collections(store).execute(command(store, id, CollectionAction.MEMBER, 0, game = game,
            present = true)) is CollectionWrite.Durable)
    }

    @Test fun aSourceRefreshNeverWritesCollectionsOrMembers() = withGames { fixture, (game) ->
        val store = fixture.store
        val (id, _) = create(store)
        collections(store).execute(command(store, id, CollectionAction.MEMBER, 0, game = game, present = true))
        val collection = collectionRaw(store, id)
        val member = memberRaw(store, id, game.id)
        val clock = store.assetTransaction { LibraryCollectionEpoch.current(this) }
        publish(fixture)
        assertEquals(collection, collectionRaw(store, id))
        assertEquals(member, memberRaw(store, id, game.id))
        assertEquals("no collection write happened", clock,
            store.assetTransaction { LibraryCollectionEpoch.current(this) })
    }

    @Test fun membershipIsKeyedByTheCanonicalGameNotItsSourceOrTitle() = withStore { store ->
        val columns = store.assetTransaction {
            usePrepared("SELECT name FROM pragma_table_info('library_collection_member') ORDER BY cid") {
                buildList { while (it.step()) add(it.getText(0)) }
            }
        }
        assertEquals(listOf("collectionId", "gameId", "identityLinkRevision", "present", "revision"), columns)
    }

    // Activity.

    @Test fun anInactiveCollectionRefusesEditsAndRestoreKeepsEverything() = withGames { fixture, (game) ->
        val store = fixture.store
        val (id, created) = create(store, "Retro", position = 2)
        val member = collections(store).execute(command(store, id, CollectionAction.MEMBER, 0, game = game,
            present = true)) as CollectionWrite.Durable
        val off = collections(store).execute(command(store, id, CollectionAction.ACTIVE, created.revision,
            active = false)) as CollectionWrite.Durable
        val inactive = collectionRaw(store, id)!!
        assertEquals(listOf("0", "${off.revision}"), inactive.subList(8, 10))
        for (request in listOf(command(store, id, CollectionAction.NAME, created.revision, "New"),
            command(store, id, CollectionAction.ORDER, created.revision, position = 9),
            command(store, id, CollectionAction.MEMBER, member.revision, game = game, present = false))) {
            assertEquals("${request.action}", CollectionWrite.Inactive, collections(store).execute(request))
        }
        assertEquals(CollectionWrite.Conflict(off.revision), collections(store).execute(command(store, id,
            CollectionAction.ACTIVE, created.revision, active = true)))
        val on = collections(store).execute(command(store, id, CollectionAction.ACTIVE, off.revision, active = true))
            as CollectionWrite.Durable
        val restored = collectionRaw(store, id)!!
        // Columns: 0 id, 1 name, 2 draft, 3-4 name/draft revisions, 5 revision, 6-7 order, 8-9 activity, 10 created.
        fun kept(row: List<String?>) = row.subList(0, 5) + row.subList(6, 8) + listOf(row[10])
        assertEquals("names, order and creation are kept", kept(inactive), kept(restored))
        assertEquals(listOf("${on.revision}", "1", "${on.revision}"), listOf(restored[5], restored[8], restored[9]))
        assertEquals("1", memberRaw(store, id, game.id)!![3])
    }

    // Capacity, exhaustion and corruption.

    @Test fun collectionCapacityRefusesBeforeWriting() = withStore { store ->
        repeat(LibraryCollectionTransactions.MAX_COLLECTIONS.toInt()) { create(store, "C$it", position = it.toLong()) }
        val before = meta(store)
        assertEquals(CollectionWrite.Capacity, collections(store).execute(command(store, UUID.randomUUID(),
            CollectionAction.CREATE, 0, "One more", 0)))
        assertEquals(before.revision, meta(store).revision)
        assertEquals(256L, count(store, "library_collection"))
    }

    @Test fun anExhaustedStoreRevisionRefusesBeforeWriting() = withStore { store ->
        val (id, created) = create(store)
        store.assetTransaction { execSQL("UPDATE store_meta SET revision=9223372036854775807 WHERE id=1") }
        assertEquals(CollectionWrite.RevisionExhausted, collections(store).execute(command(store, id,
            CollectionAction.ORDER, created.revision, position = 1)))
        assertEquals("0", collectionRaw(store, id)!![6])
    }

    /**
     * The collection clock keeps headroom for its one advance: at Long.MAX_VALUE - 2 a write succeeds and leaves a
     * readable Long.MAX_VALUE - 1; there every write is RevisionExhausted before admission or any write, while the
     * exact replay is still answered from its receipts.
     */
    @Test fun theCollectionClockReservesItsOneAdvance() = withStore { store ->
        val (id, created) = create(store)
        setClock(store, Long.MAX_VALUE - 2)
        val order = command(store, id, CollectionAction.ORDER, created.revision, position = 3)
        val first = collections(store).execute(order) as CollectionWrite.Durable
        assertEquals("the advanced clock stays readable", Long.MAX_VALUE - 1, clock(store))
        val row = collectionRaw(store, id)
        val receipts = count(store, "library_collection_receipt")
        val before = meta(store)
        for (request in listOf(command(store, id, CollectionAction.ORDER, first.revision, position = 4),
            command(store, id, CollectionAction.NAME, created.revision, "Late"),
            command(store, id, CollectionAction.ACTIVE, created.revision, active = false),
            command(store, UUID.randomUUID(), CollectionAction.CREATE, 0, "Late", 1))) {
            assertEquals("${request.action}", CollectionWrite.RevisionExhausted, collections(store).execute(request))
            assertNull(collections(store).receipt(request))
        }
        assertEquals("receipt-first replay at the exhausted clock", first, collections(store).execute(order))
        assertEquals(first, collections(store).receipt(order))
        assertEquals(row, collectionRaw(store, id))
        assertEquals(receipts, count(store, "library_collection_receipt"))
        assertEquals(before.revision, meta(store).revision)
        assertEquals(before.receiptCount, meta(store).receiptCount)
        assertEquals(Long.MAX_VALUE - 1, clock(store))
        assertEquals(1L, count(store, "library_collection"))
    }

    @Test fun aMemberWriteAtTheLastReadableClockIsRevisionExhausted() = withGames { fixture, (game) ->
        val store = fixture.store
        val (id, _) = create(store)
        setClock(store, Long.MAX_VALUE - 1)
        val before = meta(store)
        val add = command(store, id, CollectionAction.MEMBER, 0, game = game, present = true)
        assertEquals(CollectionWrite.RevisionExhausted, collections(store).execute(add))
        assertNull(collections(store).receipt(add))
        assertNull(memberRaw(store, id, game.id))
        assertEquals(before.revision, meta(store).revision)
        assertEquals(before.receiptCount, meta(store).receiptCount)
        assertEquals(Long.MAX_VALUE - 1, clock(store))
    }

    /** A malformed or disagreeing typed receipt for a matching shared receipt is corruption, never absent or reuse. */
    @Test fun aCorruptTypedReceiptIsNeitherAbsentNorReuse() = withStore { store ->
        val (id, created) = create(store)
        val order = command(store, id, CollectionAction.ORDER, created.revision, position = 2)
        val first = collections(store).execute(order) as CollectionWrite.Durable
        val saved = rows(store, "SELECT collectionId,digest,fieldKind,resultRevision,outcome " +
            "FROM library_collection_receipt WHERE operationId='${order.operationId}'").single()
        for (corruption in listOf("outcome=X'4150504C494544'", "outcome='SOMETHING'", "outcome=''",
            // Unbounded text is refused in SQL before decoding; a non-numeric text revision keeps its TEXT type.
            "outcome='${"A".repeat(5_000)}'", "outcome='DRAFT_RETAINED'",
            "resultRevision='seven'", "resultRevision=${first.revision + 1}",
            "digest='${"0".repeat(64)}'", "fieldKind='NAME'", "fieldKind=X'4F52444552'",
            "collectionId='${UUID.randomUUID()}'")) {
            store.assetTransaction {
                execSQL("UPDATE library_collection_receipt SET $corruption WHERE operationId='${order.operationId}'")
            }
            val row = collectionRaw(store, id)
            val before = meta(store)
            val replay = runCatching { collections(store).execute(order) }
            assertTrue("$corruption: $replay", replay.exceptionOrNull() != null)
            val read = runCatching { collections(store).receipt(order) }
            assertTrue("$corruption: $read", read.exceptionOrNull() != null)
            assertEquals(corruption, row, collectionRaw(store, id))
            assertEquals(corruption, before.revision, meta(store).revision)
            store.assetTransaction {
                usePrepared("UPDATE library_collection_receipt SET collectionId=?,digest=?,fieldKind=?," +
                    "resultRevision=?,outcome=? WHERE operationId=?") {
                    it.bindText(1, saved[0]!!); it.bindText(2, saved[1]!!); it.bindText(3, saved[2]!!)
                    it.bindLong(4, saved[3]!!.toLong()); it.bindText(5, saved[4]!!)
                    it.bindText(6, "${order.operationId}"); it.step()
                }
            }
        }
        assertEquals("the restored receipt answers again", first, collections(store).execute(order))
    }

    @Test fun anUnverifiedCollectionClockRollsBackAndIsNeverRepaired() = withStore { store ->
        val (id, created) = create(store)
        store.assetTransaction { execSQL("DROP TRIGGER library_collection_clock_guard_delete") }
        val before = meta(store)
        val order = command(store, id, CollectionAction.ORDER, created.revision, position = 6)
        val failure = runCatching { collections(store).execute(order) }
        assertFalse("$failure", failure.getOrNull() is CollectionWrite.Durable)
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
        assertEquals("0", collectionRaw(store, id)!![6])
        assertEquals(before.revision, meta(store).revision)
        assertEquals("the clock trigger is not reinstalled", 0L, store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM sqlite_master WHERE name='library_collection_clock_guard_delete'") {
                check(it.step()); it.getLong(0)
            }
        })
    }

    @Test fun aCorruptStoredCollectionIsNeverOverwritten() = withStore { store ->
        val (id, created) = create(store)
        for (corruption in listOf("name=''", "name=' padded'", "draftRevision=0", "active=2", "position=-1",
            "revision=0", "createdAtMillis=-5", "draftName=X'00ff'", "name='${"x".repeat(257)}'",
            "name='${"\uD83C\uDFAE".repeat(257)}'")) {
            store.assetTransaction { execSQL("UPDATE library_collection SET $corruption WHERE collectionId='$id'") }
            val raw = collectionRaw(store, id)
            val before = meta(store)
            val outcome = runCatching { collections(store).execute(command(store, id, CollectionAction.ORDER,
                created.revision, position = 7)) }
            assertFalse("$corruption: $outcome", outcome.getOrNull() is CollectionWrite.Durable)
            assertTrue("$corruption: $outcome", outcome.exceptionOrNull() != null)
            assertEquals(corruption, raw, collectionRaw(store, id))
            assertEquals(corruption, before.revision, meta(store).revision)
            store.assetTransaction {
                usePrepared("UPDATE library_collection SET name='Couch co-op',draftName='Couch co-op'," +
                    "nameRevision=?,draftRevision=?,revision=?,position=0,orderRevision=?,active=1,activeRevision=?," +
                    "createdAtMillis=7000 WHERE collectionId=?") {
                    (1..5).forEach { index -> it.bindLong(index, created.revision) }
                    it.bindText(6, "$id"); it.step()
                }
            }
        }
    }

    // Writer boundaries.

    @Test fun aCallerCancelledBeforeBeginWritesNothing() = withStore { store ->
        val (id, created) = create(store)
        val order = command(store, id, CollectionAction.ORDER, created.revision, position = 4)
        val before = meta(store)
        val caller = cancelledAt(store, order, TransactionStep.BeforeBegin)
        assertTrue("cancellation propagates: ${caller.thrown}", caller.thrown is CancellationException)
        assertNull(caller.delivered)
        assertEquals("0", collectionRaw(store, id)!![6])
        assertEquals(before.revision, meta(store).revision)
        assertNull(collections(store).receipt(order))
    }

    @Test fun aLostReplyIsReconciledByItsExactReceipt() = withStore { store ->
        val (id, created) = create(store)
        val order = command(store, id, CollectionAction.ORDER, created.revision, position = 4)
        val before = meta(store)
        failAt(TransactionStep.AfterCommitBeforeReply, "fixture lost reply")
        val failure = runCatching { collections(store).execute(order) }.exceptionOrNull()
        resetProbe()
        assertEquals("fixture lost reply", failure?.message)
        val committed = CollectionWrite.Durable(order.operationId, before.revision + 1, CollectionOutcome.APPLIED)
        assertEquals(committed, collections(store).receipt(order))
        assertEquals(committed, collections(store).execute(order))
        assertEquals("4", collectionRaw(store, id)!![6])
    }

    @Test fun aFaultAfterTheReceiptWriteRollsBack() = withStore { store ->
        val (id, created) = create(store)
        val name = command(store, id, CollectionAction.NAME, created.revision, "Never")
        val before = meta(store)
        failAt(TransactionStep.AfterReceiptWrite, "fixture receipt fault")
        val failure = runCatching { collections(store).execute(name) }.exceptionOrNull()
        resetProbe()
        assertEquals("fixture receipt fault", failure?.message)
        assertEquals("Couch co-op", collectionRaw(store, id)!![1])
        assertEquals(before.revision, meta(store).revision)
        assertNull(collections(store).receipt(name))
        assertNull(store.assetTransaction { OperationReceipts.find(this, name.operationId) })
    }

    @Test fun collectionWritesLeaveSourcesAndOtherUserStateUnchanged() = withGames { fixture, (game) ->
        val store = fixture.store
        val identities = rows(store, "SELECT * FROM game_identity ORDER BY gameId")
        val states = rows(store, "SELECT * FROM library_game_state ORDER BY gameId")
        val fields = store.snapshot().fields
        val (id, created) = create(store)
        collections(store).execute(command(store, id, CollectionAction.MEMBER, 0, game = game, present = true))
        collections(store).execute(command(store, id, CollectionAction.NAME, created.revision, "Renamed"))
        collections(store).execute(command(store, id, CollectionAction.ACTIVE, created.revision, active = false))
        assertEquals(identities, rows(store, "SELECT * FROM game_identity ORDER BY gameId"))
        assertEquals(states, rows(store, "SELECT * FROM library_game_state ORDER BY gameId"))
        assertEquals(fields, store.snapshot().fields)
    }

    /** Runs [command] as its own caller job, cancelling that caller when the store reaches [step]. */
    private suspend fun cancelledAt(store: DurableStore, command: CollectionCommand,
        step: TransactionStep): CollectionWriteCaller =
        supervisorScope {
            val caller = CollectionWriteCaller()
            caller.job = launch(Dispatchers.Default, CoroutineStart.LAZY) {
                try { caller.delivered = collections(store).execute(command) }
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
}

/** A published or synthetic game as this fixture uses it: canonical ID and identity link. */
private data class CollectionWriteGame(val id: UUID, val link: Long)

/** One collection write run as its own caller job: what it delivered and what it threw. */
private class CollectionWriteCaller {
    lateinit var job: Job
    @Volatile var delivered: CollectionWrite? = null
    @Volatile var thrown: Throwable? = null
}

private fun collections(store: DurableStore) = LibraryCollections.forTesting(store)

private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { meta -> meta }

private suspend fun link(store: DurableStore, game: UUID): Long = store.assetTransaction {
    usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
        it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
    }
}

/** A synthetic identity inserted directly: not published by any browse. */
private suspend fun identity(store: DurableStore, canonical: String? = null, link: Long = 1,
    tombstoned: Int = 0): CollectionWriteGame {
    val id = UUID.randomUUID()
    store.assetTransaction {
        usePrepared("INSERT INTO game_identity VALUES (?,'local_library',?,?,?)") {
            it.bindText(1, id.toString())
            if (canonical == null) it.bindNull(2) else it.bindText(2, canonical)
            it.bindLong(3, link); it.bindLong(4, tombstoned.toLong()); it.step()
        }
    }
    return CollectionWriteGame(id, link)
}

/** Every column of [query]'s rows as SQL holds them, as text. */
private suspend fun rows(store: DurableStore, query: String): List<List<String?>> = store.assetTransaction {
    usePrepared(query) { s ->
        buildList {
            while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
        }
    }
}

/** The collection row in column order, as text, or null. */
private suspend fun collectionRaw(store: DurableStore, id: UUID): List<String?>? =
    rows(store, "SELECT collectionId,name,draftName,nameRevision,draftRevision,revision,position,orderRevision," +
        "active,activeRevision,createdAtMillis FROM library_collection WHERE collectionId='$id'").singleOrNull()

/** The member pair in column order, as text, or null. */
private suspend fun memberRaw(store: DurableStore, id: UUID, game: UUID): List<String?>? =
    rows(store, "SELECT collectionId,gameId,identityLinkRevision,present,revision FROM library_collection_member " +
        "WHERE collectionId='$id' AND gameId='$game'").singleOrNull()

private suspend fun clock(store: DurableStore): Long? = store.assetTransaction { LibraryCollectionEpoch.current(this) }

/**
 * Test-only setup of the collection clock at [value]: its exact-successor guard is dropped, the counter set and the
 * guard recreated from its own stored definition, byte for byte, all in one transaction; production never does this.
 */
private suspend fun setClock(store: DurableStore, value: Long) = store.assetTransaction {
    val guard = "library_collection_clock_guard_update"
    suspend fun definition(): String = usePrepared("SELECT sql FROM sqlite_master WHERE type='trigger' AND name=?") {
        it.bindText(1, guard); check(it.step()); it.getText(0)
    }
    val original = definition()
    execSQL("DROP TRIGGER $guard")
    usePrepared("UPDATE library_collection_epoch SET revision=? WHERE id=1") { it.bindLong(1, value); it.step() }
    execSQL(original)
    check(definition() == original) { "Clock guard was not restored exactly" }
}

private suspend fun count(store: DurableStore, table: String): Long = store.assetTransaction {
    usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) }
}

/** Throws [message] at [step] once, through the store's own transaction probe. */
private fun failAt(step: TransactionStep, message: String) {
    val armed = AtomicBoolean(true)
    TransactionProbe.onStep = { reached, _ ->
        if (reached == step && armed.compareAndSet(true, false)) error(message)
    }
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
