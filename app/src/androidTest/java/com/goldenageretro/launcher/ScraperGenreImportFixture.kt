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
import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.security.KeyStore
import android.icu.text.Collator
import android.icu.util.VersionInfo
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScraperGenreImport
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.persistence.GenreProvenance
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderCommand
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.persistence.ProviderMutation
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.persistence.ProviderResult
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreRead
import com.goldenageretro.persistence.SourceGenreRequest
import com.goldenageretro.persistence.SourceGenreWrite
import java.io.File
import java.text.Normalizer
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Disposable synthetic scraper-genre store (baseline435; INV-01/89–96/152/159/166/332). A unique cache root owns the
 * real shared-name store and the app's scraped media folder; nothing reaches the user's stores, vault, network, games
 * or personal namespace. The same bundled SQLite seeds a complete fictional published graph while the store is
 * closed, as GenreEditorFixture does; every observed source, provider and genre change then uses the public facades.
 * Synthetic ScreenScraper answers go through the app's real answer reader; no HTTP or Android component is replaced.
 */
internal class ScraperGenreImportFixture(gameCount: Int = 3, reopen: ScraperGenreReopen? = null,
    mixedArtPlatforms: Boolean = false) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val keysBefore = vaultKeys()
    private val root = reopen?.validatedRoot(instrumentation.targetContext)
        ?: File(instrumentation.targetContext.cacheDir.canonicalFile, "scraper-genre-${UUID.randomUUID()}")
    val context: Context = ScraperGenreFixtureContext(instrumentation.targetContext, root, reopen == null)
    val games = (0 until gameCount.also { require(it in 1..158) }).map { index ->
        if (reopen == null) game(index) else game(index, reopen.games[index])
    }.let { generated ->
        if (!mixedArtPlatforms) generated else {
            require(reopen == null && gameCount == 3)
            generated.sortedBy { it.gameId.toString() }.mapIndexed { index, game ->
                game.copy(platformId = if (index == 1) "windows" else "nes")
            }
        }
    }
    private val unclassified = games.count { it.platformId == null }
    private val generation: UUID
    private val file: File
    val store: ProviderStore
    val source: SourceGameGenres
    private var storeClosed = false

    init {
        var initialized = false
        try {
            require(reopen == null || reopen.games.size == gameCount)
            generation = runBlocking {
                val opened = ProviderStore.open(context, STORE)
                try { opened.status().generation } finally { opened.close() }
            }
            val directory = context.noBackupFilesDir.listFiles().orEmpty().single { it.name.startsWith("database-") }
            val active = directory.listFiles().orEmpty().single { it.isDirectory && it.name.startsWith("g-") }
            file = File(active, "database.db")
            if (reopen == null) database().use { seed(it) }
            else {
                check(file.isFile) { "Reopen requires the existing database" }
                check(generation == reopen.generation) { "Reopen generation changed" }
            }
            store = ProviderStore.open(context, STORE)
            source = store.sourceGenres()
            initialized = true
        } finally {
            if (!initialized && reopen == null) eraseOwnedRoot()
        }
    }

    /** Nonsecret existing-root identity for baseline477; never a database copy or authorization token. */
    fun reopenIdentity() = ScraperGenreReopen(root.name, games.map { it.gameId }, generation)

    /**
     * The adapter over this fixture's actual facade, with a fixed synthetic clock. [write] defaults to the real
     * facade write; a test may wrap that real write (Root C1), never replace the store.
     */
    fun importer(atMillis: Long = 5_000,
        write: suspend SourceGameGenres.(SourceGenreRequest) -> SourceGenreWrite = { set(it) }): ScraperGenreImport =
        ScraperGenreImport({ source }, { atMillis }, write)

    /**
     * The real single-game scraper on this fixture's context; its login uses a synthetic, never-created alias.
     * [stage] stands in only for the network string lookup inside the preview-aware lookup (Root C1).
     */
    fun scraper(importer: ScraperGenreImport = importer(),
        stage: (suspend (String, (Long, Long) -> Unit) -> ScrapeLookup)? = null): OneGameScrape =
        OneGameScrape(context, ScraperLogin(context, "goldenage.scraper.genre-test.${UUID.randomUUID()}"), importer, stage)

    /** Fixed fictional presentation; neither its title nor a provider title ever becomes genre identity. */
    private fun game(index: Int, id: UUID = UUID.randomUUID()): LibraryGamePreview = LibraryGamePreview(id, null,
        "Synthetic Lantern Run $index", LibraryTitleSource.SOURCE_LABEL, false, null, null, 0, 0, 1, true)

    /**
     * A synthetic `jeuInfos` game object read by the app's own reader: [genreIds] null leaves `genres` out (absent),
     * [malformed] puts a non-list there (rejected). Its provider title and ID are deliberately unrelated to the preview.
     */
    fun answer(genreIds: List<Int>?, malformed: Boolean = false): ScrapedGame = ScrapedGame.read(JSONObject().apply {
        put("id", "990001")
        put("noms", JSONArray().put(JSONObject().put("region", "wor").put("text", "Provider Title Unrelated")))
        put("synopsis", JSONArray().put(JSONObject().put("langue", "en").put("text", "Synthetic description.")))
        when {
            malformed -> put("genres", "not-a-list")
            genreIds != null -> put("genres", JSONArray().apply { genreIds.forEach { put(JSONObject().put("id", it)) } })
        }
    })

    suspend fun preference(enabled: Boolean): SourceGenreWrite {
        val before = source.state()
        return source.control(SourceGenreControl(before.generation, before.receiptEpoch, UUID.randomUUID(),
            before.sourceEpoch, before.providerRevision, enabled, 4_000))
    }

    /** Explicit user opt-in, the only way the source becomes enabled here. */
    suspend fun enable() {
        val result = preference(true)
        assertTrue("Explicit source opt-in commits: $result", result is SourceGenreWrite.Durable)
        assertTrue(source.state().authorized)
    }

    /** Ordinary ScreenScraper configuration with a synthetic opaque reference; never a vault key or credential. */
    suspend fun configure(reference: ProviderCredentialReference?, label: String = "ScreenScraper") {
        val before = store.read(SourceGameGenres.PROVIDER)
        val config = checkNotNull(ProviderConnection.create(SourceGameGenres.PROVIDER, label, true,
            "https://api.screenscraper.fr", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
        val result = store.change(ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(),
            before.record?.revision ?: 0, ProviderMutation.Put(config, reference)))
        assertTrue("Synthetic provider configuration commits: $result", result is ProviderResult.Durable)
    }

    fun syntheticReference() = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)

    /** The current verified observation, asserting the source metadata is structurally readable. */
    suspend fun observed(index: Int): GenreProvenance.SourceGenres? {
        val read = source.read(games[index].gameId, games[index].identityLinkRevision)
        assertTrue("Source metadata is readable: $read", read is SourceGenreRead.Ready)
        return (read as SourceGenreRead.Ready).observation
    }

    /** The scraped details file this fixture's media store wrote for [index]; media/details stay independent of genres. */
    fun details(index: Int): File = File(File(File(context.filesDir, "scraped"), games[index].gameId.toString()), "details.json")

    fun database(): SQLiteConnection = BundledSQLiteDriver()
        .open(file.canonicalPath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW)
        .apply {
            execSQL("PRAGMA foreign_keys=ON")
            execSQL("PRAGMA busy_timeout=250")
        }

    /** A real refused SQLite write of a source observation, removed explicitly before an exact retry. */
    fun failSourceWrites(on: Boolean) = database().use { db ->
        if (on) db.execSQL("CREATE TRIGGER scraper_genre_fixture_failure BEFORE INSERT ON source_game_genre " +
            "BEGIN SELECT RAISE(ABORT,'scraper genre fixture write refused'); END")
        else db.execSQL("DROP TRIGGER scraper_genre_fixture_failure")
    }

    /** Raw structural corruption of the stored observation, as the core's own unreadable regressions do. */
    fun corruptObservation() = database().use { it.execSQL("UPDATE source_game_genre SET sourceEpoch=X'31'") }

    /** Withdraws one game from the published browse graph after its scope was frozen. */
    fun unpublish(index: Int) = database().use {
        it.execSQL("DELETE FROM library_browse_entry WHERE gameId=?", arrayOf(games[index].gameId.toString()))
    }

    /** Closes the fixture's own owner once; a test may close it early to observe a closed store. */
    fun closeStore() {
        if (!storeClosed) {
            storeClosed = true
            runBlocking { store.close() }
        }
    }

    /**
     * Closes the fixture's own owner (idempotently), then erases only this resolved cache root and the vault keys made
     * since it opened. A vault under the root keeps its keys in the app's one Keystore, which a root cannot hold, so
     * erasing the root alone left them there until the vault's four-epoch budget refused every later fixture (INV-700).
     */
    fun close() {
        try { closeStore() } finally { try { eraseOwnedRoot() } finally { forgetOwnedVaultKeys() } }
    }

    private fun forgetOwnedVaultKeys() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        for (alias in vaultKeys() - keysBefore) store.deleteEntry(alias)
    }

    private fun eraseOwnedRoot() {
        assertTrue(root.canonicalPath.startsWith(instrumentation.targetContext.cacheDir.canonicalPath + File.separator))
        if (root.exists()) assertTrue(root.deleteRecursively())
    }

    private fun seed(db: SQLiteConnection) {
        db.execSQL("BEGIN IMMEDIATE")
        var committed = false
        try {
            val projection = UUID.randomUUID().toString()
            val scan = UUID.randomUUID().toString()
            val browse = UUID.randomUUID().toString()
            val action = UUID.randomUUID().toString()
            db.execSQL("INSERT INTO library_root VALUES ('scraper-genre-fixture',NULL,NULL,'available',1,NULL,NULL,NULL)")
            db.execSQL("INSERT INTO scan_generation VALUES " +
                "(?,'scraper-genre-fixture',1,'complete_staged',1,NULL,NULL,NULL,NULL,0,NULL)", arrayOf(scan))
            db.execSQL("INSERT INTO scan_action VALUES (?,1,'finished',NULL,1,NULL)", arrayOf(action))
            if (unclassified != games.size) db.execSQL(
                "INSERT OR IGNORE INTO platform(platformId,registryVersion) VALUES ('nes',1),('windows',4)")
            seedProjection(db, projection, action, scan)
            seedBrowse(db, projection, browse, scan)
            db.prepare("PRAGMA foreign_key_check").use {
                assertFalse("Fixture graph has complete foreign keys", it.step())
            }
            db.execSQL("COMMIT")
            committed = true
        } finally {
            if (!committed) db.execSQL("ROLLBACK")
        }
    }

    private fun seedProjection(db: SQLiteConnection, projection: String, action: String, scan: String) {
        db.execSQL("INSERT INTO library_projection_build VALUES (?,?,?, ?,1,1,1,0,1,NULL,0,1,1,'published',NULL," +
            "NULL,NULL,NULL,NULL,NULL,1,${games.size},${games.size},0,0,${games.size},1,1)",
            arrayOf(projection, generation.toString(), action, UUID.randomUUID().toString()))
        db.execSQL("INSERT INTO library_projection_root VALUES (?,'scraper-genre-fixture',?,1,1,'available','included')",
            arrayOf(projection, scan))
        games.forEachIndexed { index, game ->
            db.execSQL("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)", arrayOf(game.gameId.toString()))
            db.execSQL("INSERT INTO scan_observation(generationId,documentId,displayName) VALUES (?,?,?)",
                arrayOf(scan, "$index", game.title))
            db.execSQL("INSERT INTO library_projection_input VALUES (?,'scraper-genre-fixture',?,?,1,1,'game',NULL,?,NULL)",
                arrayOf(projection, "$index", scan, game.gameId.toString()))
            db.execSQL("INSERT INTO library_projection_entry VALUES " +
                "(?,?,'scraper-genre-fixture',?,?,NULL,?,?,?,NULL,NULL,0,NULL)",
                arrayOf(projection, game.gameId.toString(), "$index", scan,
                    if (game.platformId == null) "included" else "visible", classification(game), game.platformId))
        }
        db.execSQL("INSERT INTO library_projection_count VALUES (?,'all','',${games.size},0,$unclassified,0)",
            arrayOf(projection))
        games.mapNotNull { it.platformId }.groupingBy { it }.eachCount().forEach { (platform, count) ->
            db.execSQL("INSERT INTO library_projection_count VALUES (?,'platform',?,?,0,0,0)",
                arrayOf<Any?>(projection, platform, count))
        }
        db.execSQL("INSERT INTO library_projection_head VALUES ('local_library',?,1)", arrayOf(projection))
    }

    private fun seedBrowse(db: SQLiteConnection, projection: String, browse: String, scan: String) {
        val locale = Locale.getDefault()
        val collator = Collator.getInstance(locale).apply {
            strength = Collator.TERTIARY
            decomposition = Collator.CANONICAL_DECOMPOSITION
        }
        db.execSQL("INSERT INTO library_browse_build VALUES (?,?,?,1,?,?,1,'published',NULL,?,1,1,${games.size},${games.size},0,$unclassified)",
            arrayOf(browse, generation.toString(), projection, locale.toLanguageTag(),
                "android-icu-${VersionInfo.ICU_VERSION}-tertiary-nfkc1", games.last().gameId.toString()))
        games.forEachIndexed { index, game ->
            val title = checkNotNull(game.title)
            val normalized = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(locale)
            db.execSQL("INSERT INTO library_browse_entry VALUES " +
                "(?,?,?,?,?,?,?,0,?,'source-label',?,'C',0,?)",
                arrayOf(browse, game.gameId.toString(), projection, scan, "$index", game.platformId, classification(game), title, normalized,
                    collator.getCollationKey(title).toByteArray()))
        }
        db.execSQL("INSERT INTO library_browse_head VALUES ('local_library',?,1)", arrayOf(browse))
    }

    private fun classification(game: LibraryGamePreview) =
        if (game.platformId == null) "unclassified" else "SingleSystemExtension"

    private companion object {
        const val STORE = "goldenage-retro.db"
    }
}

