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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline289: real scanned identities, retained absent-pair revisions and strict read-only opening.
 * Raw changes below are deliberately restricted to each disposable database's corruption/identity fixtures.
 * No selected filesystem path or membership snapshot establishes content access or launch qualification.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionMemberAccessTest {
    private class Fixture(val scan: LibraryScanFixture, val game: LibraryGamePreview, val collectionId: UUID) {
        val store: DurableStore get() = scan.store
    }

    private fun withMember(test: suspend (Fixture) -> Unit) = runBlocking {
        withLibraryScanFixture { scan ->
            val rom = ByteArray(16 + 16 * 1024 + 8 * 1024)
            rom[0] = 0x4e; rom[1] = 0x45; rom[2] = 0x53; rom[3] = 0x1a
            rom[4] = 1; rom[5] = 1
            scan.treeFiles = mapOf("root-0" to mapOf("Member Access.nes" to rom))
            scan.roots(1)
            val scanned = scan.controller(
                preparation = { LibraryPreparationCoordinator.forStore(scan.store,
                    RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }) },
                publication = { LibraryPublicationCoordinator.forStore(scan.store) },
                formatEvidence = true, fastPath = true).scanGames()
            assertTrue("prerequisite: real scan publication ($scanned)", scanned is LibraryScanStatus.Published)
            val published = LibraryBrowseProgress.forStore(scan.store, "en-US").publish()
            assertTrue("prerequisite: real browse publication ($published)", published is LibraryBrowseResult.Published)
            val page = LibraryBrowseCatalog.forTesting(scan.store, "en-US").firstPage() as LibraryBrowseView.Page
            assertEquals("prerequisite: exactly one game", 1, page.games.size)
            val game = page.games.single()
            assertEquals("nes", game.platformId)
            assertEquals("Member Access.nes", game.title)
            assertFalse(game.unavailable)
            assertTrue(game.identityLinkRevision > 0)
            val id = UUID.randomUUID()
            val snapshot = scan.store.snapshot()
            val created = LibraryCollections.forTesting(scan.store).execute(CollectionCommand(
                snapshot.generation, snapshot.epoch, UUID.randomUUID(), id, CollectionAction.CREATE,
                0, 9_000, name = "Member Access", position = 0))
            assertTrue("prerequisite: durable collection", created is CollectionWrite.Durable)
            test(Fixture(scan, game, id))
        }
    }

    private suspend fun Fixture.read(): CollectionMemberRead = LibraryCollectionMemberAccess.read(
        store, collectionId, game.gameId, game.identityLinkRevision)

    private suspend fun Fixture.writeMember(expected: Long, present: Boolean): CollectionWrite.Durable {
        val snapshot = store.snapshot()
        val result = LibraryCollections.forTesting(store).execute(CollectionCommand(
            snapshot.generation, snapshot.epoch, UUID.randomUUID(), collectionId, CollectionAction.MEMBER,
            expected, 10_000, gameId = game.gameId, identityLinkRevision = game.identityLinkRevision,
            present = present))
        assertTrue("prerequisite: durable member change ($result)", result is CollectionWrite.Durable)
        return result as CollectionWrite.Durable
    }

    private suspend fun storedCount(store: DurableStore, query: String): Long = store.assetTransaction {
        usePrepared(query) { statement -> check(statement.step()); statement.getLong(0) }
    }

    private suspend fun unchangedByRead(fixture: Fixture, action: suspend () -> Unit) {
        val before = fixture.store.snapshot()
        val clock = storedCount(fixture.store, "SELECT revision FROM library_collection_epoch WHERE id=1")
        val members = storedCount(fixture.store, "SELECT COUNT(*) FROM library_collection_member")
        val outcomes = storedCount(fixture.store, "SELECT COUNT(*) FROM library_collection_receipt")
        action()
        val after = fixture.store.snapshot()
        assertEquals(before.generation, after.generation)
        assertEquals(before.epoch, after.epoch)
        assertEquals(before.revision, after.revision)
        assertEquals(clock, storedCount(fixture.store, "SELECT revision FROM library_collection_epoch WHERE id=1"))
        assertEquals(members, storedCount(fixture.store, "SELECT COUNT(*) FROM library_collection_member"))
        assertEquals(outcomes, storedCount(fixture.store, "SELECT COUNT(*) FROM library_collection_receipt"))
    }

    private fun raw(fixture: Fixture, sql: String, bind: androidx.sqlite.SQLiteStatement.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.scan.name).path).use { db ->
            db.prepare(sql).use { statement -> statement.bind(); statement.step() }
        }
    }

    private fun identityChange(fixture: Fixture, field: String, value: String) {
        check(field in setOf("kind", "canonicalGameId", "linkRevision", "tombstoned"))
        raw(fixture, "UPDATE game_identity SET $field=$value WHERE gameId=?") {
            bindText(1, fixture.game.gameId.toString())
        }
    }

    @Test
    fun trueAbsenceUsesZeroAndReadNeverCreatesMembership() = withMember { fixture ->
        unchangedByRead(fixture) {
            val read = fixture.read() as CollectionMemberRead.Ready
            assertEquals(fixture.collectionId, read.snapshot.collectionId)
            assertEquals(fixture.game.gameId, read.snapshot.gameId)
            assertEquals(fixture.game.identityLinkRevision, read.snapshot.identityLinkRevision)
            assertEquals(0L, read.snapshot.pairRevision)
            assertFalse(read.snapshot.present)
            assertEquals(fixture.store.snapshot().generation, read.snapshot.stamp.generation)
            assertEquals(fixture.store.snapshot().epoch, read.snapshot.stamp.epoch)
        }
    }

    @Test
    fun retainedAbsencePreservesTheActualPositiveRevision() = withMember { fixture ->
        val added = fixture.writeMember(0, true)
        val removed = fixture.writeMember(added.revision, false)
        assertTrue(removed.revision > added.revision)
        unchangedByRead(fixture) {
            val read = fixture.read() as CollectionMemberRead.Ready
            assertEquals(removed.revision, read.snapshot.pairRevision)
            assertFalse(read.snapshot.present)
        }
    }

    @Test
    fun openingAnAbsentPairDoesNotReplayOrAddIt() = withMember { fixture ->
        unchangedByRead(fixture) {
            val opened = LibraryCollectionMemberEditors.forTesting(fixture.store, fixture.collectionId,
                fixture.game.gameId, fixture.game.identityLinkRevision) as CollectionMemberEditorOpen.Opened
            try {
                assertEquals(0L, opened.editor.state.value.pairRevision)
                assertFalse(opened.editor.state.value.desired)
                assertFalse(opened.editor.state.value.durable)
                assertEquals(CollectionEditorStatus.KEPT, opened.editor.state.value.status)
            } finally { opened.editor.close() }
        }
    }

    @Test
    fun missingAndInactiveCollectionsRefuseWithoutWrites() = withMember { fixture ->
        unchangedByRead(fixture) {
            assertEquals(CollectionMemberRead.Refused(CollectionMemberUnavailable.NOT_FOUND),
                LibraryCollectionMemberAccess.read(fixture.store, UUID.randomUUID(), fixture.game.gameId,
                    fixture.game.identityLinkRevision))
        }
        val view = (LibraryCollections.forTesting(fixture.store).get(fixture.collectionId) as CollectionOneRead.Ready).view
        val snapshot = fixture.store.snapshot()
        val result = LibraryCollections.forTesting(fixture.store).execute(CollectionCommand(
            snapshot.generation, snapshot.epoch, UUID.randomUUID(), fixture.collectionId, CollectionAction.ACTIVE,
            view.activeRevision, 11_000, active = false))
        assertTrue(result is CollectionWrite.Durable)
        unchangedByRead(fixture) {
            assertEquals(CollectionMemberRead.Refused(CollectionMemberUnavailable.INACTIVE), fixture.read())
            assertEquals(CollectionMemberEditorOpen.Unavailable(CollectionMemberUnavailable.INACTIVE),
                LibraryCollectionMemberEditors.forTesting(fixture.store, fixture.collectionId, fixture.game.gameId,
                    fixture.game.identityLinkRevision))
        }
    }

    @Test
    fun relinkedIdentityIsNotSilentlyAdopted() = withMember { fixture ->
        fixture.writeMember(0, true)
        identityChange(fixture, "linkRevision", (fixture.game.identityLinkRevision + 1).toString())
        unchangedByRead(fixture) {
            assertEquals(CollectionMemberRead.Refused(CollectionMemberUnavailable.IDENTITY_CHANGED), fixture.read())
            assertEquals(CollectionMemberEditorOpen.Unavailable(CollectionMemberUnavailable.IDENTITY_CHANGED),
                LibraryCollectionMemberEditors.forTesting(fixture.store, fixture.collectionId, fixture.game.gameId,
                    fixture.game.identityLinkRevision))
        }
    }

    @Test
    fun unsupportedAndTombstonedIdentitiesRefuse() = withMember { fixture ->
        identityChange(fixture, "kind", "'external_provider'")
        assertEquals(CollectionMemberRead.Refused(CollectionMemberUnavailable.IDENTITY_CHANGED), fixture.read())
        identityChange(fixture, "kind", "'local_library'")
        identityChange(fixture, "tombstoned", "1")
        unchangedByRead(fixture) {
            assertEquals(CollectionMemberRead.Refused(CollectionMemberUnavailable.IDENTITY_CHANGED), fixture.read())
        }
    }

    @Test
    fun malformedStoredIdentityIsRefusedBeforeScalarCoercion() = withMember { fixture ->
        identityChange(fixture, "linkRevision", "'not-an-integer'")
        unchangedByRead(fixture) {
            assertEquals(CollectionMemberRead.Refused(CollectionMemberUnavailable.UNREADABLE), fixture.read())
        }
    }

    @Test
    fun retainedPairWithAnotherLinkIsNotAdopted() = withMember { fixture ->
        val added = fixture.writeMember(0, true)
        fixture.writeMember(added.revision, false)
        raw(fixture, "UPDATE library_collection_member SET identityLinkRevision=? WHERE collectionId=? AND gameId=?") {
            bindLong(1, fixture.game.identityLinkRevision + 1)
            bindText(2, fixture.collectionId.toString())
            bindText(3, fixture.game.gameId.toString())
        }
        unchangedByRead(fixture) {
            assertEquals(CollectionMemberRead.Refused(CollectionMemberUnavailable.IDENTITY_CHANGED), fixture.read())
        }
    }

    @Test
    fun selectedSourceHintsObserveMembershipWithoutChangingOrdinaryComparison() = withMember { fixture ->
        val shelf = LibraryShelf(fixture.store)
        val ordinaryBefore = (shelf.changeStamp() as LibraryChangeRead.Current).stamp
        coroutineScope {
            val registered = CompletableDeferred<Unit>()
            val changed = CompletableDeferred<CollectionMemberSnapshot>()
            // One actual existing Room observer, not a timer or a manufactured notification.
            val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                shelf.changeHints(includeCollections = true).collect {
                    val read = fixture.read() as CollectionMemberRead.Ready
                    if (read.snapshot.pairRevision == 0L) registered.complete(Unit)
                    else if (read.snapshot.present) changed.complete(read.snapshot)
                }
            }
            try {
                withTimeout(30_000) { registered.await() }
                val added = fixture.writeMember(0, true)
                val observed = withTimeout(30_000) { changed.await() }
                assertEquals(added.revision, observed.pairRevision)
                assertEquals(fixture.collectionId, observed.collectionId)
                assertEquals(fixture.game.gameId, observed.gameId)
                assertTrue(observed.present)
                val ordinaryAfter = (shelf.changeStamp() as LibraryChangeRead.Current).stamp
                assertEquals(LibraryChange.Unchanged, ordinaryAfter.against(ordinaryBefore))
            } finally { observer.cancelAndJoin() }
        }
    }
}
