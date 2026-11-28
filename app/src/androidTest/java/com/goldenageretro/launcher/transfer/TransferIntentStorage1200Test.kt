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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic app-private metadata only; no shared-media mutation, listener, credentials or installed-app journal. */
@RunWith(AndroidJUnit4::class)
class TransferIntentStorage1200Test {
    @Test fun duplicatePagesAreIdempotentAndSealedIdentitySurvivesReopen() = fixture { file ->
        val source = source("Game/game.bin")
        val nonce = key()
        val first = access(file)
        val owner = key()
        first.begin(owner)
        assertEquals(1, first.page(owner, nonce, 1, 0, listOf(source)) {}.prepared)
        assertEquals(1, first.page(owner, nonce, 1, 0, listOf(source)) {}.prepared)
        val sealed = first.seal(owner, nonce, false)
        assertNull(sealed.refusal)
        assertNotNull(sealed.declared)
        first.end(owner)
        first.close()
        access(file).use { reopened ->
            val next = key()
            reopened.begin(next)
            assertEquals(sealed.declared, declare(reopened, next, listOf(source)))
            assertEquals(sealed.declared, reopened.seal(next, nonce, false).declared)
        }
    }

    @Test fun crossPageAliasesAndAncestorsRefuseWithoutPartiallyAddingThePage() = fixture { file ->
        access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            for (pair in listOf("Game/A.bin" to "Game/a.bin", "Game/é.bin" to "Game/e\u0301.bin",
                "Game/a" to "Game/a/b", "Game/a/b" to "Game/a")) {
                val nonce = key()
                assertEquals(1, folders.page(owner, nonce, 3, 0, listOf(source(pair.first))) {}.prepared)
                val refused = folders.page(owner, nonce, 3, 1,
                    listOf(source("Other/valid-$nonce.bin"), source(pair.second))) {}
                assertEquals(FolderRefusal1200.NameConflict, refused.refusal)
                assertEquals(FolderRefusal1200.InvalidIntent, folders.seal(owner, nonce, false).refusal)
            }
        }
    }

    @Test fun missingMemberCanExtendTheSameUnambiguousFolderAndChangedBytesCannotRebindIt() = fixture { file ->
        access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            val descriptor = declare(folders, owner, listOf(source("Game/disc.cue")))
            val member = declare(folders, owner, listOf(source("Game/game.bin")))
            assertEquals(descriptor.folder, member.folder)
            val changed = declare(folders, owner, listOf(source("Game/game.bin", "2".repeat(64))))
            assertNotEquals(member.folder, changed.folder)
            assertEquals("1".repeat(64), folders.source(member.folder.id, "Game/game.bin").first?.source?.sha256)
            assertEquals("2".repeat(64), folders.source(changed.folder.id, "Game/game.bin").first?.source?.sha256)
        }
    }

    @Test fun ambiguousExtensionRequiresAnExplicitSeparateGeneration() = fixture { file ->
        access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            val original = declare(folders, owner, listOf(source("Game/a.bin")))
            val separate = declare(folders, owner, listOf(source("Game/a.bin")), true)
            assertNotEquals(original.folder, separate.folder)
            val nonce = key()
            assertEquals(1, folders.page(owner, nonce, 1, 0, listOf(source("Game/b.bin"))) {}.prepared)
            assertEquals(FolderRefusal1200.Ambiguous, folders.seal(owner, nonce, false).refusal)
            val chosen = folders.seal(owner, nonce, true)
            assertNull(chosen.refusal)
            assertNotEquals(original.folder, chosen.declared?.folder)
            assertNotEquals(separate.folder, chosen.declared?.folder)
        }
    }

    @Test fun stopRevokesLiveAccessWhileSealedHistoryAndOriginalSourcesRemain() = fixture { file ->
        access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            val declared = declare(folders, owner, listOf(source("Game/a.bin")))
            folders.end(owner)
            assertEquals(FolderRefusal1200.InvalidIntent,
                folders.resolve(declared.intentId, "Game/a.bin", 4, "1".repeat(64)).second)
            assertEquals(FolderRefusal1200.InvalidIntent,
                folders.page(owner, key(), 1, 0, listOf(source("Game/b.bin"))) {}.refusal)
            val next = key()
            folders.begin(next)
            assertEquals(declared, declare(folders, next, listOf(source("Game/a.bin"))))
        }
    }

    @Test fun actualDatabaseRequestsWalFullForeignKeysAndRollsBackAnInterruptedTransaction() = fixture { file ->
        TransferIntentDatabase1200(file).use { database ->
            assertEquals(2L, TransferIntentDatabase1200.number(database.sql, "PRAGMA synchronous"))
            assertEquals(1L, TransferIntentDatabase1200.number(database.sql, "PRAGMA foreign_keys"))
            database.sql.rawQuery("PRAGMA journal_mode", null).use { cursor ->
                assertTrue(cursor.moveToFirst()); assertEquals("wal", cursor.getString(0))
            }
            val outcome = runCatching { database.transaction {
                database.sql.execSQL("INSERT INTO intent_draft(nonce,owner,expected) VALUES('owned','owned',1)")
                error("owned interruption before commit")
            } }
            assertTrue(outcome.isFailure)
            assertEquals(0L, TransferIntentDatabase1200.number(database.sql, "SELECT COUNT(*) FROM intent_draft"))
        }
        TransferIntentDatabase1200(file).use { database ->
            assertEquals(0L, TransferIntentDatabase1200.number(database.sql, "SELECT COUNT(*) FROM intent_draft"))
        }
    }

    @Test fun corruptAndUnknownVersionHistoryIsRefusedWithoutDeletingCanaryBytes() = fixture { file ->
        val garbage = ByteArray(4096) { (it % 251).toByte() }
        file.writeBytes(garbage)
        access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            assertEquals(FolderRefusal1200.HistoryUnavailable,
                folders.page(owner, key(), 1, 0, listOf(source("Game/a.bin"))) {}.refusal)
            assertArrayEquals(garbage, file.readBytes())
        }
        assertTrue(file.delete())
        TransferIntentDatabase1200(file).use { it.sql.version = 42 }
        val original = file.readBytes()
        access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            assertEquals(FolderRefusal1200.HistoryUnavailable,
                folders.page(owner, key(), 1, 0, listOf(source("Game/a.bin"))) {}.refusal)
            assertArrayEquals(original, file.readBytes())
        }
    }

    @Test fun streamedUtf16OrderMatchesCanonicalIdentityIncludingSupplementaryCharacters() = fixture { file ->
        val sources = listOf(source("Game/\uE000.bin"), source("Game/🎮.bin"))
        val fingerprint = "baa5a3ea3495cef30573c4cea2c1cc982b8f87da8d86e6f6f40749509da8cb1e"
        assertEquals(fingerprint, checkNotNull(TransferManifest1200.validate(sources).first).id)
        TransferIntentDatabase1200(file).use { database ->
            val preparation = TransferIntentPreparation1200(database) { true }
            val owner = key()
            val nonce = key()
            preparation.stage(owner, nonce, 2, 0, sources.take(1)) {}
            preparation.stage(owner, nonce, 2, 1, sources.drop(1)) {}
            assertEquals(fingerprint, preparation.ready(owner, nonce))
        }
    }

    @Test fun rootlessDeclaredSourcesRecoverTheSameFolderAfterReopen() = fixture { file ->
        val cue = source("disc.cue")
        val bin = source("game.bin", "2".repeat(64))
        val original = access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            declare(folders, owner, listOf(cue, bin))
        }
        access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            val unrelated = declare(folders, owner, listOf(source("notes.txt")))
            assertNotEquals("unrelated source must not infer a destination", original.folder, unrelated.folder)
            val changed = declare(folders, owner, listOf(source(bin.path, "3".repeat(64))))
            assertNotEquals("changed bytes remain separate", original.folder, changed.folder)
            assertEquals(cue, folders.source(original.folder.id, cue.path).first?.source)
            assertEquals(bin, folders.source(original.folder.id, bin.path).first?.source)
            val recovered = declare(folders, owner, listOf(bin))
            assertEquals("known rootless source retains its destination", original.folder, recovered.folder)
        }
    }

    @Test fun rootlessKnownMemberInTwoFoldersRequiresExplicitSeparation() = fixture { file ->
        access(file).use { folders ->
            val owner = key()
            folders.begin(owner)
            val member = source("game.bin", "2".repeat(64))
            val first = declare(folders, owner, listOf(source("disc.cue"), member))
            val second = declare(folders, owner, listOf(source("disc.cue", "3".repeat(64)), member), true)
            assertNotEquals(first.folder, second.folder)
            assertEquals(member, folders.source(first.folder.id, member.path).first?.source)
            assertEquals(member, folders.source(second.folder.id, member.path).first?.source)
            val nonce = key()
            assertEquals(1, folders.page(owner, nonce, 1, 0, listOf(member)) {}.prepared)
            assertEquals("known rootless ambiguity must be explicit", FolderRefusal1200.Ambiguous,
                folders.seal(owner, nonce, false).refusal)
            val separate = folders.seal(owner, nonce, true)
            assertNull(separate.refusal)
            assertNotEquals(first.folder, separate.declared?.folder)
            assertNotEquals(second.folder, separate.declared?.folder)
        }
    }

    @Test fun explicitRootlessContinuationSelectsTheRequestedFolderInsteadOfAnotherFingerprint() = fixture { file ->
        val owner = key()
        access(file).use { folders ->
            folders.begin(owner)
            val first = declare(folders, owner, listOf(source("disc.cue")))
            val member = source("game.bin", "2".repeat(64))
            val other = declare(folders, owner, listOf(member), separate = true)
            val nonce = key()
            assertNull(folders.page(owner, nonce, 1, 0, listOf(member)) {}.refusal)
            val reply = continuation(folders, owner, nonce, first.intentId)
            assertEquals(200, reply.first)
            assertEquals("explicit rootless continuation retains the selected destination",
                "${TransferFolderFiles1200.BASE}/${first.folder.destination}", reply.second?.optString("destination"))
            assertNotEquals(other.folder, first.folder)
            assertEquals(member, folders.source(first.folder.id, member.path).first?.source)
            val wrongReplay = continuation(folders, owner, nonce, other.intentId)
            assertEquals("InvalidIntent", wrongReplay.second?.optString("refusal"))
            val sameReplay = continuation(folders, owner, nonce, first.intentId)
            assertEquals(reply.second?.optString("intent"), sameReplay.second?.optString("intent"))
            folders.end(owner)
            val stopped = continuation(folders, owner, nonce, first.intentId)
            assertEquals("InvalidIntent", stopped.second?.optString("refusal"))
        }
    }

    @Test fun nonStringContinuationIsRefusedBeforeSealing() = fixture { file ->
        val owner = key()
        access(file).use { folders ->
            folders.begin(owner)
            val nonce = key()
            assertNull(folders.page(owner, nonce, 1, 0, listOf(source("game.bin"))) {}.refusal)
            val reply = continuation(folders, owner, nonce, true)
            assertEquals("non-string continuation is a bad request", 400, reply.first)
            assertNull(folders.page(owner, nonce, 1, 0, listOf(source("game.bin"))) {}.declared)
            val incompatible = continuation(folders, owner, nonce, "0".repeat(32), separate = true)
            assertEquals(400, incompatible.first)
            assertNull(folders.page(owner, nonce, 1, 0, listOf(source("game.bin"))) {}.declared)
        }
    }

    @Test fun unknownContinuationCannotSilentlyCreateANewFolder() = fixture { file ->
        val owner = key()
        access(file).use { folders ->
            folders.begin(owner)
            val nonce = key()
            assertNull(folders.page(owner, nonce, 1, 0, listOf(source("game.bin"))) {}.refusal)
            val reply = continuation(folders, owner, nonce, "0".repeat(32))
            assertEquals(200, reply.first)
            assertEquals("unknown continuation must be explicit", "InvalidIntent", reply.second?.optString("refusal"))
            assertNull(folders.page(owner, nonce, 1, 0, listOf(source("game.bin"))) {}.declared)
        }
    }

    @Test fun explicitContinuationCannotRebindAnOverlappingSource() = fixture { file ->
        val owner = key()
        access(file).use { folders ->
            folders.begin(owner)
            val original = source("disc.cue")
            val first = declare(folders, owner, listOf(original))
            val nonce = key()
            assertNull(folders.page(owner, nonce, 1, 0, listOf(source("disc.cue", "3".repeat(64)))) {}.refusal)
            val reply = continuation(folders, owner, nonce, first.intentId)
            assertEquals(200, reply.first)
            assertEquals("continued source conflict must be explicit", "NameConflict",
                reply.second?.optString("refusal"))
            assertEquals(original, folders.source(first.folder.id, original.path).first?.source)
            val separate = folders.seal(owner, nonce, true)
            assertNull(separate.refusal)
            assertNotEquals(first.folder, separate.declared?.folder)
        }
    }

    private fun continuation(folders: TransferFolderAccess1200, owner: String, nonce: String,
        context: Any, separate: Boolean = false): Pair<Int, JSONObject?> {
        val body = JSONObject().put("nonce", nonce).put("seal", true).put("separate", separate)
            .put("continueIntent", context).toString().toByteArray(Charsets.UTF_8)
        val request = Request("POST", "/intent", "", emptyMap(), body)
        val output = ByteArrayOutputStream()
        TransferIntentRoute1200(folders, owner) {}.receive(request).write(output)
        val raw = output.toString(Charsets.UTF_8.name())
        val status = raw.substringBefore("\r\n").split(' ')[1].toInt()
        return status to if (status == 200) JSONObject(raw.substringAfter("\r\n\r\n")) else null
    }

    private fun declare(folders: TransferFolderAccess1200, owner: String, files: List<TransferSource1200>,
        separate: Boolean = false): DeclaredFolder1200 {
        val nonce = key()
        assertNull(folders.page(owner, nonce, files.size, 0, files) {}.refusal)
        val reply = folders.seal(owner, nonce, separate)
        assertNull(reply.refusal)
        return checkNotNull(reply.declared)
    }

    private fun access(file: File) = TransferFolderAccess1200(file, Any()) { true }
    private fun source(path: String, hash: String = "1".repeat(64)) = TransferSource1200(path, 4, 7, hash)
    private fun key() = UUID.randomUUID().toString().replace("-", "")

    private fun fixture(test: (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val file = File(context.cacheDir, "intent1200-${UUID.randomUUID()}.db")
        try { test(file) } finally {
            listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                val owned = File(file.path + suffix)
                assertTrue("owned metadata cleanup", !owned.exists() || owned.delete())
            }
        }
    }
}
