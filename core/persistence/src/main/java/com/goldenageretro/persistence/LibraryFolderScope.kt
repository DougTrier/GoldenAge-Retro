/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Folder checklist and covered folders (IMPLEMENTATION-BASELINE-34). A ticked subfolder is a scope of its selected
 * folder's grant, never a second grant; no rows means the whole folder.
 */
@Entity(tableName = "library_root_include", primaryKeys = ["rootId", "documentId"], foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
])
internal data class LibraryRootIncludeRow(val rootId: String, val documentId: String, val displayName: String?)

/** A selected folder the provider proved to lie inside another selected folder. */
@Entity(tableName = "library_root_cover", foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["parentRootId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["parentRootId"])])
internal data class LibraryRootCoverRow(@PrimaryKey val rootId: String, val parentRootId: String)

/** The ticks frozen when a generation began, so a change during a scan never blends into it. */
@Entity(tableName = "scan_generation_include", primaryKeys = ["generationId", "documentId"], foreignKeys = [
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
])
internal data class ScanGenerationIncludeRow(val generationId: String, val documentId: String)

internal object SchemaFortyNineToFifty : Migration(49, 50) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_root_include (rootId TEXT NOT NULL, documentId TEXT NOT NULL, displayName TEXT, " +
            "PRIMARY KEY(rootId, documentId), FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE TABLE library_root_cover (rootId TEXT NOT NULL, parentRootId TEXT NOT NULL, PRIMARY KEY(rootId), " +
            "FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, " +
            "FOREIGN KEY(parentRootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_root_cover_parentRootId ON library_root_cover(parentRootId)")
        connection.execSQL("CREATE TABLE scan_generation_include (generationId TEXT NOT NULL, documentId TEXT NOT NULL, " +
            "PRIMARY KEY(generationId, documentId), FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL(ScanActionFresh.CREATE)
        connection.execSQL(ScanRates.CREATE)
        connection.execSQL(LibraryClear.CREATE_CLEAR)
        connection.execSQL(LibraryClear.CREATE_STATE)
        connection.execSQL(LibraryClear.CREATE_MAPPING)
    }
}

/** Walk-side reads and writes; the enclosing staging writer owns the transaction. */
internal object LibraryFolderScopeQueries {
    const val COVERED = "covered"
    const val REMOVED = "removed"
    /** Availability values that are not scan members: never captured, never counted, never partial. */
    const val NOT_MEMBER = "availability NOT IN ('$COVERED','$REMOVED')"

    /**
     * The shown list's games that the walk which found them places under a top-level subfolder, or loose at the top
     * level, of a folder whose checklist no longer ticks it (Doug, 2026-09-28: "They should hide and you shouild not see
     * them"; INV-267). Each game climbs its own generation's recorded parents to the child of that walk's starting
     * folder; a chain that cannot be followed proves nothing and the game stays shown. A folder with no ticks is whole.
     * Cost: with no ticks anywhere nothing is read; otherwise each game's folder is checked before any of its walk
     * records, which on a 2.3 GB library cost 3.5 s cold when read first (found 2026-09-29: the folder page then waited).
     */
    const val UNTICKED_GAMES = "WITH RECURSIVE up(gameId, generationId, rootId, tree, documentId, parentId, depth) AS (" +
        "SELECT e.gameId, e.sourceGenerationId, g.rootId, g.rootTreeDocumentId, o.documentId, o.parentDocumentId, 0 " +
        "FROM library_browse_head h CROSS JOIN library_browse_entry e CROSS JOIN scan_generation g CROSS JOIN scan_observation o " +
        "WHERE EXISTS (SELECT 1 FROM library_root_include) AND e.browseId=h.browseId AND g.generationId=e.sourceGenerationId " +
        "AND g.rootId IN (SELECT rootId FROM library_root_include) " +
        "AND o.generationId=e.sourceGenerationId AND o.documentId=e.sourceDocumentId " +
        "UNION ALL SELECT u.gameId, u.generationId, u.rootId, u.tree, o.documentId, o.parentDocumentId, u.depth+1 " +
        "FROM up u JOIN scan_observation o ON o.generationId=u.generationId AND o.documentId=u.parentId " +
        "WHERE u.parentId<>u.tree AND u.depth<64) " +
        "SELECT u.gameId FROM up u WHERE u.parentId=u.tree " +
        "AND NOT EXISTS (SELECT 1 FROM library_root_include i WHERE i.rootId=u.rootId AND i.documentId=u.documentId)"

    /** A shown browse entry `e` and folder `r`: selected and published, including retained pre1201 heads. */
    // CASE is lazy: without ticks the recursive set is empty, so do not enumerate the shown library on every page.
    // No copy shown once keeps a removed or unticked original shown in 1.33.0.0 (baseline 622 off, 2026-11-25).
    val SHOWN_ENTRY = "((r.availability IS NULL OR r.availability<>'$REMOVED') AND " +
        "CASE WHEN EXISTS (SELECT 1 FROM library_root_include) THEN e.gameId NOT IN ($UNTICKED_GAMES) ELSE 1 END) " +
        "AND NOT (${LibraryPendingSources1202.entry})"

    suspend fun freeze(db: PooledConnection, generationId: String, rootId: String) {
        db.usePrepared("INSERT INTO scan_generation_include(generationId, documentId) SELECT ?, documentId FROM library_root_include WHERE rootId=?") {
            it.bindText(1, generationId); it.bindText(2, rootId); it.step()
        }
    }

    /** The frozen ticks of a generation, or null when it walks the whole folder. */
    suspend fun frozen(db: PooledConnection, generationId: String): Set<String>? =
        db.usePrepared("SELECT documentId FROM scan_generation_include WHERE generationId=?") {
            it.bindText(1, generationId)
            buildSet { while (it.step()) add(it.getText(0)) }
        }.takeIf { it.isNotEmpty() }
}

/** Provider calls for folder scope; every answer that is not a clear yes is treated as unknown. */
internal interface LibraryFolderProvider {
    /** True only when the provider says [parentDocument] strictly contains, or is, [childDocument]; null when unknown. */
    fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String): Boolean?
    fun displayName(grant: Uri, document: String): String?
    /** Immediate subfolders as (document ID, display name), or null when the provider could not list them. */
    fun subfolders(grant: Uri, document: String): List<Pair<String, String>>?
}

