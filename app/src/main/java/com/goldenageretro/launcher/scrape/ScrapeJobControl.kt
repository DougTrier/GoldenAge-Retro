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
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunRecord
import java.util.UUID

/** Explicit foreground controls only; inspecting history never calls these methods. */
internal object ScrapeJobControl {
    fun active(id: UUID): Boolean = BatchScrape.owns(id) || FreeArtBatch.owns(id)

    suspend fun resume(context: Context, record: ScrapeRunRecord, label: String): Boolean =
        when (record.plan.options.provider) {
            ScrapeRunProvider.FREE_ART -> FreeArtBatch.resume(context, record.plan.identity.jobId)
            ScrapeRunProvider.SCREEN_SCRAPER -> ScraperLogin(context).artworkAccount() != null &&
                BatchScrape.resume(context, record.plan.identity.jobId, label)
        }

    suspend fun pause(id: UUID) {
        BatchScrape.pauseAndJoin(id)
        FreeArtBatch.pauseAndJoin(id)
    }

    suspend fun cancel(context: Context, expected: ScrapeRunRecord): ScrapeRunRead {
        val id = expected.plan.identity.jobId
        pause(id)
        val journal = LibraryScrapeRuns.open(context)
        val current = journal.inspect(id)
        val record = (current as? ScrapeRunRead.Recorded)?.record
        return when {
            record == null -> current
            record.plan != expected.plan -> ScrapeRunRead.Changed
            record.state in setOf(com.goldenageretro.persistence.ScrapeRunState.COMPLETE,
                com.goldenageretro.persistence.ScrapeRunState.CANCELLED) -> current
            else -> {
                val operation = UUID.randomUUID()
                val answer = journal.cancel(operation, record)
                if (answer is ScrapeRunRead.Unknown) journal.resolveCancel(operation, record) else answer
            }
        }
    }

    suspend fun forget(context: Context, expected: ScrapeRunRecord): ScrapeRunRead {
        if (active(expected.plan.identity.jobId)) return ScrapeRunRead.Changed
        val operation = UUID.randomUUID()
        val journal = LibraryScrapeRuns.open(context)
        val answer = journal.forget(operation, expected)
        return if (answer is ScrapeRunRead.Unknown) journal.resolveForget(operation, expected) else answer
    }
}
