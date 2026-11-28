/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.util.Collections
import java.util.UUID

/**
 * One-at-a-time owner around the unchanged [StorageCopySelector] (baseline 239). Selection runs synchronously on the
 * caller's thread; nothing here starts a thread, executor or timer.
 *
 * One lock guards admission, the permanent closed state, the current attempt's cancellation intent and the retained
 * observation (research: CWE-367, a check/use race; the Future contract, where a cancellation request does not mean
 * the work stopped). The selector and the checkpoint never run under it. Publication is decided under the lock after
 * the actual selection, so only the still-current, uncancelled attempt of an open owner retains and returns its result;
 * otherwise the call truthfully returns Cancelled or Closed and retains nothing. Cancel and close record intent and
 * forget the retained observation; they never claim the computation stopped and impose no deadline. Each admission
 * is a fresh object identity (no counter), and the next is admitted only after this call has unwound.
 *
 * Every retained or returned refusal set is owned and unmodifiable. The desired source is echoed exactly as given by
 * the unchanged selector, including null; an effective fallback never rewrites it.
 *
 * [publicationCheckpoint] (internal qualification seam) runs on the selecting thread, outside the lock, after the
 * actual selection and before the publication decision. It is test input, never a success premise; whatever it
 * throws propagates unchanged and the attempt is still retired by the finally below.
 */
class StorageCopySelectionOwner internal constructor(
    private val publicationCheckpoint: (StorageCopySelection) -> Unit,
) : AutoCloseable {
    /** An owner with no checkpoint: the ordinary production construction. */
    constructor() : this({})

    private val lock = Any()
    private var closed = false
    private var current: Attempt? = null
    private var retained: StorageCopySelection? = null

    /** The last observed selection, if no later admission, cancel or close cleared it. */
    fun retained(): StorageCopySelection? = synchronized(lock) { retained }

    /**
     * Selects one copy of exactly [requested] from [snapshot] with a fresh attempt; [desiredSourceId] ranks and is
     * echoed, never written. Busy and Closed compute nothing. Any throwable of the attempt propagates with its
     * identity.
     */
    fun select(
        snapshot: StorageCopySnapshot,
        requested: ContentSetIdentity,
        desiredSourceId: UUID?,
    ): StorageCopySelectionOwnerResult {
        val attempt = Attempt()
        val refused = admit(attempt)
        if (refused != null) return refused
        try {
            val selection = owned(StorageCopySelector.select(snapshot, requested, desiredSourceId))
            publicationCheckpoint(selection)
            return publish(attempt, selection)
        } finally {
            retire(attempt)
        }
    }

    /** Records cancellation intent for the current attempt, if any, and forgets the retained observation. */
    fun cancel() = stop(permanent = false)

    /** Permanently refuses new attempts and records intent for the current one; repeated calls change nothing more. */
    override fun close() = stop(permanent = true)

    private fun admit(attempt: Attempt): StorageCopySelectionOwnerResult? = synchronized(lock) {
        when {
            closed -> StorageCopySelectionOwnerResult.Closed
            current != null -> StorageCopySelectionOwnerResult.Busy
            else -> {
                current = attempt
                retained = null
                null
            }
        }
    }

    private fun stop(permanent: Boolean) = synchronized(lock) {
        if (permanent) closed = true
        retained = null
        current?.cancelled = true
    }

    /** Decides publication under the lock; [attempt] is current here, because only its own finally retires it. */
    private fun publish(attempt: Attempt, selection: StorageCopySelection): StorageCopySelectionOwnerResult =
        synchronized(lock) {
            when {
                closed -> StorageCopySelectionOwnerResult.Closed
                attempt.cancelled -> StorageCopySelectionOwnerResult.Cancelled
                else -> {
                    retained = selection
                    StorageCopySelectionOwnerResult.Observed(selection)
                }
            }
        }

    /** Ends [attempt]'s admission whatever happened; never ends a later attempt. */
    private fun retire(attempt: Attempt) = synchronized(lock) {
        if (current === attempt) current = null
    }

    /** The selector's result with any refusal set copied into an owned, unmodifiable set. */
    private fun owned(selection: StorageCopySelection): StorageCopySelection = when (selection) {
        is StorageCopySelection.NoEligibleCopy ->
            selection.copy(ineligible = Collections.unmodifiableSet(LinkedHashSet(selection.ineligible)))
        else -> selection
    }

    /** One admitted selection; its only state is cancellation intent, guarded by the owner's lock. */
    private class Attempt {
        var cancelled = false
    }
}