internal class AndroidLibraryFolderProvider(private val resolver: ContentResolver) : LibraryFolderProvider {
    override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String): Boolean? = try {
        if (parentGrant.authority != childGrant.authority) false
        else if (parentDocument == childDocument) true
        else {
            val parent = DocumentsContract.buildDocumentUriUsingTree(parentGrant, parentDocument)
            val child = DocumentsContract.buildDocumentUriUsingTree(childGrant, childDocument)
            val down = DocumentsContract.isChildDocument(resolver, parent, child)
            val up = DocumentsContract.isChildDocument(resolver, child, parent)
            if (down && up) null else down
        }
    } catch (_: Exception) { null }

    override fun displayName(grant: Uri, document: String): String? = try {
        resolver.query(DocumentsContract.buildDocumentUriUsingTree(grant, document),
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0).take(ScanRootLabels.MAX_LENGTH) else null
        }
    } catch (_: Exception) { null }

    override fun subfolders(grant: Uri, document: String): List<Pair<String, String>>? = try {
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(grant, document),
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use(::folders)
    } catch (_: Exception) { null }

    private fun folders(cursor: Cursor): List<Pair<String, String>> = buildList {
        while (cursor.moveToNext() && size < MAX_SUBFOLDERS) {
            if (cursor.isNull(0) || cursor.getString(2) != DocumentsContract.Document.MIME_TYPE_DIR) continue
            add(cursor.getString(0) to (if (cursor.isNull(1)) cursor.getString(0) else cursor.getString(1)).take(ScanRootLabels.MAX_LENGTH))
        }
    }

    companion object { const val MAX_SUBFOLDERS = 512 }
}

