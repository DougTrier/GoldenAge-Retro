/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.Entity
import androidx.room.PooledConnection
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import android.icu.util.VersionInfo
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale

/**
 * What a published library was built from, apart from folder listings (IMPLEMENTATION-BASELINE-32): the user's own
 * decisions and the shipped rule versions. A rescan may skip rebuilding only when this still matches and every folder
 * listing is identical. Derived rows (proposals, conflicts) are not inputs: identical listings derive them identically.
 */
@Entity(tableName = "library_publication_basis", primaryKeys = ["buildId"])
internal data class PublicationBasisRow(val buildId: String, val basisDigest: String, val basisVersion: Long)

internal object SchemaFortyEightToFortyNine : Migration(48, 49) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_publication_basis (buildId TEXT NOT NULL, basisDigest TEXT NOT NULL, " +
            "basisVersion INTEGER NOT NULL, PRIMARY KEY(buildId))")
    }
}

/** Why the fast path was not taken; the first reason found, as a fixed tag for the debug trace. */
internal enum class FastPathRefusal { NotOwner, Fresh, NoHead, NoBasis, Digest, Evidence, View, FolderSet, Listing, Label }

internal sealed interface FastPathResult {
    data class UpToDate(val gameCount: Long, val unavailableCount: Long, val reviewCount: Long) : FastPathResult
    data class Rebuild(val reason: FastPathRefusal) : FastPathResult
}

internal object PublicationBasis {
    /** 3 distinguishes a complete basis from one with a known pending format read. */
    const val VERSION = 3L
    // Both encode the same digest. A pending basis allows ordinary reuse and refuses shortcut publication.
    internal const val RETRY_VERSION = -VERSION
    /** Code-6 basis version eligible for preparation carry and projection entry reuse on upgrade (GA-FA-06). */
    internal const val LEGACY_REUSE_VERSION = 2L
    private const val PROJECTION_VERSION = 2L
    private val INPUT_TABLES = listOf("manual_mapping", "manual_mapping_revision", "mapping_dispute_ack", "library_root",
        "library_root_include", "library_root_cover")

