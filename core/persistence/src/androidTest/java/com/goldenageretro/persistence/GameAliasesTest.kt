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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import java.security.MessageDigest
import java.util.UUID
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-541, slice 2 (baseline 621): two shown games with the same current hash are offered as stored twice; a differing
 * emulator choice is named and never dropped; Show once through the Library's own Hide, then the record, leaves the
 * pair decided; Show both again marks it split so it is never offered again. Real scans; hashes through
 * [GameContentHashes]; the hide through [LibraryShelf], as the app does it.
 */
@RunWith(AndroidJUnit4::class)
class GameAliasesTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val hash = "b".repeat(64)

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    /** Two same-named copies and one other game, both copies hashed alike. */
    private suspend fun library(f: LibraryScanFixture): GameAliases {
        f.flatFiles = mapOf("Twin.gbc" to cartridge(), "twin.gbc" to cartridge(), "Other.gbc" to cartridge())
        f.roots(1)
        val scanned = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
            publication = { LibraryPublicationCoordinator.forStore(f.store) },
                    formatEvidence = true).scanGames()
        assertTrue("the library publishes: $scanned", scanned is LibraryScanStatus.Published)
        val hashes = GameContentHashes.forTesting(f.store)
        val targets = hashes.nominated()
        assertEquals("precondition: both copies are nominated", 2, targets.size)
        targets.forEach { assertTrue(hashes.record(it, hash)) }
        return GameAliases.forTesting(f.store)
    }

    @Test fun twoGamesWithTheSameHashAreOneUndecidedPair() = runBlocking {
        withLibraryScanFixture { f ->
            val pairs = library(f).pairs()
            assertEquals(1, pairs.size)
            val pair = pairs.single()
            assertEquals(setOf("Twin", "twin"), setOf(pair.kept.title, pair.copy.title).map { it?.substringBefore('.') }.toSet())
            assertTrue(pair.differences.isEmpty())
            assertTrue(pair.copyCollections.isEmpty())
        }
    }

    @Test fun aDifferentEmulatorChoiceIsNamedAndNotDropped() = runBlocking {
        withLibraryScanFixture { f ->
            val aliases = library(f)
            val pair = aliases.pairs().single()
            val launches = GameLaunches.forTesting(f.store)
            launches.choose(pair.kept.gameId.toString(), "route-one")
            launches.choose(pair.copy.gameId.toString(), "route-two")
            assertEquals(setOf(StoredTwiceDifference.EMULATOR), aliases.pairs().single().differences)
            launches.choose(pair.copy.gameId.toString(), "route-one")
            assertTrue("the same choice on both is no difference", aliases.pairs().single().differences.isEmpty())
        }
    }

    @Test fun showOnceThenShowBothLeavesThePairSplitForGood() = runBlocking {
        withLibraryScanFixture { f ->
            val aliases = library(f)
            val pair = aliases.pairs().single()
            val shelf = LibraryShelf(f.store)
            assertEquals(ShelfWrite.Saved, shelf.hide(pair.copy, true))
            aliases.record(pair.kept.gameId, pair.copy.gameId)
            assertTrue("a decided pair is not offered", aliases.pairs().isEmpty())
            val once = aliases.shownOnce().single()
            assertEquals(pair.copy.gameId, once.copy.gameId)
            assertEquals(listOf(pair.copy.gameId), aliases.copiesOf(pair.kept.gameId))
            assertEquals(ShelfWrite.Saved, shelf.hide(once.copy, false))
            aliases.split(pair.copy.gameId)
            assertTrue("a split pair is never offered again", aliases.pairs().isEmpty())
            assertTrue(aliases.shownOnce().isEmpty())
            assertTrue(aliases.copiesOf(pair.kept.gameId).isEmpty())
        }
    }

    private suspend fun relocationCollection(f: LibraryScanFixture, pair: StoredTwicePair): UUID {
    val collection = UUID.randomUUID()
    suspend fun collectionCommand(action: CollectionAction): CollectionWrite {
        val snapshot = f.store.snapshot()
        return LibraryCollections.forTesting(f.store).execute(CollectionCommand(snapshot.generation,
            snapshot.epoch, UUID.randomUUID(), collection, action, 0, 7_000,
            name = if (action == CollectionAction.CREATE) "Relocation" else null,
            position = if (action == CollectionAction.CREATE) 0 else null,
            gameId = if (action == CollectionAction.MEMBER) pair.kept.gameId else null,
            identityLinkRevision = if (action == CollectionAction.MEMBER)
                    pair.kept.identityLinkRevision else null,
            present = if (action == CollectionAction.MEMBER) true else null))
    }
    assertTrue(collectionCommand(CollectionAction.CREATE) is CollectionWrite.Durable)
    assertTrue(collectionCommand(CollectionAction.MEMBER) is CollectionWrite.Durable)
        return collection
    }

    /** INV-370: a provider's path-based document ID changes, but the confirmed logical release must not. */
    @Test fun renamedConfirmedReleaseRetainsCardFavoriteCollectionAndArrival() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            f.treeFiles = mapOf("root-0" to mapOf("Left/Twin.gbc" to bytes, "Right/Twin.gbc" to bytes))
            f.roots(1)
            suspend fun scan() {
                val result = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                    publication = { LibraryPublicationCoordinator.forStore(f.store) },
                    formatEvidence = true).scanGames()
                assertTrue("real scanner publishes: $result", result is LibraryScanStatus.Published)
            }
            scan()
            val hashes = GameContentHashes.forTesting(f.store)
            assertEquals(2, hashes.nominated().size)
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            val aliases = GameAliases.forTesting(f.store)
            val pair = aliases.pairs().single()
            val shelf = LibraryShelf(f.store)
            assertEquals(ShelfWrite.Saved, shelf.favorite(pair.kept, true))
            assertEquals(ShelfWrite.Saved, shelf.hide(pair.copy, true))
            aliases.record(pair.kept.gameId, pair.copy.gameId)
            val collection = relocationCollection(f, pair)
            suspend fun keptState(): List<Long> = f.store.assetTransaction {
                usePrepared("SELECT s.favorite,m.present,a.firstArrivalEpoch FROM library_game_state s " +
                    "JOIN library_collection_member m ON m.gameId=s.gameId AND m.collectionId=? " +
                    "JOIN game_library_arrival a ON a.gameId=s.gameId WHERE s.gameId=?") {
                    it.bindText(1, collection.toString()); it.bindText(2, pair.kept.gameId.toString())
                    check(it.step()); listOf(it.getLong(0), it.getLong(1), it.getLong(2))
                }
            }
            val before = keptState()
            assertEquals(1L, shelf.platforms().first)
            val sourcePath = f.store.assetTransaction {
                usePrepared("SELECT sourceDocumentId FROM library_browse_entry e JOIN library_browse_head h " +
                    "ON h.browseId=e.browseId WHERE e.gameId=?") {
                    it.bindText(1, pair.kept.gameId.toString()); check(it.step())
                    it.getText(0).substringAfter("-file-")
                }
            }
            val renamed = sourcePath.substringBeforeLast('/') + "/Renamed.gbc"
            val files = f.treeFiles.getValue("root-0").toMutableMap()
            check(files.remove(sourcePath) != null)
            files[renamed] = bytes
            f.treeFiles = mapOf("root-0" to files)
            scan()
            val nominated = hashes.nominated()
            assertTrue("changed document ID/name must be nominated against confirmed missing release",
                nominated.any { it.documentId == "root-0-file-$renamed" })
            nominated.forEach { assertTrue(hashes.record(it, digest)) }
            hashes.reconcileRelocations()
            assertEquals("one logical card after rename, not a new Recently added release", 1L, shelf.platforms().first)
            assertEquals("Favorite, collection and original arrival remain exact", before, keptState())
            val relocated = f.store.assetTransaction {
                usePrepared("SELECT e.gameId FROM library_browse_entry e " +
                    "JOIN library_browse_head h ON h.browseId=e.browseId " +
                    "WHERE e.sourceDocumentId=?") {
                    it.bindText(1, "root-0-file-$renamed"); check(it.step()); UUID.fromString(it.getText(0))
                }
            }
            assertTrue("new source points to original kept release", relocated in aliases.copiesOf(pair.kept.gameId))
        }
    }

    private suspend fun withChangedSource(split: Boolean = false, changedBytes: Boolean = false,
        block: suspend (LibraryScanFixture, StoredTwicePair, GameContentHashes, String, String) -> Unit) {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            fun digest(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            f.treeFiles = mapOf("root-0" to mapOf("Left/Twin.gbc" to bytes, "Right/Twin.gbc" to bytes))
            f.roots(1)
            suspend fun publish() {
                val result = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                    publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()
                assertTrue("actual scan publication: $result", result is LibraryScanStatus.Published)
            }
            publish()
            val hashes = GameContentHashes.forTesting(f.store)
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest(bytes))) }
            val aliases = GameAliases.forTesting(f.store)
            val pair = aliases.pairs().single()
            assertEquals(ShelfWrite.Saved, LibraryShelf(f.store).favorite(pair.kept, true))
            assertEquals(ShelfWrite.Saved, LibraryShelf(f.store).hide(pair.copy, true))
            aliases.record(pair.kept.gameId, pair.copy.gameId)
            if (split) {
                assertEquals(ShelfWrite.Saved, LibraryShelf(f.store).hide(aliases.shownOnce().single().copy, false))
                aliases.split(pair.copy.gameId)
            }
            val old = f.store.assetTransaction {
                usePrepared("SELECT sourceDocumentId FROM library_browse_entry e JOIN library_browse_head h " +
                    "ON h.browseId=e.browseId WHERE e.gameId=?") {
                    it.bindText(1, pair.kept.gameId.toString()); check(it.step())
                    it.getText(0).substringAfter("-file-")
                }
            }
            val moved = "Moved/Again.gbc"
            val replacement = bytes.copyOf().also { if (changedBytes) it[it.lastIndex] = 7 }
            val files = f.treeFiles.getValue("root-0").toMutableMap()
            check(files.remove(old) != null)
            files[moved] = replacement
            f.treeFiles = mapOf("root-0" to files)
            publish()
            block(f, pair, hashes, "root-0-file-$moved", digest(replacement))
        }
    }

    @Test fun movedConfirmedSourceRetainsCanonicalStateAndIsIdempotent() = runBlocking {
        withChangedSource { f, pair, hashes, source, digest ->
            suspend fun arrival() = f.store.assetTransaction {
                usePrepared("SELECT firstArrivalEpoch FROM game_library_arrival WHERE gameId=?") {
                    it.bindText(1, pair.kept.gameId.toString()); check(it.step()); it.getLong(0)
                }
            }
            val before = arrival()
            assertTrue(hashes.nominated().any { it.documentId == source })
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(1, hashes.reconcileRelocations())
            assertEquals(0, hashes.reconcileRelocations())
            assertEquals(1L, LibraryShelf(f.store).platforms().first)
            assertEquals(1L, LibraryShelf(f.store).favorites())
            assertEquals(before, arrival())
            assertEquals(2, GameAliases.forTesting(f.store).copiesOf(pair.kept.gameId).size)
        }
    }

    @Test fun changedBytesNeverReassociateDespiteMatchingSize() = runBlocking {
        withChangedSource(changedBytes = true) { f, pair, hashes, source, digest ->
            assertTrue(hashes.nominated().any { it.documentId == source })
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(0, hashes.reconcileRelocations())
            assertEquals(2L, LibraryShelf(f.store).platforms().first)
            assertEquals(listOf(pair.copy.gameId), GameAliases.forTesting(f.store).copiesOf(pair.kept.gameId))
        }
    }

    @Test fun splitConsentSurvivesChangedDocumentId() = runBlocking {
        withChangedSource(split = true) { f, pair, hashes, _, digest ->
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(0, hashes.reconcileRelocations())
            assertEquals(3L, LibraryShelf(f.store).platforms().first)
            assertTrue(GameAliases.forTesting(f.store).copiesOf(pair.kept.gameId).isEmpty())
        }
    }

    @Test fun independentlyEditedNewSourceIsNotSilentlyHidden() = runBlocking {
        withChangedSource { f, pair, hashes, source, digest ->
            val cards = (LibraryBrowseReader.forStore(f.store, "en-US").begin() as LibraryBrowseRead.Page).cards
            val card = cards.single { it.sourceDocumentId == source }
            val preview = LibraryGamePreview(card.gameId, card.platformId, card.displayTitle,
                LibraryTitleSource.SOURCE_LABEL, card.unavailable, card.favorite, card.hidden,
                card.favoriteRevision, card.hiddenRevision, card.identityLinkRevision, card.editable)
            assertEquals(ShelfWrite.Saved, LibraryShelf(f.store).favorite(preview, true))
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(0, hashes.reconcileRelocations())
            assertEquals(2L, LibraryShelf(f.store).platforms().first)
            assertEquals(listOf(pair.copy.gameId), GameAliases.forTesting(f.store).copiesOf(pair.kept.gameId))
        }
    }

    @Test fun refusedAliasPublicationRollsBackHideAndReceipt() = runBlocking {
        withChangedSource { f, pair, hashes, _, digest ->
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            suspend fun receiptCount() = f.store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM operation_receipt") { check(it.step()); it.getLong(0) }
            }
            val before = receiptCount()
            f.store.assetTransaction {
                usePrepared("CREATE TRIGGER relocation_alias_refusal BEFORE INSERT ON game_alias " +
                    "BEGIN SELECT RAISE(ABORT,'owned relocation refusal'); END") { it.step() }
            }
            var failed = false
            try { hashes.reconcileRelocations() } catch (_: Exception) { failed = true }
            assertTrue("real SQL failure is not a saved association", failed)
            assertEquals(before, receiptCount())
            assertEquals(2L, LibraryShelf(f.store).platforms().first)
            assertEquals(listOf(pair.copy.gameId), GameAliases.forTesting(f.store).copiesOf(pair.kept.gameId))
            f.store.assetTransaction { usePrepared("DROP TRIGGER relocation_alias_refusal") { it.step() } }
            assertEquals(1, hashes.reconcileRelocations())
            assertFalse(GameAliases.forTesting(f.store).copiesOf(pair.kept.gameId).isEmpty())
        }
    }

    @Test fun twoMatchingNewSourcesAreNotGuessedIntoOneRelease() = runBlocking {
        withChangedSource { f, pair, hashes, _, digest ->
            f.treeFiles = mapOf("root-0" to (f.treeFiles.getValue("root-0") + ("Moved/Second.gbc" to cartridge())))
            assertTrue(f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true)
                .scanGames() is LibraryScanStatus.Published)
            assertEquals(2, hashes.nominated().size)
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(0, hashes.reconcileRelocations())
            assertEquals(3L, LibraryShelf(f.store).platforms().first)
            assertEquals(listOf(pair.copy.gameId), GameAliases.forTesting(f.store).copiesOf(pair.kept.gameId))
        }
    }

    @Test fun cancellationAfterHideRollsBackAssociationAndReceipt() = runBlocking {
        withChangedSource { f, pair, hashes, _, digest ->
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            val before = f.store.snapshot().revision
            val caller = Job()
            var cut = false
            val previous = TransactionProbe.onStep
            TransactionProbe.onStep = { step, _ ->
                if (step == TransactionStep.AfterFieldWrite) { cut = true; caller.cancel() }
            }
            try {
                try { withContext(caller) { hashes.reconcileRelocations() } }
                catch (_: CancellationException) { /* Exact cancellation is not a saved result. */ }
            } finally { TransactionProbe.onStep = previous; caller.cancel() }
            assertTrue("the cancellation cut actually reached the new hide", cut)
            assertEquals(before, f.store.snapshot().revision)
            assertEquals(2L, LibraryShelf(f.store).platforms().first)
            assertEquals(listOf(pair.copy.gameId), GameAliases.forTesting(f.store).copiesOf(pair.kept.gameId))
        }
    }

    /**
     * With Play's copy off in 1.33.0.0 (baseline 622 off, Doug, 2026-11-25), a confirmed copy no longer makes its
     * original's card available: the card reads unavailable, and the unavailable filter agrees.
     */
    @Test fun confirmedAlternativeMakesCanonicalCardAndUnavailableScopeAgree() = runBlocking {
        withChangedSource { f, pair, hashes, _, digest ->
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(1, hashes.reconcileRelocations())
            suspend fun page(scope: LibraryBrowseScope): LibraryBrowseView.Page {
                val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
                return try { catalog.firstFiltered(scope) as LibraryBrowseView.Page }
                finally { catalog.close() }
            }
            val visible = page(LibraryBrowseScope.LIBRARY_VISIBLE)
            assertEquals(pair.kept.gameId, visible.games.single().gameId)
            assertTrue("no copy makes the original's card available", visible.games.single().unavailable)
            assertEquals(1L, visible.summary.unavailableCount)
            val unavailable = page(LibraryBrowseScope.LIBRARY_UNAVAILABLE)
            assertEquals("the unavailable filter agrees", listOf(pair.kept.gameId), unavailable.games.map { it.gameId })
        }
    }

    @Test fun anAliasOnlySplitInvalidatesAnOpenContinuation() = runBlocking {
        withChangedSource { f, pair, _, _, _ ->
            // One real page plus a continuation; this is bounded paging, not a capacity/large-library test.
            val extra = (0..LibraryBrowseReader.PAGE_SIZE).associate { "Extra/Other-$it.gbc" to cartridge() }
            f.treeFiles = mapOf("root-0" to (f.treeFiles.getValue("root-0") + extra))
            assertTrue(f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true)
                .scanGames() is LibraryScanStatus.Published)
            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            try {
                val first = catalog.firstPage() as LibraryBrowseView.Page
                val next = checkNotNull(first.nextToken) { "precondition: actual source view exceeds one page" }
                val choicesBefore = f.store.assetTransaction { LibraryGameStateEpoch.current(this) }
                GameAliases.forTesting(f.store).split(pair.copy.gameId)
                assertEquals("only the alias changed, not Favorite/Hide state", choicesBefore,
                    f.store.assetTransaction { LibraryGameStateEpoch.current(this) })
                assertEquals("an alias-only change must refuse the old continuation",
                    LibraryBrowseView.Changed, catalog.next(next))
            } finally { catalog.close() }
        }
    }

    /**
     * Current immutable source fields stay raw while both public catalogs and groups derive the same result. With
     * Play's copy off in 1.33.0.0, the original's card reads unavailable on every page, group and unified scope
     * whatever its copy's proof, and they agree.
     */
    @Test fun verifiedAlternativesAgreeAcrossUnifiedPagesGroupsAndProofRevocation() = runBlocking {
        withChangedSource { f, pair, hashes, _, digest ->
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(1, hashes.reconcileRelocations())
            val publication = UnifiedLibraryPublicationProgress.forStore(f.store, "en-US").publish()
            assertTrue("$publication", publication is UnifiedLibraryPublication.Published)
            suspend fun checkAvailability(unavailable: Boolean) {
                val local = LibraryBrowseCatalog.forTesting(f.store, "en-US")
                val visible = try { local.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE) as LibraryBrowseView.Page }
                    finally { local.close() }
                assertEquals(pair.kept.gameId, visible.games.single().gameId)
                assertEquals(unavailable, visible.games.single().unavailable)
                assertEquals(if (unavailable) 1L else 0L, visible.summary.unavailableCount)
                val groups = LibraryBrowseCatalog.forTesting(f.store, "en-US")
                val grouped = try { groups.platforms() as LibraryPlatformRead.Ready } finally { groups.close() }
                assertEquals(1L, grouped.summary.visibleCount)
                assertEquals(if (unavailable) 1L else 0L, grouped.groups.single().unavailable)
                for (scope in listOf(UnifiedLibraryScope.LIBRARY_VISIBLE, UnifiedLibraryScope.UNAVAILABLE)) {
                    val catalog = UnifiedLibraryCatalog.forStore(f.store, "en-US")
                    val page = try { catalog.first(scope) as UnifiedLibraryView.Page } finally { catalog.close() }
                    val expected = if (scope == UnifiedLibraryScope.UNAVAILABLE && !unavailable) 0L else 1L
                    assertEquals(expected, page.summary.totals.games)
                    assertEquals(if (unavailable) 1L else 0L, page.summary.totals.unavailable)
                    if (expected == 1L) assertEquals(unavailable, page.games.single().localUnavailable)
                }
                f.store.assetTransaction {
                    usePrepared("SELECT e.unavailable FROM library_browse_head h JOIN library_browse_entry e " +
                        "ON e.browseId=h.browseId WHERE e.gameId=?") {
                        it.bindText(1, pair.kept.gameId.toString()); check(it.step())
                        assertEquals("presentation never rewrites the missing original", 1L, it.getLong(0))
                    }
                }
            }
            checkAvailability(true)
            // Controlled current-proof withdrawal; every available alias is denied, not only one of the copies.
            f.store.assetTransaction { execSQL("UPDATE game_content_hash SET sha256='" + "a".repeat(64) +
                "' WHERE documentId IN (SELECT e.sourceDocumentId FROM game_alias a JOIN library_browse_head h " +
                "ON h.scopeKind='local_library' JOIN library_browse_entry e ON e.browseId=h.browseId " +
                "AND e.gameId=a.copyGameId)") }
            checkAvailability(true)
            f.store.assetTransaction { usePrepared("UPDATE game_content_hash SET sha256=?") {
                it.bindText(1, digest); it.step()
            } }
            checkAvailability(true)
            f.store.assetTransaction { execSQL("UPDATE library_root SET availability='revoked',grantUri=NULL") }
            checkAvailability(true)
        }
    }

    @Test fun aliasProofClockInvalidatesSelectionWithoutChangingChoiceClockAndRollsBack() = runBlocking {
        withChangedSource { f, pair, _, _, _ ->
            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val groups = try { catalog.platforms() as LibraryPlatformRead.Ready } finally { catalog.close() }
            val before = f.store.assetTransaction { LibraryAliasEpoch.current(this) }
            val stamp = (LibraryShelf(f.store).changeStamp() as LibraryChangeRead.Current).stamp
            coroutineScope {
                val registered = CompletableDeferred<Unit>()
                val observation = async {
                    withTimeout(5_000) {
                        LibraryShelf(f.store).changeHints().onEach { registered.complete(Unit) }.take(2).toList()
                    }
                }
                registered.await()
                GameAliases.forTesting(f.store).split(pair.copy.gameId)
                assertEquals("the actual source observer emits again after an alias-only commit", 2, observation.await().size)
            }
            val after = f.store.assetTransaction { LibraryAliasEpoch.current(this) }
            assertTrue(checkNotNull(after) > checkNotNull(before))
            val changed = (LibraryShelf(f.store).changeStamp() as LibraryChangeRead.Current).stamp
            assertEquals(stamp.gameState, changed.gameState)
            assertEquals(LibraryChange.Changed, changed.against(stamp))
            assertEquals(CheckedShelfWrite.ScopeChanged, LibraryShelf(f.store).hideChecked(pair.kept, groups.authority))
            try {
                f.store.assetTransaction {
                    execSQL("UPDATE game_content_hash SET sha256='" + "a".repeat(64) + "'")
                    assertTrue(checkNotNull(LibraryAliasEpoch.current(this)) > after)
                    error("862 intentional rollback after hash update")
                }
            } catch (expected: IllegalStateException) { assertEquals("862 intentional rollback after hash update", expected.message) }
            assertEquals(after, f.store.assetTransaction { LibraryAliasEpoch.current(this) })
            assertEquals(changed, (LibraryShelf(f.store).changeStamp() as LibraryChangeRead.Current).stamp)
        }
    }

    @Test fun missingAliasGuardRefusesReaderAndWriterWithoutRepair() = runBlocking {
        withChangedSource { f, pair, _, _, _ ->
            val before = f.store.assetTransaction { LibraryAliasEpoch.current(this) }
            f.store.assetTransaction { execSQL("DROP TRIGGER library_alias_clock_game_alias_update") }
            repeat(2) {
                assertEquals(null, f.store.assetTransaction { LibraryAliasEpoch.current(this) })
                assertEquals(LibraryChangeRead.Unavailable, LibraryShelf(f.store).changeStamp())
                val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
                try { assertEquals(LibraryBrowseView.InvalidView, catalog.firstPage()) } finally { catalog.close() }
            }
            val refused = try { GameAliases.forTesting(f.store).split(pair.copy.gameId); false }
                catch (_: IllegalStateException) { true }
            assertTrue("damaged clock must refuse the actual alias writer", refused)
            f.store.assetTransaction {
                usePrepared("SELECT revision FROM library_alias_epoch") { check(it.step()); assertEquals(before, it.getLong(0)) }
                usePrepared("SELECT split FROM game_alias WHERE copyGameId=?") {
                    it.bindText(1, pair.copy.gameId.toString()); check(it.step()); assertEquals(0L, it.getLong(0))
                }
            }
        }
    }

    /**
     * With Play's copy off in 1.33.0.0, an unticked original is not kept shown by its copy, before or after a split.
     */
    @Test fun aSelectedVerifiedCopyKeepsTheUntickedOriginalInEveryShownScopeUntilSplit() = runBlocking {
        withChangedSource { f, pair, hashes, source, digest ->
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(1, hashes.reconcileRelocations())
            val moved = f.store.assetTransaction {
                usePrepared("SELECT e.gameId,g.rootId FROM library_browse_head h JOIN library_browse_entry e " +
                    "ON e.browseId=h.browseId JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
                    "WHERE e.sourceDocumentId=?") {
                    it.bindText(1, source); check(it.step()); UUID.fromString(it.getText(0)) to it.getText(1)
                }
            }
            f.store.assetTransaction {
                usePrepared("INSERT INTO library_root_include(rootId,documentId,displayName) VALUES (?,?,'Moved')") {
                    it.bindText(1, moved.second); it.bindText(2, "root-0-dir-Moved"); it.step()
                }
            }
            suspend fun shown(): LibraryBoundedRead.Shown {
                val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
                return try { catalog.shownGames(10, 10) as LibraryBoundedRead.Shown } finally { catalog.close() }
            }
            val before = shown()
            assertTrue("no copy keeps the unticked original shown", before.games.isEmpty())
            assertTrue(pair.kept.gameId in before.excluded)
            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            try { assertTrue(pair.kept.gameId.toString() in catalog.outOfViewGames()) } finally { catalog.close() }
            GameAliases.forTesting(f.store).split(moved.first)
            val after = shown()
            assertTrue(after.games.isEmpty())
            assertTrue(pair.kept.gameId in after.excluded)
            assertTrue(before.stamp.aliasClock < after.stamp.aliasClock)
        }
    }

    @Test fun hashOnlyChangeRefusesBothLocalAndUnifiedContinuations() = runBlocking {
        withChangedSource { f, _, hashes, _, digest ->
            hashes.nominated().forEach { assertTrue(hashes.record(it, digest)) }
            assertEquals(1, hashes.reconcileRelocations())
            val extra = (0..LibraryBrowseReader.PAGE_SIZE).associate { "Extra/Other-$it.gbc" to cartridge() }
            f.treeFiles = mapOf("root-0" to (f.treeFiles.getValue("root-0") + extra))
            val result = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()
            assertTrue("$result", result is LibraryScanStatus.Published)
            val local = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val unified = UnifiedLibraryCatalog.forStore(f.store, "en-US")
            try {
                val left = checkNotNull((local.firstPage() as LibraryBrowseView.Page).nextToken)
                val right = checkNotNull((unified.first() as UnifiedLibraryView.Page).nextToken)
                val before = (LibraryShelf(f.store).changeStamp() as LibraryChangeRead.Current).stamp
                f.store.assetTransaction { execSQL("UPDATE game_content_hash SET sha256='" + "c".repeat(64) + "'") }
                val after = (LibraryShelf(f.store).changeStamp() as LibraryChangeRead.Current).stamp
                assertEquals(before.gameState, after.gameState)
                assertTrue(after.aliasClock > before.aliasClock)
                assertEquals(LibraryBrowseView.Changed, local.next(left))
                assertEquals(UnifiedLibraryView.Changed, unified.next(right))
            } finally { local.close(); unified.close() }
        }
    }

    private fun sha(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private suspend fun everyPair(aliases: GameAliases): List<StoredTwicePair> = buildList {
        var after: Pair<UUID, UUID>? = null
        while (true) {
            val page = aliases.pairsAfter(after)
            addAll(page)
            if (page.size < GameAliases.MAX) break
            after = aliases.cursorOf(page.last())
        }
    }

    private suspend fun everyShownOnce(aliases: GameAliases): List<ShownOnce> = buildList {
        var after: UUID? = null
        while (true) {
            val page = aliases.shownOnceAfter(after)
            addAll(page)
            if (page.size < GameAliases.MAX) break
            after = page.last().copy.gameId
        }
    }

    /**
     * Codex release re-audit 3 (INV-829): fifty pairs, past the 48 the person's list reads. Every pair and every copy
     * shown once is reached a page at a time; restoring the last one by ID shows it and forgets its relation in one
     * save, the other 49 decisions untouched, and the pair is offered again.
     */
    @Test fun everyPairAndCopyShownOnceIsReachedPastTheFirstPage() = runBlocking {
        withLibraryScanFixture { f ->
            val names = (1..50).map { "Game%02d".format(it) }
            f.flatFiles = names.flatMap {
                listOf("$it.gbc" to cartridge(), "${it.lowercase()}.gbc" to cartridge())
            }.toMap()
            f.roots(1)
            val scanned = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()
            assertTrue("the library publishes: $scanned", scanned is LibraryScanStatus.Published)
            val hashes = GameContentHashes.forTesting(f.store)
            val targets = buildList {
                var after: ContentHashTarget? = null
                while (true) {
                    val page = hashes.nominated(after)
                    addAll(page)
                    if (page.size < GameContentHashes.BATCH) break
                    after = page.last()
                }
            }
            assertEquals("precondition: every copy is nominated", 100, targets.size)
            targets.forEach { assertTrue(hashes.record(it, sha(it.displayName.lowercase()))) }
            val aliases = GameAliases.forTesting(f.store)
            assertEquals("the person's list reads one page", GameAliases.MAX, aliases.pairs().size)
            val undecided = everyPair(aliases)
            assertEquals("every pair is reached past the first page", 50, undecided.size)
            val late = undecided.single { it.kept.title?.lowercase()?.startsWith("game50") == true }
            assertEquals("a pair past the title page is found by its own IDs the other way round", late.copy.gameId,
                aliases.reversed(late)?.kept?.gameId)
            val shelf = LibraryShelf(f.store)
            for (pair in undecided) {
                assertEquals(ShelfWrite.Saved, shelf.hide(pair.copy, true))
                aliases.record(pair.kept.gameId, pair.copy.gameId)
            }
            assertEquals("the person's list reads one page", GameAliases.MAX, aliases.shownOnce().size)
            assertEquals("and more when asked", 50, aliases.shownOnce(GameAliases.MAX * 2).size)
            val all = everyShownOnce(aliases)
            assertEquals("every copy shown once is reached", 50, all.map { it.copy.gameId }.toSet().size)
            val last = all.maxBy { it.copy.gameId.toString() }
            // Codex release re-audit 4: the copy's proof goes stale (time and size since its hash). A decided copy
            // stays findable, by the person's list and by the automatic pass, and still offers no new pair.
            f.store.assetTransaction {
                usePrepared("UPDATE game_content_hash SET lastModifiedMillis=lastModifiedMillis+1, " +
                    "sizeBytes=sizeBytes+1 WHERE documentId=(SELECT e.sourceDocumentId FROM library_browse_entry e " +
                    "JOIN library_browse_head h ON h.browseId=e.browseId AND h.scopeKind='local_library' " +
                    "WHERE e.gameId=?)") {
                    it.bindText(1, last.copy.gameId.toString()); it.step()
                }
                check(usePrepared("SELECT changes()") { it.step() && it.getLong(0) == 1L })
            }
            assertEquals("a stale proof keeps the decided copy on the list", 50,
                aliases.shownOnce(GameAliases.MAX * 2).size)
            assertEquals("and in the automatic pass", all.map { it.copy.gameId }.toSet(),
                everyShownOnce(aliases).map { it.copy.gameId }.toSet())
            assertEquals(ShelfWrite.Saved, aliases.restoreAutomatic(last))
            assertEquals("only the restored copy left; the other 49 decisions stay",
                all.map { it.copy.gameId }.toSet() - last.copy.gameId,
                everyShownOnce(aliases).map { it.copy.gameId }.toSet())
            assertTrue("its relation is forgotten in the same save", aliases.copiesOf(last.keptGameId).isEmpty())
            // Its proof is stale, so the pair is not offered again until it is hashed anew: a new decision needs
            // current proof, while the old decision was undone from its record alone.
            assertTrue("a stale pair is never offered", everyPair(aliases).isEmpty())
            val fresh = all.filter { it.copy.gameId != last.copy.gameId }.maxBy { it.copy.gameId.toString() }
            assertEquals(ShelfWrite.Saved, aliases.restoreAutomatic(fresh))
            assertEquals("a pair with current proof is offered again", setOf(fresh.copy.gameId, fresh.keptGameId),
                everyPair(aliases).single().let { setOf(it.kept.gameId, it.copy.gameId) })
        }
    }

    /** Codex release re-audit 4: a copy in more than 48 collections hands every one of them to the game that stays. */
    @Test fun everyCollectionOfTheCopyIsRead() = runBlocking {
        withLibraryScanFixture { f ->
            val aliases = library(f)
            val pair = aliases.pairs().single()
            repeat(GameAliases.MAX + 1) { index ->
                val collection = UUID.randomUUID()
                suspend fun command(action: CollectionAction): CollectionWrite {
                    val snapshot = f.store.snapshot()
                    return LibraryCollections.forTesting(f.store).execute(CollectionCommand(snapshot.generation,
                        snapshot.epoch, UUID.randomUUID(), collection, action, 0, 7_000,
                        name = if (action == CollectionAction.CREATE) "Shelf $index" else null,
                        position = if (action == CollectionAction.CREATE) index.toLong() else null,
                        gameId = if (action == CollectionAction.MEMBER) pair.copy.gameId else null,
                        identityLinkRevision = if (action == CollectionAction.MEMBER)
                            pair.copy.identityLinkRevision else null,
                        present = if (action == CollectionAction.MEMBER) true else null))
                }
                assertTrue(command(CollectionAction.CREATE) is CollectionWrite.Durable)
                assertTrue(command(CollectionAction.MEMBER) is CollectionWrite.Durable)
            }
            assertEquals("all 49 collections of the copy are read", GameAliases.MAX + 1,
                aliases.pairs().single().let { if (it.copy.gameId == pair.copy.gameId) it else aliases.reversed(it)!! }
                    .copyCollections.size)
        }
    }

    /** Puts [game] in a new collection, as another view of the app would; the collection's ID. */
    private suspend fun joinNewCollection(f: LibraryScanFixture, game: LibraryGamePreview): UUID {
        val collection = UUID.randomUUID()
        val snapshot = f.store.snapshot()
        assertTrue(LibraryCollections.forTesting(f.store).execute(CollectionCommand(snapshot.generation,
            snapshot.epoch, UUID.randomUUID(), collection, CollectionAction.CREATE, 0, 7_000,
            name = "Added elsewhere", position = 0L)) is CollectionWrite.Durable)
        setMember(f, collection, game, true, 0)
        return collection
    }

    /** Adds [game] to, or takes it out of, [collection], from its member revision [expected]. */
    private suspend fun setMember(f: LibraryScanFixture, collection: UUID, game: LibraryGamePreview, present: Boolean,
        expected: Long) {
        val snapshot = f.store.snapshot()
        assertTrue(LibraryCollections.forTesting(f.store).execute(CollectionCommand(snapshot.generation,
            snapshot.epoch, UUID.randomUUID(), collection, CollectionAction.MEMBER, expected, 7_000,
            gameId = game.gameId, identityLinkRevision = game.identityLinkRevision, present = present))
            is CollectionWrite.Durable)
    }

    /**
     * Codex release re-audit 5: Show once from a list read before the copy was favorited, or put in a collection,
     * elsewhere stops instead of hiding it, so that choice is never left only on the hidden copy; a pair read now
     * still shows once.
     */
    @Test fun showOnceFromAnOlderListStopsWhenTheCopyChangedSince() = runBlocking {
        withLibraryScanFixture { f ->
            val aliases = library(f)
            val shown = aliases.pairs().single()
            assertEquals(ShelfWrite.Saved, LibraryShelf(f.store).favorite(shown.copy, true))
            assertEquals("a favorite added since", ShelfWrite.ChangedElsewhere, aliases.confirmShownOnce(shown))
            val reread = aliases.pairs().single()
            val collection = joinNewCollection(f, reread.copy)
            assertEquals("a collection joined since", ShelfWrite.ChangedElsewhere, aliases.confirmShownOnce(reread))
            assertTrue("nothing was hidden", aliases.shownOnce().isEmpty())
            // Control: Show once's own transfers (the favorite and the collection, onto the game that stays) let a
            // pair read now show once.
            val current = aliases.pairs().single()
            assertEquals(ShelfWrite.Saved, LibraryShelf(f.store).favorite(current.kept, true))
            setMember(f, collection, current.kept, true, 0)
            assertEquals("a pair read now, with its transfers done, still shows once", ShelfWrite.Saved,
                aliases.confirmShownOnce(aliases.pairs().single()))
        }
    }

    /**
     * Codex release re-audit 6: both games favorited, or both in a collection, when the list was read; the game that
     * stays is then unfavorited, or taken out of the collection, elsewhere. Show once stops, so the favorite or the
     * collection is never left only on the hidden copy.
     */
    @Test fun showOnceStopsWhenTheKeptGameLostWhatTheCopyStillHas() = runBlocking {
        withLibraryScanFixture { f ->
            val aliases = library(f)
            val start = aliases.pairs().single()
            val shelf = LibraryShelf(f.store)
            assertEquals(ShelfWrite.Saved, shelf.favorite(start.copy, true))
            assertEquals(ShelfWrite.Saved, shelf.favorite(aliases.pairs().single().kept, true))
            val bothFavorite = aliases.pairs().single()
            assertEquals(ShelfWrite.Saved, shelf.favorite(bothFavorite.kept, false))
            assertEquals("the kept game unfavorited since", ShelfWrite.ChangedElsewhere,
                aliases.confirmShownOnce(bothFavorite))
            assertEquals(ShelfWrite.Saved, shelf.favorite(aliases.pairs().single().copy, false))
            val collection = joinNewCollection(f, aliases.pairs().single().copy)
            setMember(f, collection, aliases.pairs().single().kept, true, 0)
            val bothIn = aliases.pairs().single()
            setMember(f, collection, bothIn.kept, false, bothIn.copyCollections.single().keptMemberRevision)
            assertEquals("the kept game taken out of the collection since", ShelfWrite.ChangedElsewhere,
                aliases.confirmShownOnce(bothIn))
            assertTrue("nothing was hidden", aliases.shownOnce().isEmpty())
        }
    }

    /**
     * Codex release re-audit 7: Show once the other way round (the game that stays is the offered copy) reads the
     * collections of the game it hides, in that very direction: a collection only the game that stays is in is not a
     * change, and the pair shows once.
     */
    @Test fun theOtherWayRoundReadsTheCollectionsOfTheGameItHides() = runBlocking {
        withLibraryScanFixture { f ->
            val aliases = library(f)
            joinNewCollection(f, aliases.pairs().single().copy)
            val reversed = checkNotNull(aliases.reversed(aliases.pairs().single()))
            assertTrue("the game hidden this way round is in no collection", reversed.copyCollections.isEmpty())
            assertEquals("shown once the other way round, nothing having changed", ShelfWrite.Saved,
                aliases.confirmShownOnce(reversed))
            assertEquals(reversed.copy.gameId, aliases.shownOnce().single().copy.gameId)
        }
    }

    /** Two copies of one game in two folders, both hashed alike; the aliases. */
    private suspend fun twoFolders(f: LibraryScanFixture): GameAliases {
        f.treeFiles = mapOf("root-0" to mapOf("Twin.gbc" to cartridge()), "root-1" to mapOf("Twin.gbc" to cartridge()))
        f.roots(2)
        val scanned = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
            publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()
        assertTrue("the library publishes: $scanned", scanned is LibraryScanStatus.Published)
        val hashes = GameContentHashes.forTesting(f.store)
        hashes.nominated().forEach { assertTrue(hashes.record(it, hash)) }
        return GameAliases.forTesting(f.store)
    }

    /**
     * Codex release re-audit 8: the Games stored twice screen's pair keeps the game on this device by the same rule as
     * the automatic pass, Goldenage's own direct device folders (`shared-`) included, whichever game ID sorts first;
     * its Show once hides the other.
     */
    @Test fun theScreensPairKeepsTheGameOnGoldenagesOwnDirectDeviceFolder() = runBlocking {
        for (deviceSortsSecond in listOf(true, false)) withLibraryScanFixture { f ->
            val aliases = twoFolders(f)
            val ids = aliases.pairs().single().let { listOf(it.kept.gameId, it.copy.gameId) }.sortedBy { it.toString() }
            val device = if (deviceSortsSecond) ids[1] else ids[0]
            f.store.assetTransaction {
                usePrepared("UPDATE library_root SET " +
                    "providerAuthority='com.goldenageretro.launcher.proof.ownedfolders'," +
                    "treeDocumentId='shared-primary' " +
                    "WHERE rootId=(SELECT g.rootId FROM library_browse_head h " +
                    "JOIN library_browse_entry e ON e.browseId=h.browseId JOIN scan_generation g " +
                    "ON g.generationId=e.sourceGenerationId WHERE h.scopeKind='local_library' AND e.gameId=?)") {
                    it.bindText(1, device.toString()); it.step()
                }
            }
            val pair = aliases.pairs().single()
            assertEquals("the device game stays (device sorts second: $deviceSortsSecond)", device, pair.kept.gameId)
            assertEquals(ShelfWrite.Saved, aliases.confirmShownOnce(pair))
            assertEquals("the other is hidden", ids.single { it != device }, aliases.shownOnce().single().copy.gameId)
        }
    }

    /**
     * Codex release re-audit 8: a screen order saved for one copy only is a difference (the other plays unswapped), so
     * the pair is not offered Show once and the setting is never left only on a hidden copy; equal orders are not.
     */
    @Test fun aScreenOrderSetOnOneCopyOnlyIsADifference() = runBlocking {
        withLibraryScanFixture { f ->
            val aliases = library(f)
            val pair = aliases.pairs().single()
            suspend fun order(game: UUID, swapped: Boolean) = f.store.assetTransaction {
                usePrepared("INSERT OR REPLACE INTO game_screen_order(gameId,swapped,revision) VALUES (?,?,1)") {
                    it.bindText(1, game.toString()); it.bindLong(2, if (swapped) 1 else 0); it.step()
                }
            }
            order(pair.copy.gameId, true)
            assertEquals("swapped on the copy only", setOf(StoredTwiceDifference.SCREEN_ORDER),
                aliases.pairs().single().differences)
            order(pair.kept.gameId, true)
            assertTrue("the same on both", aliases.pairs().single().differences.isEmpty())
            order(pair.copy.gameId, false)
            assertEquals("unswapped saved on the copy, swapped on the kept game",
                setOf(StoredTwiceDifference.SCREEN_ORDER), aliases.pairs().single().differences)
        }
    }
}
