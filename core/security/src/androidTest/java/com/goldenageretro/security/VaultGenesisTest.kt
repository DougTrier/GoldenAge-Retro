/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Fresh bootstrap through the replacement protocol; each step is asserted separately so a failure names itself. */
class VaultGenesisTest {
    private suspend fun observe(context: Context) =
        (VaultStartupInspection.inspect(context) as VaultFileResult.Success).value

    private suspend fun kind(context: Context) = VaultStartupSelection.inspect(observe(context))?.kind

    @Test fun genesisWalksEachProtocolStepFromFresh() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            assertEquals(VaultStartupSelection.Kind.Fresh, kind(f.context))

            val container = VaultFiles.createGenesisContainer(f.context)
            assertTrue("container: $container", container is VaultFileResult.Success)
            assertTrue(File(f.sandbox, "credential-vault/v2").isDirectory)
            assertFalse("genesis must never create v1", File(f.sandbox, "credential-vault/v1").exists())

            val observed = VaultJournal.inspectRecoveryLayout(f.context)
            assertTrue("layout: $observed", observed is VaultJournalResult.Success)
            val layout = (observed as VaultJournalResult.Success).value
            assertNotNull("container must be observable", layout.container)
            assertTrue("a fresh container has no roots", layout.roots.isEmpty())
            assertTrue("a fresh container has no controls", layout.controls.isEmpty())

            val intent = VaultControlRecord.Replacement(
                java.util.UUID.randomUUID(),
                VaultRootIdentity(java.util.UUID.randomUUID(), java.util.UUID.randomUUID()),
                VaultNamespaceObservation(layout.base, layout.parent!!, layout.container!!),
                VaultControlObservation(null), VaultControlObservation(null), layout.roots)
            val publication = VaultIntentPublication.create(layout, intent)
            assertNotNull("zero-source intent must be publishable", publication)
            assertTrue(VaultJournal.publishReplacementIntent(f.context, publication!!) is VaultJournalResult.Success)

            val afterIntent = (VaultJournal.inspectRecoveryLayout(f.context) as VaultJournalResult.Success).value
            assertEquals("phase after intent", VaultReplacementPhase.IntentPublished,
                VaultReplacementPhases(intent).inspect(afterIntent))

            val allocation = VaultCandidateAllocation.create(afterIntent, intent)
            assertNotNull("allocation must be constructible", allocation)
            assertTrue(VaultJournal.allocateReplacementCandidate(f.context, allocation!!) is VaultJournalResult.Success)

            val afterAllocate = (VaultJournal.inspectRecoveryLayout(f.context) as VaultJournalResult.Success).value
            val preparation = VaultCandidatePreparation.create(afterAllocate, intent)
            assertNotNull("preparation must be constructible", preparation)
            assertTrue(VaultJournal.prepareReplacementCandidate(f.context, preparation!!) is VaultJournalResult.Success)

