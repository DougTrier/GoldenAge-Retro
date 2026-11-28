/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.SteamExportFixture.bytes
import com.goldenageretro.persistence.SteamExportFixture.discovered
import com.goldenageretro.persistence.SteamExportFixture.refused
import com.goldenageretro.persistence.SteamExportFixture.row
import com.goldenageretro.persistence.SteamExportFixture.source
import com.goldenageretro.persistence.providers.SteamMarker
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Stamp, profile, grant and live-source fences plus Busy/Closed/cancel/Error ownership of one discovery owner. */
@RunWith(AndroidJUnit4::class)
class SteamExportOwnershipTest {
    private val marker = SteamMarker(10, "A")

    private fun plain(): SteamHarness = SteamHarness.of(listOf(row("doc-a", "A.steam")), mapOf("doc-a" to "10"))

    @Test fun otherProfileRefusesBeforeQuery() = runBlocking<Unit> {
        val harness = SteamHarness(SteamQuery { SteamListing(listOf(row("doc-a", "A.steam"))) },
            SteamDocuments.of(mapOf("doc-a" to "10")), serial = { SteamExportFixture.SERIAL + 1 })
        assertEquals("other profile refuses before query",
            refused(SteamExportRefusal.ProfileMismatch), harness.discover())
        assertTrue(harness.query.queried.isEmpty())
    }

    @Test fun missingGrantRefusesBeforeQuery() = runBlocking<Unit> {
        val harness = SteamHarness(SteamQuery { SteamListing(listOf(row("doc-a", "A.steam"))) },
            SteamDocuments.of(mapOf("doc-a" to "10")), SteamGrants(granted = false))
        assertEquals("missing grant refuses before query",
            refused(SteamExportRefusal.GrantMissing), harness.discover())
        assertTrue(harness.query.queried.isEmpty())
        assertEquals("grant checked on the exact selected tree", listOf(SteamExportFixture.tree),
            harness.grants.checked)
    }

    @Test fun grantRevokedDuringReadNeverCompletes() = runBlocking<Unit> {
        val grants = SteamGrants()
        val stream = SteamStream(bytes("10"), onRead = { grants.granted = false })
        val harness = SteamHarness(SteamQuery { SteamListing(listOf(row("doc-a", "A.steam"))) },
            SteamDocuments { stream }, grants)
        assertEquals("grant revoked mid-read never completes",
            refused(SteamExportRefusal.GrantMissing), harness.discover())
        assertNull(harness.owner.retained())
        assertTrue(stream.closed)
    }

    @Test fun sourceChangeAtEveryFenceRefuses() = runBlocking<Unit> {
        var calls = 0
        plain().discover { calls++; source() }
        assertEquals("six live-source fences per one-marker attempt", 6, calls)
        for (changeAt in 0 until 6) {
            var seen = 0
            val harness = plain()
            val outcome = harness.discover { if (seen++ < changeAt) source() else source(revision = 2L) }
            assertEquals("source change at fence $changeAt refuses", refused(SteamExportRefusal.SourceChanged), outcome)
            assertTrue(harness.documents.returned.all { (it as SteamStream).closed })
            assertNull(harness.owner.retained())
        }
        assertEquals("removed source refuses", refused(SteamExportRefusal.SourceChanged), plain().discover { null })
        assertEquals("another provider instance is another source", refused(SteamExportRefusal.SourceChanged),
            plain().discover { source().copy(providerInstance = UUID(1L, 1L)) })
    }

    @Test fun callerCancellationBeforeAdmissionPropagatesWithoutQuery() {
        val harness = plain()
        val failure = runCatching {
            runBlocking {
                coroutineContext.cancel()
                harness.discover()
            }
        }.exceptionOrNull()
        assertTrue("caller cancellation before admission propagates", failure is CancellationException)
        assertTrue(harness.query.queried.isEmpty())
        assertEquals("owner released after caller cancellation", discovered(marker), runBlocking { harness.discover() })
    }

