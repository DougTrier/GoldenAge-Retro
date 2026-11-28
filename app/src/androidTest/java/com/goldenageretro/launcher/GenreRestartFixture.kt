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
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryGenreEditor
import com.goldenageretro.persistence.LibraryGenreIdentity
import com.goldenageretro.persistence.LibraryGenreOpen
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.LibraryGenreView
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue

/*
 * Baseline445 cold-restart evidence (INV-89/90/94/96/109/117/152/166/332). Phase 1 reuses GenreEditorFixture's real
 * synthetic store and public writers, then copies ONLY its drained, closed and acknowledged cache root into the owned
 * app-cache genre445 namespace before that fixture erases its own root. Phase 2 runs in a later process that Root
 * starts after a real force-stop; it OPENS that evidence and never seeds, repairs or replays it. A cold force-stop
 * discards Android saved state, so any SavedStateHandle supplied in phase 2 is MANUAL, never OS restoration proof.
 */

/** Fixed refusal reasons; refused evidence is never repaired or reseeded into success. */
internal enum class GenreRestartRefusal { MISSING, MALFORMED, STALE, ESCAPE, SYMLINK, SAME_PROCESS, OLD_PROCESS_ALIVE }

/** An assertion failure, so a refused phase can never be reported as a pass. */
internal class GenreRestartRejected(val reason: GenreRestartRefusal) :
    AssertionError("Baseline445 restart evidence refused: $reason")

/** Owned evidence directories; the two negatives own separate namespaces from the two Root-joined scenarios. */
internal enum class GenreRestartScenario(val key: String) {
    KEPT("kept"), UNDO("undo"), REFUSAL("negative-refusal"), REPLAY("negative-replay"),
    SOURCE_SIGNED_OUT("source-signed-out");

    companion object {
        fun parse(key: String): GenreRestartScenario? = entries.singleOrNull { it.key == key }
    }
}

/** This loaded process; a same-process replay always observes the same token, PID and kernel start time. */
internal object GenreRestartProcess {
    val token: UUID = UUID.randomUUID()
    val pid: Int get() = Process.myPid()
    val start: Long get() = checkNotNull(startTicks(Process.myPid())) { "Own /proc start time is readable" }
    val elapsedStart: Long get() = Process.getStartElapsedRealtime()

