/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.content.Context
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Diagnostic summary produced by SQLite PRAGMA and query-plan checks on the historical archive. */
internal data class HistoricalArchiveDiagnostics(
    val schemaVersion: Int,
    val integrityCheck: String,
    val quickCheck: String,
    val foreignKeyErrors: Int,
    val dec1989QueryPlan: List<String>,
    val totalReleases: Long,
    val totalEvidence: Long,
    val totalConflicts: Long,
)

/**
 * Read-only, SHA-256-verified SQLite historical archive reader (`INV-934`, `INV-937`, `INV-938`).
 *
 * Unpacks the bundled `assets/time-machine/historical_archive.db` atomically into app-private
 * storage (`filesDir/time_machine_historical_archive.db`) only when absent or when the manifest
 * SHA-256 changes. Keeps historical source data completely separate from the authoritative user
 * library Room database and never writes to user-owned files or settings.
 */
internal class HistoricalArchiveStore internal constructor(
    private val dbFileProvider: () -> File?,
    private val driver: SQLiteDriver = BundledSQLiteDriver(),
) {
    constructor(context: Context) : this(
        dbFileProvider = { ensureInstalledArchive(context.applicationContext) },
    )

    companion object {
        private const val ASSET_DB = "time-machine/historical_archive.db"
        private const val ASSET_MANIFEST = "time-machine/historical_archive_manifest.json"
        private const val INSTALLED_DB_NAME = "time_machine_historical_archive.db"
        private const val INSTALLED_SHA_NAME = "time_machine_historical_archive.sha256"
        const val EXPECTED_SCHEMA_VERSION = 1
        private val installLock = Any()
        @Volatile private var cachedInstalledFile: File? = null
        @Volatile private var cachedManifestSha: String? = null

        /** Opens an already-present local SQLite archive file (used by tests and off-device verification). */
        fun openFile(file: File, driver: SQLiteDriver = BundledSQLiteDriver()): HistoricalArchiveStore =
            HistoricalArchiveStore({ file.takeIf { it.isFile } }, driver)

        /**
         * Atomically unpacks and verifies [ASSET_DB] against [ASSET_MANIFEST]'s SHA-256 and SQLite
         * schema/quick_check before replacing any prior qualified archive (`INV-938`).
         */
        internal fun ensureInstalledArchive(appContext: Context): File? {
            val fast = cachedInstalledFile
            if (fast != null && fast.isFile) return fast
            return synchronized(installLock) {
                val rechecked = cachedInstalledFile
                if (rechecked != null && rechecked.isFile) return@synchronized rechecked
                val baseDir = runCatching { appContext.filesDir.canonicalFile }.getOrElse { appContext.filesDir }
                val target = File(baseDir, INSTALLED_DB_NAME)
                val shaFile = File(baseDir, INSTALLED_SHA_NAME)
                val manifestSha = cachedManifestSha ?: readExpectedManifestSha256(appContext)?.also {
                    cachedManifestSha = it
                } ?: return@synchronized target.takeIf { it.isFile }
                val currentSha = runCatching { shaFile.takeIf { it.isFile }?.readText()?.trim() }.getOrNull()
                if (target.isFile && currentSha == manifestSha) {
                    cachedInstalledFile = target
                    return@synchronized target
                }
                val tmp = File(baseDir, "$INSTALLED_DB_NAME.tmp")
                try {
                    val installed = installAtomically(
                        sourceStream = { appContext.assets.open(ASSET_DB) },
                        expectedSha256 = manifestSha,
                        target = target,
                        tmp = tmp,
                        shaFile = shaFile,
                        driver = BundledSQLiteDriver(),
                    )
                    val out = if (installed) target else target.takeIf { it.isFile }
                    if (installed) cachedInstalledFile = target
                    out
                } catch (_: Exception) {
                    runCatching { tmp.delete() }
                    target.takeIf { it.isFile }
                }
            }
        }

        /**
         * Pure atomic installer testable with corrupted streams, invalid checksums, or incompatible schemas:
         * never overwrites [target] unless SHA-256, schema version, and `PRAGMA quick_check` all pass (`INV-938`).
         */
        internal fun installAtomically(
            sourceStream: () -> InputStream,
            expectedSha256: String,
            target: File,
            tmp: File,
            shaFile: File,
            driver: SQLiteDriver = BundledSQLiteDriver(),
        ): Boolean {
            runCatching { java.nio.file.Files.deleteIfExists(tmp.toPath()) }
            val digest = MessageDigest.getInstance("SHA-256")
            sourceStream().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(65_536)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                    out.flush()
                    runCatching { out.fd.sync() }
                }
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(expectedSha256.trim(), ignoreCase = true)) {
                runCatching { tmp.delete() }
                return false
            }
            val validSqlite = runCatching {
                val conn = openReadOnlyConnection(driver, tmp)
                try {
                    val userVer = conn.prepare("PRAGMA user_version").use { s ->
                        if (s.step()) s.getLong(0).toInt() else -1
                    }
                    val qc = conn.prepare("PRAGMA quick_check").use { s ->
                        if (s.step()) s.getText(0) else "fail"
                    }
                    userVer == EXPECTED_SCHEMA_VERSION && qc.equals("ok", ignoreCase = true)
                } finally {
                    conn.close()
                }
            }.getOrDefault(false)
            if (!validSqlite) {
                runCatching { tmp.delete() }
                return false
            }
            if (!tmp.renameTo(target)) {
                // On Windows/filesystems where renameTo does not replace an existing destination, swap safely.
                val backup = File(target.parentFile, "${target.name}.bak")
                if (backup.exists()) runCatching { backup.delete() }
                val hadTarget = target.exists()
                if (hadTarget && !target.renameTo(backup)) {
                    runCatching { tmp.delete() }
                    return false
                }
                if (!tmp.renameTo(target)) {
                    if (hadTarget) runCatching { backup.renameTo(target) }
                    runCatching { tmp.delete() }
                    return false
                }
                if (hadTarget) runCatching { backup.delete() }
            }
            runCatching { shaFile.writeText(actualSha) }
            return true
        }

        private fun readExpectedManifestSha256(appContext: Context): String? = runCatching {
            appContext.assets.open(ASSET_MANIFEST).bufferedReader(Charsets.UTF_8).use { reader ->
                JSONObject(reader.readText()).optString("database_sha256").takeIf { it.length == 64 }
            }
        }.getOrNull()

        private fun openReadOnlyConnection(driver: SQLiteDriver, file: File): SQLiteConnection =
            if (driver is BundledSQLiteDriver) {
                driver.open(file.absolutePath, SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW)
            } else {
                driver.open(file.absolutePath)
            }
    }

    /**
     * Indexed game release query by year (or decade), optional month, and optional platform filter.
     * Enforces `INV-924`/`INV-925`: on month queries, returns exact-month rows first followed by
     * clearly flagged year-only rows, strictly excluding known releases from other months.
     */
    fun queryGames(
        year: Int,
        month: Int?,
        decadeOnly: Boolean,
        platformFilter: String?,
        limit: Int = 250,
    ): List<HistoricalArchiveRecord> = queryCategory(
        category = HistoricalCategory.GAME,
        year = year,
        month = month,
        decadeOnly = decadeOnly,
        platformFilter = platformFilter,
        limit = limit,
    )

    /** Local music evidence only. Never resolve a song by title alone or send the listening history online. */
    fun artistReleases(artist: String): List<HistoricalArchiveRecord> {
        if (artist.isBlank() || artist.length > 256) return emptyList()
        return withReadOnly { db ->
            val sql = "$SELECT_RECORD_COLS WHERE r.category = 'MUSIC' AND e.maker_or_artist = ? COLLATE NOCASE " +
                "AND r.event_type = 'ORIGINAL_RELEASE' AND r.conflict_status = 'NONE' " +
                "AND r.verification_status NOT IN ('UNVERIFIED','REJECTED') ORDER BY r.year, r.release_id LIMIT 129"
            db.prepare(sql).use { stmt ->
                stmt.bindText(1, artist)
                val rows = mutableListOf<HistoricalArchiveRecord>()
                while (stmt.step()) rows.add(readArchiveRecord(stmt))
                if (rows.size > 128) emptyList() else rows
            }
        }.orEmpty()
    }

    /** Indexed query for any historical category (`GAME`, `HARDWARE`, `MUSIC`, `FILM_TV`, `PRINT`, `VIDEO_REF`). */
    fun queryCategory(
        category: HistoricalCategory,
        year: Int,
        month: Int?,
        decadeOnly: Boolean,
        platformFilter: String? = null,
        limit: Int = 120,
    ): List<HistoricalArchiveRecord> = withReadOnly { db ->
        queryCategoryOnConn(db, category, year, month, decadeOnly, platformFilter, limit)
    }.orEmpty()

    /** Loads all supplementary newspaper categories over a single read-only SQLite connection (P3-1). */
    fun queryEraBundle(year: Int, arrivedMonth: Int?): HistoricalEraBundle = withReadOnly { db ->
        HistoricalEraBundle(
            hardware = queryCategoryOnConn(db, HistoricalCategory.HARDWARE, year, arrivedMonth, false, null, 16),
            music = queryCategoryOnConn(db, HistoricalCategory.MUSIC, year, arrivedMonth, false, null, 32),
            films = queryCategoryOnConn(db, HistoricalCategory.FILM_TV, year, arrivedMonth, false, null, 32),
            prints = queryCategoryOnConn(db, HistoricalCategory.PRINT, year, arrivedMonth, false, null, 24),
            mediaRefs = queryCategoryOnConn(db, HistoricalCategory.VIDEO_REF, year, arrivedMonth, false, null, 12),
        )
    } ?: HistoricalEraBundle.EMPTY

    /** Bounded page of historical games paired with the exact total matching release count (CFC-007). */
    data class ArchiveGamesPage(
        val records: List<HistoricalArchiveRecord>,
        val totalCount: Int,
    )

    fun queryGamesPage(
        year: Int,
        month: Int?,
        decadeOnly: Boolean,
        platformFilter: String?,
        limit: Int = 220,
    ): ArchiveGamesPage = withReadOnly { db ->
        val records = queryCategoryOnConn(
            db, HistoricalCategory.GAME, year, month, decadeOnly, platformFilter, limit,
        )
        val totalCount = countCategoryOnConn(
            db, HistoricalCategory.GAME, year, month, decadeOnly, platformFilter,
        )
        ArchiveGamesPage(records = records, totalCount = maxOf(totalCount, records.size))
    } ?: ArchiveGamesPage(emptyList(), 0)

    /**
     * Queries all distinct verified regions recorded in the archive for the given [entityIds]
     * using `idx_rel_entity` (CFC-002: makes regional ownership ambiguity independent of query window).
     */
    fun queryEntityRegions(entityIds: Set<Long>): Map<Long, Set<String>> {
        if (entityIds.isEmpty()) return emptyMap()
        return withReadOnly { db ->
            val out = HashMap<Long, MutableSet<String>>(entityIds.size)
            for (chunk in entityIds.chunked(200)) {
                val placeholders = chunk.joinToString(",") { "?" }
                val sql = "SELECT DISTINCT entity_id, region FROM historical_releases " +
                    "WHERE entity_id IN ($placeholders) " +
                    "AND verification_status NOT IN ('UNVERIFIED','REJECTED')"
                db.prepare(sql).use { stmt ->
                    chunk.forEachIndexed { i, id -> stmt.bindLong(i + 1, id) }
                    while (stmt.step()) {
                        out.getOrPut(stmt.getLong(0)) { mutableSetOf() }.add(stmt.getText(1))
                    }
                }
            }
            out
        }.orEmpty()
    }

    private fun countCategoryOnConn(
        db: SQLiteConnection,
        category: HistoricalCategory,
        year: Int,
        month: Int?,
        decadeOnly: Boolean,
        platformFilter: String?,
    ): Int {
        val minY = if (decadeOnly) (year / 10) * 10 else year
        val maxY = if (decadeOnly) minY + 9 else year
        val singleYear = minY == maxY
        val sql = buildString {
            append("SELECT COUNT(*) FROM historical_releases r ")
            if (singleYear) {
                append(" WHERE r.category = ? AND r.year = ? ")
            } else {
                append(" WHERE r.category = ? AND r.year BETWEEN ? AND ? ")
            }
            append(" AND r.verification_status NOT IN ('UNVERIFIED','REJECTED') ")
            if (platformFilter != null) append(" AND r.platform_id = ? ")
            if (month != null && !decadeOnly) append(" AND (r.month = ? OR r.month IS NULL) ")
        }
        return db.prepare(sql).use { stmt ->
            var idx = 1
            stmt.bindText(idx++, category.name)
            stmt.bindLong(idx++, minY.toLong())
            if (!singleYear) stmt.bindLong(idx++, maxY.toLong())
            if (platformFilter != null) stmt.bindText(idx++, platformFilter)
            if (month != null && !decadeOnly) stmt.bindLong(idx, month.toLong())
            if (stmt.step()) stmt.getLong(0).toInt() else 0
        }
    }

    private fun queryCategoryOnConn(
        db: SQLiteConnection,
        category: HistoricalCategory,
        year: Int,
        month: Int?,
        decadeOnly: Boolean,
        platformFilter: String?,
        limit: Int,
    ): List<HistoricalArchiveRecord> {
        val minY = if (decadeOnly) (year / 10) * 10 else year
        val maxY = if (decadeOnly) minY + 9 else year
        val singleYear = minY == maxY
        val sql = buildString {
            append(SELECT_RECORD_COLS)
            if (singleYear) {
                append(" WHERE r.category = ? AND r.year = ? ")
            } else {
                append(" WHERE r.category = ? AND r.year BETWEEN ? AND ? ")
            }
            append(" AND r.verification_status NOT IN ('UNVERIFIED','REJECTED') ")
            if (platformFilter != null) append(" AND r.platform_id = ? ")
            val eventOrder =
                "CASE r.event_type WHEN 'ORIGINAL_RELEASE' THEN 0 WHEN 'DIGITAL_DISTRIBUTION' THEN 1 ELSE 2 END, "
            if (month != null && !decadeOnly) {
                append(" AND (r.month = ? OR r.month IS NULL) ")
                append(" ORDER BY $eventOrder")
                append(" CASE WHEN r.month = ? THEN 0 ELSE 1 END, ")
                append(" r.lineage_count DESC, ")
                append(TIER_ORDER_SQL)
                append(" r.year ASC, COALESCE(r.day, 99) ASC, LOWER(e.canonical_title) ASC LIMIT ?")
            } else {
                append(" ORDER BY $eventOrder")
                append(" r.lineage_count DESC, ")
                append(TIER_ORDER_SQL)
                append(" r.year ASC, COALESCE(r.month, 99) ASC, LOWER(e.canonical_title) ASC LIMIT ?")
            }
        }
        return db.prepare(sql).use { stmt ->
            var idx = 1
            stmt.bindText(idx++, category.name)
            stmt.bindLong(idx++, minY.toLong())
            if (!singleYear) stmt.bindLong(idx++, maxY.toLong())
            if (platformFilter != null) stmt.bindText(idx++, platformFilter)
            if (month != null && !decadeOnly) {
                stmt.bindLong(idx++, month.toLong())
                stmt.bindLong(idx++, month.toLong())
            }
            stmt.bindLong(idx, limit.coerceIn(1, 500).toLong())
            buildList {
                while (stmt.step()) add(readArchiveRecord(stmt))
            }
        }
    }

    /**
     * Exact same-platform game lookup for Pocket Watch (`INV-926`, `INV-927`, `CFC-006`, `ASTRA-RELEASE-010`):
     * never falls back across platforms, filters explicit ROM territory before ranking exact editions,
     * prefers `ORIGINAL_RELEASE` over `DIGITAL_DISTRIBUTION` and `REISSUE`, and never borrows a foreign
     * region's month when an explicitly tagged ROM has no matching original release.
     */
    fun lookupGameRelease(
        platformId: String,
        title: String,
    ): HistoricalArchiveRecord? {
        val lookup = HistoricalTitleLookup(title)
        if (platformId.isBlank() || lookup.edition.isBlank()) return null
        return withReadOnly { db ->
            val keys = lookup.indexKeys
            if (keys.isEmpty()) return@withReadOnly null
            val sql = "$SELECT_RECORD_COLS " +
                "WHERE e.category = 'GAME' AND e.platform_id = ? " +
                "AND e.normalized_title IN (${keys.joinToString(",") { "?" }}) " +
                "AND r.verification_status NOT IN ('UNVERIFIED','REJECTED') " +
                "ORDER BY CASE r.event_type WHEN 'ORIGINAL_RELEASE' THEN 0 WHEN 'DIGITAL_DISTRIBUTION' THEN 1 " +
                "ELSE 2 END, $TIER_ORDER_SQL r.lineage_count DESC, $PREC_ORDER_SQL r.year ASC, r.release_id ASC"
            val candidates = db.prepare(sql).use { stmt ->
                var idx = 1
                stmt.bindText(idx++, platformId)
                for (key in keys) stmt.bindText(idx++, key)
                buildList {
                    while (size < 64 && stmt.step()) {
                        val record = readArchiveRecord(stmt)
                        if (lookup.matches(record.title)) add(record)
                    }
                }
            }
            if (candidates.isEmpty()) return@withReadOnly null
            val canonicalSample = candidates.first().title
            val preferredRegions = LocalOwnershipMatcher.extractExplicitRegionsExcludingCanonical(
                title = title,
                canonicalTitle = canonicalSample,
            )
            val explicitRegions = preferredRegions.filter { it != "UNSPECIFIED" && it != "WORLD" }.toSet()
            selectBestPocketWatchRecord(candidates, explicitRegions)
        }
    }

    /** Loads all contributing provider evidence rows for a release (on-demand Provenance Inspector, `INV-923`). */
    fun loadEvidence(releaseId: Long): List<HistoricalEvidenceRecord> = withReadOnly { db ->
        val sql = "SELECT ev.evidence_id, ev.release_id, ev.provider_id, p.name, ev.provider_record_id, " +
            "ev.lineage_group, ev.evidence_tier, ev.asserted_year, ev.asserted_month, ev.asserted_day, " +
            "ev.asserted_precision, ev.original_evidence_url, p.license, p.attribution " +
            "FROM historical_evidence ev " +
            "JOIN providers p ON p.provider_id = ev.provider_id " +
            "WHERE ev.release_id = ? ORDER BY ev.evidence_id ASC"
        db.prepare(sql).use { stmt ->
            stmt.bindLong(1, releaseId)
            buildList {
                while (stmt.step()) {
                    val provId = stmt.getText(2)
                    val recId = stmt.getText(4)
                    val origUrl = if (stmt.isNull(11)) null else {
                        HistoricalIntegrityRules.sanitizeExternalHistoricalUrl(stmt.getText(11))
                    }
                    add(
                        HistoricalEvidenceRecord(
                            evidenceId = stmt.getLong(0),
                            releaseId = stmt.getLong(1),
                            providerId = provId,
                            providerName = stmt.getText(3),
                            providerRecordId = recId,
                            lineageGroup = stmt.getText(5),
                            evidenceTier = HistoricalEvidenceTier.parse(stmt.getText(6)),
                            assertedYear = if (stmt.isNull(7)) null else stmt.getLong(7).toInt(),
                            assertedMonth = if (stmt.isNull(8)) null else stmt.getLong(8).toInt(),
                            assertedDay = if (stmt.isNull(9)) null else stmt.getLong(9).toInt(),
                            assertedPrecision = HistoricalDatePrecision.parse(stmt.getText(10)),
                            recordUrl = HistoricalIntegrityRules.buildProviderRecordUrl(provId, recId),
                            originalEvidenceUrl = origUrl,
                            license = stmt.getText(12),
                            attribution = stmt.getText(13),
                        ),
                    )
                }
            }
        }
    }.orEmpty()

    /** Loads all recorded provider conflicts for an entity (`INV-930`). */
    fun loadConflicts(entityId: Long): List<HistoricalConflictRecord> = withReadOnly { db ->
        val sql = "SELECT conflict_id, entity_id, platform_id, region, title, " +
            "provider_a, date_a, tier_a, provider_b, date_b, tier_b, resolution_policy " +
            "FROM historical_conflicts WHERE entity_id = ? ORDER BY conflict_id ASC"
        db.prepare(sql).use { stmt ->
            stmt.bindLong(1, entityId)
            buildList {
                while (stmt.step()) {
                    add(
                        HistoricalConflictRecord(
                            conflictId = stmt.getLong(0),
                            entityId = stmt.getLong(1),
                            platformId = if (stmt.isNull(2)) null else stmt.getText(2),
                            region = stmt.getText(3),
                            title = stmt.getText(4),
                            providerA = stmt.getText(5),
                            dateA = stmt.getText(6),
                            tierA = HistoricalEvidenceTier.parse(stmt.getText(7)),
                            providerB = stmt.getText(8),
                            dateB = stmt.getText(9),
                            tierB = HistoricalEvidenceTier.parse(stmt.getText(10)),
                            resolutionPolicy = HistoricalConflictStatus.parse(stmt.getText(11)),
                        ),
                    )
                }
            }
        }
    }.orEmpty()

    /** Loads provider metadata and admission records from the archive. */
    fun loadProviders(): List<HistoricalProviderMeta> = withReadOnly { db ->
        val sql = "SELECT provider_id, name, license, attribution, default_tier, source_url, " +
            "snapshot_version, source_sha256, retrieved_utc, admission_status " +
            "FROM providers ORDER BY provider_id ASC"
        db.prepare(sql).use { stmt ->
            buildList {
                while (stmt.step()) {
                    add(
                        HistoricalProviderMeta(
                            providerId = stmt.getText(0),
                            name = stmt.getText(1),
                            license = stmt.getText(2),
                            attribution = stmt.getText(3),
                            defaultTier = HistoricalEvidenceTier.parse(stmt.getText(4)),
                            sourceUrl = stmt.getText(5),
                            snapshotVersion = stmt.getText(6),
                            sourceSha256 = stmt.getText(7),
                            retrievedUtc = stmt.getText(8),
                            admissionStatus = stmt.getText(9),
                        ),
                    )
                }
            }
        }
    }.orEmpty()

    /** Runs SQLite PRAGMA integrity, quick, foreign-key, and query-plan diagnostics on the actual shipping engine. */
    fun runDiagnostics(): HistoricalArchiveDiagnostics? = withReadOnly { db ->
        val schemaVer = db.prepare("PRAGMA user_version").use { s -> if (s.step()) s.getLong(0).toInt() else -1 }
        val ic = db.prepare("PRAGMA integrity_check").use { s -> if (s.step()) s.getText(0) else "error" }
        val qc = db.prepare("PRAGMA quick_check").use { s -> if (s.step()) s.getText(0) else "error" }
        val fkCount = db.prepare("PRAGMA foreign_key_check").use { s ->
            var c = 0
            while (s.step()) c++
            c
        }
        val plan = db.prepare(
            "EXPLAIN QUERY PLAN SELECT r.release_id FROM historical_releases r " +
                "WHERE r.category = 'GAME' AND r.year = 1989 AND (r.month = 12 OR r.month IS NULL)",
        ).use { s ->
            buildList {
                while (s.step()) add(s.getText(3))
            }
        }
        val totalRel = db.prepare("SELECT COUNT(*) FROM historical_releases").use { s ->
            if (s.step()) s.getLong(0) else 0L
        }
        val totalEv = db.prepare("SELECT COUNT(*) FROM historical_evidence").use { s ->
            if (s.step()) s.getLong(0) else 0L
        }
        val totalConf = db.prepare("SELECT COUNT(*) FROM historical_conflicts").use { s ->
            if (s.step()) s.getLong(0) else 0L
        }
        HistoricalArchiveDiagnostics(schemaVer, ic, qc, fkCount, plan, totalRel, totalEv, totalConf)
    }

    private fun <T> withReadOnly(block: (SQLiteConnection) -> T): T? {
        val file = dbFileProvider() ?: return null
        if (!file.isFile) return null
        // Never delete the read-only archive on transient lock/IO errors (INV-934).
        return runCatching {
            val conn = openReadOnlyConnection(driver, file)
            try {
                block(conn)
            } finally {
                conn.close()
            }
        }.getOrNull()
    }

    private fun readArchiveRecord(stmt: androidx.sqlite.SQLiteStatement): HistoricalArchiveRecord {
        val provId = stmt.getText(15)
        val recId = stmt.getText(16)
        val extraEvUrl = if (stmt.isNull(17)) null else {
            HistoricalIntegrityRules.sanitizeExternalHistoricalUrl(stmt.getText(17))
        }
        val primaryUrl = HistoricalIntegrityRules.buildProviderRecordUrl(provId, recId)
        return HistoricalArchiveRecord(
            releaseId = stmt.getLong(0),
            entityId = stmt.getLong(1),
            category = HistoricalCategory.parse(stmt.getText(2)),
            title = stmt.getText(3),
            originalTitle = if (stmt.isNull(4)) null else stmt.getText(4),
            originalLanguage = if (stmt.isNull(5)) null else stmt.getText(5),
            platformId = if (stmt.isNull(6)) null else stmt.getText(6),
            region = stmt.getText(7),
            edition = if (stmt.isNull(8)) null else stmt.getText(8),
            releaseType = stmt.getText(9),
            eventType = stmt.getText(10),
            year = stmt.getLong(11).toInt(),
            month = if (stmt.isNull(12)) null else stmt.getLong(12).toInt(),
            day = if (stmt.isNull(13)) null else stmt.getLong(13).toInt(),
            datePrecision = HistoricalDatePrecision.parse(stmt.getText(14)),
            primaryProviderId = provId,
            primaryRecordId = recId,
            primaryRecordUrl = primaryUrl,
            evidenceUrl = extraEvUrl ?: primaryUrl,
            verificationStatus = HistoricalVerificationStatus.parse(stmt.getText(18)),
            evidenceTier = HistoricalEvidenceTier.parse(stmt.getText(19)),
            conflictStatus = HistoricalConflictStatus.parse(stmt.getText(20)),
            lineageCount = stmt.getLong(21).toInt(),
            publisher = if (stmt.isNull(22)) null else stmt.getText(22),
            developer = if (stmt.isNull(23)) null else stmt.getText(23),
            originalPrice = if (stmt.isNull(24)) null else stmt.getText(24),
            mediaUploadDate = if (stmt.isNull(25)) null else stmt.getText(25),
            contentFingerprint = stmt.getText(26),
            primaryProviderName = stmt.getText(27),
            license = stmt.getText(28),
            attribution = stmt.getText(29),
            aliases = if (stmt.isNull(30)) emptyList() else parseAliasesJson(stmt.getText(30)),
        )
    }

    private fun parseAliasesJson(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.length < 3 || !trimmed.startsWith("[")) return emptyList()
        return runCatching {
            val arr = JSONArray(trimmed)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }.getOrDefault(emptyList())
    }
}

