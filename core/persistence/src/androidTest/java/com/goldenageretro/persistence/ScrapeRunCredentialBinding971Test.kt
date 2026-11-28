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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic opaque credential comparison metadata, never a login or actual provider request. */
@RunWith(AndroidJUnit4::class)
class ScrapeRunCredentialBinding971Test {
    @Test fun boundOptionsSurviveReopenAndCannotRebindAJob971() = runBlocking {
        withScrape970(1) { b, capture, jobs, _ ->
            val binding = "f883944813fe8d6fcfed8132901b33a068d75007aefbc397767e3100cb1cc118"
            val options = ScrapeRunOptions(ScrapeRunProvider.SCREEN_SCRAPER, ScrapeRunRole.BOX.bit, false, 7, binding)
            val identity = ScrapeRunIdentity(UUID.randomUUID(), capture.generation,
                capture.operationId, capture.snapshotId, capture.epoch)
            val plan = ScrapeRunPlan(identity, capture.expectedCount, options)
            val initial = (jobs.start(plan) as ScrapeRunRead.Recorded).record
            val attempt = UUID.randomUUID()
            val claimed = jobs.claim(initial, attempt) as ScrapeRunRead.Claimed
            assertTrue(claimed.created)
            b.store.assetTransaction {
                usePrepared("SELECT length(payload) FROM library_scrape_job WHERE jobId=?") {
                    it.bindText(1, identity.jobId.toString()); assertTrue(it.step())
                    assertEquals(232L, it.getLong(0))
                }
            }
            b.store.close()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val reopened = DurableStore.open(context, b.f.name)
            try {
                val restored = reopened.libraryScrapeRuns()
                val read = (restored.inspect(identity.jobId) as ScrapeRunRead.Recorded).record
                assertEquals(options, read.plan.options)
                assertTrue(read.plan.options.matchesCredential(7, binding))
                assertFalse(read.plan.options.matchesCredential(7, "0".repeat(64)))
                assertFalse((restored.resolveClaim(initial, attempt) as ScrapeRunRead.Claimed).created)
                assertEquals(ScrapeRunRead.OperationIdReused,
                    restored.start(plan.copy(options = options.copy(credentialBinding = "0".repeat(64)))))
                val cancelled = (restored.cancel(UUID.randomUUID(), read) as ScrapeRunRead.Recorded).record
                val completed = restored.finish(ScrapeRunCompletion(UUID.randomUUID(), identity,
                    claimed.item.pending, ScrapeRunDisposition.SAVED, 2)) as ScrapeRunRead.Recorded
                assertEquals(ScrapeRunState.CANCELLED, cancelled.state)
                assertEquals(ScrapeRunState.CANCELLED, completed.record.state)
                assertEquals(options, completed.record.plan.options)
                assertEquals(1L, completed.record.counts.saved)
            } finally { reopened.close() }
        }
    }
}
