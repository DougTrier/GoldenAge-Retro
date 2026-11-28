/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import java.util.Collections
import java.util.UUID

/** Continuation of one exact terminal record, not selection or provider execution authority. */
class ScrapeRetryCursor internal constructor(internal val expected: ScrapeRunRecord, internal val after: UUID)

/** At most48 current original candidates; an empty page can still have a continuation. */
class ScrapeRetryPage internal constructor(games: List<LibraryGamePreview>, val next: ScrapeRetryCursor?) {
    val games: List<LibraryGamePreview> = Collections.unmodifiableList(games.toList())
}

/** Read-only original-scope enumeration inside the existing store's transaction. */
internal object ScrapeRetryPages {
    private const val PAGE_SIZE = 48
    private val excluded = setOf(ScrapeRunDisposition.SAVED, ScrapeRunDisposition.NOT_FOUND,
        ScrapeRunDisposition.SKIPPED)

    suspend fun read(db: PooledConnection, meta: StoreMeta, expected: ScrapeRunRecord,
        cursor: ScrapeRetryCursor?): ScrapeRetryPage {
        val id = expected.plan.identity
        check(ScrapeRunValues.current(meta, id))
        check(expected.state in setOf(ScrapeRunState.CANCELLED, ScrapeRunState.COMPLETE))
        val current = checkNotNull(ScrapeRunRows.read(db, id.jobId))
        check(ScrapeRunValues.same(current, expected))
        check(ScrapeRunRows.matches(LibraryCaptureRows.captured(db, id.captureId), expected.plan) &&
            LibraryCaptureRows.permitsForwardTargets(db, id.captureId))
        if (cursor != null) {
            check(ScrapeRunValues.same(cursor.expected, expected))
            checkNotNull(LibraryCaptureRows.target(db, id.captureId, cursor.after))
        }
        val originals = LibraryCaptureRows.batch(db, id.captureId, cursor?.after, PAGE_SIZE + 1)
        val games = originals.take(PAGE_SIZE).mapNotNull { target -> candidate(db, meta, id.jobId, target) }
        val next = if (originals.size > PAGE_SIZE) ScrapeRetryCursor(expected, originals[PAGE_SIZE - 1].gameId)
            else null
        return ScrapeRetryPage(games, next)
    }

    private suspend fun candidate(db: PooledConnection, meta: StoreMeta, job: UUID,
        target: LibraryCapturedTarget): LibraryGamePreview? {
        val item = ScrapeRunItemSql.read(db, job, target.gameId)?.item
        if (item != null) check(item.identityLinkRevision == target.identityLinkRevision)
        if (item?.disposition in excluded) return null
        // A changed candidate refuses the whole page; never silently drop it or follow its replacement.
        return checkNotNull(LibraryCapturedPreviews.one(db, meta, target))
    }
}