/** Archive search keys are intentionally lossy. Never authorize an edition from the index alone. */
internal class HistoricalTitleLookup(title: String) {
    val edition = normalizedMatchTitle(title)
    val indexKeys = listOf(
        HistoricalIntegrityRules.normalizeArchiveTitle(title),
        HistoricalIntegrityRules.normalizeArchiveTitle(historicalTitleLabel(title, keepYearParens = true)),
        HistoricalIntegrityRules.normalizeArchiveTitle(historicalTitleLabel(title)),
    ).filter { it.isNotEmpty() }.distinct()

    fun matches(candidate: String): Boolean = edition.isNotBlank() && normalizedMatchTitle(candidate) == edition
}

private const val TIER_ORDER_SQL =
    "CASE r.evidence_tier WHEN 'A' THEN 0 WHEN 'B' THEN 1 WHEN 'C' THEN 2 WHEN 'D' THEN 3 ELSE 4 END, "

private const val PREC_ORDER_SQL =
    "CASE r.date_precision WHEN 'EXACT_DAY' THEN 0 WHEN 'EXACT_MONTH' THEN 1 WHEN 'YEAR_ONLY' THEN 2 ELSE 3 END, "

private const val SELECT_RECORD_COLS =
    "SELECT r.release_id, r.entity_id, r.category, e.canonical_title, e.original_title, " +
        "e.original_language, r.platform_id, r.region, r.edition, r.release_type, r.event_type, " +
        "r.year, r.month, r.day, r.date_precision, r.primary_provider_id, r.primary_record_id, " +
        "r.evidence_url, r.verification_status, r.evidence_tier, r.conflict_status, r.lineage_count, " +
        "r.publisher, r.developer, r.original_price, r.media_upload_date, r.content_fingerprint, " +
        "p.name, p.license, p.attribution, e.aliases_json " +
        "FROM historical_releases r " +
        "JOIN historical_entities e ON e.entity_id = r.entity_id " +
        "JOIN providers p ON p.provider_id = r.primary_provider_id"

