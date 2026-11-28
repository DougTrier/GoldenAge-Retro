/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import android.os.SystemClock
import androidx.room.PooledConnection
import androidx.sqlite.SQLiteStatement
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * One synthetic group of a large library (baseline 197): [count] fixture games in [folder] of [root], each numbered
 * from [first]. Real cartridges of the same folder are counted separately, never generated.
 */
internal data class LargeGroup(val root: Int, val folder: String, val first: Int, val count: Int)

/**
 * The exact shape of one large library at [scale] synthetic games (baseline 197). Root-1 holds S/20 games in all and
 * root-0's "System 1" holds S/20, so unticking both "System 1" folders and removing root-1 puts exactly S/10 games out
 * of view, root-1's "System 1" being both removed and unticked (an overlap). Root-0 is skewed into "System 0".
 */
internal class LargeLibraryShape(val scale: Int) {
    val removedRoot = LargeGroup(1, "System 1", 0, scale / 20 - ROOT_1_REAL)
    val untickedRoot0 = LargeGroup(0, "System 1", removedRoot.count, scale / 20 - SYSTEM_1_REAL)
    val sparseRoot0 = LargeGroup(0, "System 2", untickedRoot0.first + untickedRoot0.count, scale / 50)
    val heavyRoot0 = LargeGroup(0, "System 0", sparseRoot0.first + sparseRoot0.count,
        scale - removedRoot.count - untickedRoot0.count - sparseRoot0.count)
    val groups = listOf(removedRoot, untickedRoot0, sparseRoot0, heavyRoot0)

    /** Every out-of-view game after both unticks and root-1's removal: S/10, the MAX_IDS edge at 100,000. */
    val union: Int get() = scale / 10

    /** Every shown-head entry: the synthetic games and the fifteen real cartridges. */
    val head: Int get() = scale + REAL_HEAD

    companion object {
        /** Real head cartridges: root-0 has 4 + 3 + 3, root-1 has 4 in "System 1" and 1 in "System 3". */
        const val REAL_HEAD = 15
        const val ROOT_1_REAL = 5
        const val SYSTEM_1_REAL = 3
    }
}

/** A real game of a build: what synthetic rows copy every unnamed column from (baseline 197). */
internal data class LargeTemplate(val browseId: String, val buildId: String, val generationId: String,
    val gameId: String, val documentId: String, val platformId: String?, val unavailable: Long)

/**
 * A large owned library store (baseline 197). A real two-root library is scanned and published twice through the
 * production scanner, preparation, publication and browse publication (so a genuine shown head and a retained
 * older build exist), then amplified by synthetic preparation through the store's own writer: foreign keys on,
 * synchronous FULL, WAL, 500 games per transaction. Synthetic preparation is never scanner throughput.
 */
