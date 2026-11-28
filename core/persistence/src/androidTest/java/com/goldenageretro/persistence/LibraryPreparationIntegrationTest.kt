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
import android.provider.DocumentsContract
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryPreparationIntegrationTest {
    @Test fun actualControllerAccountsForOrdinaryFilesAndDirectoriesWithoutOpeningThem() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.folderDepth = 3; f.roots(1)
            val controller = f.controller(preparation = { coordinator(f) })
            assertEquals(LibraryScanStatus.PreparationFinished, controller.scanGames())
            val state = state(f)
            assertEquals("complete", state.phase); assertEquals(5L, state.observationCount)
            assertEquals(2L, state.boundCount); assertEquals(3L, state.directoryCount); assertEquals(0L, state.unresolvedCount)
            assertEquals(0, f.opens.get()); assertEquals(2L, f.count("local_library_source_identity"))
            assertEquals(0L, f.count("reconciliation_outcome"))
            val queries = f.queries.get()
            assertEquals(LibraryScanStatus.RecoveryAvailable, controller.recover())
            assertEquals(queries, f.queries.get()); assertEquals(state, state(f))
        }
    }

    @Test fun descriptorChecksPrecedePreparationAndDescriptorIdentityIsReused() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val controller = f.controller(preparation = {
                assertEquals(1L, f.count("content_set")); assertEquals(0L, f.count("library_preparation"))
                coordinator(f)
            })
            assertEquals(LibraryScanStatus.PreparationFinished, controller.scanGames())
            assertEquals(2L, state(f).boundCount)
            assertEquals(1L, f.count("content_set"))
            assertEquals(2L, f.count("game_identity", "kind='local_library'"))
            assertEquals(1, f.opens.get())
        }
    }

    @Test fun emptyCompletedScopeIsPreparedWithoutInventedGames() = runBlocking {
        withLibraryScanFixture { f ->
            f.includeDescriptor = false; f.roots(2)
            assertEquals(LibraryScanStatus.PreparationFinished, f.controller(preparation = { coordinator(f) }).scanGames())
            assertEquals(2L, state(f).completedRootCount); assertEquals(0L, state(f).observationCount)
            assertEquals(0L, f.count("library_preparation_item")); assertEquals(0L, f.count("game_identity"))
        }
    }

    @Test fun overlappingRootsUseAndroidAuthorityOnceAndBindThroughSelectedOwner() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.overlap = true; f.roots(2)
            val calls = AtomicInteger()
            val controller = f.controller(preparation = { coordinator(f, androidVerifier(f, calls)) })
            assertEquals(LibraryScanStatus.PreparationFinished, controller.scanGames())
            assertEquals(2, calls.get()); assertEquals(1L, f.count("library_preparation_proof"))
            assertEquals(0L, f.count("library_preparation_proof_claim"))
            assertEquals(4L, state(f).boundCount); assertEquals(1L, state(f).directoryCount)
            assertEquals(2L, f.count("game_identity", "kind='local_library'"))
            assertEquals(0L, f.count("library_preparation_item", "kind='bound' AND ownerRootId<>(SELECT rootId FROM library_root WHERE treeDocumentId='root-1')"))
        }
    }

    @Test fun completedUnknownIsAttemptedOnceAndAccountsForEveryPeerObservation() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.overlap = true; f.roots(2)
            var calls = 0
            val controller = f.controller(preparation = { coordinator(f, RootScopeProofVerifier { _, _ ->
                calls++; RootScopeRelation.Unknown to RootScopeProofKind.Unsupported
            }) })
            assertEquals(LibraryScanStatus.PreparationFinished, controller.scanGames())
            assertEquals(1, calls); assertEquals(4L, state(f).unresolvedCount); assertEquals(1L, state(f).directoryCount)
            assertEquals(4L, f.count("library_preparation_item", "reason='OwnershipUnresolved'"))
            assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("root_scope_relation"))
        }
    }

    @Test fun actualOverflowAndConflictingMetadataStaySemanticWithoutProviderCalls() = runBlocking {
        for (overflow in listOf(false, true)) withLibraryScanFixture { f ->
            val roots = if (overflow) 18 else 2
            f.entryDisplayName = "game.rom"; f.overlap = true; f.roots(roots)
            val controller = f.controller(preparation = {
                // Synthetic shared namespace. Normalize parent metadata before capturing preparation.
                f.store.assetTransaction {
                    execSQL("UPDATE scan_observation SET parentDocumentId='root-1' WHERE documentId IN ('root-1-bin','root-1-entry')")
                    if (!overflow) execSQL("UPDATE scan_observation SET sizeBytes=sizeBytes+1 WHERE generationId=(SELECT requestedGenerationId FROM scan_action_root ORDER BY rootId LIMIT 1) AND mimeType<>'vnd.android.document/directory'")
                }
                coordinator(f)
            })
            assertEquals(LibraryScanStatus.PreparationFinished, controller.scanGames())
            assertEquals(roots * 2L, state(f).unresolvedCount)
            val reason = if (overflow) "MatchLimitReached" else "ConflictingMetadata"
            assertEquals(roots * 2L, f.count("library_preparation_item", "reason='$reason'"))
            assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("library_preparation_proof"))
        }
    }

    @Test fun deniedGrowthAndChangedSelectedOwnerDiscoveryStopWithoutBinding() = runBlocking {
        for (denied in listOf(true, false)) withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.roots(1)
            var discoveries = 0
            val controller = f.controller(preparation = {
                val progress = LibraryPreparationProgress.forTesting(f.store, ReconciliationGrowthBudget({ !denied }))
                LibraryPreparationCoordinator.forTesting(progress, {
                    discoveries++
                    if (discoveries == 2) f.store.assetTransaction { execSQL("UPDATE scan_observation SET sizeBytes=sizeBytes+1 WHERE mimeType<>'vnd.android.document/directory'") }
                    SourceObservationDiscovery.forStore(f.store)
                }, noProof())
            })
            assertEquals(if (denied) LibraryScanStatus.Failed else LibraryScanStatus.StoreChanged, controller.scanGames())
            assertEquals(0L, f.count("library_preparation_item")); assertEquals(0L, f.count("game_identity"))
            assertEquals(if (denied) 0 else 2, discoveries)
        }
    }

    @Test fun explicitResumeUsesSavedCursorAndSameAttemptWithoutRescanning() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.roots(1)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val action = action(f)
            val progress = LibraryPreparationProgress.forStore(f.store)
            var result = progress.begin(action.actionId)
            while (result is LibraryPreparationResult.Found) {
                val row = result.state
                result = progress.advance(action.actionId, UUID.fromString(row.attemptId), row.preparationRevision)
            }
            val needed = result as LibraryPreparationResult.NeedsOwnership
            val source = SourceObservationDiscovery.forStore(f.store)
            try {
                assertTrue(source.begin(action, needed.receipt, needed.observation.metadata.documentId) is ActionDocumentDiscoveryResult.Found)
                assertTrue(progress.bind(action.actionId, UUID.fromString(needed.state.attemptId), needed.state.preparationRevision, source) is LibraryPreparationResult.Found)
            } finally { source.close(); progress.close() }
            val prior = state(f); val queries = f.queries.get()
            assertEquals(1L, prior.boundCount)
            assertEquals(LibraryScanStatus.PreparationFinished, coordinator(f).run(action))
            assertEquals(prior.attemptId, state(f).attemptId); assertEquals(2L, state(f).boundCount)
            assertEquals(queries, f.queries.get()); assertEquals(2L, f.count("local_library_source_identity"))
        }
    }

    @Test fun interruptedProofCannotBeAutomaticallyRetriedOnReopen() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.overlap = true; f.roots(2)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            var calls = 0
            val first = coordinator(f, RootScopeProofVerifier { _, _ -> calls++; throw CancellationException("Held proof interrupted") })
            assertEquals(LibraryScanStatus.Stopped, first.run(action(f)))
            assertEquals(1, calls); assertEquals(1L, f.count("library_preparation_proof_claim"))
            val saved = state(f)
            assertEquals(LibraryScanStatus.RecoveryAvailable, coordinator(f).run(action(f)))
            assertEquals(saved, state(f)); assertEquals(0L, f.count("library_preparation_proof"))
            assertEquals(0L, f.count("game_identity"))
        }
    }

    @Test fun stopRetainsControllerGateUntilAndroidProofActuallyReturns() = runBlocking { heldProof(false) }
    @Test fun parentCancellationRetainsControllerGateUntilAndroidProofActuallyReturns() = runBlocking { heldProof(true) }

    @Test fun stopDuringPreparationConstructionClosesLateWorkWithoutRunning() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.roots(1)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var ran = 0; var closed = 0
            val controller = f.controller(preparation = {
                entered.complete(Unit); release.await()
                object : LibraryPreparationWork {
                    override suspend fun run(action: ScanActionSnapshot): LibraryScanStatus { ran++; return LibraryScanStatus.PreparationFinished }
                    override fun close() { closed++ }
                }
            })
            val pending = async { controller.scanGames() }
            entered.await(); assertEquals(LibraryScanStatus.Stopped, controller.stop())
            assertEquals(LibraryScanStatus.Busy, f.controller().scanGames())
            release.complete(Unit); assertEquals(LibraryScanStatus.Stopped, pending.await())
            assertEquals(0, ran); assertTrue(closed > 0); assertEquals(0L, f.count("library_preparation"))
        }
    }

    @Test fun descriptorFailureDoesNotConstructPreparation() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val controller = f.controller(preparation = { error("Preparation after descriptor failure") }, factory = {
                object : LibraryDescriptorWork {
                    override suspend fun run(action: ScanActionSnapshot) = LibraryScanStatus.Failed
                    override fun close() = Unit
                }
            })
            assertEquals(LibraryScanStatus.Failed, controller.scanGames())
            assertEquals(0L, f.count("library_preparation"))
        }
    }

    private suspend fun heldProof(cancelParent: Boolean) = withLibraryScanFixture { f ->
        f.entryDisplayName = "game.rom"; f.overlap = true; f.roots(2)
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val cancelled = CountDownLatch(1)
        val calls = AtomicInteger()
        val verifier = androidVerifier(f, calls, beforeCall = { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) },
            lifetime = { ForegroundProviderLifetime().also { it.signal.setOnCancelListener { cancelled.countDown() } } })
        val controller = f.controller(preparation = { coordinator(f, verifier) }); val replacement = f.controller()
        coroutineScope {
            val pending = async(Dispatchers.IO) { controller.scanGames() }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                if (cancelParent) pending.cancel() else assertEquals(LibraryScanStatus.Stopped, controller.stop())
                assertTrue(cancelled.await(2, TimeUnit.SECONDS)); assertFalse(pending.isCompleted)
                assertEquals(LibraryScanStatus.Busy, replacement.scanGames()); assertEquals(LibraryScanStatus.Busy, replacement.recover())
                assertEquals(1L, f.count("library_preparation_proof_claim")); assertEquals(0L, f.count("game_identity"))
            } finally { release.countDown(); withContext(NonCancellable) { pending.join() } }
            if (!cancelParent) assertEquals(LibraryScanStatus.Stopped, pending.await())
        }
        assertEquals(1, calls.get()); assertEquals(0L, f.count("root_scope_relation"))
        assertEquals(0L, f.count("library_preparation_proof")); assertEquals(1L, f.count("library_preparation_proof_claim"))
        assertEquals(LibraryScanStatus.Idle, replacement.recover()); assertEquals(1, calls.get())
    }

    private suspend fun androidVerifier(f: LibraryScanFixture, calls: AtomicInteger, beforeCall: () -> Unit = {},
        lifetime: () -> ForegroundProviderLifetime = { ForegroundProviderLifetime() }) =
        RootScopeAndroidAuthority(RootScopeAndroidSnapshots(f.store, f.store.snapshot().generation), object : RootScopeAndroidCalls {
            override fun hasPersistedRead(treeUri: Uri) = true
            override fun isChild(parent: Uri, child: Uri): Boolean {
                calls.incrementAndGet(); beforeCall()
                return DocumentsContract.getDocumentId(parent) == "root-0" && DocumentsContract.getDocumentId(child) == "root-1"
            }
        }, { "personal" }, lifetime)

    private fun noProof() = RootScopeProofVerifier { _, _ -> error("Unexpected provider work") }
    private suspend fun coordinator(f: LibraryScanFixture, verifier: RootScopeProofVerifier = noProof()) =
        LibraryPreparationCoordinator.forStore(f.store, verifier)
    private suspend fun action(f: LibraryScanFixture) = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
    private suspend fun state(f: LibraryScanFixture): LibraryPreparationRow {
        val progress = LibraryPreparationProgress.forStore(f.store)
        return try { (progress.inspect(action(f).actionId) as LibraryPreparationResult.Found).state } finally { progress.close() }
    }
}