/**
 * Pure, deterministic Pocket Watch archive record selector (`CFC-006`, `CFC-008`, `ASTRA-RELEASE-010`):
 * - When explicit ROM territories ([preferredRegions]) are present (excluding `WORLD`/`UNSPECIFIED`),
 *   filters to matching territories FIRST before edition priority and NEVER adopts a foreign territory's
 *   month or returns a `REISSUE` as an original release (returns `null` when unmatched).
 * - When untagged (or `WORLD`), prefers `ORIGINAL_RELEASE` -> `DIGITAL_DISTRIBUTION` (never `REISSUE`
 *   when originals exist), and falls back to `YEAR_ONLY` precision when multiple regions disagree.
 */
internal fun selectBestPocketWatchRecord(
    candidates: List<HistoricalArchiveRecord>,
    preferredRegion: String?,
): HistoricalArchiveRecord? = selectBestPocketWatchRecord(
    candidates = candidates,
    preferredRegions = preferredRegion?.let(::setOf).orEmpty(),
)

internal fun selectBestPocketWatchRecord(
    candidates: List<HistoricalArchiveRecord>,
    preferredRegions: Set<String>,
): HistoricalArchiveRecord? {
    if (candidates.isEmpty()) return null
    val explicit = preferredRegions.filter { it != "UNSPECIFIED" && it != "WORLD" }.toSet()
    if (explicit.isNotEmpty()) {
        val regionMatches = candidates.filter { it.region in explicit }
        val nonReissues = regionMatches.filter { it.eventType != "REISSUE" }
        val originals = nonReissues.filter { it.eventType == "ORIGINAL_RELEASE" }
        val pool = originals.ifEmpty { nonReissues }
        if (pool.isEmpty()) return null
        val distinctYearMonths = pool.map { it.year to it.month }.toSet()
        if (pool.map { it.region }.toSet().size > 1 && distinctYearMonths.size > 1) {
            val earliest = pool.minBy { it.year }
            return earliest.copy(month = null, day = null, datePrecision = HistoricalDatePrecision.YEAR_ONLY)
        }
        return pool.first()
    }
    val nonReissues = candidates.filter { it.eventType != "REISSUE" }
    val pool = nonReissues.filter { it.eventType == "ORIGINAL_RELEASE" }.ifEmpty { nonReissues }
    if (pool.isEmpty()) return null
    val best = pool.first()
    val distinctRegions = pool.mapNotNull { it.region.takeIf { r -> r != "UNSPECIFIED" } }.toSet()
    if (distinctRegions.size > 1) {
        val distinctYearMonths = pool.map { it.year to it.month }.toSet()
        if (distinctYearMonths.size > 1) {
            val earliest = pool.minBy { it.year }
            return earliest.copy(month = null, day = null, datePrecision = HistoricalDatePrecision.YEAR_ONLY)
        }
    }
    return best
}
