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

import java.security.MessageDigest

/** Selected-only preparation; never stages a file or authorizes a route from cached UI state. */
object PickedUpload {
    sealed class Result {
        class Hashed(val sha256: ByteArray) : Result()
        class Refused(val reason: String) : Result()
    }

    fun hash(source: FileAreas.Source, expectedSize: Long, freshSize: () -> Long, isCurrent: () -> Boolean): Result =
        hash(source, expectedSize, freshSize, isCurrent, SessionProtocol.RELAY_FILE_LIMIT)

    fun hash(source: FileAreas.Source, expectedSize: Long, freshSize: () -> Long, isCurrent: () -> Boolean, maximum: Long): Result {
        require(maximum in 1L..com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES)
        if (expectedSize < 0) return Result.Refused("unknown-size")
        if (expectedSize > maximum) return Result.Refused("relay-too-large")
        fun guard(): String? {
            if (!isCurrent()) return "call-changed"
            val actual = try { freshSize() } catch (_: Exception) { return "unreadable" }
            if (actual < 0) return "unreadable"
            return if (actual != expectedSize) "source-changed" else null
        }
        guard()?.let { return Result.Refused(it) }
        val digest = MessageDigest.getInstance("SHA-256")
        // Public large files must not make thousands of actor/provider round trips per MiB.
        // The classic path retains its original read bound; each public block retains both fresh guards.
        val buffer = ByteArray(if (maximum > SessionProtocol.RELAY_FILE_LIMIT) 1024 * 1024 else 8 * 1024)
        var offset = 0L
        while (offset < expectedSize) {
            guard()?.let { return Result.Refused(it) }
            val requested = minOf(buffer.size.toLong(), expectedSize-offset).toInt()
            val count = try { source.read(offset, buffer, requested) } catch (_: Exception) { return Result.Refused("unreadable") }
            if (count !in 1..requested) return Result.Refused("unreadable")
            guard()?.let { return Result.Refused(it) }
            digest.update(buffer, 0, count)
            offset += count
        }
        guard()?.let { return Result.Refused(it) }
        return Result.Hashed(digest.digest())
    }

    /** Constant metadata and bounded delegated reads: no source-size access or whole-file cache. */
    fun bounded(source: FileAreas.Source, size: Long, maximum: Long = SessionProtocol.RELAY_FILE_LIMIT): FileAreas.Source {
        require(maximum in 1L..com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES)
        require(size in 0L..maximum)
        val expected = size
        return object : FileAreas.Source {
            override val size: Long get() = expected
            override fun read(offset: Long, into: ByteArray, length: Int): Int {
                if (offset < 0 || offset >= expected || length <= 0 || length > into.size || length.toLong() > expected-offset) return -1
                val count = source.read(offset, into, length)
                return if (count in 1..length) count else -1
            }
        }
    }
}