/** Store operations behind the Library's folder list; provider calls always run outside the store's writer. */
internal class LibraryFolderScopes(private val store: DurableStore, private val provider: LibraryFolderProvider,
    // Whether a folder can be read now (IMP-06.02, INV-428); null checks nothing. Only the scan's path passes one.
    private val reachability: FolderReachability? = null,
    // Whether Goldenage still holds its Android read grant for a folder (IMP-06.02); null checks nothing. Last, so a
    // trailing lambda is always this one.
    private val holdsAccess: ((Uri) -> Boolean)? = null) {
    internal data class Root(val rootId: String, val availability: String, val revision: Long, val grant: String?,
        val profile: String?, val authority: String?, val tree: String?, val parent: String?, val includes: List<Pair<String, String?>>)

    suspend fun roots(): List<Root> = store.assetTransaction { roots(this) }

    private suspend fun roots(db: PooledConnection): List<Root> {
        val includes = db.usePrepared("SELECT rootId, documentId, displayName FROM library_root_include ORDER BY rootId, documentId") {
            buildList { while (it.step()) add(Triple(it.getText(0), it.getText(1), if (it.isNull(2)) null else it.getText(2))) }
        }.groupBy({ it.first }, { it.second to it.third })
        return db.usePrepared("SELECT r.rootId, r.availability, r.availabilityRevision, r.grantUri, r.androidProfile, r.providerAuthority, " +
            "r.treeDocumentId, c.parentRootId FROM library_root r LEFT JOIN library_root_cover c ON c.rootId=r.rootId ORDER BY r.rootId") {
            buildList { while (it.step()) {
                fun text(index: Int) = if (it.isNull(index)) null else it.getText(index)
                add(Root(it.getText(0), it.getText(1), it.getLong(2), text(3), text(4), text(5), text(6), text(7), includes[it.getText(0)].orEmpty()))
            } }
        }
    }

    /** The provider's display name for a folder, else the name its latest scan recorded, else null. */
    suspend fun name(root: Root): String? {
        val grant = root.grant?.let(Uri::parse)
        val tree = root.tree
        if (grant != null && tree != null) provider.displayName(grant, tree)?.let { return it }
        return store.assetTransaction {
            usePrepared("SELECT l.displayName FROM scan_root_label l JOIN scan_generation g ON g.generationId=l.generationId " +
                "WHERE g.rootId=? ORDER BY g.rowid DESC LIMIT 1") { it.bindText(1, root.rootId); if (it.step()) it.getText(0) else null }
        }
    }

    /** The checklist for an available folder: every subfolder the provider lists, ticked when chosen or when none are. */
    suspend fun subfolders(rootId: String): List<LibrarySubfolder>? {
        val root = roots().singleOrNull { it.rootId == rootId && it.availability == AVAILABLE } ?: return null
        val grant = root.grant?.let(Uri::parse) ?: return null
        val listed = provider.subfolders(grant, root.tree ?: return null) ?: return null
        val chosen = root.includes.map { it.first }.toSet()
        return listed.map { (id, name) ->
            val system = PlatformRecognition.folderPlatform(name)?.let { PlatformTable.BY_ID[it]?.displayName }
            LibrarySubfolder(id, name, system, chosen.isEmpty() || id in chosen)
        }.sortedBy { it.name.lowercase() }
    }

    /** True when [outer] provably contains [inner] within its ticked scope; any unknown answer is false. */
    fun contains(outer: Root, inner: Root): Boolean {
        if (outer.rootId == inner.rootId || outer.profile == null || outer.profile != inner.profile ||
            outer.authority == null || outer.authority != inner.authority) return false
        val outerGrant = outer.grant?.let(Uri::parse) ?: return false
        val innerGrant = inner.grant?.let(Uri::parse) ?: return false
        val innerTree = inner.tree ?: return false
        val scopes = outer.includes.map { it.first }.ifEmpty { listOfNotNull(outer.tree) }
        return scopes.any { scope -> provider.contains(outerGrant, scope, innerGrant, innerTree) == true }
    }

    /**
     * Marks each available folder that another available folder provably contains as covered by its outermost
     * container, and returns a formerly covered folder to available once nothing contains it. Returns false when the
     * folders changed while the provider was asked; nothing is applied then.
     */
    /**
     * Marks each available folder whose Android read grant Goldenage no longer holds as permission_lost, so it is
     * listed as unavailable, left out of scans instead of failing every one, and reconnected when it is chosen again
     * (IMP-06.02, INV-06, INV-420). Android can drop a grant without telling the app: it keeps at most 512 per app and
     * drops the oldest first, and a reformatted card is a new volume. Folders on Goldenage's own provider need no grant
     * and are never marked here. A folder that changed meanwhile is left as it is. Returns how many were marked.
     */
    suspend fun markLostAccess(): Int {
        val holds = holdsAccess ?: return 0
        val lost = roots().filter { root ->
            val grant = root.grant?.let(Uri::parse)
            root.availability == AVAILABLE && grant != null && !OwnedGameStorage.isOwn(grant) && !holds(grant)
        }
        var marked = 0
        for (root in lost) {
            val changed = try {
                store.assetTransaction { setAvailability(this, root, PERMISSION_LOST); true }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                false
            }
            if (changed) marked++
        }
        return marked
    }

    /**
     * Sets aside each available folder that cannot be read now as temporary_unavailable (permission_lost on a refusal),
     * and returns to available a temporarily unavailable folder that can be read again, or a permission_lost one whose
     * grant is held again and that can be read (IMP-06.02, INV-428). A removed card or a provider that does not answer
     * keeps its grant, so the grant check alone cannot tell. A folder set aside is not scanned and keeps its games. A
     * folder covered by another is checked too, so one on the same removed card is not scanned on its own when its cover
     * is set aside, and it stays covered while it can be read. A folder changed meanwhile is left as it is. Returns how
     * many folders changed.
     */
    suspend fun markReachability(): Int {
        val check = reachability ?: return 0
        var changed = 0
        for (root in roots()) {
            val grant = root.grant?.let(Uri::parse) ?: continue
            val document = root.tree ?: continue
            val held = OwnedGameStorage.isOwn(grant) || holdsAccess?.invoke(grant) != false
            val asks = root.availability == AVAILABLE || root.availability == LibraryFolderScopeQueries.COVERED ||
                root.availability == TEMPORARY_UNAVAILABLE || (root.availability == PERMISSION_LOST && held)
            if (!asks) continue
            val next = when (check.check(grant, document)) {
                SafRootReachabilityResult.Available -> when {
                    !held -> PERMISSION_LOST
                    root.availability == LibraryFolderScopeQueries.COVERED -> root.availability
                    else -> AVAILABLE
                }
                SafRootReachabilityResult.TemporaryUnavailable ->
                    if (root.availability == PERMISSION_LOST) root.availability else TEMPORARY_UNAVAILABLE
                SafRootReachabilityResult.PermissionLost -> PERMISSION_LOST
            }
            if (next == root.availability) continue
            val written = try {
                store.assetTransaction { setAvailability(this, root, next); true }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                false
            }
            if (written) changed++
        }
        return changed
    }

    suspend fun refreshCoverage(): Boolean {
        markLostAccess()
        markReachability()
        val all = roots()
        val candidates = all.filter { it.availability == AVAILABLE || it.availability == LibraryFolderScopeQueries.COVERED }
        val containers = candidates.associate { inner -> inner.rootId to candidates.filter { outer -> contains(outer, inner) }.map { it.rootId } }
        val desired = candidates.associate { root ->
            root.rootId to containers.getValue(root.rootId).firstOrNull { containers.getValue(it).isEmpty() }
        }
        return store.assetTransaction {
            if (roots(this) != all) return@assetTransaction false
            for (root in candidates) {
                val parent = desired.getValue(root.rootId)
                if (parent != null && root.availability == AVAILABLE) setAvailability(this, root, LibraryFolderScopeQueries.COVERED)
                if (parent == null && root.availability == LibraryFolderScopeQueries.COVERED) setAvailability(this, root, AVAILABLE)
                if (parent != root.parent) {
                    usePrepared("DELETE FROM library_root_cover WHERE rootId=?") { it.bindText(1, root.rootId); it.step() }
                    if (parent != null) usePrepared("INSERT INTO library_root_cover(rootId, parentRootId) VALUES (?,?)") {
                        it.bindText(1, root.rootId); it.bindText(2, parent); it.step()
                    }
                }
            }
            true
        }
    }

    /** The selected folder that already contains a folder about to be added, if one provably does. */
    fun container(candidate: Root, current: List<Root>): Root? =
        current.filter { it.availability == AVAILABLE }.firstOrNull { contains(it, candidate) }

    /** Replaces a folder's ticks; ticking everything stores none (the whole folder). Refuses an empty set. */
    suspend fun setTicks(rootId: String, ticked: List<Pair<String, String?>>, everything: Boolean): Boolean {
        if (ticked.isEmpty()) return false
        val applied = store.assetTransaction {
            val available = usePrepared("SELECT 1 FROM library_root WHERE rootId=? AND availability=?") {
                it.bindText(1, rootId); it.bindText(2, AVAILABLE); it.step()
            }
            if (!available) return@assetTransaction false
            usePrepared("DELETE FROM library_root_include WHERE rootId=?") { it.bindText(1, rootId); it.step() }
            if (!everything) for ((document, name) in ticked) usePrepared("INSERT INTO library_root_include(rootId, documentId, displayName) VALUES (?,?,?)") {
                it.bindText(1, rootId); it.bindText(2, document)
                if (name == null) it.bindNull(3) else it.bindText(3, name.take(ScanRootLabels.MAX_LENGTH)); it.step()
            }
            true
        }
        if (applied) refreshCoverage()
        return applied
    }

    /** Marks a folder removed and returns its grant when no other selected folder still uses it. Files are never touched. */
    suspend fun remove(rootId: String): String? {
        val released = store.assetTransaction {
            val root = roots(this).singleOrNull { it.rootId == rootId && it.availability != LibraryFolderScopeQueries.REMOVED }
                ?: return@assetTransaction null
            setAvailability(this, root, LibraryFolderScopeQueries.REMOVED)
            usePrepared("DELETE FROM library_root_cover WHERE rootId=? OR parentRootId=?") { it.bindText(1, rootId); it.bindText(2, rootId); it.step() }
            val grant = root.grant ?: return@assetTransaction null
            // A covered folder still holds its own grant; only a removed one gives it up.
            val shared = usePrepared("SELECT 1 FROM library_root WHERE grantUri=? AND rootId<>? AND availability<>'${LibraryFolderScopeQueries.REMOVED}'") {
                it.bindText(1, grant); it.bindText(2, rootId); it.step()
            }
            if (shared) null else grant
        }
        refreshCoverage()
        return released
    }

    private suspend fun setAvailability(db: PooledConnection, root: Root, availability: String) {
        db.usePrepared("UPDATE library_root SET availability=?, availabilityRevision=? WHERE rootId=? AND availability=? AND availabilityRevision=?") {
            it.bindText(1, availability); it.bindLong(2, Math.addExact(root.revision, 1)); it.bindText(3, root.rootId)
            it.bindText(4, root.availability); it.bindLong(5, root.revision); it.step()
        }
        check(db.usePrepared("SELECT changes()") { c -> c.step(); c.getLong(0) } == 1L) { "Folder changed while it was being updated" }
    }

    companion object {
        const val AVAILABLE = "available"
        /** The folder's Android read grant is gone; choosing the same folder again reconnects it. */
        const val PERMISSION_LOST = "permission_lost"
        /** The folder cannot be read now (a removed card, a provider not answering); the next scan brings it back. */
        const val TEMPORARY_UNAVAILABLE = "temporary_unavailable"
    }
}
