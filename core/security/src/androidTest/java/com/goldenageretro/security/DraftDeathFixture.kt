/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.Process
import android.system.Os
import android.system.OsConstants
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail

/**
 * Shared oracles for the baseline 528 process-death families: the exact durable state a kill
 * leaves, draft reads that tell absence from loss, and the marker a killed process hands its fresh
 * successor. Synthetic sessions only; nothing here enumerates the Keystore or holds draft text.
 */
internal object DraftDeathFixture {
    /** Owner plus base revision, the whole of a draft's authority. */
    val scope: ByteArray get() = "draft:process-death:base=7".toByteArray()

    /** Stable per-session identities, so the fresh process names exactly what the killed one wrote. */
    fun id(session: UUID, role: String): UUID = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))

    suspend fun request(f: VaultJournalFixture, binding: UUID, operation: UUID, text: ByteArray): SecretRequest =
        f.request(operation = operation, binding = binding, scope = scope, secret = text,
            purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft)

    suspend fun save(f: VaultJournalFixture, binding: UUID, operation: UUID, text: ByteArray) {
        request(f, binding, operation, text).use { success(f.stage(it)) }
    }

    suspend fun saveAgain(f: VaultJournalFixture, binding: UUID, previous: UUID, operation: UUID,
        text: ByteArray): VaultJournalResult<StagedCredential> =
        request(f, binding, operation, text).use { checkNotNull(f.owner).restageSecretDraft(previous, it) }

    /** The draft's current text; any refusal fails the caller, so a lost key or record is never read as absence. */
    suspend fun read(journal: VaultJournal, binding: UUID): ByteArray {
        var seen: ByteArray? = null
        success(journal.withSecretDraft(binding, scope) { seen = it.copyOf() })
        return checkNotNull(seen)
    }

    /** No current save is Conflict exactly: absence, never a key or record failure, which would be loss. */
    suspend fun absent(journal: VaultJournal, binding: UUID) = failure(VaultJournalFailure.Conflict,
        journal.withSecretDraft(binding, scope) { fail("an absent draft must release nothing") })

    fun staged(f: VaultJournalFixture, binding: UUID): Long = f.query { db ->
        db.prepare("SELECT COUNT(*) FROM secret_generations WHERE binding=? AND state=${VaultSql.STAGED}").use {
            it.bindBlob(1, VaultSql.bytes(binding)); check(it.step()); it.getLong(0)
        }
    }

    fun inFlight(f: VaultJournalFixture): Long = f.query { db ->
        db.prepare("SELECT COUNT(*) FROM secret_operations WHERE ${VaultSql.IN_FLIGHT}").use { check(it.step()); it.getLong(0) }
    }

    fun currentEpoch(f: VaultJournalFixture): UUID = f.query { db ->
        db.prepare("SELECT admissionEpoch FROM vault_meta WHERE id=1").use { check(it.step()); VaultSql.id(it.getBlob(0)) }
    }

    /** Where one save's receipt and its generation's provenance live: (receipt epoch, origin epoch). */
    fun provenance(f: VaultJournalFixture, operation: UUID): Pair<UUID, UUID?> = f.query { db ->
        db.prepare("SELECT o.epoch,g.originEpoch FROM secret_operations o JOIN secret_generations g " +
            "ON g.generation=o.generation WHERE o.operation=?").use {
            it.bindBlob(1, VaultSql.bytes(operation)); check(it.step())
            val found = VaultSql.id(it.getBlob(0)) to (if (it.isNull(1)) null else VaultSql.id(it.getBlob(1)))
            check(!it.step()); found
        }
    }

    /** A finished discard or abandonment: receipt and generation terminal, key gone, both record bundles gone. */
    fun assertDiscarded(f: VaultJournalFixture, operation: UUID) {
        val (key, record) = f.query { db ->
            db.prepare("SELECT o.phase,o.terminalResult,g.state,g.lastError,g.keyId,g.recordId FROM secret_operations o " +
                "JOIN secret_generations g ON g.generation=o.generation WHERE o.operation=?").use {
                it.bindBlob(1, VaultSql.bytes(operation)); check(it.step())
                assertEquals(VaultSql.FORGOTTEN.toLong(), it.getLong(0))
                assertEquals(VaultSql.ABANDONED_RESERVATION.toLong(), it.getLong(1))
                assertEquals(VaultSql.FORGOTTEN.toLong(), it.getLong(2))
                assertEquals(VaultSql.ABANDONED_RESERVATION.toLong(), it.getLong(3))
                val found = GenerationKey(VaultSql.id(it.getBlob(4))) to VaultSql.id(it.getBlob(5))
                check(!it.step()); found
            }
        }
        assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.context).inspect(key) as VaultCryptoResult.Failure).reason)
        for (suffix in listOf("record", "pending")) assertFalse(File(f.directory, "records/$record.$suffix").exists())
    }

    /**
     * Committed rows, both record bundles of every generation and the presence of every key: all a
     * kill could leave half-done. Read through a separate connection, so a transaction the killed
     * process had not committed is invisible here exactly as it is to the fresh process.
     */
    fun durable(f: VaultJournalFixture): String {
        val lines = mutableListOf<String>()
        val generations = mutableListOf<Pair<UUID, UUID>>()
        val epochs = mutableListOf<UUID>()
        f.query { db ->
            for (sql in tables) db.prepare(sql).use { while (it.step()) lines += it.getText(0) }
            db.prepare("SELECT keyId,recordId FROM secret_generations").use {
                while (it.step()) generations += VaultSql.id(it.getBlob(0)) to VaultSql.id(it.getBlob(1))
            }
            db.prepare("SELECT keyId FROM admission_epochs").use { while (it.step()) epochs += VaultSql.id(it.getBlob(0)) }
        }
        lines.sort()
        for ((key, record) in generations.sortedBy { it.first }) {
            lines += "aes $key ${state(KeystoreRecords(f.context).inspect(GenerationKey(key)))}"
            for (suffix in listOf("record", "pending")) lines += "$record.$suffix ${bundle(File(f.directory, "records/$record.$suffix"))}"
        }
        for (key in epochs.sorted()) lines += "mac $key ${state(KeystoreRequestMac(f.context).inspect(EpochKey(key)))}"
        return lines.joinToString("\n")
    }

    /** One nonsecret line per ordinary provider row: revision, reference and the configuration's digest. */
    suspend fun ordinary(store: ProviderStore, provider: UUID): String {
        val record = checkNotNull(store.read(provider).record)
        val reference = record.reference
        return listOf(record.revision, reference?.vault, reference?.generation, reference?.secretRevision,
            digest(record.configuration.encode())).joinToString("|")
    }

    fun digest(text: String): String = digest(text.toByteArray(Charsets.UTF_8))
    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    fun writeMarker(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size in 1..MAX_MARKER)
        val fd = Os.open(file.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        FileOutputStream(fd).use { it.write(bytes); it.fd.sync() }
    }

    fun readMarker(file: File): JSONObject {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_nlink == 1L &&
                stat.st_mode and 63 == 0 && stat.st_size in 1..MAX_MARKER)
            val bytes = ByteArray(stat.st_size.toInt()); var offset = 0
            while (offset < bytes.size) { val count = input.read(bytes, offset, bytes.size - offset); check(count > 0); offset += count }
            check(input.read() == -1); JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }

    /** The marker's own provenance: a different process, same session and cut, SQLite's durable writer policy. */
    fun checkMarker(marker: JSONObject, request: JournalDeathRequest, policy: Boolean = true) {
        check(marker.getInt("format") == 1 && marker.getString("session") == request.session.toString() &&
            marker.getString("cut") == request.cut && marker.getInt("pid") != Process.myPid())
        if (policy) {
            assertEquals(2L, marker.getLong("synchronous")); assertEquals(1L, marker.getLong("foreignKeys"))
            assertEquals("wal", marker.getString("journal"))
        }
    }

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun state(result: VaultCryptoResult<*>): String = when (result) {
        is VaultCryptoResult.Success -> "present"
        is VaultCryptoResult.Failure -> if (result.reason == CryptoFailure.MissingKey) "missing" else "failed:${result.reason}"
    }

    private fun bundle(directory: File): String {
        if (!directory.exists()) return "absent"
        val payload = File(directory, "envelope.bin")
        return if (payload.exists()) digest(payload.readBytes()) else "empty"
    }

    private const val MAX_MARKER = 8192

    private val tables = listOf(
        "SELECT 'meta|'||quote(vaultId)||'|'||quote(admissionEpoch)||'|'||revision||'|'||nextOrdinal||'|'||retiredThrough FROM vault_meta",
        "SELECT 'epoch|'||quote(epoch)||'|'||ordinal||'|'||quote(keyId)||'|'||state FROM admission_epochs",
        "SELECT 'binding|'||quote(binding)||'|'||purpose||'|'||bindingRevision||'|'||quote(currentGeneration) FROM secret_bindings",
        "SELECT 'generation|'||quote(generation)||'|'||quote(binding)||'|'||state||'|'||quote(lastError)||'|'||" +
            "quote(originEpoch)||'|'||quote(originOperation)||'|'||quote(keyId)||'|'||quote(recordId) FROM secret_generations",
        "SELECT 'receipt|'||quote(epoch)||'|'||quote(operation)||'|'||kind||'|'||phase||'|'||quote(terminalResult) FROM secret_operations",
    )
}
