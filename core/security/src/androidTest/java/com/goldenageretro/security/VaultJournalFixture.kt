/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.ContextWrapper
import android.system.Os
import android.system.OsConstants
import android.os.Process
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.execSQL
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.goldenageretro.persistence.OwnedSqliteDriver
import kotlinx.coroutines.Dispatchers
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*

/** Exact synthetic namespace and reservation-owned keys only; never enumerate the Keystore. */
internal class VaultJournalFixture(session: UUID = UUID.randomUUID(), create: Boolean = true) : AutoCloseable {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    val sandbox = File(real.noBackupFilesDir, "vault-journal-test-$session")
    val context = object : ContextWrapper(real) {
        override fun getNoBackupFilesDir(): File = sandbox
    }
    /**
     * Resolves the vault root actually in use rather than assuming the legacy one. Genesis puts
     * the root under v2 with a generated name, so a fixed v1 path would silently point at nothing
     * once normal opening stops creating v1. A UUID-named directory is the only root shape; the
     * control stage directories share the container and are excluded by that test alone.
     */
    val directory: File get() {
        val parent = File(sandbox, "credential-vault")
        val roots = File(parent, "v2").listFiles()?.filter { child ->
            child.isDirectory && runCatching { UUID.fromString(child.name).toString() == child.name }.getOrDefault(false)
        }.orEmpty()
        return roots.singleOrNull() ?: File(parent, "v1")
    }
    val database: File get() = File(directory, "journal.db")
    private val marker = File(sandbox, "nonsecret-control")
    private val markerBytes = byteArrayOf(31, 19, 6)
    private val aes = mutableSetOf<UUID>()
    private val mac = mutableSetOf<UUID>()
    private var legacyDriver: OwnedSqliteDriver? = null
    var owner: VaultJournal? = null
        private set

