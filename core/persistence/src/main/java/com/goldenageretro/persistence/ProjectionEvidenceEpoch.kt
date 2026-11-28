/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL

/** Derived publication fence only. Callers also need store generation, complete evidence and staged coverage. */
internal object ProjectionEvidenceEpoch : RoomDatabase.Callback() {
    private const val TABLE = "projection_evidence_epoch"
    // Frozen schema34 inventory: later migrations must retain this fingerprint scope.
    private val version34Tables = listOf(
        "platform", "library_root", "library_root_registry", "game_identity", "local_library_identity",
        "content_set", "content_member", "content_track", "scan_generation", "scan_frontier", "scan_observation",
        "scan_descriptor_observation", "scan_descriptor_observation_state", "scan_admission_meta", "scan_admission_checkpoint",
        "scan_publication_receipt", "scan_action", "scan_action_root", "descriptor_batch_root", "descriptor_batch_item",
        "root_scope_relation", "root_reconciliation_provenance", "descriptor_reconciliation_provenance", "reconciliation_outcome",
        "reconciliation_observed_scope", "reconciliation_observed_root", "reconciliation_observed_descriptor", "reconciliation_observed_proof",
        "manual_mapping", "manual_mapping_revision", "classification_proposal", "classification_proposal_candidate",
        "classification_conflict", "classification_conflict_candidate",
    )
    private val version34Definitions: Set<String> = buildSet {
        for (table in version34Tables) for (event in listOf("INSERT", "UPDATE", "DELETE")) {
            add("CREATE TRIGGER projection_evidence_${table}_${event.lowercase()} AFTER $event ON $table BEGIN " +
                "UPDATE $TABLE SET revision=revision+1 WHERE id=1 AND typeof(id)='integer' AND typeof(revision)='integer' " +
                "AND revision>=0 AND revision<9223372036854775807 AND (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))=1; END")
        }
        add("CREATE TRIGGER projection_evidence_guard_insert BEFORE INSERT ON $TABLE " +
            "WHEN typeof(NEW.id)!='integer' OR NEW.id!=1 OR typeof(NEW.revision)!='integer' OR NEW.revision!=0 OR EXISTS (SELECT 1 FROM $TABLE LIMIT 1) " +
            "BEGIN SELECT RAISE(ABORT,'projection evidence clock cannot be replaced'); END")
        add("CREATE TRIGGER projection_evidence_guard_update BEFORE UPDATE ON $TABLE WHEN NOT " +
            "(typeof(OLD.id)='integer' AND OLD.id=1 AND NEW.id=OLD.id AND typeof(NEW.id)='integer' AND typeof(OLD.revision)='integer' " +
            "AND OLD.revision>=0 AND OLD.revision<9223372036854775807 AND typeof(NEW.revision)='integer' AND NEW.revision=OLD.revision+1) " +
            "BEGIN SELECT RAISE(ABORT,'projection evidence clock requires exact successor'); END")
        add("CREATE TRIGGER projection_evidence_guard_delete BEFORE DELETE ON $TABLE BEGIN SELECT RAISE(ABORT,'projection evidence clock cannot be deleted'); END")
    }

    private val version35Definitions = listOf("INSERT", "UPDATE", "DELETE").map { event ->
        "CREATE TRIGGER projection_evidence_local_library_source_identity_${event.lowercase()} AFTER $event ON local_library_source_identity BEGIN " +
            "UPDATE $TABLE SET revision=revision+1 WHERE id=1 AND typeof(id)='integer' AND typeof(revision)='integer' " +
            "AND revision>=0 AND revision<9223372036854775807 AND (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))=1; END"
    }
    // Frozen schema36 dependencies; future additions must get a separate versioned inventory.
    private val version36Tables = listOf("library_preparation", "library_preparation_item", "library_preparation_proof")
    private val version36Definitions = version36Tables.flatMap { table -> listOf("INSERT", "UPDATE", "DELETE").map { event ->
        "CREATE TRIGGER projection_evidence_${table}_${event.lowercase()} AFTER $event ON $table BEGIN " +
            "UPDATE $TABLE SET revision=revision+1 WHERE id=1 AND typeof(id)='integer' AND typeof(revision)='integer' " +
            "AND revision>=0 AND revision<9223372036854775807 AND (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))=1; END"
    } }
    private val version37Definitions = listOf("INSERT", "UPDATE", "DELETE").map { event ->
        "CREATE TRIGGER projection_evidence_library_preparation_proof_claim_${event.lowercase()} AFTER $event ON library_preparation_proof_claim BEGIN " +
            "UPDATE $TABLE SET revision=revision+1 WHERE id=1 AND typeof(id)='integer' AND typeof(revision)='integer' " +
            "AND revision>=0 AND revision<9223372036854775807 AND (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))=1; END"
    }
    // Schema44: reader evidence changes what a projection may conclude, so it is projection evidence.
    private val version44Definitions = listOf("INSERT", "UPDATE", "DELETE").map { event ->
        "CREATE TRIGGER projection_evidence_source_format_evidence_${event.lowercase()} AFTER $event ON source_format_evidence BEGIN " +
            "UPDATE $TABLE SET revision=revision+1 WHERE id=1 AND typeof(id)='integer' AND typeof(revision)='integer' " +
            "AND revision>=0 AND revision<9223372036854775807 AND (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))=1; END"
    }
    private val definitions = version34Definitions + version35Definitions + version36Definitions + version37Definitions + version44Definitions