            for (phase in listOf(VaultPhaseKind.Selection, VaultPhaseKind.Completion)) {
                val snapshot = (VaultJournal.inspectRecoveryLayout(f.context) as VaultJournalResult.Success).value
                val request = VaultPhasePublication.create(snapshot, intent, phase)
                assertNotNull("$phase must be constructible", request)
                assertTrue(VaultJournal.publishReplacementPhase(f.context, request!!) is VaultJournalResult.Success)
            }
            assertEquals(VaultStartupSelection.Kind.Selected, kind(f.context))
        }
    }

    /** The switch itself: normal opening must produce a generation layout and never legacy material. */
    @Test fun normalOpenBootstrapsIntoAGenerationLayoutAndNeverCreatesV1() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            assertEquals(VaultStartupSelection.Kind.Fresh, kind(f.context))
            val owner = VaultJournal.open(f.context)
            assertTrue("open: $owner", owner is VaultJournalResult.Success)
            f.closeOwner()
            assertFalse("normal open must never create v1", File(f.sandbox, "credential-vault/v1").exists())
            assertEquals(VaultStartupSelection.Kind.Selected, kind(f.context))
        }
    }

    /** The defect's own scenario: a retained v1 with the container lost must refuse, not be adopted. */
    @Test fun aLostContainerWithRetainedLegacyRefusesRatherThanAdoptingIt() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            val files = (VaultFiles.open(f.context, allowCreate = true) as VaultFileResult.Success).value
            assertTrue(files.prepareJournal(allowCreate = true) is VaultFileResult.Success)
            assertEquals(VaultStartupSelection.Kind.Legacy, kind(f.context))

            val refused = VaultJournal.open(f.context)
            assertTrue("retained v1 must never become current authority: $refused",
                refused is VaultJournalResult.Failure)
            assertFalse("a refusal must not create a container", File(f.sandbox, "credential-vault/v2").exists())
            assertTrue("a refusal must preserve v1", File(f.sandbox, "credential-vault/v1").isDirectory)
        }
    }

    @Test fun retainedLegacyMaterialRefusesInsteadOfBeingAdopted() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            VaultArchiveFixture.mkdir(File(f.sandbox, "credential-vault"))
            VaultArchiveFixture.mkdir(File(f.sandbox, "credential-vault/v1"))
            val container = VaultFiles.createGenesisContainer(f.context)
            assertTrue("v1 must fence genesis: $container", container is VaultFileResult.Failure)
            assertEquals(VaultFileFailure.Conflict, (container as VaultFileResult.Failure).reason)
            assertFalse("refusal must not create v2", File(f.sandbox, "credential-vault/v2").exists())
            assertTrue("refusal must preserve v1", File(f.sandbox, "credential-vault/v1").isDirectory)
        }
    }

    @Test fun anInterruptedGenesisIsRecognizedAndResumes() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            // The container alone is the earliest durable genesis state. Classification cannot
            // name it: it is no longer Fresh and not yet Selected, so it reads as null.
            assertTrue(VaultFiles.createGenesisContainer(f.context) is VaultFileResult.Success)
            assertNull(kind(f.context))
            assertTrue("an empty container is a resumable genesis", VaultGenesis.resuming(observe(f.context)))

            val resumed = VaultGenesis.ensure(f.context)
            assertTrue("resume: $resumed", resumed is VaultJournalResult.Success)
            assertEquals(VaultStartupSelection.Kind.Selected, kind(f.context))
        }
    }

    @Test fun aParentHoldingNoRootMaterialIsResumable() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            // Crashed after creating the parent but before the container. Neither v1 nor v2
            // exists, so nothing is present that could be adopted.
            VaultArchiveFixture.mkdir(File(f.sandbox, "credential-vault"))
            assertNull("the classifier cannot name this state", kind(f.context))
            assertTrue(VaultGenesis.resuming(observe(f.context)))
            assertTrue(VaultGenesis.ensure(f.context) is VaultJournalResult.Success)
            assertEquals(VaultStartupSelection.Kind.Selected, kind(f.context))
        }
    }

    @Test fun retainedLegacyMaterialIsNeverTreatedAsResumable() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            val files = (VaultFiles.open(f.context, allowCreate = true) as VaultFileResult.Success).value
            assertTrue(files.prepareJournal(allowCreate = true) is VaultFileResult.Success)
            // Resume must never become adopt: a real v1 root is root material, not an
            // interrupted genesis, whatever the classifier says about it.
            assertFalse(VaultGenesis.resuming(observe(f.context)))
        }
    }

    /**
     * The two recovery mechanisms must act on disjoint states, not both on one vault.
     *
     * `repairBootstrap` repairs a half-initialized *initial* epoch, which only the legacy shape
     * can present: under genesis the initial epoch is created during candidate preparation, and
     * an interrupted preparation is retried rather than repaired. Keeping the mechanism but
     * narrowing where it may act preserves the qualified recovery path while removing the
     * hazard of two writers for one durable state.
     */
    @Test fun bootstrapRecoveryRefusesAGenesisVaultSoThePathsStayDisjoint() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            assertTrue(VaultGenesis.ensure(f.context) is VaultJournalResult.Success)
            assertEquals(VaultStartupSelection.Kind.Selected, kind(f.context))

            val refused = VaultJournal.openForBootstrapRecovery(f.context)
            assertTrue("bootstrap recovery must refuse a generation layout: $refused",
                refused is VaultJournalResult.Failure)
            // Refusing must leave the vault exactly as genesis left it.
            assertEquals(VaultStartupSelection.Kind.Selected, kind(f.context))
            assertTrue(File(f.sandbox, "credential-vault/v2").isDirectory)
            assertFalse("a refusal must not create legacy material",
                File(f.sandbox, "credential-vault/v1").exists())
        }
    }

    @Test fun genesisIsIdempotentOnceCompleted() = runBlocking<Unit> {
        VaultJournalFixture(create = true).use { f ->
            assertTrue(VaultGenesis.ensure(f.context) is VaultJournalResult.Success)
            val route = checkNotNull(VaultStartupSelection.inspect(observe(f.context)))
            val again = VaultGenesis.ensure(f.context)
            assertTrue("repeat: $again", again is VaultJournalResult.Success)
            assertEquals(route.root, VaultStartupSelection.inspect(observe(f.context))?.root)
        }
    }
}
