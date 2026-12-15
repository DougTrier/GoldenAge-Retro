/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import java.util.BitSet
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Decides which PCM chunks stay decoded around the stylus.
 *
 * The cache holds at most [slotCount] chunks. Three quarters of it leads the cursor in the direction of
 * travel and the rest trails it, so reversing the record always finds audio already decoded behind it.
 * A track that fits is simply decoded whole. Pure bookkeeping: no decoding, no native calls.
 */
class CacheWindowPlanner(chunkCount: Int, val slotCount: Int) {
    var chunkCount: Int = chunkCount
        private set
    private val cached = BitSet(chunkCount)

    init { require(chunkCount >= 1 && slotCount >= 4) { "A track needs a chunk and a cache needs four slots" } }

    val cachedCount: Int get() = cached.cardinality()

    fun isCached(chunk: Int): Boolean = chunk in 0 until chunkCount && cached.get(chunk)

    fun markCached(chunk: Int) { if (chunk in 0 until chunkCount) cached.set(chunk) }

    fun markEvicted(chunk: Int) { if (chunk in 0 until chunkCount) cached.clear(chunk) }

    /** The decoder found the real end of the track; chunks past it no longer exist. */
    fun trim(newChunkCount: Int) {
        if (newChunkCount < 1 || newChunkCount >= chunkCount) return
        cached.clear(newChunkCount, chunkCount)
        chunkCount = newChunkCount
    }

    /** First and last chunk (inclusive) that should be decoded for a cursor in [cursorChunk] moving in [direction]. */
    fun window(cursorChunk: Int, direction: Int): IntRange {
        val capacity = min(slotCount, chunkCount)
        val cursor = cursorChunk.coerceIn(0, chunkCount - 1)
        val ahead = (capacity - 1) * 3 / 4
        val behind = capacity - 1 - ahead
        var first = if (direction >= 0) cursor - behind else cursor - ahead
        first = first.coerceIn(0, chunkCount - capacity)
        return first..(first + capacity - 1)
    }

    /** The most urgent undecoded chunk in the window, or -1 when the window is complete. */
    fun nextWanted(cursorChunk: Int, direction: Int): Int {
        val cursor = cursorChunk.coerceIn(0, chunkCount - 1)
        val range = window(cursor, direction)
        var best = -1
        var bestCost = Int.MAX_VALUE
        var chunk = cached.nextClearBit(range.first)
        while (chunk <= range.last) {
            val offset = (chunk - cursor) * (if (direction >= 0) 1 else -1)
            // A chunk in front of the stylus is needed sooner than one the same distance behind it.
            // Even ahead, odd behind: the two never tie, so the order is the same on every run.
            val cost = if (offset >= 0) offset * 2 else -offset * 2 * TRAILING_COST + 1
            if (cost < bestCost) { bestCost = cost; best = chunk }
            chunk = cached.nextClearBit(chunk + 1)
        }
        return best
    }

    /**
     * The cached chunk to give up so [incoming] can be stored, or -1 while a slot is still free.
     * Always the chunk farthest outside the window; never [incoming] itself.
     */
    fun victim(cursorChunk: Int, direction: Int, incoming: Int): Int {
        if (cachedCount < slotCount) return -1
        val cursor = cursorChunk.coerceIn(0, chunkCount - 1)
        val range = window(cursor, direction)
        var outside = -1
        var outsideDistance = -1
        var inside = -1
        var insideDistance = -1
        var chunk = cached.nextSetBit(0)
        while (chunk >= 0) {
            if (chunk != incoming) {
                val distance = abs(chunk - cursor)
                if (chunk !in range) {
                    if (distance > outsideDistance) { outsideDistance = distance; outside = chunk }
                } else if (distance > insideDistance) { insideDistance = distance; inside = chunk }
            }
            chunk = cached.nextSetBit(chunk + 1)
        }
        return max(outside, if (outside >= 0) -1 else inside)
    }

    fun reset() = cached.clear()

    private companion object { const val TRAILING_COST = 3 }
}
