/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import com.goldenageretro.bbs.BbsReceivingRetirement

/** One role retains its old owner until actual storage exit and known cleanup, including across failed starts. */
internal class BbsReceivingSlot {
    internal class Lease {
        var owner: Any? = null
        var snapshot: (() -> BbsReceivingRetirement)? = null
        var revoke: (() -> Unit)? = null
        var retiring = false
    }
    private val lock = Any()
    private var held: Lease? = null

    fun reserve(): Lease? = synchronized(lock) {
        if (held != null) null else Lease().also { held = it }
    }

    fun bind(lease: Lease, owner: Any, snapshot: () -> BbsReceivingRetirement, revoke: () -> Unit) {
        synchronized(lock) {
            check(held === lease && lease.owner == null && !lease.retiring)
            lease.owner = owner
            lease.snapshot = snapshot
            lease.revoke = revoke
        }
    }

    /** Revoke outside the monitor; retaining the slot during this call prevents premature replacement. */
    fun retire(owner: Any) {
        val lease = synchronized(lock) { held?.takeIf { it.owner === owner } } ?: return
        lease.revoke?.invoke()
        synchronized(lock) { if (held === lease) lease.retiring = true }
        refresh()
    }

    /** No I/O, actor wait or external callback executes under the role monitor. */
    fun refresh() {
        val lease = synchronized(lock) { held?.takeIf { it.retiring } } ?: return
        val state = lease.snapshot?.invoke() ?: return
        if (!state.workerFinalized || !state.workerThreadEnded || !state.cleanupKnown || state.quarantined) return
        synchronized(lock) { if (held === lease && lease.retiring) held = null }
    }

    /** A closed, unpublished host can be reconciled after the serialized service construction has ended. */
    fun retireFinalizedOtherThan(current: Any?) {
        val lease = synchronized(lock) { held?.takeIf { it.owner != null && it.owner !== current && !it.retiring } }
        if (lease != null && lease.snapshot?.invoke()?.workerFinalized == true) retire(checkNotNull(lease.owner))
        refresh()
    }

    fun isEmpty(): Boolean = synchronized(lock) { held == null }
}
