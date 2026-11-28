/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/** Controller seam; every authoritative decision remains in the existing store-owned boundaries. */
internal interface LibraryScanActions {
    suspend fun active(): ScanActionMembershipResult
    suspend fun read(id: UUID): ScanActionMembershipResult
    suspend fun begin(id: UUID): ScanActionMembershipResult
    suspend fun capture(action: ScanActionSnapshot): ScanActionMembershipResult
    suspend fun stop(action: ScanActionSnapshot): ScanActionMembershipResult
    suspend fun page(action: ScanActionSnapshot, phase: String): ScanActionProgressResult
    suspend fun inspect(action: ScanActionSnapshot, rootId: String): ScanActionProgressResult
    suspend fun request(action: ScanActionSnapshot, rootId: String): ScanActionProgressResult
    suspend fun recover(action: ScanActionSnapshot, rootId: String): ScanActionProgressResult
    suspend fun acknowledge(action: ScanActionSnapshot, receipt: ScanPublicationReceipt): ScanActionProgressResult
    suspend fun fail(action: ScanActionSnapshot, member: ScanActionMember): ScanActionProgressResult
    suspend fun barrier(action: ScanActionSnapshot): ScanActionProgressResult
    /** True when this action's scan already published: it holds the slot only until the next scan begins. */
    suspend fun published(action: ScanActionSnapshot): Boolean = false
    /** Start fresh scan (IMPLEMENTATION-BASELINE-35); an adapter without it never claims to have marked one. */
    suspend fun markFresh(action: ScanActionSnapshot): Boolean = false
    /** Whether a stopped scan kept work the next scan carries (INV-176); null when unknown, and then nothing is claimed. */
    suspend fun stoppedWorkKept(): Boolean? = null
}

/** Direct adapter only: no alternate receipt, epoch, phase or identity validation. */
internal class StoreLibraryScanActions private constructor(private val membership: ScanActionMembership,
    private val progress: ScanActionProgress) : LibraryScanActions {
    override suspend fun active() = membership.active()
    override suspend fun read(id: UUID) = membership.read(id)
    override suspend fun begin(id: UUID) = membership.begin(id)
    override suspend fun capture(action: ScanActionSnapshot) = membership.captureNext(action.actionId, action.revision)
    override suspend fun stop(action: ScanActionSnapshot) = membership.stop(action.actionId, action.revision)
    override suspend fun page(action: ScanActionSnapshot, phase: String) = progress.page(action.actionId, action.revision, phase)
    override suspend fun inspect(action: ScanActionSnapshot, rootId: String) = progress.inspect(action.actionId, action.revision, rootId)
    override suspend fun request(action: ScanActionSnapshot, rootId: String) = progress.request(action.actionId, action.revision, rootId)
    override suspend fun recover(action: ScanActionSnapshot, rootId: String) = progress.recoverCompleted(action.actionId, action.revision, rootId)
    override suspend fun acknowledge(action: ScanActionSnapshot, receipt: ScanPublicationReceipt) = progress.acknowledge(action.actionId, action.revision, receipt)
    override suspend fun fail(action: ScanActionSnapshot, member: ScanActionMember) = progress.fail(action.actionId, action.revision,
        member.rootId, checkNotNull(member.requestedGenerationId))
    override suspend fun barrier(action: ScanActionSnapshot) = progress.barrier(action.actionId, action.revision)
    override suspend fun markFresh(action: ScanActionSnapshot) = membership.markFresh(action.actionId)
    override suspend fun published(action: ScanActionSnapshot) = membership.published(action.actionId)
    override suspend fun stoppedWorkKept() = membership.stoppedWorkKept()

    companion object {
        suspend fun open(store: DurableStore): StoreLibraryScanActions =
            StoreLibraryScanActions(ScanActionMembership.forStore(store), ScanActionProgress.forStore(store))
    }
}
