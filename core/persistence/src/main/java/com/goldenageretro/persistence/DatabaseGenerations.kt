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
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.execSQL
import androidx.room.useWriterConnection
import androidx.room.Transactor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.execSQL
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class DatabaseRecoveryRequired(message: String) : IOException(message)
internal enum class UpgradeStep { AfterSnapshot, AfterMigration, BeforeManifest, AfterManifest, RecoveryBeforeManifest, RecoveryAfterManifest, AssetAfterStage, AssetAfterPublication, AssetAfterDiscardDecision, AssetAfterStageDiscard, AssetAfterDiscardCommit, AssetBeforeAdoptionJournal, AssetAfterAdoptionJournal, AssetAfterAdoptionReceipt, AssetAfterAdoptionCommit, ManifestTemporarySynced, RecoveryMetadataTemporarySynced, BeforeMetadataDiscard, AfterMetadataUnlink, RetirementJournalSynced, RetirementPrepared, RetirementFenced, RetirementFileRemoved, RetirementDirectoryRemoved, RetirementCompleted, StopArchiveSynced, StopPrepared, StopFenced, StopJournalRemoved, StopCompleted, MaintenanceArchiveSynced, MaintenanceArchived, BeforeMaintenanceUnlink, AfterMaintenanceUnlink, MaintenanceCleared, AssetBeforeProtectedPublicationSeal, AssetDuringProtectedPublicationCopy, AssetAfterReservation, AssetAfterStageJournal, AssetAfterCatalogInsert, AssetAfterRegistrationCommit, AssetAfterBundleMove, AssetAfterPublicationRename, RecoveryAfterReceipt }

/** Called with the logical store's writer excluded. Never migrates the active source in place. */
internal object DatabaseGenerations {
    const val VERSION = 74
    internal data class Manifest(val active: UUID, val previous: UUID?, val fence: UUID? = UUID.randomUUID())

    fun directory(context: Context, name: String): File {
        require(name.matches(Regex("[a-zA-Z0-9_-]{1,80}\\.db")))
        val key = hash(name.toByteArray()).take(32)
        return File(context.applicationContext.noBackupFilesDir, "database-$key")
    }

    fun room(context: Context, file: File, stagedMigration: Boolean = false, migrationCheckpoint: () -> Unit = {}): StoreDatabase {
        val driver = OwnedSqliteDriver()
        var attached = false
        try {
            val builder = Room.databaseBuilder<StoreDatabase>(context.applicationContext, file.path)
                .setDriver(driver)
                .addCallback(RootRegistryEpoch)
                .addCallback(ProjectionEvidenceEpoch)
                .addCallback(LibraryProjectionEpoch)
                .addCallback(LibraryBrowseEpoch)
                .addCallback(LibraryGameStateEpoch)
                .addCallback(LibraryCollectionEpoch)
                .addCallback(ProviderLibraryGuards)
                .addCallback(GameLibraryArrivalGuards)
                .addCallback(LibraryAliasEpoch)
                .addCallback(UnifiedLibraryEpoch)
                .addCallback(LocalLibraryBindingGuards)
                .addCallback(LibraryMembershipEpoch)
                .addCallback(LibraryFolderChoiceEpoch)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .setQueryCoroutineContext(Dispatchers.IO)
            if (stagedMigration) builder.addMigrations(SchemaOneToTwo, SchemaTwoToThree, SchemaThreeToFour,
                SchemaFourToFive, SchemaFiveToSix, SchemaSixToSeven, SchemaSevenToEight, SchemaEightToNine, SchemaNineToTen,
                SchemaTenToEleven, SchemaElevenToTwelve, SchemaTwelveToThirteen, SchemaThirteenToFourteen,
                SchemaFourteenToFifteen, SchemaFifteenToSixteen, SchemaSixteenToSeventeen, SchemaSeventeenToEighteen, SchemaEighteenToNineteen, SchemaNineteenToTwenty, SchemaTwentyToTwentyOne, SchemaTwentyOneToTwentyTwo, SchemaTwentyTwoToTwentyThree, SchemaTwentyThreeToTwentyFour, SchemaTwentyFourToTwentyFive, SchemaTwentyFiveToTwentySix, SchemaTwentySixToTwentySeven, SchemaTwentySevenToTwentyEight(migrationCheckpoint), SchemaTwentyEightToTwentyNine, SchemaTwentyNineToThirty, SchemaThirtyToThirtyOne, SchemaThirtyOneToThirtyTwo, SchemaThirtyTwoToThirtyThree, SchemaThirtyThreeToThirtyFour, SchemaThirtyFourToThirtyFive, SchemaThirtyFiveToThirtySix, SchemaThirtySixToThirtySeven, SchemaThirtySevenToThirtyEight, SchemaThirtyEightToThirtyNine, SchemaThirtyNineToForty, SchemaFortyToFortyOne, SchemaFortyOneToFortyTwo, SchemaFortyTwoToFortyThree, SchemaFortyThreeToFortyFour, SchemaFortyFourToFortyFive, SchemaFortyFiveToFortySix, SchemaFortySixToFortySeven, SchemaFortySevenToFortyEight, SchemaFortyEightToFortyNine, SchemaFortyNineToFifty, SchemaFiftyToFiftyOne, SchemaFiftyOneToFiftyTwo, SchemaFiftyTwoToFiftyThree, SchemaFiftyThreeToFiftyFour,
                SchemaFiftyFourToFiftyFive, SchemaFiftyFiveToFiftySix, SchemaFiftySixToFiftySeven, SchemaFiftySevenToFiftyEight,
                SchemaFiftyEightToFiftyNine, SchemaFiftyNineToSixty, SchemaSixtyToSixtyOne, SchemaSixtyOneToSixtyTwo, SchemaSixtyTwoToSixtyThree, SchemaSixtyThreeToSixtyFour, SchemaSixtyFourToSixtyFive,
                SchemaSixtyFiveToSixtySix, SchemaSixtySixToSixtySeven, SchemaSixtySevenToSixtyEight,
                SchemaSixtyEightToSixtyNine, SchemaSixtyNineToSeventy, SchemaSeventyToSeventyOne,
                SchemaSeventyOneToSeventyTwo, SchemaSeventyTwoToSeventyThree, SchemaSeventyThreeToSeventyFour)
            return builder.build().also { it.ownConnections(driver); attached = true }
        } finally { if (!attached) driver.close() }
    }

