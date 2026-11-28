/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.icu.text.Collator
import androidx.sqlite.SQLiteConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.A
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.ABSENT
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.COUNT
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.F
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.GROUPS
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.HASH
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.PAGE
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.SCHEMA
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.SEVEN
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.Z
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.gameId
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.group
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.title
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure363 corpus prerequisites (baseline 363; INV-09/88–90/155): the owned 100,000-game [LibraryLargeUiFixture]
 * is current, complete and coherent by independent raw SQL, and the current public [LibraryBrowseCatalog] and
 * [LibrarySearchInput] read it with exact counts, 48/49 paging by known title identity and whole-scope alphabet seek.
 * These qualify test data and public-reader prerequisites only: no MainActivity, Library UI, scan, game access,
 * stale-query delivery, release candidate or leaf. The corpus is read-only here, so one owned store serves the class.
 */
@RunWith(AndroidJUnit4::class)
class LibraryLargeUiFixtureTest {
    companion object {
        private var shared: LibraryLargeUiFixture? = null
        private val fixture: LibraryLargeUiFixture get() = checkNotNull(shared) { "prerequisite: the corpus was prepared" }

        @JvmStatic @BeforeClass fun prepare() {
            shared = LibraryLargeUiFixture()
            println("LIBRARY_LARGE_UI_PREPARATION_MS=${shared!!.preparationNanos / 1_000_000}")
        }

        @JvmStatic @AfterClass fun release() {
            shared?.close()
            shared = null
        }
    }

    private fun long(db: SQLiteConnection, sql: String, vararg text: String): Long = db.prepare(sql).use { s ->
        text.forEachIndexed { index, value -> s.bindText(index + 1, value) }
        check(s.step()); s.getLong(0).also { check(!s.step()) { "one row from: $sql" } }
    }

    private fun page(read: suspend (LibraryBrowseCatalog) -> LibraryBrowseView): LibraryBrowseView.Page = runBlocking {
        val catalog = LibraryBrowseCatalog.open(fixture.context)
        try {
            val view = read(catalog)
            assertTrue("the public reader returns a page: $view", view is LibraryBrowseView.Page)
            view as LibraryBrowseView.Page
        } finally {
            catalog.close()
        }
    }

    /** Exact schema, foreign keys, one complete head and 100,000 distinct entries in exactly the known groups. */
    @Test fun corpusIsCurrentCompleteAndCoherentByRawSql() {
        fixture.database().use { db ->
            assertEquals("current canonical schema", SCHEMA, long(db, "PRAGMA user_version"))
            assertEquals("foreign keys ON", 1L, long(db, "PRAGMA foreign_keys"))
            db.prepare("PRAGMA foreign_key_check").use { assertFalse("no foreign-key violation", it.step()) }
            db.prepare("PRAGMA journal_mode").use { check(it.step()); assertEquals("wal", it.getText(0)) }
            assertEquals("one browse head", 1L, long(db, "SELECT COUNT(*) FROM library_browse_head"))
            assertEquals("one projection head", 1L, long(db, "SELECT COUNT(*) FROM library_projection_head"))
            val browse = db.prepare("SELECT browseId FROM library_browse_head WHERE scopeKind='local_library'").use {
                check(it.step()); it.getText(0)
            }
            val source = db.prepare("SELECT buildId FROM library_projection_head WHERE sourceKind='local_library'").use {
                check(it.step()); it.getText(0)
            }
            assertEquals("the browse head reads the projection head's build", source,
                db.prepare("SELECT sourceBuildId FROM library_browse_build WHERE browseId=?").use {
                    it.bindText(1, browse); check(it.step()); it.getText(0)
                })
            val total = COUNT.toLong()
            assertEquals("head entries", total, long(db, "SELECT COUNT(*) FROM library_browse_entry WHERE browseId=?", browse))
            assertEquals("distinct head games", total,
                long(db, "SELECT COUNT(DISTINCT gameId) FROM library_browse_entry WHERE browseId=?", browse))
            assertEquals("identities", total, long(db, "SELECT COUNT(*) FROM game_identity"))
            assertEquals("projection entries", total,
                long(db, "SELECT COUNT(*) FROM library_projection_entry WHERE buildId=?", source))
            assertEquals("browse visible count", total, long(db, "SELECT visibleCount FROM library_browse_build WHERE browseId=?", browse))
            assertEquals("browse scanned count", total, long(db, "SELECT scannedCount FROM library_browse_build WHERE browseId=?", browse))
            assertEquals("projection 'all' count", total,
                long(db, "SELECT entryCount FROM library_projection_count WHERE buildId=? AND scopeKind='all'", source))
            val groups = db.prepare("SELECT alphaGroup,COUNT(*) FROM library_browse_entry WHERE browseId=? GROUP BY alphaGroup").use {
                it.bindText(1, browse)
                buildMap { while (it.step()) put(it.getText(0), it.getLong(1)) }
            }
            assertEquals("exactly the known groups and sizes", GROUPS.associate { it.letter to it.count.toLong() }, groups)
            for (absent in ABSENT) assertFalse("group $absent is absent", absent in groups)
            for (index in listOf(HASH.first, HASH.last, SEVEN.first, A.first, PAGE - 1, PAGE, F.first, Z.first, COUNT - 1)) {
                db.prepare("SELECT displayTitle,alphaGroup FROM library_browse_entry WHERE browseId=? AND gameId=?").use {
                    it.bindText(1, browse); it.bindText(2, gameId(index).toString())
                    assertTrue("known game $index is in the head", it.step())
                    assertEquals("known title $index", title(index), it.getText(0))
                    assertEquals("known group $index", group(index), it.getText(1))
                }
            }
        }
    }

