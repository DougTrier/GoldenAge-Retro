/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.database.sqlite.SQLiteDatabase
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Two exact recovery canaries: only a fresh proof-owned journal, database and four synthetic media bytes. */
@RunWith(AndroidJUnit4::class)
class TransferHistoryLoss1200Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val stores = ArrayList<TransferStore>()

    @Test fun acknowledgedFolderJournalCannotSilentlyReplaceMissingIntentDatabase() = fixture { journal ->
        val bytes = byteArrayOf(1, 2, 3, 4)
        val source = TransferSource1200("history1200-${key()}/game.bin", bytes.size.toLong(), 7,
            TransferStore.sha256(bytes))
        val original = store(journal)
        val legacy = publishedLegacy(original)
        val owner = key()
        original.folderIntents.begin(owner)
        val nonce = key()
        assertNull(original.folderIntents.page(owner, nonce, 1, 0, listOf(source)) {}.refusal)
        val declared = original.folderIntents.seal(owner, nonce, false)
        assertNull(declared.refusal)
        val planned = original.planDeclared(checkNotNull(declared.declared).intentId, source)
        assertNull(planned.second)
        val item = checkNotNull(planned.first)
        assertNull(original.write(item.id, 0, bytes, bytes.size, source.sha256))
        assertTrue(original.publish(item.id))
        original.folderIntents.close()
        assertReconnected(journal, checkNotNull(declared.declared), source, item)
        removeMetadata(journal)

        val restored = store(journal)
        assertEquals(ItemState.Published, restored.get(item.id)?.state)
        val next = key()
        restored.folderIntents.begin(next)
        val reply = restored.folderIntents.page(next, key(), 1, 0, listOf(source)) {}
        assertArrayEquals("published canary is preserved", bytes, read(checkNotNull(item.uri)))
        assertEquals("acknowledged folder history must not be silently replaced",
            FolderRefusal1200.HistoryUnavailable, reply.refusal)
        assertFalse("refusal must not create replacement history", metadata(journal).exists())
        assertEquals(item.id, restored.get(item.id)?.id)
        metadata(journal).writeBytes(byteArrayOf())
        val empty = restored.folderIntents.page(next, key(), 1, 0, listOf(source)) {}
        assertEquals("known history cannot be replaced by an empty database",
            FolderRefusal1200.HistoryUnavailable, empty.refusal)
        assertEquals(0L, metadata(journal).length())
        assertArrayEquals(bytes, read(checkNotNull(item.uri)))
        assertArrayEquals(byteArrayOf(9, 8, 7, 6), read(checkNotNull(legacy.uri)))
    }

    @Test fun unknownVersionZeroTableWithSqliteLikeNameIsNotEmptyHistory() = fixture { journal ->
        val file = metadata(journal)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL("CREATE TABLE sqlitex_owner(value TEXT NOT NULL)")
            database.execSQL("INSERT INTO sqlitex_owner(value) VALUES('owned-canary')")
            database.version = 0
            database.execSQL("PRAGMA application_id=0")
        }
        val before = file.readBytes()
        val reply = TransferFolderAccess1200(file, Any()) { true }.use { folders ->
            val owner = key()
            folders.begin(owner)
            val source = TransferSource1200("Game/game.bin", 4, 7, "1".repeat(64))
            folders.page(owner, key(), 1, 0, listOf(source)) {}
        }
        assertEquals("unknown version zero table must be refused",
            FolderRefusal1200.HistoryUnavailable, reply.refusal)
        assertArrayEquals("unknown history must remain byte-identical", before, file.readBytes())
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            assertEquals(0, database.version)
            assertEquals(0L, TransferIntentDatabase1200.number(database, "PRAGMA application_id"))
            database.rawQuery("SELECT value FROM sqlitex_owner", null).use { cursor ->
                assertTrue(cursor.moveToFirst()); assertEquals("owned-canary", cursor.getString(0))
            }
        }
    }

    private fun store(journal: File): TransferStore = TransferStore(context, journal) { Long.MAX_VALUE }
        .also { stores.add(it) }

    private fun publishedLegacy(receiver: TransferStore): TransferItem {
        val bytes = byteArrayOf(9, 8, 7, 6)
        val source = TransferStore.sha256(bytes)
        val reply = receiver.plan("legacy-history1200-${key()}/game.bin", bytes.size.toLong(), 7, source)
        assertNull(reply.second)
        val item = checkNotNull(reply.first)
        assertNull(receiver.write(item.id, 0, bytes, bytes.size, source))
        assertTrue(receiver.publish(item.id))
        return item
    }

    private fun assertReconnected(journal: File, declared: DeclaredFolder1200, source: TransferSource1200,
        item: TransferItem) {
        val receiver = store(journal)
        val owner = key()
        val nonce = key()
        receiver.folderIntents.begin(owner)
        assertNull(receiver.folderIntents.page(owner, nonce, 1, 0, listOf(source)) {}.refusal)
        val next = receiver.folderIntents.seal(owner, nonce, false)
        assertNull(next.refusal)
        assertEquals(declared.folder, next.declared?.folder)
        assertEquals(item.id, receiver.planDeclared(checkNotNull(next.declared).intentId, source).first?.id)
        receiver.folderIntents.close()
    }

    private fun read(uri: String): ByteArray = checkNotNull(context.contentResolver.openInputStream(uri.toUri()))
        .use { it.readBytes() }

    private fun metadata(journal: File): File = File(journal.path + ".folders.db")
    private fun key(): String = UUID.randomUUID().toString().replace("-", "")

    private fun removeMetadata(journal: File) {
        assertEquals(context.cacheDir.canonicalFile, journal.parentFile?.canonicalFile)
        listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
            val owned = File(metadata(journal).path + suffix)
            assertTrue("only owned metadata cleanup", !owned.exists() || owned.delete())
        }
    }

    private fun fixture(body: (File) -> Unit) {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val journal = File(context.cacheDir, "history1200-${key()}.jsonl")
        try { body(journal) } finally {
            val problems = ArrayList<String>()
            stores.forEach { store -> runCatching { store.folderIntents.close() }
                .onFailure { problems += it.javaClass.simpleName } }
            stores.flatMap { store -> store.all().mapNotNull { it.uri } }.toSet().forEach { uri ->
                runCatching {
                    context.contentResolver.delete(uri.toUri(), null, null)
                    context.contentResolver.query(uri.toUri(), arrayOf(MediaStore.MediaColumns._ID),
                        null, null, null)?.use { cursor -> assertFalse("owned media is removed", cursor.moveToFirst()) }
                        ?: error("owned cleanup query returned no cursor")
                }.onFailure { problem -> problems += problem.javaClass.simpleName }
            }
            runCatching { removeMetadata(journal) }.onFailure { problems += it.javaClass.simpleName }
            if (journal.exists() && !journal.delete()) problems += "owned journal"
            assertTrue("owned recovery cleanup: ${problems.joinToString()}", problems.isEmpty())
        }
    }
}
