/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.SteamExportFixture.bytes
import com.goldenageretro.persistence.SteamExportFixture.discovered
import com.goldenageretro.persistence.SteamExportFixture.document
import com.goldenageretro.persistence.SteamExportFixture.loading
import com.goldenageretro.persistence.SteamExportFixture.notice
import com.goldenageretro.persistence.SteamExportFixture.refused
import com.goldenageretro.persistence.SteamExportFixture.row
import com.goldenageretro.persistence.providers.SteamMarker
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Listing, filtering, bounds, parser identity and stream ownership over synthetic SAF rows and finite streams. */
@RunWith(AndroidJUnit4::class)
class SteamExportDiscoveryTest {
    @Test fun exactTreeChildAndDocumentUrisWithoutGrantWrites() = runBlocking<Unit> {
        val harness = SteamHarness.of(listOf(row("doc-a", "Portal.steam")), mapOf("doc-a" to "400"))
        val outcome = harness.discover()
        assertEquals("query uses the exact selected tree children",
            listOf(SteamExportFixture.children), harness.query.queried)
        assertEquals(SafChildReader.projection().toList(), harness.query.projections.single())
        assertEquals("opens the exact tree document", listOf(document("doc-a")), harness.documents.uris)
        assertEquals("grant checked on the exact tree only, at admission and final",
            listOf(SteamExportFixture.tree, SteamExportFixture.tree), harness.grants.checked)
        assertEquals(discovered(SteamMarker(400, "Portal")), outcome)
        assertTrue("every opened stream is closed", harness.documents.returned.all { (it as SteamStream).closed })
        assertSame("one attempt signal reaches the query and the open",
            harness.query.signals.single(), harness.documents.signals.single())
    }

    @Test fun foreignNamesAreNeverOpened() = runBlocking<Unit> {
        val foreign = listOf("a.txt", "b.STEAM", "c.steam.bak", "d.steam~", "steam", "Steam Game")
        val rows = foreign.mapIndexed { index, name -> row("foreign-$index", name) } +
            listOf(row("doc-e", "Real.steam"))
        val payloads = foreign.indices.associate { "foreign-$it" to "9" } + mapOf("doc-e" to "730")
        val harness = SteamHarness.of(rows, payloads)
        val outcome = harness.discover()
        assertEquals("foreign files are never opened", listOf("doc-e"), harness.documents.opened)
        assertEquals(discovered(SteamMarker(730, "Real")), outcome)
    }

    @Test fun directorySteamNamesAreSkippedUnopened() = runBlocking<Unit> {
        val rows = listOf(
            row("doc-dir", "Folder.steam", mime = DocumentsContract.Document.MIME_TYPE_DIR),
            row("doc-real", "Real.steam"),
        )
        val harness = SteamHarness.of(rows, mapOf("doc-dir" to "20", "doc-real" to "10"))
        val outcome = harness.discover()
        assertEquals("directories are never opened", listOf("doc-real"), harness.documents.opened)
        assertEquals("a skipped directory leaves the ordinary marker", discovered(SteamMarker(10, "Real")), outcome)
    }

    @Test fun virtualRelevantDocumentsRefuseBeforeAnyOpen() = runBlocking<Unit> {
        val rows = listOf(
            row("doc-real", "Real.steam"),
            row("doc-virtual", "Cloud.steam", flags = DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT.toLong()),
        )
        val harness = SteamHarness.of(rows, mapOf("doc-virtual" to "30", "doc-real" to "10"))
        val outcome = harness.discover()
        assertEquals("a virtual relevant document refuses the whole attempt",
            refused(SteamExportRefusal.UnprovenDocument), outcome)
        assertTrue("nothing is opened when a virtual document refuses", harness.documents.opened.isEmpty())
        assertNull("a virtual refusal retains no partial set", harness.owner.retained())
    }

    @Test fun unprovenRelevantRowsRefuseBeforeAnyOpen() = runBlocking<Unit> {
        val unproven = listOf(row("doc-x", "X.steam", mime = null), row("doc-x", "X.steam", flags = null))
        for (candidate in unproven) {
            val harness = SteamHarness.of(listOf(candidate), mapOf("doc-x" to "10"))
            assertEquals("unproven relevant row refuses the attempt",
                refused(SteamExportRefusal.UnprovenDocument), harness.discover())
            assertTrue("unproven row is never opened", harness.documents.opened.isEmpty())
        }
    }

    @Test fun appIdIsIdentityThroughTheExistingParser() = runBlocking<Unit> {
        val rows = listOf(row("p1", "Portal.steam"), row("p2", "Portal (copy).steam"),
            row("d1", "Doom.steam"), row("d2", "Doom.steam"))
        val payloads = mapOf("p1" to "400", "p2" to "400", "d1" to "2280", "d2" to "379720")
        assertEquals("App ID is identity; equal titles with different IDs stay distinct",
            discovered(SteamMarker(400, "Portal"), SteamMarker(2280, "Doom"), SteamMarker(379720, "Doom")),
            SteamHarness.of(rows, payloads).discover())
    }

