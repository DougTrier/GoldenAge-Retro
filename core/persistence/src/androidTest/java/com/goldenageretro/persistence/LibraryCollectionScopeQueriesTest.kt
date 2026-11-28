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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Real disposable-store collection authority checks; authoring is separate from Android execution (288). */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionScopeQueriesTest {
    @Test fun absentOptionalScopeDoesNotAcquireAnUnavailableCollectionClock() = runBlocking {
        withLibraryScanFixture { fixture ->
            val (id, _) = createScopedCollection(fixture.store)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
                db.prepare("DROP TRIGGER library_collection_clock_guard_insert").use { it.step() }
            }
            fixture.store.assetTransaction { meta ->
                assertNull(LibraryCollectionScopeQueries.read(this, meta, null))
                LibraryCollectionScopeQueries.verify(this, meta, null)
                try {
                    LibraryCollectionScopeQueries.read(this, meta, LibraryCollectionSelector(id))
                    fail("Selected scope must not accept a damaged clock")
                } catch (_: LibraryCollectionScopeQueries.Unavailable) { }
            }
        }
    }

    @Test fun unrelatedCommittedSettingDoesNotChangeTheSelectedCollectionProof() = runBlocking {
        withLibraryScanFixture { fixture ->
            val (id, _) = createScopedCollection(fixture.store)
            val before = scopeProof(fixture.store, id)
            val snapshot = fixture.store.snapshot()
            assertTrue(fixture.store.edit(EditCommand(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                "manual", listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))) is EditResult.Durable)
            assertTrue(fixture.store.snapshot().revision > snapshot.revision)
            assertEquals(before, scopeProof(fixture.store, id))
            fixture.store.assetTransaction { meta -> LibraryCollectionScopeQueries.verify(this, meta, before) }
        }
    }

    @Test fun metadataEditInvalidatesOldProofWithoutChangingCollectionIdentity() = runBlocking {
        withLibraryScanFixture { fixture ->
            val (id, created) = createScopedCollection(fixture.store)
            val before = scopeProof(fixture.store, id)
            val snapshot = fixture.store.snapshot()
            val renamed = LibraryCollections.forTesting(fixture.store).execute(CollectionCommand(
                snapshot.generation, snapshot.epoch, UUID.randomUUID(), id, CollectionAction.NAME,
                created.revision, 2_000, name = "After"))
            assertTrue(renamed is CollectionWrite.Durable)
            val after = scopeProof(fixture.store, id)
            assertEquals(id, after.collectionId)
            assertTrue(after.collectionsRevision > before.collectionsRevision)
            fixture.store.assetTransaction { meta ->
                try {
                    LibraryCollectionScopeQueries.verify(this, meta, before)
                    fail("Old selected proof must refuse after a collection edit")
                } catch (_: LibraryCollectionScopeQueries.Changed) { }
            }
        }
    }

    @Test fun missingAndInactiveCollectionsRefuseInsteadOfBecomingSuccessfulEmptyScopes() = runBlocking {
        withLibraryScanFixture { fixture ->
            val (id, created) = createScopedCollection(fixture.store)
            val snapshot = fixture.store.snapshot()
            assertTrue(LibraryCollections.forTesting(fixture.store).execute(CollectionCommand(
                snapshot.generation, snapshot.epoch, UUID.randomUUID(), id, CollectionAction.ACTIVE,
                created.revision, 2_000, active = false)) is CollectionWrite.Durable)
            for (selector in listOf(LibraryCollectionSelector(id), LibraryCollectionSelector(UUID.randomUUID()))) {
                fixture.store.assetTransaction { meta ->
                    try {
                        LibraryCollectionScopeQueries.read(this, meta, selector)
                        fail("Unavailable selection must not be an empty successful scope")
                    } catch (_: LibraryCollectionScopeQueries.Changed) { }
                }
            }
        }
    }

    @Test fun retainedPairsPastTheReviewedCapacityRefuseSelectedScopeWithoutAcquiringItForOrdinaryReads() = runBlocking {
        withLibraryScanFixture { fixture ->
            val (id, _) = createScopedCollection(fixture.store)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val count = LibraryCollectionTransactions.MAX_MEMBER_PAIRS + 1
            // Fixture-only raw connection: missing identities are retained facts, not usable browse rows.
            // One immutable collection exceeds its reviewed pair bound; the source filesystem is untouched.
            BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
                db.prepare("BEGIN IMMEDIATE").use { it.step() }
                try {
                    db.prepare("INSERT INTO library_collection_member VALUES (?,?,1,1,1)").use { insert ->
                        for (index in 1..count) {
                            insert.bindText(1, id.toString())
                            insert.bindText(2, UUID(0, index).toString())
                            insert.step()
                            insert.reset()
                        }
                    }
                    db.prepare("COMMIT").use { it.step() }
                } catch (failure: Throwable) {
                    db.prepare("ROLLBACK").use { it.step() }
                    throw failure
                }
            }
            fixture.store.assetTransaction { meta ->
                val stored = usePrepared("SELECT count(*) FROM library_collection_member WHERE collectionId=?") {
                    it.bindText(1, id.toString()); check(it.step()); it.getLong(0)
                }
                assertEquals(count, stored)
                assertNull(LibraryCollectionScopeQueries.read(this, meta, null))
                try {
                    LibraryCollectionScopeQueries.read(this, meta, LibraryCollectionSelector(id))
                    fail("An oversized retained pair inventory must never produce selected-scope proof")
                } catch (_: LibraryCollectionScopeQueries.Invalid) { }
                assertEquals(count, usePrepared("SELECT count(*) FROM library_collection_member WHERE collectionId=?") {
                    it.bindText(1, id.toString()); check(it.step()); it.getLong(0)
                })
            }
        }
    }

    private suspend fun createScopedCollection(store: DurableStore): Pair<UUID, CollectionWrite.Durable> {
        val snapshot = store.snapshot()
        val id = UUID.randomUUID()
        val created = LibraryCollections.forTesting(store).execute(CollectionCommand(snapshot.generation,
            snapshot.epoch, UUID.randomUUID(), id, CollectionAction.CREATE, 0, 1_000, name = "Before", position = 0))
        assertTrue(created is CollectionWrite.Durable)
        return id to (created as CollectionWrite.Durable)
    }

    private suspend fun scopeProof(store: DurableStore, id: UUID): LibraryCollectionScopeProof =
        store.assetTransaction { meta ->
            requireNotNull(LibraryCollectionScopeQueries.read(this, meta, LibraryCollectionSelector(id)))
        }
}
