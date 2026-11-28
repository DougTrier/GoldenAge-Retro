/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Per-run conservative allowance; held slots are not fabricated completed/provider-accepted requests. */
internal class ScrapeRequestBudget(private val before: Long, private val maximum: Long?) {
    private val lock = Any()
    private val changed = MutableStateFlow(0L)
    private var used = 0L
    private var held = 0L

    init { require(before >= 0 && (maximum == null || maximum >= 0)) }

    /** Wait for in-flight reservations to settle; only definite lack of headroom returns null. */
    suspend fun acquire(ceiling: Int): Ticket? {
        require(ceiling > 0)
        while (true) {
            var ticket: Ticket? = null
            var denied = false
            val revision = synchronized(lock) {
                val spent = Math.addExact(before, used)
                denied = maximum != null && ceiling > maximum - spent
                if (!denied && (maximum == null || held <= maximum - spent - ceiling)) {
                    held = Math.addExact(held, ceiling.toLong())
                    ticket = Ticket(ceiling)
                }
                changed.value
            }
            if (denied || ticket != null) return ticket
            changed.first { it != revision }
        }
    }

    /** One game's bounded allowance; count at actual dispatch, then close releases only unused slots. */
    inner class Ticket internal constructor(ceiling: Int) : AutoCloseable {
        private var remaining = ceiling.toLong()
        private var closed = false
        var attempts: Long = 0
            private set

        fun dispatched() = synchronized(lock) {
            check(!closed && remaining > 0)
            remaining--; held--; used = Math.addExact(used, 1)
            attempts++
        }

        override fun close() = synchronized(lock) {
            if (!closed) {
                held -= remaining; remaining = 0; closed = true
                changed.value = Math.addExact(changed.value, 1)
            }
        }
    }
}

/** Runtime-only preflight; no case is persisted as network permission. */
internal sealed interface ScrapeAdmission {
    data object Skip : ScrapeAdmission
    data object Pause : ScrapeAdmission
    data class Run(val ticket: ScrapeRequestBudget.Ticket) : ScrapeAdmission
}
