/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.Bundle
import java.util.UUID

/** Arguments are validated before any filesystem/Keystore action; unknown cuts never create fixtures. */
internal class JournalDeathRequest private constructor(val session: UUID, val cut: String, val phase: String) {
    val phasePublication: Boolean get() = cut in phasePublicationCuts
    val preparation: Boolean get() = cut in preparationCuts
    val seedExperiment: Boolean get() = cut in seedExperimentCuts
    val allocation: Boolean get() = cut in allocationCuts
    val publication: Boolean get() = cut in publicationCuts
    val archive: Boolean get() = cut in archiveCuts
    val keyBudget: Boolean get() = cut in keyBudgetCuts
    val missingAes: Boolean get() = cut in missingAesForgetCuts || cut in missingAesReplacementCuts
    val admissionRestoration: Boolean get() = cut in admissionRestorationCuts
    val genesis: Boolean get() = cut in VaultGenesisProcessDeath.cuts
    val bootstrap: Boolean get() = cut in bootstrapCuts
    val bootstrapRecovery: Boolean get() = cut in bootstrapRecoveryCuts
    val lostAdmission: Boolean get() = cut in lostAdmissionCuts
    val abandon: Boolean get() = cut in abandonCuts
    val epochMaintenance: Boolean get() = cut in epochCuts
    val epochRepair: Boolean get() = cut in repairCuts
    val providerRetirement: Boolean get() = cut in providerRetirementCuts
    val providerActivation: Boolean get() = cut in providerCuts
    val providerBinding: Boolean get() = cut in providerBindingCuts
    val providerAbandonment: Boolean get() = cut in providerAbandonCuts
    val providerLease: Boolean get() = cut in providerLeaseCuts
    val providerForget: Boolean get() = cut in providerForgetCuts || cut in missingAesForgetCuts
    val forgetReclamation: Boolean get() = cut in forgetReclamationCuts
    val revisionMigration: Boolean get() = cut in revisionMigrationCuts
    val providerReplacement: Boolean get() = cut in replacementCuts || cut in replacedCleanupCuts || cut in replacedReclaimCuts || cut in missingAesReplacementCuts
    val recoveryReplacement: Boolean get() = cut in RecoveryReplacementProcessDeath.cuts
    val secretDraft: Boolean get() = cut in SecretDraftProcessDeath.cuts
    val draftCarry: Boolean get() = cut in DraftCarryProcessDeath.cuts

