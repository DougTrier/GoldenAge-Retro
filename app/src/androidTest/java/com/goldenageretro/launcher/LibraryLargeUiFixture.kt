/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.icu.text.Collator
import android.icu.util.VersionInfo
import android.os.SystemClock
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ProviderStore
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Closure363 (baselines 197, 363; INV-01/09/88–90/155): one owned, current real store holding a fictional
 * 100,000-game Library for public-reader and later UI prerequisites. It follows [GenreEditorFixture]'s ownership: a
 * UUID cache root behind its own context, the public [ProviderStore] initializes and closes its same owner, then the
 * bundled SQLite seeds the complete graph while that owner is closed, and readers open it only after the head is
 * published. Writes use foreign keys ON and synchronous FULL on the store's own WAL file, in transactions of [BATCH]
 * games, each statement prepared once per batch; nothing retains a 100,000-entry list. Titles, ids and documents are
 * derived from [SEED] and the index alone. Synthetic documents are not launchable game access, scanner throughput or
 * owner data, and this fixture never opens a primary, personal or live app database.
 *
 * Stored title evidence is written exactly as the current internal LibraryBrowseTitles.source derives it (Root-supplied
 * read-only reference, sha256 845b57eb…bbba): the display label itself, its NFKC lower-case normalized title, the
 * tertiary/canonical ICU key of the label, and the group of its first NFKC code point (a decimal digit's own digit,
 * else an A–Z Latin base letter, else "#"). Each [Group]'s stored letter is written out here, not computed from that
 * internal class, so the readers' own re-derivation is an independent check of every row they page.
 */
internal class LibraryLargeUiFixture {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val root = File(instrumentation.targetContext.cacheDir, "library-large-ui-${UUID.randomUUID()}")
    val context: Context = LargeUiFixtureContext(instrumentation.targetContext, root)
    val file: File
    private val generation: UUID

    /** Wall time of synthetic preparation alone; never a scan, import or read measurement. */
    val preparationNanos: Long

    init {
        var initialized = false
        try {
            assertTrue("prerequisite: the product's schema ($SCHEMA) is at least 67, the one these tables were checked " +
                "against", SCHEMA >= 67L)
            generation = runBlocking {
                val store = ProviderStore.open(context, STORE)
                try { store.status().generation } finally { store.close() }
            }
            val directory = context.noBackupFilesDir.listFiles().orEmpty().single { it.name.startsWith("database-") }
            val active = directory.listFiles().orEmpty().single { it.isDirectory && it.name.startsWith("g-") }
            file = File(active, "database.db")
            val started = SystemClock.elapsedRealtimeNanos()
            database().use { db ->
                writer(db)
                db.prepare("PRAGMA user_version").use { check(it.step()); assertEquals(SCHEMA, it.getLong(0)) }
                assertEmpty(db)
                seed(db)
                db.prepare("PRAGMA user_version").use { check(it.step()); assertEquals(SCHEMA, it.getLong(0)) }
            }
            preparationNanos = SystemClock.elapsedRealtimeNanos() - started
            initialized = true
        } finally {
            if (!initialized) eraseOwnedRoot()
        }
    }

    fun database(): SQLiteConnection = BundledSQLiteDriver()
        .open(file.canonicalPath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW)
        .apply {
            execSQL("PRAGMA foreign_keys=ON")
            execSQL("PRAGMA synchronous=FULL")
            execSQL("PRAGMA busy_timeout=250")
        }

    /** Detaches nothing of its own; drains the same public owner, then erases only this resolved cache root. */
    fun close() {
        runBlocking { ProviderStore.open(context, STORE).close() }
        eraseOwnedRoot()
    }

    private fun eraseOwnedRoot() {
        assertTrue(root.canonicalPath.startsWith(instrumentation.targetContext.cacheDir.canonicalPath + File.separator))
        if (root.exists()) assertTrue(root.deleteRecursively())
    }

    /** The connection that seeds is the store's own WAL file with foreign keys ON and synchronous FULL. */
    private fun writer(db: SQLiteConnection) {
        fun pragma(name: String) = db.prepare("PRAGMA $name").use { check(it.step()); it.getText(0) }
        assertEquals("prerequisite: foreign keys ON on the fixture writer", "1", pragma("foreign_keys"))
        assertEquals("prerequisite: synchronous FULL on the fixture writer", "2", pragma("synchronous"))
        assertEquals("prerequisite: the store's journal is WAL", "wal", pragma("journal_mode"))
    }

