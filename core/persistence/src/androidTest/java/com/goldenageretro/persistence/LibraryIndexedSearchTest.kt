/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.content.ContextWrapper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Current ordered membership and fallback against an isolated store, seeded through the normal publishers. */
@RunWith(AndroidJUnit4::class)
class LibraryIndexedSearchTest {
    @Test fun overLimitSnapshotMatchesStrictPagesAndGenresWithoutWritingAnIndex() = runBlocking {
        library { fixture ->
            val strict = checkNotNull(LibraryEffectiveGenreSearchInput.readValidatedUnified(
                fixture.context, LibraryBrowseScope.LIBRARY_VISIBLE, includeOffline = false))
            val limit = UnifiedLibraryBrowseReader.PAGE_SIZE
            assertTrue(strict.games.size > limit)
            val snapshot = checkNotNull(LibraryIndexedSearch.read(fixture.context, cacheLimit = limit) {
                throw AssertionError("the over-limit search should use one paged snapshot")
            })
            assertEquals(strict.games, snapshot.games)
            assertEquals(strict.genres, snapshot.genres)
            assertEquals(strict.resolutions, snapshot.resolutions)
            assertEquals(strict.authority, snapshot.authority)
            assertEquals(strict.summary.totals, snapshot.summary.totals)
            assertTrue(strict.summary.stamp.sameView(snapshot.summary.stamp))
            for ((words, labels) in EXPECTED) {
                assertEquals(labels.map { fixture.games.getValue(it).gameId }, fixture.hits(snapshot, words))
            }
            assertTrue("the snapshot must stay out of the persistent cache", !fixture.indexFile.exists())
            // If the transient view leaked into the RAM cache, this read would skip building the disk index.
            assertEquals(strict.games, fixture.fromEmptyIndex().games)
        }
    }

    @Test fun theSameOrderedMatchesComeFromDiskAfterTheStoreReopens() = runBlocking {
        library { fixture ->
            val strict = checkNotNull(LibraryEffectiveGenreSearchInput.readValidatedUnified(
                fixture.context, LibraryBrowseScope.LIBRARY_VISIBLE, includeOffline = false))
            assertTrue("the reference spans multiple browse pages", strict.games.size > UnifiedLibraryBrowseReader.PAGE_SIZE)
            val seed = fixture.fromEmptyIndex()
            assertEquals(strict.games, seed.games)
            assertEquals(strict.genres, seed.genres)
            assertEquals(strict.resolutions, seed.resolutions)
            assertTrue(strict.summary.stamp.sameView(seed.summary.stamp))
            fixture.store.close()
            val cached = fixture.fromDisk()
            assertEquals(strict.games, cached.games)
            assertEquals(strict.genres, cached.genres)
            assertEquals(strict.resolutions, cached.resolutions)
            assertEquals(strict.authority, cached.authority)
            assertTrue(strict.summary.stamp.sameView(cached.summary.stamp))
            for ((words, labels) in EXPECTED) {
                val expected = labels.map { fixture.games.getValue(it).gameId }
                assertEquals("strict ordered identities for $words", expected, fixture.hits(strict, words))
                assertEquals("persisted ordered identities for $words", expected, fixture.hits(cached, words))
            }
        }
    }

    @Test fun userEditsAndSameAuthorityRawGenreChangesInvalidateTheIndex() = runBlocking {
        library { fixture ->
            fixture.fromEmptyIndex()
            val alpha = fixture.games.getValue("NFL Alpha")
            val fairway = fixture.games.getValue("Fairway Legends")
            val links = fixture.games.getValue("Links Masters")
            effectiveUser(fixture.store, alpha.flow(), emptyList(), fixture.edits.getValue("NFL Alpha"))
            val edited = fixture.fromChangedIndex()
            assertEquals("the explicit empty decision is known", emptySet<String>(), edited.genres.getValue(alpha.gameId))
            assertTrue(edited.resolutions.getValue(alpha.gameId) is GenreProvenance.Resolution.Resolved)
            val expectedFootball = listOf("Gridiron Classic", "NFL Beta", "Soccer Club").map {
                fixture.games.getValue(it).gameId
            }
            assertEquals(expectedFootball, fixture.hits(fixture.fromDisk(), "Football"))

            // Raw corruption into another valid taxonomy value keeps the authority and game count unchanged.
            val before = effectiveStamp(fixture.store)
            fixture.store.assetTransaction {
                usePrepared("UPDATE user_game_genre_member SET genreId=? WHERE gameId=? AND genreId=?") {
                    it.bindText(1, "tennis")
                    it.bindText(2, fairway.gameId.toString())
                    it.bindText(3, "golf")
                    it.step()
                }
            }
            assertEquals("the ordinary authority alone cannot spot this corruption", before, effectiveStamp(fixture.store))
            val refreshed = fixture.fromChangedIndex()
            assertEquals(edited.games.map { it.gameId }, refreshed.games.map { it.gameId })
            assertEquals(listOf(links.gameId), fixture.hits(refreshed, "Golf"))
            assertEquals(listOf(links.gameId), fixture.hits(fixture.fromDisk(), "Golf"))
        }
    }

