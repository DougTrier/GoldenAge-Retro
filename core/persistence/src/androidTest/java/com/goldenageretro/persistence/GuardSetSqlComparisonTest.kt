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
import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Baselines480/483 conditional experiments. Frozen schema inputs are never production authority. */
@RunWith(AndroidJUnit4::class)
class GuardSetSqlComparisonTest {
    private data class Spec(val label: String, val selection: String, val table: String, val count: Int,
        val current: suspend (PooledConnection) -> Boolean) {
        val query = "SELECT 'main' AS origin,CASE WHEN length(CAST(sql AS BLOB))<=4096 " +
            "THEN sql ELSE NULL END AS definition FROM $selection UNION ALL SELECT 'temp',NULL FROM " +
            selection.replace("sqlite_master", "sqlite_temp_master") + " LIMIT ${count + 1}"
    }

    private val specs = listOf(
        Spec("provider", ProviderLibraryGuards.TRIGGER_TABLE, "game_library_birth", 6) {
            ProviderLibraryGuards.valid(it)
        },
        Spec("browse", LibraryBrowseEpoch.TRIGGER_TABLE, "library_browse_epoch", 12) {
            LibraryBrowseEpoch.current(it) != null
        },
        Spec("membership", LibraryMembershipEpoch.TRIGGER_TABLE, "library_membership_epoch", 15) {
            LibraryMembershipEpoch.current(it) is MembershipClock.Valid
        },
    )

    @Test fun actualGuardInventoriesFaultsAndBoundedCosts() = runBlocking {
        withLibraryScanFixture { fixture -> fixture.store.assetTransaction { _ ->
            for (spec in specs) {
                assertTrue("independent healthy production prerequisite: ${spec.label}", spec.current(this))
                val definitions = usePrepared("SELECT name,sql FROM ${spec.selection}") {
                    buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
                }
                assertEquals("independent inventory: ${spec.label}", spec.count, definitions.size)
                val expected = definitions.map { it.second }.toSet()
                assertEquals(spec.count, expected.size)
                compare(this, spec.query, expected, true, "${spec.label}:healthy")
                missingFaults(this, spec, expected, definitions)
                extraFaults(this, spec, expected)
                sample(this, spec, expected, false)
                sample(this, spec, expected, true)
                fairSample(this, spec, expected)
            }
        } }
    }

    private suspend fun missingFaults(db: PooledConnection, spec: Spec, expected: Set<String>,
        definitions: List<Pair<String, String>>) {
        for ((name, sql) in definitions) {
            db.execSQL("DROP TRIGGER $name")
            try { refused(db, spec, expected, "missing:$name") }
            finally { db.execSQL(sql) }
            assertTrue("exact missing-definition restoration", spec.current(db))
        }
    }

    @Test fun nullDuplicateByteAndDecodingCasesNeverGainAuthority() = runBlocking {
        withLibraryScanFixture { fixture -> fixture.store.assetTransaction { _ ->
            val spec = specs.last()
            assertTrue(spec.current(this))
            val expected = usePrepared("SELECT sql FROM ${spec.selection}") {
                buildSet { while (it.step()) add(it.getText(0)) }
            }
            assertEquals(15, expected.size)
            execSQL("CREATE TEMP TABLE guard_comparison_input(origin,value)")
            try { decodingCases(this, expected) }
            finally { execSQL("DROP TABLE guard_comparison_input") }
            assertTrue("production guards untouched", spec.current(this))
            additionalDecodingCases(this)
        } }
    }

    /** Retains membership15 above; the same independent byte/coercion oracles also cover provider6/browse12. */
    private suspend fun additionalDecodingCases(db: PooledConnection) {
        db.execSQL("CREATE TEMP TABLE guard_comparison_input(origin,value)")
        try {
            for (spec in specs.dropLast(1)) {
                assertTrue("healthy ${spec.label} prerequisite", spec.current(db))
                val expected = db.usePrepared("SELECT sql FROM ${spec.selection}") {
                    buildSet { while (it.step()) add(it.getText(0)) }
                }
                assertEquals("independent ${spec.label} inventory", spec.count, expected.size)
                decodingCases(db, expected)
                assertTrue("${spec.label} production guards untouched", spec.current(db))
            }
        } finally { db.execSQL("DROP TABLE guard_comparison_input") }
    }