    init {
        if (create) Os.mkdir(sandbox.path, 448)
        val stat = Os.lstat(sandbox.path)
        check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_mode and 63 == 0)
        check(sandbox.canonicalFile.parentFile == real.noBackupFilesDir.canonicalFile)
        if (create) marker.writeBytes(markerBytes) else assertArrayEquals(markerBytes, marker.readBytes())
        VaultJournalProbe.failure = { println("VAULT_JOURNAL_FAULT ${it.javaClass.simpleName}") }
        VaultFileProbe.failure = { error ->
            println("VAULT_FILE_REJECTION ${error.javaClass.simpleName} ${error.stackTrace.take(3).map { it.methodName }}")
        }
    }

    suspend fun open(recovery: Boolean = false, bootstrapRecovery: Boolean = false): VaultJournalResult<VaultJournal> {
        require(!recovery || !bootstrapRecovery)
        val result = when {
            bootstrapRecovery -> VaultJournal.openForBootstrapRecovery(context)
            recovery -> VaultJournal.openForRecovery(context)
            else -> VaultJournal.open(context)
        }
        if (result is VaultJournalResult.Success) owner = result.value
        if (result is VaultJournalResult.Failure) {
            println("JOURNAL_FIXTURE_MEMBERS ${directory.list()?.toList()}")
            for (name in listOf("journal.db", "journal.db-wal", "journal.db-shm")) {
                val file = File(directory, name)
                if (file.exists()) println("JOURNAL_FIXTURE_MODE $name ${Os.lstat(file.path).st_mode and 511}")
            }
        }
        captureKeys()
        return result
    }

    /**
     * How far a legacy bootstrap got before it was interrupted.
     *
     * These are the three durable states the old `bootstrap()` could be cut at, named by what
     * survives rather than by which probe fired, because the probe no longer exists on this path.
     */
    enum class LegacyStage {
        /** The transaction rolled back: anchor and database exist, no rows. */
        NoRows,

        /** Rows committed, epoch Preparing, the admission key never provisioned. */
        RowsWithoutKey,

        /** Rows committed and the key provisioned, epoch still Preparing. */
        RowsWithKey,

        /** The epoch reached Open: the bootstrap committed fully and only the reply was lost. */
        RowsOpenWithKey,
    }

    /** Test-only observations borrow the driver; this fixture remains its lifetime owner. */
    enum class LegacySetupStep { DriverReady, BeforeRows }

    /**
     * Builds a legacy vault as data, with no production affordance.
     *
     * Normal opening now requires a generation layout, so nothing in production can create a v1
     * vault any more — which is the point of the fix. The retained bootstrap-recovery protocol
     * still has to be exercised against the shape it was written for, and adding an entry point
     * to production so tests could reach it would put a door into the vault's opening path whose
     * only justification is testing. That is the door an attacker looks for. The rows are
     * therefore written here, by the fixture, exactly as `bootstrap()` wrote them.
     */
    suspend fun createLegacyVault(
        stage: LegacyStage, observe: (LegacySetupStep, OwnedSqliteDriver) -> Unit = { _, _ -> },
    ): UUID {
        check(legacyDriver == null) { "A previous legacy driver has not confirmed release" }
        val files = VaultFiles.open(context, allowCreate = true)
        check(files is VaultFileResult.Success) { "legacy namespace: $files" }
        val located = files.value.prepareJournal(allowCreate = true)
        check(located is VaultFileResult.Success) { "legacy journal: $located" }
        val location = located.value

        legacyDriver = OwnedSqliteDriver(existingOnly = false)
        AutoCloseable { closeLegacyDriver() }.use {
            val driver = checkNotNull(legacyDriver)
            observe(LegacySetupStep.DriverReady, driver)
            val db = Room.databaseBuilder<VaultDatabase>(context, location.file.path)
                .addMigrations(VaultSchemaOneToTwo, VaultSchemaTwoToThree)
                .setDriver(driver)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .setQueryCoroutineContext(Dispatchers.IO).build()
            // Room285 has close() but is not AutoCloseable; the inner owner retires it before the driver.
            AutoCloseable { db.close() }.use {
                // The connection is opened even for NoRows: an interrupted bootstrap rolled its
                // transaction back but Room had already created the schema, so a database with no
                // tables at all is a state the product never produced.
                db.useWriterConnection { writer ->
                    observe(LegacySetupStep.BeforeRows, driver)
                    writeLegacyRows(writer, stage, location.vault)
                }
            }
        }
        return location.vault
    }

    /** The original legacy row shape, written while the enclosing Room and driver owners are held. */
    private suspend fun writeLegacyRows(writer: androidx.room.PooledConnection, stage: LegacyStage, vault: UUID) {
        if (stage == LegacyStage.NoRows) return
        val open = stage == LegacyStage.RowsOpenWithKey
        val epoch = UUID.randomUUID()
        val reservation = EpochKeyReservation.fresh()
        if (stage != LegacyStage.RowsWithoutKey) {
            val provisioned = KeystoreRequestMac(context).provision(reservation)
            check(provisioned is VaultCryptoResult.Success) { "legacy key: $provisioned" }
            mac += reservation.key.id
        }
        // Byte for byte the rows bootstrap() committed: ordinal 1, state PREPARING,
        // nextOrdinal 2. A different shape would test a state the product never had.
        writer.execSQL("INSERT INTO admission_epochs(epoch,ordinal,keyId,state) VALUES(" +
            "X'${hex(epoch)}',1,X'${hex(reservation.key.id)}'," +
            "${if (open) VaultSql.OPEN else VaultSql.PREPARING})")
        // An Open epoch carries the revision its commit incremented.
        writer.execSQL("INSERT INTO vault_meta(id,schemaVersion,vaultId,admissionEpoch," +
            "revision,nextOrdinal,retiredThrough,recoveryState) VALUES(1,3," +
            "X'${hex(vault)}',X'${hex(epoch)}',${if (open) 1 else 0},2,0,0)")
    }

    /** A failed close retains the same child for retry; no namespace release can pass an unconfirmed close. */
    private fun closeLegacyDriver() {
        legacyDriver?.close()
        legacyDriver = null
    }

    private fun hex(id: UUID): String {
        val buffer = java.nio.ByteBuffer.allocate(16)
        buffer.putLong(id.mostSignificantBits); buffer.putLong(id.leastSignificantBits)
        return buffer.array().joinToString("") { "%02x".format(it) }
    }

    /** Relinquish the live owner before raw migration setup, including refused reopen cases. */
    suspend fun closeOwner() {
        owner?.let { success(it.close()) }
        owner = null
    }

    suspend fun reopen(): VaultJournalResult<VaultJournal> {
        closeOwner()
        return open()
    }

    suspend fun stage(request: SecretRequest): VaultJournalResult<StagedCredential> {
        val result = checkNotNull(owner).stage(request)
        captureKeys()
        return result
    }

    suspend fun request(
        operation: UUID = UUID.randomUUID(), binding: UUID = UUID.randomUUID(),
        scope: ByteArray = "synthetic-provider-scope".toByteArray(),
        secret: ByteArray = "synthetic-secret-canary".toByteArray(),
        expectedBinding: Long = 0, expectedSecret: Long = 0,
        purpose: SecretPurpose = SecretPurpose.ProviderCredential,
        kind: SecretOperationKind = SecretOperationKind.Put,
    ): SecretRequest {
        val status = success(checkNotNull(owner).status())
        return checkNotNull(SecretRequest.create(SecretRequestIdentity(status.vault, status.epoch, operation,
            binding, expectedBinding, expectedSecret, purpose, kind), scope, secret))
    }

    fun <T> query(block: (SQLiteConnection) -> T): T = BundledSQLiteDriver().open(database.path).use(block)
    fun count(table: String): Long {
        require(table in setOf("secret_operations", "secret_generations", "secret_bindings", "admission_epochs"))
        return query { db -> db.prepare("SELECT COUNT(*) FROM $table").use { check(it.step()); it.getLong(0) } }
    }
    fun execute(sql: String) = query { db -> db.prepare(sql).use { it.step(); Unit } }
    /** Hostile on-disk edits occur only after Room closes; no competing fixture writer race. */
    suspend fun mutate(sql: String) {
        success(checkNotNull(owner).close())
        owner = null
        execute(sql)
        success(open())
    }
    fun generationId(): UUID = query { db -> db.prepare("SELECT generation FROM secret_generations").use {
        check(it.step()); VaultSql.id(it.getBlob(0))
    } }
    fun generationKey(): GenerationKey = query { db -> db.prepare("SELECT keyId FROM secret_generations").use {
        check(it.step()); GenerationKey(VaultSql.id(it.getBlob(0)))
    } }
    fun epochKey(): EpochKey = query { db -> db.prepare("SELECT keyId FROM admission_epochs").use {
        check(it.step()); EpochKey(VaultSql.id(it.getBlob(0)))
    } }
    fun record(): File = query { db -> db.prepare("SELECT recordId FROM secret_generations").use {
        check(it.step()); File(directory, "records/${VaultSql.id(it.getBlob(0))}.record/envelope.bin")
    } }

    private fun captureKeys() {
        if (!database.exists() || database.length() == 0L) return
        query { db ->
            for ((table, target) in listOf("admission_epochs" to mac, "secret_generations" to aes)) {
                db.prepare("SELECT keyId FROM $table").use { statement ->
                    while (statement.step()) target.add(VaultSql.id(statement.getBlob(0)))
                }
            }
        }
    }

    override fun close() {
        VaultJournalProbe.callback = null
        VaultJournalProbe.failure = null
        VaultFileProbe.callback = null
        VaultFileProbe.failure = null
        closeLegacyDriver()
        captureKeys()
        runBlocking { owner?.let { success(it.close()) }; owner = null }
        for (id in aes) assertTrue(KeystoreRecords(context).deleteRevoked(GenerationKey(id)) is VaultCryptoResult.Success)
        for (id in mac) assertTrue(KeystoreRequestMac(context).deleteRetired(EpochKey(id)) is VaultCryptoResult.Success)
        assertArrayEquals(markerBytes, marker.readBytes())
        check(sandbox.canonicalFile.parentFile == real.noBackupFilesDir.canonicalFile)
        Files.walkFileTree(sandbox.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        fun <T> success(result: VaultJournalResult<T>): T {
            assertTrue("Expected success: $result", result is VaultJournalResult.Success)
            return (result as VaultJournalResult.Success<T>).value
        }
        fun failure(reason: VaultJournalFailure, result: VaultJournalResult<*>) {
            assertTrue("Expected failure: $result", result is VaultJournalResult.Failure)
            assertEquals(reason, (result as VaultJournalResult.Failure).reason)
        }
    }
}
