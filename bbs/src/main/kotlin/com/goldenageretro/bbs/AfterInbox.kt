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

package com.goldenageretro.bbs

import com.goldenageretro.peer.relay.RelayPool
import java.util.ArrayDeque

/** An unopened session packet. Selected provenance and pool-owner identity are never inferred from mutable relay tags. */
class AfterSignal internal constructor(packet: ByteArray, val origin: RelayPool.Origin?, val poolOwner: Any?) {
    private val bytes = packet.copyOf()
    val packet: ByteArray get() = bytes.copyOf()
    val selected: Boolean get() = origin != null
    init { require((origin == null) == (poolOwner == null)) }
}

/** One shared budget, with independent FIFO order inside each route. Single actor owner; no Session/ACK work here. */
internal class AfterInbox {
    private val legacy = ArrayDeque<AfterSignal>()
    private val selected = ArrayDeque<AfterSignal>()
    var active = true
        private set
    val size: Int get() = legacy.size + selected.size

    fun offerLegacy(packet: ByteArray): Boolean {
        if (!active) return false
        if (size >= CAPACITY) {
            if (selected.isEmpty()) return false
            selected.removeFirst()
        }
        legacy.addLast(AfterSignal(packet, null, null))
        return true
    }

    fun offerSelected(packet: ByteArray, origin: RelayPool.Origin, poolOwner: Any): Boolean {
        if (!active || size >= CAPACITY) return false
        selected.addLast(AfterSignal(packet, origin, poolOwner))
        return true
    }

    fun pollLegacy(): ByteArray? = legacy.pollFirst()?.packet
    fun pollSignal(): AfterSignal? = legacy.pollFirst() ?: selected.pollFirst()
    fun retire() { active = false; legacy.clear(); selected.clear() }

    companion object { const val CAPACITY = 64 }
}
