/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual's remembered place on the real durable store (baseline 178; INV-41/89/90/91/92): a kept place reads back
 * exactly after the store reopens, selection and both anchors round-trip apart, a missing topic or selection falls
 * back with its own issue, a newer version's place is read-only, an unreadable one is reported and replaced only by a
 * keep, a query the store cannot hold is refused untouched, continuous keeps leave the newest place, a place changed
 * behind the session conflicts and then keeps the newer intent, and one store has one session. Each case uses its own
 * test-named store; expected places are written out.
 */
@RunWith(AndroidJUnit4::class)
class ManualPlacesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val workspace = UUID.randomUUID()
    private val slot = NavigationSlot(workspace, NavigationSurface.Primary, CheckpointKind.Manual)
    private val facts = ManualCatalogFacts(1, listOf("manual.home", "manual.arrange", "manual.voice"))
    private val full = ManualPlace("talk", "manual.voice", ManualAnchor("manual.arrange", 420), "manual.voice",
        ManualAnchor("manual.voice", 610))

    @Before fun setup() = runBlocking {
        name = "persistence-test-manualplaces-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); store.snapshot(); Unit
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    private suspend fun places(): ManualPlaces =
        (ManualPlaces.open(store, workspace) as ManualPlacesOpen.Opened).places

    private suspend fun kept(
        places: ManualPlaces,
        place: ManualPlace,
        with: ManualCatalogFacts = facts,
    ): ManualKeepResult =
        (places.keep(place, with, false) as ManualKeepAdmission.Accepted).ticket.await()

    private suspend fun reopened(): ManualPlaces {
        store.close()
        store = DurableStore.open(context, name)
        return places()
    }

    private suspend fun raw(block: (SQLiteConnection) -> Unit) {
        store.close()
        try { BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use(block) }
        finally { store = DurableStore.open(context, name) }
    }

    /** The one stored row's payload, read through the raw driver (the store is closed and reopened around it). */
    private suspend fun rawPayload(): ByteArray? {
        var payload: ByteArray? = null
        raw { db ->
            db.prepare("SELECT payload FROM navigation_checkpoint").use {
                if (it.step()) payload = it.getBlob(0)
                assertFalse("one stored row only", it.step())
            }
        }
        return payload
    }

    /** Moves the store's epoch the store's own way: another slot is written, then forgotten. */
    private suspend fun rotateEpoch() {
        val other = NavigationSlot(UUID.randomUUID(), NavigationSurface.Primary, CheckpointKind.Manual)
        val before = store.navigation(other)
        val put = NavigationCommand(before.status.generation, before.status.epoch, UUID.randomUUID(), other, 0,
            NavigationAction.Put, NavigationCodec.encode(ManualPlaces.state(ManualPlace("other"), facts)))
        assertTrue("prerequisite: the other slot is written", store.checkpoint(put) is NavigationResult.Durable)
        val written = store.navigation(other)
        val forget = NavigationCommand(written.status.generation, written.status.epoch, UUID.randomUUID(), other,
            requireNotNull(written.revision), NavigationAction.Forget)
        assertTrue("prerequisite: the other slot is forgotten", store.checkpoint(forget) is NavigationResult.Durable)
        assertEquals("prerequisite: the epoch moved", before.status.epoch + 1, store.navigation(slot).status.epoch)
    }

    private suspend fun storedBytes(): ByteArray? = store.navigation(slot).let { read ->
        if (read.revision == null) null else NavigationCodec.encode(
            (read.decoded as? NavigationDecoded.State)?.value ?: return@let null).bytes()
    }

    // 01
    @Test fun aKeptPlaceReadsBackExactlyAfterTheStoreReopens(): Unit = runBlocking {
        assertTrue(kept(places(), full) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(full, emptySet()), reopened().restore(facts))
    }

    // 02
    @Test fun theSelectedResultRoundTripsAsAPresentLink(): Unit = runBlocking {
        val selected = ManualPlace("talk", "manual.voice", ManualAnchor("manual.home", 0))
        assertTrue(kept(places(), selected) is ManualKeepResult.Kept)
        assertEquals("the selection is a present bundled topic and comes back",
            ManualRestored.Place(selected, emptySet()), reopened().restore(facts))
    }

    // 03
    @Test fun aSelectionNoLongerBundledFallsBackWithoutIt(): Unit = runBlocking {
        val selected = ManualPlace("talk", "manual.voice", ManualAnchor("manual.home", 0))
        assertTrue(kept(places(), selected) is ManualKeepResult.Kept)
        val without = ManualCatalogFacts(1, listOf("manual.home", "manual.arrange"))
        assertEquals(ManualRestored.Place(ManualPlace("talk", null, ManualAnchor("manual.home", 0)),
            setOf(ManualRestoreIssue.SelectionMissing)), reopened().restore(without))
    }

    // 04
    @Test fun theBaseAndArticleAnchorsComeBackApart(): Unit = runBlocking {
        assertTrue(kept(places(), full) is ManualKeepResult.Kept)
        val restored = (reopened().restore(facts) as ManualRestored.Place).place
        assertEquals("reading anchor", ManualAnchor("manual.arrange", 420), restored.reading)
        assertEquals("article anchor", ManualAnchor("manual.voice", 610), restored.article)
        assertEquals("selection", "manual.voice", restored.selected)
        assertEquals("open topic", "manual.voice", restored.open)
    }

    // 05
    @Test fun aMissingArticleFallsBackToTheWordsThatFoundIt(): Unit = runBlocking {
        assertTrue(kept(places(), full) is ManualKeepResult.Kept)
        val noVoice = ManualCatalogFacts(1, listOf("manual.home", "manual.arrange"))
        assertEquals(ManualRestored.Place(ManualPlace("talk", null, ManualAnchor("manual.arrange", 420)),
            setOf(ManualRestoreIssue.TopicMissing, ManualRestoreIssue.SelectionMissing,
                ManualRestoreIssue.ArticleFallback)),
            reopened().restore(noVoice))
    }

    // 06
    @Test fun aChangedContentRevisionDropsBothAnchorsAndSaysSo(): Unit = runBlocking {
        assertTrue(kept(places(), full) is ManualKeepResult.Kept)
        val restored = reopened().restore(ManualCatalogFacts(2, facts.topics)) as ManualRestored.Place
        assertEquals(ManualPlace("talk", "manual.voice", null, "manual.voice", null), restored.place)
        assertTrue("content updated is reported", ManualRestoreIssue.ContentUpdated in restored.issues)
    }

    // 07
    @Test fun aNewerVersionsPlaceIsReadOnlyAndLeftExactlyAsItWas(): Unit = runBlocking {
        assertTrue(kept(places(), full) is ManualKeepResult.Kept)
        val future = requireNotNull(storedBytes()).also { it[7] = 2 }
        raw { db ->
            db.prepare("UPDATE navigation_checkpoint SET payload = ?").use { it.bindBlob(1, future); it.step() }
        }
        val places = places()
        val restored = places.restore(facts)
        assertTrue("reported as newer, not as empty", restored is ManualRestored.Contents &&
            ManualRestoreIssue.NewerCheckpoint in restored.issues)
        assertEquals(ManualKeepAdmission.Refused(ManualRefusal.NewerCheckpoint),
            places.keep(ManualPlace("x"), facts, false))
        raw { db ->
            db.prepare("SELECT payload FROM navigation_checkpoint").use {
                assertTrue(it.step())
                assertArrayEquals("the newer bytes are left exactly as they were", future, it.getBlob(0))
            }
        }
    }

    // 08
    @Test fun anUnreadablePlaceIsReportedAndReplacedOnlyByAKeep(): Unit = runBlocking {
        assertTrue(kept(places(), full) is ManualKeepResult.Kept)
        raw { it.execSQL("UPDATE navigation_checkpoint SET payload = zeroblob(64)") }
        val places = places()
        val restored = places.restore(facts)
        assertTrue("reported as unreadable", restored is ManualRestored.Contents &&
            ManualRestoreIssue.InvalidCheckpoint in restored.issues)
        assertEquals("restoring wrote nothing", NavigationDecoded.Invalid, store.navigation(slot).decoded)
        assertTrue(kept(places, ManualPlace("arrange")) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(ManualPlace("arrange"), emptySet()), reopened().restore(facts))
    }

    // 09 (178C1: each refusal is checked at once against the slot's revision and its raw bytes)
    @Test fun aQueryTheStoreCannotHoldExactlyIsRefusedAndNothingIsWritten(): Unit = runBlocking {
        assertTrue(kept(places(), ManualPlace("kept")) is ManualKeepResult.Kept)
        val revision = store.navigation(slot).revision
        val bytes = rawPayload()
        val refused = listOf("é".repeat(513), "é".repeat(512) + "a", "a\uD800", "\uDC00b", "tab\u0009here",
            "bell\u0007", "nul\u0000")
        for (query in refused) {
            // The raw read below reopens the store, so each query goes through the store's current session.
            val places = places()
            assertEquals("'${query.take(8)}' is refused", ManualKeepAdmission.Refused(ManualRefusal.NotRepresentable),
                places.keep(ManualPlace(query), facts, false))
            assertEquals("'${query.take(8)}' left the slot's revision", revision, store.navigation(slot).revision)
            assertArrayEquals("'${query.take(8)}' left the stored bytes exactly", bytes, rawPayload())
        }
        assertTrue("1,024 UTF-8 bytes is still kept",
            kept(places(), ManualPlace("é".repeat(512))) is ManualKeepResult.Kept)
        assertTrue("only the representable keep advanced the slot",
            (store.navigation(slot).revision ?: 0) > (revision ?: 0))
        assertEquals("the boundary query reads back exactly", ManualRestored.Place(ManualPlace("é".repeat(512)),
            emptySet()), reopened().restore(facts))
    }

    // 10
    @Test fun continuousKeepsLeaveTheNewestPlace(): Unit = runBlocking {
        val places = places()
        val tickets = listOf("t", "ta", "tal", "talk").map {
            (places.keep(ManualPlace(it), facts, true) as ManualKeepAdmission.Accepted).ticket
        }
        assertTrue("the newest is kept", tickets.last().await() is ManualKeepResult.Kept)
        tickets.dropLast(1).forEach {
            val result = it.await()
            assertTrue("$result is kept or replaced, never failed", result is ManualKeepResult.Kept ||
                result is ManualKeepResult.Superseded)
        }
        assertEquals(ManualRestored.Place(ManualPlace("talk"), emptySet()), reopened().restore(facts))
    }

    // 11
    @Test fun aPlaceChangedBehindTheSessionConflictsThenKeepsTheNewerIntent(): Unit = runBlocking {
        val places = places()
        assertTrue(kept(places, ManualPlace("first")) is ManualKeepResult.Kept)
        val read = store.navigation(slot)
        val other = NavigationCommand(read.status.generation, read.status.epoch, UUID.randomUUID(), slot,
            requireNotNull(read.revision), NavigationAction.Put,
            NavigationCodec.encode(ManualPlaces.state(ManualPlace("elsewhere"), facts)))
        assertTrue(store.checkpoint(other) is NavigationResult.Durable)
        assertTrue("the stale session conflicts", kept(places, ManualPlace("mine")) is ManualKeepResult.Conflict)
        assertTrue("the next keep is based on what is stored now",
            kept(places, ManualPlace("mine")) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(ManualPlace("mine"), emptySet()), reopened().restore(facts))
    }

    // 12
    @Test fun oneStoreHasOneSessionAndRetryNeedsAnUnknownOutcome(): Unit = runBlocking {
        val places = places()
        assertSame("the same session, never a second writer", places, places())
        val ticket = (places.keep(ManualPlace("once"), facts, false) as ManualKeepAdmission.Accepted).ticket
        assertTrue(ticket.await() is ManualKeepResult.Kept)
        assertEquals("a kept outcome is not retried", ManualKeepAdmission.Refused(ManualRefusal.Invalid),
            places.retry(ticket))
        val elsewhere = UUID.randomUUID()
        val other = (ManualPlaces.open(store, elsewhere) as ManualPlacesOpen.Opened).places
        assertTrue("another workspace is another session", other !== places)
        assertEquals(ManualRestored.FirstUse, other.restore(facts))
        assertNull("restoring a first use wrote nothing",
            store.navigation(NavigationSlot(elsewhere, NavigationSurface.Primary, CheckpointKind.Manual)).revision)
    }

    // 13 (178C1)
    @Test fun theResultListsPlaceRoundTripsApartFromTheSelectionAndTheReadingPage(): Unit = runBlocking {
        val place = ManualPlace("talk", "manual.voice", ManualAnchor("manual.arrange", 420), "manual.voice",
            ManualAnchor("manual.voice", 610), ManualAnchor("manual.home", 730))
        assertTrue(kept(places(), place) is ManualKeepResult.Kept)
        val restored = (reopened().restore(facts) as ManualRestored.Place).place
        assertEquals("the whole place", place, restored)
        assertEquals("the list's own place", ManualAnchor("manual.home", 730), restored.results)
        assertEquals("the reading page's, apart", ManualAnchor("manual.arrange", 420), restored.reading)
        assertEquals("the selection, apart from both", "manual.voice", restored.selected)
    }

    // 14 (178C1)
    @Test fun aListAnchorOnATopicNoLongerBundledIsDroppedAndTheSelectionKept(): Unit = runBlocking {
        val place = ManualPlace("talk", "manual.arrange", ManualAnchor("manual.home", 0),
            results = ManualAnchor("manual.voice", 300))
        assertTrue(kept(places(), place) is ManualKeepResult.Kept)
        val without = ManualCatalogFacts(1, listOf("manual.home", "manual.arrange"))
        assertEquals(ManualRestored.Place(ManualPlace("talk", "manual.arrange", ManualAnchor("manual.home", 0)),
            setOf(ManualRestoreIssue.AnchorMissing)), reopened().restore(without))
    }

    // 15 (178C1)
    @Test fun aMovedEpochEndsATicketsCurrencyAndTheStoreRefusesItsStaleCommand(): Unit = runBlocking {
        val places = places()
        val ticket = (places.keep(ManualPlace("first"), facts, false) as ManualKeepAdmission.Accepted).ticket
        assertTrue(ticket.await() is ManualKeepResult.Kept)
        assertTrue("prerequisite: a ticket in the live epoch is current", places.current(ticket))
        rotateEpoch()
        assertFalse("once the epoch moved, the ticket is not current", places.current(ticket))
        assertEquals("its retry is refused as stale, never replayed", ManualKeepAdmission.Refused(ManualRefusal.Stale),
            places.retry(ticket))
        val revision = store.navigation(slot).revision
        assertEquals("the store itself refuses a keep made in the old epoch", ManualKeepResult.Expired,
            kept(places, ManualPlace("late")))
        assertEquals("nothing late was written", revision, store.navigation(slot).revision)
        assertEquals("the slot still holds the first place",
            NavigationDecoded.State(ManualPlaces.state(ManualPlace("first"), facts)), store.navigation(slot).decoded)
        assertTrue("a new keep in the current epoch is kept", kept(places, ManualPlace("now")) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(ManualPlace("now"), emptySet()), reopened().restore(facts))
    }

    // 16 (178C1)
    @Test fun aReplacedStoreEndsTheOldSessionAndOnlyTheNewOneWrites(): Unit = runBlocking {
        val old = places()
        val ticket = (old.keep(ManualPlace("before"), facts, false) as ManualKeepAdmission.Accepted).ticket
        assertTrue(ticket.await() is ManualKeepResult.Kept)
        store.close()
        store = DurableStore.open(context, name)
        assertFalse("the replaced session's ticket is not current", old.current(ticket))
        val stale = old.keep(ManualPlace("stale"), facts, false)
        assertTrue("the replaced session cannot write ($stale)", stale is ManualKeepAdmission.Refused)
        assertEquals("the slot still holds the place kept before",
            NavigationDecoded.State(ManualPlaces.state(ManualPlace("before"), facts)), store.navigation(slot).decoded)
        val fresh = places()
        assertTrue("the current store has its own session", fresh !== old)
        assertTrue(kept(fresh, ManualPlace("after")) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(ManualPlace("after"), emptySet()), reopened().restore(facts))
    }

    private val withoutArrange = ManualCatalogFacts(1, listOf("manual.home", "manual.voice"))
    private val article = ManualAnchor("manual.voice", 610)

    // 17 (178C2)
    @Test fun aMissingReadingAnchorBeneathAnOpenArticleIsDroppedAndSaysSo(): Unit = runBlocking {
        assertTrue(kept(places(), ManualPlace("talk", "manual.voice", ManualAnchor("manual.arrange", 420),
            "manual.voice", article)) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(ManualPlace("talk", "manual.voice", null, "manual.voice", article),
            setOf(ManualRestoreIssue.AnchorMissing)), reopened().restore(withoutArrange))
    }

    // 18 (178C2)
    @Test fun aMissingListAnchorBeneathAnOpenArticleIsDroppedAndSaysSo(): Unit = runBlocking {
        assertTrue(kept(places(), ManualPlace("talk", "manual.voice", ManualAnchor("manual.home", 0), "manual.voice",
            article, ManualAnchor("manual.arrange", 300))) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(ManualPlace("talk", "manual.voice", ManualAnchor("manual.home", 0),
            "manual.voice", article, null), setOf(ManualRestoreIssue.AnchorMissing)),
            reopened().restore(withoutArrange))
    }

    // 19 (178C2)
    @Test fun aMissingSelectionBeneathAnOpenArticleIsDroppedAndSaysSo(): Unit = runBlocking {
        assertTrue(kept(places(), ManualPlace("talk", "manual.arrange", ManualAnchor("manual.home", 0),
            "manual.voice", article)) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(ManualPlace("talk", null, ManualAnchor("manual.home", 0), "manual.voice",
            article), setOf(ManualRestoreIssue.SelectionMissing)), reopened().restore(withoutArrange))
    }

    // 20 (178C2)
    @Test fun aContentChangeDropsAllThreeAnchorsAndKeepsTheWordsTheArticleAndTheSelection(): Unit = runBlocking {
        assertTrue(kept(places(), ManualPlace("talk", "manual.voice", ManualAnchor("manual.arrange", 420),
            "manual.voice", article, ManualAnchor("manual.home", 730))) is ManualKeepResult.Kept)
        val restored = reopened().restore(ManualCatalogFacts(2, facts.topics)) as ManualRestored.Place
        assertEquals("every anchor dropped; words, open topic and selection kept",
            ManualPlace("talk", "manual.voice", null, "manual.voice", null, null), restored.place)
        assertTrue("content updated is reported", ManualRestoreIssue.ContentUpdated in restored.issues)
    }

    // 21 (178C2)
    @Test fun anUnreadableObservationIsUnknownCurrencyNeverReplacement(): Unit = runBlocking {
        var failing = false
        val elsewhere = UUID.randomUUID()
        val places = (ManualPlaces.open(store, elsewhere) { read ->
            if (failing) throw IOException("injected store failure (baseline 178C2 test)") else store.navigation(read)
        } as ManualPlacesOpen.Opened).places
        val ticket = (places.keep(ManualPlace("kept"), facts, false) as ManualKeepAdmission.Accepted).ticket
        assertTrue(ticket.await() is ManualKeepResult.Kept)
        assertEquals("prerequisite: current while the store reads", ManualCurrency.Current, places.currency(ticket))
        failing = true
        assertEquals("a failed read is unknown, not replaced", ManualCurrency.Unavailable, places.currency(ticket))
        assertFalse("and not current", places.current(ticket))
        assertEquals("nothing is replayed on unknown currency", ManualKeepAdmission.Refused(ManualRefusal.Unavailable),
            places.retry(ticket))
        failing = false
        assertEquals("once the store reads again it is current", ManualCurrency.Current, places.currency(ticket))
        assertEquals(ManualRelease.Released, places.release())
    }

    // 22 (178C2)
    @Test fun aReleaseRefusedBusyKeepsTheSessionThenDrainsReleasesAndReopens(): Unit = runBlocking {
        val places = places()
        store.holdWriterForTesting()
        val ticket = try {
            val held = (places.keep(ManualPlace("held"), facts, false) as ManualKeepAdmission.Accepted).ticket
            assertEquals("the writer still owns this session's work", ManualRelease.Busy, places.release())
            assertEquals("so the session, its slot and its cache entry are all kept",
                ManualPlacesOpen.Opened(places), ManualPlaces.open(store, workspace))
            held
        } finally {
            store.releaseWriterForTesting()
        }
        places.drain()
        assertTrue("the held work finished its own way", ticket.await() is ManualKeepResult.Kept)
        assertEquals("then the session is released", ManualRelease.Released, places.release())
        assertEquals("a released session refuses", ManualKeepAdmission.Refused(ManualRefusal.Closed),
            places.keep(ManualPlace("late"), facts, false))
        val again = places()
        assertTrue("reopening gives a new session on the same slot", again !== places)
        assertTrue(kept(again, ManualPlace("after")) is ManualKeepResult.Kept)
        assertEquals(ManualRestored.Place(ManualPlace("after"), emptySet()), reopened().restore(facts))
    }

    // 23 (Sol 178C3): an exception type alone never proves a replacement.
    @Test fun anUnexpectedObservationDefectIsNotEvidenceOfReplacement(): Unit = runBlocking {
        var failing = false
        val defect = IllegalStateException("injected programming defect (178C3)")
        val session = (ManualPlaces.open(store, UUID.randomUUID()) { slot ->
            if (failing) throw defect else store.navigation(slot)
        } as ManualPlacesOpen.Opened).places
        val ticket = (session.keep(ManualPlace("kept"), facts, false) as ManualKeepAdmission.Accepted).ticket
        assertTrue("prerequisite: the real ticket is durable", ticket.await() is ManualKeepResult.Kept)
        assertEquals("prerequisite: the live observation is current", ManualCurrency.Current, session.currency(ticket))
        failing = true
        var observed: IllegalStateException? = null
        try { session.currency(ticket) } catch (error: IllegalStateException) { observed = error }
        assertSame("a live observation defect propagates, never becomes replacement", defect, observed)
        failing = false
        assertEquals("healthy observation still belongs to the same ticket", ManualCurrency.Current,
            session.currency(ticket))
        assertEquals(ManualRelease.Released, session.release())
    }
}
