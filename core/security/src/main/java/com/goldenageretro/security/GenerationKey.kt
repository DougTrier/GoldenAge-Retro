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

/**
 * Journal-owned identity of one immutable generation key. Reconstructing an alias permits
 * lookup, never provisioning. Its UUID is random and unrelated to user content.
 */
internal class GenerationKey(val id: UUID) {
    val alias: String get() = "$PREFIX$id"
    override fun toString(): String = "GenerationKey"

    companion object {
        const val PREFIX = "goldenageretro.vault.v1.aes."
    }
}

/**
 * One-shot in-memory provisioning authority. Persist its key identity before calling
 * provision. A restart cannot reconstruct this token; uncertain reservations need recovery.
 * Consumption occurs before platform access, so even a failed attempt cannot overwrite
 * or regenerate a missing old key (INV-113).
 */
internal class KeyReservation private constructor(val key: GenerationKey) {
    private val attempted = AtomicBoolean()
    fun consume(): Boolean = attempted.compareAndSet(false, true)

    override fun toString(): String = "KeyReservation"

    companion object {
        fun fresh(): KeyReservation = KeyReservation(GenerationKey(UUID.randomUUID()))
    }
}
