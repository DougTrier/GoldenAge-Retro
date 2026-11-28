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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.execSQL
import android.icu.text.Collator
import android.icu.util.VersionInfo
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryGenreEditor
import com.goldenageretro.persistence.LibraryGenreIdentity
import com.goldenageretro.persistence.LibraryGenreOpen
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.UnifiedLibraryRefresh
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Test-only real store in a unique cache directory (baseline141; INV-01/89–96/332). Public ProviderStore initializes
 * and closes its same owner without provider I/O. The same bundled SQLite seeds a complete fictional graph
 * while closed;
 * all observed genre writes/search use the actual public APIs. This is not scanner qualification or owner data.
 */
internal class GenreEditorFixture(gameCount: Int = 9) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val root = File(instrumentation.targetContext.cacheDir, "genre-editor-${UUID.randomUUID()}")
    val context: Context = GenreFixtureContext(instrumentation.targetContext, root)
    private val owners = mutableListOf<ViewModelStore>()
    private val generation: UUID
    private val epoch: Long
    val file: File
    val games = (0 until gameCount.also { require(it in 1..128) }).map { game(it) }

    init {
        var initialized = false
        try {
            val status = runBlocking {
                val store = ProviderStore.open(context, STORE)
                try { store.status() } finally { store.close() }
            }
            generation = status.generation
            epoch = status.epoch
            val directory = context.noBackupFilesDir.listFiles().orEmpty().single { it.name.startsWith("database-") }
            val active = directory.listFiles().orEmpty().single { it.isDirectory && it.name.startsWith("g-") }
            file = File(active, "database.db")
            database().use { db ->
                db.prepare("SELECT sqlite_version()").use { version ->
                    check(version.step())
                    if (versionReported.compareAndSet(false, true)) {
                        println("GENRE_EDITOR_SQLITE_VERSION=${version.getText(0)}")
                    }
                }
                seed(db)
            }
            initialized = true
        } finally {
            // Constructor failures precede @After ownership; connection/store finally blocks have already run.
            if (!initialized) eraseOwnedRoot()
        }
    }

    /** Fixed fictional presentation; neither paths nor title guesses become genre identity. */
    private fun game(index: Int): LibraryGamePreview = LibraryGamePreview(UUID.randomUUID(), null,
        "Cloud Harbor Dash $index: The Grand Tour of the Forgotten Islands", LibraryTitleSource.SOURCE_LABEL,
        false, null, null, 0, 0, 1, true)

    fun identity(index: Int = 0) = LibraryGenreIdentity(generation, epoch, games[index].gameId, 1)
    fun database(): SQLiteConnection = BundledSQLiteDriver()
        .open(file.canonicalPath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW)
        .apply {
            execSQL("PRAGMA foreign_keys=ON")
            // Same bounded contention allowance as the real owner, including its initial qualification read.
            execSQL("PRAGMA busy_timeout=250")
        }

    /** Executes workspace actions on their actual Main owner; instrumentation propagates exceptions. */
    fun <T> main(action: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(action()) }
        return result.get()
    }

    fun workspace(saved: SavedStateHandle = SavedStateHandle()): GenreWorkspace = main {
        GenreWorkspace(context, saved).also { workspace ->
            owners += ViewModelStore().also { it.put("genre", workspace) }
        }
    }

    /** Clear the actual ViewModelStore; accepted durable work must remain owned by the shared store. */
    fun clearWorkspace(workspace: GenreWorkspace) = main {
        val owner = owners.single { it["genre"] === workspace }
        owner.clear()
        owners.remove(owner)
    }

    fun drain() = runBlocking { ProviderStore.open(context, STORE).close() }

    /**
     * Publishes the unified index over the seeded library through the app's own refresh, as a scan does: the Library's
     * cards read that index since baseline 648, so a case that opens a card needs it (October 15, 2026: the cards
     * stayed empty, "0 of 9 shown", and the details cases waited 30 s every night since October 12).
     */
    fun publishUnified() = runBlocking {
        assertEquals("the unified index is published over the fixture's games",
            UnifiedLibraryRefresh.Outcome.PUBLISHED, UnifiedLibraryRefresh.now(context))
    }

    /** Capture-only real admission hold; callback waits locally, with no open SQL transaction or UI work. */
    fun withWriterAdmission(action: () -> Unit) = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val store = ProviderStore.open(context, STORE)
        val held = async(Dispatchers.IO) {
            store.withCredentialInventory {
                entered.complete(Unit)
                withTimeout(20_000) { release.await() }
            }
        }
        try {
            withTimeout(5_000) { entered.await() }
            action()
        } finally {
            release.complete(Unit)
            held.await()
        }
    }

    fun session(workspace: GenreWorkspace, index: Int = 0): GenreSession {
        val game = games[index]
        val flow = main { workspace.acquire(game.gameId, game.identityLinkRevision, game.editable) }
        val state = runBlocking { withTimeout(20_000) { flow.first { it != GenreOpenState.Loading } } }
        assertTrue("Actual canonical editor opens: $state", state is GenreOpenState.Opened)
        return (state as GenreOpenState.Opened).session
    }

    fun settled(session: GenreSession) = runBlocking {
        withTimeout(20_000) { session.state.first { it.stored.status != LibraryGenreStatus.PENDING } }
    }

    fun editor(index: Int = 0): LibraryGenreEditor = runBlocking {
        val opened = LibraryGenreEditor.open(context, games[index].gameId, 1, UUID.randomUUID())
        assertTrue(opened is LibraryGenreOpen.Opened)
        (opened as LibraryGenreOpen.Opened).editor
    }

    /** A real failed transaction, removed explicitly for exact retry; only the unique test store is affected. */
    fun failWrites(on: Boolean) = database().use { db ->
        if (on) db.execSQL("CREATE TRIGGER genre_fixture_failure BEFORE INSERT ON user_game_genre " +
            "BEGIN SELECT RAISE(ABORT,'genre fixture write refused'); END")
        else db.execSQL("DROP TRIGGER genre_fixture_failure")
    }

    fun receiptCount(): Int = database().use { db ->
        db.prepare("SELECT COUNT(*) FROM user_game_genre_receipt").use { row ->
            check(row.step())
            row.getLong(0).toInt()
        }
    }

    /** Detach observation before the same public owner drains/closes; erase only this resolved cache root. */
    fun close() {
        main { owners.forEach { it.clear() }; owners.clear() }
        drain()
        eraseOwnedRoot()
    }

    private fun eraseOwnedRoot() {
        assertTrue(root.canonicalPath.startsWith(instrumentation.targetContext.cacheDir.canonicalPath + File.separator))
        if (root.exists()) assertTrue(root.deleteRecursively())
    }

    private fun seed(db: SQLiteConnection) {
        db.execSQL("BEGIN IMMEDIATE")
        var committed = false
        try {
            val source = UUID.randomUUID().toString()
            val scan = UUID.randomUUID().toString()
            val browse = UUID.randomUUID().toString()
            val action = UUID.randomUUID().toString()
            db.execSQL("INSERT INTO library_root VALUES ('genre-fixture',NULL,NULL,'available',1,NULL,NULL,NULL)")
            db.execSQL("INSERT INTO scan_generation VALUES " +
                "(?,'genre-fixture',1,'complete_staged',1,NULL,NULL,NULL,NULL,0,NULL)", arrayOf(scan))
            db.execSQL("INSERT INTO scan_action VALUES (?,1,'finished',NULL,1,NULL)", arrayOf(action))
            seedProjection(db, source, action, scan)
            seedBrowse(db, source, browse, scan)
            db.prepare("PRAGMA foreign_key_check").use {
                assertFalse("Fixture graph has complete foreign keys", it.step())
            }
            db.execSQL("COMMIT")
            committed = true
        } finally {
            if (!committed) db.execSQL("ROLLBACK")
        }
        db.prepare("PRAGMA user_version").use { check(it.step()); assertEquals(LibraryLargeUiFixture.SCHEMA, it.getLong(0)) }
    }

    private fun seedProjection(db: SQLiteConnection, source: String, action: String, scan: String) {
        db.execSQL("INSERT INTO library_projection_build VALUES (?,?,?, ?,1,1,1,0,1,NULL,0,1,1,'published',NULL," +
            "NULL,NULL,NULL,NULL,NULL,1,${games.size},${games.size},0,0,${games.size},1,1)",
            arrayOf(source, generation.toString(), action, UUID.randomUUID().toString()))
        db.execSQL("INSERT INTO library_projection_root VALUES (?,'genre-fixture',?,1,1,'available','included')",
            arrayOf(source, scan))
        games.forEachIndexed { index, game ->
            db.execSQL("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)", arrayOf(game.gameId.toString()))
            db.execSQL("INSERT INTO scan_observation(generationId,documentId,displayName) VALUES (?,?,?)",
                arrayOf(scan, "$index", game.title))
            db.execSQL("INSERT INTO library_projection_input VALUES (?,'genre-fixture',?,?,1,1,'game',NULL,?,NULL)",
                arrayOf(source, "$index", scan, game.gameId.toString()))
            db.execSQL("INSERT INTO library_projection_entry VALUES " +
                "(?,?,'genre-fixture',?,?,NULL,'included','unclassified',NULL,NULL,NULL,0,NULL)",
                arrayOf(source, game.gameId.toString(), "$index", scan))
        }
        db.execSQL("INSERT INTO library_projection_count VALUES (?,'all','',${games.size},0,${games.size},0)", arrayOf(source))
        db.execSQL("INSERT INTO library_projection_head VALUES ('local_library',?,1)", arrayOf(source))
    }

    private fun seedBrowse(db: SQLiteConnection, source: String, browse: String, scan: String) {
        val locale = Locale.getDefault()
        val collator = Collator.getInstance(locale).apply {
            strength = Collator.TERTIARY
            decomposition = Collator.CANONICAL_DECOMPOSITION
        }
        db.execSQL("INSERT INTO library_browse_build VALUES (?,?,?,1,?,?,1,'published',NULL,?,1,1,${games.size},${games.size},0,${games.size})",
            arrayOf(browse, generation.toString(), source, locale.toLanguageTag(),
                "android-icu-${VersionInfo.ICU_VERSION}-tertiary-nfkc1", games.last().gameId.toString()))
        games.forEachIndexed { index, game ->
            val title = checkNotNull(game.title)
            val normalized = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(locale)
            db.execSQL("INSERT INTO library_browse_entry VALUES " +
                "(?,?,?,?,?,NULL,'unclassified',0,?,'source-label',?,'C',0,?)",
                arrayOf(browse, game.gameId.toString(), source, scan, "$index", title, normalized,
                    collator.getCollationKey(title).toByteArray()))
        }
        db.execSQL("INSERT INTO library_browse_head VALUES ('local_library',?,1)", arrayOf(browse))
    }

    private companion object {
        const val STORE = "goldenage-retro.db"
        val versionReported = AtomicBoolean(false)
    }
}

/** Native statement binding for fixed fixture SQL only; no parser, interpolation or production decision is replaced. */
private fun SQLiteConnection.execSQL(query: String, arguments: Array<out Any?>) = prepare(query).use { statement ->
    arguments.forEachIndexed { index, value ->
        when (value) {
            null -> statement.bindNull(index + 1)
            is String -> statement.bindText(index + 1, value)
            is ByteArray -> statement.bindBlob(index + 1, value)
            else -> error("Fixture SQL accepts only explicit strings, blobs and null")
        }
    }
    statement.step()
}

/** Context scope is a unique owned cache root; Room absolute paths and generation storage remain inside it. */
private class GenreFixtureContext(base: Context, private val root: File) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this
    override fun getDatabasePath(name: String): File =
        if (File(name).isAbsolute) File(name) else File(File(root, "databases"), name)
    override fun getNoBackupFilesDir(): File = File(root, "no-backup").also { it.mkdirs() }
    // Scraped media and hand edits (ScrapedMedia, GameEdits) live under filesDir. Fixture game IDs repeat in every
    // fixture, so the app's own filesDir carried one case's pictures and details into the next (INV-849, baseline 1160).
    override fun getFilesDir(): File = File(root, "files").also { it.mkdirs() }
}