    private val version34Names = version34Tables.flatMap { table ->
        listOf("insert", "update", "delete").map { "projection_evidence_${table}_$it" }
    } + listOf("projection_evidence_guard_insert", "projection_evidence_guard_update", "projection_evidence_guard_delete")
    val VERSION_34_TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN (${version34Names.joinToString { "'$it'" }})"
    const val VERSION_35_TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN ('projection_evidence_local_library_source_identity_insert','projection_evidence_local_library_source_identity_update','projection_evidence_local_library_source_identity_delete')"
    val VERSION_36_TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN (" +
        version36Tables.flatMap { table -> listOf("insert", "update", "delete").map { "'projection_evidence_${table}_$it'" } }.joinToString(",") + ")"
    const val VERSION_37_TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN ('projection_evidence_library_preparation_proof_claim_insert','projection_evidence_library_preparation_proof_claim_update','projection_evidence_library_preparation_proof_claim_delete')"
    const val VERSION_44_TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN ('projection_evidence_source_format_evidence_insert','projection_evidence_source_format_evidence_update','projection_evidence_source_format_evidence_delete')"
    private const val TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND (name GLOB 'projection_evidence_*' OR tbl_name='projection_evidence_epoch')"
    private val definitionQuery = "SELECT 'main',CASE WHEN length(CAST(sql AS BLOB))<=4096 THEN sql ELSE NULL END FROM $TRIGGER_TABLE " +
        "UNION ALL SELECT 'temp',NULL FROM sqlite_temp_master WHERE type='trigger' AND (name GLOB 'projection_evidence_*' OR tbl_name='$TABLE') LIMIT ${definitions.size + 1}"
    private const val COUNTER_QUERY = "SELECT id,revision,typeof(id),typeof(revision) FROM projection_evidence_epoch ORDER BY id LIMIT 2"

    override fun onCreate(connection: SQLiteConnection) { install(connection) }

    /** Factory/migration only. Opening or reading never reinstalls or repairs this derived metadata. */
    fun install(connection: SQLiteConnection, schemaVersion: Int = 44) {
        require(schemaVersion in 34..37 || schemaVersion == 44)
        connection.execSQL("INSERT INTO $TABLE(id,revision) VALUES (1,0)")
        (version34Definitions + (if (schemaVersion >= 35) version35Definitions else emptyList()) +
            (if (schemaVersion >= 36) version36Definitions else emptyList()) +
            (if (schemaVersion >= 37) version37Definitions else emptyList()) +
            (if (schemaVersion >= 44) version44Definitions else emptyList())).forEach(connection::execSQL)
    }

    /** Additive migration only; never rewrites the prior counter or schema34 trigger definitions. */
    fun installVersion35Triggers(connection: SQLiteConnection) { version35Definitions.forEach(connection::execSQL) }
    fun installVersion36Triggers(connection: SQLiteConnection) { version36Definitions.forEach(connection::execSQL) }
    fun installVersion37Triggers(connection: SQLiteConnection) { version37Definitions.forEach(connection::execSQL) }
    fun installVersion44Triggers(connection: SQLiteConnection) { version44Definitions.forEach(connection::execSQL) }

    suspend fun current(db: PooledConnection): Long? {
        if (!db.usePrepared(definitionQuery, ::validDefinitions)) return null
        return db.usePrepared(COUNTER_QUERY, ::counter)
    }

    internal fun current(connection: SQLiteConnection): Long? {
        if (!connection.prepare(definitionQuery).use(::validDefinitions)) return null
        return connection.prepare(COUNTER_QUERY).use(::counter)
    }

    /** Exact read of an older-schema source, whose trigger inventory is that version's, never a later one. */
    internal fun current(connection: SQLiteConnection, schemaVersion: Int): Long? {
        val expected = definitionsFor(schemaVersion)
        if (!connection.prepare(definitionQuery).use { validDefinitions(it, expected) }) return null
        return connection.prepare(COUNTER_QUERY).use(::counter)
    }

    private fun definitionsFor(schemaVersion: Int): Set<String> {
        require(schemaVersion >= 34)
        return (version34Definitions + (if (schemaVersion >= 35) version35Definitions else emptyList()) +
            (if (schemaVersion >= 36) version36Definitions else emptyList()) +
            (if (schemaVersion >= 37) version37Definitions else emptyList()) +
            (if (schemaVersion >= 44) version44Definitions else emptyList())).toSet()
    }

    private fun validDefinitions(statement: SQLiteStatement): Boolean = validDefinitions(statement, definitions)

    private fun validDefinitions(statement: SQLiteStatement, expected: Set<String>): Boolean {
        val found = hashSetOf<String>()
        while (statement.step()) {
            if (statement.getText(0) != "main" || statement.isNull(1)) return false
            val sql = statement.getText(1)
            if (sql !in expected || !found.add(sql)) return false
        }
        return found.size == expected.size
    }

    private fun counter(statement: SQLiteStatement): Long? {
        if (!statement.step() || statement.getText(2) != "integer" || statement.getText(3) != "integer" || statement.getLong(0) != 1L) return null
        val revision = statement.getLong(1)
        return if (statement.step() || revision !in 0 until Long.MAX_VALUE) null else revision
    }
}