    private suspend fun extraFaults(db: PooledConnection, spec: Spec, expected: Set<String>) {
        val prefix = when (spec.label) {
            "provider" -> "provider_library_guard"
            "browse" -> "library_browse_clock"
            else -> "library_membership_clock"
        }
        val name = "${prefix}_comparison480_extra"
        for ((label, create) in listOf(
            "extra" to "CREATE TRIGGER $name AFTER UPDATE ON ${spec.table} BEGIN SELECT 1; END",
            "temporary" to "CREATE TEMP TRIGGER $name AFTER UPDATE ON ${spec.table} BEGIN SELECT 1; END",
            "oversized" to "CREATE TRIGGER $name AFTER UPDATE ON ${spec.table} " +
                "BEGIN SELECT '${"x".repeat(4097)}'; END",
        )) {
            db.execSQL(create)
            try { refused(db, spec, expected, label) }
            finally { db.execSQL("DROP TRIGGER $name") }
            assertTrue("exact $label restoration", spec.current(db))
        }
        val nameAndSql = db.usePrepared("SELECT name,sql FROM ${spec.selection} LIMIT 1") {
            check(it.step()); it.getText(0) to it.getText(1)
        }
        db.execSQL("DROP TRIGGER ${nameAndSql.first}")
        try {
            db.execSQL("CREATE TRIGGER ${nameAndSql.first} AFTER UPDATE ON ${spec.table} BEGIN SELECT 1; END")
            refused(db, spec, expected, "altered")
        } finally {
            db.execSQL("DROP TRIGGER ${nameAndSql.first}"); db.execSQL(nameAndSql.second)
        }
        assertTrue("exact altered-definition restoration", spec.current(db))
    }

    private suspend fun refused(db: PooledConnection, spec: Spec, expected: Set<String>, label: String) {
        assertEquals("production refuses ${spec.label}:$label", false, spec.current(db))
        compare(db, spec.query, expected, false, "${spec.label}:$label")
        assertEquals("normal read never repairs ${spec.label}:$label", false, spec.current(db))
    }

    private suspend fun decodingCases(db: PooledConnection, expected: Set<String>) {
        val query = "SELECT origin,CASE WHEN length(CAST(value AS BLOB))<=4096 THEN value ELSE NULL END " +
            "AS definition FROM guard_comparison_input LIMIT ${expected.size + 1}"
        val first = expected.first()
        val hex = first.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
        val replacements = listOf(
            "NULL" to "NULL", "number" to "42", "changed-case" to quote(first.lowercase()),
            "whitespace" to quote("$first "), "exact-blob" to "X'$hex'",
            "embedded-NUL" to "CAST(X'${hex}006578747261' AS TEXT)",
            "bad-UTF8" to "CAST(X'ff${hex.drop(2)}' AS TEXT)",
            "overlong-UTF8" to "CAST(X'c183${hex.drop(2)}' AS TEXT)",
            "4096-bytes" to quote("x".repeat(4096)), "4097-bytes" to quote("x".repeat(4097)),
        )
        for ((label, expression) in replacements) {
            seed(db, expected)
            db.execSQL("UPDATE guard_comparison_input SET value=$expression WHERE rowid=1")
            compare(db, query, expected, label == "exact-blob", label)
        }
        for ((label, change) in listOf(
            "empty" to "DELETE FROM guard_comparison_input",
            "missing" to "DELETE FROM guard_comparison_input WHERE rowid=1",
            "duplicate" to "UPDATE guard_comparison_input SET value=${quote(first)} WHERE rowid=2",
            "temporary-origin" to "UPDATE guard_comparison_input SET origin='temp' WHERE rowid=1",
            "extra-NULL" to "INSERT INTO guard_comparison_input VALUES('main',NULL)",
        )) {
            seed(db, expected); db.execSQL(change); compare(db, query, expected, false, label)
        }
        seed(db, expected); compare(db, query, expected, true, "synthetic-healthy")
    }

    private suspend fun seed(db: PooledConnection, expected: Set<String>) {
        db.execSQL("DELETE FROM guard_comparison_input")
        for (definition in expected) db.usePrepared("INSERT INTO guard_comparison_input VALUES('main',?)") {
            it.bindText(1, definition); it.step()
        }
    }

    private suspend fun compare(db: PooledConnection, query: String, expected: Set<String>, valid: Boolean,
        label: String) {
        val original = original(db, query, expected)
        val candidate = candidate(db, query, expected)
        val literal = preparedAggregate(db, aggregateQuery(query, expected, true), emptySet())
        emit("case=$label expected=$valid original=$original candidate=$candidate literal483=$literal")
        assertEquals("independent original expectation: $label", valid, original)
        assertEquals("independent SQL expectation: $label", valid, candidate)
        assertEquals("independent literal expectation: $label", valid, literal)
    }

