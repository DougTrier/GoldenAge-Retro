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
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Independent proof clock integrity and the real copied-generation70→71 upgrade, with synthetic stores only. */
@RunWith(AndroidJUnit4::class)
class LibraryAliasEpoch862Test {
    @Test fun freshClockRejectsReplacementDeletionAndTemporaryShadow() = runBlocking {
        withLibraryScanFixture { f ->
            assertEquals(0L, f.store.assetTransaction { LibraryAliasEpoch.current(this) })
            for (sql in listOf("DELETE FROM library_alias_epoch", "UPDATE library_alias_epoch SET revision=-1",
                "INSERT OR REPLACE INTO library_alias_epoch VALUES (1,0)",
                "INSERT INTO library_alias_epoch VALUES (2,0)")) {
                val refused = try { f.store.assetTransaction { execSQL(sql) }; false } catch (_: Exception) { true }
                assertTrue(sql, refused)
                assertEquals(0L, f.store.assetTransaction { LibraryAliasEpoch.current(this) })
            }
            try {
                f.store.assetTransaction {
                    execSQL("CREATE TEMP TRIGGER alias862_shadow BEFORE UPDATE ON library_alias_epoch BEGIN SELECT 1; END")
                    assertEquals(null, LibraryAliasEpoch.current(this))
                    error("862 rollback shadow")
                }
            } catch (expected: IllegalStateException) { assertEquals("862 rollback shadow", expected.message) }
            assertEquals(0L, f.store.assetTransaction { LibraryAliasEpoch.current(this) })
        }
    }

    @Test fun missingReplacedAndExhaustedDefinitionsNeverBecomeZero() = runBlocking {
        withLibraryScanFixture { f ->
            for (fault in listOf("missing", "replaced", "exhausted")) {
                try {
                    f.store.assetTransaction {
                        val name = "library_alias_clock_guard_update"
                        val definition = usePrepared("SELECT sql FROM sqlite_master WHERE type='trigger' AND name=?") {
                            it.bindText(1, name); check(it.step()); it.getText(0)
                        }
                        execSQL("DROP TRIGGER $name")
                        if (fault == "replaced") execSQL("CREATE TRIGGER $name BEFORE UPDATE ON library_alias_epoch BEGIN SELECT 1; END")
                        if (fault == "exhausted") {
                            execSQL("UPDATE library_alias_epoch SET revision=9223372036854775807")
                            execSQL(definition)
                        }
                        assertEquals(fault, null, LibraryAliasEpoch.current(this))
                        error("862 rollback " + fault)
                    }
                } catch (expected: IllegalStateException) { assertEquals("862 rollback " + fault, expected.message) }
                assertEquals(0L, f.store.assetTransaction { LibraryAliasEpoch.current(this) })
            }
        }
    }

