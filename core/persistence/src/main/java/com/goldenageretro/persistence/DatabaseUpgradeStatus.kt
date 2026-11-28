/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Observational process-local progress only; watching never opens a database or accesses storage. */
object DatabaseUpgradeStatus {
    /** Actual migration boundaries; these imply neither a completion fraction nor an ETA. */
    enum class Phase { Checking, Copying, Updating, Verifying, Finishing }
    private data class Key(val application: String, val database: String)
    private class Entry {
        val value = MutableStateFlow<Phase?>(null)
        var observers = 0
        var operation: Any? = null
    }
    private val lock = Any()
    private val entries = mutableMapOf<Key, Entry>()

    /** Read-only observation whose close releases this observer exactly once. */
    class Subscription internal constructor(val phase: StateFlow<Phase?>, private val release: () -> Unit) : AutoCloseable {
        override fun close() = release()
    }

    /** Close when the observing owner leaves. Active work outlives gaps between Activity instances. */
    fun watch(context: Context, name: String = "goldenage-retro.db"): Subscription = synchronized(lock) {
        val key = Key(context.packageName, name)
        val entry = entries.getOrPut(key, ::Entry)
        entry.observers++
        var closed = false
        Subscription(entry.value.asStateFlow()) {
            synchronized(lock) {
                if (!closed) {
                    closed = true
                    entry.observers--
                    if (entry.observers == 0 && entry.operation == null) entries.remove(key, entry)
                }
            }
        }
    }

    internal class Operation(private val advance: (Phase?) -> Unit) : AutoCloseable {
        fun phase(phase: Phase) = advance(phase)
        override fun close() = advance(null)
    }

    internal fun begin(context: Context, name: String): Operation = synchronized(lock) {
        val key = Key(context.packageName, name)
        val entry = entries.getOrPut(key, ::Entry)
        val token = Any()
        entry.operation = token
        entry.value.value = Phase.Checking
        Operation { phase ->
            synchronized(lock) {
                if (entry.operation === token) {
                    entry.value.value = phase
                    if (phase == null) {
                        entry.operation = null
                        if (entry.observers == 0) entries.remove(key, entry)
                    }
                }
            }
        }
    }
}
