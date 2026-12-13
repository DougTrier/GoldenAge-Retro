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
import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Library change stamp (baselines 250/252/302): what each part means when compared, and what the actual store's
 * bounded read may say. Expected values are written here from the contract; every store read is checked to write nothing.
 */
@RunWith(AndroidJUnit4::class)
class LibraryChangeStampTest {
    private val head = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val base = LibraryChangeStamp("generation-a", head, 4L, 10L, 20L, 30L, 40L, 50L, 60L)

    @Test fun everyCommittedComponentIsAChangeInBothDirections() {
        for ((part, newer) in listOf(
            "generation" to base.copy(generation = "generation-b"),
            "head withdrawn" to base.copy(browseId = null),
            "head replaced" to base.copy(browseId = "7c9e6679-7425-40de-944b-e07fc1f90ae7"),
            "head revision" to base.copy(browseHeadRevision = 5L),
            "game choices" to base.copy(gameState = 11L),
            "folder registry" to base.copy(roots = 21L),
            "folder choices" to base.copy(folderChoices = 41L),
            "folder choices with membership" to base.copy(folderChoices = 41L, membership = 31L),
            "game choices with only ignored clocks" to base.copy(gameState = 11L, browseClock = 51L, storeRevision = 61L),
        )) {
            assertEquals(part, LibraryChange.Changed, newer.against(base))
            assertEquals(part, LibraryChange.Changed, base.against(newer))
        }
    }

    @Test fun membershipAloneIsMembershipOnlyAndIgnoredClocksAloneAreUnchanged() {
        assertEquals(LibraryChange.Unchanged, base.copy().against(base))
        for (newer in listOf(base.copy(membership = 31L), base.copy(membership = 31L, browseClock = 51L, storeRevision = 61L))) {
            assertEquals("$newer", LibraryChange.MembershipOnly, newer.against(base))
            assertEquals("$newer", LibraryChange.MembershipOnly, base.against(newer))
        }
        // A reset-checkpoint ordering clock and settings revisions never become library changes.
        for (newer in listOf(base.copy(browseClock = 51L), base.copy(storeRevision = 61L), base.copy(browseClock = 51L, storeRevision = 61L))) {
            assertEquals("$newer", LibraryChange.Unchanged, newer.against(base))
            assertEquals("$newer", LibraryChange.Unchanged, base.against(newer))
        }
        // Scanner membership and settings revisions are separate parts with separate outcomes, never one clock.
        assertNotEquals(base.copy(membership = 31L).against(base), base.copy(storeRevision = 61L).against(base))
        val empty = LibraryChangeStamp("generation-a", null, 0L, 0L, 0L, 0L)
        assertEquals(LibraryChangeStamp("generation-a", null, 0L, 0L, 0L, 0L, 0L, 0L, 0L), empty)
    }

    @Test fun supersededStampLeavesTheQueueBeforeTheWriterIsReleased() = runBlocking {
        store { s ->
            val shelf = LibraryShelf(s)
            val expected = LibraryChangeRead.Current(stamp(s))
            val starts = AtomicInteger()
            val previous = TransactionProbe.onStep
            TransactionProbe.onStep = { step, _ -> if (step == TransactionStep.BeforeBegin) starts.incrementAndGet() }
            try {
                s.holdWriterForTesting()
                val live = try {
                    // Same dispatcher as the store, so each read suspends at the held admission mutex.
                    val obsolete = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { shelf.changeStamp() }
                    assertTrue(obsolete.isActive)
                    withTimeout(5_000) { obsolete.cancelAndJoin() }
                    assertTrue(obsolete.isCancelled)
                    assertTrue(s.writerHeldForTesting)
                    assertEquals(0, starts.get())
                    async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { shelf.changeStamp() }
                        .also { assertTrue(it.isActive) }
                } finally {
                    s.releaseWriterForTesting()
                }
                assertEquals(expected, withTimeout(5_000) { live.await() })
                assertEquals("only the replacement reached the writer", 1, starts.get())
            } finally {
                TransactionProbe.onStep = previous
            }
        }
    }

