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
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.os.UserManager
import android.provider.DocumentsContract
import androidx.room.PooledConnection
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Durable, non-path status for the foreground Library's selected game folders. */
sealed interface LibraryFolderReadiness {
    /** Saved folder state could not be read; neither an empty library nor lost grants is inferred. */
    data object Unavailable : LibraryFolderReadiness

    /** No game folder has been retained. */
    data object NoFolders : LibraryFolderReadiness

    /** At least one retained root currently has exact persisted read access. */
    data class Ready(val availableRoots: Int) : LibraryFolderReadiness {
        init { require(availableRoots > 0) }
    }

    /** Retained roots exist, but one or more cannot currently be used. */
    data class PartiallyUnavailable(val availableRoots: Int, val totalRoots: Int) : LibraryFolderReadiness {
        init { require(availableRoots in 0 until totalRoots) }
    }
}

/** Outcome of one explicit Android tree-picker result; it carries no URI or filesystem path. */
sealed interface LibraryFolderSelectionResult {
    /** The system picker was dismissed or produced no tree. */
    data object Cancelled : LibraryFolderSelectionResult

    /** Android did not provide the required persistable read grant. */
    data object GrantRejected : LibraryFolderSelectionResult

    /** The picker returned an emulator's core or controller configuration tree. */
    data object EmulatorData : LibraryFolderSelectionResult

    /** The grant could not be represented durably and any new grant was released. */
    data object NotRetained : LibraryFolderSelectionResult

    /** An exact root is now durable and available; no scan has been requested or started. */
    data class Ready(val reconnected: Boolean) : LibraryFolderSelectionResult

    /** The picked folder already lies inside a selected folder; nothing was added (baseline 34). */
    data class AlreadyIncluded(val parentName: String?) : LibraryFolderSelectionResult

    /** The same folder is already in the list and available: nothing changed (found on the Odin, 2026-09-27). */
    data class AlreadyAdded(val name: String?) : LibraryFolderSelectionResult
}

/** One selected folder. [location] is display-only; only [id] selects durable operations, never the label or URI. */
data class LibraryFolder(val id: String, val name: String?, val state: LibraryFolderState, val chosenFolders: Int,
    val location: String? = null)

/** Where one selected Library folder stands. */
sealed interface LibraryFolderState {
    /** Scanned; [LibraryFolder.chosenFolders] is 0 for the whole folder, else the number of ticked subfolders. */
    data object Active : LibraryFolderState
    /** Proven inside another selected folder and scanned through it. */
    data class Included(val parentName: String?) : LibraryFolderState
    /** The saved grant cannot be used right now. */
    data object Unavailable : LibraryFolderState
}

/** One subfolder in the checklist, with the system its name is recognised as, if any. */
data class LibrarySubfolder(val id: String, val name: String, val systemName: String?, val ticked: Boolean)

/**
 * Public foreground boundary for choosing an initial game-folder root. It intentionally exposes
 * a picker intent, opaque outcomes, durable availability and display-only saved locations. It does not open a document,
 * enumerate a provider, dispatch a scan, or retain a scanner continuation.
 */