internal class LargeLibrary(val f: LibraryScanFixture, val shape: LargeLibraryShape) {
    private class Provider : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) =
            parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = FOLDERS.filter { it.first.startsWith("$document-dir-") }
    }

    private class Grants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { persisted -= uri }
    }

    val store: DurableStore get() = f.store
    lateinit var folders: LibraryFolderSelection
        private set

    /** Wall time of the synthetic preparation alone, labeled apart from every measured read. */
    var preparationNanos = 0L
        private set

    /** The deterministic id of synthetic game [index]; never a stored 100,000-entry map. */
    fun id(index: Int): String = UUID.nameUUIDFromBytes("gar197:${shape.scale}:$index".toByteArray()).toString()

    fun ids(group: LargeGroup): Set<String> = (group.first until group.first + group.count).mapTo(HashSet(), ::id)

    /** Builds, publishes twice, amplifies and qualifies the library before any consumer runs. */
    suspend fun build(): LargeLibrary {
        val first = publishReal()
        val head = headId()
        val retained = retainedId(first, head)
        val headBefore = headCount()
        assertEquals("prerequisite: the real shown head holds the fifteen cartridges",
            LargeLibraryShape.REAL_HEAD.toLong(), headBefore)
        val started = SystemClock.elapsedRealtimeNanos()
        for (group in shape.groups) {
            amplify(group, template(head, group.root, HEAD_TEMPLATES.getValue(group.root)), true)
        }
        val old = template(retained, 0, RETAINED_TEMPLATE)
        for (group in shape.groups.filter { it.root == 0 }) amplify(group, old, false)
        preparationNanos = SystemClock.elapsedRealtimeNanos() - started
        LargeLibraryQualification(this).qualify(head, retained)
        return this
    }

    private suspend fun publishReal(): String {
        val bytes = cartridge()
        f.treeFiles = mapOf(
            "root-0" to (0..2).flatMap { s -> (0..2).map { "System $s/Game $s-$it.gbc" to bytes } }.toMap(),
            "root-1" to ((0..2).associate { "System 1/Game R-$it.gbc" to bytes } + ("System 3/Game T-0.gbc" to bytes)))
        f.roots(2)
        folders = LibraryFolderSelection.forTesting(Grants(), StoreLibraryFolderRoots(f.store),
            LibraryFolderScopes(f.store, Provider())) { "personal" }
        publish("first")
        val first = headId()
        f.treeFiles = mapOf("root-0" to f.treeFiles.getValue("root-0") + ("System 0/Game 0-9.gbc" to bytes),
            "root-1" to f.treeFiles.getValue("root-1") + ("System 1/Game R-9.gbc" to bytes))
        publish("second")
        return first
    }

    private suspend fun publish(which: String) {
        val disjoint = RootScopeProofVerifier { _, _ ->
            RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
        }
        val scanned = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, disjoint) },
            publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true,
            fastPath = true).scanGames()
        assertTrue("prerequisite: the $which real scan published ($scanned)", scanned is LibraryScanStatus.Published)
        val browse = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("prerequisite: the $which browse published ($browse)", browse is LibraryBrowseResult.Published)
    }

    suspend fun rootId(root: Int): String = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") {
            it.bindText(1, "root-$root"); check(it.step()); it.getText(0)
        }
    }

    suspend fun headId(): String = f.store.assetTransaction {
        usePrepared("SELECT browseId FROM library_browse_head WHERE scopeKind='local_library'") {
            check(it.step()); it.getText(0)
        }
    }

    suspend fun headCount(): Long = f.count("library_browse_entry",
        "browseId=(SELECT browseId FROM library_browse_head WHERE scopeKind='local_library')")

    private suspend fun retainedId(first: String, head: String): String = f.store.assetTransaction {
        assertTrue("prerequisite: the second publication changed the shown head", first != head)
        usePrepared("SELECT browseId FROM library_browse_entry WHERE browseId<>? AND browseId=? " +
            "GROUP BY browseId LIMIT 2") {
            it.bindText(1, head); it.bindText(2, first)
            assertTrue("prerequisite: the second publication retained an older build's entries", it.step())
            it.getText(0).also { _ ->
                assertTrue("prerequisite: exactly one selected first retained build", !it.step())
            }
        }
    }

    /** The real entry of [browseId] at [document] that [root]'s synthetic rows copy, proved to be its own build's. */
    private suspend fun template(browseId: String, root: Int, document: String): LargeTemplate {
        val template = templateRow(browseId, root, document)
        templateRows(template)
        return template
    }

    private suspend fun templateRow(browseId: String, root: Int, document: String) = f.store.assetTransaction {
        val source = usePrepared("SELECT sourceBuildId FROM library_browse_build WHERE browseId=?") {
            it.bindText(1, browseId); check(it.step()); it.getText(0)
        }
        usePrepared("SELECT gameId,originBuildId,sourceGenerationId,platformId,unavailable FROM library_browse_entry " +
            "WHERE browseId=? AND sourceDocumentId=?") {
            it.bindText(1, browseId); it.bindText(2, "root-$root-file-$document")
            assertTrue("prerequisite: build $browseId holds root-$root's $document", it.step())
            assertEquals("prerequisite: the template originates in its build's own source", source, it.getText(1))
            LargeTemplate(browseId, source, it.getText(2), it.getText(0), "root-$root-file-$document",
                if (it.isNull(3)) null else it.getText(3), it.getLong(4))
        }
    }

    /** Every row the synthetic copies read exists exactly once, so no copy can silently insert nothing. */
    private suspend fun templateRows(t: LargeTemplate) = f.store.assetTransaction {
        suspend fun one(sql: String, vararg args: String) = usePrepared(sql) { s ->
            args.forEachIndexed { index, value -> s.bindText(index + 1, value) }
            check(s.step()); s.getLong(0)
        }
        assertEquals("prerequisite: the template's observation", 1L, one("SELECT COUNT(*) FROM scan_observation " +
            "WHERE generationId=? AND documentId=?", t.generationId, t.documentId))
        assertEquals("prerequisite: the template's projection input", 1L, one("SELECT COUNT(*) FROM " +
            "library_projection_input WHERE buildId=? AND documentId=? AND generationId=?", t.buildId, t.documentId,
            t.generationId))
        assertEquals("prerequisite: the template's projection entry", 1L, one("SELECT COUNT(*) FROM " +
            "library_projection_entry WHERE buildId=? AND gameId=? AND documentId=?", t.buildId, t.gameId,
            t.documentId))
        assertEquals("prerequisite: the template's identity", 1L,
            one("SELECT COUNT(*) FROM game_identity WHERE gameId=?", t.gameId))
    }

    /**
     * [group]'s synthetic games in [template]'s build, in transactions of [BATCH] games; [head] also creates each
     * game's identity and raises the published counters by exactly the rows added.
     */
    private suspend fun amplify(group: LargeGroup, template: LargeTemplate, head: Boolean) {
        val titles = LibraryBrowseTitles("en-US")
        var done = 0
        while (done < group.count) {
            val size = minOf(BATCH, group.count - done)
            val range = (group.first + done) until (group.first + done + size)
            f.store.assetTransaction {
                LargeLibraryRows(this, template, titles).insert(group, range, this@LargeLibrary, head)
            }
            done += size
        }
        if (head) f.store.assetTransaction { LargeLibraryRows(this, template, titles).count(group.count.toLong()) }
    }

    /** The out-of-view games, read independently of the production SQL: by source-document prefix in the head. */
    suspend fun headIds(prefix: String): Set<String> = f.store.assetTransaction {
        usePrepared("SELECT e.gameId FROM library_browse_head h JOIN library_browse_entry e ON e.browseId=h.browseId " +
            "WHERE h.scopeKind='local_library' AND substr(e.sourceDocumentId,1,?)=?") {
            it.bindLong(1, prefix.length.toLong()); it.bindText(2, prefix)
            buildSet { while (it.step()) add(it.getText(0)) }
        }
    }

    /** Unticks both "System 1" folders and removes root-1, through the real folder selection. */
    suspend fun outOfView() {
        assertTrue("prerequisite: root-0 System 1 unticked", folders.setTicked(rootId(0), "root-0-dir-System 1", false))
        assertTrue("prerequisite: root-1 System 1 unticked", folders.setTicked(rootId(1), "root-1-dir-System 1", false))
        assertTrue("prerequisite: root-1 removed", folders.remove(rootId(1)))
    }

    suspend fun clock(): MembershipClock = f.store.assetTransaction { LibraryMembershipEpoch.current(this) }

    /** Root-0's head template, which membership batches sit beside. */
    suspend fun membershipTemplate(): LargeTemplate = template(headId(), 0, HEAD_TEMPLATES.getValue(0))

    /** Membership observations numbered [range] beside [template], in one writer transaction; no browse row. */
    suspend fun membershipBatch(template: LargeTemplate, range: IntRange, delete: Boolean = false) {
        f.store.assetTransaction {
            val rows = LargeLibraryRows(this, template, LibraryBrowseTitles("en-US"))
            if (delete) rows.deleteObservations(range) else rows.observations(range)
        }
    }

    /**
     * One batch of [range] whose last insert repeats the first observation's key: a genuine primary-key failure in
     * this owned store's own writer transaction, which SQLite rolls back whole. Returns the failure for its caller.
     */
    suspend fun abortedBatch(template: LargeTemplate, range: IntRange): Throwable? {
        return runCatching {
            f.store.assetTransaction {
                val rows = LargeLibraryRows(this, template, LibraryBrowseTitles("en-US"))
                rows.observations(range)
                rows.observations(range.first..range.first)
            }
        }.exceptionOrNull()
    }

    suspend fun batchRows(): Long = f.count("scan_observation", "substr(documentId,1,13)='root-0-batch-'")

    suspend fun catalog() = LibraryBrowseCatalog.forTesting(f.store, "en-US")

    companion object {
        /** Synthetic games per store transaction: inside the 100–500 range the plan names. */
        const val BATCH = 500
        val FOLDERS = listOf("root-0-dir-System 0" to "System 0", "root-0-dir-System 1" to "System 1",
            "root-0-dir-System 2" to "System 2", "root-1-dir-System 1" to "System 1",
            "root-1-dir-System 3" to "System 3")
        val HEAD_TEMPLATES = mapOf(0 to "System 0/Game 0-9.gbc", 1 to "System 1/Game R-9.gbc")
        const val RETAINED_TEMPLATE = "System 0/Game 0-0.gbc"

        fun cartridge(): ByteArray {
            val bytes = ByteArray(32 * 1024)
            "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
            bytes[0x143] = 0xC0.toByte()
            bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
            return bytes
        }
    }
}