    @Test fun callerCancellationDuringReadPropagatesAndCloses() {
        var result: Result<SteamExportOutcome>? = null
        lateinit var stream: SteamStream
        runCatching {
            runBlocking {
                val job = coroutineContext.job
                stream = SteamStream(bytes("10"), onRead = { job.cancel() })
                val harness = SteamExportFixture.single { stream }
                result = runCatching { harness.discover() }
            }
        }
        assertTrue("caller cancellation during read propagates", result?.exceptionOrNull() is CancellationException)
        assertTrue("cancelled read stream is closed", stream.closed)
    }

    @Test fun ownerCancelDuringReadIsCancelledAndCloses() = runBlocking<Unit> {
        lateinit var harness: SteamHarness
        val stream = SteamStream(bytes("10"), onRead = { harness.owner.cancel() })
        harness = SteamExportFixture.single { stream }
        assertEquals("owner cancel during read is Cancelled", SteamExportOutcome.Cancelled, harness.discover())
        assertTrue("owner-cancelled stream is closed", stream.closed)
        assertNull(harness.owner.retained())
    }

    @Test fun explicitCloseWinsOverLateCallbacks() = runBlocking<Unit> {
        lateinit var late: SteamHarness
        var calls = 0
        late = plain()
        val outcome = late.discover {
            if (++calls == 6) late.owner.close()
            source()
        }
        assertEquals("explicit close wins over a late source callback", SteamExportOutcome.Closed, outcome)
        assertEquals("closed owner stays closed", SteamExportOutcome.Closed, late.discover())
        assertNull(late.owner.retained())
        lateinit var listingOwner: SteamHarness
        val listing = SteamListing(listOf(row("doc-a", "A.steam")))
        listingOwner = SteamHarness(SteamQuery {
            listingOwner.owner.close()
            listing
        }, SteamDocuments.of(mapOf("doc-a" to "10")))
        assertEquals("close during listing is Closed", SteamExportOutcome.Closed, listingOwner.discover())
        assertTrue("listing cursor closed after close", listing.closed)
        assertTrue(listingOwner.documents.opened.isEmpty())
    }

    @Test fun concurrentAttemptIsBusyAndFailureReleasesOwnership() = runBlocking<Unit> {
        lateinit var harness: SteamHarness
        var nested: SteamExportOutcome? = null
        harness = plain()
        val first = harness.discover {
            if (nested == null) nested = harness.discover()
            source()
        }
        assertEquals("concurrent attempt is Busy", SteamExportOutcome.Busy, nested)
        assertEquals(discovered(marker), first)
        var failNext = true
        val failing = SteamHarness(SteamQuery {
            if (failNext) {
                failNext = false
                error("fixture provider failure")
            }
            SteamListing(emptyList())
        }, SteamDocuments.of(emptyMap()))
        assertEquals(refused(SteamExportRefusal.ProviderFailure), failing.discover())
        assertEquals("failure releases ownership", discovered(), failing.discover())
    }

    @Test fun errorIdentityPropagatesAndReleasesOwnership() = runBlocking<Unit> {
        val failure = AssertionError("fixture provider error")
        var throwNext = true
        val harness = SteamHarness(SteamQuery {
            if (throwNext) {
                throwNext = false
                throw failure
            }
            SteamListing(emptyList())
        }, SteamDocuments.of(emptyMap()))
        assertSame("Error identity propagates", failure, runCatching { harness.discover() }.exceptionOrNull())
        assertEquals("Error releases ownership", discovered(), harness.discover())
    }

    @Test fun retainedObservationIsClearedByCancelAndClose() = runBlocking<Unit> {
        val harness = plain()
        val first = harness.discover()
        assertEquals("completed observation is retained", first, harness.owner.retained())
        harness.owner.cancel()
        assertNull("cancel clears the retained observation", harness.owner.retained())
        assertEquals("owner usable after cancel", first, harness.discover())
        harness.owner.close()
        assertNull("close clears the retained observation", harness.owner.retained())
        assertEquals(SteamExportOutcome.Closed, harness.discover())
    }