class LibraryFolderSelection private constructor(
    private val grants: LibraryFolderGrants,
    private val roots: LibraryFolderRoots,
    private val currentProfile: () -> String,
    private val scopes: LibraryFolderScopes? = null,
    private val otherReadOwner: (Uri) -> Boolean = { false },
) {
    /** Creates the system-owned read-only tree-picker request. */
    fun requestIntent(): Intent = SafTreeGrantRequest.requestIntent()

    /** Reads durable root availability only; it does not probe or enumerate a provider. */
    suspend fun readiness(): LibraryFolderReadiness = try {
        roots.readiness()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        LibraryFolderReadiness.Unavailable
    }

    /**
     * Accepts exactly one system picker result. A cancelled, denied, malformed, or unretainable
     * selection creates no root and never starts a scan.
     */
    suspend fun accept(result: Intent?): LibraryFolderSelectionResult = withContext(Dispatchers.IO) {
        edits.withLock { admit(result) }
    }

    private suspend fun admit(result: Intent?): LibraryFolderSelectionResult {
        val grant = SafTreeGrantRequest.resultFrom(result) ?: return LibraryFolderSelectionResult.Cancelled
        val candidate = candidate(grant.uri) ?: return LibraryFolderSelectionResult.GrantRejected
        if (EmulatorDataTrees.contains(grant.uri)) return LibraryFolderSelectionResult.EmulatorData
        val alreadyPersisted = TreeGrantChanges.change(grant.uri) {
            val held = grants.hasPersistedRead(grant.uri)
            if (grants.takePersistedRead(grant.uri, grant.activityResultFlags)) held else null
        } ?: return LibraryFolderSelectionResult.GrantRejected
        // Choosing a folder that is already in the list, and available, changes nothing; say so rather than "ready".
        val same = try { scopes?.let { s ->
            s.roots().firstOrNull { it.availability == LibraryFolderScopes.AVAILABLE && it.profile == candidate.androidProfile &&
                it.authority == candidate.providerAuthority && it.tree == candidate.treeDocumentId }?.let { s.name(it) ?: "" }
        } } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        // Listed and available, but Goldenage no longer held its grant: this pick restored access, so it was
        // reconnected, not unchanged (found 2026-10-10; INV-420).
        if (same != null) return if (alreadyPersisted) LibraryFolderSelectionResult.AlreadyAdded(same.ifEmpty { null })
            else LibraryFolderSelectionResult.Ready(reconnected = true)
        // A folder already inside a selected one adds nothing but a second view of the same games (baseline 34).
        val container = try { scopes?.let { s ->
            val current = s.roots()
            val repick = current.any { it.profile == candidate.androidProfile && it.authority == candidate.providerAuthority &&
                it.tree == candidate.treeDocumentId }
            if (repick) null else s.container(LibraryFolderScopes.Root("", "candidate", 0, candidate.grantUri, candidate.androidProfile,
                candidate.providerAuthority, candidate.treeDocumentId, null, emptyList()), current)?.let { it to s }
        } } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        if (container != null) {
            if (!alreadyPersisted) releaseLibraryRead(grant.uri)
            return LibraryFolderSelectionResult.AlreadyIncluded(container.second.name(container.first))
        }
        val registered = try {
            roots.register(candidate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (registered == null) {
            if (!alreadyPersisted) releaseLibraryRead(grant.uri)
            return LibraryFolderSelectionResult.NotRetained
        }
        refresh()
        return LibraryFolderSelectionResult.Ready(registered.reconnected)
    }

    /** Re-proves which selected folders lie inside others. Provider answers that are not a clear yes change nothing. */
    suspend fun refresh(): Boolean = guarded(false) { scopes?.refreshCoverage() ?: true }

    /** The selected folders, in a stable order; removed folders are not listed. */
    suspend fun folders(): List<LibraryFolder> = foldersStrict().orEmpty()

    /**
     * Authoritative folder list for ownership checks (INV-FA-07): returns null whenever the database or provider cannot
     * be read cleanly, so callers never mistake a storage read failure for zero game-folder owners.
     */
    suspend fun foldersStrict(): List<LibraryFolder>? = guarded(null) {
        val s = scopes ?: return@guarded null
        val all = s.roots()
        all.filter { it.availability != LibraryFolderScopeQueries.REMOVED }.map { root ->
            val state = when (root.availability) {
                LibraryFolderScopes.AVAILABLE -> LibraryFolderState.Active
                LibraryFolderScopeQueries.COVERED -> LibraryFolderState.Included(all.singleOrNull { it.rootId == root.parent }?.let { s.name(it) })
                else -> LibraryFolderState.Unavailable
            }
            LibraryFolder(root.rootId, s.name(root), state, root.includes.size, root.grant)
        }
    }

    /** The folder's subfolders with their ticks, or null when the provider could not list them. */
    suspend fun subfolders(folderId: String): List<LibrarySubfolder>? = guarded(null) { scopes?.subfolders(folderId) }

    /** Ticks or unticks one subfolder; the last ticked subfolder cannot be unticked (remove the folder instead). */
    suspend fun setTicked(folderId: String, subfolderId: String, ticked: Boolean): Boolean = guarded(false) {
        val s = scopes ?: return@guarded false
        val listed = s.subfolders(folderId) ?: return@guarded false
        if (listed.none { it.id == subfolderId }) return@guarded false
        val next = listed.filter { if (it.id == subfolderId) ticked else it.ticked }
        s.setTicks(folderId, next.map { it.id to it.name }, next.size == listed.size)
    }

    /** Scans the whole folder again. */
    suspend fun selectAll(folderId: String): Boolean = guarded(false) {
        val s = scopes ?: return@guarded false
        val listed = s.subfolders(folderId) ?: return@guarded false
        s.setTicks(folderId, listed.map { it.id to it.name }, true)
    }

    /** Stops using a folder. No file is touched; its games leave the shown library at once and return when it is added again (INV-181). */
    suspend fun remove(folderId: String): Boolean = withContext(Dispatchers.IO) {
        edits.withLock { removeRoot(folderId) }
    }

    private suspend fun removeRoot(folderId: String): Boolean = guarded(false) {
        val s = scopes ?: return@guarded false
        val listed = s.roots().any { it.rootId == folderId && it.availability != LibraryFolderScopeQueries.REMOVED }
        if (!listed) return@guarded false
        s.remove(folderId)?.let { grant -> releaseLibraryRead(Uri.parse(grant)) }
        true
    }

    // Android shares each exact URI grant across features. Legacy core grants can be read-only.
    // A writable tree (for example a PSP memory stick) also has another owner since we only take read.
    private fun releaseLibraryRead(uri: Uri) {
        if (EmulatorDataTrees.contains(uri) || OwnedGameStorage.isOwn(uri)) return
        TreeGrantChanges.change(uri) {
            if (!grants.hasPersistedWrite(uri) && !otherReadOwner(uri)) grants.releasePersistedRead(uri)
        }
    }

    private suspend fun <T> guarded(fallback: T, block: suspend () -> T): T = try { block() }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { fallback }

    private fun candidate(uri: Uri): LibraryFolderCandidate? = try {
        val authority = uri.authority ?: return null
        val treeDocumentId = DocumentsContract.getTreeDocumentId(uri)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || treeDocumentId.isBlank() ||
            treeDocumentId.length > MAX_DOCUMENT_ID_LENGTH) return null
        LibraryFolderCandidate(uri.toString(), currentProfile(), authority, treeDocumentId)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    companion object {
        // A failed registration or a removal must finish releasing before a new admission can reuse that grant.
        private val edits = Mutex()
        private const val STORE_NAME = "goldenage-retro.db"
        private const val MAX_DOCUMENT_ID_LENGTH = 4_096

        /** Opens the app-private root-selection boundary for the current Android user profile. */
        fun open(context: Context, otherReadOwner: (Uri) -> Boolean = { false }): LibraryFolderSelection {
            return open(context, DurableStore.open(context.applicationContext, STORE_NAME), otherReadOwner)
        }

        /** Shares the caller-owned store, including isolated regression stores; does not assume a SAF grant. */
        internal fun open(context: Context, store: DurableStore,
            otherReadOwner: (Uri) -> Boolean = { false }): LibraryFolderSelection {
            val appContext = context.applicationContext
            return LibraryFolderSelection(
                AndroidLibraryFolderGrants(appContext.contentResolver),
                StoreLibraryFolderRoots(store),
                { currentProfile(appContext) },
                LibraryFolderScopes(store, AndroidLibraryFolderProvider(appContext.contentResolver)) {
                    rootReadAccess(appContext.contentResolver, it)
                },
                otherReadOwner,
            )
        }

        internal fun currentProfile(context: Context): String {
            val users = context.getSystemService(UserManager::class.java) ?: error("UserManager unavailable")
            val serial = users.getSerialNumberForUser(Process.myUserHandle())
            check(serial >= 0) { "Current Android user profile is unavailable" }
            return "android-user-$serial"
        }

        internal fun forTesting(grants: LibraryFolderGrants, roots: LibraryFolderRoots,
            scopes: LibraryFolderScopes? = null, otherReadOwner: (Uri) -> Boolean = { false },
            currentProfile: () -> String): LibraryFolderSelection =
            LibraryFolderSelection(grants, roots, currentProfile, scopes, otherReadOwner)
    }
}

/**
 * Android combines all features' permissions for an exact tree. Serialize the grant and its ownership
 * record with any competing cleanup. Use only on IO, outside provider walks and database transactions.
 */
object TreeGrantChanges {
    private val locks = Array(32) { Any() }

    fun <T> change(tree: Uri, block: () -> T): T =
        synchronized(locks[tree.hashCode() and (locks.size - 1)], block)
}

/** Reject only known provider document IDs. A game folder named "cores" elsewhere is valid. */
object EmulatorDataTrees {
    private val retroData = Regex(
        """/(?:data/data|data/user/[0-9]+|mnt/expand/[^/]+/user/[0-9]+)/""" +
            """com\.retroarch\.(?:aarch64|ra32)(?:/(?:cores|autoconfig)(?:/.*)?)?""",
    )

    /** Whether the selected tree is reserved for emulator configuration or core verification. */
    fun contains(uri: Uri): Boolean {
        val tree = uri.pathSegments.getOrNull(1)?.trimEnd('/') ?: return false
        return when (uri.authority?.substringAfterLast('@')) {
            "com.retroarch.aarch64.documents", "com.retroarch.ra32.documents" -> retroData.matches(tree)
            "org.dolphinemu.dolphinemu.user", "info.cemu.cemu.provider" -> tree == "root"
            else -> false
        }
    }
}

/** Testable grant lifecycle; the production implementation is read-only and releases failed saves. */
internal interface LibraryFolderGrants {
    fun hasPersistedRead(uri: Uri): Boolean
    fun hasPersistedWrite(uri: Uri): Boolean = false
    fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean
    fun releasePersistedRead(uri: Uri)
}

private class AndroidLibraryFolderGrants(private val resolver: ContentResolver) : LibraryFolderGrants {
    private val grants = AndroidPersistedSafGrants(resolver)

    override fun hasPersistedRead(uri: Uri): Boolean = grants.hasPersistedRead(uri)

    override fun hasPersistedWrite(uri: Uri): Boolean = try {
        resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        true // Keep the grant if Android cannot establish exclusive read ownership.
    }

    override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean =
        grants.takePersistedRead(uri, activityResultFlags)

    override fun releasePersistedRead(uri: Uri) {
        if (OwnedGameStorage.isOwn(uri)) return // Own-UID access is not an Android persisted grant to release.
        try {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // A lost or already-released grant has no durable root and no scan authority.
        }
    }
}

/** Exact app-private identity for one selected tree; it is never a display label or a path. */
internal data class LibraryFolderCandidate(val grantUri: String, val androidProfile: String,
    val providerAuthority: String, val treeDocumentId: String) {
    init {
        require(grantUri.isNotBlank() && grantUri.length <= MAX_URI_LENGTH)
        require(androidProfile.isNotBlank() && androidProfile.length <= MAX_PROFILE_LENGTH)
        require(providerAuthority.isNotBlank() && providerAuthority.length <= MAX_AUTHORITY_LENGTH)
        require(treeDocumentId.isNotBlank() && treeDocumentId.length <= MAX_DOCUMENT_ID_LENGTH)
    }

    private companion object {
        const val MAX_URI_LENGTH = 16_384
        const val MAX_PROFILE_LENGTH = 256
        const val MAX_AUTHORITY_LENGTH = 512
        const val MAX_DOCUMENT_ID_LENGTH = 4_096
    }
}

/** Successful root registration state, deliberately without a root ID or URI for UI consumers. */
internal data class LibraryFolderRegistration(val reconnected: Boolean)

/** Exact non-path root tuple needed only to create a durable scan-generation request. */
internal data class LibraryScanRoot(val rootId: String, val availabilityRevision: Long,
    val treeDocumentId: String) {
    init {
        require(rootId.isNotBlank() && rootId.length <= MAX_ROOT_ID_LENGTH)
        require(availabilityRevision >= 0)
        require(treeDocumentId.isNotBlank() && treeDocumentId.length <= MAX_DOCUMENT_ID_LENGTH)
    }

    private companion object {
        const val MAX_ROOT_ID_LENGTH = 256
        const val MAX_DOCUMENT_ID_LENGTH = 4_096
    }
}

/** One bounded durable page of roots chosen by the user; it exposes neither a URI nor a path. */
internal data class LibraryScanRootPage(val roots: List<LibraryScanRoot>, val hasMore: Boolean) {
    init { require(roots.size <= MAX_ROOTS_PER_PAGE) }

    private companion object { const val MAX_ROOTS_PER_PAGE = 128 }
}

/** Internal durable root boundary; it has no reader, scheduler, scanner, or retry authority. */
internal interface LibraryFolderRoots {
    suspend fun readiness(): LibraryFolderReadiness
    suspend fun register(candidate: LibraryFolderCandidate): LibraryFolderRegistration?
    suspend fun availableScanRoots(afterRootId: String?): LibraryScanRootPage
}

/** One-store transactional root registry. Tuple comparisons are exact and never path-like. */
internal class StoreLibraryFolderRoots(private val store: DurableStore) : LibraryFolderRoots {
    override suspend fun readiness(): LibraryFolderReadiness = store.assetTransaction { readiness(this) }

    /** Bounded scheduler-compatible root page, without a grant URI or filesystem path. */
    override suspend fun availableScanRoots(afterRootId: String?): LibraryScanRootPage = store.assetTransaction {
        val rows = usePrepared("SELECT rootId, availabilityRevision, treeDocumentId FROM library_root " +
            "WHERE availability = ? AND (? IS NULL OR rootId > ?) ORDER BY rootId LIMIT ?") {
            it.bindText(1, AVAILABLE)
            if (afterRootId == null) {
                it.bindNull(2)
                it.bindNull(3)
            } else {
                it.bindText(2, afterRootId)
                it.bindText(3, afterRootId)
            }
            it.bindLong(4, (MAX_SCAN_ROOTS + 1).toLong())
            buildList {
                while (it.step()) add(LibraryScanRoot(it.getText(0), it.getLong(1), it.getText(2)))
            }
        }
        LibraryScanRootPage(rows.take(MAX_SCAN_ROOTS), rows.size > MAX_SCAN_ROOTS)
    }

    override suspend fun register(candidate: LibraryFolderCandidate): LibraryFolderRegistration? =
        store.assetTransaction {
            when (val match = exactMatch(this, candidate)) {
                ExactMatch.None -> {
                    insert(candidate)
                    LibraryFolderRegistration(reconnected = false)
                }
                is ExactMatch.One -> when (match.root.availability) {
                    AVAILABLE -> LibraryFolderRegistration(reconnected = false)
                    else -> if (reconnect(match.root, candidate)) {
                        LibraryFolderRegistration(reconnected = true)
                    } else null
                }
                ExactMatch.Ambiguous -> null
            }
        }

    private suspend fun exactMatch(connection: PooledConnection, candidate: LibraryFolderCandidate): ExactMatch {
        val roots = connection.usePrepared("SELECT rootId, availability, availabilityRevision FROM library_root " +
            "WHERE androidProfile = ? AND providerAuthority = ? AND treeDocumentId = ? LIMIT 2") {
            it.bindText(1, candidate.androidProfile)
            it.bindText(2, candidate.providerAuthority)
            it.bindText(3, candidate.treeDocumentId)
            buildList {
                while (it.step()) add(ExistingRoot(it.getText(0), it.getText(1), it.getLong(2)))
            }
        }
        return when (roots.size) {
            0 -> ExactMatch.None
            1 -> ExactMatch.One(roots.single())
            else -> ExactMatch.Ambiguous
        }
    }

    private suspend fun PooledConnection.insert(candidate: LibraryFolderCandidate) {
        usePrepared("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, " +
            "androidProfile, providerAuthority, treeDocumentId) VALUES (?, NULL, ?, ?, ?, ?, ?, ?)") {
            it.bindText(1, UUID.randomUUID().toString())
            it.bindText(2, candidate.grantUri)
            it.bindText(3, AVAILABLE)
            it.bindLong(4, INITIAL_AVAILABILITY_REVISION)
            it.bindText(5, candidate.androidProfile)
            it.bindText(6, candidate.providerAuthority)
            it.bindText(7, candidate.treeDocumentId)
            it.step()
        }
    }

    private suspend fun PooledConnection.reconnect(existing: ExistingRoot, candidate: LibraryFolderCandidate): Boolean {
        val revision = Math.addExact(existing.availabilityRevision, 1)
        usePrepared("UPDATE library_root SET grantUri = ?, availability = ?, availabilityRevision = ? " +
            "WHERE rootId = ? AND availability = ? AND availabilityRevision = ? AND androidProfile = ? " +
            "AND providerAuthority = ? AND treeDocumentId = ?") {
            it.bindText(1, candidate.grantUri)
            it.bindText(2, AVAILABLE)
            it.bindLong(3, revision)
            it.bindText(4, existing.rootId)
            it.bindText(5, existing.availability)
            it.bindLong(6, existing.availabilityRevision)
            it.bindText(7, candidate.androidProfile)
            it.bindText(8, candidate.providerAuthority)
            it.bindText(9, candidate.treeDocumentId)
            it.step()
        }
        return usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) == 1L }
    }

    private suspend fun readiness(connection: PooledConnection): LibraryFolderReadiness {
        val counts = connection.usePrepared("SELECT COUNT(*), SUM(CASE WHEN availability = ? THEN 1 ELSE 0 END) " +
            "FROM library_root WHERE ${LibraryFolderScopeQueries.NOT_MEMBER}") {
            it.bindText(1, AVAILABLE)
            check(it.step())
            RootCounts(it.getLong(0).toInt(), if (it.isNull(1)) 0 else it.getLong(1).toInt())
        }
        return when {
            counts.total == 0 -> LibraryFolderReadiness.NoFolders
            counts.available == counts.total -> LibraryFolderReadiness.Ready(counts.available)
            else -> LibraryFolderReadiness.PartiallyUnavailable(counts.available, counts.total)
        }
    }

    private sealed interface ExactMatch {
        data object None : ExactMatch
        data class One(val root: ExistingRoot) : ExactMatch
        data object Ambiguous : ExactMatch
    }

    private data class ExistingRoot(val rootId: String, val availability: String, val availabilityRevision: Long)
    private data class RootCounts(val total: Int, val available: Int)

    private companion object {
        const val AVAILABLE = "available"
        const val INITIAL_AVAILABILITY_REVISION = 1L
        // The existing durable admission queue independently enforces the same finite bound.
        const val MAX_SCAN_ROOTS = 128
    }
}