    /** A freshly initialized owner holds no Library graph or head; nothing is overwritten or merged. */
    private fun assertEmpty(db: SQLiteConnection) {
        for (table in listOf("library_root", "game_identity", "library_projection_head", "library_browse_head",
            "library_browse_entry")) {
            db.prepare("SELECT COUNT(*) FROM $table").use {
                check(it.step()); assertEquals("prerequisite: a fresh owned store has no $table rows", 0L, it.getLong(0))
            }
        }
    }

    private fun seed(db: SQLiteConnection) {
        val source = UUID.randomUUID().toString()
        val scan = UUID.randomUUID().toString()
        val browse = UUID.randomUUID().toString()
        val action = UUID.randomUUID().toString()
        val locale = Locale.getDefault()
        val collator = Collator.getInstance(locale).apply {
            strength = Collator.TERTIARY
            decomposition = Collator.CANONICAL_DECOMPOSITION
        }
        // Parents first; no head exists until the last transaction, so no reader can see a partial build.
        transaction(db) {
            db.execSQL("INSERT INTO library_root VALUES ('$ROOT',NULL,NULL,'available',1,NULL,NULL,NULL)")
            bound(db, "INSERT INTO scan_generation VALUES (?,'$ROOT',1,'complete_staged',1,NULL,NULL,NULL,NULL,0,NULL)", scan)
            bound(db, "INSERT INTO scan_action VALUES (?,1,'finished',NULL,1,NULL)", action)
            bound(db, "INSERT INTO library_projection_build VALUES (?,?,?, ?,1,1,1,0,1,NULL,0,1,1,'published',NULL," +
                "NULL,NULL,NULL,NULL,NULL,1,$COUNT,$COUNT,0,0,$COUNT,1,1)",
                source, generation.toString(), action, UUID.randomUUID().toString())
            bound(db, "INSERT INTO library_projection_root VALUES (?,'$ROOT',?,1,1,'available','included')", source, scan)
            bound(db, "INSERT INTO library_browse_build VALUES (?,?,?,1,?,?,1,'published',NULL,?,1,1,$COUNT,$COUNT,0,$COUNT)",
                browse, generation.toString(), source, locale.toLanguageTag(),
                "android-icu-${VersionInfo.ICU_VERSION}-tertiary-nfkc1", gameId(COUNT - 1).toString())
        }
        var first = 0
        while (first < COUNT) {
            val range = first until minOf(first + BATCH, COUNT)
            transaction(db) { games(db, range, source, scan, browse, locale, collator) }
            first = range.last + 1
        }
        transaction(db) {
            bound(db, "INSERT INTO library_projection_count VALUES (?,'all','',$COUNT,0,$COUNT,0)", source)
            bound(db, "INSERT INTO library_projection_head VALUES ('local_library',?,1)", source)
            bound(db, "INSERT INTO library_browse_head VALUES ('local_library',?,1)", browse)
            db.prepare("PRAGMA foreign_key_check").use {
                assertFalse("Fixture graph has complete foreign keys", it.step())
            }
        }
    }

    /** One batch: identity, observation, projection input and entry, then browse entry, each prepared once. */
    private fun games(db: SQLiteConnection, range: IntRange, source: String, scan: String, browse: String,
        locale: Locale, collator: Collator) {
        rows(db, "INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)", range) { s, i ->
            s.bindText(1, gameId(i).toString())
        }
        rows(db, "INSERT INTO scan_observation(generationId,documentId,displayName) VALUES (?,?,?)", range) { s, i ->
            s.bindText(1, scan); s.bindText(2, document(i)); s.bindText(3, title(i))
        }
        rows(db, "INSERT INTO library_projection_input VALUES (?,'$ROOT',?,?,1,1,'game',NULL,?,NULL)", range) { s, i ->
            s.bindText(1, source); s.bindText(2, document(i)); s.bindText(3, scan); s.bindText(4, gameId(i).toString())
        }
        rows(db, "INSERT INTO library_projection_entry VALUES " +
            "(?,?,'$ROOT',?,?,NULL,'included','unclassified',NULL,NULL,NULL,0,NULL)", range) { s, i ->
            s.bindText(1, source); s.bindText(2, gameId(i).toString()); s.bindText(3, document(i)); s.bindText(4, scan)
        }
        rows(db, "INSERT INTO library_browse_entry VALUES (?,?,?,?,?,NULL,'unclassified',0,?,'source-label',?,?,0,?)",
            range) { s, i ->
            val title = title(i)
            s.bindText(1, browse); s.bindText(2, gameId(i).toString()); s.bindText(3, source); s.bindText(4, scan)
            s.bindText(5, document(i)); s.bindText(6, title)
            s.bindText(7, Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(locale))
            s.bindText(8, group(i)); s.bindBlob(9, collator.getCollationKey(title).toByteArray())
        }
    }

