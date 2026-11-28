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
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * IMP-06.06 (baseline 513): a generated game folder on this test package's own internal storage, served by the
 * production read-only [OwnedGameDocumentsProvider] over real files, so a scan reads real bytes and a source hash
 * comparison compares real files on disk.
 *
 * The persistence test APK does not register the provider, so this fixture attaches one production instance in-process
 * and calls it directly instead of through Binder. Everything from [SafChildReader], [AndroidFormatPrefixSource] and
 * the descriptor reader down is the shipped scan path; the document calls below mirror
 * `AndroidDescriptorReaderAndroidDocumentCalls` one for one, with the resolver replaced by the provider it would reach.
 * Files live only under this package's `filesDir/games/<folder>` (never a personal folder) and [delete] removes them
 * without following any link.
 */
internal class OwnedFolderScanFixture(val context: Context, val store: DurableStore, val folder: String,
    /** The disposable store's file name, for storage measurements of its generation file and WAL. */
    val storeName: String? = null) {
    val authority: String = OwnedGameStorage.authority(context)
    val provider: OwnedGameDocumentsProvider = OwnedGameDocumentsProvider().also {
        it.attachInfo(context, ProviderInfo().apply {
            authority = OwnedGameStorage.authority(context); exported = false; grantUriPermissions = true
        })
    }
    val gamesRoot: File = OwnedGameStorage.locations(context).single { it.id == "internal" }.directory
    val directory: File = File(gamesRoot, folder)
    val treeDocumentId = "internal:$folder"
    val treeUri: Uri = DocumentsContract.buildTreeDocumentUri(authority, treeDocumentId)

    /** False models a folder whose access was lost: the grant check answers no, exactly as a revoked grant does. */
    @Volatile var accessHeld = true
    /** Runs before every child listing with (directory document ID, running count); it may throw or stop the process. */
    @Volatile var beforeQuery: (String, Int) -> Unit = { _, _ -> }
    val childQueries = AtomicInteger()
    val opens = AtomicInteger()
    /** Every document the scan opened for reading, with how often: evidence of what was read and nothing else. */
    val opened: MutableMap<String, Int> = ConcurrentHashMap()

    init {
        require(folder.isNotEmpty() && '/' !in folder && folder != "." && folder != "..")
        check(directory.isDirectory || directory.mkdir()) { "fixture folder could not be created" }
    }

    // --- Generated source files -------------------------------------------------------------------------------------

    fun file(relative: String): File {
        require(relative.isNotEmpty() && !relative.startsWith('/') && relative.split('/').none { it == "." || it == ".." })
        return File(directory, relative)
    }

    fun write(relative: String, bytes: ByteArray): File = file(relative).also { target ->
        target.parentFile?.let { check(it.isDirectory || it.mkdirs()) }
        FileOutputStream(target).use { it.write(bytes) }
    }

    /**
     * A valid Game Boy Color cartridge of 32 KiB whose title is [title]: only the 0x150-byte header is written and the
     * rest is a sparse hole, so a large library costs little disk. Each title gives distinct bytes, so a mix-up of two
     * files changes a hash.
     */
    fun cartridge(relative: String, title: String): File = file(relative).also { target ->
        target.parentFile?.let { check(it.isDirectory || it.mkdirs()) }
        RandomAccessFile(target, "rw").use { out ->
            out.write(cartridgeHeader(title))
            out.setLength(CARTRIDGE_BYTES)
        }
    }

    fun remove(relative: String) = check(file(relative).delete()) { "fixture file could not be removed" }

    /**
     * Every path under the folder with its kind, size, modified time and SHA-256, without following links. A scan, a
     * stop or a crash that wrote, renamed, created or deleted anything changes this map.
     */
    fun snapshot(hashEvery: Int = 1): Map<String, String> = treeSnapshot(directory.toPath(), hashEvery)

    // --- Store, folder and scan ------------------------------------------------------------------------------------

    suspend fun register(): String {
        val candidate = LibraryFolderCandidate(treeUri.toString(), "personal", authority, treeDocumentId)
        check(StoreLibraryFolderRoots(store).register(candidate) != null) { "fixture root was not registered" }
        return rootId()
    }

    suspend fun rootId(): String = store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, treeDocumentId); check(it.step()); it.getText(0) }
    }

    private val grants = object : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri) = accessHeld && proof(uri)
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int) = hasPersistedRead(uri)
    }

    /** The provider's own live capability proof, as `OwnedGameStorage.readable` asks it. */
    private fun proof(uri: Uri): Boolean = try {
        provider.call(OwnedGameStorage.PROOF, DocumentsContract.getTreeDocumentId(uri), null)?.getBoolean(OwnedGameStorage.READABLE) == true
    } catch (_: Exception) { false }

    val calls: DescriptorReaderAndroidDocumentCalls = object : DescriptorReaderAndroidDocumentCalls {
        override fun hasPersistedRead(treeUri: Uri) = grants.hasPersistedRead(treeUri)

        override fun isChildDocument(rootDocumentUri: Uri, documentUri: Uri): Boolean = try {
            // The exact wire keys DocumentsContract.isChildDocument sends (EXTRA_URI, EXTRA_TARGET_URI, EXTRA_RESULT).
            provider.call("android:isChildDocument", null, Bundle().apply {
                putParcelable("uri", rootDocumentUri); putParcelable("android.content.extra.TARGET_URI", documentUri)
            })?.getBoolean("result") == true
        } catch (_: Exception) { false }

        override fun currentDescriptor(documentUri: Uri, expected: ScanObservationRow,
            cancellation: CancellationSignal): ScanObservationRow? = try {
            provider.query(documentUri, PROJECTION, null, null, null, cancellation).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val values = PROJECTION.map(cursor::getColumnIndexOrThrow)
                val documentId = cursor.text(values[0]) ?: return@use null
                val observation = ScanObservationRow(expected.generationId, documentId, expected.parentDocumentId,
                    cursor.text(values[1]), cursor.text(values[2]), cursor.number(values[3]), cursor.number(values[4]),
                    cursor.number(values[5]))
                if (cursor.moveToNext()) null else observation
            }
        } catch (_: Exception) { null }

        override fun openDescriptor(documentUri: Uri, cancellation: CancellationSignal): InputStream? = try {
            val document = DocumentsContract.getDocumentId(documentUri)
            opens.incrementAndGet(); opened.merge(document, 1, Int::plus)
            ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(documentUri, "r", cancellation))
        } catch (_: Exception) { null }
    }

    private fun Cursor.text(column: Int): String? =
        if (isNull(column) || getType(column) != Cursor.FIELD_TYPE_STRING) null else getString(column)

    private fun Cursor.number(column: Int): Long? =
        if (isNull(column) || getType(column) != Cursor.FIELD_TYPE_INTEGER) null else getLong(column).takeIf { it >= 0L }

    fun reader(): SafChildReader = SafChildReader(documentQuery = { uri, projection, signal ->
        provider.query(uri, projection, null, null, null, signal)
    }, ownedAuthority = authority) { uri, projection, signal ->
        beforeQuery(DocumentsContract.getDocumentId(uri), childQueries.incrementAndGet())
        provider.query(uri, projection, null, null, null, signal)
    }

    suspend fun descriptors(verifier: RootScopeProofVerifier = SINGLE): LibraryDescriptorWork {
        val authority = DescriptorReaderAndroidAuthority(StoreDescriptorReaderAndroidAuthoritySnapshots(store, store.snapshot().generation),
            calls, { "personal" }, DescriptorReaderStreamBinding(android.os.SystemClock::elapsedRealtime),
            resolveReferences = StoreDescriptorObservationReferenceLookup.forStore(store)::resolve)
        return DescriptorActionBatch.forStore(store, DescriptorReaderForegroundBinding(authority::bindForPlanner), verifier)
    }

    /** The shipped scan stages over this folder; a test replaces a stage only to add a stop, cancel or crash point. */
    suspend fun controller(
        preparation: suspend () -> LibraryPreparationWork = { LibraryPreparationCoordinator.forStore(store, SINGLE) },
        publication: suspend () -> LibraryPublicationWork = { LibraryPublicationCoordinator.forStore(store) },
        retire: Boolean = true,
    ): LibraryScanController {
        val events = ScanSessionEventCoordinator.open(store, grants, reader())
        return LibraryScanController.forTesting(store, preparationFactory = preparation, publicationFactory = publication,
            descriptorFactory = { descriptors() },
            formatEvidenceFactory = { FormatEvidenceCoordinator.forStore(store, AndroidFormatPrefixSource(store, calls, { "personal" })) },
            basisFactory = { PublicationBasisStore.forStore(store) },
            retirement = if (retire) ({ stop -> ScanRetirement.run(store, stop = stop) }) else null) { events }
    }

    suspend fun scan(fresh: Boolean = false): LibraryScanStatus = controller().scanGames(fresh)

    // --- Reading the published library ------------------------------------------------------------------------------

    /** Game IDs of the published local projection head, sorted, duplicates kept so a multiplied game shows. */
    suspend fun projectedGameIds(): List<String> = store.assetTransaction {
        usePrepared("SELECT e.gameId FROM library_projection_head h JOIN library_projection_entry e ON e.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library' AND e.disposition IN ('visible','review') ORDER BY e.gameId") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
    }

    suspend fun projectionHead(): String? = store.assetTransaction {
        usePrepared("SELECT buildId FROM library_projection_head WHERE sourceKind='local_library'") { if (it.step()) it.getText(0) else null }
    }

    suspend fun browseHead(): String? = store.assetTransaction { LibraryBrowseQueries.head(this)?.browseId }

    /** (document ID, disposition) of every entry in the published projection head. */
    suspend fun dispositions(): Map<String, String> = store.assetTransaction {
        usePrepared("SELECT e.documentId, e.disposition FROM library_projection_head h JOIN library_projection_entry e " +
            "ON e.buildId=h.buildId WHERE h.sourceKind='local_library'") {
            buildMap { while (it.step()) put(it.getText(0), it.getText(1)) }
        }
    }

    /**
     * Every card of the published browse head, page by page. Each page must stay within [pageBound], and the pages
     * together must hold exactly the count the first page declares, each game once.
     */
    suspend fun browseCards(pageBound: Int = 50): List<LibraryBrowseCard> {
        val reader = LibraryBrowseReader.forStore(store, "en-US")
        try {
            val first = reader.begin()
            var current = first as? LibraryBrowseRead.Page ?: error("no published browse page: $first")
            val declared = current.snapshot.visibleCount
            val cards = ArrayList<LibraryBrowseCard>()
            var guard = 0
            while (true) {
                check(current.cards.size <= pageBound) { "a page holds ${current.cards.size} cards" }
                cards += current.cards
                val token = current.nextToken ?: break
                check(++guard < MAX_PAGES) { "paging did not end" }
                val next = reader.next(token)
                current = next as? LibraryBrowseRead.Page ?: error("a later page did not read: $next")
            }
            check(cards.size.toLong() == declared) { "pages hold ${cards.size} cards, the page declares $declared" }
            check(cards.map { it.gameId }.distinct().size == cards.size) { "a game appears on two pages" }
            return cards
        } finally { reader.close() }
    }

    /** For every scope, the delivered count equals an exact recount of the same head, and nothing is invalid. */
    suspend fun countsAgree(): Boolean = store.assetTransaction {
        val head = LibraryBrowseQueries.head(this)?.browseId ?: return@assetTransaction false
        LibraryBrowseScope.entries.all { scope ->
            val exact = LibraryBrowseFilteredCounts.exact(this, head, null, scope)
            exact == LibraryBrowseFilteredCounts.read(this, head, null, scope) && exact.invalid == 0L
        }
    }

    /** Removes the generated folder without ever following a link out of it. */
    fun delete() = deleteTree(directory.toPath())

    companion object {
        const val CARTRIDGE_BYTES = 32L * 1024L
        private const val MAX_PAGES = 100_000
        val SINGLE = RootScopeProofVerifier { _, _ -> error("single folder: no peer to prove") }
        private val PROJECTION = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)

        /** The 0x150-byte header of a colour-only cartridge titled [title] (ASCII, at most 11 characters). */
        fun cartridgeHeader(title: String): ByteArray {
            require(title.length in 1..11 && title.all { it.code in 0x20..0x7E })
            val header = ByteArray(GameBoyHeaderReader.REQUIRED_PREFIX_BYTES)
            title.forEachIndexed { index, c -> header[0x134 + index] = c.code.toByte() }
            header[0x143] = 0xC0.toByte()
            header[0x14D] = GameBoyHeaderReader.headerChecksum(header).toByte()
            return header
        }

        /** A canonical digest of a [snapshot], small enough for a process-death marker. */
        fun digest(snapshot: Map<String, String>): String = sha256(snapshot.entries.joinToString("\n") { "${it.key}\t${it.value}" }
            .toByteArray(Charsets.UTF_8))

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** Lists a tree without following links; every [hashEvery]-th regular file is hashed in full. */
        fun treeSnapshot(root: Path, hashEvery: Int = 1): Map<String, String> {
            require(hashEvery >= 1)
            val result = sortedMapOf<String, String>()
            var files = 0
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    result[root.relativize(dir).toString()] = "dir"
                    return FileVisitResult.CONTINUE
                }
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val name = root.relativize(file).toString()
                    result[name] = when {
                        attrs.isSymbolicLink -> "link->" + Files.readSymbolicLink(file)
                        attrs.isRegularFile -> {
                            val hash = if (files++ % hashEvery == 0) Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use(::sha256Stream) else "-"
                            "file ${attrs.size()} ${attrs.lastModifiedTime().toMillis()} $hash"
                        }
                        else -> "other"
                    }
                    return FileVisitResult.CONTINUE
                }
            })
            return result
        }

        private fun sha256Stream(input: InputStream): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** Deletes a tree bottom-up; a link is removed as a link and its target is never visited. */
        fun deleteTree(root: Path) {
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file); return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir); return FileVisitResult.CONTINUE
                }
            })
        }

        /**
         * A whole, clean scan as the app itself counts one (ScanSession: Published or UpToDate). UpToDate is the fast
         * path's "every listing and decision matches the published library", reached or not by timing, so a rescan with
         * nothing changed passed or failed at random before it counted (INV-728, baseline 1100).
         */
        fun claimsComplete(status: LibraryScanStatus) =
            (status is LibraryScanStatus.Published && status.completeScope && status.unavailableCount == 0L) ||
                (status is LibraryScanStatus.UpToDate && status.unavailableCount == 0L)
    }
}

/** A disposable store and a disposable generated folder, both removed afterwards whatever the test did. */
internal suspend fun withOwnedFolderScanFixture(test: suspend (OwnedFolderScanFixture) -> Unit) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "persistence-test-owned-scan-${UUID.randomUUID()}.db"
    val store = DurableStore.open(context, name)
    var fixture: OwnedFolderScanFixture? = null
    try {
        fixture = OwnedFolderScanFixture(context, store, "imp0606-${UUID.randomUUID()}", name)
        test(fixture)
    } finally {
        try { fixture?.delete() } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
