/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.database.sqlite.SQLiteDatabase
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ScraperLoginFixture.Companion.ok
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScraperGenreImport
import com.goldenageretro.launcher.scrape.ScraperGenreOutcome
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryGenreEditor
import com.goldenageretro.persistence.LibraryGenreOpen
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.security.CredentialResult
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Baseline452 Task2 fixture (INV-01/47/152/157/159/332). One [ScraperGenreImportFixture] owns the unique cache root,
 * its no-backup folder, the real shared-name ordinary store and the fictional published graph; this fixture adds the
 * real [ScraperLogin] on that SAME context, so the vault and its ordinary owner live only inside that root. Only the
 * synthetic login alias and the vault keys recorded in this root's own journals are owned and deleted; there is no
 * global key enumeration, network request, real login, user store or settings access. User genres go through the
 * actual editor workspace. Raw counts use a separate owned bundled connection that is closed after each read.
 */
internal class ScraperGenreSignOutFixture(reopen: ScraperGenreReopen? = null, retainedAlias: String? = null) {
    init {
        require((reopen == null) == (retainedAlias == null))
        retainedAlias?.let {
            val id = it.removePrefix("goldenage.scraper.signout-test.")
            require(it == "goldenage.scraper.signout-test.${UUID.fromString(id)}")
        }
    }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val genres = ScraperGenreImportFixture(reopen?.games?.size ?: 3, reopen)
    val context get() = genres.context
    val games: List<LibraryGamePreview> get() = genres.games

    /**
     * Root C2 prerequisite, established before any vault open: the observed initial and final lstat evidence of this
     * fixture's own root and no-backup directories (octal mode incl. special bits, uid, gid). Also logged.
     */
    val vaultBaseEvidence: String = try {
        if (reopen == null) privateVaultBase() else {
            reopen.validatedRoot(instrumentation.targetContext)
            "existing owned private root validated; no chmod or initialization"
        }
    } catch (failure: Throwable) {
        // Preserve the owned root and failed prerequisite evidence. An unsuccessful close must never erase an
        // active ordinary store, and a failed absence assertion cannot prove no vault material exists.
        runCatching { genres.closeStore() }.exceptionOrNull()?.let { failure.addSuppressed(it) }
        throw failure
    }
    val alias = retainedAlias ?: "goldenage.scraper.signout-test.${UUID.randomUUID()}"
    val login = ScraperLogin(context, alias)
    private val owners = mutableListOf<ViewModelStore>()

    /** Every distinct real vault owner this fixture observed, by identity, in observation order. */
    private val vaultOwners = mutableListOf<Any>()

    /** Raw rows/members for the exact provider, from one statement on an owned connection. */
    data class RawSource(val rows: Long, val members: Long)

    suspend fun observe(): ScraperLogin.Observed = ok(login.observe()).also { track(it) }

    /** Retain the exact public recovery observation for cleanup without opening another vault consumer (477). */
    fun retainRecovered(state: ScraperLogin.Observed) = track(state)

