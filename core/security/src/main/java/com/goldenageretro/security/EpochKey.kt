/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Journal-owned receipt-key identity, intentionally not interchangeable with generation keys. */
internal class EpochKey(val id: UUID) {
    val alias: String get() = "$PREFIX$id"
    override fun toString(): String = "EpochKey"

    companion object {
        const val PREFIX = "goldenageretro.vault.v1.mac."
    }
}

/** One attempted provision per fresh in-memory capability; never reconstructed after restart. */
internal class EpochKeyReservation private constructor(val key: EpochKey) {
    private val attempted = AtomicBoolean()
    fun consume(): Boolean = attempted.compareAndSet(false, true)
    override fun toString(): String = "EpochKeyReservation"

    companion object {
        fun fresh(): EpochKeyReservation = EpochKeyReservation(EpochKey(UUID.randomUUID()))
    }
}
