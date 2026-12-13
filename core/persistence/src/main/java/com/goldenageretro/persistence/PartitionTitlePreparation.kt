/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** ICU results for a single publication. Only an exact live label and the original collation can reuse one. */
internal class PartitionTitlePreparation private constructor(
    private val source: LibraryBrowseTitles,
    private val entries: Map<String, LibraryBrowseTitles.Title>,
) {
    fun lookup(titles: LibraryBrowseTitles, raw: String?): LibraryBrowseTitles.Title? =
        if (titles === source && raw != null) entries[raw] else null

    companion object {
        private const val MAX_ENTRIES = 8_192
        private const val MAX_PAYLOAD = 4 * 1_024 * 1_024
        private const val MAX_RAW_CHARS = 8_192

        suspend fun prepare(
            titles: LibraryBrowseTitles,
            names: Sequence<String?>,
            isStopped: () -> Boolean,
        ): PartitionTitlePreparation {
            val caller = currentCoroutineContext()
            val entries = HashMap<String, LibraryBrowseTitles.Title>()
            var remaining = MAX_PAYLOAD
            for (raw in names) {
                caller.ensureActive()
                if (isStopped()) break
                if (raw == null || raw.length > MAX_RAW_CHARS || raw in entries) continue
                val title = try {
                    titles.source(PartitionedBrowseSqlPublisher.boundUtf8Title(raw))
                } catch (_: LibraryBrowseTitles.LimitReached) {
                    // Only a row actually selected by the writer can fail the publication.
                    continue
                }
                // Count UTF-16 payloads conservatively even when the raw and displayed strings are shared.
                val chars = raw.length + title.display.orEmpty().length + title.normalized.orEmpty().length +
                    title.origin.length + title.alphaGroup.orEmpty().length
                val bytes = chars * 2 + (title.sortKey?.size ?: 0)
                if (bytes > remaining) break
                remaining -= bytes
                entries[raw] = title
                if (entries.size == MAX_ENTRIES) break
            }
            return PartitionTitlePreparation(titles, entries)
        }
    }
}