/** Native statement binding for fixed fixture SQL only; no parser, interpolation or production decision is replaced. */
private fun SQLiteConnection.execSQL(query: String, arguments: Array<out Any?>) = prepare(query).use { statement ->
    arguments.forEachIndexed { index, value ->
        when (value) {
            null -> statement.bindNull(index + 1)
            is Int -> statement.bindLong(index + 1, value.toLong())
            is String -> statement.bindText(index + 1, value)
            is ByteArray -> statement.bindBlob(index + 1, value)
            else -> error("Fixture SQL accepts only explicit integers, strings, blobs and null")
        }
    }
    statement.step()
}

/** One owned cache root holds the store, its generations and the scraped media folder; nothing else is redirected. */
private class ScraperGenreFixtureContext(base: Context, private val root: File,
    private val create: Boolean = true) : ContextWrapper(base) {
    init {
        check(checkNotNull(root.parentFile).canonicalFile == base.cacheDir.canonicalFile)
        if (create) privateDirectory(root)
    }
    override fun getApplicationContext(): Context = this
    override fun getDatabasePath(name: String): File =
        if (File(name).isAbsolute) File(name) else File(File(root, "databases"), name)
    override fun getNoBackupFilesDir(): File = directory("no-backup")
    override fun getFilesDir(): File = directory("files")
    private fun directory(name: String): File = File(root, name).also {
        if (create) privateDirectory(it) else check(it.isDirectory) { "Reopen directory missing: $name" }
    }

    /** Creation meets the real vault precondition; existing foreign/linked/nonprivate entries are never repaired. */
    private fun privateDirectory(directory: File) {
        if (!directory.exists()) {
            Os.mkdir(directory.path, OsConstants.S_IRWXU)
            // Android cache parents carry setgid; mkdir(0700) inherits that bit. Normalize only the new owned inode.
            val descriptor = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
            try {
                val created = Os.fstat(descriptor)
                check(created.st_uid == Process.myUid() && OsConstants.S_ISDIR(created.st_mode))
                Os.fchmod(descriptor, OsConstants.S_IRWXU)
            } finally { Os.close(descriptor) }
        }
        val stat = Os.lstat(directory.path)
        check(stat.st_uid == Process.myUid() && OsConstants.S_ISDIR(stat.st_mode) &&
            stat.st_mode and 4095 == OsConstants.S_IRWXU) { "Fixture directory is not private and owned" }
    }
}

