/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.database.SQLException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.util.UUID
import org.junit.Assert.*

/** Isolated original source/intent and exact owned aliases; no global fixture or Keystore sweep. */
internal class VaultPreparationFixture(
    val layout: VaultArchiveFixture, val intent: VaultControlRecord.Replacement,
) : AutoCloseable {
    val context get() = layout.context
    val root = File(layout.container, intent.candidate.root.toString())
    val database = File(root, "journal.db")
    private val keys = mutableSetOf<UUID>()

    data class Row(val vault: UUID, val epoch: UUID, val key: UUID, val revision: Long)

    /** Read only committed test-owned identities; a still-uncommitted creation may have no visible row. */
    fun row(): Row? = try {
        BundledSQLiteDriver().open(database.canonicalPath,
            SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW or SQLITE_OPEN_FULLMUTEX).use { db ->
            db.prepare("SELECT vaultId,admissionEpoch,keyId,revision FROM vault_meta " +
                "JOIN admission_epochs ON admissionEpoch=epoch WHERE id=1").use {
                if (!it.step()) null else Row(VaultSql.id(it.getBlob(0)), VaultSql.id(it.getBlob(1)),
                    VaultSql.id(it.getBlob(2)), it.getLong(3))
            }
        }
    } catch (_: SQLException) { null }

    suspend fun request() = checkNotNull(VaultCandidatePreparation.create(layout.observe(), intent))
    suspend fun prepare(): VaultJournalResult<VaultCandidateReadiness> = prepare(request())
    suspend fun prepare(request: VaultCandidatePreparation): VaultJournalResult<VaultCandidateReadiness> =
        try { VaultJournal.prepareReplacementCandidate(context, request) } finally { captureKey() }

    fun captureKey() {
        if (!database.isFile || database.length() == 0L) return
        try {
            BundledSQLiteDriver().open(database.canonicalPath,
                SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW or SQLITE_OPEN_FULLMUTEX).use { db ->
                db.prepare("SELECT keyId FROM admission_epochs").use {
                    while (it.step()) keys.add(VaultSql.id(it.getBlob(0)))
                }
            }
        } catch (_: SQLException) { /* Uncommitted schema has no key; actual death verification classifies first. */ }
    }

    fun assertPreserved() {
        assertArrayEquals(VaultControlCodec.encode(intent), File(layout.container, "replacement.bin").readBytes())
        assertArrayEquals(SOURCE, File(layout.container, "${UUID(0, 10)}/journal.db").readBytes())
        assertArrayEquals(layout.retained, layout.marker.readBytes())
        assertFalse(File(layout.container, "selected.bin").exists())
        assertFalse(File(layout.container, "completed.bin").exists())
    }

    override fun close() {
        VaultPreparationProbe.callback = null
        VaultJournalProbe.callback = null
        captureKey()
        try {
            for (key in keys) assertTrue(KeystoreRequestMac(context).deleteRetired(EpochKey(key)) is VaultCryptoResult.Success)
        } finally { layout.close() }
    }

    companion object {
        val SOURCE = byteArrayOf(71, 19, 3)
        suspend fun create(
            layout: VaultArchiveFixture = VaultArchiveFixture(), sourceSize: Long = 3,
            historicalIntent: Boolean = false,
        ): VaultPreparationFixture {
            try {
                val source = File(layout.container, UUID(0, 10).toString())
                VaultArchiveFixture.mkdir(source)
                VaultArchiveFixture.write(File(source, "journal.db"), SOURCE)
                if (sourceSize != 3L) java.io.RandomAccessFile(File(source, "journal.db"), "rw").use {
                    it.setLength(sourceSize)
                }
                // Model an already-durable intent from before current admission limits. This
                // fixture does not claim that today's publisher accepts over-budget new work.
                val intent = if (historicalIntent) {
                    VaultIntentPublisherTest.intent(layout.observe()).also {
                        layout.source(VaultControlSlot.Replacement, VaultControlCodec.encode(it))
                    }
                } else VaultCandidateAllocatorTest.publishIntent(layout)
                success(VaultJournal.allocateReplacementCandidate(layout.context,
                    VaultCandidateAllocatorTest.allocation(layout, intent)))
                return VaultPreparationFixture(layout, intent)
            } catch (error: Throwable) { layout.close(); throw error }
        }
    }
}