    @Test fun cancellationAfterStampAdmissionStillFinishesTheQualifiedTransaction() = runBlocking {
        store { s ->
            val shelf = LibraryShelf(s)
            val expected = LibraryChangeRead.Current(stamp(s))
            // The writer attempts INSERT OR IGNORE on its singleton at transaction start. Count only commits
            // in a temporary table on this disposable connection, without changing any durable metadata.
            s.assetTransaction {
                execSQL("CREATE TEMP TABLE stamp_commits (marker INTEGER)")
                execSQL("CREATE TEMP TRIGGER stamp_probe BEFORE INSERT ON main.store_meta " +
                    "BEGIN INSERT INTO stamp_commits VALUES (1); END")
            }
            val admitted = launch(Dispatchers.IO, start = CoroutineStart.LAZY) { shelf.changeStamp() }
            val previous = TransactionProbe.onStep
            TransactionProbe.onStep = { step, policy ->
                if (step == TransactionStep.BeforeBegin) {
                    assertTrue(s.writerHeldForTesting)
                    assertEquals(2L, checkNotNull(policy).synchronous)
                    assertEquals("wal", policy.journal)
                    assertEquals(1L, policy.foreignKeys)
                    admitted.cancel()
                }
            }
            try {
                withTimeout(5_000) { admitted.join() }
                assertTrue(admitted.isCancelled)
            } finally {
                TransactionProbe.onStep = previous
            }
            s.assetTransaction {
                execSQL("DROP TRIGGER stamp_probe")
                assertEquals("the admitted read and this inspection", 2L, number("SELECT COUNT(*) FROM stamp_commits"))
            }
            assertEquals(expected, shelf.changeStamp())
        }
    }

    @Test fun aFreshStoreReadsABoundedCurrentStampWithNoHeadAndWritesNothing() = runBlocking {
        store { s ->
            val generation = s.snapshot().generation.toString()
            s.assetTransaction { meta ->
                val read = readChecked(meta)
                assertEquals(LibraryChangeRead.Current(LibraryChangeStamp(generation, null, 0L, 0L, 0L, 0L, 0L, 0L, meta.revision)), read)
            }
        }
    }

    @Test fun settingsAndSourceEvidenceWritesAreNotLibraryChanges() = runBlocking {
        store { s ->
            val initial = s.snapshot(); val before = stamp(s)
            s.assetTransaction { execSQL("INSERT INTO platform VALUES('stamp-test',1)") }
            val command = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual", listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
            assertTrue(s.edit(command) is EditResult.Durable)
            val after = stamp(s)
            assertTrue("the settings write did commit: ${before.storeRevision} -> ${after.storeRevision}", after.storeRevision > before.storeRevision)
            assertEquals(before.copy(storeRevision = after.storeRevision), after)
            assertEquals(LibraryChange.Unchanged, after.against(before))
            // A folder registry write is a committed library change.
            s.assetTransaction { execSQL("INSERT INTO library_root VALUES ('one',NULL,NULL,'unavailable',1,NULL,NULL,NULL)") }
            val registered = stamp(s)
            assertEquals(after.roots + 1, registered.roots)
            assertEquals(LibraryChange.Changed, registered.against(after))
        }
    }

    @Test fun anActualFolderTickIsAChangeWhileScanStagingNeverMovesFolderChoices() = runBlocking {
        withLibraryScanFixture { f ->
            val id = prepare(f); val folders = selection(f)
            val start = stamp(f.store)
            assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
            val ticked = stamp(f.store)
            assertTrue("${start.folderChoices} -> ${ticked.folderChoices}", ticked.folderChoices > start.folderChoices)
            assertEquals(LibraryChange.Changed, ticked.against(start))
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val staged = stamp(f.store)
            assertEquals("scan staging never moves folder choices", ticked.folderChoices, staged.folderChoices)
            assertTrue("${ticked.membership} -> ${staged.membership}", staged.membership > ticked.membership)
            assertNotEquals("moved membership is never unchanged", LibraryChange.Unchanged, staged.against(ticked))
            publishBrowse(f)
            val published = stamp(f.store)
            val browseId = requireNotNull(published.browseId)
            assertEquals("the published head is canonical", UUID.fromString(browseId).toString(), browseId)
            assertTrue(published.browseHeadRevision > 0)
            assertEquals(staged.folderChoices, published.folderChoices)
            assertEquals(LibraryChange.Changed, published.against(staged))
        }
    }