    /**
     * The vault opens Context.noBackupFilesDir only as AndroidManagedBase (VaultDirectoryPolicy): an owned directory,
     * no special bits, permissions exactly 0700, or 0771 with gid == uid. The reused import context creates
     * `cacheDir/scraper-genre-*` and its `no-backup` child with File.mkdirs(). Under an app cache dir that carries
     * setgid and a separate cache group, such children can inherit the setgid bit and that group, which the policy
     * rejects as CorruptOrUnsafe → RecoveryRequired. This is the candidate cause; the returned evidence records the
     * actual initial modes so Root can confirm or refute it.
     *
     * Only these two freshly created fixture-owned directories are changed: never the real noBackupFilesDir, the
     * cache dir, shared app directories, existing vault material or anything already inside them. Each must be
     * contained (canonical path equals the expected child, so no symlink component), lstat a real directory owned by
     * Process.myUid(), and no credential-vault may exist yet. Then each is chmod 0700 (which also clears setgid) and
     * re-lstat'ed: same inode, directory, owner, and exact mode 0700 with no special bits.
     */
    private fun privateVaultBase(): String {
        val uid = Process.myUid()
        val cache = instrumentation.targetContext.cacheDir.canonicalFile
        val base = context.noBackupFilesDir
        val root = checkNotNull(base.parentFile)
        assertTrue("fixture root name: ${root.name}", root.name.startsWith("scraper-genre-"))
        assertEquals("no-backup is the root's direct child", File(root, "no-backup").path, base.path)
        assertEquals("root is directly contained in the app cache, without symlinks", File(cache, root.name),
            root.canonicalFile)
        assertEquals("no-backup has no symlink component", File(File(cache, root.name), "no-backup"), base.canonicalFile)
        val vault = File(base, "credential-vault")
        val vaultAbsent = try { Os.lstat(vault.path); false } catch (error: ErrnoException) {
            if (error.errno != OsConstants.ENOENT) throw error
            true
        }
        assertTrue("no credential-vault exists before the first vault open", vaultAbsent)
        val evidence = StringBuilder("uid=$uid")
        for ((label, directory) in listOf("root" to root, "no-backup" to base)) {
            val path = directory.canonicalPath
            val initial = Os.lstat(path)
            val observed = "$label initial mode=0${Integer.toOctalString(initial.st_mode and 4095)} " +
                "uid=${initial.st_uid} gid=${initial.st_gid}"
            assertTrue("$observed: a real directory", OsConstants.S_ISDIR(initial.st_mode))
            assertEquals("$observed: owned by this app", uid, initial.st_uid)
            Os.chmod(path, PRIVATE_DIRECTORY)
            val after = Os.lstat(path)
            assertTrue("$observed: still a directory", OsConstants.S_ISDIR(after.st_mode))
            assertEquals("$observed: same inode", initial.st_ino, after.st_ino)
            assertEquals("$observed: same owner", uid, after.st_uid)
            assertEquals("$observed: exact private mode, no special bits", PRIVATE_DIRECTORY, after.st_mode and 4095)
            evidence.append("; ").append(observed).append(" -> final mode=0")
                .append(Integer.toOctalString(after.st_mode and 4095)).append(" gid=").append(after.st_gid)
        }
        return evidence.toString().also { Log.i(TAG, "vault base prerequisite: $it") }
    }

    /** Records [state]'s real vault owner (read without changing it) so [finish] closes every one it saw. */
    private fun track(state: ScraperLogin.Observed) {
        val field = state.owner.javaClass.getDeclaredField("owner").apply { isAccessible = true }
        val owner = checkNotNull(field.get(state.owner)) { "an observed login has a vault owner" }
        if (vaultOwners.none { it === owner }) vaultOwners += owner
    }

    /**
     * A second login consumer on the same context and alias: a reopened consumer, not OS process loss. Its own
     * observed vault owner is tracked for [finish] without asserting anything about the observation; owners that
     * production opens privately inside `request` are not returned to callers and cannot be tracked here.
     */
    suspend fun reopenedLogin(): ScraperLogin = ScraperLogin(context, alias).also { consumer ->
        (consumer.observe() as? CredentialResult.Success)?.value?.let { track(it) }
    }

    /** The production importer opener on this context's shared-name store (no network; offers are synthetic). */
    fun productionImporter(): ScraperGenreImport = ScraperGenreImport.open(context)

    /** The ordinary store actually inside the login's credential owner, read without changing it. */
    fun loginStore(state: ScraperLogin.Observed): ProviderStore {
        val field = state.owner.javaClass.getDeclaredField("ordinary").apply { isAccessible = true }
        return field.get(state.owner) as ProviderStore
    }

    /** The authority frozen in the login snapshot, read without changing it. */
    fun snapshotAuthority(state: ScraperLogin.Observed): String {
        val field = state.snapshot.javaClass.getDeclaredField("authority").apply { isAccessible = true }
        return field.get(state.snapshot) as String
    }

    /** A further public view of the shared-name store; never closed here (closing would close the shared owner). */
    fun sharedView(): ProviderStore = ProviderStore.open(context, STORE)

    /** Explicit opt-in through the production control opener on this context. */
    suspend fun enableThroughControl(): SourceGenreWrite {
        val access = SourceGenreControlAccess.open(context)
        val before = access.state()
        return access.control(SourceGenreControl(before.generation, before.receiptEpoch, UUID.randomUUID(),
            before.sourceEpoch, before.providerRevision, true, 4_000))
    }

