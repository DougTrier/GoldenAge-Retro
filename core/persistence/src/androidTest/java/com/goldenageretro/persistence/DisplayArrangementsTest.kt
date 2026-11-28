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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** docs/baselines/IMPLEMENTATION-BASELINE-12.md §6 writer contract. */
@RunWith(AndroidJUnit4::class)
class DisplayArrangementsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val handheld = DisplayArrangements.configurationDigest("handheld-key")
    private val docked = DisplayArrangements.configurationDigest("docked-key")

    private fun withStore(test: suspend (String, DurableStore) -> Unit) = runBlocking {
        val name = "persistence-test-arrangements-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { test(name, store) } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun firstConfirmThenCompareAndSetKeepsOneUndoLevel() = withStore { _, store ->
        val arrangements = DisplayArrangements.forStore(store)
        val first = arrangements.confirm(handheld, "layout-a", null, 0, UUID.randomUUID()) as DisplayArrangementResult.Recorded
        assertEquals(1L, first.record.revision); assertNull(first.record.previousEncoded)
        val second = arrangements.confirm(handheld, "layout-b", "layout-a", 1, UUID.randomUUID()) as DisplayArrangementResult.Recorded
        assertEquals(2L, second.record.revision); assertEquals("layout-a", second.record.previousEncoded)
        assertEquals(second.record, arrangements.read(handheld))
    }

    @Test fun aStaleConfirmNeverOverwritesANewerOne() = withStore { _, store ->
        val arrangements = DisplayArrangements.forStore(store)
        arrangements.confirm(handheld, "layout-a", null, 0, UUID.randomUUID())
        val newer = (arrangements.confirm(handheld, "layout-b", "layout-a", 1, UUID.randomUUID()) as DisplayArrangementResult.Recorded).record
        // A second surface confirmed against revision 1 after the first moved on.
        assertEquals(DisplayArrangementResult.Conflict(newer), arrangements.confirm(handheld, "layout-c", "layout-a", 1, UUID.randomUUID()))
        assertEquals(DisplayArrangementResult.Conflict(newer), arrangements.confirm(handheld, "layout-c", null, 0, UUID.randomUUID()))
        assertEquals(newer, arrangements.read(handheld))
    }

    @Test fun aLostReplyRetriesExactlyAndAReusedIdForOtherWorkIsRefused() = withStore { _, store ->
        val arrangements = DisplayArrangements.forStore(store)
        val operation = UUID.randomUUID()
        val recorded = (arrangements.confirm(handheld, "layout-a", null, 0, operation) as DisplayArrangementResult.Recorded).record
        assertEquals(DisplayArrangementResult.AlreadyRecorded(recorded), arrangements.confirm(handheld, "layout-a", null, 0, operation))
        assertEquals(DisplayArrangementResult.OperationMismatch, arrangements.confirm(handheld, "layout-z", null, 0, operation))
        assertEquals(recorded, arrangements.read(handheld))
    }

    @Test fun configurationsAreIndependentAndSurviveReopen() = withStore { name, store ->
        val arrangements = DisplayArrangements.forStore(store)
        val a = (arrangements.confirm(handheld, "handheld-layout", null, 0, UUID.randomUUID()) as DisplayArrangementResult.Recorded).record
        val b = (arrangements.confirm(docked, "docked-layout", null, 0, UUID.randomUUID()) as DisplayArrangementResult.Recorded).record
        store.close()
        val reopened = DurableStore.open(context, name)
        try {
            val again = DisplayArrangements.forStore(reopened)
            assertEquals(a, again.read(handheld)); assertEquals(b, again.read(docked))
        } finally { reopened.close() }
    }

    @Test fun outOfContractInputsWriteNothing() = withStore { _, store ->
        val arrangements = DisplayArrangements.forStore(store)
        for (result in listOf(
            arrangements.confirm(handheld, "", null, 0, UUID.randomUUID()),
            arrangements.confirm(handheld, "x".repeat(DisplayArrangements.MAX_ENCODED_BYTES + 1), null, 0, UUID.randomUUID()),
            arrangements.confirm(handheld, "ok", "", 0, UUID.randomUUID()),
            arrangements.confirm("not-a-digest", "ok", null, 0, UUID.randomUUID()),
            arrangements.confirm(handheld, "ok", null, -1, UUID.randomUUID()))) {
            assertEquals(DisplayArrangementResult.Ineligible, result)
        }
        assertNull(arrangements.read(handheld))
    }

    @Test fun malformedStoredBytesAreRefusedNotReadAsAbsent() = withStore { _, store ->
        val arrangements = DisplayArrangements.forStore(store)
        arrangements.confirm(handheld, "layout-a", null, 0, UUID.randomUUID())
        store.assetTransaction { usePrepared("UPDATE display_arrangement SET operationId='not-a-uuid'") { it.step() } }
        assertTrue(runCatching { arrangements.read(handheld) }.exceptionOrNull() is MalformedArrangement)
        assertEquals(DisplayArrangementResult.ConstraintRefused, arrangements.confirm(handheld, "layout-b", "layout-a", 1, UUID.randomUUID()))
    }

    @Test fun aForeignStoreGenerationIsRefused() = withStore { _, store ->
        val stale = DisplayArrangements(store, UUID.randomUUID())
        assertEquals(DisplayArrangementResult.StoreChanged, stale.confirm(handheld, "layout-a", null, 0, UUID.randomUUID()))
        assertNull(DisplayArrangements.forStore(store).read(handheld))
    }
}
