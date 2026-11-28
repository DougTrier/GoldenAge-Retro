/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actual store reads; every damaged baseline is independent and healthy before its one injected corruption. */
@RunWith(AndroidJUnit4::class)
class ProviderLibraryReadsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun resetProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    private data class Sample(val fixture: LibraryScanFixture, val source: UUID, val game: UUID,
        val configuration: Long, val birth: Long, val target: ProviderBirthTarget) {
        val store: DurableStore get() = fixture.store
        val api: GameProviders get() = GameProviders.forTesting(store)
    }

    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 7000): ProviderWrite.Durable {
        val meta = store.assetTransaction { it }
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }

    private suspend fun configured(store: DurableStore, id: UUID): Long = write(store,
        ProviderAction.Configure(GameProviderInstance(id, GameProviderKind.ANDROID, "Android"), 0)).revision

    private fun target(item: String) = ProviderBirthTarget(UUID.randomUUID(), item, "Observed title",
        AndroidGameLocator("games.sample", "games.sample.Main", 0), 0)

    private suspend fun admit(store: DurableStore, source: UUID, configuration: Long, game: UUID,
        item: String, target: ProviderBirthTarget): Long = write(store,
        ProviderAction.Admit(source, configuration, game, item, 0, 0, listOf(target))).revision

    private suspend fun withSample(test: suspend (Sample) -> Unit) = withLibraryScanFixture { fixture ->
        val source = UUID.randomUUID(); val game = UUID.randomUUID(); val target = target("target")
        val configuration = configured(fixture.store, source)
        val birth = admit(fixture.store, source, configuration, game, "group", target)
        val sample = Sample(fixture, source, game, configuration, birth, target)
        val healthy = sample.api.binding(source, "group") as ProviderBindingRead.Ready
        assertEquals(game, healthy.binding.gameId); assertEquals(birth, healthy.binding.bindingRevision)
        assertEquals(birth, healthy.binding.birthRevision); assertEquals(birth, healthy.binding.currentIdentityLinkRevision)
        assertEquals(7000L, healthy.binding.firstSeenMillis)
        assertEquals(1, (sample.api.bindings(source) as ProviderBindingsRead.Ready).items.size)
        test(sample)
    }

    /** Controlled damage only in this disposable database; restore every exact trigger before the facade read. */
    private fun damage(sample: Sample, table: String, sql: String, afterDrop: () -> Unit = {}) {
        val path = DatabaseGenerations.activeFile(context, sample.fixture.name).path
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("PRAGMA foreign_keys=OFF")
            // Match the store's existing bounded writer budget while its async invalidation writer drains.
            db.execSQL("PRAGMA busy_timeout=250")
            // Obtain the fixture writer before any DDL; a refused BEGIN changes nothing and escapes unchanged.
            db.execSQL("BEGIN IMMEDIATE")
            try {
                val guards = db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND tbl_name=?").use {
                    stmt -> stmt.bindText(1, table)
                    buildList { while (stmt.step()) add(stmt.getText(0) to stmt.getText(1)) }
                }
                guards.forEach { (name, _) -> db.execSQL("DROP TRIGGER \"$name\""); afterDrop() }
                db.execSQL(sql)
                // The live store may already have put a missing guard back (found October 15, 2026: "trigger ... already
                // exists"); the exact original replaces whatever stands there.
                guards.forEach { (name, definition) -> db.execSQL("DROP TRIGGER IF EXISTS \"$name\""); db.execSQL(definition) }
                db.execSQL("COMMIT")
            } catch (failure: Throwable) {
                try { db.execSQL("ROLLBACK") }
                catch (rollback: Throwable) { failure.addSuppressed(rollback) }
                throw failure
            }
        }
    }

    private suspend fun refused(read: suspend () -> Any?) {
        var failed = false
        try { read() } catch (_: IllegalStateException) { failed = true }
        assertTrue("A healthy matched row must become an explicit corruption failure", failed)
    }

    @Test fun coherentTwoPageOrderingIncludes7fffAnd8000() = runBlocking {
        withLibraryScanFixture { fixture ->
            val source = UUID.randomUUID(); val configuration = configured(fixture.store, source)
            val items = (1..49).map { "${if (it < 25) "7fff" else "8000"}-item-${it.toString().padStart(4, '0')}" }
            for (item in items) admit(fixture.store, source, configuration, UUID.randomUUID(), item, target(item))
            val api = GameProviders.forTesting(fixture.store)
            val first = api.bindings(source) as ProviderBindingsRead.Ready
            assertEquals(48, first.items.size)
            val cursor = requireNotNull(first.next); assertEquals(items[47], cursor.afterGameItemId)
            val second = api.bindings(source, cursor) as ProviderBindingsRead.Ready
            assertEquals(1, second.items.size); assertNull(second.next); assertEquals(first.stamp, second.stamp)
            assertEquals(items, (first.items + second.items).map { it.gameItemId })
        }
    }

    @Test fun staleStampReturnsChanged() = runBlocking {
        withSample { s ->
            val first = s.api.bindings(s.source) as ProviderBindingsRead.Ready
            val cursor = ProviderBindingCursor(first.stamp, s.source, "group")
            assertTrue(s.api.bindings(s.source, cursor) is ProviderBindingsRead.Ready)
            configured(s.store, UUID.randomUUID())
            assertEquals(ProviderBindingsRead.Changed, s.api.bindings(s.source, cursor))
            assertEquals(ProviderBindingsRead.Changed,
                s.api.bindings(s.source, cursor.copy(instanceId = UUID.randomUUID())))
        }
    }

    @Test fun explicitUnsetVsAbsenceAndAliases() = runBlocking {
        for (mode in listOf("alias", "tombstone", "other-kind")) withSample { s ->
            assertTrue(s.api.binding(s.source, "missing") is ProviderBindingRead.Absent)
            val sql = when (mode) {
                "alias" -> {
                    val parent = UUID.randomUUID()
                    s.store.assetTransaction { usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,?,0)") {
                        it.bindText(1, parent.toString()); it.bindLong(2, s.birth); it.step()
                    } }
                    "UPDATE game_identity SET canonicalGameId='$parent' WHERE gameId='${s.game}'"
                }
                "tombstone" -> "UPDATE game_identity SET tombstoned=1 WHERE gameId='${s.game}'"
                else -> "UPDATE game_identity SET kind='local_library' WHERE gameId='${s.game}'"
            }
            damage(s, "game_identity", sql)
            val retained = s.api.binding(s.source, "group") as ProviderBindingRead.Ready
            assertNull(retained.binding.currentIdentityLinkRevision)
            assertEquals(s.game, retained.binding.gameId); assertEquals(7000L, retained.binding.firstSeenMillis)
        }
    }

    @Test fun retainedBirthAndBindingAfterUnrelated() = runBlocking {
        withSample { s ->
            val before = (s.api.binding(s.source, "group") as ProviderBindingRead.Ready).binding
            val choice = write(s.store, ProviderAction.Choose(s.game, s.birth, s.target.targetId, 0))
            val preference = (s.api.preference(s.game) as ProviderPreferenceRead.Ready).view
            configured(s.store, UUID.randomUUID())
            write(s.store, ProviderAction.Admit(s.source, s.configuration, s.game, "group", s.birth, s.birth,
                listOf(s.target.copy(observedLabel = "New label", expectedObservationRevision = s.birth))), 9000)
            assertEquals(before, (s.api.binding(s.source, "group") as ProviderBindingRead.Ready).binding)
            val kept = (s.api.preference(s.game) as ProviderPreferenceRead.Ready).view
            assertEquals(preference.copy(stamp = kept.stamp), kept)
            assertTrue(kept.stamp.storeRevision > preference.stamp.storeRevision)
            assertEquals(choice.revision, preference.choiceRevision)
        }
    }

    @Test fun corruptNumericTypesRefused() = runBlocking {
        for (value in listOf("-1", "0", "1.5", "'not-an-integer'")) withSample { s ->
            damage(s, "game_provider_library_binding", "UPDATE game_provider_library_binding SET bindingRevision=$value")
            refused { s.api.binding(s.source, "group") }; refused { s.api.bindings(s.source) }
        }
    }

    @Test fun aheadOfStoreRevisionRefused() = runBlocking {
        for ((table, field) in listOf("game_library_birth" to "birthRevision", "game_provider_library_binding" to
            "bindingRevision", "game_identity" to "linkRevision", "game_provider_instance" to "configurationRevision")) {
            withSample { s ->
                val ahead = s.store.assetTransaction { it.revision } + 1
                damage(s, table, "UPDATE $table SET $field=$ahead")
                refused { s.api.binding(s.source, "group") }; refused { s.api.bindings(s.source) }
            }
        }
    }

    @Test fun malformedUuidAliasRefused() = runBlocking {
        withSample { s ->
            damage(s, "game_identity", "UPDATE game_identity SET canonicalGameId='bad' WHERE gameId='${s.game}'")
            refused { s.api.bindings(s.source) }
        }
    }

    @Test fun overlongItemRefused() = runBlocking {
        for (size in listOf(1025, 4097)) withSample { s ->
            damage(s, "game_provider_library_binding", "UPDATE game_provider_library_binding SET gameItemId='${"a".repeat(size)}'")
            refused { s.api.bindings(s.source) }
        }
    }

    @Test fun blankControlAndBlobItemsRefused() = runBlocking {
        for (value in listOf("''", "'   '", "char(10)", "X'FF'")) withSample { s ->
            damage(s, "game_provider_library_binding", "UPDATE game_provider_library_binding SET gameItemId=$value")
            refused { s.api.bindings(s.source) }
        }
    }

    @Test fun invalidCallerAndCursorKeysRefused() = runBlocking {
        withSample { s ->
            val read = s.api.bindings(s.source) as ProviderBindingsRead.Ready
            for (key in listOf("", " ", "\n", "a".repeat(1025), "\uD800")) {
                refused { s.api.binding(s.source, key) }
                refused { s.api.bindings(s.source, ProviderBindingCursor(read.stamp, s.source, key)) }
            }
        }
    }

    @Test fun missingInstanceIdentityBirthRefused() = runBlocking {
        withSample { s ->
            damage(s, "game_identity", "DELETE FROM game_identity WHERE gameId='${s.game}'")
            refused { s.api.binding(s.source, "group") }
        }
    }

    @Test fun missingInstanceRefused() = runBlocking {
        withSample { s ->
            damage(s, "game_provider_instance", "DELETE FROM game_provider_instance WHERE instanceId='${s.source}'")
            refused { s.api.binding(s.source, "group") }
        }
    }

    @Test fun missingBirthRefused() = runBlocking {
        withSample { s ->
            damage(s, "game_library_birth", "DELETE FROM game_library_birth WHERE gameId='${s.game}'")
            refused { s.api.binding(s.source, "group") }
        }
    }

    @Test fun directCanonicalLinkWithCorruptBindingRevisionRefused() = runBlocking {
        withSample { s ->
            assertEquals(s.birth, s.store.assetTransaction { ProviderLibraryStored.canonicalLink(this, s.game) })
            damage(s, "game_provider_library_binding", "UPDATE game_provider_library_binding SET bindingRevision=-1")
            refused { s.store.assetTransaction { ProviderLibraryStored.canonicalLink(this, s.game) } }
        }
    }

    @Test fun missingExactGuardRefused() = runBlocking {
        withSample { s ->
            BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, s.fixture.name).path).use { db ->
                db.execSQL("DROP TRIGGER provider_library_guard_game_provider_library_binding_update")
            }
            refused { s.api.bindings(s.source) }; refused { s.api.binding(s.source, "group") }
        }
    }

    @Test fun cancellationPropagation() = runBlocking {
        withSample { s ->
            var cancelled = false
            try { coroutineScope { cancel(); s.api.bindings(s.source) } }
            catch (_: CancellationException) { cancelled = true }
            assertTrue("Actual facade cancellation must propagate", cancelled)
        }
    }

    private fun exactFixtureGuards(sample: Sample): List<Pair<String, String>> =
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, sample.fixture.name).path).use { db ->
            db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' ORDER BY name").use { statement ->
                buildList { while (statement.step()) add(statement.getText(0) to statement.getText(1)) }
            }
        }

    @Test fun blockedFixtureWriterRetainsOriginalBusyErrorAndExactGuards() = runBlocking {
        withSample { s ->
            val guards = exactFixtureGuards(s)
            val before = (s.api.binding(s.source, "group") as ProviderBindingRead.Ready).binding
            val path = DatabaseGenerations.activeFile(context, s.fixture.name).path
            val failure = BundledSQLiteDriver().open(path).use { holder ->
                holder.execSQL("BEGIN IMMEDIATE")
                try { runCatching {
                    damage(s, "game_provider_library_binding",
                        "UPDATE game_provider_library_binding SET bindingRevision=bindingRevision")
                }.exceptionOrNull() }
                finally { holder.execSQL("ROLLBACK") }
            }
            assertTrue("original BUSY code5 must not be masked by duplicate-trigger cleanup",
                failure is android.database.SQLException && failure.message?.contains("Error code: 5,") == true)
            assertEquals("blocked fixture writer changes no exact trigger", guards, exactFixtureGuards(s))
            assertEquals("blocked fixture writer changes no retained binding", before,
                (s.api.binding(s.source, "group") as ProviderBindingRead.Ready).binding)
        }
    }

    @Test fun interruptedFixtureDropRetainsOriginalErrorAndExactGuards() = runBlocking {
        withSample { s ->
            val guards = exactFixtureGuards(s)
            val before = (s.api.binding(s.source, "group") as ProviderBindingRead.Ready).binding
            val marker = IllegalStateException("fixture first dropped trigger")
            var drops = 0
            val failure = runCatching {
                damage(s, "game_provider_library_binding",
                    "UPDATE game_provider_library_binding SET bindingRevision=bindingRevision") {
                    drops++; throw marker
                }
            }.exceptionOrNull()
            assertEquals("one actual partial drop", 1, drops)
            assertTrue("original partial-drop error must survive cleanup", failure === marker)
            assertEquals("interrupted fixture restores every exact trigger", guards, exactFixtureGuards(s))
            assertEquals("interrupted fixture preserves retained binding", before,
                (s.api.binding(s.source, "group") as ProviderBindingRead.Ready).binding)
        }
    }
}