    /** The offer exactly as the preview-aware lookup builds it: the importer's scope first, then the answer. */
    suspend fun offer(importer: ScraperGenreImport, index: Int, ids: List<Int>): ScrapeLookup.Found =
        ScrapeLookup.Found(genres.answer(ids), importer.prepare(games[index].gameId, games[index].identityLinkRevision))

    suspend fun imported(importer: ScraperGenreImport, index: Int, ids: List<Int>) {
        val outcome = importer.import(offer(importer, index, ids), games[index].gameId.toString(), true)
        assertTrue("Actual importer commits: $outcome", outcome is ScraperGenreOutcome.Durable)
    }

    fun rawSource(): RawSource = genres.database().use { db ->
        db.prepare("SELECT (SELECT COUNT(*) FROM source_game_genre WHERE providerId=?)," +
            "(SELECT COUNT(*) FROM source_game_genre_member WHERE providerId=?)").use {
            it.bindText(1, PROVIDER_TEXT); it.bindText(2, PROVIDER_TEXT)
            check(it.step())
            RawSource(it.getLong(0), it.getLong(1))
        }
    }

    /** [index]'s stored user master row and members as typed SQL literals, read on an owned connection. */
    fun rawUser(index: Int): List<String> = genres.database().use { db ->
        val game = games[index].gameId.toString()
        val master = db.prepare("SELECT quote(present)||','||quote(catalogVersion)||','||" +
            "quote(identityLinkRevision)||','||quote(genreRevision)||','||quote(committedAtMillis) " +
            "FROM user_game_genre WHERE gameId=?").use { if (it.apply { bindText(1, game) }.step()) it.getText(0) else "absent" }
        listOf(master) + db.prepare("SELECT quote(genreId) FROM user_game_genre_member WHERE gameId=? ORDER BY genreId")
            .use { buildList { it.bindText(1, game); while (it.step()) add(it.getText(0)) } }
    }