    private fun transaction(db: SQLiteConnection, block: () -> Unit) {
        db.execSQL("BEGIN IMMEDIATE")
        var committed = false
        try {
            block()
            db.execSQL("COMMIT")
            committed = true
        } finally {
            if (!committed) db.execSQL("ROLLBACK")
        }
    }

    private fun bound(db: SQLiteConnection, sql: String, vararg text: String) = db.prepare(sql).use { s ->
        text.forEachIndexed { index, value -> s.bindText(index + 1, value) }
        s.step()
    }

    private fun rows(db: SQLiteConnection, sql: String, range: IntRange, bind: (SQLiteStatement, Int) -> Unit) =
        db.prepare(sql).use { s ->
            for (index in range) {
                bind(s, index)
                s.step()
                s.reset()
                s.clearBindings()
            }
        }

    /** One independently known title group: [count] games from [first], titled "[stem] 000000" upward. */
    data class Group(val letter: String, val stem: String, val first: Int, val count: Int) {
        val last: Int get() = first + count - 1
    }

    companion object {
        const val STORE = "goldenage-retro.db"
        /**
         * The store's current schema, read from the product's own `DatabaseGenerations.VERSION` (internal to
         * core:persistence, so reached as the app's other store tests reach `DatabaseGenerations`). A literal 65 here
         * went stale when schema 66 (67788594) and 67 (00e919d0) shipped and failed every corpus class at preparation
         * (baseline 538). The fourteen tables seeded here are identical from 65 to 67 in the exported schemas; a later
         * change to one of them still fails loudly at its positional insert or the foreign-key check, and the readers'
         * own re-derivation checks every row they page.
         */
        val SCHEMA: Long = Class.forName("com.goldenageretro.persistence.DatabaseGenerations").getField("VERSION")
            .getInt(null).toLong()
        const val COUNT = 100_000
        const val BATCH = 500
        const val PAGE = 48
        const val SEED = "gar363:library-large-ui:v1"
        private const val ROOT = "library-large-ui-fixture"

        /**
         * Index order is the intended title order: a small "#" group ('@' is neither a digit nor a Latin letter), a
         * small "7" digit group, A running well past the first page, F wholly beyond it, Z last. Every other letter
         * (for example Q) and every other digit (for example 3) is absent.
         */
        val HASH = Group("#", "@ Hash Hall", 0, 12)
        val SEVEN = Group("7", "7 Seas Saga", 12, 12)
        val A = Group("A", "Amber Atlas", 24, 40_000)
        val F = Group("F", "Falcon Field", 40_024, 30_000)
        val Z = Group("Z", "Zephyr Zone", 70_024, 29_976)
        val GROUPS = listOf(HASH, SEVEN, A, F, Z)
        val ABSENT = listOf("Q", "3")

        fun group(index: Int): String = groupOf(index).letter
        fun groupOf(index: Int): Group = GROUPS.single { index in it.first..it.last }
        fun gameId(index: Int): UUID {
            require(index in 0 until COUNT)
            return UUID.nameUUIDFromBytes("$SEED:$index".toByteArray(Charsets.UTF_8))
        }
        fun title(index: Int): String = groupOf(index).let { "%s %06d".format(Locale.ROOT, it.stem, index - it.first) }
        fun document(index: Int): String = "large-%06d".format(Locale.ROOT, index)
    }
}

/** Context scope is a unique owned cache root; Room absolute paths and generation storage remain inside it. */
private class LargeUiFixtureContext(base: Context, private val root: File) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this
    override fun getDatabasePath(name: String): File =
        if (File(name).isAbsolute) File(name) else File(File(root, "databases"), name)
    override fun getNoBackupFilesDir(): File = File(root, "no-backup").also { it.mkdirs() }
}
