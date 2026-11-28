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

/** One live use of a sealed selection. Close is idempotent and never changes durable game state. */
class LibraryCaptureUse internal constructor(private val release: () -> Unit) : AutoCloseable {
    override fun close() = release()
}

/** Per-store reader/exclusive-cleanup ownership. No monitor is held across a database or coroutine wait. */
internal class LibraryCaptureUses {
    private data class Key(val generation: UUID, val capture: UUID, val snapshot: UUID)
    private val readers = mutableMapOf<Key, Int>()
    private val retiring = mutableSetOf<Key>()
    private var leases = 0

    @Synchronized
    fun acquire(snapshot: LibraryCapturedSnapshot): LibraryCaptureUse? {
        val key = Key(snapshot.generation, snapshot.operationId, snapshot.snapshotId)
        if (key in retiring || leases >= MAX_LEASES) return null
        readers[key] = (readers[key] ?: 0) + 1
        leases++
        var closed = false
        return LibraryCaptureUse {
            synchronized(this) {
                if (!closed) {
                    closed = true
                    val count = checkNotNull(readers[key])
                    if (count == 1) readers.remove(key) else readers[key] = count - 1
                    leases--
                }
            }
        }
    }

    @Synchronized
    fun retire(snapshot: LibraryCapturedSnapshot): LibraryCaptureUse? {
        val key = Key(snapshot.generation, snapshot.operationId, snapshot.snapshotId)
        if (key in readers || key in retiring || retiring.size >= MAX_LEASES) return null
        retiring.add(key)
        var closed = false
        return LibraryCaptureUse {
            synchronized(this) {
                if (!closed) { closed = true; check(retiring.remove(key)) }
            }
        }
    }

    private companion object { const val MAX_LEASES = 50 }
}