    suspend fun prepare(context: Context, name: String): File = withContext(Dispatchers.IO) {
        val root = directory(context, name)
        makeDirectory(root)
        val pointer = File(root, "active.record")
        val published = File(root, "published.marker")
        if (!exists(pointer) && exists(published)) {
            throw DatabaseRecoveryRequired("Published manifest is missing; legacy fallback is forbidden")
        }
        val old = if (exists(pointer)) readManifest(pointer) else null
        val legacy = context.applicationContext.getDatabasePath(name)
        val source = old?.let { database(root, it.active) } ?: legacy.takeIf(::exists)
        if (source != null) {
            regular(source)
            val version = version(source)
            if (version !in 1..VERSION) throw DatabaseRecoveryRequired("Unsupported database schema; source retained")
            if (old != null && version == VERSION) return@withContext source
        }
        GenerationRetirement.requireIdle(root)
        // Owner decision 2026-09-24 (baseline 13): superseded generations must not accumulate into a lockout.
        if (old != null) retireSupersededContained(context, name, KEEP_BEFORE_UPGRADE)
        val retained = Files.newDirectoryStream(root.toPath()).use { entries ->
            var count = 0
            for (entry in entries) if (entry.fileName.toString().startsWith("g-") && ++count >= 4) {
                throw DatabaseRecoveryRequired("Interrupted upgrade reserve is full; generations retained")
            }
            count
        }
        if (old == null && retained != 0) {
            throw DatabaseRecoveryRequired("Unselected retained generations require recovery; no legacy or empty replacement")
        }
        reserve(root, source)
        var previous = old?.active
        val sourceVersion = source?.let(::version)
        val progress = if (sourceVersion != null && sourceVersion < VERSION) DatabaseUpgradeStatus.begin(context, name) else null
        try {
            val before = source?.let { fingerprint(it, requireNotNull(sourceVersion)) }
            var snapshot: File? = null
            progress?.phase(DatabaseUpgradeStatus.Phase.Copying)
            if (source != null) {
                val snapshotId = UUID.randomUUID()
                snapshot = newDatabase(root, snapshotId)
                vacuum(source, snapshot)
                validateSqlite(snapshot)
                if (fingerprint(snapshot, requireNotNull(sourceVersion)) != before) {
                    throw DatabaseRecoveryRequired("Snapshot semantic verification failed; source retained")
                }
                previous = snapshotId
                UpgradeProbe.reached(UpgradeStep.AfterSnapshot)
            }
            progress?.phase(DatabaseUpgradeStatus.Phase.Updating)
            val candidateId = UUID.randomUUID()
            val candidate = newDatabase(root, candidateId)
            if (snapshot != null) vacuum(snapshot, candidate)
            validateStage(context, candidate)
            progress?.phase(DatabaseUpgradeStatus.Phase.Verifying)
            if (before != null && fingerprint(candidate, requireNotNull(sourceVersion)) != before) {
                throw DatabaseRecoveryRequired("Migrated values differ; old generation retained")
            }
            UpgradeProbe.reached(UpgradeStep.AfterMigration)
            UpgradeProbe.reached(UpgradeStep.BeforeManifest)
            progress?.phase(DatabaseUpgradeStatus.Phase.Finishing)
            writeManifest(root, Manifest(candidateId, previous))
            UpgradeProbe.reached(UpgradeStep.AfterManifest)
            retireSupersededContained(context, name, KEEP_AFTER_UPGRADE)
            candidate
        } finally { progress?.close() }
    }

