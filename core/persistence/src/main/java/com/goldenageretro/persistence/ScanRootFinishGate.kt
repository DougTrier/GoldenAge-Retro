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

/** An explicit live-grant boundary before the durable root-only seal. */
internal enum class ScanRootFinishResult {
    Completed, Incomplete, GrantUnavailable, Fenced, InvalidPermit, StoreChanged,
}

/**
 * Owns only the Android persisted-grant revalidation required before a root-finished seal.
 * The grant lookup deliberately occurs outside every writer transaction; the scheduler's seal
 * independently CAS-checks the stored owner/root/checkpoint tuple. This neither queries a
 * provider nor publishes/reconciles content.
 */
internal class ScanRootFinishGate(
    private val staging: ScanStaging,
    private val scheduler: ScanAdmissionScheduler,
    private val grants: PersistedSafGrants,
) {
    internal val ownerGeneration: java.util.UUID get() = staging.ownerGeneration

    suspend fun finish(permit: ScanScheduledPermit): ScanRootFinishResult {
        // Reject an old permit before inspecting/fencing shared generation state. Otherwise a
        // delayed caller could fence a newer active attempt for the same generation.
        when (scheduler.continueAfterDirectory(permit)) {
            ScanScheduleContinueResult.InvalidPermit -> return ScanRootFinishResult.InvalidPermit
            ScanScheduleContinueResult.Cancelling -> return fence(permit)
            ScanScheduleContinueResult.Retained -> Unit
        }
        val readable = staging.readableRoot(permit.generationId)
        val root = (readable as? ScanReadableRootResult.Available)?.root
            ?: return if (readable is ScanReadableRootResult.StoreChanged) {
                ScanRootFinishResult.StoreChanged
            } else fence(permit)
        val tree = try {
            Uri.parse(root.grantUri)
        } catch (_: IllegalArgumentException) {
            return fence(permit)
        }
        if (!grants.hasPersistedRead(tree)) {
            return fence(permit, ScanRootFinishResult.GrantUnavailable)
        }
        return when (scheduler.finishAfterRootComplete(permit)) {
            ScanScheduleFinishResult.Completed -> ScanRootFinishResult.Completed
            ScanScheduleFinishResult.Incomplete -> ScanRootFinishResult.Incomplete
            ScanScheduleFinishResult.InvalidPermit -> ScanRootFinishResult.InvalidPermit
            ScanScheduleFinishResult.StoreChanged -> ScanRootFinishResult.StoreChanged
            else -> fence(permit)
        }
    }

    /** A failed precondition cannot leave an active permit eligible for a stale later seal. */
    private suspend fun fence(permit: ScanScheduledPermit,
        result: ScanRootFinishResult = ScanRootFinishResult.Fenced): ScanRootFinishResult {
        return when (scheduler.cancelAfterFencing(permit) { staging.fence(permit.generationId) }) {
            ScanScheduleRetryResult.StoreChanged -> ScanRootFinishResult.StoreChanged
            ScanScheduleRetryResult.InvalidPermit -> ScanRootFinishResult.InvalidPermit
            else -> result
        }
    }
}
