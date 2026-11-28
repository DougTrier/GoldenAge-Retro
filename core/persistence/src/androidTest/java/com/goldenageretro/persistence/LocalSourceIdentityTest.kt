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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSourceIdentityTest {
    @Test fun ordinaryBirthHasTwoOwnedClockWritesAndSurvivesRescanOfflineAndReopen() = runBlocking {
        ordinary { f ->
            val identities = LocalLibraryIdentities.forStore(f.store); val owner = source(f)
            val before = epoch(f); val settings = f.store.snapshot(); val queries = f.queries.get(); val opens = f.opens.get()
            val first = (identities.bind(owner) as LocalLibraryIdentityResult.Created).value
            assertNull(first.firstCandidateGameId); assertEquals(before + 2, epoch(f))
            assertEquals(settings, f.store.snapshot()); assertEquals(queries, f.queries.get()); assertEquals(opens, f.opens.get())
            val origin = origin(f, first.gameId)
            assertTrue(identities.bind(owner) is LocalLibraryIdentityResult.ObservationRefused)
            assertEquals(LocalLibraryIdentityResult.Found(first), identities.bind(source(f)))
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            assertEquals(LocalLibraryIdentityResult.Found(first), identities.bind(source(f)))
            assertArrayEquals(origin, origin(f, first.gameId))
            val variant = (identities.bind(source(f, "root-0-bin")) as LocalLibraryIdentityResult.Created).value
            assertNotEquals(first.gameId, variant.gameId)
            f.store.assetTransaction { execSQL("UPDATE library_root SET availability='offline',availabilityRevision=availabilityRevision+1") }
            assertEquals(LocalLibraryIdentityResult.Found(first), identities.find(first.source))
            f.store.close()
            val reopened = DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext, f.name)
            try { assertEquals(LocalLibraryIdentityResult.Found(first), LocalLibraryIdentities.forStore(reopened).find(first.source)) }
            finally { reopened.close() }
        }
    }

    @Test fun ordinaryAndDescriptorRecognitionReuseOneIdentityInBothDirections() = runBlocking {
        for (ordinaryFirst in listOf(true, false)) withLibraryScanFixture { f ->
            f.roots(1); f.entryDisplayName = if (ordinaryFirst) "game.rom" else "game.m3u"
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val identities = LocalLibraryIdentities.forStore(f.store)
            val first = (if (ordinaryFirst) identities.bind(source(f)) else identities.bind(f.currentCandidates().single())) as LocalLibraryIdentityResult.Created
            val original = if (ordinaryFirst) origin(f, first.value.gameId) else null
            f.entryDisplayName = if (ordinaryFirst) "game.m3u" else "game.rom"
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val later = if (ordinaryFirst) identities.bind(f.currentCandidates().single()) else identities.bind(source(f))
            assertEquals(LocalLibraryIdentityResult.Found(first.value), later)
            assertEquals(1L, f.count("game_identity", "kind='local_library'"))
            assertEquals(if (ordinaryFirst) 1L else 0L, f.count("local_library_source_identity"))
            assertEquals(if (ordinaryFirst) 0L else 1L, f.count("local_library_identity"))
            if (original != null) assertArrayEquals(original, origin(f, first.value.gameId))
        }
    }

    @Test fun insufficientGrowthAndExpiredAllowanceCannotCreateButExistingBindingNeedsNoGrowth() = runBlocking {
        ordinary { f ->
            var peak = 0L
            val denied = LocalLibraryIdentities.forTesting(f.store, ReconciliationGrowthBudget({ peak = it; false }))
            assertEquals(LocalLibraryIdentityResult.CapacityRefused, denied.bind(source(f)))
            assertEquals(7L * 1024 * 1024, peak); assertEquals(0L, f.count("game_identity"))
            var now = 1L
            val expired = LocalLibraryIdentities.forTesting(f.store, ReconciliationGrowthBudget({ true }, { now }),
                checkpoint = { if (it == "binding") now = 30_000_000_002 })
            assertEquals(LocalLibraryIdentityResult.CapacityRefused, expired.bind(source(f)))
            assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("local_library_source_identity"))
            val created = (LocalLibraryIdentities.forStore(f.store).bind(source(f)) as LocalLibraryIdentityResult.Created).value
            assertEquals(LocalLibraryIdentityResult.Found(created), denied.bind(source(f)))
        }
    }

    @Test fun ignoredAbortedAlteredAndExtraWatchedOrUnwatchedWritesRollBackEverything() = runBlocking {
        val faults = listOf(
            "BEFORE INSERT ON game_identity BEGIN SELECT RAISE(IGNORE); END",
            "BEFORE INSERT ON game_identity BEGIN SELECT RAISE(ABORT,'fixture'); END",
            "AFTER INSERT ON game_identity BEGIN UPDATE game_identity SET linkRevision=2 WHERE gameId=NEW.gameId; END",
            "BEFORE INSERT ON local_library_source_identity BEGIN SELECT RAISE(IGNORE); END",
            "BEFORE INSERT ON local_library_source_identity BEGIN SELECT RAISE(ABORT,'fixture'); END",
            "AFTER INSERT ON local_library_source_identity BEGIN UPDATE local_library_source_identity SET entryDocumentId='wrong' WHERE gameId=NEW.gameId; END",
            "AFTER INSERT ON local_library_source_identity BEGIN UPDATE local_library_source_identity SET origin=X'00' WHERE gameId=NEW.gameId; END",
            "AFTER INSERT ON local_library_source_identity BEGIN UPDATE scan_publication_receipt SET receiptRevision=receiptRevision+1; END",
            "AFTER INSERT ON local_library_source_identity BEGIN UPDATE store_meta SET revision=revision+1; END",
            "AFTER INSERT ON local_library_source_identity BEGIN UPDATE projection_evidence_epoch SET revision=revision+1; END",
            "AFTER INSERT ON local_library_source_identity BEGIN INSERT INTO game_identity VALUES ('${UUID.randomUUID()}','catalog',NULL,1,0); END",
        )
        for (fault in faults) ordinary { f ->
            f.store.assetTransaction { execSQL("CREATE TRIGGER fail_source_birth $fault") }
            val owner = source(f); val before = epoch(f); val settings = f.store.snapshot()
            val result = LocalLibraryIdentities.forStore(f.store).bind(owner)
            assertTrue("$fault: $result", result == LocalLibraryIdentityResult.ConstraintRefused || result == LocalLibraryIdentityResult.Conflict)
            assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("local_library_source_identity"))
            assertEquals(before, epoch(f)); assertEquals(settings, f.store.snapshot())
            assertTrue(SourceObservationOwnership.forStore(f.store).read(owner) is SourceObservationOwnershipResult.Ready)
        }
    }

    @Test fun cancellationAtEveryOwnedWriteBoundaryRollsBackClockAndBothRows() = runBlocking {
        for (cut in listOf("validated", "game", "binding", "commit")) ordinary { f ->
            val before = epoch(f); val owner = source(f); val job = Job()
            val identities = LocalLibraryIdentities.forTesting(f.store, checkpoint = { if (it == cut) job.cancel() })
            try { withContext(job) { identities.bind(owner) } } catch (_: kotlinx.coroutines.CancellationException) { }
            finally { job.cancel() }
            assertEquals(before, epoch(f)); assertEquals(0L, f.count("game_identity")); assertEquals(0L, f.count("local_library_source_identity"))
        }
    }

    @Test fun discoveryCloseAtEveryOwnedWriteCutRollsBackStandaloneBirth() = runBlocking {
        for (cut in listOf("validated", "game", "binding", "commit")) ordinary { f ->
            val owner=source(f); val before=epoch(f)
            val identities=LocalLibraryIdentities.forTesting(f.store,checkpoint={ if(it==cut) owner.close() })
            assertEquals(LocalLibraryIdentityResult.ObservationRefused(SourceObservationOwnershipResult.SourceRefused(
                ActionDocumentDiscoveryResult.Closed)),identities.bind(owner))
            assertEquals(before,epoch(f)); assertEquals(0L,f.count("game_identity")); assertEquals(0L,f.count("local_library_source_identity"))
        }
    }

    @Test fun epochHeadroomAndMissingGuardsNeverWrapRepairOrPublish() = runBlocking {
        for (start in listOf(Long.MAX_VALUE - 3, Long.MAX_VALUE - 2, Long.MAX_VALUE - 1)) ordinary { f ->
            f.store.assetTransaction {
                val sql = usePrepared("SELECT sql FROM sqlite_master WHERE name='projection_evidence_guard_update'") { check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER projection_evidence_guard_update"); execSQL("UPDATE projection_evidence_epoch SET revision=$start"); execSQL(sql)
            }
            val result = LocalLibraryIdentities.forStore(f.store).bind(source(f))
            if (start == Long.MAX_VALUE - 3) { assertTrue(result is LocalLibraryIdentityResult.Created); assertEquals(Long.MAX_VALUE - 1, epoch(f)) }
            else { assertEquals(LocalLibraryIdentityResult.CapacityRefused, result); assertEquals(start, epoch(f)); assertEquals(0L, f.count("game_identity")) }
        }
        ordinary { f ->
            val owner = source(f)
            f.store.assetTransaction { execSQL("DROP TRIGGER local_library_binding_guard_source_insert") }
            assertEquals(LocalLibraryIdentityResult.ConstraintRefused, LocalLibraryIdentities.forStore(f.store).bind(owner))
            assertEquals(0L, f.count("game_identity")); assertFalse(f.store.assetTransaction { LocalLibraryBindingGuards.current(this) })
        }
    }

    @Test fun foreignClosedStaleDirectoryAndReplacedStoreRefuseWithoutIdentityWrites() = runBlocking {
        ordinary { f -> ordinary { other ->
            val identities = LocalLibraryIdentities.forStore(f.store)
            assertTrue(identities.bind(source(other)) is LocalLibraryIdentityResult.ObservationRefused)
            val closed = source(f); closed.close(); assertTrue(identities.bind(closed) is LocalLibraryIdentityResult.ObservationRefused)
            val stale = source(f); f.store.assetTransaction { execSQL("UPDATE scan_observation SET sizeBytes=sizeBytes+1") }
            assertTrue(identities.bind(stale) is LocalLibraryIdentityResult.ObservationRefused)
            val current = source(f); f.store.assetTransaction { execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'") }
            assertEquals(LocalLibraryIdentityResult.StoreChanged, identities.bind(current)); assertEquals(0L, f.count("game_identity"))
        } }
        withLibraryScanFixture { f ->
            f.roots(1); f.entryDisplayName = "game.rom"; f.folderDepth = 1
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            assertEquals(LocalLibraryIdentityResult.ObservationRefused(SourceObservationOwnershipResult.Ineligible),
                LocalLibraryIdentities.forStore(f.store).bind(source(f, "root-0-folder-1")))
            assertEquals(0L, f.count("game_identity"))
        }
    }

    @Test fun malformedTypedOrMismatchedOriginsAndIneligibleGamesStayConflict() = runBlocking {
        val mutations = listOf("origin=X'00'", "origin='text'", "origin=zeroblob(2097153)", "originDigest='wrong'", "bindingRevision=1.5", "bindingRevision=0")
        for (mutation in mutations) ordinary { f ->
            val identities = LocalLibraryIdentities.forStore(f.store)
            val identity = (identities.bind(source(f)) as LocalLibraryIdentityResult.Created).value
            f.store.assetTransaction { execSQL("UPDATE local_library_source_identity SET $mutation") }
            assertEquals(LocalLibraryIdentityResult.Conflict, identities.find(identity.source))
            assertEquals(LocalLibraryIdentityResult.Conflict, identities.bind(source(f)))
            assertEquals(1L, f.count("local_library_source_identity"))
        }
        for (mutation in listOf("kind='catalog'", "canonicalGameId=gameId", "tombstoned=1", "linkRevision=2")) ordinary { f ->
            val identities = LocalLibraryIdentities.forStore(f.store)
            val identity = (identities.bind(source(f)) as LocalLibraryIdentityResult.Created).value
            f.store.assetTransaction { execSQL("UPDATE game_identity SET $mutation") }
            assertEquals(LocalLibraryIdentityResult.Conflict, identities.find(identity.source))
        }
        ordinary { f ->
            val identities = LocalLibraryIdentities.forStore(f.store)
            val identity = (identities.bind(source(f)) as LocalLibraryIdentityResult.Created).value
            val original = requireNotNull(SourceBirthCodec.decode(origin(f, identity.gameId)))
            val scope = original.evidence.discovery
            val wrongKey = original.copy(evidence = original.evidence.copy(key = original.evidence.key.copy(documentId = "other"),
                discovery = scope.copy(documentId = "other", entries = scope.entries.map { it.copy(observation = it.observation.copy(documentId = "other")) })))
            for (birth in listOf(original.copy(gameId = UUID.randomUUID()), wrongKey)) {
                val wrong = requireNotNull(SourceBirthCodec.encode(birth))
                f.store.assetTransaction { usePrepared("UPDATE local_library_source_identity SET origin=?,originDigest=?") {
                    it.bindBlob(1, wrong); it.bindText(2, SourceBirthCodec.digest(wrong)); it.step()
                } }
                assertEquals(LocalLibraryIdentityResult.Conflict, identities.find(identity.source))
            }
        }
    }

    @Test fun crossMapSourceAndGameCollisionsRemainConflictWithoutChoosingEitherBirth() = runBlocking {
        for (sameSource in listOf(true, false)) withLibraryScanFixture { f ->
            f.roots(1); assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val candidate = f.currentCandidates().single()
            val identities = LocalLibraryIdentities.forStore(f.store)
            val identity = (identities.bind(source(f)) as LocalLibraryIdentityResult.Created).value
            f.store.assetTransaction {
                for (table in listOf("descriptor", "source")) for (event in listOf("insert", "update")) {
                    execSQL("DROP TRIGGER local_library_binding_guard_${table}_$event")
                }
                val game = if (sameSource) UUID.randomUUID() else identity.gameId
                if (sameSource) execSQL("INSERT INTO game_identity VALUES ('$game','local_library',NULL,1,0)")
                usePrepared("INSERT INTO local_library_identity VALUES (?,?,?,?,?,1)") {
                    it.bindText(1, identity.source.androidProfile); it.bindText(2, identity.source.providerAuthority)
                    it.bindText(3, if (sameSource) identity.source.documentId else "other"); it.bindText(4, game.toString())
                    it.bindText(5, candidate.toString()); it.step()
                }
            }
            assertEquals(LocalLibraryIdentityResult.Conflict, identities.find(identity.source))
            assertEquals(LocalLibraryIdentityResult.Conflict, identities.bind(candidate))
            assertEquals(1L, f.count("local_library_source_identity")); assertEquals(1L, f.count("local_library_identity"))
        }
    }

    @Test fun overlappingOrdinaryRootsNeedCurrentCompleteOwnershipAndBindOnlyTheSelectedRoot() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap = true; f.entryDisplayName = "game.rom"; f.roots(2)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val identities = LocalLibraryIdentities.forStore(f.store)
            val stale = source(f, "root-1-entry", "root-1")
            assertEquals(LocalLibraryIdentityResult.ObservationRefused(SourceObservationOwnershipResult.OwnershipUnresolved), identities.bind(stale))
            val roots = f.store.assetTransaction {
                usePrepared("SELECT rootId FROM library_root ORDER BY treeDocumentId") { buildList { while (it.step()) add(it.getText(0)) } }
            }
            assertTrue(f.store.rootScopeRelations().record(roots[0], roots[1], RootScopeRelation.FirstContainsSecond,
                RootScopeProofKind.ProviderValidated, null) is RootScopeRelationResult.Recorded)
            assertTrue(identities.bind(stale) is LocalLibraryIdentityResult.ObservationRefused)
            val created = (identities.bind(source(f, "root-1-entry", "root-1")) as LocalLibraryIdentityResult.Created).value
            val birth = requireNotNull(SourceBirthCodec.decode(origin(f, created.gameId)))
            assertEquals(2, birth.evidence.discovery.entries.size); assertEquals(1, birth.evidence.proofs.size)
            assertEquals(LocalLibraryIdentityResult.ObservationRefused(SourceObservationOwnershipResult.OwnershipUnresolved),
                identities.bind(source(f, "root-1-entry", "root-0")))
            assertEquals(1L, f.count("game_identity", "kind='local_library'"))
        }
    }

    private suspend fun source(f: LibraryScanFixture, document: String = "root-0-entry", tree: String = "root-0"): SourceObservationDiscovery {
        val pair = f.store.assetTransaction {
            val action = usePrepared("SELECT actionId,registryRevision,phase,afterRootId,actionRevision FROM scan_action WHERE activeSlot=1") {
                check(it.step()); ScanActionSnapshot(UUID.fromString(it.getText(0)), it.getLong(1), it.getText(2), if (it.isNull(3)) null else it.getText(3), it.getLong(4))
            }
            val root = usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
            action to requireNotNull(ScanPublicationReceiptTransactions.receipt(this, root))
        }
        return SourceObservationDiscovery.forStore(f.store).also { owner ->
            var result = owner.begin(pair.first, pair.second, document)
            while (result is ActionDocumentDiscoveryResult.More) result = owner.next(result.token)
            assertTrue(result.toString(), result is ActionDocumentDiscoveryResult.Found)
        }
    }
    private suspend fun origin(f: LibraryScanFixture, game: UUID) = f.store.assetTransaction {
        usePrepared("SELECT origin FROM local_library_source_identity WHERE gameId=?") { it.bindText(1, game.toString()); check(it.step()); it.getBlob(0) }
    }
    private suspend fun epoch(f: LibraryScanFixture) = requireNotNull(f.store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
    private suspend fun ordinary(test: suspend (LibraryScanFixture) -> Unit) = withLibraryScanFixture { f ->
        f.roots(1); f.entryDisplayName = "game.rom"
        assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames()); test(f)
    }
}