    /** Exact current row loop; frozen healthy inputs are test data, not a production definition authority. */
    private suspend fun original(db: PooledConnection, query: String, expected: Set<String>): Boolean =
        db.usePrepared(query) {
            val found = hashSetOf<String>()
            while (it.step()) {
                if (it.getText(0) != "main" || it.isNull(1)) return@usePrepared false
                val sql = it.getText(1)
                if (sql !in expected || !found.add(sql)) return@usePrepared false
            }
            found.size == expected.size
        }

    /** One result over the same bounded inner rows. Invalid NULL rows contribute0, not ignored NULL. */
    private suspend fun candidate(db: PooledConnection, query: String, expected: Set<String>): Boolean {
        val parameters = expected.joinToString(",") { "?" }
        val sql = "SELECT CASE WHEN COUNT(*)=? AND COUNT(DISTINCT CAST(definition AS TEXT) COLLATE BINARY)=? " +
            "AND MIN(CASE WHEN origin='main' AND CAST(definition AS TEXT) COLLATE BINARY IN ($parameters) " +
            "THEN 1 ELSE 0 END)=1 THEN 1 ELSE 0 END FROM ($query)"
        return db.usePrepared(sql) {
            it.bindLong(1, expected.size.toLong()); it.bindLong(2, expected.size.toLong())
            expected.forEachIndexed { index, definition -> it.bindText(index + 3, definition) }
            check(it.step()); val valid = it.getLong(0) == 1L; check(!it.step()); valid
        }
    }

    private suspend fun sample(db: PooledConnection, spec: Spec, expected: Set<String>, aggregate: Boolean) {
        val measured = ArrayList<Long>()
        repeat(4) { pass ->
            val started = System.nanoTime()
            repeat(48) {
                val valid = if (aggregate) candidate(db, spec.query, expected) else original(db, spec.query, expected)
                assertTrue("every sampled result retains exact authority", valid)
            }
            val elapsed = System.nanoTime() - started
            if (pass != 0) measured += elapsed
        }
        measured.sort()
        emit("series=${spec.label}:${if (aggregate) "sql" else "decoder"} calls=48 discarded=1 counted=3 " +
            "p50Nanos=${measured[1]} p95Nanos=${measured[2]} maxNanos=${measured[2]} " +
            "scope=guard_set_only_same_small_store threshold=NONE capture=NOT_RUN")
    }

    private fun quote(value: String) = "'${value.replace("'", "''")}'"

    /** Fixed TEST-ONLY expectations; production may only construct this from its immutable code definitions. */
    private fun aggregateQuery(query: String, expected: Set<String>, literal: Boolean): String {
        val values = expected.joinToString(",") { if (literal) quote(it) else "?" }
        return "SELECT CASE WHEN COUNT(*)=${expected.size} AND " +
            "COUNT(DISTINCT CAST(definition AS TEXT) COLLATE BINARY)=${expected.size} AND " +
            "MIN(CASE WHEN origin='main' AND CAST(definition AS TEXT) COLLATE BINARY IN ($values) " +
            "THEN 1 ELSE 0 END)=1 THEN 1 ELSE 0 END FROM ($query)"
    }

    private suspend fun preparedAggregate(db: PooledConnection, sql: String,
        bindings: Set<String>): Boolean = db.usePrepared(sql) {
        bindings.forEachIndexed { index, value -> it.bindText(index + 1, value) }
        check(it.step()); val valid = it.getLong(0) == 1L; check(!it.step()); valid
    }

    /** Prebuild BOTH texts: unlike the old480 prototype, counts are constants and only definitions are bound. */
    private suspend fun fairSample(db: PooledConnection, spec: Spec, expected: Set<String>) {
        for (literal in listOf(false, true)) {
            val query = aggregateQuery(spec.query, expected, literal)
            val bindings = if (literal) emptySet() else expected
            val measured = ArrayList<Long>()
            repeat(4) { pass ->
                val started = System.nanoTime()
                repeat(48) { assertTrue("every fair result retains authority", preparedAggregate(db, query, bindings)) }
                val elapsed = System.nanoTime() - started
                if (pass != 0) measured += elapsed
            }
            measured.sort()
            emit("series483=${spec.label}:${if (literal) "literal" else "bound"} calls=48 discarded=1 counted=3 " +
                "p50Nanos=${measured[1]} p95Nanos=${measured[2]} maxNanos=${measured[2]} " +
                "statementBytes=${query.toByteArray(Charsets.UTF_8).size} prebuilt=true " +
                "scope=guard_set_only_same_small_store threshold=NONE capture=NOT_RUN")
        }
    }

    private fun emit(line: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nGUARD480 $line\n")
        })
    }
}