/**
 * One batch of synthetic rows in a template's build (baseline 197): observation, identity, projection input and entry,
 * then browse entry, parents first, every unnamed column copied from the real template row. Each statement is
 * prepared once per batch and reset per row.
 */
internal class LargeLibraryRows(private val db: PooledConnection, private val t: LargeTemplate,
    private val titles: LibraryBrowseTitles) {
    private fun document(group: LargeGroup, index: Int) = "root-${group.root}-file-${group.folder}/" + name(index)
    private fun name(index: Int) = "Synthetic %06d.gbc".format(index)

    suspend fun insert(group: LargeGroup, range: IntRange, library: LargeLibrary, head: Boolean) {
        db.usePrepared(OBSERVATION) { s ->
            for (index in range) s.row {
                bindText(1, document(group, index)); bindText(2, "root-${group.root}-dir-${group.folder}")
                bindText(3, name(index)); bindText(4, t.generationId); bindText(5, t.documentId)
            }
        }
        if (head) db.usePrepared(IDENTITY) { s ->
            for (index in range) s.row { bindText(1, library.id(index)); bindText(2, t.gameId) }
        }
        db.usePrepared(INPUT) { s ->
            for (index in range) s.row {
                bindText(1, document(group, index)); bindText(2, library.id(index)); bindText(3, t.buildId)
                bindText(4, t.documentId); bindText(5, t.generationId)
            }
        }
        db.usePrepared(PROJECTED) { s ->
            for (index in range) s.row {
                bindText(1, library.id(index)); bindText(2, document(group, index)); bindText(3, t.buildId)
                bindText(4, t.gameId)
            }
        }
        db.usePrepared(BROWSE) { s -> for (index in range) s.row { browse(this, group, index, library) } }
    }

    /** Membership observations numbered [range] in root-0's "System 2", beside the template; one clock step each. */
    suspend fun observations(range: IntRange) = db.usePrepared(OBSERVATION) { s ->
        for (index in range) s.row {
            bindText(1, "root-0-batch-%06d".format(index)); bindText(2, "root-0-dir-System 2")
            bindText(3, "Batch %06d".format(index)); bindText(4, t.generationId); bindText(5, t.documentId)
        }
    }

    suspend fun deleteObservations(range: IntRange) =
        db.usePrepared("DELETE FROM scan_observation WHERE generationId=? AND documentId=?") { s ->
            for (index in range) s.row { bindText(1, t.generationId); bindText(2, "root-0-batch-%06d".format(index)) }
        }

    private fun browse(s: SQLiteStatement, group: LargeGroup, index: Int, library: LargeLibrary) {
        val title = titles.source("Synthetic %06d".format(index))
        s.bindText(1, library.id(index)); s.bindText(2, document(group, index))
        s.bindText(3, requireNotNull(title.display)); s.bindText(4, title.origin)
        s.bindText(5, requireNotNull(title.normalized)); s.bindText(6, requireNotNull(title.alphaGroup))
        s.bindLong(7, title.unknownOrder); s.bindBlob(8, requireNotNull(title.sortKey))
        s.bindText(9, t.browseId); s.bindText(10, t.gameId)
    }

    /** Raises every published counter of the head by exactly [n] rows of the template's kind. */
    suspend fun count(n: Long) {
        val unavailable = n * t.unavailable
        val unclassified = if (t.platformId == null) n else 0L
        db.usePrepared("UPDATE library_projection_build SET inputCount=inputCount+?,entryCount=entryCount+?," +
            "processedCount=processedCount+? WHERE buildId=?") {
            it.bindLong(1, n); it.bindLong(2, n); it.bindLong(3, n); it.bindText(4, t.buildId); it.step()
        }
        db.usePrepared("UPDATE library_projection_count SET entryCount=entryCount+?,unavailableCount=" +
            "unavailableCount+?,unclassifiedCount=unclassifiedCount+? WHERE buildId=? AND (scopeKind='all' OR " +
            "(scopeKind='platform' AND scopeId=?))") {
            it.bindLong(1, n); it.bindLong(2, unavailable); it.bindLong(3, unclassified); it.bindText(4, t.buildId)
            it.bindText(5, t.platformId ?: ""); it.step()
        }
        db.usePrepared("UPDATE library_browse_build SET scannedCount=scannedCount+?,visibleCount=visibleCount+?," +
            "unavailableCount=unavailableCount+?,unclassifiedCount=unclassifiedCount+? WHERE browseId=?") {
            it.bindLong(1, n); it.bindLong(2, n); it.bindLong(3, unavailable); it.bindLong(4, unclassified)
            it.bindText(5, t.browseId); it.step()
        }
        db.usePrepared("UPDATE library_browse_choice_count SET sourceCount=sourceCount+?,sourceUnavailable=" +
            "sourceUnavailable+?,sourceUnclassified=sourceUnclassified+? WHERE browseId=? AND (scopeKind='all' OR " +
            "(scopeKind='platform' AND scopeId=?))") {
            it.bindLong(1, n); it.bindLong(2, unavailable); it.bindLong(3, unclassified); it.bindText(4, t.browseId)
            it.bindText(5, t.platformId ?: ""); it.step()
        }
    }

    private inline fun SQLiteStatement.row(bind: SQLiteStatement.() -> Unit) {
        bind()
        step()
        reset()
        clearBindings()
    }

    private companion object {
        const val OBSERVATION = "INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType," +
            "displayName,sizeBytes,lastModifiedMillis,flags,referenceNameKey,referenceKeyVersion) " +
            "SELECT generationId,?,?," +
            "mimeType,?,sizeBytes,lastModifiedMillis,flags,NULL,referenceKeyVersion FROM scan_observation " +
            "WHERE generationId=? AND documentId=?"
        const val IDENTITY = "INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) " +
            "SELECT ?,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity WHERE gameId=?"
        const val INPUT = "INSERT INTO library_projection_input(buildId,rootId,documentId,generationId," +
            "rootAvailabilityRevision,receiptRevision,kind,reason,gameId,ownerRootId) " +
            "SELECT buildId,rootId,?,generationId," +
            "rootAvailabilityRevision,receiptRevision,kind,reason,CASE WHEN gameId IS NULL THEN NULL ELSE ? END," +
            "ownerRootId FROM library_projection_input WHERE buildId=? AND documentId=? AND generationId=? LIMIT 1"
        const val PROJECTED = "INSERT INTO library_projection_entry(buildId,gameId,rootId,documentId,generationId," +
            "candidateGameId,disposition,classification,platformId,mappingId,mappingRevision,unavailable,reason) " +
            "SELECT buildId,?,rootId,?,generationId,candidateGameId,disposition,classification,platformId,mappingId," +
            "mappingRevision,unavailable,reason FROM library_projection_entry WHERE buildId=? AND gameId=?"
        const val BROWSE = "INSERT INTO library_browse_entry(browseId,gameId,originBuildId,sourceGenerationId," +
            "sourceDocumentId,platformId,classification,unavailable,displayTitle,titleOrigin,normalizedTitle," +
            "alphaGroup," +
            "unknownOrder,sortKey) SELECT browseId,?,originBuildId,sourceGenerationId,?,platformId,classification," +
            "unavailable,?,?,?,?,?,? FROM library_browse_entry WHERE browseId=? AND gameId=?"
    }
}