    @Test fun copiedSeventyUpgradePreservesEveryOldFingerprintAndSourceBytes() = runBlocking {
        val old = GenerationFingerprintQueries.forVersion(70)
        val current = GenerationFingerprintQueries.forVersion(71)
        assertEquals(old, current.filterKeys { it in old })
        assertEquals(old.keys.toList(), current.keys.filter { it in old })
        assertEquals(setOf("library_alias_epoch", LibraryAliasEpoch.TRIGGER_TABLE), current.keys - old.keys)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withLibraryScanFixture { f ->
            f.store.snapshot(); f.store.close()
            val name = "migration-test-alias862-${UUID.randomUUID()}.db"
            val source = context.getDatabasePath(name)
            DatabaseGenerations.activeFile(context, f.name).copyTo(source)
            try {
                BundledSQLiteDriver().open(source.absolutePath).use { db ->
                    val names = db.prepare("SELECT name FROM sqlite_master WHERE type='trigger' AND name GLOB 'library_alias_clock_*'").use {
                        buildList { while (it.step()) add(it.getText(0)) }
                    }
                    assertEquals(9, names.size)
                    names.forEach { db.execSQL("DROP TRIGGER " + it) }
                    db.execSQL("DROP TABLE library_scrape_item")
                    db.execSQL("DROP TABLE library_scrape_job")
                    db.execSQL("DROP TABLE library_alias_epoch"); db.execSQL("PRAGMA user_version=70")
                }
                val bytes = source.readBytes()
                val before = (1..70).associateWith { DatabaseGenerations.fingerprint(source, it) }
                val migrated = DurableStore.open(context, name)
                try {
                    migrated.snapshot()
                    assertEquals(0L, migrated.assetTransaction { LibraryAliasEpoch.current(this) })
                } finally { migrated.close() }
                val active = DatabaseGenerations.activeFile(context, name)
                assertNotEquals(source, active)
                assertArrayEquals(bytes, source.readBytes())
                for ((version, fingerprint) in before) assertEquals("schema" + version, fingerprint,
                    DatabaseGenerations.fingerprint(active, version))
                assertEquals(
            listOf(listOf(DatabaseGenerations.VERSION.toString())),
            providerUpgradeRows(active, "PRAGMA user_version"),
        )
                withLibraryScanFixture { fresh ->
                    fresh.store.snapshot()
                    val freshFile = DatabaseGenerations.activeFile(context, fresh.name)
                    for (sql in listOf("PRAGMA table_info(library_alias_epoch)",
                        "SELECT name,sql FROM sqlite_master WHERE type='trigger' AND name GLOB 'library_alias_clock_*' ORDER BY name")) {
                        assertEquals(providerUpgradeRows(freshFile, sql), providerUpgradeRows(active, sql))
                    }
                }
            } finally { deleteTestDatabase(context, name) }
        }
    }

    @Test fun historicalCheckedHideDigestStaysExactAndNewAuthorityHasItsOwnIdentity() {
        fun id(last: Int) = UUID.fromString("00000000-0000-4000-8000-00000000000" + last)
        val set = GameStateSet(id(1), 6, id(2), id(3), GameStateField.Hidden, 7, 8, true)
        val historical = CheckedGameStateSet(set, LibraryScopeAuthority(id(4), id(5), 9, 10, 11))
        assertEquals("a8d506918359d07f1dc43077b9e2dafe5642356602f9bc53cd720cc18889a346", historical.digest())
        val current = historical.copy(authority = historical.authority.copy(aliasClock = 0))
        assertNotEquals(historical.digest(), current.digest())
        assertNotEquals(current.digest(), current.copy(authority = current.authority.copy(aliasClock = 1)).digest())
    }

    @Test fun aLegacyCaptureCannotOmitANewNonzeroProofRevision() {
        val generation = UUID.randomUUID()
        val browse = UUID.randomUUID()
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title)
        val summary = LibraryBrowseSummary(browse, UUID.randomUUID(), true, 0, 0, 0, false, 2,
            scope = LibraryBrowseScope.LIBRARY_VISIBLE)
        val change = LibraryChangeStamp(generation.toString(), browse.toString(), 1, 2, 0, 0, aliasClock = 7)
        val authority = LibraryScopeAuthority(generation, browse, 1, 0, 0, aliasClock = 7)
        val displayed = LibraryPlatformRead.Ready(summary, emptyList(), change, authority, null)
        val selected = LibrarySelectionSnapshot(generation, 1, query.context(UUID.randomUUID()), 0, 0)
        val command = LibraryCaptureCommand(UUID.randomUUID(), selected, query, LibraryCaptureMode.AllMatches, displayed, 0)
        assertEquals(64, command.digest().length)
        val omitted = command.copy(displayed = displayed.copy(authority = authority.copy(aliasClock = null)))
        val refused = try { omitted.digest(); false } catch (_: IllegalArgumentException) { true }
        assertTrue("legacy capture authority cannot omit a nonzero proof revision", refused)
        val legacy = omitted.copy(displayed = omitted.displayed.copy(change = change.copy(aliasClock = 0)))
        assertEquals("genuine historical zero-fence identity stays readable", 64, legacy.digest().length)
        val newer = command.copy(displayed = displayed.copy(change = change.copy(aliasClock = 8),
            authority = authority.copy(aliasClock = 8)))
        assertNotEquals(command.digest(), newer.digest())
    }
}