    @Test fun cancellationIntentWinsBeforeSignalDispatch() {
        val dispatchEntered = CountDownLatch(1)
        val releaseDispatch = CountDownLatch(1)
        val harness = SteamHarness(SteamQuery { SteamListing(listOf(row("doc-a", "A.steam"))) },
            SteamDocuments.of(mapOf("doc-a" to "10")), dispatchCancel = { signal ->
                dispatchEntered.countDown()
                releaseDispatch.await()
                signal.cancel()
            })
        val canceller = Thread { harness.owner.cancel() }
        var calls = 0
        var intentReachedDispatch = false
        var signalCanceledBeforePublication = true
        val outcome = try {
            runBlocking {
                harness.discover {
                    if (++calls == 6) {
                        canceller.start()
                        intentReachedDispatch = dispatchEntered.await(30, TimeUnit.SECONDS)
                        signalCanceledBeforePublication = harness.query.signals.single().isCanceled
                    }
                    source()
                }
            }
        } finally {
            releaseDispatch.countDown()
            canceller.join(30_000)
        }
        assertTrue("cancel reached its blocked dispatch during the attempt", intentReachedDispatch)
        assertFalse("the signal was not dispatched before publication", signalCanceledBeforePublication)
        assertEquals("no publication after cancellation intent", SteamExportOutcome.Cancelled, outcome)
        assertNull("no retained result after cancellation intent", harness.owner.retained())
        assertFalse("the cancelling thread finished", canceller.isAlive)
    }

    @Test fun throwingCancelListenerCannotStrandOwnership() = runBlocking<Unit> {
        val listenerFailure = IllegalStateException("fixture cancel listener")
        var install = true
        lateinit var query: SteamQuery
        query = SteamQuery {
            if (install) {
                install = false
                query.signals.last().setOnCancelListener { throw listenerFailure }
            }
            SteamListing(emptyList())
        }
        val harness = SteamHarness(query, SteamDocuments.of(emptyMap()))
        val caught = runCatching { harness.discover() }.exceptionOrNull()
        assertSame("cleanup listener failure propagates", listenerFailure, caught)
        val retainedAfterFailure = harness.owner.retained()
        assertEquals("a throwing cancel listener cannot strand Busy", discovered(), harness.discover())
        assertNull("a failed cleanup retains no observation", retainedAfterFailure)
    }

    @Test fun primaryErrorKeepsIdentityWithCleanupFailureSuppressed() = runBlocking<Unit> {
        val primary = AssertionError("fixture provider error")
        val secondary = IllegalStateException("fixture cancel listener")
        var fail = true
        lateinit var query: SteamQuery
        query = SteamQuery {
            if (fail) {
                fail = false
                query.signals.last().setOnCancelListener { throw secondary }
                throw primary
            }
            SteamListing(emptyList())
        }
        val harness = SteamHarness(query, SteamDocuments.of(emptyMap()))
        assertSame("primary Error keeps its identity", primary, runCatching { harness.discover() }.exceptionOrNull())
        assertTrue("cleanup failure is suppressed onto the primary", primary.suppressed.any { it === secondary })
        assertEquals("ownership released after primary and cleanup failures", discovered(), harness.discover())
    }

    @Test fun invalidStampsCannotBeConstructed() {
        val base = "content://fixture.steam.exports"
        assertTrue("tree with a query is rejected", rejects { source(treeUri = Uri.parse("$base/tree/exports?x=1")) })
        val others = listOf("$base/tree/exports#f", "$base/document/exports", "file:///tree/exports",
            "$base/tree/exports/document/x", "content:///tree/exports", "$base/tree/%20",
            "content://${"a".repeat(513)}/tree/exports", "$base/tree/${"t".repeat(4_097)}")
        for (uri in others) assertTrue("invalid tree is rejected: $uri", rejects { source(treeUri = Uri.parse(uri)) })
        assertTrue("negative serial is rejected", rejects { source(serial = -1L) })
        assertTrue("zero observation revision is rejected", rejects { source(revision = 0L) })
        assertTrue(runCatching { source(treeUri = Uri.parse("$base/tree/${"t".repeat(4_096)}")) }.isSuccess)
    }

    private fun rejects(block: () -> Unit): Boolean = runCatching(block).exceptionOrNull() is IllegalArgumentException
}
