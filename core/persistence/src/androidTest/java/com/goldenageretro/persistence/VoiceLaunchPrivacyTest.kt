/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-162 at the launch-journal boundary (baseline 115): a voice launch never stores what was heard, whoever asks, and a
 * query an earlier version stored with a voice launch is logically cleared inside the same journal transaction before any
 * record is handed back. Every other column, state move, refusal, quick return, the 32-launch history and emulator choices
 * stay exactly as they were. The canaries are synthetic fixture text, not captured speech; clearing a field is logical
 * cleanup, not proof that SQLite no longer holds old bytes in free pages, the WAL or earlier generations.
 */
@RunWith(AndroidJUnit4::class)
class VoiceLaunchPrivacyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val canary = "zq-voice-canary-7f3e ✓ ナ"

    private fun name() = "persistence-test-voice-journal-${UUID.randomUUID()}.db"
    private fun withStore(test: suspend (DurableStore, String) -> Unit) = runBlocking {
        val name = name()
        val store = DurableStore.open(context, name)
        try { test(store, name) } finally { store.close(); deleteTestDatabase(context, name) }
    }
    private fun uuid() = UUID.randomUUID().toString()
    private fun request(game: String = uuid(), surface: String = "voice", query: String? = canary) =
        LaunchRequest(game, "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", surface, query)

    /** Every column of one row, exactly as SQL holds it. */
    private suspend fun DurableStore.row(id: String): List<Any?>? = assetTransaction {
        usePrepared("SELECT $COLUMNS FROM launch_record WHERE launchId=?") { s ->
            s.bindText(1, id)
            if (!s.step()) null else (0 until 13).map { i ->
                when {
                    s.isNull(i) -> null
                    i in setOf(10, 11, 12) -> s.getLong(i)
                    else -> s.getText(i)
                }
            }
        }
    }
    private suspend fun DurableStore.rows(): List<List<Any?>> = assetTransaction {
        usePrepared("SELECT launchId FROM launch_record ORDER BY sequence") { s -> buildList { while (s.step()) add(s.getText(0)) } }
    }.map { requireNotNull(row(it)) }
    private suspend fun DurableStore.choices(): List<List<Any?>> = assetTransaction {
        usePrepared("SELECT gameId,routeId,revision FROM game_emulator_choice ORDER BY gameId") { s ->
            buildList { while (s.step()) add(listOf(s.getText(0), s.getText(1), s.getLong(2))) }
        }
    }
    /** A row as an earlier version wrote it, voice query included. */
    private suspend fun DurableStore.seed(id: String = uuid(), game: String = uuid(), state: String = "dispatched",
        surface: String = "voice", query: String? = "$canary $id", sequence: Long, created: Long = 1_000 * sequence,
        failure: String? = null, returned: Long? = null): String {
        assetTransaction {
            LibraryProjectionQueries.execute(this, "INSERT INTO launch_record($COLUMNS) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                listOf(id, game, "snes", "com.retroarch", "1.19.1", "retroarch.snes", state, failure, surface, query, created, sequence, returned))
        }
        return id
    }
    private fun withoutQuery(row: List<Any?>) = row.toMutableList().also { it[QUERY] = null }
    private fun voice(row: List<Any?>) = row[SURFACE] == "voice"
    private suspend fun DurableStore.assertVoiceCleared(before: List<List<Any?>>) {
        assertEquals("only voice queries are cleared; every other field and row stays",
            before.map { if (voice(it)) withoutQuery(it) else it }, rows())
    }

    @Test fun aVoiceLaunchStoresNoQueryEvenWhenItsCallerSendsOne() = withStore { store, _ ->
        val record = GameLaunches.forTesting(store).prepare(request(), 1_000)
        assertNull(record.returnQuery)
        val row = requireNotNull(store.row(record.launchId))
        assertNull("SQL holds NULL, not the canary", row[QUERY])
        assertEquals("voice", row[SURFACE])
    }

    @Test fun aNewVoiceRowStaysNullWithExactIdentityStateAndTimingAcrossReopen() = runBlocking {
        val name = name()
        var store = DurableStore.open(context, name)
        try {
            val game = uuid()
            val record = GameLaunches.forTesting(store).prepare(request(game), 1_234)
            assertTrue(GameLaunches.forTesting(store).dispatched(record.launchId))
            store.close(); store = DurableStore.open(context, name)
            val back = requireNotNull(GameLaunches.forTesting(store).latest())
            assertEquals(LaunchRecord(record.launchId, game, "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content",
                LaunchState.Dispatched, null, "voice", null, 1_234, null), back)
            assertEquals(listOf<Any?>(record.launchId, game, "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", "dispatched",
                null, "voice", null, 1_234L, 1L, null), store.row(record.launchId))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun otherSurfacesKeepTheirQueryExactly() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        for ((surface, query) in listOf("library" to "Star Racer ✓ ナ 🎮", "library" to "", "library" to null, "Voice" to "case differs",
            "browser" to "x".repeat(512))) {
            val record = launches.prepare(request(surface = surface, query = query), 1_000)
            assertEquals("$surface/$query", query, record.returnQuery)
            assertEquals("$surface/$query", query, store.row(record.launchId)!![QUERY])
        }
    }

    @Test fun noVoiceInputPersistsAQueryOrSubstitutesAnotherField() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        for (query in listOf(null, "", " ", "two", "number two", "yes", "more", "cancel", "play star racer", "ポケモン ✓ 🎮", "x".repeat(512))) {
            val req = request(query = query)
            val record = launches.prepare(req, 2_000)
            assertNull("$query", record.returnQuery)
            assertEquals(listOf<Any?>(record.launchId, req.gameId, req.platformId, req.emulatorPackage, req.emulatorVersion, req.route,
                "preparing", null, "voice", null), store.row(record.launchId)!!.take(10))
        }
    }

    @Test fun anInvalidRequestIsRefusedBeforeTheJournalChanges() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val waiting = launches.prepare(request(surface = "library", query = "kept"), 1_000)
        launches.choose(waiting.gameId, "retroarch.psp")
        val before = store.rows(); val choices = store.choices()
        val invalid = listOf(request(query = "$canary ${"x".repeat(512)}") to IllegalArgumentException::class.java,
            request(game = "not-a-uuid") to LibraryProjectionRejected::class.java,
            request(surface = "") to IllegalArgumentException::class.java,
            request(surface = "s".repeat(33)) to IllegalArgumentException::class.java,
            request().copy(route = "") to IllegalArgumentException::class.java)
        for ((bad, expected) in invalid) {
            val error = runCatching { launches.prepare(bad, 3_000) }.exceptionOrNull()
            assertEquals("the existing admission contract's exact refusal", expected, error?.javaClass)
            assertFalse("rejected input is never echoed", error?.message.orEmpty().contains("zq-voice-canary"))
        }
        assertEquals("no row, abandonment or cleanup happened", before, store.rows())
        assertEquals(choices, store.choices())
        assertEquals(LaunchState.Preparing, launches.latest()?.state)
    }

    @Test fun latestClearsEveryLegacyVoiceQueryBeforeExposingARecord() = withStore { store, _ ->
        store.seed(state = "preparing", sequence = 1); store.seed(state = "abandoned", sequence = 2)
        store.seed(state = "refused", failure = "EmulatorRefused", sequence = 3); store.seed(state = "returned", returned = 9_000, sequence = 4)
        val latest = store.seed(state = "dispatched", sequence = 5)
        val before = store.rows()
        val record = requireNotNull(GameLaunches.forTesting(store).latest())
        assertEquals(latest, record.launchId)
        assertNull(record.returnQuery)
        store.assertVoiceCleared(before)
    }

    @Test fun latestForClearsEveryLegacyVoiceQueryWhenAnotherGameOrSurfaceIsLatest() = withStore { store, _ ->
        val game = uuid(); val other = uuid()
        store.seed(game = game, sequence = 1); store.seed(game = other, sequence = 2)
        val nonvoice = store.seed(game = other, surface = "library", query = "library words", sequence = 3)
        val before = store.rows()
        val record = requireNotNull(GameLaunches.forTesting(store).latestFor(other))
        assertEquals(nonvoice, record.launchId)
        assertEquals("library words", record.returnQuery)
        store.assertVoiceCleared(before)
        assertNull(GameLaunches.forTesting(store).latestFor(game)?.returnQuery)
    }

    @Test fun prepareClearsLegacyVoiceTextAndStillAbandonsTheUndispatchedLaunch() = withStore { store, _ ->
        val stuck = store.seed(state = "preparing", sequence = 1)
        val sent = store.seed(state = "dispatched", sequence = 2)
        val before = store.rows()
        val record = GameLaunches.forTesting(store).prepare(request(surface = "library", query = "kept"), 5_000)
        assertNotEquals(stuck, record.launchId); assertNotEquals(sent, record.launchId)
        val after = store.rows()
        assertEquals(listOf(stuck, sent, record.launchId), after.map { it[0] })
        assertEquals(withoutQuery(before[0]).also { it[STATE] = "abandoned" }, after[0])
        assertEquals(withoutQuery(before[1]), after[1])
        assertEquals(3L, after[2][SEQUENCE])
        assertEquals("kept", after[2][QUERY])
    }

    @Test fun dispatchedKeepsItsOnceOnlyResultAndEveryOtherFieldWhileCleaning() = withStore { store, _ ->
        val launch = store.seed(state = "preparing", sequence = 1)
        store.seed(state = "returned", returned = 3_000, sequence = 2)
        val before = store.rows()
        val launches = GameLaunches.forTesting(store)
        assertTrue(launches.dispatched(launch))
        assertFalse("dispatched once", launches.dispatched(launch))
        val expected = before.map(::withoutQuery).toMutableList()
        expected[0] = expected[0].toMutableList().also { it[STATE] = "dispatched"; it[FAILURE] = null }
        assertEquals(expected, store.rows())
    }

    @Test fun refusedKeepsItsExactFailureStateAndFalseRepeatWhileCleaning() = withStore { store, _ ->
        val launch = store.seed(state = "preparing", sequence = 1)
        store.seed(state = "dispatched", sequence = 2)
        val before = store.rows()
        val launches = GameLaunches.forTesting(store)
        assertTrue(launches.refused(launch, "EmulatorMissing"))
        assertFalse(launches.refused(launch, "EmulatorRefused"))
        assertFalse("a refused launch is never returned to", launches.returned(launch, 9_000))
        val expected = before.map(::withoutQuery).toMutableList()
        expected[0] = expected[0].toMutableList().also { it[STATE] = "refused"; it[FAILURE] = "EmulatorMissing" }
        assertEquals(expected, store.rows())
    }

    @Test fun returnedKeepsItsTimestampQuickReturnAndOnceOnlyResultWhileCleaning() = withStore { store, _ ->
        val game = uuid()
        val launch = store.seed(game = game, state = "dispatched", sequence = 1, created = 10_000)
        store.seed(state = "abandoned", sequence = 2)
        val before = store.rows()
        val launches = GameLaunches.forTesting(store)
        assertTrue(launches.returned(launch, 25_000))
        assertFalse("returned once", launches.returned(launch, 26_000))
        assertTrue(launches.latestFor(game)!!.quickReturn)
        val expected = before.map(::withoutQuery).toMutableList()
        expected[0] = expected[0].toMutableList().also { it[STATE] = "returned"; it[RETURNED] = 25_000L }
        assertEquals(expected, store.rows())
    }

    @Test fun operationsOnMissingLaunchesKeepTheirOrdinaryResultsAndStillClean() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        for (operation in listOf<suspend () -> Any?>({ launches.dispatched(uuid()) }, { launches.refused(uuid(), "EmulatorMissing") },
            { launches.returned(uuid(), 1_000) }, { launches.latestFor(uuid()) })) {
            val sequence = (store.rows().size + 1).toLong()
            store.seed(sequence = sequence)
            val before = store.rows()
            val result = operation()
            assertTrue("$result", result == false || result == null)
            store.assertVoiceCleared(before)
        }
    }

    @Test fun mixedCleanupKeepsEveryOtherColumnNonvoiceRowsAndEmulatorChoices() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val game = uuid()
        launches.choose(game, "retroarch.snes"); launches.choose(game, "snes9x.boot"); launches.choose(uuid(), "duckstation.boot")
        store.seed(game = game, state = "returned", returned = 4_321, sequence = 1, created = 1_111)
        store.seed(surface = "library", query = "library ✓", state = "refused", failure = "NoEmulator", sequence = 2)
        store.seed(surface = "library", query = null, sequence = 3)
        store.seed(state = "refused", failure = "EmulatorRefused", sequence = 4)
        store.seed(query = "", state = "abandoned", sequence = 5)
        store.seed(surface = "Voice", query = "case differs", sequence = 6)
        val before = store.rows(); val choices = store.choices()
        launches.latest()
        store.assertVoiceCleared(before)
        assertEquals("emulator choices and their revisions are untouched", choices, store.choices())
        assertEquals("snes9x.boot", launches.choice(game))
    }

    @Test fun repeatedCleanupAndAReopenedOwnerInventNothingAndStillCleanLaterLegacyRows() = runBlocking {
        val name = name()
        var store = DurableStore.open(context, name)
        try {
            val game = uuid()
            GameLaunches.forTesting(store).choose(game, "retroarch.psp")
            store.seed(state = "dispatched", sequence = 1); store.seed(game = game, state = "returned", returned = 5_000, sequence = 2)
            GameLaunches.forTesting(store).latest()
            val cleaned = store.rows(); val choices = store.choices()
            GameLaunches.forTesting(store).latest(); GameLaunches.forTesting(store).latestFor(game)
            assertEquals("idempotent: no transition, revision or new row", cleaned, store.rows())
            store.close(); store = DurableStore.open(context, name)
            // An older version writes another voice query after the cleanup; no remembered completion lets it through.
            store.seed(state = "dispatched", sequence = 3)
            val before = store.rows()
            assertNotNull(GameLaunches.forTesting(store).latestFor(game))
            store.assertVoiceCleared(before)
            assertEquals(choices, store.choices())
            assertFalse("nothing was relaunched or returned again", GameLaunches.forTesting(store).returned(cleaned[1][0] as String, 9_000))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun aCleanupFailureRollsBackTheWholeJournalOperationAndARetryKeepsEveryIdentity() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val game = uuid()
        launches.choose(game, "retroarch.psp")
        val waiting = store.seed(surface = "library", query = "kept", state = "preparing", sequence = 1)
        val legacy = store.seed(game = game, state = "dispatched", sequence = 2)
        val before = store.rows(); val choices = store.choices()
        store.assetTransaction {
            execSQL("CREATE TRIGGER reject_voice_cleanup BEFORE UPDATE OF returnQuery ON launch_record " +
                "BEGIN SELECT RAISE(ABORT, 'fixture voice cleanup failure'); END")
        }
        for (operation in listOf<suspend () -> Any?>({ launches.prepare(request(surface = "library", query = "new"), 9_000) },
            { launches.latest() }, { launches.latestFor(game) }, { launches.dispatched(waiting) }, { launches.returned(legacy, 9_000) })) {
            val error = runCatching { operation() }.exceptionOrNull()
            assertNotNull("a failed cleanup is never hidden behind a record or result", error)
            assertEquals("the whole operation rolled back", before, store.rows())
        }
        assertEquals(choices, store.choices())
        store.assetTransaction { execSQL("DROP TRIGGER reject_voice_cleanup") }
        val record = launches.prepare(request(surface = "library", query = "new"), 9_000)
        val after = store.rows()
        assertEquals(listOf(waiting, legacy, record.launchId), after.map { it[0] })
        assertEquals("abandoned", after[0][STATE]); assertEquals("kept", after[0][QUERY])
        assertEquals(withoutQuery(before[1]), after[1])
        assertEquals(choices, store.choices())
    }

    @Test fun aFreshVoiceOnlyStoreHasNoCanaryBytesInItsNamedDatabaseFiles() = runBlocking {
        val name = name()
        val store = DurableStore.open(context, name)
        try {
            val launches = GameLaunches.forTesting(store)
            repeat(3) { i ->
                val record = launches.prepare(request(query = "$canary $i"), 1_000L * (i + 1))
                launches.dispatched(record.launchId); launches.returned(record.launchId, 1_000L * (i + 1) + 500)
            }
        } finally { store.close() }
        try {
            // Only this test's own database, bound through the store's own generation API; never a directory scan.
            val active = runCatching { DatabaseGenerations.activeFile(context, name) }.getOrNull()
                ?: throw AssertionError("prerequisite missing: the fixture's active database file could not be bound")
            val previous = runCatching { DatabaseGenerations.previousFile(context, name) }.getOrNull()
            val files = listOfNotNull(active, previous).flatMap { db -> listOf("", "-wal", "-shm", "-journal").map { File(db.path + it) } }
                .filter { it.isFile }
            assertTrue("the active database itself was examined", active in files)
            val needles = listOf("zq-voice-canary-7f3e", canary).map { it.toByteArray(Charsets.UTF_8) }
            for (file in files) {
                val bytes = file.readBytes()
                for (needle in needles) assertFalse("${file.name} holds canary bytes", contains(bytes, needle))
            }
        } finally { deleteTestDatabase(context, name) }
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean =
        (0..haystack.size - needle.size).any { start -> needle.indices.all { haystack[start + it] == needle[it] } }

    private companion object {
        const val COLUMNS = "launchId,gameId,platformId,emulatorPackage,emulatorVersion,route,state,failure,returnSurface,returnQuery," +
            "createdMillis,sequence,returnedMillis"
        const val STATE = 6
        const val FAILURE = 7
        const val SURFACE = 8
        const val QUERY = 9
        const val SEQUENCE = 11
        const val RETURNED = 12
    }
}
