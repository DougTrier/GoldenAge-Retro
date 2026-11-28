/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Owned SQLite migration and durable queue canaries; never opens the installed app's history or media. */
@RunWith(AndroidJUnit4::class)
class TransferCompletionStorage1200Test {
    @Test fun additiveVersionOneMigrationPreservesSealedIntentAndExactSource() = fixture { file ->
        val owner = key()
        val source = TransferSource1200("Game/game.bin", 4, 7, "1".repeat(64))
        val first = TransferFolderAccess1200(file, Any()) { true }
        val declared = first.use {
            it.begin(owner)
            val nonce = key()
            assertNull(it.page(owner, nonce, 1, 0, listOf(source)) {}.refusal)
            checkNotNull(it.seal(owner, nonce, false).declared)
        }
        TransferIntentDatabase1200(file).use { database ->
            database.transaction {
                listOf("receiving_work", "receiving_reference", "receiving_item").forEach {
                    database.sql.execSQL("DROP TABLE $it")
                }
                database.sql.version = 1
            }
        }
        TransferFolderAccess1200(file, Any(), existingHistory = { true }) { true }.use { migrated ->
            migrated.begin(key())
            assertEquals(declared.folder, migrated.resolve(declared.intentId, source.path, source.size, source.sha256)
                .first?.folder)
            assertEquals(source, migrated.source(declared.folder.id, source.path).first?.source)
        }
        TransferIntentDatabase1200(file, true).use { database ->
            assertEquals(2, database.sql.version)
            assertEquals(1L, TransferIntentDatabase1200.number(database.sql, "SELECT COUNT(*) FROM receiving_intent"))
            assertEquals(0L, TransferIntentDatabase1200.number(database.sql, "SELECT COUNT(*) FROM receiving_work"))
        }
    }

    @Test fun completionWorkIsIdempotentAndInterruptedFanoutRollsBackAcrossReopen() = fixture { file ->
        TransferIntentDatabase1200(file).use { database ->
            database.sql.execSQL("INSERT INTO receiving_folder(id,destination) VALUES('owned','owned')")
            val index = TransferCompletionIndex1200(database) { true }
            val member = item("member", "game.bin")
            val descriptor = item("descriptor", "disc.cue")
            index.restore(listOf(member, descriptor)) {}
            index.references(descriptor, listOf(member.path))
            index.enqueue(member.id)
            index.enqueue(member.id)
            assertEquals(2L, TransferIntentDatabase1200.number(database.sql, "SELECT COUNT(*) FROM receiving_work"))
            val interrupted = runCatching { database.transaction {
                index.finish(member.id, member.copy(state = ItemState.Published))
                error("owned interruption before commit")
            } }
            assertTrue(interrupted.isFailure)
        }
        TransferIntentDatabase1200(file, true).use { database ->
            val index = TransferCompletionIndex1200(database) { true }
            assertEquals("member", index.item("owned", "game.bin"))
            assertEquals(2L, TransferIntentDatabase1200.number(database.sql, "SELECT COUNT(*) FROM receiving_work"))
            index.finish("descriptor", null)
            index.finish("member", item("member", "game.bin").copy(state = ItemState.Published))
            assertEquals("descriptor", index.next())
            index.finish("descriptor", item("descriptor", "disc.cue").copy(state = ItemState.Published))
            assertNull(index.next())
        }
    }

    private fun item(id: String, path: String) = TransferItem(id, path, 4, 7, null, 4, ItemState.Verified,
        sourceSha256 = "1".repeat(64), folderId = "owned", destination = "owned")

    private fun key() = UUID.randomUUID().toString().replace("-", "")

    private fun fixture(test: (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val file = File(context.cacheDir, "completion1200-${UUID.randomUUID()}.db")
        try { test(file) } finally {
            listOf("", "-wal", "-shm", "-journal").forEach {
                val owned = File(file.path + it)
                assertTrue("owned metadata cleanup", !owned.exists() || owned.delete())
            }
        }
    }
}
