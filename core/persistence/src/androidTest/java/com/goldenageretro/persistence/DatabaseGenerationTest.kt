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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseGenerationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.randomUUID()
    private val original = EditCommand(generation, 1, UUID.randomUUID(), "manual",
        listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))

    @Before fun setup() {
        name = "migration-test-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        UpgradeProbe.onStep = {}
    }

    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}
        store.close()
        deleteTestDatabase(context, name)
    }

    private fun legacy(schemaVersion: Int = 1): SQLiteConnection {
        val file = context.getDatabasePath(name)
        requireNotNull(file.parentFile).mkdirs()
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/$schemaVersion.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val db = BundledSQLiteDriver().open(file.path)
        db.execSQL("PRAGMA journal_mode = WAL")
        db.execSQL("PRAGMA synchronous = FULL")
        val tables = schema.getJSONArray("entities")
        for (index in 0 until tables.length()) {
            val table = tables.getJSONObject(index)
            db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
            val indices = table.optJSONArray("indices") ?: org.json.JSONArray()
            for (position in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(position).getString("createSql")
                    .replace("\${TABLE_NAME}", table.getString("tableName")))
            }
        }
        val queries = schema.getJSONArray("setupQueries")
        for (index in 0 until queries.length()) db.execSQL(queries.getString(index))
        db.execSQL("PRAGMA user_version = $schemaVersion")
        db.prepare("INSERT INTO store_meta VALUES (1, ?, 2, 1, 0, 1, 124)").use {
            it.bindText(1, generation.toString()); it.step()
        }
        db.execSQL("INSERT INTO user_field VALUES ('manual.preference.follow', 'global', 'boolean', '0', 1)")
        db.execSQL("INSERT INTO user_field VALUES ('accessibility.reducedMotion', 'global', 'boolean', NULL, 2)")
        db.prepare("INSERT INTO operation_receipt VALUES (?, ?, 1, 1, 124)").use {
            it.bindText(1, original.operationId.toString()); it.bindText(2, original.canonicalDigest()); it.step()
        }
        if (schemaVersion >= 2) {
            db.execSQL("INSERT INTO undo_operation VALUES ('${original.operationId}', 1, ${System.currentTimeMillis()}, 256, 0)")
            db.execSQL("INSERT INTO undo_field VALUES ('${original.operationId}', 'manual.preference.follow', 'global', 'boolean', NULL, 0, 1)")
        }
        if (schemaVersion >= 30) RootRegistryEpoch.install(db)
        if (schemaVersion >= 34) ProjectionEvidenceEpoch.install(db,if(schemaVersion >= 44) 44 else if(schemaVersion >= 38) 37 else schemaVersion)
        if (schemaVersion >= 35) LocalLibraryBindingGuards.install(db)
        if (schemaVersion >= 38) LibraryProjectionEpoch.install(db,if(schemaVersion >= 39) 39 else schemaVersion)
        if (schemaVersion >= 40) LibraryBrowseEpoch.install(db)
        if (schemaVersion >= 42) LibraryGameStateEpoch.install(db)
        return db
    }

    private fun version(file: File): Long = BundledSQLiteDriver().open(file.path).use { db ->
        db.prepare("PRAGMA user_version").use { check(it.step()); it.getLong(0) }
    }

    @Test fun schemaSeventeenSourceIsPreservedWhileSchemaEighteenStartsRootScopeProofsEmpty() = runBlocking {
        legacy(17).close()
        val source = context.getDatabasePath(name)
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 17)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(17L, version(source))
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 17))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM root_scope_relation").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun schemaEighteenSourceIsPreservedWhileSchemaNineteenStartsProvenanceEmpty() = runBlocking {
        legacy(18).close()
        val source = context.getDatabasePath(name)
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 18)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(18L, version(source))
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 18))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM root_reconciliation_provenance").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun schemaNineteenSourceIsPreservedWhileSchemaTwentyAddsDocumentDiscoveryIndex() = runBlocking {
        legacy(19).close()
        val source = context.getDatabasePath(name)
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 19)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(19L, version(source))
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 19))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='index_scan_observation_documentId_generationId'").use { check(it.step()); assertEquals(1L, it.getLong(0)) }
        }
    }

    @Test fun schemaTwentySourceIsPreservedWhileSchemaTwentyOneStartsOutcomesEmptyWithIndexes() = runBlocking {
        legacy(20).close()
        val source = context.getDatabasePath(name)
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 20)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(20L, version(source))
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 20))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM reconciliation_outcome").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name IN ('index_reconciliation_outcome_rootId_outcomeRevision', 'index_reconciliation_outcome_generationId_candidateGameId')").use { check(it.step()); assertEquals(2L, it.getLong(0)) }
        }
    }

    @Test fun schemaTwentyOneSourceIsPreservedWhileSchemaTwentyTwoStartsClassificationHistoryEmpty() = runBlocking {
        legacy(21).close()
        val source = context.getDatabasePath(name)
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 21)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(21L, version(source))
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 21))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM classification_proposal").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name IN ('index_classification_proposal_candidateGameId_outcomeRevision_proposalRevision', 'index_classification_proposal_outcomeKind_proposalRevision')").use { check(it.step()); assertEquals(2L, it.getLong(0)) }
        }
    }

    @Test fun schemaTwentyTwoSourceIsPreservedWhileSchemaTwentyThreeStartsMappingHistoryEmpty() = runBlocking {
        legacy(22).close()
        val source = context.getDatabasePath(name)
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 22)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(22L, version(source))
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 22))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM manual_mapping").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM manual_mapping_revision").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name IN ('index_manual_mapping_sourceRootId_scopeKind_scopeTargetDigest', 'index_manual_mapping_contentSetId', 'index_manual_mapping_revision_mappingId_mappingRevision', 'index_manual_mapping_revision_operationId')").use { check(it.step()); assertEquals(4L, it.getLong(0)) }
        }
    }

    @Test fun schemaTwentyThreeSourceIsPreservedWhileSchemaTwentyFourAddsNullMappingReference() = runBlocking {
        legacy(23).close()
        val source = context.getDatabasePath(name)
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 23)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(23L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes()); assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 23))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM classification_proposal WHERE mappingId IS NOT NULL").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='index_classification_proposal_mappingId_expectedMappingRevision'").use { check(it.step()); assertEquals(1L, it.getLong(0)) }
        }
    }

    @Test fun schemaTwentyFourSourceIsPreservedWhileSchemaTwentyFiveStartsConflictHistoryEmpty() = runBlocking {
        legacy(24).close()
        val source = context.getDatabasePath(name); val bytes = source.readBytes(); val fingerprint = DatabaseGenerations.fingerprint(source, 24)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(24L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active)); assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 24))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM classification_conflict").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM classification_conflict_candidate").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name IN ('index_classification_conflict_candidateGameId_outcomeRevision_conflictRevision', 'index_classification_conflict_reason_conflictRevision', 'index_classification_conflict_mappingId')").use { check(it.step()); assertEquals(3L, it.getLong(0)) }
        }
    }

    @Test fun schemaTwentyFiveSourceIsPreservedWhileSchemaTwentySixStartsTrackEvidenceEmpty() = runBlocking {
        legacy(25).close()
        val source = context.getDatabasePath(name); val bytes = source.readBytes(); val fingerprint = DatabaseGenerations.fingerprint(source, 25)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(25L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active)); assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 25))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM content_track").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='index_content_track_setId_memberOrdinal'").use { check(it.step()); assertEquals(1L, it.getLong(0)) }
        }
    }

    @Test fun schemaTwentySixSourceIsPreservedWhileSchemaTwentySevenStartsDescriptorJournalEmpty() = runBlocking {
        legacy(26).close()
        val source = context.getDatabasePath(name); val bytes = source.readBytes(); val fingerprint = DatabaseGenerations.fingerprint(source, 26)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(26L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active)); assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 26))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM scan_descriptor_observation").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM scan_descriptor_observation_state").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun schemaTwentyEightPreservesLegacyOutcomeAndStartsScopedProvenanceEmpty() = runBlocking {
        val candidate = UUID.randomUUID()
        legacy(28).use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'profile','fixture','root')")
            db.execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision) VALUES ('$generation','root',1,'complete_staged',1,0)")
            db.execSQL("INSERT INTO scan_publication_receipt VALUES ('root','$generation',1,1)")
            db.execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root','$generation',1,1,'legacy-plan',4)")
            db.execSQL("INSERT INTO game_identity VALUES ('$candidate','local_unclassified',NULL,1,0)")
            db.execSQL("INSERT INTO reconciliation_outcome VALUES ('$candidate','root','$generation',1,1,4,'legacy-plan','fingerprint','Recorded',1)")
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes(); val before = DatabaseGenerations.fingerprint(source, 28)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(28L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes()); assertEquals(before, DatabaseGenerations.fingerprint(active, 28))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM descriptor_reconciliation_provenance").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT provenanceDescriptorDocumentId FROM reconciliation_outcome WHERE candidateGameId='$candidate'").use { check(it.step()); assertTrue(it.isNull(0)) }
            val currentFingerprint = DatabaseGenerations.fingerprint(active, 29)
            db.execSQL("UPDATE reconciliation_outcome SET provenanceDescriptorDocumentId='descriptor'")
            assertNotEquals(currentFingerprint, DatabaseGenerations.fingerprint(active, 29))
            assertEquals(before, DatabaseGenerations.fingerprint(active, 28))
        }
    }

    @Test fun schemaTwentyNinePreservesRootsWhileAddingEmptyActionJournalAndExactTriggers() = runBlocking {
        legacy(29).use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'profile','fixture','root')")
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes(); val before = DatabaseGenerations.fingerprint(source, 29)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(29L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes()); assertEquals(before, DatabaseGenerations.fingerprint(active, 29))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT (SELECT COUNT(*) FROM scan_action)+(SELECT COUNT(*) FROM scan_action_root)").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT revision FROM library_root_registry WHERE id=1").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            db.prepare("SELECT COUNT(*) FROM ${RootRegistryEpoch.TRIGGER_TABLE}").use { check(it.step()); assertEquals(3L, it.getLong(0)) }
            val currentFingerprint = DatabaseGenerations.fingerprint(active, 30)
            db.execSQL("DROP TRIGGER library_root_registry_insert")
            assertNotEquals(currentFingerprint, DatabaseGenerations.fingerprint(active, 30))
            assertEquals(before, DatabaseGenerations.fingerprint(active, 29))
        }
    }

    @Test fun schemaThirtyPreservesActionAndSourceWhileAddingEmptyDescriptorProgress() = runBlocking {
        val action = UUID.randomUUID()
        legacy(30).use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'profile','fixture','root')")
            db.execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision) VALUES ('$generation','root',1,'complete_staged',1,0)")
            db.execSQL("INSERT INTO scan_action VALUES ('$action',1,'ready','root',2,1)")
            db.execSQL("INSERT INTO scan_action_root VALUES ('$action','root',1,'available','completed','$generation',1)")
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val before = DatabaseGenerations.fingerprint(source, 30)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(30L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes()); assertEquals(before, DatabaseGenerations.fingerprint(active, 30))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.prepare("SELECT (SELECT COUNT(*) FROM descriptor_batch_root)+(SELECT COUNT(*) FROM descriptor_batch_item)").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            val empty = DatabaseGenerations.fingerprint(active, 31)
            db.execSQL("INSERT INTO descriptor_batch_root VALUES ('$action','root','$generation',1,1,NULL,'open',1)")
            val rooted = DatabaseGenerations.fingerprint(active, 31)
            assertNotEquals(empty, rooted)
            db.execSQL("INSERT INTO descriptor_batch_item VALUES ('$action','root','opaque','${"a".repeat(64)}','Cue','Unresolved','InvalidStructure',NULL,NULL,1)")
            assertNotEquals(rooted, DatabaseGenerations.fingerprint(active, 31))
            assertEquals(before, DatabaseGenerations.fingerprint(active, 30))
            for (sql in listOf("DELETE FROM descriptor_batch_root", "DELETE FROM scan_action_root", "DELETE FROM scan_generation")) {
                fails { db.execSQL(sql) }
            }
            db.prepare("SELECT COUNT(*) FROM descriptor_batch_item").use { check(it.step()); assertEquals(1L, it.getLong(0)) }
            db.prepare("PRAGMA foreign_key_check").use { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun schemaThirtyOnePreservesOutcomesAndStartsObservedDependenciesEmpty() = runBlocking {
        val action = UUID.randomUUID(); val candidate = UUID.randomUUID(); val peerGeneration = UUID.randomUUID()
        legacy(31).use { db ->
            for ((root, gen) in listOf("a" to generation, "b" to peerGeneration)) {
                db.execSQL("INSERT INTO library_root VALUES ('$root',NULL,'content://fixture/tree/$root','available',1,'profile','fixture','$root')")
                db.execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision) VALUES ('$gen','$root',1,'complete_staged',1,0)")
            }
            db.execSQL("INSERT INTO scan_action VALUES ('$action',2,'ready','b',3,1)")
            db.execSQL("INSERT INTO game_identity VALUES ('$candidate','local_unclassified',NULL,1,0)")
            db.execSQL("INSERT INTO reconciliation_outcome VALUES ('$candidate','a','$generation',1,1,1,'legacy-plan','legacy-fingerprint','Recorded',1,'disc')")
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val before = DatabaseGenerations.fingerprint(source, 31)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(31L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes()); assertEquals(before, DatabaseGenerations.fingerprint(active, 31))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.prepare("SELECT evidenceVersion,planDigest,assemblyFingerprint FROM reconciliation_outcome WHERE candidateGameId='$candidate'").use {
                check(it.step()); assertEquals(1L, it.getLong(0)); assertEquals("legacy-plan", it.getText(1)); assertEquals("legacy-fingerprint", it.getText(2))
            }
            for (table in listOf("reconciliation_observed_scope", "reconciliation_observed_root", "reconciliation_observed_descriptor", "reconciliation_observed_proof"))
                db.prepare("SELECT COUNT(*) FROM $table").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            val mutations = listOf(
                "UPDATE reconciliation_outcome SET evidenceVersion=2",
                "INSERT INTO reconciliation_observed_scope VALUES ('$candidate','$action',3,2,3,'disc',1,2,2,1)",
                "INSERT INTO reconciliation_observed_root VALUES ('$candidate','a','$generation',1,1,'profile','fixture','a')",
                "INSERT INTO reconciliation_observed_root VALUES ('$candidate','b','$peerGeneration',1,1,'profile','fixture','b')",
                "INSERT INTO reconciliation_observed_descriptor VALUES ('$candidate','a','disc','observation','Cue','bytes','relationship')",
                "INSERT INTO reconciliation_observed_descriptor VALUES ('$candidate','b','disc','observation','Cue','bytes','relationship')",
                "INSERT INTO reconciliation_observed_proof VALUES ('$candidate','a','b','Equal','ProviderValidated',1,1,1)",
            )
            for (sql in mutations) {
                val prior = DatabaseGenerations.fingerprint(active, 32)
                db.execSQL(sql)
                assertNotEquals(prior, DatabaseGenerations.fingerprint(active, 32))
                assertEquals(before, DatabaseGenerations.fingerprint(active, 31))
            }
            for (sql in listOf("DELETE FROM reconciliation_outcome", "DELETE FROM reconciliation_observed_scope",
                "DELETE FROM reconciliation_observed_root WHERE rootId='a'", "DELETE FROM reconciliation_observed_root WHERE rootId='b'",
                "DELETE FROM scan_action", "DELETE FROM library_root", "DELETE FROM scan_generation",
                "INSERT INTO reconciliation_observed_descriptor VALUES ('$candidate','missing','disc','o','Cue','b','r')")) fails { db.execSQL(sql) }
            db.prepare("PRAGMA foreign_key_check").use { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun schemaThirtyTwoPreservesEvidenceAndLeavesLogicalBindingsEmpty() = runBlocking {
        val candidate = UUID.randomUUID()
        legacy(32).use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'profile','fixture','root')")
            db.execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision) VALUES ('$generation','root',1,'complete_staged',1,0)")
            db.execSQL("INSERT INTO game_identity VALUES ('$candidate','local_unclassified',NULL,1,0)")
            db.execSQL("INSERT INTO reconciliation_outcome VALUES ('$candidate','root','$generation',1,1,1,'preserved-plan','preserved-outcome','Recorded',1,'disc',1)")
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val before = DatabaseGenerations.fingerprint(source, 32)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(32L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertArrayEquals(bytes, source.readBytes()); assertEquals(before, DatabaseGenerations.fingerprint(active, 32))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.prepare("SELECT COUNT(*) FROM local_library_identity").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            val logical = UUID.randomUUID()
            db.execSQL("INSERT INTO game_identity VALUES ('$logical','local_library',NULL,1,0)")
            val prior = DatabaseGenerations.fingerprint(active, 33)
            db.execSQL("INSERT INTO local_library_identity VALUES ('profile','fixture','disc','$logical','$candidate',1)")
            assertNotEquals(prior, DatabaseGenerations.fingerprint(active, 33))
            val saved = DatabaseGenerations.fingerprint(active, 33)
            db.execSQL("UPDATE local_library_identity SET bindingRevision=2")
            assertNotEquals(saved, DatabaseGenerations.fingerprint(active, 33))
            fails { db.execSQL("DELETE FROM reconciliation_outcome WHERE candidateGameId='$candidate'") }
            fails { db.execSQL("DELETE FROM game_identity WHERE gameId='$logical'") }
            fails { db.execSQL("INSERT INTO local_library_identity VALUES ('profile','fixture','other','$logical','$candidate',1)") }
            db.prepare("PRAGMA foreign_key_check").use { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun schemaThirtyThreePreservesSourceAndAddsOnlyAFreshGuardedEvidenceClock() = runBlocking {
        legacy(33).use { db ->
            db.execSQL("INSERT INTO platform VALUES ('preserved-platform',1)")
            db.execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'profile','fixture','root')")
        }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val before=DatabaseGenerations.fingerprint(source,33)
        store.snapshot()
        val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(33L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes()); assertEquals(before,DatabaseGenerations.fingerprint(active,33))
        assertEquals(0L,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        val clockBefore=DatabaseGenerations.fingerprint(active,34)
        store.assetTransaction { execSQL("UPDATE projection_evidence_epoch SET revision=1 WHERE id=1") }
        assertNotEquals(clockBefore,DatabaseGenerations.fingerprint(active,34))
        assertEquals(before,DatabaseGenerations.fingerprint(active,33))
        val definitionsBefore=DatabaseGenerations.fingerprint(active,34)
        store.assetTransaction { execSQL("CREATE TRIGGER projection_evidence_future_insert AFTER INSERT ON platform BEGIN SELECT 1; END") }
        assertNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        assertEquals(definitionsBefore,DatabaseGenerations.fingerprint(active,34))
        store.assetTransaction { execSQL("DROP TRIGGER projection_evidence_future_insert") }
        assertEquals(1L,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        store.assetTransaction { execSQL("DROP TRIGGER projection_evidence_platform_insert") }
        assertNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        assertNotEquals(definitionsBefore,DatabaseGenerations.fingerprint(active,34))
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaThirtyFourPreservesBindingsCounterAndOldFingerprintsWithEmptyAlternativeBirths() = runBlocking {
        val candidate=UUID.randomUUID(); val logical=UUID.randomUUID()
        var epoch=-1L
        legacy(34).use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'profile','fixture','root')")
            db.execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision) VALUES ('$generation','root',1,'complete_staged',1,0)")
            db.execSQL("INSERT INTO game_identity VALUES ('$candidate','local_unclassified',NULL,1,0)")
            db.execSQL("INSERT INTO game_identity VALUES ('$logical','local_library',NULL,1,0)")
            db.execSQL("INSERT INTO reconciliation_outcome VALUES ('$candidate','root','$generation',1,1,1,'plan','outcome','Recorded',1,'disc',1)")
            db.execSQL("INSERT INTO local_library_identity VALUES ('profile','fixture','disc','$logical','$candidate',1)")
            db.prepare("SELECT revision FROM projection_evidence_epoch").use { check(it.step()); epoch=it.getLong(0) }
        }
        assertTrue(epoch>0)
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(33..34).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(34L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active)); assertArrayEquals(bytes,source.readBytes())
        for ((version,fingerprint) in old) assertEquals(fingerprint,DatabaseGenerations.fingerprint(active,version))
        assertEquals(epoch,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        assertTrue(store.assetTransaction { LocalLibraryBindingGuards.current(this) })
        store.assetTransaction {
            usePrepared("SELECT gameId,firstCandidateGameId,bindingRevision FROM local_library_identity") {
                check(it.step()); assertEquals(logical.toString(),it.getText(0)); assertEquals(candidate.toString(),it.getText(1)); assertEquals(1L,it.getLong(2))
            }
            usePrepared("SELECT COUNT(*) FROM local_library_source_identity") { check(it.step()); assertEquals(0L,it.getLong(0)) }
        }
        val guardBefore=DatabaseGenerations.fingerprint(active,35)
        store.assetTransaction { execSQL("DROP TRIGGER local_library_binding_guard_source_insert") }
        assertFalse(store.assetTransaction { LocalLibraryBindingGuards.current(this) })
        assertNotEquals(guardBefore,DatabaseGenerations.fingerprint(active,35))
        assertEquals(old[34],DatabaseGenerations.fingerprint(active,34))
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaThirtyFiveFingerprintRetainsBinaryBirthBytesWithAnExactBound() = runBlocking {
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        val game=UUID.randomUUID()
        store.assetTransaction {
            execSQL("INSERT INTO game_identity VALUES ('$game','local_library',NULL,1,0)")
            execSQL("INSERT INTO local_library_source_identity VALUES ('profile','fixture','file','$game',X'00ff80','opaque-fixture',1)")
        }
        val old=DatabaseGenerations.fingerprint(active,34)
        val before=DatabaseGenerations.fingerprint(active,35)
        suspend fun origin(value: String) = store.assetTransaction {
            // Isolate payload fingerprinting from the counter; restore the exact trigger before comparing.
            val sql=usePrepared("SELECT sql FROM sqlite_master WHERE name='projection_evidence_local_library_source_identity_update'") { check(it.step()); it.getText(0) }
            execSQL("DROP TRIGGER projection_evidence_local_library_source_identity_update")
            execSQL("UPDATE local_library_source_identity SET origin=$value")
            execSQL(sql)
        }
        origin("X'00ff81'")
        assertEquals(old,DatabaseGenerations.fingerprint(active,34))
        assertNotEquals(before,DatabaseGenerations.fingerprint(active,35))
        origin("zeroblob(${LocalLibraryBindingGuards.MAX_ORIGIN_BYTES})")
        assertEquals(64,DatabaseGenerations.fingerprint(active,35).length)
        origin("zeroblob(${LocalLibraryBindingGuards.MAX_ORIGIN_BYTES+1})")
        fails { DatabaseGenerations.fingerprint(active,35) }
        assertEquals(old,DatabaseGenerations.fingerprint(active,34))
    }

    @Test fun schemaThirtyFivePreservesSourceBirthsAndCounterWithEmptyPreparation() = runBlocking {
        val logical = UUID.randomUUID()
        var epoch = -1L
        legacy(35).use { db ->
            db.execSQL("INSERT INTO game_identity VALUES ('$logical','local_library',NULL,1,0)")
            db.execSQL("INSERT INTO local_library_source_identity VALUES ('profile','fixture','ordinary','$logical',X'00ff80','retained-binary-fixture',1)")
            db.prepare("SELECT revision FROM projection_evidence_epoch").use { check(it.step()); epoch=it.getLong(0) }
        }
        assertTrue(epoch > 0)
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val before = (33..35).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active = DatabaseGenerations.activeFile(context,name)
        assertEquals(35L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active)); assertArrayEquals(bytes,source.readBytes())
        for ((version,fingerprint) in before) assertEquals(fingerprint,DatabaseGenerations.fingerprint(active,version))
        assertEquals(epoch,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        store.assetTransaction {
            for (table in listOf("library_preparation","library_preparation_item","library_preparation_proof")) {
                usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); assertEquals(0L,it.getLong(0)) }
            }
            usePrepared("SELECT gameId,hex(origin),originDigest,bindingRevision FROM local_library_source_identity") {
                check(it.step()); assertEquals(logical.toString(),it.getText(0)); assertEquals("00FF80",it.getText(1))
                assertEquals("retained-binary-fixture",it.getText(2)); assertEquals(1L,it.getLong(3))
            }
            usePrepared("SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name GLOB 'projection_evidence_*'") {
                // 120 through schema37, plus the three schema44 source_format_evidence triggers.
                check(it.step()); assertEquals(120L+3L,it.getLong(0))
            }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun preparationTablesRetainExactForeignKeysAndIndexedAttemptPages() = runBlocking {
        val fixture = seedPreparation()
        for (sql in listOf(
            "UPDATE library_preparation SET currentRootId='missing'",
            "UPDATE library_preparation SET currentGenerationId='missing'",
            "UPDATE library_preparation_item SET ownerRootId='missing'",
            "UPDATE library_preparation_item SET gameId='missing'",
            "UPDATE library_preparation_item SET generationId='missing'",
            "UPDATE library_preparation_proof SET secondRootId='missing'",
            "DELETE FROM library_preparation",
            "DELETE FROM scan_action_root WHERE rootId='first'",
        )) fails { store.assetTransaction { execSQL(sql) } }
        store.assetTransaction {
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
            for (index in listOf("index_library_preparation_attemptId",
                "index_library_preparation_item_actionId_attemptId_rootId_documentId",
                "index_library_preparation_proof_actionId_attemptId_firstRootId_secondRootId")) {
                usePrepared("SELECT 1 FROM sqlite_master WHERE type='index' AND name=?") { it.bindText(1,index); assertTrue(it.step()) }
            }
            usePrepared("SELECT attemptId,currentRootId,currentGenerationId FROM library_preparation") {
                check(it.step()); assertEquals(fixture.second,it.getText(0)); assertEquals("first",it.getText(1)); assertEquals(fixture.third,it.getText(2))
            }
            usePrepared("SELECT kind,reason,gameId,ownerRootId FROM library_preparation_item") {
                check(it.step()); assertEquals("directory",it.getText(0)); assertTrue(it.isNull(1)); assertTrue(it.isNull(2)); assertTrue(it.isNull(3))
            }
        }
    }

    @Test fun schemaThirtySixFingerprintIncludesEveryPreparationTableAndOnlyItsNewTriggerScope() = runBlocking {
        seedPreparation()
        val active = DatabaseGenerations.activeFile(context,name)
        val old = (33..35).associateWith { DatabaseGenerations.fingerprint(active,it) }
        for ((table,change) in listOf(
            "library_preparation" to "preparationRevision=preparationRevision+1",
            "library_preparation_item" to "kind='unresolved',reason='OwnershipUnresolved'",
            "library_preparation_proof" to "proofKind='Failed'",
        )) {
            val before = DatabaseGenerations.fingerprint(active,36)
            store.assetTransaction {
                val name = "projection_evidence_${table}_update"
                val sql = usePrepared("SELECT sql FROM sqlite_master WHERE name=?") { it.bindText(1,name); check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER $name"); execSQL("UPDATE $table SET $change"); execSQL(sql)
            }
            assertNotEquals(before,DatabaseGenerations.fingerprint(active,36))
            for ((version,fingerprint) in old) assertEquals(fingerprint,DatabaseGenerations.fingerprint(active,version))
        }
        val before = DatabaseGenerations.fingerprint(active,36)
        store.assetTransaction { execSQL("DROP TRIGGER projection_evidence_library_preparation_proof_delete") }
        assertNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        assertNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        assertNotEquals(before,DatabaseGenerations.fingerprint(active,36))
        for ((version,fingerprint) in old) assertEquals(fingerprint,DatabaseGenerations.fingerprint(active,version))
    }

    @Test fun schemaThirtySixPreservesPreparationHistoryAndAddsOnlyEmptyClaims() = runBlocking {
        val action = UUID.randomUUID(); val attempt = UUID.randomUUID(); val scan = UUID.randomUUID(); val logical = UUID.randomUUID()
        var epoch = -1L
        legacy(36).use { db ->
            db.execSQL("INSERT INTO game_identity VALUES ('$logical','local_library',NULL,1,0)")
            db.execSQL("INSERT INTO local_library_source_identity VALUES ('profile','fixture','ordinary','$logical',X'00ff80','retained-binary-fixture',1)")
            db.execSQL("INSERT INTO scan_action VALUES ('$action',0,'ready',NULL,1,1)")
            for (root in listOf("first","second")) {
                db.execSQL("INSERT INTO library_root VALUES ('$root',NULL,'content://fixture/tree/$root','available',1,'profile','fixture','$root')")
                db.execSQL("INSERT INTO scan_action_root VALUES ('$action','$root',1,'available','pending',NULL,NULL)")
            }
            db.execSQL("INSERT INTO scan_generation VALUES ('$scan','first',1,'complete_staged',1,'content://fixture/tree/first','profile','fixture','first',0,NULL)")
            db.execSQL("INSERT INTO library_preparation VALUES ('$action','$attempt','$generation',0,1,1,0,1,'observations',NULL,'first','$scan',1,1,NULL,2,0,0,0,0,0)")
            db.execSQL("INSERT INTO library_preparation_item VALUES ('$action','first','directory','$attempt','$scan','directory',1,1,NULL,NULL,NULL)")
            db.execSQL("INSERT INTO library_preparation_proof VALUES ('$action','first','second','$attempt','Unknown','Unsupported',1,1,NULL)")
            db.prepare("SELECT revision FROM projection_evidence_epoch").use { check(it.step()); epoch=it.getLong(0) }
        }
        assertTrue(epoch > 0)
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val before = (1..36).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active = DatabaseGenerations.activeFile(context,name)
        assertEquals(36L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for ((version,fingerprint) in before) assertEquals("schema$version",fingerprint,DatabaseGenerations.fingerprint(active,version))
        assertEquals(epoch,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM library_preparation_proof_claim") { check(it.step()); assertEquals(0L,it.getLong(0)) }
            for (table in listOf("library_preparation","library_preparation_item","library_preparation_proof","local_library_source_identity")) {
                usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); assertEquals(1L,it.getLong(0)) }
            }
            usePrepared("SELECT hex(origin) FROM local_library_source_identity") { check(it.step()); assertEquals("00FF80",it.getText(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun proofClaimsEnforcePairAttemptIdentityAndRestrictiveParents() = runBlocking {
        val (action,attempt) = seedPreparation(); val claim = UUID.randomUUID().toString()
        store.assetTransaction {
            execSQL("INSERT INTO library_root VALUES ('third',NULL,'content://fixture/tree/third','available',1,'profile','fixture','third')")
            execSQL("INSERT INTO scan_action_root VALUES ('$action','third',1,'available','pending',NULL,NULL)")
            execSQL("INSERT INTO library_preparation_proof_claim VALUES ('$action','first','second','$attempt','$claim')")
            // Isolate the new claim's parent restrictions from completed rows' independent FKs.
            execSQL("DELETE FROM library_preparation_item"); execSQL("DELETE FROM library_preparation_proof")
        }
        for (sql in listOf(
            "INSERT INTO library_preparation_proof_claim VALUES ('$action','first','second','${UUID.randomUUID()}','${UUID.randomUUID()}')",
            "INSERT INTO library_preparation_proof_claim VALUES ('$action','first','third','$attempt','${UUID.randomUUID()}')",
            "INSERT INTO library_preparation_proof_claim VALUES ('$action','first','third','${UUID.randomUUID()}','$claim')",
            "UPDATE library_preparation_proof_claim SET actionId='missing'",
            "UPDATE library_preparation_proof_claim SET firstRootId='missing'",
            "UPDATE library_preparation_proof_claim SET secondRootId='missing'",
            "DELETE FROM library_preparation",
            "DELETE FROM scan_action_root WHERE rootId='first'",
            "DELETE FROM scan_action_root WHERE rootId='second'",
        )) fails { store.assetTransaction { execSQL(sql) } }
        val before = store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
        store.close(); store=DurableStore.open(context,name)
        assertEquals(before,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        store.assetTransaction {
            usePrepared("SELECT actionId,firstRootId,secondRootId,attemptId,claimId FROM library_preparation_proof_claim") {
                check(it.step()); assertEquals(action,it.getText(0)); assertEquals("first",it.getText(1)); assertEquals("second",it.getText(2))
                assertEquals(attempt,it.getText(3)); assertEquals(claim,it.getText(4)); assertFalse(it.step())
            }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
            execSQL("DELETE FROM library_preparation_proof_claim")
            execSQL("DELETE FROM library_preparation")
            execSQL("DELETE FROM scan_action_root")
        }
    }

    @Test fun schemaThirtySevenFingerprintCoversEveryClaimFieldAndOnlyNewTriggerScope() = runBlocking {
        val (action,attempt) = seedPreparation(); val alternate = UUID.randomUUID().toString()
        store.assetTransaction {
            execSQL("INSERT INTO scan_action SELECT '$alternate',registryRevision,phase,afterRootId,actionRevision,NULL FROM scan_action WHERE actionId='$action'")
            execSQL("INSERT INTO scan_action_root SELECT '$alternate',rootId,availabilityRevision,availability,phase,requestedGenerationId,receiptRevision FROM scan_action_root WHERE actionId='$action'")
            execSQL("INSERT INTO library_preparation SELECT '$alternate','${UUID.randomUUID()}',ownerGeneration,registryRevision,actionRevision,nextScanSequence,evidenceRevision,preparationRevision,phase,afterRootId,currentRootId,currentGenerationId,currentRootAvailabilityRevision,currentReceiptRevision,afterDocumentId,capturedRootCount,completedRootCount,observationCount,boundCount,directoryCount,unresolvedCount FROM library_preparation WHERE actionId='$action'")
            execSQL("INSERT INTO library_preparation_proof_claim VALUES ('$action','first','second','$attempt','${UUID.randomUUID()}')")
        }
        val active = DatabaseGenerations.activeFile(context,name)
        val old = (1..36).associateWith { DatabaseGenerations.fingerprint(active,it) }
        for (change in listOf("actionId='$alternate'","firstRootId='second'","secondRootId='first'",
            "attemptId='${UUID.randomUUID()}'","claimId='${UUID.randomUUID()}'")) {
            val before = DatabaseGenerations.fingerprint(active,37)
            store.assetTransaction {
                val name = "projection_evidence_library_preparation_proof_claim_update"
                val sql = usePrepared("SELECT sql FROM sqlite_master WHERE name=?") { it.bindText(1,name); check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER $name"); execSQL("UPDATE library_preparation_proof_claim SET $change"); execSQL(sql)
            }
            assertNotEquals(change,before,DatabaseGenerations.fingerprint(active,37))
            for ((version,fingerprint) in old) assertEquals("schema$version",fingerprint,DatabaseGenerations.fingerprint(active,version))
        }
        for (event in listOf("insert","update","delete")) {
            val before = DatabaseGenerations.fingerprint(active,37)
            val name = "projection_evidence_library_preparation_proof_claim_$event"
            val original = store.assetTransaction {
                val sql = usePrepared("SELECT sql FROM sqlite_master WHERE name=?") { it.bindText(1,name); check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER $name"); sql
            }
            assertNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            assertNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            assertNotEquals(before,DatabaseGenerations.fingerprint(active,37))
            for ((version,fingerprint) in old) assertEquals("schema$version",fingerprint,DatabaseGenerations.fingerprint(active,version))
            store.assetTransaction { execSQL(original) }
            assertNotNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            assertEquals(before,DatabaseGenerations.fingerprint(active,37))
        }
    }

    @Test fun schemaThirtySevenAddsOnlyEmptyPublicationAndPreservesAllEarlierFingerprints() = runBlocking {
        val action = UUID.randomUUID(); val attempt = UUID.randomUUID(); val scan = UUID.randomUUID(); val logical = UUID.randomUUID()
        var epoch = -1L
        legacy(37).use { db ->
            db.execSQL("INSERT INTO game_identity VALUES ('$logical','local_library',NULL,1,0)")
            db.execSQL("INSERT INTO local_library_source_identity VALUES ('profile','fixture','ordinary','$logical',X'00ff80','retained-binary-fixture',1)")
            db.execSQL("INSERT INTO scan_action VALUES ('$action',0,'ready',NULL,1,1)")
            for (root in listOf("first", "second")) {
                db.execSQL("INSERT INTO library_root VALUES ('$root',NULL,'content://fixture/tree/$root','available',1,'profile','fixture','$root')")
                db.execSQL("INSERT INTO scan_action_root VALUES ('$action','$root',1,'available','pending',NULL,NULL)")
            }
            db.execSQL("INSERT INTO scan_generation VALUES ('$scan','first',1,'complete_staged',1,'content://fixture/tree/first','profile','fixture','first',0,NULL)")
            db.execSQL("INSERT INTO library_preparation VALUES ('$action','$attempt','$generation',0,1,1,0,1,'observations',NULL,'first','$scan',1,1,NULL,2,0,0,0,0,0)")
            db.execSQL("INSERT INTO library_preparation_proof_claim VALUES ('$action','first','second','$attempt','${UUID.randomUUID()}')")
            epoch = requireNotNull(ProjectionEvidenceEpoch.current(db,37))
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val old = (1..37).associateWith { DatabaseGenerations.fingerprint(source, it) }
        store.snapshot(); val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(37L, version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(), version(active)); assertArrayEquals(bytes, source.readBytes())
        for ((version, fingerprint) in old) assertEquals("schema$version", fingerprint, DatabaseGenerations.fingerprint(active, version))
        assertTrue(epoch > 0); assertEquals(epoch, store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        assertEquals(0L, store.assetTransaction { LibraryProjectionEpoch.current(this) })
        store.assetTransaction {
            for (table in publicationTables.filter { it != "library_projection_epoch" }) {
                usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); assertEquals(table, 0L, it.getLong(0)) }
            }
            usePrepared("SELECT hex(origin) FROM local_library_source_identity") { check(it.step()); assertEquals("00FF80", it.getText(0)) }
            usePrepared("SELECT COUNT(*) FROM library_preparation_proof_claim") { check(it.step()); assertEquals(1L, it.getLong(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/38.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        assertEquals(67, schema.getJSONArray("entities").length())
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun publicationParentsAndHeadRemainRestrictiveWithoutChangingSourceClock() = runBlocking {
        seedPublication()
        val epoch = store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
        assertEquals(7L, store.assetTransaction { LibraryProjectionEpoch.current(this) })
        fails { store.assetTransaction {
            val columns = usePrepared("PRAGMA table_info(library_projection_build)") {
                buildList { while (it.step()) add(it.getText(1)) }
            }
            val copy = columns.joinToString(",") { if (it == "buildId") "'${UUID.randomUUID()}'" else it }
            execSQL("INSERT INTO library_projection_build SELECT $copy FROM library_projection_build")
        } }
        assertEquals(7L, store.assetTransaction { LibraryProjectionEpoch.current(this) })
        store.assetTransaction {
            val columns = usePrepared("PRAGMA table_info(library_projection_build)") {
                buildList { while (it.step()) add(it.getText(1)) }
            }
            repeat(2) {
                val copy = columns.joinToString(",") {
                    when (it) { "buildId" -> "'${UUID.randomUUID()}'"; "activeSlot" -> "NULL"; "phase" -> "'abandoned'"; else -> it }
                }
                execSQL("INSERT INTO library_projection_build SELECT $copy FROM library_projection_build WHERE activeSlot=1")
            }
            usePrepared("SELECT COUNT(*) FROM library_projection_build WHERE activeSlot IS NULL") { check(it.step()); assertEquals(2L, it.getLong(0)) }
        }
        assertEquals(9L, store.assetTransaction { LibraryProjectionEpoch.current(this) })
        for (sql in listOf(
            "UPDATE library_projection_build SET actionId='missing'", "UPDATE library_projection_build SET priorBuildId='missing'",
            "UPDATE library_projection_root SET rootId='missing'", "UPDATE library_projection_root SET generationId='missing'",
            "UPDATE library_projection_input SET documentId='missing'", "UPDATE library_projection_input SET ownerRootId='missing'",
            "UPDATE library_projection_input SET gameId='missing'", "UPDATE library_projection_entry SET gameId='missing'",
            "UPDATE library_projection_entry SET candidateGameId='missing'", "UPDATE library_projection_entry SET candidateGameId=gameId", "UPDATE library_projection_entry SET platformId='missing'",
            "UPDATE library_projection_entry SET documentId='missing'", "UPDATE library_projection_entry SET generationId='missing'",
            "UPDATE library_projection_coverage SET childCandidateGameId=parentGameId", "UPDATE library_projection_coverage SET targetGameId='missing'", "UPDATE library_projection_coverage SET childCandidateGameId='missing'",
            "UPDATE library_projection_count SET buildId='missing'", "UPDATE library_projection_head SET buildId='missing'",
            "INSERT INTO library_projection_head SELECT * FROM library_projection_head", "DELETE FROM library_projection_build",
            "DELETE FROM library_projection_root", "DELETE FROM library_projection_input", "DELETE FROM library_projection_entry",
            "DELETE FROM scan_observation", "DELETE FROM game_identity",
        )) {
            fails { store.assetTransaction { execSQL(sql) } }
            assertEquals(sql, 9L, store.assetTransaction { LibraryProjectionEpoch.current(this) })
            assertEquals(sql, epoch, store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        }
        store.close(); store = DurableStore.open(context, name); store.snapshot()
        assertEquals(9L, store.assetTransaction { LibraryProjectionEpoch.current(this) })
        assertEquals(epoch, store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        store.assetTransaction { usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) } }
    }

    @Test fun schemaThirtyEightFingerprintIncludesEveryOutputFieldAndFrozenTrigger() = runBlocking {
        seedPublication()
        val active = DatabaseGenerations.activeFile(context, name)
        store.close()
        val old = (1..37).associateWith { DatabaseGenerations.fingerprint(active, it) }
        BundledSQLiteDriver().open(active.path).use { db ->
            // Deliberately malformed disposable rows test fingerprint coverage, not writer eligibility.
            db.execSQL("PRAGMA foreign_keys=OFF")
            val triggers = db.prepare("SELECT name,sql FROM ${LibraryProjectionEpoch.VERSION_38_TRIGGER_TABLE} ORDER BY name").use {
                buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
            }
            assertEquals(24, triggers.size)
            triggers.forEach { db.execSQL("DROP TRIGGER ${it.first}") }
            val withoutTriggers = DatabaseGenerations.fingerprint(active, 38)
            for (table in publicationTables) {
                val columns = db.prepare("PRAGMA table_info($table)").use { buildList { while (it.step()) add(it.getText(1) to it.getText(2)) } }
                for ((column, type) in columns.filter { it.first != "projectionVersion" }) {
                    val original = db.prepare("SELECT quote($column) FROM $table").use { check(it.step()); it.getText(0) }
                    val replacement = if (type == "INTEGER") "COALESCE($column,0)+2" else "COALESCE($column,'')||'changed'"
                    db.execSQL("UPDATE $table SET $column=$replacement")
                    assertNotEquals("$table.$column", withoutTriggers, DatabaseGenerations.fingerprint(active, 38))
                    db.execSQL("UPDATE $table SET $column=$original")
                    assertEquals(withoutTriggers, DatabaseGenerations.fingerprint(active, 38))
                }
            }
            triggers.forEach { db.execSQL(it.second) }
            val complete = DatabaseGenerations.fingerprint(active, 38)
            for ((name, sql) in triggers) {
                db.execSQL("DROP TRIGGER $name")
                assertNull(LibraryProjectionEpoch.current(db))
                assertNotEquals(name, complete, DatabaseGenerations.fingerprint(active, 38))
                db.execSQL(sql); assertEquals(complete, DatabaseGenerations.fingerprint(active, 38))
            }
            for ((version, fingerprint) in old) assertEquals("schema$version", fingerprint, DatabaseGenerations.fingerprint(active, version))
        }
    }

    @Test fun schemaThirtyEightSnapshotAndBothClocksSurviveSelectionMigration() = runBlocking {
        val action=UUID.randomUUID(); val attempt=UUID.randomUUID(); val scan=UUID.randomUUID()
        val build=UUID.randomUUID(); val logical=UUID.randomUUID()
        var sourceEpoch=-1L; var outputEpoch=-1L
        legacy(38).use { db ->
            db.execSQL("INSERT INTO scan_action VALUES ('$action',0,'ready',NULL,1,1)")
            db.execSQL("INSERT INTO library_root VALUES ('old',NULL,'content://fixture/tree/old','available',1,'profile','fixture','old')")
            db.execSQL("INSERT INTO scan_generation VALUES ('$scan','old',1,'complete_staged',1,'content://fixture/tree/old','profile','fixture','old',0,NULL)")
            db.execSQL("INSERT INTO scan_observation VALUES ('$scan','entry','old','text/plain','entry',1,1,0,NULL,'')")
            db.execSQL("INSERT INTO game_identity VALUES ('$logical','local_library',NULL,1,0)")
            db.execSQL("INSERT INTO local_library_source_identity VALUES ('profile','fixture','entry','$logical',X'00ff80','retained-binary-fixture',1)")
            db.execSQL("INSERT INTO library_projection_build VALUES ('$build','$generation','$action','$attempt',1,0,1,0,1,NULL,0,7,7,'published',NULL,NULL,NULL,NULL,NULL,NULL,1,1,1,0,0,1,1)")
            db.execSQL("INSERT INTO library_projection_root VALUES ('$build','old','$scan',1,1,'available','replace')")
            db.execSQL("INSERT INTO library_projection_input VALUES ('$build','old','entry','$scan',1,1,'bound',NULL,'$logical','old')")
            db.execSQL("INSERT INTO library_projection_entry VALUES ('$build','$logical','old','entry','$scan',NULL,'visible','NeedsPlatform',NULL,NULL,NULL,0,NULL)")
            db.execSQL("INSERT INTO library_projection_count VALUES ('$build','all','',1,0,1,0)")
            db.execSQL("INSERT INTO library_projection_count VALUES ('$build','review','',0,0,0,0)")
            db.execSQL("INSERT INTO library_projection_head VALUES ('local_library','$build',1)")
            sourceEpoch=requireNotNull(ProjectionEvidenceEpoch.current(db,38))
            outputEpoch=requireNotNull(LibraryProjectionEpoch.current(db,38))
        }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val fingerprints=(1..38).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(38L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active)); assertArrayEquals(bytes,source.readBytes())
        for((version,value) in fingerprints) assertEquals("schema$version",value,DatabaseGenerations.fingerprint(active,version))
        store.assetTransaction {
            assertEquals(sourceEpoch,ProjectionEvidenceEpoch.current(this)); assertEquals(outputEpoch,LibraryProjectionEpoch.current(this))
            val old=requireNotNull(LibraryProjectionQueries.read(this,build))
            assertEquals(1L,old.projectionVersion); assertEquals("published",old.phase)
            assertEquals(LibraryProjectionHeadRow("local_library",build.toString(),1),LibraryProjectionQueries.head(this))
            assertEquals(1L,LibraryProjectionCounts.read(this,build.toString(),"all")?.entryCount)
            usePrepared("SELECT hex(origin) FROM local_library_source_identity") { check(it.step()); assertEquals("00FF80",it.getText(0)) }
            for(table in listOf("library_projection_selection","library_projection_selected_coverage")) {
                usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); assertEquals(0L,it.getLong(0)) }
            }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        store.close(); store=DurableStore.open(context,name)
        assertEquals(outputEpoch,store.assetTransaction { LibraryProjectionEpoch.current(this) })
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun selectionReferencesPinExactBaseEntriesAndCoverageWithoutTouchingSourceClock() = runBlocking {
        val (build,game)=seedSelection()
        val output=store.assetTransaction { LibraryProjectionEpoch.current(this) }
        val source=store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
        for(sql in listOf(
            "UPDATE library_projection_selection SET buildId='missing'",
            "UPDATE library_projection_selection SET originBuildId='missing'",
            "UPDATE library_projection_selection SET gameId='missing'",
            "UPDATE library_projection_selected_coverage SET buildId='missing'",
            "UPDATE library_projection_selected_coverage SET parentGameId='missing'",
            "UPDATE library_projection_selected_coverage SET targetGameId='missing'",
            "UPDATE library_projection_selected_coverage SET originBuildId='missing'",
            "UPDATE library_projection_selected_coverage SET ordinal=999",
            "DELETE FROM library_projection_entry", "DELETE FROM library_projection_coverage",
            "DELETE FROM library_projection_selection", "DELETE FROM library_projection_build"
        )) {
            fails { store.assetTransaction { execSQL(sql) } }
            assertEquals(sql,output,store.assetTransaction { LibraryProjectionEpoch.current(this) })
            assertEquals(sql,source,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        }
        store.assetTransaction {
            execSQL("UPDATE library_projection_selected_coverage SET targetGameId=NULL")
            execSQL("DELETE FROM library_projection_selected_coverage")
            execSQL("DELETE FROM library_projection_selection")
            assertEquals(requireNotNull(output)+3,LibraryProjectionEpoch.current(this))
            assertEquals(source,ProjectionEvidenceEpoch.current(this))
            usePrepared("SELECT buildId,gameId FROM library_projection_entry") { check(it.step()); assertEquals(build,it.getText(0)); assertEquals(game,it.getText(1)) }
        }
    }

    @Test fun schemaThirtyNineSourceIsPreservedAndBrowseStartsUnpublished() = runBlocking {
        legacy(39).close()
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..39).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(39L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active)); assertArrayEquals(bytes,source.readBytes())
        for((version,value) in old) assertEquals("schema$version",value,DatabaseGenerations.fingerprint(active,version))
        store.assetTransaction {
            assertEquals(0L,LibraryBrowseEpoch.current(this))
            for(table in listOf("library_browse_build","library_browse_entry","library_browse_head"))
                usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); assertEquals(0L,it.getLong(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        store.close(); store=DurableStore.open(context,name)
        assertEquals(0L,store.assetTransaction { LibraryBrowseEpoch.current(this) })
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortySourceIsPreservedWhilePlatformIndexesAreAdded() = runBlocking {
        legacy(40).close()
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..40).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(40L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name IN ('index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable','index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId')").use {
                check(it.step()); assertEquals(2L,it.getLong(0))
            }
            db.prepare("PRAGMA foreign_key_check").use { assertFalse(it.step()) }
            val current=DatabaseGenerations.fingerprint(active,41)
            db.execSQL("DROP INDEX index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId")
            assertNotEquals(current,DatabaseGenerations.fingerprint(active,41))
            assertEquals(old.getValue(40),DatabaseGenerations.fingerprint(active,40))
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortyOneSourceAndEveryPriorFingerprintSurviveEmptyUserStateMigration() = runBlocking {
        legacy(41).close()
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..41).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(41L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        assertEquals(0L,store.assetTransaction { LibraryGameStateEpoch.current(this) })
        BundledSQLiteDriver().open(active.path).use { db ->
            for(table in listOf("library_game_state","library_game_state_receipt","library_game_state_undo"))
                db.prepare("SELECT COUNT(*) FROM $table").use { check(it.step()); assertEquals(0L,it.getLong(0)) }
            db.prepare("PRAGMA foreign_key_check").use { assertFalse(it.step()) }
            val current=DatabaseGenerations.fingerprint(active,42)
            db.execSQL("DROP TRIGGER library_game_state_clock_insert")
            assertNotEquals(current,DatabaseGenerations.fingerprint(active,42))
            assertEquals(old.getValue(41),DatabaseGenerations.fingerprint(active,41))
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortyTwoPreservesUserChoiceAndEveryPriorFingerprintWhileCountsStartEmpty() = runBlocking {
        val game=UUID.randomUUID().toString()
        legacy(42).use { db ->
            db.execSQL("INSERT INTO game_identity VALUES ('$game','local_library',NULL,1,0)")
            db.execSQL("INSERT INTO library_game_state VALUES ('$game',1,0,1,1,0,1)")
        }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..42).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(42L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            assertEquals(1L,LibraryGameStateEpoch.current(this))
            usePrepared("SELECT favorite,hidden,identityLinkRevision FROM library_game_state WHERE gameId=?") {
                it.bindText(1,game); assertTrue(it.step()); assertEquals(1L,it.getLong(0))
                assertEquals(0L,it.getLong(1)); assertEquals(1L,it.getLong(2)); assertFalse(it.step())
            }
            usePrepared("SELECT COUNT(*) FROM library_browse_choice_count") {
                assertTrue(it.step()); assertEquals(0L,it.getLong(0))
            }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        store.close(); store=DurableStore.open(context,name)
        assertEquals(1L,store.assetTransaction { LibraryGameStateEpoch.current(this) })
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortyThreePreservesEveryFingerprintAndRegistryInstallKeepsExistingPlatforms() = runBlocking {
        legacy(43).use { db ->
            db.execSQL("INSERT INTO platform VALUES ('android',1)")
            // A pre-existing row with another version must survive the registry install untouched.
            db.execSQL("INSERT INTO platform VALUES ('gameboy',7)")
        }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..43).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(43L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            assertNotNull(ProjectionEvidenceEpoch.current(this))
            usePrepared("SELECT COUNT(*) FROM source_format_evidence") { assertTrue(it.step()); assertEquals(0L,it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM platform") { assertTrue(it.step()); assertEquals(2L,it.getLong(0)) }
        }
        val before=store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
        val first=PlatformRegistry.install(store) as PlatformRegistryInstallResult.Installed
        assertEquals(PlatformRegistry.PLATFORM_IDS - "gameboy",first.inserted)
        assertEquals(listOf("gameboy"),first.preserved)
        // Registry rows are projection evidence; installing them advances the clock, before any capture.
        assertTrue(store.assetTransaction { ProjectionEvidenceEpoch.current(this) }!! > before!!)
        val second=PlatformRegistry.install(store) as PlatformRegistryInstallResult.Installed
        assertEquals(emptyList<String>(),second.inserted)
        store.assetTransaction {
            usePrepared("SELECT platformId,registryVersion FROM platform ORDER BY platformId") {
                val rows=buildList { while(it.step()) add(it.getText(0) to it.getLong(1)) }
                assertEquals((listOf("android" to 1L,"gameboy" to 7L)+(PlatformRegistry.PLATFORM_IDS-"gameboy")
                    .map { id -> id to PlatformRegistry.INTRODUCED.getValue(id).toLong() }).sortedBy { r -> r.first },rows)
            }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun laterRegistriesAddOnlyMissingPlatformsBesideAnInstalledVersionOne() = runBlocking {
        // Exactly the rows a registry version 1 install wrote (PLATFORM-EVIDENCE Part A).
        val versionOne=listOf("gameboy","gameboy-advance","gameboy-color","nes","nintendo-64","super-nintendo")
        legacy(44).use { db -> for(id in versionOne) db.execSQL("INSERT INTO platform VALUES ('$id',1)") }
        store.snapshot()
        val installed=PlatformRegistry.install(store) as PlatformRegistryInstallResult.Installed
        assertEquals(PlatformRegistry.PLATFORM_IDS-versionOne.toSet(),installed.inserted)
        assertEquals(emptyList<String>(),installed.preserved)
        store.assetTransaction {
            usePrepared("SELECT platformId,registryVersion FROM platform ORDER BY platformId") {
                val rows=buildList { while(it.step()) add(it.getText(0) to it.getLong(1)) }
                // Earlier rows keep version 1; each later row carries the version that introduced it (mega-drive 2,
                // the shipped table 3); the alias `genesis` is never a row of its own.
                assertEquals(PlatformRegistry.PLATFORM_IDS.map { id -> id to (if(id in versionOne) 1L else PlatformRegistry.INTRODUCED.getValue(id).toLong()) }
                    .sortedBy { r -> r.first },rows)
                assertEquals(2L,rows.toMap()["mega-drive"]); assertEquals(3L,rows.toMap()["playstation"])
            }
            assertTrue(PlatformRegistry.registered(this,"mega-drive"))
            assertFalse(PlatformRegistry.registered(this,"genesis"))
        }
    }

    @Test fun schemaFortyFourPreservesEveryFingerprintWhileArrangementsStartEmpty() = runBlocking {
        legacy(44).use { db -> db.execSQL("INSERT INTO platform VALUES ('gameboy',1)") }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..44).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(44L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM display_arrangement") { assertTrue(it.step()); assertEquals(0L,it.getLong(0)) }
            assertNotNull(ProjectionEvidenceEpoch.current(this))
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortyFivePreservesEveryFingerprintWhileRootLabelsStartEmpty() = runBlocking {
        legacy(45).use { db -> db.execSQL("INSERT INTO platform VALUES ('gameboy',1)") }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..45).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(45L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM scan_root_label") { assertTrue(it.step()); assertEquals(0L,it.getLong(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFiftyPreservesEveryFingerprintWhileEvidenceStampsStartEmpty() = runBlocking {
        legacy(50).use { db -> db.execSQL("INSERT INTO platform VALUES ('gameboy',1)") }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..50).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(50L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            // An upgraded library has no stamps, so its first rescan derives every entry (IMPLEMENTATION-BASELINE-48).
            usePrepared("SELECT COUNT(*) FROM library_projection_entry_evidence") { assertTrue(it.step()); assertEquals(0L,it.getLong(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortyNinePreservesEveryFingerprintWhileFolderScopesStartEmpty() = runBlocking {
        legacy(49).use { db -> db.execSQL("INSERT INTO platform VALUES ('gameboy',1)") }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..49).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(49L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            // An upgraded library scans whole folders and covers none until a folder is ticked or proven (baseline 34).
            for(table in listOf("library_root_include","library_root_cover","scan_generation_include","scan_action_fresh","scan_rate","library_clear","library_clear_game_state","library_clear_mapping"))
                usePrepared("SELECT COUNT(*) FROM $table") { assertTrue(it.step()); assertEquals(table,0L,it.getLong(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortyEightPreservesEveryFingerprintWhilePublicationBasisStartsEmpty() = runBlocking {
        legacy(48).use { db -> db.execSQL("INSERT INTO platform VALUES ('gameboy',1)") }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..48).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(48L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            // An upgraded library has no basis yet, so its first rescan always rebuilds (IMPLEMENTATION-BASELINE-32).
            usePrepared("SELECT COUNT(*) FROM library_publication_basis") { assertTrue(it.step()); assertEquals(0L,it.getLong(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortySevenPreservesEveryFingerprintWhileDisputeAnswersStartEmpty() = runBlocking {
        legacy(47).use { db -> db.execSQL("INSERT INTO platform VALUES ('gameboy',1)") }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..47).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(47L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM mapping_dispute_ack") { assertTrue(it.step()); assertEquals(0L,it.getLong(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    @Test fun schemaFortySixPreservesEveryFingerprintAndExistingMappingsHaveNoExtension() = runBlocking {
        legacy(46).use { db -> db.execSQL("INSERT INTO platform VALUES ('gameboy',1)") }
        val source=context.getDatabasePath(name); val bytes=source.readBytes()
        val old=(1..46).associateWith { DatabaseGenerations.fingerprint(source,it) }
        store.snapshot(); val active=DatabaseGenerations.activeFile(context,name)
        assertEquals(46L,version(source)); assertEquals(DatabaseGenerations.VERSION.toLong(),version(active))
        assertArrayEquals(bytes,source.readBytes())
        for((schema,value) in old) assertEquals("schema$schema",value,DatabaseGenerations.fingerprint(active,schema))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM pragma_table_info('manual_mapping') WHERE name='extension' AND \"notnull\"=0") { assertTrue(it.step()); assertEquals(1L,it.getLong(0)) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        assertArrayEquals(bytes,source.readBytes())
    }

    /**
     * Baseline 13 regression. Before automatic retirement, superseded generations accumulated and the next
     * upgrade refused with DatabaseRecoveryRequired once four existed: the lockout observed on the API 37 AVD.
     */
    @Test fun superseededGenerationsAreRetiredSoRepeatedUpgradesNeverLockTheStoreOut() = runBlocking {
        legacy(44).use { db -> db.execSQL("INSERT INTO platform VALUES ('gameboy',1)") }
        val historical = context.getDatabasePath(name)
        val historicalBytes = historical.readBytes()
        val historicalFingerprint = DatabaseGenerations.fingerprint(historical, 44)
        store.snapshot(); store.close()
        assertArrayEquals(historicalBytes, historical.readBytes())
        assertEquals(historicalFingerprint, DatabaseGenerations.fingerprint(historical, 44))
        val root = DatabaseGenerations.directory(context, name)
        fun generations() = root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("g-") }.map { it.name }.toSet()
        var manifest = DatabaseGenerations.readManifest(java.io.File(root, "active.record"))
        assertEquals(setOf("g-${manifest.active}", "g-${requireNotNull(manifest.previous)}"), generations())
        // Three leftovers from earlier upgrades, exactly the backlog that used to lock the store.
        repeat(3) {
            val leftover = java.io.File(root, "g-${UUID.randomUUID()}"); assertTrue(leftover.mkdir())
            DatabaseGenerations.database(root, manifest.active).copyTo(java.io.File(leftover, "database.db"))
        }
        assertEquals(5, generations().size)
        // Stage the genuine retained44 file; a partial DROP list cannot reconstruct its schema or data.
        val closedActive = DatabaseGenerations.database(root, manifest.active)
        assertEquals(historicalFingerprint, DatabaseGenerations.fingerprint(closedActive, 44))
        val wal = File(closedActive.path + "-wal")
        assertTrue("no live WAL may survive fixture replacement", !wal.exists() || wal.length() == 0L)
        val replacement = context.getDatabasePath("$name-fixture44")
        assertFalse(replacement.exists())
        try {
            historical.copyTo(replacement)
            assertArrayEquals(historicalBytes, replacement.readBytes())
            assertEquals(44L, version(replacement))
            assertEquals(historicalFingerprint, DatabaseGenerations.fingerprint(replacement, 44))
            java.nio.file.Files.move(replacement.toPath(), closedActive.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            // Raw verification can create WAL/SHM: never leave fixture-only files in a generation's inventory.
            context.deleteDatabase(replacement.name)
        }
        assertArrayEquals(historicalBytes, closedActive.readBytes())
        assertArrayEquals(historicalBytes, historical.readBytes())
        val before = DatabaseGenerations.fingerprint(closedActive, 44)
        assertEquals(5, generations().size)
        store = DurableStore.open(context, name)
        store.snapshot()
        manifest = DatabaseGenerations.readManifest(java.io.File(root, "active.record"))
        val active = DatabaseGenerations.database(root, manifest.active)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(before, DatabaseGenerations.fingerprint(active, 44))
        assertArrayEquals(historicalBytes, historical.readBytes())
        assertEquals(FieldState(false, 1), store.snapshot().fields[SettingKey.ManualFollow])
        assertTrue(store.edit(original) is EditResult.Durable)
        // Only the current database and one verified backup of the previous version remain.
        if (generations().size != 2) {
            val files = generations().sorted().associateWith { File(root, it).list().orEmpty().sorted() }
            val inspected = runCatching { GenerationRetirement.inspect(context, name) }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("stream", "SCHEMA44_FIXTURE_481 files=$files inspection=$inspected\n")
            })
        }
        assertEquals(setOf("g-${manifest.active}", "g-${requireNotNull(manifest.previous)}"), generations())
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM platform WHERE platformId='gameboy'") { assertTrue(it.step()); assertEquals(1L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM display_arrangement") { assertTrue(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun userStateClockTracksOnlyStateMutationsAndRejectsCounterDamage() = runBlocking {
        store.snapshot()
        val game=UUID.randomUUID().toString()
        store.assetTransaction {
            assertEquals(0L,LibraryGameStateEpoch.current(this))
            execSQL("INSERT INTO game_identity VALUES ('$game','local_library',NULL,1,0)")
            execSQL("INSERT INTO library_game_state VALUES ('$game',1,NULL,1,1,0,1)")
            assertEquals(1L,LibraryGameStateEpoch.current(this))
            execSQL("INSERT INTO library_game_state_receipt VALUES ('${UUID.randomUUID()}','$game','digest','favorite',1,0,1,1,1,64)")
            assertEquals(1L,LibraryGameStateEpoch.current(this))
            val operation=UUID.randomUUID()
            execSQL("INSERT INTO undo_operation VALUES ('$operation',1,1,64,0)")
            execSQL("INSERT INTO library_game_state_undo VALUES ('$operation','$game','favorite',NULL,0,1,1)")
            execSQL("DELETE FROM undo_operation WHERE operationId='$operation'")
            usePrepared("SELECT COUNT(*) FROM library_game_state_undo WHERE operationId=?") {
                it.bindText(1,operation.toString()); check(it.step()); assertEquals(0L,it.getLong(0))
            }
            assertEquals(1L,LibraryGameStateEpoch.current(this))
            execSQL("UPDATE library_game_state SET hidden=0,hiddenRevision=1,stateRevision=2 WHERE gameId='$game'")
            assertEquals(2L,LibraryGameStateEpoch.current(this))
            usePrepared("SELECT favorite,hidden,favoriteRevision,hiddenRevision,stateRevision FROM library_game_state WHERE gameId=?") {
                it.bindText(1,game); check(it.step())
                assertEquals(1L,it.getLong(0)); assertEquals(0L,it.getLong(1))
                assertEquals(1L,it.getLong(2)); assertEquals(1L,it.getLong(3))
                assertEquals(2L,it.getLong(4))
            }
            execSQL("DELETE FROM library_game_state WHERE gameId='$game'")
            assertEquals(3L,LibraryGameStateEpoch.current(this))
        }
        fails { store.assetTransaction { execSQL("UPDATE library_game_state_epoch SET revision=500 WHERE id=1") } }
        fails { store.assetTransaction { execSQL("DELETE FROM library_game_state_epoch") } }
        assertEquals(3L,store.assetTransaction { LibraryGameStateEpoch.current(this) })
    }

    @Test fun browseRowsKeepSourceAndPublicationClocksIndependent() = runBlocking {
        val (sourceBuild,game)=seedSelection()
        val browse=UUID.randomUUID().toString()
        val source=store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
        val publication=store.assetTransaction { LibraryProjectionEpoch.current(this) }
        val generationId=store.assetTransaction { usePrepared("SELECT generationId FROM library_projection_entry WHERE buildId=?") {
            it.bindText(1,sourceBuild); check(it.step()); it.getText(0) } }
        store.assetTransaction {
            execSQL("INSERT INTO library_browse_build VALUES ('$browse','$generation','$sourceBuild',1,'en-US','icu-fixture',1,'building',1,NULL,1,0,0,0,0,0)")
            execSQL("INSERT INTO library_browse_entry VALUES ('$browse','$game','$sourceBuild','$generationId','entry',NULL,'NeedsPlatform',0,'entry','source-label','entry','E',0,X'656E747279')")
            assertEquals(2L,LibraryBrowseEpoch.current(this))
            assertEquals(browse,LibraryBrowseQueries.active(this)?.browseId)
            assertEquals(browse,LibraryBrowseQueries.read(this,UUID.fromString(browse))?.browseId)
            assertEquals(source,ProjectionEvidenceEpoch.current(this))
            assertEquals(publication,LibraryProjectionEpoch.current(this))
            for(index in listOf("index_library_browse_entry_browseId_unknownOrder_sortKey_gameId",
                "index_library_browse_entry_browseId_alphaGroup_unknownOrder_sortKey_gameId",
                "index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable",
                "index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId"))
                usePrepared("SELECT 1 FROM sqlite_master WHERE type='index' AND name=?") {
                    it.bindText(1,index); assertTrue(it.step()) }
            usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        val active=DatabaseGenerations.activeFile(context,name)
        val prior39=DatabaseGenerations.fingerprint(active,39)
        val prior40=DatabaseGenerations.fingerprint(active,40)
        fails { store.assetTransaction { execSQL("UPDATE library_browse_entry SET originBuildId='missing'") } }
        fails { store.assetTransaction { execSQL("UPDATE library_browse_entry SET sourceGenerationId='missing'") } }
        store.assetTransaction { execSQL("UPDATE library_browse_entry SET sortKey=X'656E74727932'") }
        assertEquals(prior39,DatabaseGenerations.fingerprint(active,39))
        assertNotEquals(prior40,DatabaseGenerations.fingerprint(active,40))
        assertEquals(3L,store.assetTransaction { LibraryBrowseEpoch.current(this) })
        assertEquals(source,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        assertEquals(publication,store.assetTransaction { LibraryProjectionEpoch.current(this) })
    }

    @Test fun schemaThirtyNineFingerprintIncludesEverySelectionFieldAndNewTriggerOnly() = runBlocking {
        seedSelection(); val active=DatabaseGenerations.activeFile(context,name); store.close()
        BundledSQLiteDriver().open(active.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=OFF")
            val triggers=db.prepare("SELECT name,sql FROM sqlite_master WHERE name GLOB 'library_projection_clock_*' ORDER BY name").use {
                buildList { while(it.step()) add(it.getText(0) to it.getText(1)) }
            }
            assertEquals(30,triggers.size); triggers.forEach { db.execSQL("DROP TRIGGER ${it.first}") }
            val previous=(1..38).associateWith { DatabaseGenerations.fingerprint(active,it) }
            val original=DatabaseGenerations.fingerprint(active,39)
            for(table in listOf("library_projection_selection","library_projection_selected_coverage","library_projection_build")) {
                val columns=db.prepare("PRAGMA table_info($table)").use {
                    buildList { while(it.step()) if(table!="library_projection_build" || it.getText(1)=="projectionVersion") add(it.getText(1) to it.getText(2)) }
                }
                for((column,type) in columns) {
                    val old=db.prepare("SELECT quote($column) FROM $table").use { check(it.step()); it.getText(0) }
                    val change=if(type=="INTEGER") "COALESCE($column,0)+2" else "COALESCE($column,'')||'changed'"
                    db.execSQL("UPDATE $table SET $column=$change")
                    assertNotEquals("$table.$column",original,DatabaseGenerations.fingerprint(active,39))
                    for((version,value) in previous) assertEquals("$table.$column schema$version",value,DatabaseGenerations.fingerprint(active,version))
                    db.execSQL("UPDATE $table SET $column=$old"); assertEquals(original,DatabaseGenerations.fingerprint(active,39))
                }
            }
            triggers.forEach { db.execSQL(it.second) }
            val complete=DatabaseGenerations.fingerprint(active,39)
            val old=(1..38).associateWith { DatabaseGenerations.fingerprint(active,it) }
            val added=triggers.filter { "_library_projection_selection_" in it.first || "_library_projection_selected_coverage_" in it.first }
            assertEquals(6,added.size)
            for((trigger,sql) in added) {
                db.execSQL("DROP TRIGGER $trigger"); assertNull(LibraryProjectionEpoch.current(db))
                assertNotEquals(trigger,complete,DatabaseGenerations.fingerprint(active,39))
                for((version,value) in old) assertEquals("$trigger schema$version",value,DatabaseGenerations.fingerprint(active,version))
                db.execSQL(sql); assertEquals(complete,DatabaseGenerations.fingerprint(active,39))
            }
        }
    }

    @Test fun unsupportedProjectionFormatCannotBeConsumedAsLegacy() = runBlocking {
        seedPublication()
        for(format in listOf("3","0","'bad'")) {
            store.assetTransaction { execSQL("UPDATE library_projection_build SET projectionVersion=$format") }
            val build=store.assetTransaction { usePrepared("SELECT buildId FROM library_projection_build") { check(it.step()); UUID.fromString(it.getText(0)) } }
            val p=LibraryProjectionProgress.forStore(store)
            assertEquals(LibraryProjectionResult.Ineligible,p.inspect(build)); p.close()
        }
    }

    /** Structural selected references only; no format2 writer/publication is claimed by this fixture. */
    private suspend fun seedSelection(): Pair<String,String> {
        seedPublication()
        return store.assetTransaction {
            val ids=usePrepared("SELECT buildId,gameId FROM library_projection_entry") { check(it.step()); it.getText(0) to it.getText(1) }
            val (build,game)=ids
            val source=ProjectionEvidenceEpoch.current(this); val output=requireNotNull(LibraryProjectionEpoch.current(this))
            val changes=usePrepared("SELECT total_changes()") { check(it.step()); it.getLong(0) }
            execSQL("INSERT INTO library_projection_selection VALUES ('$build','$game','$build','retained','ReplacementIncomplete',0,1,NULL)")
            execSQL("INSERT INTO library_projection_selected_coverage VALUES ('$build','$game',0,'$build','$game')")
            assertEquals(source,ProjectionEvidenceEpoch.current(this)); assertEquals(output+2,LibraryProjectionEpoch.current(this))
            assertEquals(changes+4,usePrepared("SELECT total_changes()") { check(it.step()); it.getLong(0) })
            ids
        }
    }

    private val publicationTables = listOf("library_projection_epoch", "library_projection_build", "library_projection_root",
        "library_projection_input", "library_projection_entry", "library_projection_coverage", "library_projection_count", "library_projection_head")

    /** Structural schema fixture only. Direct inserts do not create qualified publication authority. */
    private suspend fun seedPublication() {
        val (action, attempt, scan) = seedPreparation()
        val build = UUID.randomUUID(); val logical = UUID.randomUUID()
        store.assetTransaction {
            execSQL("INSERT INTO game_identity VALUES ('$logical','local_library',NULL,1,0)")
            execSQL("INSERT INTO scan_observation VALUES ('$scan','entry','first','text/plain','entry',1,1,0,NULL,'')")
        }
        val source = store.assetTransaction { ProjectionEvidenceEpoch.current(this) }
        store.assetTransaction {
            val before = usePrepared("SELECT total_changes()") { check(it.step()); it.getLong(0) }
            execSQL("INSERT INTO library_projection_build VALUES ('$build','$generation','$action','$attempt',1,0,1,0,1,NULL,0,1,1,'roots',1,NULL,NULL,NULL,NULL,NULL,0,0,0,0,0,0,1,1)")
            execSQL("INSERT INTO library_projection_root VALUES ('$build','first','$scan',1,1,'available','replace')")
            execSQL("INSERT INTO library_projection_input VALUES ('$build','first','entry','$scan',1,1,'bound',NULL,'$logical','first')")
            execSQL("INSERT INTO library_projection_entry VALUES ('$build','$logical','first','entry','$scan',NULL,'visible','NeedsPlatform',NULL,NULL,NULL,0,NULL)")
            execSQL("INSERT INTO library_projection_coverage VALUES ('$build','$logical',0,'entry','$logical',NULL,'member',0)")
            execSQL("INSERT INTO library_projection_count VALUES ('$build','all','',1,0,1,0)")
            execSQL("INSERT INTO library_projection_head VALUES ('local_library','$build',1)")
            assertEquals(before + 14, usePrepared("SELECT total_changes()") { check(it.step()); it.getLong(0) })
            assertEquals(source, ProjectionEvidenceEpoch.current(this))
            assertEquals(7L, LibraryProjectionEpoch.current(this))
        }
    }

    /** Schema fixture only; these direct rows are not a qualified preparation writer or ownership proof. */
    private suspend fun seedPreparation(): Triple<String,String,String> {
        val action = UUID.randomUUID().toString(); val attempt = UUID.randomUUID().toString()
        val firstGeneration = UUID.randomUUID().toString(); val secondGeneration = UUID.randomUUID().toString()
        store.assetTransaction {
            execSQL("INSERT INTO scan_action VALUES ('$action',0,'ready',NULL,1,1)")
            for ((root,scan) in listOf("first" to firstGeneration,"second" to secondGeneration)) {
                execSQL("INSERT INTO library_root VALUES ('$root',NULL,'content://fixture/tree/$root','available',1,'profile','fixture','$root')")
                execSQL("INSERT INTO scan_generation VALUES ('$scan','$root',1,'complete_staged',1,'content://fixture/tree/$root','profile','fixture','$root',0,NULL)")
                execSQL("INSERT INTO scan_action_root VALUES ('$action','$root',1,'available','completed','$scan',1)")
            }
            execSQL("INSERT INTO library_preparation VALUES ('$action','$attempt','$generation',0,1,1,0,1,'observations',NULL,'first','$firstGeneration',1,1,NULL,2,0,0,0,0,0)")
            execSQL("INSERT INTO library_preparation_item VALUES ('$action','first','directory','$attempt','$firstGeneration','directory',1,1,NULL,NULL,NULL)")
            execSQL("INSERT INTO library_preparation_proof VALUES ('$action','first','second','$attempt','Unknown','Unsupported',1,1,NULL)")
        }
        return Triple(action,attempt,firstGeneration)
    }

    private suspend inline fun fails(block: () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Expected preserved-data recovery failure", failed)
    }

    @Test fun schemaTwentySevenBackfillsBoundedKeysWithoutChangingSourceOrOldFingerprint() = runBlocking {
        legacy(27).use { seedReferenceObservations(it) }
        val source = context.getDatabasePath(name)
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 27)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(27L, version(source))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 27))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT displayName, referenceNameKey, referenceKeyVersion FROM scan_observation ORDER BY documentId").use {
                var count = 0
                while (it.step()) {
                    assertEquals(ReferenceNameKeys.key(it.getText(0)), it.getText(1))
                    assertEquals(ReferenceNameKeys.version, it.getText(2))
                    count++
                }
                assertEquals(201, count)
            }
            db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name IN ('index_scan_observation_generationId_parentDocumentId_referenceNameKey_documentId','index_scan_observation_generationId_referenceKeyVersion')").use {
                check(it.step()); assertEquals(2L, it.getLong(0))
            }
        }
    }

    @Test fun referenceKeyMigrationCancellationRollsBackAfterOneBoundedPage() {
        legacy(27).use { db ->
            seedReferenceObservations(db)
            var checkpoints = 0
            db.execSQL("BEGIN IMMEDIATE")
            try {
                SchemaTwentySevenToTwentyEight {
                    checkpoints++
                    if (checkpoints == 2) {
                        db.prepare("SELECT COUNT(*) FROM scan_observation WHERE referenceKeyVersion<>''").use {
                            check(it.step()); assertEquals(200L, it.getLong(0))
                        }
                        throw kotlinx.coroutines.CancellationException("bounded migration fixture")
                    }
                }.migrate(db)
                fail("Cancellation must stop migration")
            } catch (_: kotlinx.coroutines.CancellationException) {
                db.execSQL("ROLLBACK")
            }
            assertEquals(2, checkpoints)
            db.prepare("SELECT COUNT(*) FROM pragma_table_info('scan_observation') WHERE name='referenceNameKey'").use {
                check(it.step()); assertEquals(0L, it.getLong(0))
            }
            db.prepare("SELECT COUNT(*) FROM scan_observation").use { check(it.step()); assertEquals(201L, it.getLong(0)) }
        }
    }

    private fun seedReferenceObservations(db: SQLiteConnection) {
        db.execSQL("INSERT INTO library_root(rootId, availability, availabilityRevision) VALUES ('reference-root', 'available', 1)")
        db.execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'reference-root', 1, 'complete_staged', 1, 0, NULL)")
        db.prepare("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, displayName) VALUES (?, ?, 'parent', ?)").use {
            repeat(201) { index ->
                it.bindText(1, generation.toString()); it.bindText(2, "document-$index")
                it.bindText(3, if (index == 0) "Café.bin" else if (index == 200) "Cafe\u0301.BIN" else "game-$index.bin")
                it.step(); it.reset()
            }
        }
    }

    @Test fun explicitLegacyRecoveryBeforeAnyOpenPreservesValuesAndRetiresOriginalCommands() = runBlocking {
        legacy().close()
        assertFalse(DatabaseGenerations.directory(context, name).exists())
        val candidate = store.inspectRecovery().candidates.single()
        assertNull(candidate.physicalGeneration)
        assertEquals(RecoveryReadability.Readable, candidate.readability)
        assertFalse(DatabaseGenerations.directory(context, name).exists())
        store.recover(candidate, UUID.randomUUID())
        val recovered = store.snapshot()
        assertNotEquals(generation, recovered.generation)
        assertEquals(FieldState(false, 1), recovered.fields[SettingKey.ManualFollow])
        assertEquals(FieldState(null, 2), recovered.fields[SettingKey.ReducedMotion])
        assertEquals(EditResult.WrongGeneration, store.edit(original))
        assertEquals(1L, version(context.getDatabasePath(name)))
        assertEquals(candidate.fingerprint, DatabaseGenerations.fingerprint(context.getDatabasePath(name), 1))
    }

    @Test fun actualSchemaTwoPreservesUndoReceiptAndValuesThroughCurrentUpgrade() = runBlocking {
        legacy(2).close()
        val source = context.getDatabasePath(name)
        val fingerprint = DatabaseGenerations.fingerprint(source, 2)
        val current = store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 2))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, 2))
        assertEquals(original.operationId, store.undoHistory().single().operationId)
        assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
        val undo = EditCommand(current.generation, current.epoch, UUID.randomUUID(), "manual", emptyList(),
            EditAction.Undo, original.operationId)
        assertEquals(EditResult.Durable(undo.operationId, 3), store.edit(undo))
        assertEquals(FieldState(null, 3), store.snapshot().fields[SettingKey.ManualFollow])
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, 2))
    }

    @Test fun schemaTwelveMigrationPreservesRootStateAndAddsEmptyScanStaging() = runBlocking {
        legacy(12).use { it.execSQL("INSERT INTO library_root VALUES ('retained-root', 'android', 'content://example/tree', 'permission_lost', 2)") }
        val source = context.getDatabasePath(name)
        val before = DatabaseGenerations.fingerprint(source, 12)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(before, DatabaseGenerations.fingerprint(active, 12))
        BundledSQLiteDriver().open(active.path).use { db ->
            for (table in listOf("scan_generation", "scan_frontier", "scan_observation")) {
                db.prepare("SELECT COUNT(*) FROM $table").use { query ->
                    assertTrue(query.step()); assertEquals(0L, query.getLong(0))
                }
            }
        }

        val database = DatabaseGenerations.room(context, active)
        try {
            val identity = database.libraryIdentity()
            assertEquals("permission_lost", identity.root("retained-root")?.availability)
            assertEquals("content://example/tree", identity.root("retained-root")?.grantUri)
            assertNull(identity.root("retained-root")?.treeDocumentId)
            identity.addPlatform(PlatformRow("android", 1))
            identity.addRoot(LibraryRootRow("root-1", "android", "content://example/root-1", "available", 1))
            identity.addGame(GameIdentityRow("game-1", "native", null, 1, false))
            identity.addSet(ContentSetRow("set-1", "game-1", "root-1", 1))
            identity.addMember(ContentMemberRow("set-1", 0, "primary", "opaque-member-1", null, null))
            identity.addMember(ContentMemberRow("set-1", 1, "disc", "opaque-member-2", "disc-2", "evidence-2"))
            assertEquals(1, identity.updateRootAvailability("root-1", "permission_lost", 2))
            assertEquals(0, identity.updateRootAvailability("root-1", "available", 1))
            assertEquals("permission_lost", identity.root("root-1")?.availability)
            assertEquals(2L, identity.root("root-1")?.availabilityRevision)
            assertEquals("game-1", identity.game("game-1")?.gameId)
            assertEquals(listOf("opaque-member-1", "opaque-member-2"),
                identity.members("set-1").map { it.documentIdentity })
        } finally {
            database.close()
        }
    }

    @Test fun schemaThirteenMigrationRetainsStagingButFencesLegacyAttempts() = runBlocking {
        val staged = UUID.randomUUID()
        legacy(13).use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root', 'android', 'content://example/tree', 'available', 4, 'personal', 'example', 'tree')")
            db.execSQL("INSERT INTO scan_generation VALUES ('$staged', 'root', 4, 'staging', 1)")
            db.execSQL("INSERT INTO scan_frontier VALUES ('$staged', 'tree', NULL, 0, 'leased')")
            db.execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$staged', 'partial', 'tree', 'application/octet-stream', 'Partial.rom', 1, 1, 0)")
        }
        val source = context.getDatabasePath(name)
        val before = DatabaseGenerations.fingerprint(source, 13)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(before, DatabaseGenerations.fingerprint(active, 13))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT rootGrantUri, rootAndroidProfile, rootProviderAuthority, rootTreeDocumentId FROM scan_generation WHERE generationId = ?").use {
                it.bindText(1, staged.toString()); assertTrue(it.step())
                assertTrue(it.isNull(0) && it.isNull(1) && it.isNull(2) && it.isNull(3))
            }
            db.prepare("SELECT leaseToken FROM scan_frontier WHERE generationId = ?").use {
                it.bindText(1, staged.toString()); assertTrue(it.step()); assertTrue(it.isNull(0))
            }
        }
        assertEquals(ScanRequeueResult.RootChanged, store.scans().requeueClaimed(staged))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$staged'") {
                assertTrue(it.step()); assertEquals(1L, it.getLong(0))
            }
            usePrepared("SELECT state FROM scan_frontier WHERE generationId = '$staged'") {
                assertTrue(it.step()); assertEquals("leased", it.getText(0))
            }
        }
    }

    @Test fun schemaFourteenFingerprintCoversEveryCapturedRootFieldAndLease() {
        val staged = UUID.randomUUID()
        legacy(14).use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root', 'android', 'content://example/tree', 'available', 4, 'personal', 'example', 'tree')")
            db.execSQL("INSERT INTO scan_generation VALUES ('$staged', 'root', 4, 'staging', 1, 'content://example/tree', 'personal', 'example', 'tree')")
            db.execSQL("INSERT INTO scan_frontier VALUES ('$staged', 'tree', NULL, 0, 'leased', 'original-lease')")
        }
        val source = context.getDatabasePath(name)
        val before = DatabaseGenerations.fingerprint(source, 14)
        val legacyBefore = DatabaseGenerations.fingerprint(source, 13)
        val columns = mapOf("rootGrantUri" to "content://example/tree", "rootAndroidProfile" to "personal",
            "rootProviderAuthority" to "example", "rootTreeDocumentId" to "tree", "leaseToken" to "original-lease")
        for ((column, originalValue) in columns) {
            val table = if (column == "leaseToken") "scan_frontier" else "scan_generation"
            for (replacement in listOf("changed", null)) {
                BundledSQLiteDriver().open(source.path).use { db ->
                    db.prepare("UPDATE $table SET $column = ?").use {
                        if (replacement == null) it.bindNull(1) else it.bindText(1, replacement)
                        it.step()
                    }
                }
                assertNotEquals("Must fingerprint $column=$replacement", before, DatabaseGenerations.fingerprint(source, 14))
                assertEquals(legacyBefore, DatabaseGenerations.fingerprint(source, 13))
            }
            BundledSQLiteDriver().open(source.path).use { db ->
                db.prepare("UPDATE $table SET $column = ?").use { it.bindText(1, originalValue); it.step() }
            }
            assertEquals(before, DatabaseGenerations.fingerprint(source, 14))
        }
    }

    @Test fun schemaFifteenUpgradePreservesCheckpointAndStartsCleanupMetadataEmpty() = runBlocking {
        val staged = UUID.randomUUID()
        legacy(15).use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root', 'android', 'content://example/tree', 'available', 4, 'personal', 'example', 'tree')")
            db.execSQL("INSERT INTO scan_generation VALUES ('$staged', 'root', 4, 'staging', 1, 'content://example/tree', 'personal', 'example', 'tree')")
            db.execSQL("INSERT INTO scan_admission_meta VALUES (1, 7)")
            db.execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root', '$staged', 6, 3, 2, 30, 'retry', NULL)")
        }
        val source = context.getDatabasePath(name)
        val before = DatabaseGenerations.fingerprint(source, 15)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(before, DatabaseGenerations.fingerprint(active, 15))
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT cleanupRevision, cleanupCursor FROM scan_generation WHERE generationId = ?").use {
                it.bindText(1, staged.toString()); assertTrue(it.step()); assertEquals(0L, it.getLong(0)); assertTrue(it.isNull(1))
            }
            db.prepare("SELECT sequence, phase FROM scan_admission_checkpoint WHERE rootId = 'root'").use {
                assertTrue(it.step()); assertEquals(6L, it.getLong(0)); assertEquals("retry", it.getText(1))
            }
        }
    }

    @Test fun roomRootRefreshRequiresTheEntireCapturedSnapshot() = runBlocking {
        store.snapshot()
        val database = DatabaseGenerations.room(context, DatabaseGenerations.activeFile(context, name))
        try {
            val roots = database.libraryIdentity()
            val originalRoot = LibraryRootRow("root", null, "content://example/tree", "available", 1)
            roots.addRoot(originalRoot)
            assertEquals(1, roots.refreshRootAvailability(originalRoot, "temporary_unavailable", 2))
            assertEquals(0, roots.refreshRootAvailability(originalRoot, "available", 100))
            val current = requireNotNull(roots.root("root"))
            assertEquals("temporary_unavailable", current.availability)
            // Identity can be bound without advancing availabilityRevision; row equality must fence it too.
            assertEquals(1, roots.refreshRootAvailability(current, "available", 3))
            val beforeBinding = requireNotNull(roots.root("root"))
            assertEquals(1, roots.bindRootIdentity("root", requireNotNull(beforeBinding.grantUri), 3, "personal", "example", "tree"))
            assertEquals(0, roots.refreshRootAvailability(beforeBinding, "permission_lost", 100))
            assertEquals("available", roots.root("root")?.availability)
        } finally {
            database.close()
        }
    }

    /**
     * The initial bind is the write that first attaches a folder to a root, and like the validated
     * rebind it was reached only through doubles. Its `grantUri IS NULL` guard is what forces an
     * already-bound root through the validated path instead of being silently retargeted here.
     */
    @Test fun roomInitialBindTakesOnlyAnUnboundRootAndNeverRetargets() = runBlocking {
        store.snapshot()
        val database = DatabaseGenerations.room(context, DatabaseGenerations.activeFile(context, name))
        try {
            val roots = database.libraryIdentity()
            roots.addRoot(LibraryRootRow("root", null, null, "unavailable", 1))
            assertEquals("a stale revision cannot bind", 0,
                roots.bindRootGrant("root", "content://example/tree", 1))
            assertEquals(1, roots.bindRootGrant("root", "content://example/tree", 2))
            val bound = requireNotNull(roots.root("root"))
            assertEquals("content://example/tree", bound.grantUri)
            assertEquals("available", bound.availability)

            // The guard that matters: a bound root cannot be retargeted through the initial path,
            // whatever revision is offered. Rebinding must go through validated identity.
            assertEquals("an already bound root cannot be retargeted here", 0,
                roots.bindRootGrant("root", "content://example/other", 3))
            val unchanged = requireNotNull(roots.root("root"))
            assertEquals("content://example/tree", unchanged.grantUri)
            assertEquals(2L, unchanged.availabilityRevision)
        } finally {
            database.close()
        }
    }

    /**
     * The validated rebind is a six-condition compare-and-set that retargets a root's grant, and
     * every caller-level test stubs it. This exercises the actual SQL against the real database,
     * because a wrong column or an inverted revision comparison would leave those stubs passing.
     */
    @Test fun roomValidatedRebindRetargetsOnlyOnExactIdentityAndNewerRevision() = runBlocking {
        store.snapshot()
        val database = DatabaseGenerations.room(context, DatabaseGenerations.activeFile(context, name))
        try {
            val roots = database.libraryIdentity()
            val original = "content://example/tree"
            val replacement = "content://example/tree%3Aequivalent"
            roots.addRoot(LibraryRootRow("root", null, original, "available", 1))
            assertEquals(1, roots.bindRootIdentity("root", original, 1, "personal", "example", "tree"))
            val bound = requireNotNull(roots.root("root"))
            assertEquals(1, roots.refreshRootAvailability(bound, "permission_lost", 2))

            assertEquals(1, roots.rebindValidatedRootGrant("root", original, replacement, 3,
                "personal", "example", "tree"))
            val rebound = requireNotNull(roots.root("root"))
            assertEquals(replacement, rebound.grantUri)
            assertEquals("available", rebound.availability)
            assertEquals(3L, rebound.availabilityRevision)

            // Each refusal below must change nothing at all, not merely return zero.
            assertEquals("a replayed revision cannot rebind", 0,
                roots.rebindValidatedRootGrant("root", replacement, "content://example/third", 3,
                    "personal", "example", "tree"))
            assertEquals("a stale expected grant cannot rebind", 0,
                roots.rebindValidatedRootGrant("root", original, "content://example/third", 4,
                    "personal", "example", "tree"))
            assertEquals("a different authority cannot rebind", 0,
                roots.rebindValidatedRootGrant("root", replacement, "content://example/third", 4,
                    "personal", "other", "tree"))
            assertEquals("a different tree document cannot rebind", 0,
                roots.rebindValidatedRootGrant("root", replacement, "content://example/third", 4,
                    "personal", "example", "other-tree"))
            assertEquals("a different Android profile cannot rebind", 0,
                roots.rebindValidatedRootGrant("root", replacement, "content://example/third", 4,
                    "work", "example", "tree"))

            val unchanged = requireNotNull(roots.root("root"))
            assertEquals(replacement, unchanged.grantUri)
            assertEquals("available", unchanged.availability)
            assertEquals(3L, unchanged.availabilityRevision)
            assertEquals("tree", unchanged.treeDocumentId)
        } finally {
            database.close()
        }
    }

    @Test fun actualSchemaThreePreservesAssetOwnersAndBindsJournalEpochDuringUpgrade() = runBlocking {
        val assetId = UUID.randomUUID()
        val importId = UUID.randomUUID()
        val hash = "a".repeat(64)
        legacy(3).use {
            it.execSQL("UPDATE store_meta SET epoch = 7, retiredThrough = 6 WHERE id = 1")
            it.execSQL("INSERT INTO managed_asset VALUES ('$assetId', '$hash', 32)")
            it.execSQL("INSERT INTO asset_import VALUES ('$importId', '$generation', 32, 'Registered', '$hash', 32, '$assetId')")
            it.execSQL("INSERT INTO asset_reference VALUES ('Draft', '${UUID.randomUUID()}', 'fixture', '$assetId')")
        }
        val source = context.getDatabasePath(name)
        val fingerprint = DatabaseGenerations.fingerprint(source, 3)
        val current = store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 3))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, 3))
        assertEquals(7L, current.epoch)
        val journal = store.assets().inspect().single()
        assertEquals(AssetImportRequest(generation, importId, 32, 7), journal.request)
        assertEquals(assetId, journal.assetId)
        assertEquals(1L, store.assets().protection(assetId).references[AssetOwnerKind.Draft])
        assertEquals(original.operationId, store.undoHistory().single().operationId)
        assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
    }

    @Test fun actualSchemaFourPreservesImportEpochAndTerminalStateThroughProtocolUpgrade() = runBlocking {
        val assetId = UUID.randomUUID()
        val importId = UUID.randomUUID()
        val hash = "b".repeat(64)
        legacy(4).use {
            it.execSQL("UPDATE store_meta SET epoch = 7, retiredThrough = 6 WHERE id = 1")
            it.execSQL("INSERT INTO managed_asset VALUES ('$assetId', '$hash', 32)")
            it.execSQL("INSERT INTO asset_import VALUES ('$importId', '$generation', 32, 'Consumed', '$hash', 32, '$assetId', 2)")
            it.execSQL("INSERT INTO asset_reference VALUES ('Named', '${UUID.randomUUID()}', 'fixture', '$assetId')")
        }
        val source = context.getDatabasePath(name)
        val fingerprint = DatabaseGenerations.fingerprint(source, 4)
        val current = store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(4L, version(source))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 4))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, 4))
        assertEquals(7L, current.epoch)
        assertTrue(store.assets().inspect().isEmpty())
        assertEquals(1L, store.assets().protection(assetId).references[AssetOwnerKind.Named])
        assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
    }

    @Test fun actualSchemaFivePreservesDiscardedJournalAndReferencesWhileAddingNamedTables() = runBlocking {
        val assetId = UUID.randomUUID(); val importId = UUID.randomUUID(); val hash = "c".repeat(64)
        legacy(5).use {
            it.execSQL("INSERT INTO managed_asset VALUES ('$assetId', '$hash', 32)")
            it.execSQL("INSERT INTO asset_import VALUES ('$importId', '$generation', 32, 'Discarded', '$hash', 32, '$assetId', 1)")
            it.execSQL("INSERT INTO asset_reference VALUES ('Recovery', '${UUID.randomUUID()}', 'fixture', '$assetId')")
        }
        val source = context.getDatabasePath(name)
        val originalFingerprint = DatabaseGenerations.fingerprint(source, 5)
        val snapshot = store.snapshot(); val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active)); assertEquals(5L, version(source))
        assertEquals(originalFingerprint, DatabaseGenerations.fingerprint(active, 5))
        assertEquals(originalFingerprint, DatabaseGenerations.fingerprint(source, 5))
        assertEquals(generation, snapshot.generation); assertTrue(store.namedPresets().isEmpty())
        assertEquals(1L, store.assets().protection(assetId).references[AssetOwnerKind.Recovery])
        assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
    }

    @Test fun actualSchemaSixPreservesNamedAssetsUndoReceiptsAndSourceWhileAddingDrafts() = runBlocking {
        val preset = UUID.randomUUID(); val snapshot = UUID.randomUUID(); val asset = UUID.randomUUID()
        legacy(6).use {
            it.execSQL("UPDATE store_meta SET revision = 4 WHERE id = 1")
            it.execSQL("INSERT INTO managed_asset VALUES ('$asset', '${"d".repeat(64)}', 32)")
            it.execSQL("INSERT INTO user_field VALUES ('appearance.wallpaper', 'global', 'asset', '$asset', 3)")
            it.execSQL("INSERT INTO preset VALUES ('$preset', 'My setup', 4, '$snapshot', NULL)")
            it.execSQL("INSERT INTO preset_snapshot VALUES ('$snapshot', '$preset', 3)")
            it.execSQL("INSERT INTO preset_field VALUES ('$snapshot', 'manual.preference.follow', 'boolean', '0', 1)")
            it.execSQL("INSERT INTO preset_field VALUES ('$snapshot', 'appearance.wallpaper', 'asset', '$asset', 3)")
            it.execSQL("INSERT INTO asset_reference VALUES ('Current', 'global', 'appearance.wallpaper', '$asset')")
            it.execSQL("INSERT INTO asset_reference VALUES ('Named', '$snapshot', 'appearance.wallpaper', '$asset')")
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 6)
        val current = store.snapshot(); val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active)); assertEquals(6L, version(source))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 6))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, 6))
        assertEquals(generation, current.generation); assertEquals(4L, current.revision)
        assertEquals(FieldState(false, 1), store.namedPreset(preset)!!.current.fields[SettingKey.ManualFollow])
        assertEquals(1L, store.assets().protection(asset).references[AssetOwnerKind.Named])
        assertEquals(1L, store.assets().protection(asset).references[AssetOwnerKind.Current])
        assertEquals(1, store.undoHistory().size); assertTrue(store.drafts().isEmpty())
        assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
    }

    @Test fun actualSchemaSevenPreservesDraftNamedAssetAndUndoStateWhileAddingNavigation() = runBlocking {
        val draft = UUID.randomUUID(); val workspace = UUID.randomUUID(); val preset = UUID.randomUUID()
        val snapshot = UUID.randomUUID(); val asset = UUID.randomUUID()
        legacy(7).use {
            it.execSQL("UPDATE store_meta SET revision = 5 WHERE id = 1")
            it.execSQL("INSERT INTO managed_asset VALUES ('$asset', '${"e".repeat(64)}', 32)")
            it.execSQL("INSERT INTO user_field VALUES ('appearance.wallpaper', 'global', 'asset', '$asset', 3)")
            it.execSQL("INSERT INTO preset VALUES ('$preset', 'Retained setup', 4, '$snapshot', NULL)")
            it.execSQL("INSERT INTO preset_snapshot VALUES ('$snapshot', '$preset', 3)")
            it.execSQL("INSERT INTO preset_field VALUES ('$snapshot', 'appearance.wallpaper', 'asset', '$asset', 3)")
            it.execSQL("INSERT INTO asset_reference VALUES ('Current', 'global', 'appearance.wallpaper', '$asset')")
            it.execSQL("INSERT INTO asset_reference VALUES ('Named', '$snapshot', 'appearance.wallpaper', '$asset')")
            it.execSQL("INSERT INTO editor_draft VALUES ('$draft', '$workspace', 'AppearancePreview', 5)")
            it.execSQL("INSERT INTO editor_draft_field VALUES ('$draft', 'appearance.wallpaper', 'asset', 3, NULL, NULL, '$asset')")
            it.execSQL("INSERT INTO asset_reference VALUES ('Draft', '$draft', 'appearance.wallpaper', '$asset')")
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 7)
        val current = store.snapshot(); val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active)); assertEquals(7L, version(source)); assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 7))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, 7))
        assertEquals(generation, current.generation); assertEquals(5L, current.revision)
        assertEquals(FieldState(FieldValue.Asset(asset), 3), store.namedPreset(preset)!!.current.fields[SettingKey.Wallpaper])
        assertEquals(asset, (store.draft(draft)!!.content.fields.single().preview as FieldValue.Asset).id)
        assertTrue(store.draft(draft)!!.inspectionOnly); assertEquals(1, store.undoHistory().size)
        for (owner in listOf(AssetOwnerKind.Current, AssetOwnerKind.Named, AssetOwnerKind.Draft))
            assertEquals(1L, store.assets().protection(asset).references[owner])
        assertTrue(store.navigationSlots().isEmpty()); assertEquals(NavigationStatus(generation, 0, 1), store.navigationStatus())
        assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original)); assertEquals(current, store.snapshot())
    }

    @Test fun actualSchemaNineKeepsLegacyProofWithoutInventingCasExpectation() = runBlocking {
        val provider = UUID.randomUUID(); val vault = UUID.randomUUID(); val secret = UUID.randomUUID(); val operation = UUID.randomUUID()
        val config = checkNotNull(ProviderConnection.create(provider, "Retained", false, "https://example.com",
            ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))
        legacy(9).use { db ->
            db.execSQL("INSERT INTO provider_meta VALUES(1,1,1,0,0,0)")
            db.prepare("INSERT INTO provider_connection VALUES(?,1,?,?,?,1,?,?,1)").use {
                it.bindText(1, provider.toString()); it.bindBlob(2, config.encode()); it.bindText(3, vault.toString())
                it.bindText(4, secret.toString()); it.bindText(5, generation.toString()); it.bindText(6, operation.toString()); it.step()
            }
        }
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 9)
        val row = checkNotNull(store.provider(provider).record)
        assertArrayEquals(config.encode(), row.configuration.encode())
        assertEquals(ProviderCredentialReference(vault, secret, 1), row.reference)
        assertNull(checkNotNull(row.proof).expectedRevision)
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(DatabaseGenerations.activeFile(context, name), 9))
        assertArrayEquals(bytes, source.readBytes()); assertEquals(9L, version(source))
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(DatabaseGenerations.activeFile(context, name)))
    }

    @Test fun actualSchemaEightPreservesAllPriorFingerprintAndStartsEmptyProviderLane() = runBlocking {
        legacy(8).use { it.execSQL("INSERT INTO navigation_meta VALUES(1,0,1,0,0,0)") }
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 8)
        val current = store.snapshot(); val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active)); assertEquals(8L, version(source)); assertArrayEquals(bytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, 8))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 8))
        assertEquals(ProviderStatus(generation, 0, 1), store.providerStatus())
        assertNull(store.provider(UUID.randomUUID()).record)
        assertEquals(FieldState(false, 1), current.fields[SettingKey.ManualFollow])
        assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
    }

    @Test fun actualSchemaOneUpgradesWithValuesGenerationReceiptAndRecoverySnapshot() = runBlocking {
        legacy().close()
        val current = store.snapshot()
        assertEquals(generation, current.generation)
        assertEquals(2L, current.revision)
        assertEquals(FieldState(false, 1), current.fields[SettingKey.ManualFollow])
        assertEquals(FieldState(null, 2), current.fields[SettingKey.ReducedMotion])
        assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
        val active = DatabaseGenerations.activeFile(context, name)
        val previous = requireNotNull(DatabaseGenerations.previousFile(context, name))
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(1L, version(previous))
        assertEquals(1L, version(context.getDatabasePath(name)))
        BundledSQLiteDriver().open(previous.path).use { db ->
            db.prepare("SELECT value, revision FROM user_field WHERE fieldKey = 'manual.preference.follow'").use {
                assertTrue(it.step()); assertEquals("0", it.getText(0)); assertEquals(1L, it.getLong(1))
            }
        }
        store.close()
        store = DurableStore.open(context, name)
        assertEquals(current, store.snapshot())
        assertEquals(active.canonicalFile, DatabaseGenerations.activeFile(context, name).canonicalFile)
    }

    @Test fun snapshotIncludesCommittedWalDataRatherThanCopyingOnlyTheMainFile() = runBlocking {
        legacy().use { writer ->
            writer.execSQL("PRAGMA wal_autocheckpoint = 0")
            writer.execSQL("BEGIN IMMEDIATE")
            writer.execSQL("INSERT INTO user_field VALUES ('accessibility.uiSound', 'global', 'boolean', '0', 3)")
            writer.execSQL("UPDATE store_meta SET revision = 3 WHERE id = 1")
            writer.execSQL("COMMIT")
            assertTrue(File(context.getDatabasePath(name).path + "-wal").length() > 0)
            val migrated = store.snapshot()
            assertEquals(3L, migrated.revision)
            assertEquals(FieldState(false, 3), migrated.fields[SettingKey.UiSound])
        }
    }

    @Test fun interruptionAfterSnapshotPreservesSourceWithoutGuessingTheActiveGeneration() = runBlocking {
        legacy().close()
        UpgradeProbe.onStep = { if (it == UpgradeStep.AfterSnapshot) throw IOException("Injected after snapshot") }
        fails { store.snapshot() }
        assertEquals(1L, version(context.getDatabasePath(name)))
        assertFalse(File(DatabaseGenerations.directory(context, name), "active.record").exists())
        UpgradeProbe.onStep = {}
        fails { store.snapshot() }
        assertEquals(1L, version(context.getDatabasePath(name)))
    }

    @Test fun interruptionBeforeManifestNeverSelectsTheUnpublishedCandidate() = runBlocking {
        legacy().close()
        UpgradeProbe.onStep = { if (it == UpgradeStep.BeforeManifest) throw IOException("Injected before manifest") }
        fails { store.snapshot() }
        assertFalse(File(DatabaseGenerations.directory(context, name), "active.record").exists())
        assertEquals(1L, version(context.getDatabasePath(name)))
        UpgradeProbe.onStep = {}
        fails { store.snapshot() }
        assertEquals(1L, version(context.getDatabasePath(name)))
    }

    @Test fun interruptionAfterManifestReopensThePublishedGenerationWithoutReapplying() = runBlocking {
        legacy().close()
        UpgradeProbe.onStep = { if (it == UpgradeStep.AfterManifest) throw IOException("Injected lost publication reply") }
        fails { store.snapshot() }
        val active = DatabaseGenerations.activeFile(context, name)
        val directories = DatabaseGenerations.directory(context, name).list()!!.toSet()
        UpgradeProbe.onStep = {}
        assertEquals(FieldState(false, 1), store.snapshot().fields[SettingKey.ManualFollow])
        assertEquals(active, DatabaseGenerations.activeFile(context, name))
        assertEquals(directories, DatabaseGenerations.directory(context, name).list()!!.toSet())
    }

    @Test fun damagedManifestDoesNotFallBackToLegacyOrCreateAnEmptyDatabase() = runBlocking {
        legacy().close()
        store.snapshot()
        store.close()
        val active = DatabaseGenerations.activeFile(context, name)
        val pointer = File(DatabaseGenerations.directory(context, name), "active.record")
        pointer.writeText("damaged")
        store = DurableStore.open(context, name)
        fails { store.snapshot() }
        assertEquals("damaged", pointer.readText())
        assertTrue(active.length() > 0)
        assertEquals(1L, version(context.getDatabasePath(name)))
    }

    @Test fun missingActiveGenerationNeverCreatesAReplacementFile() = runBlocking {
        legacy().close()
        store.snapshot()
        store.close()
        val active = DatabaseGenerations.activeFile(context, name)
        val retained = File(requireNotNull(active.parentFile), "retained-original.db")
        check(active.renameTo(retained)) // Synthetic loss; keep bytes for this recovery assertion.
        store = DurableStore.open(context, name)
        fails { store.snapshot() }
        assertFalse(active.exists())
        assertTrue(retained.length() > 0)
    }

    @Test fun missingManifestCannotSilentlyRestoreOlderLegacyChoices() = runBlocking {
        legacy().close()
        val initial = store.snapshot()
        val newer = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 1, true)))
        assertTrue(store.edit(newer) is EditResult.Durable)
        store.close()
        val active = DatabaseGenerations.activeFile(context, name)
        val root = DatabaseGenerations.directory(context, name)
        check(File(root, "active.record").delete()) // Simulate losing only the selector.
        store = DurableStore.open(context, name)
        fails { store.snapshot() }
        assertFalse(File(root, "active.record").exists())
        check(File(root, "published.marker").delete())
        fails { store.snapshot() } // Losing both selector and marker still cannot revive legacy data.
        BundledSQLiteDriver().open(active.path).use { db ->
            db.prepare("SELECT value FROM user_field WHERE fieldKey = 'manual.preference.follow'").use {
                assertTrue(it.step()); assertEquals("1", it.getText(0))
            }
        }
    }

    @Test fun unknownNewerLegacySchemaAndMalformedOldSchemaRemainUntouched() = runBlocking {
        legacy().use { it.execSQL("PRAGMA user_version = 3") }
        fails { store.snapshot() }
        assertEquals(3L, version(context.getDatabasePath(name)))
        BundledSQLiteDriver().open(context.getDatabasePath(name).path).use {
            it.execSQL("PRAGMA user_version = 1")
            it.execSQL("ALTER TABLE user_field ADD COLUMN unexpected TEXT")
        }
        fails { store.snapshot() } // Room rejects the unexpected schema on the staged copy.
        assertEquals(1L, version(context.getDatabasePath(name)))
        assertFalse(File(DatabaseGenerations.directory(context, name), "active.record").exists())
    }

    @Test fun failedBootstrapDoesNotSilentlyChooseAnOrphanOrReinitialize() = runBlocking {
        UpgradeProbe.onStep = { if (it == UpgradeStep.BeforeManifest) throw IOException("Injected bootstrap failure") }
        fails { store.snapshot() }
        val root = DatabaseGenerations.directory(context, name)
        val retained = root.list()!!.toSet()
        UpgradeProbe.onStep = {}
        fails { store.snapshot() }
        assertEquals(retained, root.list()!!.toSet())
        assertFalse(File(root, "active.record").exists())
    }
}