    @Test fun aMalformedPublishedHeadRevisionIsUnavailableNeverUnchanged() = runBlocking {
        withLibraryScanFixture { f ->
            prepare(f)
            assertTrue(scan(f) is LibraryScanStatus.Published); publishBrowse(f)
            val published = stamp(f.store)
            val saved = published.browseHeadRevision
            // Only the revision column the stamp itself reads is changed; a schema refusal fails here, never skips.
            for (value in listOf("0", "-1", "1.5", "'one'", "X'01'")) {
                f.store.assetTransaction { execSQL("UPDATE library_browse_head SET revision=$value WHERE scopeKind='local_library'") }
                repeat(2) { assertSame(value, LibraryChangeRead.Unavailable, read(f.store)) }
                f.store.assetTransaction { execSQL("UPDATE library_browse_head SET revision=$saved WHERE scopeKind='local_library'") }
                val restored = stamp(f.store)
                assertEquals(value, published.copy(browseClock = restored.browseClock), restored)
            }
        }
    }

    /**
     * The head may only name a real build row, so each malformed ID names a deliberately malformed candidate build:
     * a clone of the published build's current schema fields with activeSlot NULL, still on its legitimate projection.
     * The stored type and byte length are checked first, so every listed state is genuinely exercised.
     */
    @Test fun aMalformedNoncanonicalOversizedOrWrongTypeHeadIdIsUnavailable() = runBlocking {
        withLibraryScanFixture { f ->
            prepare(f)
            assertTrue(scan(f) is LibraryScanStatus.Published); publishBrowse(f)
            val published = stamp(f.store)
            val legitimate = requireNotNull(published.browseId)
            assertNotEquals("the case test needs a letter", legitimate, legitimate.uppercase())
            val heads = f.store.assetTransaction { headRows() }
            for ((value, stored) in listOf(
                "'${legitimate.uppercase()}'" to ("text" to 36L),            // a UUID, not its canonical text
                "'${legitimate.replace("-", "")}0000'" to ("text" to 36L),   // UUID length, no UUID shape
                "'${legitimate.dropLast(1)}g'" to ("text" to 36L),           // UUID shape, not hexadecimal
                "'${"é".repeat(18)}'" to ("text" to 36L),                    // 36 bytes, 18 characters
                "'${legitimate}0'" to ("text" to 37L),                       // one byte over
                "'${legitimate.dropLast(1)}'" to ("text" to 35L),            // one byte short
                "'${"x".repeat(4096)}'" to ("text" to 4096L),                // oversized, bounded
                "CAST('$legitimate' AS BLOB)" to ("blob" to 36L),            // the exact bytes, wrong type
            )) {
                f.store.assetTransaction {
                    execSQL("INSERT INTO library_browse_build($BUILD_COLUMNS) SELECT $value,$CLONED_FIELDS " +
                        "FROM library_browse_build WHERE browseId='$legitimate'")
                    execSQL("UPDATE library_browse_head SET browseId=$value WHERE scopeKind='local_library'")
                }
                assertEquals(value, stored, f.store.assetTransaction {
                    usePrepared("SELECT typeof(browseId),length(CAST(browseId AS BLOB)) FROM library_browse_head WHERE scopeKind='local_library'") {
                        check(it.step()); it.getText(0) to it.getLong(1)
                    }
                })
                repeat(2) { assertSame(value, LibraryChangeRead.Unavailable, read(f.store)) }
                f.store.assetTransaction {
                    execSQL("UPDATE library_browse_head SET browseId='$legitimate' WHERE scopeKind='local_library'")
                    execSQL("DELETE FROM library_browse_build WHERE browseId=$value")
                }
                val restored = stamp(f.store)
                assertEquals(value, published.copy(browseClock = restored.browseClock), restored)
                assertEquals(value, heads, f.store.assetTransaction { headRows() })
            }
        }
    }