/**
 * The fixture's qualification before any consumer runs (baseline 197): exact head, retained, group and counter
 * cardinalities, the writer's foreign keys/synchronous/WAL, exact filtered counts equal to the projection, and the
 * membership clock trusted with exactly its definitions. A failure here is a prerequisite red, never a named one.
 */
internal class LargeLibraryQualification(private val library: LargeLibrary) {
    private val f = library.f
    private val shape = library.shape

    suspend fun qualify(head: String, retained: String) {
        assertEquals("prerequisite: the shown head holds exactly S + 15 entries", shape.head.toLong(),
            library.headCount())
        val old = f.count("library_browse_entry", "browseId='$retained'")
        assertTrue("prerequisite: the retained build holds at least the root-0 synthetic games ($old)",
            old >= (shape.scale - shape.removedRoot.count).toLong())
        groups()
        counters(head)
        writer()
        assertTrue("prerequisite: the membership clock is trusted", library.clock() is MembershipClock.Valid)
        val triggers = f.store.assetTransaction {
            usePrepared("SELECT sql FROM ${LibraryMembershipEpoch.TRIGGER_TABLE}") {
                buildSet { while (it.step()) add(it.getText(0)) }
            }
        }
        assertEquals("prerequisite: exactly the clock's trigger definitions", LibraryMembershipEpoch.definitions,
            triggers)
    }

