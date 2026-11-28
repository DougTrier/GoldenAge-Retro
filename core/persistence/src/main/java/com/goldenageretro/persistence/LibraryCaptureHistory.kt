/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/** Authority of one bounded history read; older capture epochs remain inspectable without adoption. */
data class LibraryCaptureHistoryAuthority(val generation: UUID, val epoch: Long, val storeRevision: Long,
    val context: LibrarySelectionContext)

/** A keyset cursor belongs to the exact history read, including its query context and receipt epoch. */
data class LibraryCaptureHistoryCursor(val authority: LibraryCaptureHistoryAuthority, val afterOperationId: UUID)

/** Inspection only. Unknown and Changed never imply an empty history or successful cleanup. */
sealed interface LibraryCaptureHistoryRead {
    data class Ready(val authority: LibraryCaptureHistoryAuthority, val captures: List<LibraryCapturedSnapshot>,
        val next: LibraryCaptureHistoryCursor?) : LibraryCaptureHistoryRead
    data object Changed : LibraryCaptureHistoryRead
    data object Unknown : LibraryCaptureHistoryRead
}

/** One explicit request to forget exactly the displayed capture, never its games, draft or Favorites. */
data class LibraryCaptureRetireCommand(val operationId: UUID, val expected: LibraryCapturedSnapshot,
    val authority: LibraryCaptureHistoryAuthority) {
    internal fun digest(): String {
        expected.context.encoded()
        require(operationId != expected.operationId && authority.generation == expected.generation &&
            authority.context == expected.context && authority.epoch >= expected.epoch && expected.epoch > 0 &&
            authority.storeRevision >= 0 && expected.expectedCount in 0..LibraryCaptureRows.MAX_TARGETS &&
            expected.capturedCount in 0..expected.expectedCount && expected.visitedCount >= expected.capturedCount &&
            (expected.state == LibraryCaptureState.Incomplete) == (expected.failure != null) &&
            (expected.state != LibraryCaptureState.Ready || expected.capturedCount == expected.expectedCount))
        val bytes = ByteArrayOutputStream().also { buffer -> DataOutputStream(buffer).use { out ->
            out.writeInt(1); out.writeUTF(operationId.toString())
            out.writeUTF(authority.generation.toString()); out.writeLong(authority.epoch)
            out.writeLong(authority.storeRevision)
            out.writeUTF(expected.operationId.toString()); out.writeUTF(expected.snapshotId.toString())
            out.writeUTF(expected.generation.toString()); out.writeLong(expected.epoch)
            out.writeUTF(expected.context.id.toString()); out.writeUTF(expected.context.specification)
            out.writeUTF(expected.state.name); out.writeLong(expected.expectedCount)
            out.writeLong(expected.capturedCount); out.writeLong(expected.visitedCount)
            out.writeUTF(expected.failure?.name.orEmpty())
        } }.toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Cleanup acknowledgment, explicit refusal or uncertainty; none is a running handle or a new snapshot. */
sealed interface LibraryCaptureRetireResult {
    data class Retired(val captureId: UUID) : LibraryCaptureRetireResult
    data class Unknown(val operationId: UUID) : LibraryCaptureRetireResult
    data object NotRecorded : LibraryCaptureRetireResult
    data object InvalidCommand : LibraryCaptureRetireResult
    data object OperationIdReused : LibraryCaptureRetireResult
    data object Changed : LibraryCaptureRetireResult
    data object Referenced : LibraryCaptureRetireResult
    data object Busy : LibraryCaptureRetireResult
    data object Capacity : LibraryCaptureRetireResult
}