    @Test fun aSecondLocalHeadIsRefusedByItsKeyAndOtherScopesNeverPolluteLocalAuthority() = runBlocking {
        withLibraryScanFixture { f ->
            prepare(f)
            assertTrue(scan(f) is LibraryScanStatus.Published); publishBrowse(f)
            val published = stamp(f.store)
            val legitimate = requireNotNull(published.browseId)
            val heads = f.store.assetTransaction { headRows() }
            assertEquals(1, heads.size)
            for (insert in listOf(
                "INSERT INTO library_browse_head(scopeKind,browseId,revision) VALUES('local_library','$legitimate',${published.browseHeadRevision + 1})",
                "INSERT INTO library_browse_head(scopeKind,browseId,revision) SELECT scopeKind,browseId,revision FROM library_browse_head")) {
                var failure: Throwable? = null
                try { f.store.assetTransaction { execSQL(insert) } } catch (refused: Exception) { failure = refused }
                val messages = generateSequence(failure) { it.cause }.mapNotNull { it.message }.toList()
                assertTrue("$insert: $messages", messages.any { "UNIQUE constraint failed: library_browse_head.scopeKind" in it })
                assertEquals(insert, heads, f.store.assetTransaction { headRows() })
                assertEquals("the refused write is wholly rolled back", published, stamp(f.store))
            }
            val malformed = "'${legitimate.uppercase()}'"
            assertNotEquals(legitimate, legitimate.uppercase())
            f.store.assetTransaction {
                execSQL("INSERT INTO library_browse_build($BUILD_COLUMNS) SELECT $malformed,$CLONED_FIELDS " +
                    "FROM library_browse_build WHERE browseId='$legitimate'")
            }
            // Other scopes, including case, padding and type variants of the local key, are separate keys.
            for (scope in listOf("'provider_library'", "'LOCAL_LIBRARY'", "'local_library '", "CAST('local_library' AS BLOB)")) {
                for ((browseId, revision) in listOf("'$legitimate'" to 999L, malformed to -1L)) {
                    f.store.assetTransaction {
                        execSQL("INSERT INTO library_browse_head(scopeKind,browseId,revision) VALUES($scope,$browseId,$revision)")
                    }
                    assertEquals("$scope/$browseId", 2, f.store.assetTransaction { headRows() }.size)
                    repeat(2) {
                        val now = stamp(f.store)
                        assertEquals("$scope/$browseId", published.copy(browseClock = now.browseClock), now)
                    }
                    f.store.assetTransaction {
                        execSQL("DELETE FROM library_browse_head WHERE NOT (typeof(scopeKind)='text' AND scopeKind='local_library')")
                    }
                    assertEquals("$scope/$browseId", heads, f.store.assetTransaction { headRows() })
                }
            }
            f.store.assetTransaction { execSQL("DELETE FROM library_browse_build WHERE browseId=$malformed") }
            val restored = stamp(f.store)
            assertEquals(published.copy(browseClock = restored.browseClock), restored)
        }
    }

    @Test fun everyMissingGuardedDependencyIsUnavailableAndRestoringItReadsCurrentAgain() = runBlocking {
        store { s ->
            val before = stamp(s)
            for (family in listOf("library_browse_clock_*", "library_projection_clock_*", "library_game_state_clock_*",
                "library_root_registry_*", "library_folder_choice_clock_*", "library_membership_clock_*")) {
                val triggers = s.assetTransaction {
                    usePrepared("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND name GLOB '$family' ORDER BY name") {
                        buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
                    }
                }
                assertTrue(family, triggers.isNotEmpty())
                for ((name, sql) in triggers) {
                    s.assetTransaction { execSQL("DROP TRIGGER $name") }
                    repeat(2) { assertSame(name, LibraryChangeRead.Unavailable, read(s)) }
                    s.assetTransaction { execSQL(sql) }
                    assertEquals(name, before, stamp(s))
                }
            }
        }
    }

    @Test fun exhaustedOrMalformedMembershipAndFolderClocksAreUnavailable() = runBlocking {
        for (clock in listOf("library_membership", "library_folder_choice")) {
            for (change in listOf("UPDATE ${clock}_epoch SET revision=9223372036854775806", "DELETE FROM ${clock}_epoch",
                "UPDATE ${clock}_epoch SET revision=-1", "UPDATE ${clock}_epoch SET revision=1.5",
                "INSERT INTO ${clock}_epoch VALUES(2,0)")) store { s ->
                s.assetTransaction {
                    val guards = usePrepared("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND name GLOB '${clock}_clock_guard_*'") {
                        buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
                    }
                    assertEquals(change, 3, guards.size)
                    guards.forEach { execSQL("DROP TRIGGER ${it.first}") }; execSQL(change); guards.forEach { execSQL(it.second) }
                }
                repeat(2) { assertSame(change, LibraryChangeRead.Unavailable, read(s)) }
            }
        }
    }