    @Test fun malformedRelevantMarkerRefusesTheWholeAttempt() = runBlocking<Unit> {
        val harness = SteamHarness.of(listOf(row("good", "Good.steam"), row("bad", "Bad.steam")),
            mapOf("good" to "10", "bad" to "12a"))
        assertEquals("malformed relevant marker refuses everything",
            refused(SteamExportRefusal.MalformedMarker), harness.discover())
        assertNull("a refused attempt retains nothing", harness.owner.retained())
    }

    @Test fun hostileNamesRefuseBeforeAnyOpen() = runBlocking<Unit> {
        for (name in listOf("x".repeat(507) + ".steam", "a\\b.steam", "  .steam", "a\u0007.steam")) {
            val harness = SteamHarness.of(listOf(row("doc-h", name)), mapOf("doc-h" to "10"))
            val outcome = harness.discover()
            assertTrue("hostile names refuse before any open", harness.documents.opened.isEmpty())
            assertEquals(refused(SteamExportRefusal.MalformedMarker), outcome)
        }
    }

    @Test fun duplicateDocumentIdRefusesBeforeAnyOpen() = runBlocking<Unit> {
        val harness = SteamHarness.of(listOf(row("doc-1", "A.steam"), row("doc-1", "B.steam")), mapOf("doc-1" to "10"))
        val outcome = harness.discover()
        assertTrue("duplicate document refuses before opening", harness.documents.opened.isEmpty())
        assertEquals(refused(SteamExportRefusal.DuplicateDocument), outcome)
    }

    @Test fun foreignAndCandidateSharingAnIdRefuseWithoutOpening() = runBlocking<Unit> {
        val harness = SteamHarness.of(listOf(row("doc-1", "notes.txt"), row("doc-1", "A.steam")),
            mapOf("doc-1" to "10"))
        assertEquals("foreign and candidate sharing an ID refuse",
            refused(SteamExportRefusal.DuplicateDocument), harness.discover())
        assertTrue(harness.documents.opened.isEmpty())
    }

    @Test fun twoForeignRowsSharingAnIdRefuseWithoutOpening() = runBlocking<Unit> {
        val rows = listOf(row("doc-2", "a.txt"), row("doc-2", "b.txt"), row("doc-3", "C.steam"))
        val harness = SteamHarness.of(rows, mapOf("doc-3" to "10"))
        assertEquals("two foreign rows sharing an ID refuse",
            refused(SteamExportRefusal.DuplicateDocument), harness.discover())
        assertTrue(harness.documents.opened.isEmpty())
    }

    @Test fun rowBoundAdmits4096AndRefuses4097WithoutPartialResult() = runBlocking<Unit> {
        fun rows(count: Int) = List(count - 1) { row("f-$it", "f-$it.txt") } + listOf(row("doc-s", "S.steam"))
        val admitted = SteamHarness.of(rows(4_096), mapOf("doc-s" to "10")).discover()
        assertEquals("4096 rows are admitted", discovered(SteamMarker(10, "S")), admitted)
        val over = SteamHarness.of(rows(4_097), mapOf("doc-s" to "10"))
        assertEquals("row 4097 refuses without partial result",
            refused(SteamExportRefusal.TooManyRows), over.discover())
        assertTrue(over.documents.opened.isEmpty())
    }

    @Test fun candidateBoundAdmits256AndRefuses257BeforeAnyOpen() = runBlocking<Unit> {
        fun markers(count: Int) = List(count) { row("m-$it", "Game $it.steam") }
        val payloads = (0 until 257).associate { "m-$it" to "${it + 1}" }
        val full = SteamHarness.of(markers(256), payloads).discover()
        assertEquals("256 candidates are admitted", 256,
            (full as? SteamExportOutcome.Discovered)?.batch?.observed?.size)
        val over = SteamHarness.of(markers(257), payloads)
        assertEquals("candidate 257 refuses before any open",
            refused(SteamExportRefusal.TooManyCandidates), over.discover())
        assertTrue(over.documents.opened.isEmpty())
    }

    @Test fun discoveredMarkersAreImmutable() = runBlocking<Unit> {
        val outcome = SteamHarness.of(listOf(row("doc-a", "A.steam")), mapOf("doc-a" to "10")).discover()
        val observed = requireNotNull(outcome as? SteamExportOutcome.Discovered).batch.observed
        val cleared = runCatching { (observed as MutableList<SteamMarker>).clear() }.isSuccess
        assertFalse("returned markers cannot be cleared", cleared)
        assertEquals(listOf(SteamMarker(10, "A")), observed)
    }