    fun <T> main(action: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(action()) }
        return result.get()
    }

    /** The user's own choice through the actual editor workspace; its kept durable revision. */
    fun choose(index: Int, ids: List<String>): Long {
        val workspace = main {
            GenreWorkspace(context, SavedStateHandle()).also { owners += ViewModelStore().also { s -> s.put("genre", it) } }
        }
        val game = games[index]
        val flow = main { workspace.acquire(game.gameId, game.identityLinkRevision, game.editable) }
        val state = runBlocking { withTimeout(20_000) { flow.first { it != GenreOpenState.Loading } } }
        assertTrue("Actual canonical editor opens: $state", state is GenreOpenState.Opened)
        val session = (state as GenreOpenState.Opened).session
        main { session.choose(ids) }
        val kept = settledAfter(session, 0)
        assertEquals(LibraryGenreStatus.KEPT, kept.stored.status)
        assertEquals(ids, kept.stored.durable)
        main { owners.single { it["genre"] === workspace }.also { it.clear(); owners.remove(it) } }
        return kept.stored.durableRevision
    }

    /** A separate public editor's status, durable choice and revision, detached before return. */
    suspend fun view(index: Int): Triple<LibraryGenreStatus, List<String>?, Long> {
        val opened = LibraryGenreEditor.open(context, games[index].gameId, games[index].identityLinkRevision,
            UUID.randomUUID())
        assertTrue("Public editor opens: $opened", opened is LibraryGenreOpen.Opened)
        val editor = (opened as LibraryGenreOpen.Opened).editor
        try {
            val value = editor.state.value
            return Triple(value.status, value.durable, value.durableRevision)
        } finally { editor.close() }
    }

    /**
     * Owned cleanup only, stopping before anything destructive unless every owned resource closed successfully:
     * 1. detach every workspace ViewModelStore (public editors from [view] are already closed in its finally);
     * 2. prove the root is this fixture's own `scraper-genre-*` child of the app cache dir;
     * 3. read (read-only, contained) this root's journaled key IDs, plus the synthetic alias;
     * 4. attempt to close EVERY tracked real vault owner, recording each typed outcome;
     * 5. only if all returned Success, close the fixture's ordinary owner and every shared-name view;
     * 6. on ANY unsuccessful close, throw a fixture-cleanup failure: no key is deleted and the root, journals and store
     *    stay on disk as evidence for Root;
     * 7. otherwise re-read the now-quiescent journals, delete exactly the collected aliases and assert each is absent;
     * 8. then [ScraperGenreImportFixture.close] (closeStore is idempotent and already done) asserts containment and
     *    erases only its own root.
     * No AndroidKeyStore enumeration and no file outside the owned root is touched.
     */
    suspend fun finish() {
        main { owners.forEach { it.clear() }; owners.clear() }
        val root = checkNotNull(context.noBackupFilesDir.parentFile).canonicalFile
        assertEquals("owned root is contained in the app cache", instrumentation.targetContext.cacheDir.canonicalFile,
            root.parentFile)
        assertTrue("owned root is this fixture's own", root.name.startsWith("scraper-genre-"))
        val ownedKeys = mutableSetOf(alias)
        ownedKeys += journaledKeys(root)
        val failures = mutableListOf<String>()
        vaultOwners.forEachIndexed { index, owner ->
            val outcome = runCatching { closeVault(owner) }.getOrElse {
                if (it is CancellationException) throw it
                "threw ${it.javaClass.simpleName}"
            }
            if (outcome != CLOSED) failures += "vault owner $index: $outcome"
        }
        if (failures.isEmpty()) {
            runCatching {
                genres.closeStore()
                ProviderStore.open(context, STORE).close()
            }.onFailure {
                if (it is CancellationException) throw it
                failures += "ordinary store: threw ${it.javaClass.simpleName}"
            }
        }
        if (failures.isNotEmpty()) {
            throw AssertionError("Fixture-cleanup failure; owned root, journals and keys preserved for Root at " +
                "$root: $failures")
        }
        ownedKeys += journaledKeys(root)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ownedKeys.forEach { keys.deleteEntry(it); assertFalse(keys.containsAlias(it)) }
        // The import fixture asserts containment in the app cache before erasing only its own root.
        genres.close()
        assertFalse("owned root erased", root.exists())
    }

    /** Key aliases recorded in this root's own vault journals, read read-only after proving each path is contained. */
    private fun journaledKeys(root: File): Set<String> = buildSet {
        File(root, "no-backup/credential-vault/v2").listFiles().orEmpty()
            .filter { it.isDirectory && runCatching { UUID.fromString(it.name) }.isSuccess }.forEach { vault ->
                val journal = File(vault, "journal.db")
                check(journal.canonicalPath.startsWith(root.path + File.separator))
                if (journal.isFile) SQLiteDatabase.openDatabase(journal.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    for ((table, prefix) in listOf("secret_generations" to "goldenageretro.vault.v1.aes.",
                        "admission_epochs" to "goldenageretro.vault.v1.mac.")) {
                        db.rawQuery("SELECT keyId FROM $table", null).use { rows ->
                            while (rows.moveToNext()) {
                                val bytes = rows.getBlob(0); check(bytes.size == 16)
                                val buffer = ByteBuffer.wrap(bytes)
                                add(prefix + UUID(buffer.long, buffer.long))
                            }
                        }
                    }
                }
            }
    }

    /** Closes one real vault owner (as ScraperLoginFixture does), retrying only Busy; returns the typed outcome. */
    private suspend fun closeVault(owner: Any): String {
        val method = owner.javaClass.methods.single { it.name == "close" && it.parameterCount == 1 }
        suspend fun close(): Any? = suspendCoroutineUninterceptedOrReturn { continuation -> method.invoke(owner, continuation) }
        fun describe(value: Any?): String {
            val actual: Any = value ?: return "null"
            if (actual.javaClass.simpleName != "Failure") return actual.javaClass.simpleName
            return "Failure(${actual.javaClass.getMethod("getReason").invoke(actual)})"
        }
        var result = describe(close())
        val deadline = SystemClock.elapsedRealtime() + 50_000L
        while (result == "Failure(Busy)" && SystemClock.elapsedRealtime() < deadline) {
            delay(250)
            result = describe(close())
        }
        return result
    }

    companion object {
        /** The accepted ScreenScraper provider ID as an independent literal. */
        const val PROVIDER_TEXT = "e68c570c-302f-418c-b30a-26c54b9d327f"
        private const val STORE = "goldenage-retro.db"

        /** The only vault close outcome that permits destructive cleanup (VaultJournalResult.Success). */
        private const val CLOSED = "Success"

        /** 0700: owner-only, no group/other or special bits; the policy's PRIVATE AndroidManagedBase mode. */
        private const val PRIVATE_DIRECTORY = 448

        private const val TAG = "ScraperGenreSignOut"
    }
}