    @Test fun reopeningKeepsACleanStampAndKeepsRefusingAMissingFolderClockTrigger() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-change-stamp-reopen-${UUID.randomUUID()}.db"
        var s = DurableStore.open(context, name)
        try {
            s.snapshot()
            s.assetTransaction { execSQL("INSERT INTO library_root VALUES ('one',NULL,NULL,'unavailable',1,NULL,NULL,NULL)") }
            val before = stamp(s)
            s.close(); s = DurableStore.open(context, name)
            assertEquals("a clean reopen reads the same committed stamp", before, stamp(s))
            s.assetTransaction { execSQL("DROP TRIGGER library_folder_choice_clock_library_root_include_delete") }
            s.close(); s = DurableStore.open(context, name); s.snapshot()
            repeat(2) { assertSame(LibraryChangeRead.Unavailable, read(s)) }
        } finally { s.close(); deleteTestDatabase(context, name) }
    }

    /** One read in the caller's transaction, proved by the connection's own change counter to write nothing. */
    private suspend fun PooledConnection.readChecked(meta: StoreMeta): LibraryChangeRead {
        val before = number("SELECT total_changes()")
        val read = LibraryChangeStamps.read(this, meta)
        assertEquals("a stamp read never writes", before, number("SELECT total_changes()"))
        return read
    }
    private suspend fun read(store: DurableStore) = store.assetTransaction { meta -> readChecked(meta) }
    private suspend fun stamp(store: DurableStore): LibraryChangeStamp {
        val read = read(store)
        assertTrue("$read", read is LibraryChangeRead.Current)
        return (read as LibraryChangeRead.Current).stamp
    }
    private suspend fun PooledConnection.number(sql: String) = usePrepared(sql) { check(it.step()); it.getLong(0) }
    private suspend fun PooledConnection.headRows() =
        usePrepared("SELECT quote(scopeKind)||'|'||quote(browseId)||'|'||quote(revision) FROM library_browse_head ORDER BY 1") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
    private suspend fun store(test: suspend (DurableStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-change-stamp-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { store.snapshot(); test(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }

    // Folder ticks, scans and publication through the shipped paths (as LibraryFolderScopeTest).
    private class Provider : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) = parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = (0..2).map { "root-0-dir-System $it" to "System $it" }
    }
    private class Grants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { persisted -= uri }
    }
    private fun selection(f: LibraryScanFixture) =
        LibraryFolderSelection.forTesting(Grants(), StoreLibraryFolderRoots(f.store), LibraryFolderScopes(f.store, Provider())) { "personal" }
    private suspend fun prepare(f: LibraryScanFixture): String {
        val bytes = cartridge()
        f.treeFiles = mapOf("root-0" to (0..2).associate { "System $it/Game.gbc" to bytes })
        f.roots(1)
        return f.store.assetTransaction {
            usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId='root-0'") { check(it.step()); it.getText(0) }
        }
    }
    private suspend fun scan(f: LibraryScanFixture) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, RootScopeProofVerifier { _, _ -> error("single folder") }) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()
    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }
    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private companion object {
        // Every current library_browse_build field (LibraryBrowseBuildRow), named explicitly for the clone.
        const val BUILD_COLUMNS = "browseId,ownerGeneration,sourceBuildId,sourceHeadRevision,localeTag,sortVersion," +
            "normalizerVersion,phase,activeSlot,afterGameId,buildRevision,outputRevision,scannedCount,visibleCount," +
            "unavailableCount,unclassifiedCount"
        /** The published build's own values after its ID, except activeSlot: a candidate never takes the active slot. */
        const val CLONED_FIELDS = "ownerGeneration,sourceBuildId,sourceHeadRevision,localeTag,sortVersion," +
            "normalizerVersion,phase,NULL,afterGameId,buildRevision,outputRevision,scannedCount,visibleCount," +
            "unavailableCount,unclassifiedCount"
    }
}
