/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.nio.ByteBuffer
import java.util.UUID

/** Stable wire values; adding a presentation enum must never reinterpret a retained inverse. */
enum class LibraryFavoriteAdded(val wire: Int) { Added(1), AlreadyFavorite(2), Missing(3), Conflict(4) }
/** What undoing one game's Favorite did, by its stored [wire] value. */
enum class LibraryFavoriteUndone(val wire: Int) { Pending(0), Removed(1), Missing(2), Conflict(3) }

/** One fixed-size inverse/receipt. Only Added owns a post revision or is eligible for Undo. */
internal data class LibraryFavoriteOutcome(val added: LibraryFavoriteAdded, val undone: LibraryFavoriteUndone,
    val before: Boolean?, val link: Long, val beforeRevision: Long, val postRevision: Long,
    val undoRevision: Long, val owner: UUID, val sequence: Long) {
    fun encoded(): ByteArray {
        validate()
        return ByteBuffer.allocate(BYTES).putInt(1).put(added.wire.toByte()).put(undone.wire.toByte())
            .put((if (before == null) 0 else if (before) 2 else 1).toByte()).put(0)
            .putLong(link).putLong(beforeRevision).putLong(postRevision).putLong(undoRevision)
            .putLong(owner.mostSignificantBits).putLong(owner.leastSignificantBits).putLong(sequence).array()
    }

    private fun validate() {
        check(link > 0 && beforeRevision >= 0 && sequence > 0 && postRevision >= 0 && undoRevision >= 0)
        check((added == LibraryFavoriteAdded.Added) == (postRevision > 0))
        check(added != LibraryFavoriteAdded.Added || before != true && postRevision > beforeRevision)
        check(added == LibraryFavoriteAdded.Added || undone == LibraryFavoriteUndone.Pending)
        check((undone == LibraryFavoriteUndone.Removed) == (undoRevision > 0))
        check(undoRevision == 0L || undoRevision > postRevision)
    }

    companion object {
        const val BYTES = 64
        const val ENCODED_ROW_BYTES = 128L // Three length prefixes + job UUID36 + game UUID16 + payload64.
        fun gameBytes(id: UUID): ByteArray = ByteBuffer.allocate(16)
            .putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array()
        fun gameId(bytes: ByteArray): UUID {
            check(bytes.size == 16)
            return ByteBuffer.wrap(bytes).let { UUID(it.long, it.long) }
        }
        fun decode(bytes: ByteArray): LibraryFavoriteOutcome {
            check(bytes.size == BYTES)
            val data = ByteBuffer.wrap(bytes)
            check(data.int == 1)
            val addedWire = data.get().toInt()
            val added = LibraryFavoriteAdded.entries.single { it.wire == addedWire }
            val undoneWire = data.get().toInt()
            val undone = LibraryFavoriteUndone.entries.single { it.wire == undoneWire }
            val before = when (data.get().toInt()) { 0 -> null; 1 -> false; 2 -> true; else -> error("Invalid inverse") }
            check(data.get().toInt() == 0)
            return LibraryFavoriteOutcome(added, undone, before, data.long, data.long, data.long, data.long,
                UUID(data.long, data.long), data.long).also { it.validate(); check(!data.hasRemaining()) }
        }
    }
}
