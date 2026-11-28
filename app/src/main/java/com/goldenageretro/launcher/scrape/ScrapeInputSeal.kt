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
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBulkCapture
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryCaptureResult
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibrarySelectionAction
import com.goldenageretro.persistence.LibrarySelectionCommand
import com.goldenageretro.persistence.LibrarySelectionResult
import com.goldenageretro.persistence.LibrarySelections
import com.goldenageretro.persistence.LibrarySelectionSnapshot
import com.goldenageretro.persistence.LibrarySelectionContext
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRetryCursor
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.persistence.ScrapeRunRecord
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Admits only the copied explicit list, through existing draft/capture commands; no AllMatches substitution. */
internal object ScrapeInputSeal {
    private val admission = Mutex()

    /** Display grouping only, never deletion authority; recognize each stored specification's original recipe. */
    fun provider(context: LibrarySelectionContext): ScrapeRunProvider? = ScrapeRunProvider.entries.firstOrNull {
        context.id == ownerId(it, context.specification)
    }

    private fun ownerId(provider: ScrapeRunProvider, specification: String): UUID {
        val name = "GAR/scrape-input/1/${provider.name}/$specification"
        return UUID.nameUUIDFromBytes(name.toByteArray(Charsets.UTF_8))
    }

    suspend fun list(context: Context, games: List<LibraryGamePreview>, provider: ScrapeRunProvider):
        LibraryCapturedSnapshot? =
        admission.withLock {
            require(games.size.toLong() <= LibraryBulkCapture.MAX_TARGETS &&
                games.map { it.gameId }.distinct().size == games.size)
            create(context, provider, games.size.toLong()) { selections, initial -> select(selections, initial, games) }
        }

    /** Streams only977's original unfinished candidates into the existing Selected capture authority. */
    suspend fun retry(context: Context, journal: LibraryScrapeRuns, record: ScrapeRunRecord):
        LibraryCapturedSnapshot? = admission.withLock {
            create(context, record.plan.options.provider, ScrapeRetryControl.remaining(record)) { selections, initial ->
                var draft = edit(selections, initial, LibrarySelectionAction.Clear) ?: return@create null
                var cursor: ScrapeRetryCursor? = null
                do {
                    val page = journal.retryPage(record, cursor)
                    for (game in page.games) {
                        draft = edit(selections, draft, LibrarySelectionAction.Select, game) ?: return@create null
                    }
                    cursor = page.next
                } while (cursor != null)
                draft
            }
        }

    private suspend fun create(context: Context, provider: ScrapeRunProvider, count: Long,
        fill: suspend (LibrarySelections, LibrarySelectionSnapshot) -> LibrarySelectionSnapshot?):
        LibraryCapturedSnapshot? = run {
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            Locale.getDefault().toLanguageTag(), LibraryGameQuery.Order.Title)
        val owner = query.context(ownerId(provider, query.specification))
        val shelf = LibraryShelf.open(context)
        val selections = shelf.selections()
        val draft = fill(selections, selections.read(owner)) ?: return@run null
        check(draft.selectedCount == count)
        val shown = LibrarySearchInput.platforms(context) as? LibraryPlatformRead.Ready ?: return@run null
        val command = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected,
            shown, draft.selectedCount)
        val captures = shelf.bulkCapture()
        val created = captures.capture(command)
        val known = if (created is LibraryCaptureResult.Unknown) captures.resolve(command) else created
        (known as? LibraryCaptureResult.Recorded)?.snapshot
    }

    private suspend fun select(selections: LibrarySelections, initial: LibrarySelectionSnapshot,
        games: List<LibraryGamePreview>): LibrarySelectionSnapshot? = run {
        var draft = edit(selections, initial, LibrarySelectionAction.Clear) ?: return@run null
        for (game in games) {
            draft = edit(selections, draft, LibrarySelectionAction.Select, game) ?: return@run null
        }
        draft
    }

    private suspend fun edit(selections: LibrarySelections, draft: LibrarySelectionSnapshot,
        action: LibrarySelectionAction, game: LibraryGamePreview? = null): LibrarySelectionSnapshot? {
        val command = LibrarySelectionCommand(UUID.randomUUID(), draft, action,
            game?.gameId, game?.identityLinkRevision)
        val written = selections.edit(command)
        val known = if (written is LibrarySelectionResult.Unknown) selections.resolve(command) else written
        return (known as? LibrarySelectionResult.Durable)?.snapshot
    }

}
