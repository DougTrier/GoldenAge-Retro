/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.smb.SmbShare
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.persistence.NetworkShares
import com.goldenageretro.persistence.rootReadAccess
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import org.json.JSONArray

/**
 * A network share through the owned folders provider on a device (IMP-31.05, INV-824): the disposable Samba on the PC
 * (10.0.2.2:4445 from the emulator, share "games", user gatest; its generated test password comes as the instrumentation
 * argument smbPassword). Skipped, never passed, without it.
 */
@RunWith(AndroidJUnit4::class)
class SmbShareProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val authority = context.packageName + ".ownedfolders"

    private fun names(tree: android.net.Uri, id: String): Map<String, String> =
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id),
            arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)!!.use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
        }

    @Test fun aShareIsListedReadAndForgottenThroughTheOwnedProvider() {
        val password = InstrumentationRegistry.getArguments().getString("smbPassword")
        assumeTrue("no test share password", !password.isNullOrEmpty())
        val shares = SmbShares.get(context)
        val added = runBlocking { shares.add("10.0.2.2:4445", "games", "gatest", "", password!!) }.getOrThrow().share
        val root = NetworkShares.rootId(added.id)
        val tree = DocumentsContract.buildTreeDocumentUri(authority, root)
        try {
            assertTrue("the share's root is readable like an owned folder", rootReadAccess(resolver, tree))
            val top = names(tree, root)
            assertEquals(setOf("gb", "snes", "nested", "names"), top.keys)
            assertTrue(top.values.all { it == Document.MIME_TYPE_DIR })
            val named = names(tree, "${root}names")
            assertTrue("whole Unicode name: ${named.keys}", "Pokémon – Édition Rouge (France).gb" in named.keys)
            val big = DocumentsContract.buildDocumentUriUsingTree(tree, "${root}nested/one/two/big.bin")
            var total = 0L
            resolver.openInputStream(big)!!.use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) { val n = input.read(buffer); if (n < 0) break; total += n }
            }
            assertEquals("the whole file arrives", 3_000_000L, total)
            resolver.openFileDescriptor(big, "r")!!.use { fd ->
                assertEquals(3_000_000L, fd.statSize)
                FileInputStream(fd.fileDescriptor).use { stream ->
                    stream.channel.position(2_999_990L)
                    assertEquals("a seek near the end reads its last bytes", 10, stream.read(ByteArray(64)))
                }
            }
            val refusedWrite = try { resolver.openFileDescriptor(big, "w")?.close(); false } catch (_: SecurityException) { true }
            assertTrue("a share is read-only", refusedWrite)
            val outside = DocumentsContract.buildDocumentUriUsingTree(DocumentsContract.buildTreeDocumentUri(authority, "${root}gb"),
                "${root}snes")
            val refusedOutside = try { resolver.query(outside, null, null, null, null)?.close(); false } catch (_: SecurityException) { true }
            assertTrue("a document outside its tree is refused", refusedOutside)
        } finally {
            assertTrue(runBlocking { shares.forget(added.id) })
        }
        assertFalse("forgotten: no longer a readable root", rootReadAccess(resolver, tree))
    }

    @Test fun failedVaultRemovalLeavesARetryableShareAndRetiresItsLanesDuringForget() = runBlocking {
        val file = File.createTempFile("smb-forget-", ".json", context.cacheDir)
        try {
            val item = SmbShare("abcd0123", "127.0.0.1", 445, "fixture", "", "tester")
            file.writeText(JSONArray().put(item.json()).toString())
            var removed = false
            lateinit var shares: SmbShares
            shares = SmbShares.forForgetTest(context, AtomicFile(file)) {
                assertEquals(item.id, it.id)
                assertFalse("neither lane can find the retiring registration", shares.known(item.id))
                removed
            }

            assertFalse("a refused credential removal is not called success", shares.forget(item.id))
            assertTrue("the share remains reachable for retry", shares.known(item.id))
            assertEquals(item.id, JSONArray(file.readText()).getJSONObject(0).getString("id"))
            removed = true
            assertTrue("retry commits only after the removal is confirmed", shares.forget(item.id))
            assertFalse(shares.known(item.id))
            assertEquals(0, JSONArray(file.readText()).length())
        } finally {
            file.delete()
        }
    }

    @Test fun aWholeServerListsItsSharesAsFolders() {
        val password = InstrumentationRegistry.getArguments().getString("smbPassword")
        assumeTrue("no test share password", !password.isNullOrEmpty())
        val shares = SmbShares.get(context)
        val added = runBlocking { shares.add("10.0.2.2:4445", "", "gatest", "", password!!) }.getOrThrow().share
        val root = NetworkShares.rootId(added.id)
        val tree = DocumentsContract.buildTreeDocumentUri(authority, root)
        try {
            assertEquals("the server's folder shares, not IPC$", setOf("games", "roms"), names(tree, root).keys)
            assertTrue("a share's folders are inside it", "gb" in names(tree, "${root}games").keys)
            assertTrue("a file on a share of the server", "ActRaiser (USA).smc" in names(tree, "${root}roms").keys)
        } finally {
            assertTrue(runBlocking { shares.forget(added.id) })
        }
    }
}