    @Test fun incompleteListingsNeverOpenOrComplete() = runBlocking<Unit> {
        val rows = List(200) { row("f-$it", "f-$it.txt") } + listOf(row("doc-s", "S.steam"))
        val payloads = mapOf("doc-s" to "10")
        val lateLoading = SteamHarness(
            SteamQuery { SteamListing(rows) { position -> if (position >= 0) loading() else Bundle.EMPTY } },
            SteamDocuments.of(payloads),
        )
        assertEquals("loading never completes or opens",
            SteamExportOutcome.Incomplete(SafChildReadResult.Loading), lateLoading.discover())
        assertTrue(lateLoading.documents.opened.isEmpty())
        val early = SteamHarness(SteamQuery { SteamListing(rows) { loading() } }, SteamDocuments.of(payloads))
        assertEquals(SteamExportOutcome.Incomplete(SafChildReadResult.Loading), early.discover())
        val noticed = SteamHarness(SteamQuery { SteamListing(rows) { notice() } }, SteamDocuments.of(payloads))
        assertEquals("provider notice is incomplete",
            SteamExportOutcome.Incomplete(SafChildReadResult.ProviderNotice), noticed.discover())
        val missing = SteamHarness(SteamQuery { null }, SteamDocuments.of(payloads))
        assertEquals("unavailable listing is incomplete",
            SteamExportOutcome.Incomplete(SafChildReadResult.Unavailable), missing.discover())
        assertTrue(listOf(early, noticed, missing).all { it.documents.opened.isEmpty() && it.owner.retained() == null })
    }

    @Test fun emptyDirectoryIsAnEmptyPresenceBatchWithUnknownAbsence() = runBlocking<Unit> {
        val harness = SteamHarness.of(emptyList(), emptyMap())
        val outcome = harness.discover()
        assertEquals("empty directory is an empty presence batch", discovered(), outcome)
        assertFalse("empty is presence-only, absence unknown",
            (outcome as? SteamExportOutcome.Discovered)?.batch?.absenceAuthoritative ?: true)
        assertEquals(outcome, harness.owner.retained())
    }

    @Test fun oversizeMarkerRefusesAndClosesItsStream() = runBlocking<Unit> {
        val stream = SteamStream(bytes("12345678901234567"))
        assertEquals("oversize marker refuses as oversize",
            refused(SteamExportRefusal.OversizeMarker), SteamExportFixture.single { stream }.discover())
        assertTrue("oversize stream is closed", stream.closed)
    }

    @Test fun streamFailuresAreTypedRefusalsAndAlwaysClose() = runBlocking<Unit> {
        val cases = listOf(
            Triple("zero progress", SteamStream(bytes("4"), 0), SteamExportRefusal.StalledRead),
            Triple("read failure", SteamStream(IOException("fixture read")), SteamExportRefusal.IoFailure),
            Triple("close failure", SteamStream(bytes("10"), closeFailure = IOException("fixture close")),
                SteamExportRefusal.IoFailure),
            Triple("trailing newline", SteamStream(bytes("730\n")), SteamExportRefusal.MalformedMarker),
            Triple("empty", SteamStream(), SteamExportRefusal.MalformedMarker),
        )
        for ((label, stream, expected) in cases) {
            assertEquals("$label refuses", refused(expected), SteamExportFixture.single { stream }.discover())
            assertTrue("$label stream is closed", stream.closed)
        }
        assertEquals("null stream refuses as unavailable",
            refused(SteamExportRefusal.OpenUnavailable), SteamExportFixture.single { null }.discover())
        assertEquals("denied open refuses as access denied", refused(SteamExportRefusal.AccessDenied),
            SteamExportFixture.single { throw SecurityException("fixture denied") }.discover())
    }

    @Test fun androidDescriptorIsReadOnlyOwnedAndClosed() = runBlocking<Unit> {
        val payloads = mapOf("doc-a" to "620", "doc-b" to "400")
        val modes = mutableListOf<String>()
        val descriptors = mutableListOf<ParcelFileDescriptor>()
        val documents = AndroidSteamExportDocuments { uri, mode, _ ->
            modes.add(mode)
            val (read, write) = ParcelFileDescriptor.createPipe()
            ParcelFileDescriptor.AutoCloseOutputStream(write).use {
                it.write(bytes(payloads.getValue(DocumentsContract.getDocumentId(uri))))
            }
            descriptors.add(read)
            read
        }
        val query = SteamQuery { SteamListing(listOf(row("doc-a", "A.steam"), row("doc-b", "B.steam"))) }
        val owner = SteamExportDiscovery(SafChildReader(query = query::answer), documents, SteamGrants()) {
            SteamExportFixture.SERIAL
        }
        val outcome = owner.discover(SteamExportFixture.source()) { SteamExportFixture.source() }
        assertEquals("descriptor opened read-only", listOf("r", "r"), modes)
        assertEquals(discovered(SteamMarker(400, "B"), SteamMarker(620, "A")), outcome)
        assertTrue("owned descriptors are closed", descriptors.all { runCatching { it.fd }.isFailure })
        assertNull("no descriptor means no stream",
            AndroidSteamExportDocuments { _, _, _ -> null }.open(document("doc-z"), CancellationSignal()))
    }
}
