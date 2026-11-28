/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** Preserve the last activated revision before Forget can remove the current generation pointer. */
internal object VaultSchemaTwoToThree : Migration(2, 3) {
    override fun migrate(connection: SQLiteConnection) {
        // Room encloses migration in its transaction. Validate before changing the source schema;
        // a broken pointer must not become a fabricated zero revision or guessed prior generation.
        connection.prepare("SELECT b.binding,b.purpose,b.bindingRevision,b.currentGeneration," +
            "g.binding,g.secretRevision,g.state,g.lastError,typeof(b.binding),typeof(b.purpose)," +
            "typeof(b.bindingRevision),typeof(b.currentGeneration),typeof(g.binding),typeof(g.secretRevision),typeof(g.state) " +
            "FROM secret_bindings b LEFT JOIN secret_generations g ON g.generation=b.currentGeneration LIMIT 161").use {
            var count = 0
            while (it.step()) {
                check(++count <= 160)
                check(it.getText(8) == "blob" && it.getBlob(0).size == 16)
                check(it.getText(9) == "integer" && it.getLong(1) in 1..3)
                check(it.getText(10) == "integer" && it.getLong(2) >= 0)
                if (it.isNull(3)) check(it.getLong(2) == 0L) else {
                    check(it.getLong(2) > 0 && it.getText(11) == "blob" && it.getBlob(3).size == 16)
                    check(it.getText(12) == "blob" && it.getBlob(4).contentEquals(it.getBlob(0)))
                    check(it.getText(13) == "integer" && it.getLong(5) > 0)
                    check(it.getText(14) == "integer" && it.getLong(6) == 4L && it.isNull(7))
                }
            }
        }
        connection.execSQL("ALTER TABLE secret_bindings ADD COLUMN secretRevision INTEGER NOT NULL DEFAULT 0")
        VaultJournalProbe.reached(VaultJournalStep.RevisionColumnAdded)
        connection.execSQL("UPDATE secret_bindings SET secretRevision=COALESCE((SELECT g.secretRevision FROM secret_generations g " +
            "WHERE g.generation=secret_bindings.currentGeneration),0)")
        VaultJournalProbe.reached(VaultJournalStep.RevisionValuesCopied)
        connection.execSQL("UPDATE vault_meta SET schemaVersion=3 WHERE schemaVersion=2")
        VaultJournalProbe.reached(VaultJournalStep.RevisionMetadataUpdated)
    }
}
