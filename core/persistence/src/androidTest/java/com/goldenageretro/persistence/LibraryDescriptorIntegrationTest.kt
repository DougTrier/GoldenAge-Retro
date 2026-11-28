/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryDescriptorIntegrationTest {
    @Test fun completeObservationIntakeReadsActualScannerDirectoriesDescriptorAndBinaryWithoutProviderWork() = runBlocking {
        fixture { f ->
            f.folderDepth=2; f.roots(1)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val actionId=f.store.assetTransaction {
                usePrepared("SELECT actionId FROM scan_action") { check(it.step()); UUID.fromString(it.getText(0)) }
            }
            val action=(ScanActionMembership.forStore(f.store).read(actionId) as ScanActionMembershipResult.Found).action
            val receipt=f.store.assetTransaction {
                usePrepared("SELECT rootId FROM scan_action_root WHERE actionId=?") {
                    it.bindText(1,actionId.toString()); check(it.step()); it.getText(0)
                }.let { requireNotNull(ScanPublicationReceiptTransactions.receipt(this,it)) }
            }
            val queries=f.queries.get(); val opens=f.opens.get(); val before=f.store.snapshot()
            val page=CompletedScanObservationPages.forStore(f.store).begin(action,receipt) as CompletedObservationPageResult.Page
            assertEquals(4,page.observations.size)
            assertEquals(2,page.observations.count { it.metadata.mimeType=="vnd.android.document/directory" })
            assertEquals(1,page.observations.count { it.descriptorGrammar!=null })
            assertTrue(page.observations.any { it.metadata.displayName=="game.bin" })
            assertEquals(null,page.nextToken)
            assertEquals(queries,f.queries.get()); assertEquals(opens,f.opens.get()); assertEquals(before,f.store.snapshot())
        }
    }

    @Test fun evidenceClockTracksRealScanMappingAndLogicalIdentityWhileReadsStayUnchanged() = runBlocking {
        fixture { f ->
            suspend fun clock() = f.store.assetTransaction { requireNotNull(ProjectionEvidenceEpoch.current(this)) }
            val empty=clock(); f.roots(1); val roots=clock(); assertTrue(roots>empty)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val scanned=clock(); assertTrue(scanned>roots)
            val candidate=f.currentCandidates().single()
            f.mapping(candidate,ManualMappingScope.Root,"nes")
            val mapped=clock(); assertTrue(mapped>scanned)
            assertTrue(LocalLibraryIdentities.forStore(f.store).bind(candidate) is LocalLibraryIdentityResult.Created)
            val bound=clock(); assertTrue(bound>mapped)
            assertTrue(f.store.currentReconciliationOutcomes().readProjection(candidate) is DescriptorProjectionReadResult.Ready)
            assertTrue(ReconciledManualMappings.forStore(f.store).resolve(candidate) is ReconciledManualMapping.Selected)
            assertEquals(bound,clock())
        }
    }
    @Test fun mappingReconciliationPreservesHistoricalContentChoiceAcrossRealRescan() = runBlocking {
        fixture { f ->
            f.roots(1); assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val old = f.currentCandidates().single()
            f.mapping(old,ManualMappingScope.Root,"nes")
            val content = f.mapping(old,ManualMappingScope.ContentSet,"psx")
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val current = f.currentCandidates().single(); assertTrue(current != old)
            val settings = f.store.snapshot()
            val resolver = ReconciledManualMappings.forStore(f.store)
            assertEquals(ReconciledManualMapping.Selected("psx",listOf(content)),resolver.resolve(current))
            assertTrue(resolver.resolve(old) is ReconciledManualMapping.SourceRefused)
            assertEquals(settings,f.store.snapshot()); assertEquals(2L,f.count("manual_mapping_revision"))
            f.store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET receiptRevision=receiptRevision+1") }
            assertTrue(resolver.resolve(current) is ReconciledManualMapping.SourceRefused)
            assertEquals(2L,f.count("manual_mapping_revision"))
        }
    }

    @Test fun mappingReconciliationDerivesNearestFoldersAndClearInheritanceFromActualScan() = runBlocking {
        fixture { f ->
            f.roots(1); f.folderDepth=2
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val candidate=f.currentCandidates().single(); val resolver=ReconciledManualMappings.forStore(f.store)
            f.mapping(candidate,ManualMappingScope.Root,"nes")
            val far=f.mapping(candidate,ManualMappingScope.Ancestor,"snes","root-0-folder-1")
            val near=f.mapping(candidate,ManualMappingScope.Ancestor,"psx","root-0-folder-2")
            assertEquals(ReconciledManualMapping.Selected("psx",listOf(near)),resolver.resolve(candidate))
            val content=f.mapping(candidate,ManualMappingScope.ContentSet,"genesis")
            assertEquals(ReconciledManualMapping.Selected("genesis",listOf(content)),resolver.resolve(candidate))
            f.correct(content,null)
            assertEquals(ReconciledManualMapping.Selected("psx",listOf(near)),resolver.resolve(candidate))
            f.correct(near,null)
            assertEquals(ReconciledManualMapping.Selected("snes",listOf(far)),resolver.resolve(candidate))
        }
    }

    @Test fun mappingReconciliationKeepsAgreeingHistoricalReferencesAndReportsClearOrChoiceConflicts() = runBlocking {
        fixture { f ->
            f.roots(1); assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val first=f.mapping(f.currentCandidates().single(),ManualMappingScope.ContentSet,"nes")
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val candidate=f.currentCandidates().single()
            val second=f.mapping(candidate,ManualMappingScope.ContentSet,"nes")
            val resolver=ReconciledManualMappings.forStore(f.store)
            val selected=resolver.resolve(candidate) as ReconciledManualMapping.Selected
            assertEquals("nes",selected.platformId); assertEquals(setOf(first,second),selected.evidence.toSet())
            val cleared=f.correct(second,null)
            assertEquals(setOf(first,cleared),(resolver.resolve(candidate) as ReconciledManualMapping.Conflict).evidence.toSet())
            val changed=f.correct(cleared,"snes")
            assertEquals(setOf(first,changed),(resolver.resolve(candidate) as ReconciledManualMapping.Conflict).evidence.toSet())
            assertEquals(2L,f.count("manual_mapping")); assertEquals(4L,f.count("manual_mapping_revision"))
        }
    }

    @Test fun unrelatedSourcesKeepTheirMappingsSeparate() = runBlocking {
        fixture { f ->
            f.roots(2); assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val candidates=f.currentCandidates(); val choice=f.mapping(candidates.first(),ManualMappingScope.ContentSet,"nes")
            val resolver=ReconciledManualMappings.forStore(f.store)
            assertEquals(ReconciledManualMapping.Selected("nes",listOf(choice)),resolver.resolve(candidates.first()))
            assertEquals(ReconciledManualMapping.None,resolver.resolve(candidates.last()))
        }
    }

    @Test fun historicalChoiceFollowsChangedOwnerOnlyWithCurrentObservedOverlapProof() = runBlocking {
        for (outerEmpty in listOf(false,true)) fixture { f ->
            f.overlap=true; f.roots(1)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val old=f.currentCandidates().single(); val mapping=f.mapping(old,ManualMappingScope.ContentSet,"psx")
            f.roots(2); f.outerEmpty=outerEmpty
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val candidate=f.currentCandidates().single(); assertTrue(candidate != old)
            val resolver=ReconciledManualMappings.forStore(f.store)
            assertEquals(if (outerEmpty) ReconciledManualMapping.Unavailable else ReconciledManualMapping.Selected("psx",listOf(mapping)),resolver.resolve(candidate))
            assertEquals(1L,f.count("manual_mapping_revision"))
        }
    }

    @Test fun historicalNamespaceMustMatchItsScanSnapshotAndRemainSeparateFromCurrentNamespace() = runBlocking {
        fixture { f ->
            f.roots(1); assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val old=f.currentCandidates().single(); f.mapping(old,ManualMappingScope.ContentSet,"psx")
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val candidate=f.currentCandidates().single(); val resolver=ReconciledManualMappings.forStore(f.store)
            // Synthetic retained namespace corruption must not hide a same-source acknowledged choice.
            f.store.assetTransaction { execSQL("UPDATE reconciliation_observed_root SET androidProfile='other' WHERE candidateGameId='$old'") }
            assertEquals(ReconciledManualMapping.Unavailable,resolver.resolve(candidate))
            // A coherently different historical namespace is unrelated, even with the same opaque document ID.
            f.store.assetTransaction { execSQL("UPDATE scan_generation SET rootAndroidProfile='other' WHERE generationId=(SELECT generationId FROM reconciliation_outcome WHERE candidateGameId='$old')") }
            assertEquals(ReconciledManualMapping.None,resolver.resolve(candidate))
            assertEquals(1L,f.count("manual_mapping_revision"))
        }
    }

    @Test fun addingNestedRootPreservesParentInheritanceUntilAMoreSpecificChoiceExists() = runBlocking {
        fixture { f ->
            f.overlap=true; f.roots(1)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val broad=f.mapping(f.currentCandidates().single(),ManualMappingScope.Root,"nes")
            f.roots(2); assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val candidate=f.currentCandidates().single(); val resolver=ReconciledManualMappings.forStore(f.store)
            assertEquals(ReconciledManualMapping.Selected("nes",listOf(broad)),resolver.resolve(candidate))
            val narrow=f.mapping(candidate,ManualMappingScope.Root,"snes")
            assertEquals(ReconciledManualMapping.Selected("snes",listOf(narrow)),resolver.resolve(candidate))
            f.correct(narrow,null)
            assertEquals(ReconciledManualMapping.Selected("nes",listOf(broad)),resolver.resolve(candidate))
            assertEquals(3L,f.count("manual_mapping_revision"))
        }
    }

    @Test fun ancestorLimitRefusesIncompleteInheritanceInsteadOfGuessingRootFallback() = runBlocking {
        for (depth in listOf(127,128)) fixture { f ->
            f.roots(1); f.folderDepth=depth
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val candidate=f.currentCandidates().single(); val mapping=f.mapping(candidate,ManualMappingScope.Root,"nes")
            assertEquals(if (depth==127) ReconciledManualMapping.Selected("nes",listOf(mapping)) else ReconciledManualMapping.Unavailable,
                ReconciledManualMappings.forStore(f.store).resolve(candidate))
            assertEquals(1L,f.count("manual_mapping_revision"))
        }
    }

    @Test fun brokenAncestryAndHistoricalAssociationCannotFallBackToRootChoice() = runBlocking {
        for (historical in listOf(false,true)) fixture { f ->
            f.roots(1); f.folderDepth=2
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val old=f.currentCandidates().single()
            f.mapping(old,ManualMappingScope.Root,"nes"); f.mapping(old,ManualMappingScope.ContentSet,"psx")
            assertEquals(LibraryScanStatus.DescriptorChecksFinished,f.controller().scanGames())
            val candidate=f.currentCandidates().single()
            f.store.assetTransaction {
                if (historical) execSQL("UPDATE reconciliation_observed_descriptor SET descriptorEvidenceHash='${"f".repeat(64)}' WHERE candidateGameId='$old'")
                else execSQL("UPDATE scan_frontier SET parentDocumentId=documentId WHERE documentId='root-0-folder-2'")
            }
            assertEquals(ReconciledManualMapping.Unavailable,ReconciledManualMappings.forStore(f.store).resolve(candidate))
            assertEquals(2L,f.count("manual_mapping_revision"))
        }
    }

    @Test fun logicalIdentitySurvivesRescanReopenAndOfflineStateWithoutChangingSettingsOrEvidence() = runBlocking {
        fixture { f ->
            f.roots(1)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val firstCandidate = f.currentCandidates().single()
            val mapping = UUID.randomUUID(); val operation = UUID.randomUUID()
            f.store.assetTransaction {
                val root = usePrepared("SELECT rootId FROM library_root") { check(it.step()); it.getText(0) }
                execSQL("INSERT INTO manual_mapping(mappingId,sourceRootId,scopeKind,scopeTargetDigest,contentSetId,ancestorDocumentId,origin) VALUES ('$mapping','$root','Root','${"d".repeat(64)}',NULL,NULL,'User')")
                execSQL("INSERT INTO manual_mapping_revision VALUES ('$mapping',1,'$operation','${"e".repeat(64)}','nes',0)")
            }
            val settings = f.store.snapshot()
            val identities = LocalLibraryIdentities.forStore(f.store)
            val first = (identities.bind(firstCandidate) as LocalLibraryIdentityResult.Created).value
            assertTrue(first.gameId != firstCandidate)
            assertEquals(settings, f.store.snapshot())
            assertEquals(LocalLibraryIdentityResult.Found(first), identities.bind(firstCandidate))
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val secondCandidate = f.currentCandidates().single()
            assertTrue(secondCandidate != firstCandidate)
            assertEquals(LocalLibraryIdentityResult.Found(first), identities.bind(secondCandidate))
            assertEquals(1L, f.count("local_library_identity")); assertEquals(2L, f.count("reconciliation_outcome"))
            assertEquals(3L, f.count("game_identity")); assertEquals(settings, f.store.snapshot())
            assertEquals(1L, f.count("manual_mapping", "mappingId='$mapping' AND scopeKind='Root' AND scopeTargetDigest='${"d".repeat(64)}'"))
            assertEquals(1L, f.count("manual_mapping_revision", "mappingId='$mapping' AND mappingRevision=1 AND operationId='$operation' AND selectedPlatformId='nes' AND cleared=0"))
            f.store.assetTransaction { execSQL("UPDATE library_root SET availability='offline',availabilityRevision=availabilityRevision+1") }
            assertEquals(LocalLibraryIdentityResult.Found(first), identities.find(first.source))
            assertTrue(identities.bind(secondCandidate) is LocalLibraryIdentityResult.SourceRefused)
            f.store.close()
            val reopened = DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext, f.name)
            try { assertEquals(LocalLibraryIdentityResult.Found(first), LocalLibraryIdentities.forStore(reopened).find(first.source)) }
            finally { reopened.close() }
        }
    }

    @Test fun identicalDisplayNamesWithDifferentOpaqueSourcesKeepSeparateLogicalIdentities() = runBlocking {
        fixture { f ->
            f.roots(2)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val identities = LocalLibraryIdentities.forStore(f.store)
            val values = f.currentCandidates().map { (identities.bind(it) as LocalLibraryIdentityResult.Created).value }
            assertEquals(2, values.map { it.gameId }.toSet().size)
            assertEquals(2, values.map { it.source }.toSet().size)
            assertEquals(2L, f.count("local_library_identity"))
        }
    }

    @Test fun foreignLegacyAndReplacedStoreEvidenceCannotCreateOrReturnBindings() = runBlocking {
        fixture { first ->
            first.roots(1); assertEquals(LibraryScanStatus.DescriptorChecksFinished, first.controller().scanGames())
            val candidate = first.currentCandidates().single()
            fixture { other ->
                assertEquals(LocalLibraryIdentityResult.SourceRefused(CurrentReconciliationOutcomeResult.Missing),
                    LocalLibraryIdentities.forStore(other.store).bind(candidate))
                assertEquals(0L, other.count("game_identity")); assertEquals(0L, other.count("local_library_identity"))
            }
            val identities = LocalLibraryIdentities.forStore(first.store)
            first.store.assetTransaction { execSQL("UPDATE reconciliation_outcome SET evidenceVersion=1") }
            assertTrue(identities.bind(candidate) is LocalLibraryIdentityResult.SourceRefused)
            assertEquals(0L, first.count("local_library_identity")); assertEquals(1L, first.count("game_identity"))
            first.store.assetTransaction { execSQL("UPDATE reconciliation_outcome SET evidenceVersion=2") }
            val binding = (identities.bind(candidate) as LocalLibraryIdentityResult.Created).value
            assertEquals(LocalLibraryIdentityResult.Missing, identities.find(binding.source.copy(androidProfile="other")))
            assertEquals(LocalLibraryIdentityResult.Missing, identities.find(binding.source.copy(providerAuthority="other")))
            assertEquals(LocalLibraryIdentityResult.Conflict, identities.find(binding.source.copy(documentId="bad\u0000id")))
            first.store.assetTransaction { execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'") }
            assertEquals(LocalLibraryIdentityResult.StoreChanged, identities.bind(candidate))
            assertEquals(LocalLibraryIdentityResult.StoreChanged, identities.find(binding.source))
            assertEquals(1L, first.count("local_library_identity")); assertEquals(2L, first.count("game_identity"))
        }
    }

    @Test fun deniedGrowthStillAllowsExistingBindingAndMissingOrStaleCandidateWritesNothing() = runBlocking {
        fixture { f ->
            f.roots(1)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val candidate = f.currentCandidates().single()
            val denied = LocalLibraryIdentities.forTesting(f.store, ReconciliationGrowthBudget({ false }))
            assertEquals(LocalLibraryIdentityResult.CapacityRefused, denied.bind(candidate))
            assertEquals(0L, f.count("local_library_identity")); assertEquals(1L, f.count("game_identity"))
            val identity = (LocalLibraryIdentities.forStore(f.store).bind(candidate) as LocalLibraryIdentityResult.Created).value
            assertEquals(LocalLibraryIdentityResult.Found(identity), denied.bind(candidate))
            assertTrue(denied.bind(UUID.randomUUID()) is LocalLibraryIdentityResult.SourceRefused)
            f.store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET receiptRevision=receiptRevision+1") }
            assertTrue(denied.bind(candidate) is LocalLibraryIdentityResult.SourceRefused)
            assertEquals(LocalLibraryIdentityResult.Found(identity), denied.find(identity.source))
        }
    }

    @Test fun ignoredAbortedOrAlteredBindingWritesRollBackLogicalIdentityAndPreserveCandidate() = runBlocking {
        val faults = listOf(
            "CREATE TRIGGER fail_binding BEFORE INSERT ON game_identity WHEN NEW.kind='local_library' BEGIN SELECT RAISE(IGNORE); END",
            "CREATE TRIGGER fail_binding AFTER INSERT ON game_identity WHEN NEW.kind='local_library' BEGIN UPDATE game_identity SET linkRevision=2 WHERE gameId=NEW.gameId; END",
            "CREATE TRIGGER fail_binding BEFORE INSERT ON local_library_identity BEGIN SELECT RAISE(IGNORE); END",
            "CREATE TRIGGER fail_binding BEFORE INSERT ON local_library_identity BEGIN SELECT RAISE(ABORT,'fixture'); END",
            "CREATE TRIGGER fail_binding AFTER INSERT ON local_library_identity BEGIN UPDATE local_library_identity SET entryDocumentId='wrong' WHERE gameId=NEW.gameId; END",
            "CREATE TRIGGER fail_binding AFTER INSERT ON local_library_identity BEGIN UPDATE scan_publication_receipt SET receiptRevision=receiptRevision+1; END",
        )
        for (fault in faults) fixture { f ->
            f.roots(1); assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val candidate = f.currentCandidates().single(); val settings = f.store.snapshot()
            f.store.assetTransaction { execSQL(fault) }
            val result = LocalLibraryIdentities.forStore(f.store).bind(candidate)
            assertTrue(result.toString(), result == LocalLibraryIdentityResult.ConstraintRefused || result == LocalLibraryIdentityResult.Conflict || result is LocalLibraryIdentityResult.SourceRefused)
            assertEquals(0L, f.count("local_library_identity")); assertEquals(1L, f.count("game_identity"))
            assertEquals(1L, f.count("reconciliation_outcome")); assertEquals(settings, f.store.snapshot())
            assertTrue(f.store.currentReconciliationOutcomes().readProjection(candidate) is DescriptorProjectionReadResult.Ready)
        }
    }

    @Test fun cancellationAtEveryBindingWriteBoundaryRollsBackBothRows() = runBlocking {
        for (cut in listOf("game", "binding", "commit")) fixture { f ->
            f.roots(1); assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val candidate = f.currentCandidates().single(); val owner = Job()
            val identities = LocalLibraryIdentities.forTesting(f.store, checkpoint = { if (it == cut) owner.cancel() })
            try { withContext(owner) { identities.bind(candidate) } } catch (_: kotlinx.coroutines.CancellationException) { }
            finally { owner.cancel() }
            assertEquals(0L, f.count("local_library_identity")); assertEquals(1L, f.count("game_identity"))
            assertTrue(f.store.currentReconciliationOutcomes().readProjection(candidate) is DescriptorProjectionReadResult.Ready)
        }
    }

    @Test fun malformedRedirectedAndRemovedBindingsRefuseWithoutRepairOrRevival() = runBlocking {
        val mutations = listOf(
            "UPDATE local_library_identity SET bindingRevision=1.5",
            "UPDATE local_library_identity SET bindingRevision=0",
            "UPDATE game_identity SET canonicalGameId=gameId WHERE kind='local_library'",
            "UPDATE game_identity SET tombstoned=1 WHERE kind='local_library'",
            "UPDATE game_identity SET kind='catalog' WHERE kind='local_library'",
        )
        for (mutation in mutations) fixture { f ->
            f.roots(1); assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val candidate = f.currentCandidates().single()
            val identities = LocalLibraryIdentities.forStore(f.store)
            val binding = (identities.bind(candidate) as LocalLibraryIdentityResult.Created).value
            f.store.assetTransaction { execSQL(mutation) }
            assertEquals(LocalLibraryIdentityResult.Conflict, identities.find(binding.source))
            assertEquals(LocalLibraryIdentityResult.Conflict, identities.bind(candidate))
            assertEquals(1L, f.count("local_library_identity")); assertEquals(2L, f.count("game_identity"))
        }
    }

    @Test fun explicitScanRunsActualDescriptorPipelineWithoutClaimingProjectionOrRestartingOnRecovery() = runBlocking {
        fixture { f ->
            f.roots(1)
            val original = f.data.copyOf()
            val controller = f.controller()
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, controller.scanGames())
            assertEquals(1, f.opens.get()); assertEquals(1, f.queries.get()); assertEquals(1, f.factories.get())
            assertEquals(1L, f.count("descriptor_batch_item", "resultKind='Admitted'"))
            assertEquals(1L, f.count("descriptor_batch_root", "phase='exhausted'"))
            assertEquals(1L, f.count("reconciliation_outcome", "evidenceVersion=2"))
            assertEquals(1L, f.count("content_set"))
            assertArrayEquals(original, f.data)
            val reopened = f.controller()
            assertEquals(LibraryScanStatus.RecoveryAvailable, reopened.recover())
            assertEquals(1, f.opens.get()); assertEquals(1, f.queries.get()); assertEquals(1, f.factories.get())
        }
    }

    @Test fun moreThanOneCompletedRootPageExhaustsEveryRootOnceWithoutDescriptorReads() = runBlocking {
        fixture { f ->
            f.roots(130); f.includeDescriptor = false
            val result = f.controller().scanGames()
            assertEquals("queries=${f.queries.get()} factories=${f.factories.get()} batches=${f.count("descriptor_batch_root")}",
                LibraryScanStatus.DescriptorChecksFinished, result)
            assertEquals(130, f.queries.get()); assertEquals(0, f.opens.get()); assertEquals(1, f.factories.get())
            assertEquals(130L, f.count("descriptor_batch_root", "phase='exhausted'"))
            assertEquals(0L, f.count("descriptor_batch_item"))
        }
    }

    @Test fun partialAndNoAvailableScopeNeverCreateDescriptorWork() = runBlocking {
        fixture { f ->
            assertEquals(LibraryScanStatus.NoAvailableFolders, f.controller().scanGames())
            f.roots(2)
            f.store.assetTransaction { execSQL("UPDATE library_root SET availability='offline' WHERE treeDocumentId='root-1'") }
            assertEquals(LibraryScanStatus.StagedPartial, f.controller().scanGames())
            assertEquals(0, f.factories.get()); assertEquals(0, f.opens.get())
            assertEquals(0L, f.count("descriptor_batch_root"))
        }
    }

    @Test fun ignoredEmptyJournalInitializationRollsBackGenerationAndFrontier() = runBlocking {
        fixture { f ->
            f.roots(1); f.includeDescriptor = false
            f.store.assetTransaction { execSQL("CREATE TRIGGER ignore_empty_journal BEFORE INSERT ON scan_descriptor_observation_state BEGIN SELECT RAISE(IGNORE); END") }
            assertEquals(LibraryScanStatus.Failed, f.controller().scanGames())
            assertEquals(0L, f.count("scan_generation")); assertEquals(0L, f.count("scan_frontier"))
            assertEquals(0L, f.count("scan_descriptor_observation_state")); assertEquals(0L, f.count("descriptor_batch_root"))
            assertEquals(0, f.queries.get()); assertEquals(0, f.factories.get())
        }
    }

    @Test fun malformedDescriptorRecordsUnresolvedWhileCloseFailureStopsOperationally() = runBlocking {
        for (failClose in listOf(false, true)) fixture { f ->
            f.roots(1)
            if (!failClose) f.data = "#EXTM3U\n".toByteArray()
            f.open = { object : ByteArrayInputStream(f.data) {
                override fun close() { if (failClose) throw IOException("fixture"); super.close() }
            } }
            assertEquals(if (failClose) LibraryScanStatus.Failed else LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            assertEquals(if (failClose) 0L else 1L, f.count("descriptor_batch_item", "resultKind='Unresolved'"))
            assertEquals(0L, f.count("reconciliation_outcome"))
            assertEquals(0L, f.count("content_set"))
        }
    }

    @Test fun stopKeepsSharedGateUntilHeldDescriptorOpenReturnsAndDiscardsLateEvidence() = runBlocking {
        heldDescriptor(false)
    }

    @Test fun originalCancellationKeepsSharedGateUntilHeldDescriptorOpenReturns() = runBlocking {
        heldDescriptor(true)
    }

    @Test fun stopDuringPhaseConstructionClosesLateWorkWithoutRunningIt() = runBlocking {
        fixture { f ->
            f.roots(1)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var ran = 0; var closed = 0
            val controller = f.controller {
                entered.complete(Unit); release.await()
                object : LibraryDescriptorWork {
                    override suspend fun run(action: ScanActionSnapshot): LibraryScanStatus { ran++; return LibraryScanStatus.DescriptorChecksFinished }
                    override fun close() { closed++ }
                }
            }
            val pending = async { controller.scanGames() }
            entered.await(); assertEquals(LibraryScanStatus.Stopped, controller.stop())
            assertEquals(LibraryScanStatus.Busy, f.controller().scanGames())
            release.complete(Unit)
            assertEquals(LibraryScanStatus.Stopped, pending.await())
            assertEquals(0, ran); assertTrue(closed >= 1)
        }
    }

    private suspend fun heldDescriptor(parentCancel: Boolean) = fixture { f ->
        f.roots(1)
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val signalled = CountDownLatch(1)
        val closes = AtomicInteger()
        f.open = { signal ->
            signal.setOnCancelListener { signalled.countDown() }
            entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
            object : ByteArrayInputStream(f.data) { override fun close() { closes.incrementAndGet(); super.close() } }
        }
        val controller = f.controller(); val replacement = f.controller()
        kotlinx.coroutines.coroutineScope {
            val pending = async(Dispatchers.IO) { controller.scanGames() }
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS))
                if (parentCancel) pending.cancel() else assertEquals(LibraryScanStatus.Stopped, controller.stop())
                assertTrue(signalled.await(1, TimeUnit.SECONDS)); assertFalse(pending.isCompleted)
                assertEquals(LibraryScanStatus.Busy, replacement.scanGames())
                assertEquals(LibraryScanStatus.Busy, replacement.recover())
                assertEquals(0L, f.count("descriptor_batch_item"))
                assertEquals(0L, f.count("reconciliation_outcome"))
            } finally { release.countDown(); withContext(NonCancellable) { pending.join() } }
            if (!parentCancel) assertEquals(LibraryScanStatus.Stopped, pending.await())
        }
        assertEquals(1, closes.get()); assertEquals(1, f.opens.get())
        assertEquals(0L, f.count("descriptor_batch_item")); assertEquals(0L, f.count("content_set"))
        assertEquals(LibraryScanStatus.Idle, replacement.recover())
        assertEquals(1, f.opens.get())
    }

    private suspend fun fixture(test: suspend (LibraryScanFixture) -> Unit) = withLibraryScanFixture(test)
}