    /** Kernel starttime (field 22) of [pid], or null when that process is absent or unreadable. */
    fun startTicks(pid: Int): Long? = try {
        val stat = File("/proc/$pid/stat").readText()
        stat.substring(stat.lastIndexOf(')') + 2).split(' ')[19].toLong()
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

/**
 * The bounded phase-1 memento. Canonical key order and an exact round trip are required; identity values are later
 * compared with what the reopened store itself reports, never trusted as the proof.
 */
internal data class GenreRestartMarker(
    val job: String, val scenario: GenreRestartScenario, val token: UUID, val pid: Int, val processToken: UUID,
    val processStart: Long, val elapsedStart: Long, val targetInstalled: Long, val testInstalled: Long,
    val generation: UUID, val epoch: Long, val game0: UUID, val game1: UUID, val link: Long,
    val durable: String, val revision: Long, val receiptCount: Int, val receipts: String, val search: String,
    val manualRecovery: String,
) {
    fun identity(game: UUID = game0) = LibraryGenreIdentity(generation, epoch, game, link)

    fun encoded(): String = listOf(SCHEMA, job, scenario.key, "$token", "$pid", "$processToken", "$processStart",
        "$elapsedStart", "$targetInstalled", "$testInstalled", "$generation", "$epoch", "$game0", "$game1", "$link",
        durable, "$revision", "$receiptCount", receipts, search, manualRecovery)
        .zip(KEYS) { value, key -> "$key=$value\n" }.joinToString("")

    companion object {
        const val SCHEMA = "genre445-restart-v1"
        const val JOB = "genre445-claude-editor-restart"
        const val MAX_BYTES = 16 * 1024
        const val NO_RECOVERY = "none"
        private val KEYS = listOf("schema", "job", "scenario", "token", "pid", "processToken", "processStart",
            "elapsedStart", "targetInstalled", "testInstalled", "generation", "epoch", "game0", "game1", "link",
            "durable", "revision", "receiptCount", "receipts", "search", "manualRecovery")
        private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val genreList = Regex("auto|set:([a-z0-9-]+(,[a-z0-9-]+)*)?")
        private val searchList = Regex("([a-z0-9-]+(,[a-z0-9-]+)*)?")
        private val receiptRow = Regex("[^/;\\s]+/[^/;\\s]+/[0-9]+/[0-9]+")

        /** Null for any malformed, reordered, duplicated, missing or non-canonical record. */
        fun decode(text: String): GenreRestartMarker? {
            if (text.length > MAX_BYTES || !text.endsWith("\n")) return null
            val lines = text.removeSuffix("\n").split('\n')
            if (lines.size != KEYS.size) return null
            val values = lines.zip(KEYS).map { (line, key) ->
                if (!line.startsWith("$key=")) return null
                line.substring(key.length + 1)
            }
            if (values[0] != SCHEMA) return null
            return try { fields(values)?.takeIf { it.encoded() == text } } catch (_: IllegalArgumentException) { null }
        }

        private fun fields(v: List<String>): GenreRestartMarker? {
            val ids = listOf(v[3], v[5], v[10], v[12], v[13])
            if (ids.any { !uuid.matches(it) }) return null
            if (!genreList.matches(v[15]) || !searchList.matches(v[19])) return null
            val rows = v[18].split(';')
            if (v[18].isEmpty() || rows.size > 16 || rows.any { !receiptRow.matches(it) }) return null
            if (v[20] != NO_RECOVERY && GenreDraft.decode(v[20]) == null) return null
            val marker = GenreRestartMarker(v[1], GenreRestartScenario.parse(v[2]) ?: return null,
                UUID.fromString(v[3]), v[4].toInt(), UUID.fromString(v[5]), v[6].toLong(), v[7].toLong(),
                v[8].toLong(), v[9].toLong(), UUID.fromString(v[10]), v[11].toLong(), UUID.fromString(v[12]),
                UUID.fromString(v[13]), v[14].toLong(), v[15], v[16].toLong(), v[17].toInt(), v[18], v[19], v[20])
            val bounded = marker.pid > 0 && marker.processStart >= 0 && marker.epoch > 0 && marker.link >= 1 &&
                marker.revision > 0 && marker.receiptCount == rows.size
            return marker.takeIf { bounded }
        }
    }
}

/** Facts phase 1 observed through actual public APIs before death; [manualRecovery] is never an Android restore. */
internal class GenreRestartFacts(val game0: LibraryGenreIdentity, val game1: LibraryGenreIdentity,
    val durable: List<String>?, val revision: Long, val receipts: String, val receiptCount: Int,
    val search: String, val manualRecovery: String)

/** Durable genre choice in the marker's fixed text form; reset stays distinct from explicit empty. */
internal fun genreText(ids: List<String>?): String = if (ids == null) "auto" else "set:" + ids.joinToString(",")

/** The ordered actual receipt chain: operation/digest/expected/result, by resulting revision. */
internal fun receiptChain(db: SQLiteConnection): String {
    val rows = ArrayList<String>()
    db.prepare("SELECT operationId, digest, expectedGenreRevision, resultGenreRevision " +
        "FROM user_game_genre_receipt ORDER BY resultGenreRevision, operationId").use { row ->
        while (row.step()) rows += (0..3).joinToString("/") { row.getText(it) }
    }
    return rows.joinToString(";")
}

/** Actual public search input for one game, as sorted canonical IDs. */
internal fun searchGenres(context: Context, gameId: UUID): String = runBlocking {
    val read = SearchLibrary.read(context)
    assertTrue("Actual search reads the published synthetic browse: $read", read is SearchLibraryRead.Ready)
    (read as SearchLibraryRead.Ready).games.single { it.gameId == gameId.toString() }.genreIds.sorted()
        .joinToString(",")
}

/** The next settled state after [revision]: KEPT beyond it, or a visible failure; never an older KEPT state. */
internal fun settledAfter(session: GenreSession, revision: Long): GenreSessionView = runBlocking {
    withTimeout(20_000) {
        session.state.first {
            it.stored.status == LibraryGenreStatus.FAILED ||
                it.stored.status == LibraryGenreStatus.KEPT && it.stored.durableRevision > revision
        }
    }
}

/**
 * One owned scenario directory: `cache/genre445/<scenario>/{store/,phase1.marker}`. Every path is canonical and
 * strictly inside the dedicated namespace; symbolic links and special files are refused, never followed.
 */
internal class GenreRestartEvidence private constructor(val scenario: GenreRestartScenario) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val cache: File = instrumentation.targetContext.cacheDir.canonicalFile
    val namespace = File(cache, NAMESPACE)
    val directory = File(namespace, scenario.key)
    val store = File(directory, "store")
    val marker = File(directory, MARKER)
    private val token = File(store, TOKEN)

    /** Phase 1: fresh owned directory; existing evidence is stale and is not overwritten. */
    private fun claim() {
        contained()
        if (Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) throw GenreRestartRejected(GenreRestartRefusal.STALE)
        check(directory.mkdirs()) { "Owned genre445 directory is created" }
    }

    /** Phase 1: bounded copy of a drained, closed fixture root; the original fixture still erases its own root. */
    fun copyClosedRoot(fixture: GenreEditorFixture) {
        val root = fixture.context.noBackupFilesDir.parentFile!!.canonicalFile
        check(root.parentFile == cache && root.name.startsWith("genre-editor-")) { "Only a GenreEditorFixture root" }
        check(fixture.file.canonicalPath.startsWith(root.path + File.separator)) { "Fixture database is inside it" }
        val from = root.toPath()
        val to = store.toPath()
        check(!Files.exists(to, LinkOption.NOFOLLOW_LINKS))
        var files = 0
        var bytes = 0L
        Files.walk(from).use { paths ->
            paths.forEach { path ->
                if (Files.isSymbolicLink(path)) throw GenreRestartRejected(GenreRestartRefusal.SYMLINK)
                val target = to.resolve(from.relativize(path).toString())
                when {
                    Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) -> Files.createDirectories(target)
                    Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) -> {
                        files++
                        bytes += Files.size(path)
                        check(files <= MAX_FILES && bytes <= MAX_COPY_BYTES) { "Bounded synthetic store copy" }
                        Files.copy(path, target)
                    }
                    else -> throw GenreRestartRejected(GenreRestartRefusal.ESCAPE)
                }
            }
        }
        layout()
    }

    /** Phase 1, last step: the store-bound token, then the marker by atomic rename. */
    fun seal(facts: GenreRestartFacts): GenreRestartMarker {
        val sealed = GenreRestartMarker(GenreRestartMarker.JOB, scenario, UUID.randomUUID(), GenreRestartProcess.pid,
            GenreRestartProcess.token, GenreRestartProcess.start, GenreRestartProcess.elapsedStart,
            installed(instrumentation.targetContext), installed(instrumentation.context),
            facts.game0.generation, facts.game0.epoch, facts.game0.gameId, facts.game1.gameId,
            facts.game0.identityLinkRevision, genreText(facts.durable), facts.revision, facts.receiptCount,
            facts.receipts, facts.search, facts.manualRecovery)
        check(GenreRestartMarker.decode(sealed.encoded()) == sealed) { "Marker round-trips exactly" }
        writeSynced(token, sealed.token.toString())
        writeMarker(sealed)
        return sealed
    }

    /** Root-orchestrated phase 2 only: filesystem validation before any store is opened. */
    private fun read(): GenreRestartMarker {
        contained()
        if (!Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) throw GenreRestartRejected(GenreRestartRefusal.MISSING)
        noLinks(directory.toPath())
        if (!Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) throw GenreRestartRejected(GenreRestartRefusal.MISSING)
        if (marker.length() > GenreRestartMarker.MAX_BYTES) throw GenreRestartRejected(GenreRestartRefusal.MALFORMED)
        val text = String(Files.readAllBytes(marker.toPath()), Charsets.UTF_8)
        val read = GenreRestartMarker.decode(text) ?: throw GenreRestartRejected(GenreRestartRefusal.MALFORMED)
        val bound = read.job == GenreRestartMarker.JOB && read.scenario == scenario &&
            read.targetInstalled == installed(instrumentation.targetContext) &&
            read.testInstalled == installed(instrumentation.context)
        if (!bound) throw GenreRestartRejected(GenreRestartRefusal.STALE)
        if (!Files.isDirectory(store.toPath(), LinkOption.NOFOLLOW_LINKS)) throw GenreRestartRejected(GenreRestartRefusal.MISSING)
        val stored = if (Files.isRegularFile(token.toPath(), LinkOption.NOFOLLOW_LINKS) && token.length() <= 64) {
            String(Files.readAllBytes(token.toPath()), Charsets.UTF_8)
        } else null
        if (stored != read.token.toString()) throw GenreRestartRejected(GenreRestartRefusal.STALE)
        layout()
        return read
    }

    /** Distinct process mandatory: token, PID and a still-running prior process each refuse a same-process claim. */
    fun requireColdRestart(read: GenreRestartMarker) {
        if (read.processToken == GenreRestartProcess.token) throw GenreRestartRejected(GenreRestartRefusal.SAME_PROCESS)
        if (read.pid == GenreRestartProcess.pid) throw GenreRestartRejected(GenreRestartRefusal.SAME_PROCESS)
        if (GenreRestartProcess.startTicks(read.pid) == read.processStart) {
            throw GenreRestartRejected(GenreRestartRefusal.OLD_PROCESS_ALIVE)
        }
    }

    /** The active database the store owns inside this copy; missing or ambiguous topology is refused. */
    fun database(): SQLiteConnection = BundledSQLiteDriver()
        .open(layout().canonicalPath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW)
        .apply { execSQL("PRAGMA busy_timeout=250") }

    /** Negative-test only: replaces this scenario's own marker atomically to isolate one refusal guard. */
    fun replaceMarkerForRefusal(replacement: GenreRestartMarker) = writeMarker(replacement)

    /** Owned cleanup without following any link; the directory must be inside the genre445 namespace. */
    fun erase() = eraseOwned(directory, namespace)

    private fun layout(): File {
        val noBackup = File(store, "no-backup")
        val database = noBackup.listFiles().orEmpty().filter { it.name.startsWith("database-") }
        val active = database.singleOrNull()?.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("g-") }
        val file = active.singleOrNull()?.let { File(it, "database.db") }
        if (database.size != 1 || active.size != 1 || file == null ||
            !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw GenreRestartRejected(GenreRestartRefusal.MISSING)
        }
        return file
    }

    private fun contained() {
        val expected = File(cache, NAMESPACE + File.separator + scenario.key).path
        if (directory.canonicalPath != expected) throw GenreRestartRejected(GenreRestartRefusal.ESCAPE)
    }

    private fun writeMarker(sealed: GenreRestartMarker) {
        val pending = File(directory, "$MARKER.pending")
        writeSynced(pending, sealed.encoded())
        Files.move(pending.toPath(), marker.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val NAMESPACE = "genre445"
        private const val MARKER = "phase1.marker"
        private const val TOKEN = "genre445.token"
        private const val MAX_FILES = 256
        private const val MAX_COPY_BYTES = 64L * 1024 * 1024

        fun create(scenario: GenreRestartScenario): GenreRestartEvidence =
            GenreRestartEvidence(scenario).also { it.claim() }

        /** Phase 2 entry: validated evidence and its marker, or a refusal; nothing is created. */
        fun open(scenario: GenreRestartScenario): Pair<GenreRestartEvidence, GenreRestartMarker> =
            GenreRestartEvidence(scenario).let { it to it.read() }

        /** Unvalidated handle for owned negative setup/cleanup only. */
        fun owned(scenario: GenreRestartScenario): GenreRestartEvidence = GenreRestartEvidence(scenario)

        fun installed(context: Context): Long =
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime

        private fun noLinks(start: Path) {
            Files.walk(start).use { paths ->
                paths.forEach { path ->
                    if (Files.isSymbolicLink(path)) throw GenreRestartRejected(GenreRestartRefusal.SYMLINK)
                    if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) &&
                        !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                        throw GenreRestartRejected(GenreRestartRefusal.ESCAPE)
                    }
                }
            }
        }

        private fun writeSynced(file: File, text: String) {
            FileOutputStream(file).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
        }

        /**
         * Deletes links as links; never descends through one. [owner] and the target's parent must be real,
         * unlinked directories whose canonical path equals their absolute normalized path, so no linked ancestor can
         * redirect traversal. Only the final target may itself be a link, and it is removed without touching its target.
         */
        fun eraseOwned(target: File, owner: File) {
            val path = target.toPath().toAbsolutePath().normalize()
            val bound = owner.toPath().toAbsolutePath().normalize()
            check(!Files.isSymbolicLink(bound) && owner.canonicalPath == bound.toString()) {
                "Erase owner is a real unlinked directory"
            }
            check(path.startsWith(bound) && path != bound) {
                "Erase stays inside its owned directory"
            }
            val parent = checkNotNull(path.parent)
            check(!Files.isSymbolicLink(parent) && parent.toFile().canonicalPath == parent.toString()) {
                "Erase target's parent is reached without a link"
            }
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
            Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
        }
    }
}

