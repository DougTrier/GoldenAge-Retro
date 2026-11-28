/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import com.goldenageretro.persistence.LibraryBulkCapture
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryCapturedPreview
import com.goldenageretro.persistence.LibraryCaptureCursor
import com.goldenageretro.persistence.LibraryCaptureUse
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.persistence.ScrapeRunItem
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A null item ends the complete input; a present item with no preview counts an ineligible original. */
internal interface BatchScrapeInput {
    val total: Int
    suspend fun prepare(): Boolean = true
    fun close() = Unit
    suspend fun next(): Item?
    /** A fresh explicit Start seals targets before any provider request; inspection alone cannot call this. */
    suspend fun seal(context: Context, provider: ScrapeRunProvider): LibraryCapturedSnapshot? = null
    data class Item(val game: LibraryGamePreview?, val checkpoint: ScrapeRunItem? = null,
        val allowance: ScrapeRequestBudget.Ticket? = null)
}

/** Existing platform/legacy callers keep their explicitly offered list. */
internal class ListScrapeInput(games: List<LibraryGamePreview>) : BatchScrapeInput {
    private val games = games.toList()
    private val index = AtomicInteger()
    override val total: Int get() = games.size
    override suspend fun next(): BatchScrapeInput.Item? = games.getOrNull(index.getAndIncrement())?.let { BatchScrapeInput.Item(it) }
    override suspend fun seal(context: Context, provider: ScrapeRunProvider): LibraryCapturedSnapshot? =
        ScrapeInputSeal.list(context, games, provider)
}

/** One sealed selection, one48-row buffer, shared by all scraper workers. Reads cannot resume any action. */
internal class CapturedScrapeInput(private val reader: LibraryBulkCapture, private val captured: LibraryCapturedSnapshot) : BatchScrapeInput {
    override suspend fun seal(context: Context, provider: ScrapeRunProvider): LibraryCapturedSnapshot = captured
    override val total: Int = Math.toIntExact(captured.expectedCount)
    private val lock = Mutex()
    private var page: List<LibraryCapturedPreview> = emptyList()
    private var offset = 0
    private var cursor: LibraryCaptureCursor? = null
    private var loaded = false
    private var claimed = 0
    private var use: LibraryCaptureUse? = null

    override suspend fun prepare(): Boolean {
        check(use == null)
        use = reader.use(captured)
        return use != null
    }

    override fun close() { use?.close(); use = null }

    override suspend fun next(): BatchScrapeInput.Item? = lock.withLock {
        check(use != null)
        if (offset == page.size) {
            if (loaded && cursor == null) { check(claimed == total); return@withLock null }
            val read = reader.previews(captured,cursor)
            check(read.snapshot == captured && read.games.size <= 48)
            page = read.games; offset = 0; cursor = read.next; loaded = true
            if (page.isEmpty()) { check(cursor == null && claimed == total); return@withLock null }
        }
        check(claimed < total)
        claimed++
        BatchScrapeInput.Item(page[offset++].preview)
    }
}