    private suspend fun groups() {
        val removed = library.headIds("root-1-")
        assertEquals("prerequisite: root-1 holds exactly S/20 head games", shape.scale / 20, removed.size)
        assertTrue("prerequisite: every root-1 synthetic game is in the head",
            removed.containsAll(library.ids(shape.removedRoot)))
        val unticked = library.headIds("root-0-file-System 1/")
        assertEquals("prerequisite: root-0 System 1 holds exactly S/20 head games", shape.scale / 20, unticked.size)
        assertTrue("prerequisite: every root-0 System 1 synthetic game is in the head",
            unticked.containsAll(library.ids(shape.untickedRoot0)))
    }

    private suspend fun counters(head: String) = f.store.assetTransaction {
        val entries = usePrepared("SELECT COUNT(*),SUM(unavailable),SUM(platformId IS NULL) " +
            "FROM library_browse_entry WHERE browseId=?") {
            it.bindText(1, head); check(it.step()); Triple(it.getLong(0), it.getLong(1), it.getLong(2))
        }
        val build = requireNotNull(LibraryBrowseQueries.read(this, UUID.fromString(head)))
        assertEquals("prerequisite: visible = head entries", entries.first, build.visibleCount)
        assertEquals("prerequisite: unavailable = head entries'", entries.second, build.unavailableCount)
        assertEquals("prerequisite: unclassified = head entries'", entries.third, build.unclassifiedCount)
        val source = requireNotNull(LibraryProjectionQueries.read(this, UUID.fromString(build.sourceBuildId)))
        assertEquals("prerequisite: scanned = source entries", source.entryCount, build.scannedCount)
        val counts = requireNotNull(LibraryProjectionCounts.read(this, source.buildId, "all"))
        assertEquals("prerequisite: visible = source 'all' count", counts.entryCount, build.visibleCount)
        val scope = LibraryBrowseScope.LIBRARY_VISIBLE
        val exact = LibraryBrowseFilteredCounts.exact(this, head, null, scope)
        assertEquals("prerequisite: no invalid head row", 0L, exact.invalid)
        assertEquals("prerequisite: the projection is current and equals the exact aggregate", exact,
            LibraryBrowseFilteredCounts.projected(this, head, null, scope))
    }