    /** SHA-256 over the rule versions and every input table's rows, each value length-prefixed, rows in full column order. */
    suspend fun digest(db: PooledConnection, version: Long = VERSION): String {
        val sha = MessageDigest.getInstance("SHA-256")
        fun feed(value: String?) {
            val bytes = (value ?: "\u0000null").toByteArray(Charsets.UTF_8)
            sha.update(ByteBuffer.allocate(4).putInt(bytes.size).array()); sha.update(bytes)
        }
        feed("basis-$version"); feed("registry-${PlatformRegistry.REGISTRY_VERSION}"); feed("rules-${ClassificationRules.RULE_SET_VERSION}")
        feed("projection-$PROJECTION_VERSION"); feed(PlatformTable.ENTRIES.toString())
        // The non-game list decides what is ignored: a new list re-checks every file once, so a BIOS card already in a
        // library leaves it on the next scan (found 2026-09-27: the list's version was not part of the basis).
        feed("nongame-${NonGameFiles.LIST_VERSION}")
        // A folder rule decides a file's system as the table does (INV-811: a .pce in a SuperGrafx folder).
        feed("folder-rules-${PlatformRecognition.FOLDER_RULES_VERSION}")
        // The shipped format readers decide which files are read inside: a reader added or changed re-reads the library
        // once, so files that had no reader before get their evidence (INV-787; found 2026-11-04: the disc reader never
        // reached Doug's unchanged library, since the fast path answered before the evidence pass).
        feed("readers-" + FormatReaders.BY_RULE.values.map { "${it.ruleId}/${it.readerId}/${it.readerVersion}" }.sorted().joinToString(","))
        for (table in INPUT_TABLES) {
            feed("table-$table")
            val columns = db.usePrepared("PRAGMA table_info($table)") { buildList { while (it.step()) add(it.getText(1)) } }
            val ordered = columns.joinToString(",") { "\"$it\"" }
            db.usePrepared("SELECT $ordered FROM $table ORDER BY $ordered") { row ->
                while (row.step()) { feed("row"); for (index in columns.indices) feed(if (row.isNull(index)) null else row.getText(index)) }
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    /** Versions eligible for preparation carry and projection entry reuse (includes code-6 v2 upgrade, GA-FA-06). */
    fun reuseVersion(version: Long): Boolean =
        version == VERSION || version == RETRY_VERSION || version == LEGACY_REUSE_VERSION

    /** Digest version tag corresponding to a reusable stored basis version, or null if not reusable. */
    internal fun digestVersionForReuse(storedVersion: Long): Long? = when (storedVersion) {
        VERSION, RETRY_VERSION -> VERSION
        LEGACY_REUSE_VERSION -> LEGACY_REUSE_VERSION
        else -> null
    }

    /** True when a prior published build's basis matches current inputs for preparation carry / entry reuse (GA-FA-06). */
    suspend fun matchesForReuse(db: PooledConnection, storedDigest: String, storedVersion: Long): Boolean {
        val version = digestVersionForReuse(storedVersion) ?: return false
        return storedDigest == digest(db, version)
    }

    /**
     * Bounds automatic unchanged-listing evidence retries to one follow-up scan per unchanged digest (GA-FA-05):
     * a transient unreadable file retries on the next scan, while a permanently unreadable document does not disable
     * the fast path forever. Any folder listing, file metadata, or rule change still invalidates the fast path.
     */
    internal fun nextBasisVersion(
        priorDigest: String?,
        priorVersion: Long?,
        digest: String,
        needsEvidenceRetry: Boolean,
    ): Long {
        if (!needsEvidenceRetry) return VERSION
        if (priorDigest == digest && priorVersion == RETRY_VERSION) return VERSION
        return RETRY_VERSION
    }

    /** Records the basis for the current head only when it is the build this scan published. */
    suspend fun record(db: PooledConnection, buildId: String, digest: String, needsEvidenceRetry: Boolean): Boolean {
        val head = db.usePrepared("SELECT buildId FROM library_projection_head WHERE sourceKind='local_library'") { if (it.step()) it.getText(0) else null }
        if (head != buildId) return false
        val prior = db.usePrepared("SELECT basisDigest, basisVersion FROM library_publication_basis LIMIT 1") {
            if (it.step()) it.getText(0) to it.getLong(1) else null
        }
        val nextVersion = nextBasisVersion(prior?.first, prior?.second, digest, needsEvidenceRetry)
        db.usePrepared("DELETE FROM library_publication_basis WHERE buildId<>?") { it.bindText(1, buildId); it.step() }
        db.usePrepared("INSERT OR REPLACE INTO library_publication_basis(buildId,basisDigest,basisVersion) VALUES (?,?,?)") {
            it.bindText(1, buildId); it.bindText(2, digest); it.bindLong(3, nextVersion); it.step()
        }
        return true
    }

    /**
     * True only when the published library provably matches this scan's completed folder listings: the same basis, the
     * same view language and sort, the same folders, and identical listings and labels for every folder.
     */
    suspend fun check(db: PooledConnection, actionId: String, localeTag: String = Locale.getDefault().toLanguageTag()): FastPathResult {
        fun rebuild(reason: FastPathRefusal) = FastPathResult.Rebuild(reason)
        if (PreparationCarry.fresh(db, actionId)) return rebuild(FastPathRefusal.Fresh)
        val head = db.usePrepared("SELECT buildId FROM library_projection_head WHERE sourceKind='local_library'") { if (it.step()) it.getText(0) else null }
            ?: return rebuild(FastPathRefusal.NoHead)
        val stored = db.usePrepared("SELECT basisDigest, basisVersion FROM library_publication_basis WHERE buildId=?") {
            it.bindText(1, head); if (it.step()) it.getText(0) to it.getLong(1) else null
        } ?: return rebuild(FastPathRefusal.NoBasis)
        if (stored.second == RETRY_VERSION) return rebuild(FastPathRefusal.Evidence)
        if (stored.second != VERSION || stored.first != digest(db)) return rebuild(FastPathRefusal.Digest)
        // A published file's header evidence from a reader or version this app no longer ships means a reader changed:
        // the full path re-reads those files, so an update's better reader reaches an unchanged library (INV-171, baseline 47).
        val shipped = FormatReaders.BY_RULE.values.map { it.readerId to it.readerVersion }.toSet()
        val held = db.usePrepared("SELECT DISTINCT e.readerId, e.readerVersion FROM library_projection_entry p JOIN source_format_evidence e " +
            "ON e.rootId=p.rootId AND e.documentId=p.documentId WHERE p.buildId=?") {
            it.bindText(1, head); buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
        }
        if (held.any { it !in shipped }) return rebuild(FastPathRefusal.Evidence)
        val view = db.usePrepared("SELECT b.sourceBuildId, b.localeTag, b.sortVersion, b.normalizerVersion, b.phase FROM library_browse_head h " +
            "JOIN library_browse_build b ON b.browseId=h.browseId WHERE h.scopeKind='local_library'") {
            if (it.step()) listOf(it.getText(0), it.getText(1), it.getText(2), it.getLong(3).toString(), it.getText(4)) else null
        }
        if (view != listOf(head, localeTag, "android-icu-${VersionInfo.ICU_VERSION}-tertiary-nfkc1", "1", "published")) return rebuild(FastPathRefusal.View)
        // Every folder in this scan must map to exactly one published folder generation, and the sets must match.
        val scanned = db.usePrepared("SELECT rootId, requestedGenerationId FROM scan_action_root WHERE actionId=? ORDER BY rootId") {
            it.bindText(1, actionId); buildList { while (it.step()) add(it.getText(0) to (if (it.isNull(1)) null else it.getText(1))) }
        }
        val published = db.usePrepared("SELECT rootId, generationId, availability, disposition FROM library_projection_root WHERE buildId=? ORDER BY rootId") {
            it.bindText(1, head); buildList { while (it.step()) add(listOf(it.getText(0), it.getText(1), it.getText(2), it.getText(3))) }
        }
        if (scanned.isEmpty() || scanned.size != published.size || scanned.map { it.first } != published.map { it[0] } ||
            scanned.any { it.second == null } || published.any { it[2] != "available" || it[3] != "replace" }) return rebuild(FastPathRefusal.FolderSet)
        val columns = "documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags"
        for ((index, pair) in scanned.withIndex()) {
            val fresh = requireNotNull(pair.second); val old = published[index][1]
            if (fresh == old) continue
            val differs = db.usePrepared("SELECT (SELECT count(*) FROM scan_observation WHERE generationId=?) <> (SELECT count(*) FROM scan_observation WHERE generationId=?) " +
                "OR EXISTS (SELECT $columns FROM scan_observation WHERE generationId=? EXCEPT SELECT $columns FROM scan_observation WHERE generationId=?) " +
                "OR EXISTS (SELECT $columns FROM scan_observation WHERE generationId=? EXCEPT SELECT $columns FROM scan_observation WHERE generationId=?)") {
                it.bind(fresh, old, fresh, old, old, fresh); it.step(); it.getLong(0) != 0L
            }
            if (differs) return rebuild(FastPathRefusal.Listing)
            val labels = db.usePrepared("SELECT (SELECT displayName FROM scan_root_label WHERE generationId=?) IS (SELECT displayName FROM scan_root_label WHERE generationId=?)") {
                it.bind(fresh, old); it.step(); it.getLong(0) == 1L
            }
            if (!labels) return rebuild(FastPathRefusal.Label)
        }
        // The same count rows the published reader reports, so "up to date" states exactly what "Library updated" would.
        val all = LibraryProjectionCounts.read(db, head, "all") ?: return rebuild(FastPathRefusal.View)
        LibraryProjectionCounts.read(db, head, "review") ?: return rebuild(FastPathRefusal.View)
        return FastPathResult.UpToDate(all.entryCount, all.unavailableCount, LibraryProjectionCounts.needsReview(db, head))
    }

    private fun SQLiteStatement.bind(vararg values: String) = values.forEachIndexed { index, value -> bindText(index + 1, value) }
}

/** Store-bound access for the scan controller; every call checks it still owns the current store generation. */
internal class PublicationBasisStore private constructor(private val store: DurableStore, private val owner: java.util.UUID) {
    private fun owns(meta: StoreMeta) = meta.generation == owner.toString()

    suspend fun check(actionId: java.util.UUID): FastPathResult = store.assetTransaction { meta ->
        if (!owns(meta)) FastPathResult.Rebuild(FastPathRefusal.NotOwner) else PublicationBasis.check(this, actionId.toString())
    }

    suspend fun digest(): String? = store.assetTransaction { meta -> if (owns(meta)) PublicationBasis.digest(this) else null }

    /**
     * Records the basis for the build this action just published, only if the inputs are still exactly those read when
     * its preparation began ([before]); otherwise nothing is recorded and the next rescan rebuilds.
     */
    suspend fun record(actionId: java.util.UUID, before: String, needsEvidenceRetry: Boolean): Boolean = store.assetTransaction { meta ->
        if (!owns(meta) || PublicationBasis.digest(this) != before) return@assetTransaction false
        val built = usePrepared("SELECT h.buildId FROM library_projection_head h JOIN library_projection_build b ON b.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library' AND b.actionId=? AND b.phase='published'") {
            it.bindText(1, actionId.toString()); if (it.step()) it.getText(0) else null
        } ?: return@assetTransaction false
        PublicationBasis.record(this, built, before, needsEvidenceRetry)
    }

    companion object {
        suspend fun forStore(store: DurableStore) = PublicationBasisStore(store, store.snapshot().generation)
    }
}
