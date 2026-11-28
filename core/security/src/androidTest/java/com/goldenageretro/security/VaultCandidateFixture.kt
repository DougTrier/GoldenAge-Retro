/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.Os
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import java.util.UUID
import com.goldenageretro.security.VaultJournalFixture.Companion.success

/** Move only a closed synthetic fresh vault into a synthetic intent; retain exact test-owned key cleanup. */
internal class VaultCandidateFixture private constructor(
    val source: VaultJournalFixture, val layout: VaultArchiveFixture,
    val intent: VaultControlRecord.Replacement, val status: VaultJournalStatus, val key: EpochKey,
) : AutoCloseable {
    val root = File(layout.container, intent.candidate.root.toString())
    val database = File(root, "journal.db")
    val context get() = layout.context
    suspend fun inspect() = VaultJournal.inspectReplacementCandidate(context, intent)
    fun <T> connection(block: (SQLiteConnection) -> T) = BundledSQLiteDriver().open(database.path).use(block)
    fun execute(sql: String) = connection { it.execSQL(sql) }

    override fun close() {
        try { layout.close() } finally { source.close() }
    }

    companion object {
        suspend fun create(repaired: Boolean = false): VaultCandidateFixture {
            val source = VaultJournalFixture()
            var layout: VaultArchiveFixture? = null
            try {
                val status = if (repaired) {
                    // Normal opening no longer bootstraps a v1 layout, so the reserved-but-keyless
                    // state is written as data instead of produced by interrupting an open.
                    source.createLegacyVault(VaultJournalFixture.LegacyStage.RowsWithoutKey)
                    val owner = success(source.open(bootstrapRecovery = true))
                    val preparation = success(owner.inspectBootstrapRecovery())
                    val result = success(owner.repairBootstrap(preparation.epoch))
                    success(source.open()) // Capture the new exact fixture-owned key for deterministic cleanup.
                    result
                } else success(success(source.open()).status())
                val key = source.epochKey()
                source.closeOwner()
                val owned = VaultArchiveFixture().also { layout = it }
                val before = owned.observe()
                val intent = VaultControlRecord.Replacement(UUID.randomUUID(),
                    VaultRootIdentity(UUID.randomUUID(), status.vault),
                    VaultNamespaceObservation(before.base, checkNotNull(before.parent), checkNotNull(before.container)),
                    VaultControlObservation(null), VaultControlObservation(null), before.roots)
                success(VaultJournal.publishReplacementIntent(owned.context,
                    checkNotNull(VaultIntentPublication.create(before, intent))))
                val result = VaultCandidateFixture(source, owned, intent, status, key)
                Os.rename(source.directory.path, result.root.path)
                return result
            } catch (error: Throwable) {
                try { layout?.close() } finally { source.close() }
                throw error
            }
        }
    }
}