    /**
     * Retires every generation that is neither active, nor the manifest's previous, nor a prepared recovery
     * dependency, one at a time through the unchanged fenced protocol, re-inspecting after each because each
     * retirement publishes a new fence. Returns how many were retired. docs/baselines/IMPLEMENTATION-BASELINE-13.md.
     * With [keepWithin] (automatic cleanup only, baseline 195), an unfinished recovery's own prepared target is kept
     * while the store holds at most that many generations; ordinary superseded generations go first. Past the bound
     * the target is retired exactly as the prior cleanup did: observed prior behaviour, acceptance open (D-195-1).
     */
    internal fun retireSuperseded(context: Context, name: String, keepWithin: Int? = null): Int {
        var retired = 0
        repeat(MAX_RETIREMENTS) {
            val inventory = GenerationRetirement.inspect(context, name)
            if (inventory.pending != null) return retired
            val choice = (if (keepWithin == null) inventory.choices.firstOrNull()
                else automaticChoice(context, name, inventory, keepWithin)) ?: return retired
            GenerationRetirement.apply(context, name, RetirementRequest(UUID.randomUUID(), choice))
            retired++
        }
        return retired
    }

    /**
     * Automatic cleanup's next retirement (baseline 195): the first superseded generation that is not an unfinished
     * recovery's prepared target; that target only once the store holds more than [keepWithin] generations. Explicit
     * retirement and the release of the previous generation keep the plain first choice.
     */
    private fun automaticChoice(context: Context, name: String, inventory: RetirementInventory,
        keepWithin: Int): RetirementChoice? {
        val pending = GenerationRetirement.pendingTargets(context, name)
        val ordinary = inventory.choices.firstOrNull { it.generation !in pending }
        val overBound = GenerationRetirement.generationCount(context, name) > keepWithin
        return ordinary ?: inventory.choices.firstOrNull()?.takeIf { overBound }
    }

    /**
     * Releases the previous generation, the rollback copy an upgrade or recovery kept (IMPLEMENTATION-BASELINE-85): only
     * when the generation in use is the one recorded as known good after a verified start ([knownGood]), identified only
     * by the manifest, never by a path. The manifest is rewritten without it (atomic, synced), then it is retired through
     * the unchanged fenced protocol. Called with the store closed. Refuses, changing nothing, when anything is unsure.
     */
    internal fun releasePrevious(context: Context, name: String, knownGood: UUID?): KnownGoodGeneration.Release {
        val root = directory(context, name)
        GenerationRetirement.requireIdle(root)
        val manifest = readManifest(File(root, "active.record"))
        val previous = manifest.previous ?: return KnownGoodGeneration.Release.NothingToRelease
        if (knownGood == null || knownGood != manifest.active) return KnownGoodGeneration.Release.NotKnownGood
        regular(database(root, manifest.active))
        writeManifest(root, Manifest(manifest.active, null))
        retireSuperseded(context, name)
        return if (exists(File(root, "g-$previous"))) KnownGoodGeneration.Release.Pending(previous)
        else KnownGoodGeneration.Release.Released(previous)
    }

    /** Cleanup never decides whether a store opens: a failure leaves the upgrade to proceed or refuse on its own terms. */
    private fun retireSupersededContained(context: Context, name: String, keepWithin: Int) {
        try { retireSuperseded(context, name, keepWithin) } catch (_: Exception) {
            /* Resumed or reported by the explicit protocol. */
        }
    }

    private const val MAX_RETIREMENTS = 8