    private suspend fun writer() = f.store.assetTransaction {
        suspend fun pragma(name: String) = usePrepared("PRAGMA $name") { check(it.step()); it.getText(0) }
        assertEquals("prerequisite: foreign keys on the store's writer", "1", pragma("foreign_keys"))
        assertEquals("prerequisite: synchronous FULL on the store's writer", "2", pragma("synchronous"))
        assertEquals("prerequisite: WAL on the store's writer", "wal", pragma("journal_mode"))
    }
}

/**
 * A large library at [scale] for [test], in its own owned namespace (baseline 197; ownership 198, B-197-1): the
 * body's own failure stays primary, cleanup failures are suppressed, and the namespace is deleted only after the
 * store's close is confirmed ([withOwnedResource]). Baseline 206: the same lifecycle through [withLargeLibraryOwners].
 */
internal suspend fun withLargeLibrary(scale: Int, test: suspend (LargeLibrary) -> Unit) {
    withLargeLibraryOwners(scale) { library, _ -> test(library) }
}

/**
 * [withLargeLibrary] with the namespace's owner set (baseline 206, D202-reopened-owner): the 205 [withOwners] boundary
 * over the original store and every owner a close/reopen route adopts ([reopenOwner]). The namespace is deleted only
 * after every owner's close is confirmed; a failed close is sticky, never retried, and retains it. The library and its
 * fixture keep the original store; reopened owners are never switched into queued writer or reference ownership.
 */
internal suspend fun withLargeLibraryOwners(scale: Int,
    test: suspend (LargeLibrary, OwnerSet<DurableStore>) -> Unit) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "persistence-test-large-library-${UUID.randomUUID()}.db"
    withOwners({ DurableStore.open(context, name) }, { it.close() }, { deleteTestDatabase(context, name) }) { owners ->
        test(LargeLibrary(LibraryScanFixture(owners.current, name), LargeLibraryShape(scale)).build(), owners)
    }
}