/**
 * The copied store reopened through the same public owner and context topology as GenreEditorFixture: Room paths
 * and generation storage resolve inside the copy. Opening it here neither seeds nor repairs anything.
 */
internal class GenreRestartStore(root: File) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context: Context = GenreRestartContext(instrumentation.targetContext, root)
    private val owners = mutableListOf<ViewModelStore>()

    fun <T> main(action: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(action()) }
        return result.get()
    }

    fun workspace(saved: SavedStateHandle): GenreWorkspace = main {
        GenreWorkspace(context, saved).also { workspace ->
            owners += ViewModelStore().also { it.put("genre", workspace) }
        }
    }

    fun session(workspace: GenreWorkspace, gameId: UUID, link: Long): GenreSession {
        val flow = main { workspace.acquire(gameId, link, true) }
        val state = runBlocking { withTimeout(20_000) { flow.first { it != GenreOpenState.Loading } } }
        assertTrue("Actual canonical editor opens after restart: $state", state is GenreOpenState.Opened)
        return (state as GenreOpenState.Opened).session
    }

    /** A separate public editor's identity and view, detached before return. */
    fun view(gameId: UUID, link: Long): Pair<LibraryGenreIdentity, LibraryGenreView> = runBlocking {
        val opened = LibraryGenreEditor.open(context, gameId, link, UUID.randomUUID())
        assertTrue("Public editor opens the existing store: $opened", opened is LibraryGenreOpen.Opened)
        val editor = (opened as LibraryGenreOpen.Opened).editor
        try { editor.identity to editor.state.value } finally { editor.close() }
    }

    fun generation(): Pair<UUID, Long> = runBlocking {
        val store = ProviderStore.open(context, STORE)
        try { store.status().let { it.generation to it.epoch } } finally { store.close() }
    }

    /** Clear actual ViewModel owners, then drain/close the same public store owner. */
    fun close() {
        main { owners.forEach { it.clear() }; owners.clear() }
        runBlocking { ProviderStore.open(context, STORE).close() }
    }

    private companion object {
        const val STORE = "goldenage-retro.db"
    }
}

/** GenreEditorFixture's context mapping, bound to the copied root; it creates no directory. */
private class GenreRestartContext(base: Context, private val root: File) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this
    override fun getDatabasePath(name: String): File =
        if (File(name).isAbsolute) File(name) else File(File(root, "databases"), name)
    override fun getNoBackupFilesDir(): File = File(root, "no-backup")
}

/**
 * Optional host cut after an acknowledged, sealed preparation (baseline739). The runner normally exits its process
 * when a method finishes, so a live-process force-stop needs an explicit hold. No argument preserves prior behavior.
 * An interrupted preparation is not a completed test; a host that misses the cut receives an assertion failure.
 */
internal fun awaitGenreRestartHostCut() {
    if (InstrumentationRegistry.getArguments().getString("genre739Cut") != "park") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    check(instrumentation.targetContext.packageName == "com.goldenageretro.launcher.proof") {
        "Host cut requires the isolated proof application"
    }
    instrumentation.sendStatus(0, android.os.Bundle().apply {
        putString("stream", "GENRE739_READY PID=${Process.myPid()}\n")
    })
    val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
    while (android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(25)
    throw AssertionError("Host did not cut the prepared live process within 30 seconds")
}
