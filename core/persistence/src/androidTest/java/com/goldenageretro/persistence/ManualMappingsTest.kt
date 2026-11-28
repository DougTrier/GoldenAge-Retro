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
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ManualMappingsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val root = UUID.fromString("00000000-0000-0000-0000-000000000231")
    private val game = UUID.fromString("00000000-0000-0000-0000-000000000232")
    private val set = UUID.fromString("00000000-0000-0000-0000-000000000233")

    @Before fun setup() = runBlocking {
        name = "persistence-test-manual-mapping-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name); store.snapshot()
        store.assetTransaction {
            execSQL("INSERT INTO library_root VALUES ('$root', NULL, 'grant', 'available', 1, 'profile', 'provider', 'tree')")
            execSQL("INSERT INTO game_identity VALUES ('$game', 'local_unclassified', NULL, 1, 0)")
            execSQL("INSERT INTO content_set VALUES ('$set', '$game', '$root', 1)")
            execSQL("INSERT INTO user_field VALUES ('manual.preference.follow', 'global', 'boolean', '1', 4)")
        }
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun precedenceCorrectionClearAndExactReplayStayFinite() = runBlocking {
        val writer = store.manualMappings()
        val rootMap = change(234, ManualMappingScope.Root, "a", null, null, "nes", null)
        val ancestorMap = change(235, ManualMappingScope.Ancestor, "b", null, "folder-near", "snes", null)
        val contentMap = change(236, ManualMappingScope.ContentSet, "c", set, null, "genesis", null)
        assertTrue(writer.record(rootMap) is ManualMappingResult.Recorded)
        assertTrue(writer.record(ancestorMap) is ManualMappingResult.Recorded)
        val context = MappingResolutionContext(root, null, listOf("folder-near", "folder-far"))
        assertEquals("snes", (writer.resolve(context) as ManualMappingResolution.Resolved).value.selectedPlatformId)
        assertTrue(writer.record(contentMap) is ManualMappingResult.Recorded)
        val exact = MappingResolutionContext(root, set, listOf("folder-near"))
        assertEquals("genesis", (writer.resolve(exact) as ManualMappingResolution.Resolved).value.selectedPlatformId)
        val corrected = contentMap.copy(operationId = id(237), selectedPlatformId = "master", expectedRevision = 1)
        assertTrue(writer.record(corrected) is ManualMappingResult.Recorded)
        assertEquals(ManualMappingResult.Conflict((writer.resolve(exact) as ManualMappingResolution.Resolved).value), writer.record(contentMap.copy(operationId = id(238), selectedPlatformId = "sms", expectedRevision = 1)))
        val cleared = corrected.copy(operationId = id(239), selectedPlatformId = null, expectedRevision = 2)
        assertTrue(writer.record(cleared) is ManualMappingResult.Recorded)
        assertEquals(ManualMappingResult.AlreadyRecorded(ManualMappingRecord(cleared.mappingId, root, cleared.scope, cleared.scopeTargetDigest, set, null, null, true, 3)), writer.record(cleared))
        assertEquals(ManualMappingResult.Conflict(ManualMappingRecord(cleared.mappingId, root, cleared.scope, cleared.scopeTargetDigest, set, null, null, true, 3)), writer.record(cleared.copy(operationId = id(240))))
        assertEquals("snes", (writer.resolve(exact) as ManualMappingResolution.Resolved).value.selectedPlatformId)
        store.assetTransaction {
            usePrepared("SELECT value, revision FROM user_field WHERE fieldKey='manual.preference.follow' AND scope='global'") { check(it.step()); assertEquals("1", it.getText(0)); assertEquals(4L, it.getLong(1)) }
            usePrepared("SELECT availabilityRevision FROM library_root WHERE rootId=?") { it.bindText(1, root.toString()); check(it.step()); assertEquals(1L, it.getLong(0)) }
        }
    }

    @Test fun capacityRefusalLeavesNoAdditionalMapping() = runBlocking {
        store.assetTransaction {
            repeat(1024) { index ->
                val mapping = UUID(0, (3000 + index).toLong()); val operation = UUID(0, (5000 + index).toLong())
                execSQL("INSERT INTO manual_mapping(mappingId,sourceRootId,scopeKind,scopeTargetDigest,contentSetId,ancestorDocumentId,origin) VALUES ('$mapping', '$root', 'Root', '${hex(index)}', NULL, NULL, 'User')")
                execSQL("INSERT INTO manual_mapping_revision VALUES ('$mapping', 1, '$operation', '${hex(index + 2000)}', 'p$index', 0)")
            }
        }
        assertEquals(ManualMappingResult.CapacityRefused, store.manualMappings().record(change(240, ManualMappingScope.Root, "d-capacity", null, null, "saturn", null)))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM manual_mapping") { check(it.step()); assertEquals(1024L, it.getLong(0)) } }
    }

    @Test fun revisionConstraintFailureRollsBackTheParentMapping() = runBlocking {
        store.assetTransaction {
            execSQL("CREATE TRIGGER reject_manual_revision BEFORE INSERT ON manual_mapping_revision BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        }
        assertEquals(ManualMappingResult.ConstraintRefused, store.manualMappings().record(change(241, ManualMappingScope.Root, "e", null, null, "saturn", null)))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM manual_mapping") { check(it.step()); assertEquals(0L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM manual_mapping_revision") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun ignoredRevisionInsertCannotAcknowledgeAnUnsavedChoice() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER ignore_revision BEFORE INSERT ON manual_mapping_revision BEGIN SELECT RAISE(IGNORE); END") }
        assertEquals(ManualMappingResult.ConstraintRefused, store.manualMappings().record(change(242, ManualMappingScope.Root, "f", null, null, "nes", null)))
        assertCounts(0, 0)
    }

    @Test fun alteredParentCannotAcknowledgeAChoiceBoundToTheWrongScope() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER alter_mapping AFTER INSERT ON manual_mapping BEGIN UPDATE manual_mapping SET scopeTargetDigest='${"f".repeat(64)}' WHERE mappingId=NEW.mappingId; END") }
        assertEquals(ManualMappingResult.ConstraintRefused, store.manualMappings().record(change(243, ManualMappingScope.Root, "g", null, null, "nes", null)))
        assertCounts(0, 0)
    }

    @Test fun exhaustedRevisionNeverWrapsOrAcknowledgesAnInvisibleCorrection() = runBlocking {
        val value = change(244, ManualMappingScope.Root, "h", null, null, "nes", null)
        val writer = store.manualMappings(); assertTrue(writer.record(value) is ManualMappingResult.Recorded)
        store.assetTransaction { execSQL("UPDATE manual_mapping_revision SET mappingRevision=9223372036854775807") }
        assertEquals(ManualMappingResult.CapacityRefused, writer.record(value.copy(operationId=id(245), expectedRevision=Long.MAX_VALUE, selectedPlatformId="snes")))
        assertCounts(1, 1)
    }

    @Test fun malformedExplicitChoiceCannotDisappearIntoNoMapping() = runBlocking {
        val value = change(246, ManualMappingScope.Root, "i", null, null, "nes", null)
        val writer = store.manualMappings(); assertTrue(writer.record(value) is ManualMappingResult.Recorded)
        store.assetTransaction { execSQL("UPDATE manual_mapping SET scopeKind='wrong'") }
        assertEquals(ManualMappingResolution.Unavailable, writer.resolve(MappingResolutionContext(root,null,emptyList())))
        assertCounts(1, 1)
    }

    @Test fun everyWriteFaultRollsBackWithoutChangingExistingUserState() = runBlocking {
        val faults = listOf(
            "BEFORE INSERT ON manual_mapping BEGIN SELECT RAISE(IGNORE); END",
            "BEFORE INSERT ON manual_mapping BEGIN SELECT RAISE(ABORT,'fixture'); END",
            "AFTER INSERT ON manual_mapping_revision BEGIN UPDATE manual_mapping_revision SET selectedPlatformId='wrong'; END",
            "AFTER INSERT ON manual_mapping_revision BEGIN UPDATE manual_mapping_revision SET operationDigest='${"a".repeat(64)}'; END",
            "AFTER INSERT ON manual_mapping_revision BEGIN UPDATE manual_mapping SET origin='Other'; END",
            "AFTER INSERT ON manual_mapping_revision BEGIN UPDATE library_root SET availabilityRevision=availabilityRevision+1; END",
        )
        for (fault in faults) {
            store.assetTransaction { execSQL("CREATE TRIGGER fail_mapping $fault") }
            val result = store.manualMappings().record(change(247, ManualMappingScope.Root,"j",null,null,"nes",null))
            assertTrue(result.toString(), result==ManualMappingResult.ConstraintRefused || result==ManualMappingResult.ScopeIneligible)
            assertCounts(0,0)
            store.assetTransaction {
                execSQL("DROP TRIGGER fail_mapping")
                usePrepared("SELECT availabilityRevision FROM library_root WHERE rootId='$root'") { check(it.step()); assertEquals(1L,it.getLong(0)) }
                usePrepared("SELECT value,revision FROM user_field WHERE fieldKey='manual.preference.follow'") { check(it.step()); assertEquals("1",it.getText(0)); assertEquals(4L,it.getLong(1)) }
            }
        }
    }

    @Test fun ignoredCorrectionPreservesThePriorChoiceAndExactOldRetryNeverRevertsNewerIntent() = runBlocking {
        val writer = store.manualMappings()
        val first = change(248,ManualMappingScope.Root,"k",null,null,"nes",null)
        val original = (writer.record(first) as ManualMappingResult.Recorded).value
        val next = first.copy(operationId=id(249),expectedRevision=1,selectedPlatformId="snes")
        store.assetTransaction { execSQL("CREATE TRIGGER ignore_mapping BEFORE INSERT ON manual_mapping_revision BEGIN SELECT RAISE(IGNORE); END") }
        assertEquals(ManualMappingResult.ConstraintRefused,writer.record(next))
        assertEquals(ManualMappingResolution.Resolved(original),writer.resolve(MappingResolutionContext(root,null,emptyList())))
        assertCounts(1,1)
        store.assetTransaction { execSQL("DROP TRIGGER ignore_mapping") }
        val updated = (writer.record(next) as ManualMappingResult.Recorded).value
        assertEquals(ManualMappingResult.AlreadyRecorded(original),writer.record(first))
        assertEquals(ManualMappingResolution.Resolved(updated),writer.resolve(MappingResolutionContext(root,null,emptyList())))
        assertCounts(1,2)
    }

    @Test fun originalCallerCancellationAtEveryWriteBoundaryRollsBack() = runBlocking {
        for (cut in listOf("parent","revision","commit")) {
            val owner = Job()
            val writer = ManualMappings(store,store.snapshot().generation) { if (it==cut) owner.cancel() }
            try { withContext(owner) { writer.record(change(250,ManualMappingScope.Root,"l",null,null,"nes",null)) } }
            catch (_: kotlinx.coroutines.CancellationException) { }
            finally { owner.cancel() }
            assertCounts(0,0)
        }
    }

    @Test fun delimiterAmbiguityCannotTurnAnotherRequestIntoAnExactRetry() = runBlocking {
        val writer = store.manualMappings()
        val first = change(251,ManualMappingScope.Ancestor,"m",null,"a|b","c",null)
        val recorded = (writer.record(first) as ManualMappingResult.Recorded).value
        assertEquals(ManualMappingResult.Conflict(recorded),writer.record(first.copy(ancestorDocumentId="a",selectedPlatformId="b|c")))
        assertEquals(ManualMappingResult.AlreadyRecorded(recorded),writer.record(first))
        assertCounts(1,1)
    }

    @Test fun malformedRetainedRowsNeverBecomeInheritedFallbackOrGetRepaired() = runBlocking {
        val mutations = listOf(
            "UPDATE manual_mapping_revision SET mappingRevision=1.5",
            "UPDATE manual_mapping_revision SET mappingRevision=0",
            "UPDATE manual_mapping_revision SET cleared=1.5",
            "UPDATE manual_mapping_revision SET cleared=1",
            "UPDATE manual_mapping_revision SET selectedPlatformId=NULL",
            "UPDATE manual_mapping_revision SET operationId='1-1-1-1-1'",
            "UPDATE manual_mapping_revision SET operationDigest='invalid'",
            "UPDATE manual_mapping SET origin='Other'",
            "UPDATE manual_mapping SET ancestorDocumentId='unexpected'",
            "DELETE FROM manual_mapping_revision",
        )
        for (mutation in mutations) {
            val writer = store.manualMappings(); val first = change(252,ManualMappingScope.Root,"n",null,null,"nes",null)
            assertTrue(writer.record(first) is ManualMappingResult.Recorded)
            store.assetTransaction { execSQL(mutation) }
            assertEquals(mutation,ManualMappingResolution.Unavailable,writer.resolve(MappingResolutionContext(root,null,emptyList())))
            assertEquals(mutation,ManualMappingResult.ConstraintRefused,writer.record(first.copy(operationId=id(253),expectedRevision=1)))
            store.assetTransaction { execSQL("DELETE FROM manual_mapping_revision"); execSQL("DELETE FROM manual_mapping") }
        }
    }

    @Test fun oversizedLatestScopeAndHostileInputsRefuseWithoutWrites() = runBlocking {
        val writer = store.manualMappings(); val first = change(254,ManualMappingScope.Ancestor,"o",null,"folder","nes",null)
        for (hostile in listOf("bad\u0000id", "\uD800", "x".repeat(4097))) {
            assertEquals(ManualMappingResult.ScopeIneligible,writer.record(first.copy(ancestorDocumentId=hostile)))
            assertEquals(ManualMappingResolution.Unavailable,writer.resolve(MappingResolutionContext(root,null,listOf(hostile))))
        }
        assertEquals(ManualMappingResult.ScopeIneligible,writer.record(first.copy(selectedPlatformId="x".repeat(257))))
        assertCounts(0,0)
        store.assetTransaction {
            repeat(1025) { index ->
                val mapping=id(10000L+index); val operation=id(20000L+index)
                execSQL("INSERT INTO manual_mapping(mappingId,sourceRootId,scopeKind,scopeTargetDigest,contentSetId,ancestorDocumentId,origin) VALUES ('$mapping','$root','Ancestor','${hex(index)}',NULL,'folder-$index','User')")
                execSQL("INSERT INTO manual_mapping_revision VALUES ('$mapping',1,'$operation','${hex(index)}','nes',0)")
            }
        }
        assertEquals(ManualMappingResolution.Unavailable,writer.resolve(MappingResolutionContext(root,null,listOf("folder-0"))))
        assertCounts(1025,1025)
    }

    private suspend fun assertCounts(parents: Long, revisions: Long) = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM manual_mapping") { check(it.step()); assertEquals(parents,it.getLong(0)) }
        usePrepared("SELECT COUNT(*) FROM manual_mapping_revision") { check(it.step()); assertEquals(revisions,it.getLong(0)) }
    }

    private fun change(seed: Long, scope: ManualMappingScope, token: String, content: UUID?, ancestor: String?, platform: String?, expected: Long?) =
        ManualMappingChange(id(seed), id(seed + 100), root, scope, hex(token.hashCode()), content, ancestor, platform, expected)
    private fun id(value: Long) = UUID(0, value)
    private fun hex(value: Int) = value.toString(16).padStart(64, '0')
}