    companion object {
        val phasePublicationCuts = VaultPhaseKind.entries.flatMap { kind ->
            (VaultPhaseStep.entries.map { it.name } + VaultPublicationStep.entries.map { it.name } + "AfterReply")
                .map { "${kind.name}$it" }
        }.toSet()

        val preparationCuts = VaultPreparationStep.entries.map { "Preparation${it.name}" }.toSet() +
            setOf("PreparationAfterReply", "PreparationBeforeBootstrapRecoveryOpenCommit",
                "PreparationBootstrapRecoveryOpened", "PreparationRecoveryAfterReply") +
            setOf("BeforeBootstrapReplacementCommit", "BootstrapReplacementReserved", "BootstrapReplacementKeyCreated",
                "BeforeBootstrapRecoveryOpenCommit", "BootstrapRecoveryOpened").map { "PreparationRecovery$it" }
        val seedExperimentCuts = setOf("SeedBeforeRows", "SeedAfterEpochRow", "SeedAfterRows", "SeedAfterCommit")
        val allocationCuts = VaultAllocationStep.entries.map { "Allocation${it.name}" }.toSet() + "AllocationAfterReply"
        val publicationCuts = VaultPublicationStep.entries.map { "Intent${it.name}" }.toSet() + "IntentAfterReply"
        val archiveCuts = VaultArchiveStep.entries.flatMap { step ->
            if (step.name.startsWith("Reservation")) listOf("ArchiveFile${step.name}")
            else listOf("ArchiveFile${step.name}", "ArchiveDirectory${step.name}")
        }.toSet() + setOf("ArchiveFileAfterReply", "ArchiveDirectoryAfterReply")
        val keyBudgetCuts = setOf("AfterMacBudgetReply", "AfterAesBudgetReply")
        val lostReservationCuts = setOf("BeforeAbandonFenceCommit", "AbandonFenced", "AbandonKeyDeleted", "AbandonFilesRemoved",
            "BeforeAbandonCommit", "AbandonCommitted", "AfterReservationRecoveryReply").map { "LostAdmission$it" }.toSet()
        val lostProviderDiscardCuts = setOf("BeforeProviderAbandonFenceCommit", "ProviderAbandonFenced", "ProviderAbandonKeyDeleted",
            "ProviderAbandonFilesRemoved", "BeforeProviderAbandonCommit", "ProviderAbandonCommitted", "AfterProviderRecoveryDiscardReply")
            .map { "LostAdmission$it" }.toSet()
        val lostAdmissionCuts = lostReservationCuts + lostProviderDiscardCuts + setOf("ProviderObserved", "BeforeReferenceCommit",
            "ReferenceCommitted", "BeforeActivationCommit", "ActivationCommitted", "AfterProviderRecoveryActivationReply")
            .map { "LostAdmission$it" }.toSet()
        val bootstrapRecoveryCuts = setOf("BeforeBootstrapReplacementCommit", "BootstrapReplacementReserved",
            "BootstrapReplacementKeyCreated", "BeforeBootstrapRecoveryOpenCommit", "BootstrapRecoveryOpened", "AfterBootstrapRecoveryReply")
        val forgetReclamationCuts = setOf("ForgottenReceiptRetirementKeyDeleted", "ForgottenReceiptBeforeRetirementBatchCommit",
            "ForgottenReceiptRetirementBatchCommitted", "AfterForgottenReceiptReply", "BeforeForgottenReclaimCommit",
            "ForgottenReclaimed", "AfterForgottenReclaimReply", "BeforeEmptyBindingReclaimCommit", "EmptyBindingsReclaimed",
            "AfterEmptyBindingReclaimReply")
        val providerForgetCuts = setOf("BeforeForgetFenceCommit", "ForgetFenced", "ForgetOrdinaryCleared", "ForgetKeyDeleted",
            "ForgetFilesRemoved", "BeforeForgetCommit", "ForgetCommitted", "AfterForgetReply", "ForgetFencedWithoutMac",
            "ForgetRevokedPayloadRemoved", "ForgetRevokedBundleRemoved", "ForgetRevokedCleanupSynced")
        val revisionMigrationCuts = setOf("RevisionColumnAdded", "RevisionValuesCopied", "RevisionMetadataUpdated", "AfterRevisionMigrationReply")
        val bootstrapCuts = setOf("BeforeBootstrapCommit", "BootstrapReserved", "EpochKeyCreated", "BeforeEpochOpenCommit", "EpochOpened")
        val stageCuts = setOf("BeforeReservationCommit", "OperationReserved", "GenerationKeyCreated",
            "RecordPublished", "BeforeStageCommit", "StageCommitted", "AfterStagedReply")
        val fileCuts = setOf("PendingCreated", "PartialWritten", "FileSynced", "Renamed", "PublicationSynced")
        val abandonCuts = setOf("BeforeAbandonFenceCommit", "AbandonFenced", "AbandonKeyDeleted", "AbandonFilesRemoved",
            "BeforeAbandonCommit", "AbandonCommitted", "RevokedPayloadRemoved", "RevokedBundleRemoved",
            "RevokedCleanupSynced", "AfterAbandonReply")
        val rotationCuts = setOf("BeforeEpochReservationCommit", "EpochReserved", "RotationKeyReady",
            "BeforeEpochFenceCommit", "EpochFenced", "AfterEpochRotationReply")
        val epochCuts = rotationCuts + setOf("RetirementKeyDeleted", "BeforeRetirementBatchCommit",
            "RetirementBatchCommitted", "AfterEpochRetirementReply")
        val providerRetirementCuts = epochCuts.map { "Provider$it" }.toSet()
        val providerLeaseCuts = setOf("ProviderLeaseAcquired", "ProviderLeaseReady", "ProviderLeaseCallbackActive")
        val replacementCuts = setOf("ReplacementAfterOrdinaryProviderReply", "ReplacementProviderObserved",
            "ReplacementBeforeReferenceCommit", "ReplacementReferenceCommitted", "ReplacementBeforeActivationCommit",
            "ReplacementActivationCommitted", "ReplacementAfterProviderActivationReply")
        val replacedCleanupCuts = setOf("ReplacedKeyDeleted", "ReplacedFilesRemoved", "BeforeReplacedCommit", "ReplacedCommitted",
            "ReplacedRevokedPayloadRemoved", "ReplacedRevokedBundleRemoved", "ReplacedRevokedCleanupSynced", "AfterReplacedReply")
        val replacedReclaimCuts = setOf("BeforeReplacedReclaimCommit", "ReplacedReclaimed", "AfterReplacedReclaimReply")
        val repairCuts = setOf("BeforeEpochRepairFenceCommit", "EpochRepairFenced", "EpochRepairKeyDeleted",
            "BeforeEpochRepairCommit", "EpochRepairCommitted", "AfterEpochRepairReply")
        val admissionRestorationCuts = (epochCuts + repairCuts).map { "AdmissionRecovery$it" }.toSet()

        val providerCuts = setOf("AfterOrdinaryProviderReply", "ProviderObserved", "BeforeReferenceCommit",
            "ReferenceCommitted", "BeforeActivationCommit", "ActivationCommitted", "AfterProviderActivationReply")

        val providerBindingCuts = setOf("BeforeProviderBindingCommit", "ProviderBindingCommitted", "AfterProviderBindingReply")
        val providerAbandonCuts = setOf("BeforeProviderAbandonFenceCommit", "ProviderAbandonFenced", "ProviderAbandonKeyDeleted",
            "ProviderAbandonPayloadRemoved", "ProviderAbandonBundleRemoved", "ProviderAbandonCleanupSynced", "ProviderAbandonFilesRemoved",
            "BeforeProviderAbandonCommit", "ProviderAbandonCommitted", "AfterProviderAbandonReply")

        val missingAesForgetCuts = setOf("BeforeForgetFenceCommit", "ForgetFenced", "ForgetOrdinaryCleared", "ForgetKeyDeleted",
            "ForgetFilesRemoved", "BeforeForgetCommit", "ForgetCommitted", "AfterForgetReply").map { "MissingAes$it" }.toSet()
        val missingAesReplacementCuts = (replacementCuts + setOf("ReplacedKeyDeleted", "ReplacedFilesRemoved",
            "BeforeReplacedCommit", "ReplacedCommitted", "AfterReplacedReply")).map { "MissingAes$it" }.toSet()

        fun parse(args: Bundle): JournalDeathRequest {
            require(args.getString("faultHarness") == "owned-security-avd-v1")
            val text = requireNotNull(args.getString("session"))
            val session = UUID.fromString(text)
            require(session.toString() == text)
            val cut = requireNotNull(args.getString("cut"))
            require(cut in bootstrapCuts || cut in stageCuts || cut in fileCuts || cut in abandonCuts || cut in epochCuts || cut in repairCuts || cut in providerCuts ||
                cut in providerBindingCuts || cut in providerAbandonCuts || cut in providerRetirementCuts || cut in providerLeaseCuts ||
                cut in replacementCuts || cut in replacedCleanupCuts || cut in replacedReclaimCuts || cut in revisionMigrationCuts ||
                cut in providerForgetCuts || cut in forgetReclamationCuts || cut in bootstrapRecoveryCuts || cut in lostAdmissionCuts ||
                cut in admissionRestorationCuts || cut in missingAesForgetCuts || cut in missingAesReplacementCuts ||
                cut in keyBudgetCuts || cut in archiveCuts || cut in publicationCuts || cut in allocationCuts ||
                cut in seedExperimentCuts || cut in preparationCuts || cut in phasePublicationCuts ||
                cut in VaultGenesisProcessDeath.cuts || cut in RecoveryReplacementProcessDeath.cuts ||
                cut in SecretDraftProcessDeath.cuts || cut in DraftCarryProcessDeath.cuts)
            val phase = requireNotNull(args.getString("phase"))
            require(phase in setOf("kill", "verify"))
            return JournalDeathRequest(session, cut, phase)
        }
    }
}
