/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

internal class ImageTicket1013(val input: ImageInput1006, val inspectOnly: Boolean = false)
internal enum class ImageOperation1013 {
    Publish, Continue, Remove, ResumeRemoval, Recover, ResumeRecovery, Preserve, Retire, Refresh, Reclaim,
    PreviousHistory, NextHistory, BrowseHistory, EarlierHistory, LaterHistory, RestoreArchive, ReviewNamespace,
    RestoreNamespace, BrowseNestedHistory, RefreshNestedHistory, EarlierNestedBatch, LaterNestedBatch,
    EarlierNestedPage, LaterNestedPage, ReclaimNamespace, BrowseKept, RefreshKept, PreviousKept, NextKept,
    EarlierKept, LaterKept, DiscardKept
}
internal data class ImageOwnerSnapshot1013(val read: ImageJournalRead1007,
    val recovery: ImageRecoveryView1009? = null, val archives: ImageRecoveryArchives1009? = null,
    val discardFence: Boolean = false, val discardRecord: ImageJournalRecord1007? = null,
    val archiveDetails: ImageArchiveDetails1016? = null, val keptReview1029: ImageKeptReview1029? = null) {
    fun permits(operation: ImageOperation1013): Boolean =
        if (archives?.window?.failed == true) ImageHistoryWindowOps1022.failedPermits(this, operation)
        else if (ImageKeptOps1029.isOperation(operation)) ImageKeptOps1029.permits(this, operation)
        else if (operation == ImageOperation1013.ReclaimNamespace) ImageNamespaceCleanupChecks1028.permits(this)
        else if (ImageNestedOps1027.isOperation(operation)) ImageNestedOps1027.permits(this, operation)
        else if (operation == ImageOperation1013.RestoreNamespace) ImageNamespaceRestoreChecks1026.permits(this)
        else if (operation == ImageOperation1013.ReviewNamespace)
            archiveDetails?.entries?.any { ImageNamespaceChecks1025.admits(this, it) } == true
        else if (recovery?.fenced == true || discardFence) fenced1013(operation) else ordinary1013(operation)

    private fun ordinary1013(operation: ImageOperation1013): Boolean {
        val record = (read as? ImageJournalLoaded1007)?.record
        return when (operation) {
            ImageOperation1013.Continue -> record != null
            ImageOperation1013.Remove -> record?.phase?.let { it != ImageJournalPhase1007.Completed } == true
            ImageOperation1013.Recover -> read == ImageJournalBlocked1007 && recovery?.candidate() != null
            ImageOperation1013.Preserve -> preservable1013()
            ImageOperation1013.Retire -> record?.phase == ImageJournalPhase1007.Completed
            ImageOperation1013.Refresh -> true
            ImageOperation1013.BrowseHistory, ImageOperation1013.EarlierHistory, ImageOperation1013.LaterHistory ->
                ImageHistoryWindowOps1022.permits(this, operation)
            ImageOperation1013.PreviousHistory, ImageOperation1013.NextHistory ->
                ImageHistoryPage1019.permits(archiveDetails, operation)
            ImageOperation1013.Reclaim ->
                archiveDetails?.entries?.any { ImageReclaimChecks1018.admits(this, it) } == true
            ImageOperation1013.RestoreArchive ->
                archiveDetails?.entries?.any { ImageArchiveRestoreChecks1024.admits(this, it) } == true
            else -> false
        }
    }

    private fun fenced1013(operation: ImageOperation1013): Boolean = when (operation) {
        ImageOperation1013.ResumeRemoval -> removable1013()
        ImageOperation1013.ResumeRecovery -> !discardFence && recovery?.fenced == true
        ImageOperation1013.Preserve -> preservable1013()
        ImageOperation1013.Refresh -> true
        ImageOperation1013.BrowseHistory, ImageOperation1013.EarlierHistory, ImageOperation1013.LaterHistory ->
            ImageHistoryWindowOps1022.permits(this, operation)
        ImageOperation1013.PreviousHistory, ImageOperation1013.NextHistory ->
            ImageHistoryPage1019.permits(archiveDetails, operation)
        else -> false
    }

    private fun removable1013(): Boolean = discardFence && discardRecord != null &&
        discardRecord.phase != ImageJournalPhase1007.Completed
    private fun preservable1013(): Boolean = recovery?.let {
        it.fenced || it.entries.any { entry -> entry.identity != "absent" }
    } == true
}