    /** Before an upgrade: below the reserve check's refusal at four generations, so cleanup still prevents lockout. */
    private const val KEEP_BEFORE_UPGRADE = 3

    /** After publication: at most the reserve's four; the next upgrade's cleanup brings it below again (195). */
    private const val KEEP_AFTER_UPGRADE = 4

    internal suspend fun validateStage(context: Context, candidate: File) {
        val migrationOwner = kotlinx.coroutines.currentCoroutineContext()
        val staged = room(context, candidate, stagedMigration = true, migrationCheckpoint = { migrationOwner.ensureActive() })
        try {
            staged.useWriterConnection { writer ->
                writer.execSQL("PRAGMA synchronous = FULL")
                writer.execSQL("PRAGMA foreign_keys = ON")
                check(writer.usePrepared("PRAGMA synchronous") { it.step() && it.getLong(0) == 2L })
                check(writer.usePrepared("PRAGMA foreign_keys") { it.step() && it.getLong(0) == 1L })
                check(writer.usePrepared("PRAGMA journal_mode") { it.step() && it.getText(0) == "wal" })
                writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) { Unit }
                check(writer.usePrepared("PRAGMA quick_check") { it.step() && it.getText(0) == "ok" && !it.step() })
                check(writer.usePrepared("PRAGMA foreign_key_check") { !it.step() })
                check(writer.usePrepared("PRAGMA user_version") { it.step() && it.getLong(0) == VERSION.toLong() })
                check(writer.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") {
                    it.step() && it.getLong(0) == 0L && it.getLong(1) == 0L && it.getLong(2) == 0L
                })
            }
        } finally { staged.close() }
        if (File(candidate.path + "-wal").length() != 0L) throw DatabaseRecoveryRequired("Staged WAL was not fully checkpointed")
        synchronizeFile(candidate)
        syncDirectory(requireNotNull(candidate.parentFile))
        validateSqlite(candidate)
    }

    fun activeFile(context: Context, name: String): File {
        val root = directory(context, name)
        val manifest = readManifest(File(root, "active.record"))
        return database(root, manifest.active).also(::regular)
    }

    fun previousFile(context: Context, name: String): File? {
        val root = directory(context, name)
        return readManifest(File(root, "active.record")).previous?.let { database(root, it).also(::regular) }
    }

    internal fun database(root: File, id: UUID) = File(File(root, "g-$id"), "database.db")
    internal fun newDatabase(root: File, id: UUID): File {
        val file = database(root, id)
        val parent = requireNotNull(file.parentFile)
        Os.mkdir(parent.path, 448)
        syncDirectory(root)
        return file
    }

    internal fun vacuum(source: File, target: File) {
        regular(source)
        check(!exists(target))
        BundledSQLiteDriver().open(source.path).use { connection ->
            connection.execSQL("PRAGMA synchronous = FULL")
            connection.execSQL("PRAGMA busy_timeout = 250")
            connection.prepare("VACUUM INTO ?").use { statement ->
                statement.bindText(1, target.path)
                statement.step()
            }
        }
        synchronizeFile(target)
        syncDirectory(requireNotNull(target.parentFile))
    }

    internal fun readOnly(file: File): androidx.sqlite.SQLiteConnection {
        regular(file) // Reject a linked file or generation before resolving Android's trusted /data/user alias.
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        try {
            FileInputStream(fd).use { input ->
                check(OsConstants.S_ISREG(Os.fstat(fd).st_mode))
                val header = ByteArray(16)
                var size = 0
                while (size < header.size) {
                    val count = input.read(header, size, header.size - size)
                    if (count < 0) break
                    size += count
                }
                check(size == 16 && header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))) {
                    "Invalid SQLite header; retained without opening the database"
                }
            }
        } finally {
            Os.close(fd)
        }
        return BundledSQLiteDriver().open(file.canonicalPath, SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW)
    }

    internal fun version(file: File): Int = readOnly(file).use { connection ->
        connection.prepare("PRAGMA user_version").use { check(it.step()); it.getLong(0).toInt() }
    }

    internal fun validateSqlite(file: File) {
        regular(file)
        readOnly(file).use { connection ->
            connection.prepare("PRAGMA quick_check").use { check(it.step() && it.getText(0) == "ok" && !it.step()) }
            connection.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
        }
    }

    internal fun fingerprint(file: File, sourceVersion: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val queries = GenerationFingerprintQueries.forVersion(sourceVersion)
        readOnly(file).use { connection ->
            connection.execSQL("BEGIN DEFERRED")
            try {
                for ((table, definition) in queries) {
                    GenerationFingerprintEncoding.table(connection, digest, table, definition)
                }
            } finally { connection.execSQL("ROLLBACK") }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    internal fun reserve(root: File, source: File?) {
        val size = source?.let { Math.addExact(it.length(), File(it.path + "-wal").length()) } ?: 0L
        val space = StatFs(root.path)
        val needed = Math.addExact(Math.multiplyExact(size, 3L), 16L * 1024 * 1024)
        if (space.availableBytes < Math.addExact(maxOf(128L * 1024 * 1024, space.totalBytes / 50), needed)) {
            throw DatabaseRecoveryRequired("Insufficient upgrade headroom; source retained")
        }
    }

    internal fun readManifest(file: File): Manifest {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0)
        val bytes = try {
            FileInputStream(fd).use { input ->
                check(OsConstants.S_ISREG(Os.fstat(fd).st_mode))
                val buffer = ByteArray(257)
                var total = 0
                while (total < buffer.size) {
                    val count = input.read(buffer, total, buffer.size - total)
                    if (count < 0) break
                    total += count
                }
                if (total > 256) throw DatabaseRecoveryRequired("Oversized generation manifest")
                buffer.copyOf(total)
            }
        } finally {
            Os.close(fd)
        }
        val lines = String(bytes, Charsets.US_ASCII).split('\n')
        val fields = when (lines.firstOrNull()) { "GARDB1" -> 3; "GARDB2" -> 4; else -> 0 }
        if (fields == 0 || lines.size != fields + 2 || lines.last().isNotEmpty()) {
            throw DatabaseRecoveryRequired("Invalid generation manifest; no fallback")
        }
        val body = lines.take(fields).joinToString("\n", postfix = "\n")
        if (hash(body.toByteArray(Charsets.US_ASCII)) != lines[fields]) throw DatabaseRecoveryRequired("Damaged generation manifest")
        fun uuid(value: String): UUID = UUID.fromString(value).also {
            if (it.toString() != value) throw DatabaseRecoveryRequired("Invalid generation identity")
        }
        return Manifest(uuid(lines[1]), if (lines[2] == "-") null else uuid(lines[2]), if (fields == 4) uuid(lines[3]) else null)
    }

    internal fun writeManifest(root: File, manifest: Manifest) {
        val body = "GARDB2\n${manifest.active}\n${manifest.previous ?: "-"}\n${requireNotNull(manifest.fence)}\n"
        val bytes = (body + hash(body.toByteArray(Charsets.US_ASCII)) + "\n").toByteArray(Charsets.US_ASCII)
        val temporary = File(root, "active.pending")
        val fd = Os.open(temporary.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        try {
            FileOutputStream(fd).use { it.write(bytes); Os.fsync(fd) }
        } finally {
            Os.close(fd)
        }
        UpgradeProbe.reached(UpgradeStep.ManifestTemporarySynced)
        // Persist this guard before publishing the selector. Losing the selector must never revive legacy data.
        val marker = File(root, "published.marker")
        if (!exists(marker)) {
            val markerFd = Os.open(marker.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
            try {
                FileOutputStream(markerFd).use { it.write("GAR-PUBLISHED-1\n".toByteArray()); Os.fsync(markerFd) }
            } finally {
                Os.close(markerFd)
            }
            syncDirectory(root)
        }
        Os.rename(temporary.path, File(root, "active.record").path)
        syncDirectory(root)
    }

    internal fun makeDirectory(file: File) {
        try { Os.mkdir(file.path, 448) } catch (error: ErrnoException) {
            if (error.errno != OsConstants.EEXIST) throw error
        }
        check(OsConstants.S_ISDIR(Os.lstat(file.path).st_mode))
        syncDirectory(requireNotNull(file.parentFile))
    }
    internal fun regular(file: File) {
        val stat = Os.lstat(file.path)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0) throw DatabaseRecoveryRequired("Missing or invalid database generation")
        check(OsConstants.S_ISDIR(Os.lstat(requireNotNull(file.parentFile).path).st_mode))
    }
    internal fun exists(file: File): Boolean = try { Os.lstat(file.path); true } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) false else throw error
    }
    internal fun synchronizeFile(file: File) {
        regular(file)
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
    internal fun syncDirectory(file: File) {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try { check(OsConstants.S_ISDIR(Os.fstat(fd).st_mode)); Os.fsync(fd) } finally { Os.close(fd) }
    }
    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
