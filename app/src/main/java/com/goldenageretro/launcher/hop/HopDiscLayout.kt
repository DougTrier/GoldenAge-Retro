/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import java.io.DataInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

/** Reconstruct a conventional single-session audio CD from separate gap-preserving tracks.
 * Only a comparison with a published TOC can substantiate this assumption. Never infer a pressing.
 */
internal object HopDiscLayout {
    fun frames(stream: InputStream): Int? {
        val header = ByteArray(42)
        DataInputStream(stream).readFully(header)
        if (String(header, 0, 4, Charsets.US_ASCII) != "fLaC" || (header[4].toInt() and 127) != 0 ||
            header[5].toInt() != 0 || header[6].toInt() != 0 || header[7].toInt() != 34) return null
        var bits = 0L
        for (i in 18..25) bits = (bits shl 8) or (header[i].toLong() and 255L)
        if ((bits ushr 44) != 44100L || ((bits ushr 41) and 7) != 1L || ((bits ushr 36) and 31) != 15L) return null
        val samples = bits and 0xfffffffffL
        if (samples == 0L || samples % 588L != 0L) return null
        return (samples / 588L).toInt()
    }

    /** Return indexes into the immutable album snapshot. Require consecutive, unambiguous numbering. */
    fun order(positions: List<Pair<Int, Int>>, expectedDiscs: Int, sizes: List<Int>): List<List<Int>>? {
        if (positions.isEmpty() || positions.size > 200) return null
        val discs = positions.indices.groupBy { positions[it].first }.toSortedMap()
        if (expectedDiscs > 0 && discs.size != expectedDiscs) return null
        if (discs.keys.toList() != (1..discs.size).toList()) return null
        if (sizes.isNotEmpty() && discs.values.map { it.size } != sizes) return null
        return discs.values.map { indexes ->
            if (indexes.size !in 1..99) return null
            val sorted = indexes.sortedBy { positions[it].second }
            if (sorted.withIndex().any { (i, index) -> positions[index].second != i + 1 }) return null
            sorted
        }
    }

    // MusicBrainz Disc ID Calculation. SHA-1 is the catalog's identifier format, never a security check.
    fun discId(lengths: List<Int>): String? {
        if (lengths.size !in 1..99 || lengths.any { it !in 1..450000 } || lengths.sum() > 450000) return null
        fun Int.hex(width: Int) = toString(16).uppercase(Locale.ROOT).padStart(width, '0')
        val toc = buildString {
            append("01")
            append(lengths.size.hex(2))
            append((150 + lengths.sum()).hex(8))
            var start = 150
            for (frames in lengths) {
                append(start.hex(8))
                start += frames
            }
            repeat(99 - lengths.size) { append("00000000") }
        }
        val digest = MessageDigest.getInstance("SHA-1").digest(toc.toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(digest).replace('+', '.').replace('/', '_').replace('=', '-')
    }

    fun compare(ids: List<String>, published: List<Set<String>>): String = when {
        ids.isEmpty() || ids.size != published.size || published.any { it.isEmpty() } ->
            "MusicBrainz has no complete timing data for this edition."
        ids.indices.all { ids[it] in published[it] } ->
            "CD timing matches on all discs. Different pressings can share these timings."
        else -> "CD timing differs. Another edition or changed track gaps may explain it."
    }
}