internal data class ImageWork1013(val ticket: ImageTicket1013, val operation: ImageOperation1013,
    val prepared: ImagePrepared1006? = null, val snapshot: ImageOwnerSnapshot1013? = null,
    val archive: ImageArchiveEntry1016? = null, val namespaceSlot1026: ImageNamespaceSlot1025? = null,
    val keptLocation1029: ImageKeptLocation1029? = null, val keptChoice1029: ImageKeptChoice1029? = null) {
    /** Stops discovery only; publication and other durable operations never read this flag. */
    val historyStop1022 = java.util.concurrent.atomic.AtomicBoolean()
}
internal data class ImageModeChange1013(val ticket: ImageTicket1013, val released: ImagePrepared1006)
internal sealed interface ImageView1013
internal data object ImageClosed1013 : ImageView1013
internal class ImageInspecting1013(val ticket: ImageTicket1013) : ImageView1013
internal class ImagePreparing1013(val ticket: ImageTicket1013) : ImageView1013
internal class ImageReview1013(val ticket: ImageTicket1013, val prepared: ImagePrepared1006) : ImageView1013
internal class ImageRefusal1013(val ticket: ImageTicket1013, val problem: ImageProblem1006) : ImageView1013
internal class ImageStatus1013(val ticket: ImageTicket1013, val snapshot: ImageOwnerSnapshot1013,
    val outcome: ImagePublication1008? = null) : ImageView1013
internal class ImageWorking1013(val work: ImageWork1013) : ImageView1013

internal fun frozenImageInput1013(input: ImageInput1006): ImageInput1006 = input.copy(
    selection = input.selection?.let { LookScope955(it.ids) },
    look = input.look.copy(overrides = input.look.overrides.toMap(), backdrops = input.look.backdrops.toMap(),
        elementCredits = input.look.elementCredits.toMap()))

internal fun imagePreparedMatches1013(ticket: ImageTicket1013, prepared: ImagePrepared1006): Boolean {
    val scope = imageScope1006(ticket.input.selection) ?: return false
    return prepared.source.hash == ticket.input.look.backdrops[scope] &&
        prepared.source.element == LookParts955.picture(scope) && prepared.output.mode == ticket.input.mode
}

internal fun imageSavedMatches1013(work: ImageWork1013, saved: ImageJournalRecord1007): Boolean {
    val complete = saved.phase == ImageJournalPhase1007.Completed && saved.imageUri != saved.creditsUri
    val validUris = imageItem1008(saved.imageUri.orEmpty()) && imageItem1008(saved.creditsUri.orEmpty())
    if (!complete || !validUris) return false
    val prepared = work.prepared
    return if (prepared != null) preparedSaved1013(prepared, saved)
        else existingSaved1013((work.snapshot?.read as? ImageJournalLoaded1007)?.record, saved)
}

private fun preparedSaved1013(prepared: ImagePrepared1006, saved: ImageJournalRecord1007): Boolean =
    saved.plan.id == prepared.identity && saved.plan.sourceHash == prepared.source.hash &&
        saved.plan.element == prepared.source.element && saved.plan.mode == prepared.output.mode &&
        saved.plan.image == artifactOwner1013(prepared.output.blob) &&
        saved.plan.credits == artifactOwner1013(prepared.credits)

private fun existingSaved1013(expected: ImageJournalRecord1007?, saved: ImageJournalRecord1007): Boolean =
    expected != null && saved.plan == expected.plan &&
        (expected.imageUri == null || expected.imageUri == saved.imageUri) &&
        (expected.creditsUri == null || expected.creditsUri == saved.creditsUri)

private fun artifactOwner1013(blob: ImageBlob1006) =
    ImageJournalArtifact1007(blob.name, blob.mime, blob.size, blob.sha256)
