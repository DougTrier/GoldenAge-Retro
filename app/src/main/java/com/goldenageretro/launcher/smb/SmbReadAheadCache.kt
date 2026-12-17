/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import kotlin.math.min

/**
 * Bounded read-ahead LRU block cache for seekable read-only SMB file descriptors (`INV-HOP-NET-005`).
 *
 * Fetches aligned [blockSize] chunks (default 128 KiB) from the underlying SMB file and keeps at most
 * [maxBlocks] blocks (default 16 = 2 MiB hard ceiling) per open stream. Sequential audio streaming
 * (MP3/FLAC/WAV/OGG/Opus) sees ~32x fewer SMB round-trips, while seeking, reverse playback, and
 * vinyl scratching hit hot cached blocks with zero unbounded memory growth.
 */
internal class SmbReadAheadCache(
    private val fileSize: Long,
    private val blockSize: Int = DEFAULT_BLOCK_SIZE,
    private val maxBlocks: Int = DEFAULT_MAX_BLOCKS,
    private val fetchRange: (offset: Long, target: ByteArray, length: Int) -> Int,
) {
    private val lru = object : LinkedHashMap<Long, ByteArray>(maxBlocks + 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > maxBlocks
    }

    @Volatile
    private var released = false

    val maxCachedBytes: Long get() = blockSize.toLong() * maxBlocks.toLong()

    @Synchronized
    fun currentCachedBytes(): Long = lru.values.sumOf { it.size.toLong() }

    /** Reads up to [length] bytes at [offset] into [out], serving from cache or fetching bounded blocks. */
    // Proxy callbacks run on one HandlerThread. Never carry the LRU monitor into a reconnect.
    fun read(offset: Long, length: Int, out: ByteArray): Int {
        if (released || offset < 0L || offset >= fileSize || length <= 0 || out.isEmpty()) return 0
        val wantTotal = min(min(length.toLong(), out.size.toLong()), fileSize - offset).toInt()
        var copied = 0
        while (copied < wantTotal && !released) {
            val pos = offset + copied
            val blockIdx = pos / blockSize
            val inBlock = (pos % blockSize).toInt()
            val block = getOrFetchBlock(blockIdx)
            if (inBlock >= block.size) break
            val take = min(wantTotal - copied, block.size - inBlock)
            System.arraycopy(block, inBlock, out, copied, take)
            copied += take
            val expectedBlockLen = min(blockSize.toLong(), fileSize - blockIdx * blockSize).toInt()
            if (block.size < expectedBlockLen) break
        }
        return copied
    }

    private fun getOrFetchBlock(blockIdx: Long): ByteArray {
        synchronized(this) { lru[blockIdx] }?.let { return it }
        val blockOffset = blockIdx * blockSize
        val expected = min(blockSize.toLong(), (fileSize - blockOffset).coerceAtLeast(0L)).toInt()
        if (expected <= 0) return EMPTY
        val buf = ByteArray(expected)
        var filled = fetchRange(blockOffset, buf, expected).coerceIn(0, expected)
        if (filled > 0 && filled < expected && !released) {
            var scratch: ByteArray? = null
            while (filled < expected && !released) {
                val rem = expected - filled
                val tmp = if (scratch != null && scratch.size >= rem) scratch else ByteArray(rem).also { scratch = it }
                val got = fetchRange(blockOffset + filled, tmp, rem).coerceIn(0, rem)
                if (got <= 0) break
                System.arraycopy(tmp, 0, buf, filled, got)
                filled += got
            }
        }
        // Only cache complete blocks so transient short reads never poison the LRU cache.
        if (!released && filled == expected) {
            synchronized(this) { if (!released) lru[blockIdx] = buf }
            return buf
        }
        return if (filled == 0) EMPTY else buf.copyOf(filled)
    }

    @Synchronized
    fun clear() {
        released = true
        lru.clear()
    }

    companion object {
        const val DEFAULT_BLOCK_SIZE = 128 * 1024
        const val DEFAULT_MAX_BLOCKS = 16
        private val EMPTY = ByteArray(0)
    }
}
