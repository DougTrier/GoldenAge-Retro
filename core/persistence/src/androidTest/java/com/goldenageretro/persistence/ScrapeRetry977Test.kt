/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real disposable store, original captures and receipts; no network or worker execution. */
@RunWith(AndroidJUnit4::class)
class ScrapeRetry977Test {
    @Test fun mixedOutcomesKeepOnlyFailedPendingAndUnclaimedOriginals977() = runBlocking {
        withScrape970(5) { b, capture, jobs, initial ->
            var current = initial
            for (outcome in listOf(ScrapeRunDisposition.SAVED, ScrapeRunDisposition.NOT_FOUND,
                ScrapeRunDisposition.SKIPPED, ScrapeRunDisposition.FAILED)) {
                current = settle(jobs, current, outcome)
            }
            val pending = jobs.claim(current, UUID.randomUUID()) as ScrapeRunRead.Claimed
            val ended = record(jobs.cancel(UUID.randomUUID(), pending.record))
            val revision = b.store.snapshot().revision
            val page = jobs.retryPage(ended)
            val originals = b.targets(capture)
            assertEquals(originals.drop(3).map { it.gameId }, page.games.map { it.gameId })
            assertEquals(originals.drop(3).map { it.identityLinkRevision }, page.games.map { it.identityLinkRevision })
            assertEquals(null, page.next)
            assertEquals(listOf(pending.item.pending), ended.pending)
            assertEquals(ScrapeRunCounts(1, 1, 1, 1, 3), ended.counts)
            assertTrue(runCatching { (page.games as MutableList<LibraryGamePreview>).clear() }.isFailure)
            unchanged(b, jobs, ended, revision)
        }
    }

    @Test fun emptyCandidatePageStillContinuesToUnclaimedOriginals977() = runBlocking {
        withScrape970(49) { b, capture, jobs, initial ->
            var current = initial
            repeat(48) { current = settle(jobs, current, ScrapeRunDisposition.SAVED) }
            val ended = record(jobs.cancel(UUID.randomUUID(), current))
            val revision = b.store.snapshot().revision
            val first = jobs.retryPage(ended)
            assertTrue(first.games.isEmpty())
            assertNotNull(first.next)
            val last = jobs.retryPage(ended, first.next)
            assertEquals(b.targets(capture).drop(48).map { it.gameId }, last.games.map { it.gameId })
            assertEquals(2, last.games.size)
            assertEquals(null, last.next)
            unchanged(b, jobs, ended, revision)
        }
    }

    @Test fun nonterminalStaleAndForeignContinuationsRefuse977() = runBlocking {
        withScrape970(1) { b, capture, jobs, initial ->
            assertTrue(runCatching { jobs.retryPage(initial) }.isFailure)
            val ended = record(jobs.cancel(UUID.randomUUID(), initial))
            val other = record(jobs.start(initial.plan.copy(identity = initial.plan.identity.copy(
                jobId = UUID.randomUUID()))))
            val foreign = record(jobs.cancel(UUID.randomUUID(), other))
            val revision = b.store.snapshot().revision
            assertTrue(runCatching { jobs.retryPage(initial) }.isFailure)
            assertTrue(runCatching { jobs.retryPage(ended,
                ScrapeRetryCursor(foreign, b.targets(capture).first().gameId)) }.isFailure)
            assertEquals(2, jobs.retryPage(ended).games.size)
            unchanged(b, jobs, ended, revision)
        }
    }

    @Test fun relinkedOriginalRefusesWholePageInsteadOfDroppingOrFollowing977() = runBlocking {
        withScrape970(1) { b, capture, jobs, initial ->
            val ended = record(jobs.cancel(UUID.randomUUID(), initial))
            val target = b.targets(capture).last()
            b.store.assetTransaction {
                usePrepared("UPDATE game_identity SET linkRevision=linkRevision+1 WHERE gameId=?") {
                    it.bindText(1, target.gameId.toString()); it.step()
                }
            }
            val revision = b.store.snapshot().revision
            assertTrue(runCatching { jobs.retryPage(ended) }.isFailure)
            unchanged(b, jobs, ended, revision)
        }
    }

    private suspend fun settle(jobs: LibraryScrapeRuns, before: ScrapeRunRecord,
        outcome: ScrapeRunDisposition): ScrapeRunRecord {
        val claim = jobs.claim(before, UUID.randomUUID()) as ScrapeRunRead.Claimed
        return record(jobs.finish(ScrapeRunCompletion(UUID.randomUUID(), claim.record.plan.identity,
            claim.item.pending, outcome, if (outcome == ScrapeRunDisposition.SKIPPED) 0 else 1)))
    }

    private fun record(read: ScrapeRunRead): ScrapeRunRecord = (read as ScrapeRunRead.Recorded).record

    private suspend fun unchanged(b: LibraryBulkFixture, jobs: LibraryScrapeRuns,
        expected: ScrapeRunRecord, revision: Long) {
        assertEquals(revision, b.store.snapshot().revision)
        assertArrayEquals(ScrapeRunCodec.encode(expected),
            ScrapeRunCodec.encode(record(jobs.inspect(expected.plan.identity.jobId))))
    }
}
