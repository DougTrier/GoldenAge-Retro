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
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline478/INV-90/96/109/117/332: one public capture and one read-only resolution of its identical command.
 * Reuses the qualified large-library owners/plan. A diagnostic PASS never labels Unknown or non-Ready successful.
 * No deadline change, retry, bulk effect, benchmark series, source edit or translation qualification.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveGenreCaptureOutcomeTest {
    @Test fun smallControlPreservesOperationAndUserState() = runBlocking { observe(240, true) }

    @Test fun hundredThousandOutcomeUsesTheOriginalCommand() = runBlocking {
        assumeTrue("Root explicitly selects genre478Scale=100000",
            InstrumentationRegistry.getArguments().getString("genre478Scale") == "100000")
        observe(100_000, false)
    }

    private suspend fun observe(scale: Int, small: Boolean) = withLargeLibraryOwners(scale) { library, _ ->
        val prepared = genre442Prepare(library)
        assertEquals("actual total includes fifteen real fixture entries", scale + 15, prepared.scoped.games.size)
        assertEquals("independent anchor count", 12, prepared.plan.known.size)
        assertEquals("independent matching count", 9, prepared.plan.racing.size)
        emit("stage=prepared synthetic=$scale total=${prepared.scoped.games.size} " +
            "syntheticPreparationNanos=${library.preparationNanos} genrePreparationNanos=${prepared.preparationNanos}")
        val catalog = library.catalog()
        val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
        val command = effectiveCaptureCommand(library.store, prepared.scoped,
            effectiveCaptureQuery(prepared.scoped, authority), 9)
        val owner = LibraryBulkCapture(library.store)
        val before = userState(library.store)
        val started = SystemClock.elapsedRealtimeNanos()
        val result = owner.capture(command)
        emit("stage=capture operation=${command.operationId} elapsedNanos=" +
            "${SystemClock.elapsedRealtimeNanos() - started} ${describe(result)} deadline=existing60s")
        var calls = 0
        val final = if (result is LibraryCaptureResult.Unknown) {
            resolveOriginal(command, command, result) { calls++; owner.resolve(it) }
        } else result
        assertEquals("one resolution for actual Unknown, none otherwise",
            if (result is LibraryCaptureResult.Unknown) 1 else 0, calls)
        val ready = final is LibraryCaptureResult.Recorded && final.snapshot.state == LibraryCaptureState.Ready
        emit("stage=outcome operation=${command.operationId} resolveCalls=$calls " +
            "${describe(final)} successfulCapture=$ready")
        inspect(owner, command, prepared, final)
        assertEquals("capture/resolution/inspection never change acknowledged user state",
            before, userState(library.store))
        if (small) {
            assertTrue("small control must actually seal Ready: $final",
                final is LibraryCaptureResult.Recorded && final.snapshot.state == LibraryCaptureState.Ready)
            refuseSubstitutes(command)
        }
        emit("stage=verified userStateExact=true noBulkEffect=true timingThreshold=NONE")
    }

    private suspend fun resolveOriginal(original: LibraryCaptureCommand, candidate: LibraryCaptureCommand,
        unknown: LibraryCaptureResult.Unknown,
        resolve: suspend (LibraryCaptureCommand) -> LibraryCaptureResult): LibraryCaptureResult {
        check(candidate === original) { "resolution requires the identical command" }
        check(unknown.operationId == original.operationId) { "resolution requires the original Unknown operation" }
        return resolve(candidate)
    }

    /** Synthetic identity refusals only; neither is an actual capture result or durable state observation. */
    private suspend fun refuseSubstitutes(command: LibraryCaptureCommand) {
        var calls = 0
        val substituted = command.copy(operationId = UUID.randomUUID())
        val wrongCommand = runCatching {
            resolveOriginal(command, substituted, LibraryCaptureResult.Unknown(substituted.operationId)) {
                calls++; LibraryCaptureResult.NotRecorded
            }
        }
        assertTrue("a substituted command is refused before resolution",
            wrongCommand.exceptionOrNull() is IllegalStateException)
        val wrongOperation = runCatching {
            resolveOriginal(command, command, LibraryCaptureResult.Unknown(UUID.randomUUID())) {
                calls++; LibraryCaptureResult.NotRecorded
            }
        }
        assertTrue("a mismatched Unknown is refused before resolution",
            wrongOperation.exceptionOrNull() is IllegalStateException)
        assertEquals("refused identities never reach the resolver", 0, calls)
    }

    private suspend fun inspect(owner: LibraryBulkCapture, command: LibraryCaptureCommand,
        prepared: Genre442Library, result: LibraryCaptureResult) {
        if (result !is LibraryCaptureResult.Recorded) return // Uncertainty remains uncertainty, never Ready.
        val snapshot = result.snapshot
        assertEquals(command.operationId, snapshot.operationId)
        assertEquals(9L, snapshot.expectedCount)
        assertTrue(snapshot.inspectionOnly)
        if (snapshot.state != LibraryCaptureState.Ready) {
            assertNull("a partial capture never grants a live consumer", owner.use(snapshot))
            emit("stage=inspection usable=false ${describe(result)}")
            return
        }
        assertNull(snapshot.failure)
        assertEquals(9L, snapshot.capturedCount)
        assertEquals(prepared.scoped.games.size.toLong(), snapshot.visitedCount)
        val page = owner.page(snapshot)
        assertEquals(snapshot, page.snapshot)
        assertNull("nine targets fit one page", page.next)
        assertEquals("exact planned membership and canonical order", prepared.plan.racing.sortedBy { it.toString() },
            page.targets.map { it.gameId })
        emit("stage=inspection usable=true paged=9 next=null")
    }

    /** Read only the synthetic fixture's user tables, with explicit stable columns/order and bounded cardinality. */
    private suspend fun userState(store: DurableStore): List<List<List<String?>>> = store.assetTransaction {
        val queries = listOf(
            "SELECT gameId,favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision,stateRevision " +
                "FROM library_game_state ORDER BY gameId" to 7,
            "SELECT id,revision FROM library_game_state_epoch ORDER BY id" to 2,
            "SELECT operationId,gameId,digest,fieldKind,identityLinkRevision,expectedFieldRevision," +
                "resultFieldRevision,resultStateRevision,committedAtMillis,encodedBytes " +
                "FROM library_game_state_receipt ORDER BY operationId" to 10,
            "SELECT operationId,gameId,fieldKind,beforeValue,beforeFieldRevision," +
                "afterFieldRevision,identityLinkRevision " +
                "FROM library_game_state_undo ORDER BY operationId" to 7)
        queries.map { (sql, columns) -> usePrepared(sql) { statement ->
            val rows = ArrayList<List<String?>>()
            while (statement.step()) {
                check(rows.size < 100_015) { "unbounded synthetic user table" }
                rows += (0 until columns).map { if (statement.isNull(it)) null else statement.getText(it) }
            }
            rows
        } }
    }

    private fun describe(result: LibraryCaptureResult): String = when (result) {
        is LibraryCaptureResult.Recorded -> with(result.snapshot) {
            "result=Recorded state=$state failure=$failure expected=$expectedCount " +
                "captured=$capturedCount visited=$visitedCount"
        }
        is LibraryCaptureResult.Unknown ->
            "result=Unknown operation=${result.operationId} state=UNKNOWN failure=UNKNOWN"
        else -> "result=${result::class.simpleName} state=UNKNOWN failure=UNKNOWN"
    }

    private fun emit(text: String) = InstrumentationRegistry.getInstrumentation()
        .sendStatus(0, Bundle().apply { putString("stream", "GENRE478 $text\n") })
}