/** Exact synthetic IDs, kept across process loss; validated before a public owner can create any state. */
/** The vault's Keystore aliases (generation and epoch keys) in this app's Keystore now. */
internal fun vaultKeys(): Set<String> = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    .aliases().toList().filter { it.startsWith("goldenageretro.vault.v1.") }.toSet()

internal data class ScraperGenreReopen(val rootName: String, val games: List<UUID>, val generation: UUID) {
    fun validatedRoot(context: Context): File {
        check(Regex("scraper-genre-[0-9a-f-]{36}").matches(rootName)) { "Invalid fixture root" }
        check(UUID.fromString(rootName.removePrefix("scraper-genre-")).toString() ==
            rootName.removePrefix("scraper-genre-")) { "Noncanonical fixture root" }
        check(games.size in 1..16 && games.distinct().size == games.size) { "Invalid fixture game identities" }
        val root = File(context.cacheDir.canonicalFile, rootName)
        check(root.path == root.canonicalPath && root.isDirectory) { "Missing or linked fixture root" }
        var count = 0
        Files.walk(root.toPath()).use { paths -> paths.forEach { path ->
            check(++count <= 512) { "Unbounded fixture tree" }
            val stat = Os.lstat(path.toString())
            check(stat.st_uid == Process.myUid()) { "Foreign fixture entry" }
            check(OsConstants.S_ISDIR(stat.st_mode) || OsConstants.S_ISREG(stat.st_mode)) {
                "Linked or special fixture entry"
            }
        } }
        for (directory in listOf(root, File(root, "no-backup"))) {
            val stat = Os.lstat(directory.path)
            check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_mode and 4095 == 448) {
                "Existing vault base is not private"
            }
        }
        val databases = File(root, "no-backup").listFiles().orEmpty().filter {
            it.isDirectory && it.name.startsWith("database-")
        }
        check(databases.size == 1) { "Missing or ambiguous existing ordinary store" }
        val active = databases.single().listFiles().orEmpty().filter {
            it.isDirectory && it.name.startsWith("g-")
        }
        check(active.size == 1 && File(active.single(), "database.db").isFile) {
            "Missing or ambiguous existing database generation"
        }
        return root
    }
}