    @Test fun aWellFormedSameCountSubstitutionFallsBackToTheStrictLibrary() = runBlocking {
        library { fixture ->
            val strict = fixture.fromEmptyIndex()
            fixture.fromDisk()
            val first = strict.games.first()
            val falseIdentity = UUID(0, 1)
            assertTrue(strict.games.none { it.gameId == falseIdentity })
            val changed = LibrarySearchIndex.Entry(first.copy(gameId = falseIdentity), GenreProvenance.Resolution.None)
            val payload = LibrarySearchIndexCodec.encode(changed)
            assertEquals(changed, LibrarySearchIndexCodec.decode(payload))
            BundledSQLiteDriver().open(fixture.indexFile.absolutePath, SQLITE_OPEN_READWRITE).use { db ->
                db.prepare("UPDATE search_entries SET payload=? WHERE position=0").use {
                    it.bindBlob(1, payload)
                    it.step()
                }
                db.prepare("SELECT COUNT(*) FROM search_entries").use {
                    assertTrue(it.step())
                    assertEquals(strict.games.size.toLong(), it.getLong(0))
                }
            }
            val recovered = fixture.fromChangedIndex()
            assertEquals(strict.games.map { it.gameId }, recovered.games.map { it.gameId })
            assertEquals(strict.games.map { it.gameId }, fixture.fromDisk().games.map { it.gameId })
        }
    }

    private class Fixture(val context: Context, val store: DurableStore, val games: Map<String, LibraryGamePreview>,
        val edits: Map<String, Long>) {
        val indexFile: File get() = File(context.cacheDir, "library-search-index-v1.sqlite")

        suspend fun fromEmptyIndex(): LibraryEffectiveGenreSearchInput.UnifiedReady {
            assertTrue("each fixture starts with no derived index", !indexFile.exists())
            val result = fromChangedIndex()
            if (!indexFile.isFile || indexFile.length() == 0L) {
                // Fail on the missing index, while exposing any underlying write error only in this fixture.
                val entries = result.games.map { LibrarySearchIndex.Entry(it, result.resolutions.getValue(it.gameId)) }
                val writeFailure = runCatching { LibrarySearchIndex.write(context, "isolated-storage-probe", entries) }
                    .exceptionOrNull()
                throw AssertionError("the actual SQLite index was written", writeFailure)
            }
            return result
        }

        suspend fun fromChangedIndex(): LibraryEffectiveGenreSearchInput.UnifiedReady {
            return checkNotNull(LibraryIndexedSearch.read(context) {
                throw AssertionError("an eligible default Library should seed the index from one read snapshot")
            })
        }

        suspend fun fromDisk(): LibraryEffectiveGenreSearchInput.UnifiedReady =
            checkNotNull(LibraryIndexedSearch.read(context) { throw AssertionError("expected a persisted index hit") })

        suspend fun hits(input: LibraryEffectiveGenreSearchInput.UnifiedReady, words: String): List<UUID> {
            val query = input.interpret(words)
            val ready = if (query.genreIds.isEmpty()) input
                else checkNotNull(LibraryEffectiveGenreSearchInput.refreshOffline(context, input))
            return ready.match(query).games.map { it.gameId }
        }
    }

    private suspend fun library(test: suspend (Fixture) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(target.cacheDir.toPath(), "library-index-test-").toFile()
        val context = IndexTestContext(target, root)
        val store = DurableStore.open(context, STORE)
        try {
            val scan = LibraryScanFixture(store, STORE)
            val names = GENRES.keys + (1..UnifiedLibraryBrowseReader.PAGE_SIZE).map { "Unclassified fixture $it" }
            scan.flatFiles = names.withIndex().associate { (index, name) ->
                "$name.nes" to ByteArray(32) { index.toByte() }
            }
            scan.roots(1)
            publishLibrary(scan)
            val locale = Locale.getDefault().toLanguageTag()
            val publication = UnifiedLibraryPublicationProgress.forStore(store, locale).publish()
            assertTrue("the fixture's unified Library publishes: $publication",
                publication is UnifiedLibraryPublication.Published)
            // Resolve independently from the ordinary Library, before calling the index or search matcher.
            val games = LibraryBulkFixture(scan).games().associateBy { it.title?.removeSuffix(".nes").orEmpty() }
            assertTrue("the scanned fixtures exist by their exact names", games.keys.containsAll(GENRES.keys))
            val edits = GENRES.mapNotNull { (name, genre) ->
                genre?.let { name to effectiveUser(store, games.getValue(name).flow(), listOf(it)) }
            }.toMap()
            test(Fixture(context, store, games, edits))
        } finally {
            DurableStore.open(context, STORE).close()
            check(root.deleteRecursively())
        }
    }

    private class IndexTestContext(base: Context, private val root: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File =
            if (name.startsWith(File.separator)) File(name) else File(File(root, "databases"), name)
        override fun getNoBackupFilesDir(): File = File(root, "no-backup").also { it.mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").also { it.mkdirs() }
    }

    private companion object {
        const val STORE = "goldenage-retro.db"
        val GENRES = mapOf("NFL Alpha" to "american-football", "NFL Beta" to "american-football",
            "Gridiron Classic" to "american-football", "Soccer Club" to "football",
            "Fairway Legends" to "golf", "Links Masters" to "golf", "Generic Puzzle" to null)
        val EXPECTED = mapOf(
            "NFL" to listOf("NFL Alpha", "NFL Beta"),
            "Football" to listOf("Gridiron Classic", "NFL Alpha", "NFL Beta", "Soccer Club"),
            "American Football" to listOf("Gridiron Classic", "NFL Alpha", "NFL Beta"),
            "Golf" to listOf("Fairway Legends", "Links Masters"),
            "Soccer" to listOf("Soccer Club"),
        )
    }
}