    /**
     * The first public page holds exactly the 48 first known titles and its continuation starts at the 49th. The title
     * order between groups is ICU's, checked here first as an explicit prerequisite, not assumed.
     */
    @Test fun firstPageHolds48KnownTitlesAndTheContinuationStartsAtThe49th() {
        val collator = Collator.getInstance(Locale.getDefault()).apply {
            strength = Collator.TERTIARY
            decomposition = Collator.CANONICAL_DECOMPOSITION
        }
        val firsts = GROUPS.map { title(it.first) }
        assertTrue("prerequisite: ICU orders the group stems as their index order: $firsts",
            firsts.zipWithNext().all { (a, b) -> collator.compare(a, b) < 0 })
        assertTrue("prerequisite: ICU orders numbering within a group",
            collator.compare(title(A.first), title(A.first + 1)) < 0 && collator.compare(title(PAGE - 1), title(PAGE)) < 0)
        runBlocking {
            val catalog = LibraryBrowseCatalog.open(fixture.context)
            try {
                val first = catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE)
                assertTrue("the public reader returns a page: $first", first is LibraryBrowseView.Page)
                first as LibraryBrowseView.Page
                assertEquals("whole visible count", COUNT.toLong(), first.summary.visibleCount)
                assertTrue("complete scope", first.summary.completeScope)
                assertEquals("first page ids", (0 until PAGE).map(::gameId), first.games.map { it.gameId })
                assertEquals("first page titles", (0 until PAGE).map(::title), first.games.map { it.title })
                val token = first.nextToken
                assertNotNull("a continuation exists", token)
                val second = catalog.next(checkNotNull(token))
                assertTrue("the continuation returns a page: $second", second is LibraryBrowseView.Page)
                second as LibraryBrowseView.Page
                assertEquals("the 49th game opens the second page", gameId(PAGE), second.games.first().gameId)
                assertEquals("second page ids", (PAGE until 2 * PAGE).map(::gameId), second.games.map { it.gameId })
                assertNotNull("more pages follow", second.nextToken)
            } finally {
                catalog.close()
            }
        }
    }

    /** Whole-scope seek reaches every known group, F wholly beyond the first page; an absent group is empty. */
    @Test fun wholeScopeLetterSeekReachesFBeyondTheFirstPageAndAbsentGroupsAreEmpty() {
        assertTrue("prerequisite: F begins beyond the first page", F.first >= PAGE)
        val f = page { it.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, letter = F.letter) }
        assertTrue("F found", f.letterFound)
        assertEquals("F seek is whole-scope counted", COUNT.toLong(), f.summary.visibleCount)
        assertEquals("F seek's page", (F.first until F.first + PAGE).map(::gameId), f.games.map { it.gameId })
        assertNotNull("F continues", f.nextToken)
        for (known in GROUPS) {
            val seek = page { it.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, letter = known.letter) }
            assertTrue("${known.letter} found", seek.letterFound)
            assertEquals("${known.letter} opens at its first known game", gameId(known.first), seek.games.first().gameId)
        }
        for (absent in ABSENT) {
            val seek = page { it.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, letter = absent) }
            assertFalse("$absent not found", seek.letterFound)
            assertTrue("$absent returns no games", seek.games.isEmpty())
            assertNull("$absent has no continuation", seek.nextToken)
        }
        val platforms = runBlocking { LibrarySearchInput.platforms(fixture.context) }
        assertTrue("platform metadata is readable: $platforms", platforms is LibraryPlatformRead.Ready)
        assertEquals("platform metadata counts the whole corpus", COUNT.toLong(),
            (platforms as LibraryPlatformRead.Ready).summary.visibleCount)
    }
}
