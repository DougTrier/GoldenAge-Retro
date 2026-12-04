/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.net.Uri
import android.content.Intent
import android.os.Process
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.NamedGameDocuments
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Actual own-provider reads; no device UI, external settings or original game files are touched. */
class NamedGameDocumentsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val appId = context.packageName
    private val authority = "$appId.ownedfolders"
    private val tree = DocumentsContract.buildTreeDocumentUri(authority, "internal:")
    private fun document(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    @Test fun oneSelectedFileKeepsItsNameAndReadOnlyBytes() {
        assertEquals("com.goldenageretro.launcher.proof", appId)
        val folder = File(context.filesDir, "games/named-document-${UUID.randomUUID()}")
        assertTrue(folder.mkdirs())
        val file = File(folder, "Chosen game.tap")
        val bytes = byteArrayOf(0, 1, 2, 3, 127, -128, -1)
        file.writeBytes(bytes)
        try {
            val source = document("internal:${folder.name}/${file.name}")
            val wrapped = requireNotNull(NamedGameDocuments.wrap(appId, source))
            assertEquals(file.name, wrapped.lastPathSegment)
            assertEquals(source, NamedGameDocuments.resolve(appId, wrapped)?.document)
            val provider = requireNotNull(context.packageManager.resolveContentProvider(wrapped.authority!!, 0))
            assertFalse(provider.exported)
            assertTrue(provider.grantUriPermissions)
            context.contentResolver.query(wrapped, null, null, null, null)!!.use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals(file.name, it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            }
            // Unreal Speccy requests the deprecated MediaStore _data column, then falls back to lastPathSegment
            // when it is null. A content provider must not substitute a real device path or throw on this query.
            context.contentResolver.query(wrapped, arrayOf("_data"), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertTrue(it.isNull(it.getColumnIndexOrThrow("_data")))
            }
            context.contentResolver.query(wrapped, arrayOf(OpenableColumns.DISPLAY_NAME, "_data",
                OpenableColumns.SIZE), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(file.name, it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
                assertTrue(it.isNull(it.getColumnIndexOrThrow("_data")))
            }
            for (projection in listOf(arrayOf("_private_path"),
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.DISPLAY_NAME))) {
                assertThrows(IllegalArgumentException::class.java) {
                    context.contentResolver.query(wrapped, projection, null, null, null)?.close()
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                context.contentResolver.query(wrapped, arrayOf("_data"), "1", null, null)?.close()
            }
            assertArrayEquals(bytes, context.contentResolver.openInputStream(wrapped)!!.use { it.readBytes() })
            for (mode in listOf("w", "wt", "wa", "rw", "rwt")) {
                assertThrows(SecurityException::class.java) {
                    context.contentResolver.openFileDescriptor(wrapped, mode)?.close()
                }
            }
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(listOf(file.name), folder.list()?.toList())
        } finally {
            assertTrue(file.delete())
            assertTrue(folder.delete())
        }
    }

    /** Serial cross-app qualification uses prepare/revoke phases; the default checks the exact system grant policy. */
    @Test fun aGrantIsExactAndRevocable() {
        assertEquals("com.goldenageretro.launcher.proof", appId)
        val receiver = "com.untrusted.probe"
        val info = context.packageManager.getApplicationInfo(receiver, 0)
        assertTrue(info.uid != Process.myUid() && info.uid / 100_000 == Process.myUid() / 100_000)
        val arguments = InstrumentationRegistry.getArguments()
        val phase = arguments.getString("named_fixture_phase") ?: "roundtrip"
        require(phase in setOf("plan", "grant", "revoke", "roundtrip"))
        val state = File(context.cacheDir, "named-document-fixture.json")
        val folder: File
        if (phase == "revoke" || phase == "grant") {
            val name = JSONObject(state.readText()).getString("folder")
            require(name.startsWith("named-grant-") && UUID.fromString(name.removePrefix("named-grant-")).toString() ==
                name.removePrefix("named-grant-"))
            folder = File(context.filesDir, "games/$name")
        } else {
            check(!state.exists()) { "Finish the existing fixture's revoke phase first" }
            // Release stale grants from an interrupted earlier qualification run in this isolated app only.
            context.revokeUriPermission(Uri.parse("content://${NamedGameDocuments.authority(appId)}"),
                Intent.FLAG_GRANT_READ_URI_PERMISSION)
            folder = File(context.filesDir, "games/named-grant-${UUID.randomUUID()}")
            assertTrue(folder.mkdirs())
            File(folder, "First.tap").writeBytes(byteArrayOf(1, 2, 3, 127, -1))
            File(folder, "Second.tap").writeBytes(byteArrayOf(9, 8, 7))
        }
        val first = File(folder, "First.tap")
        val second = File(folder, "Second.tap")
        val original = document("internal:${folder.name}/${first.name}")
        val uri = requireNotNull(NamedGameDocuments.wrap(appId, original))
        val sibling = requireNotNull(NamedGameDocuments.wrap(appId,
            document("internal:${folder.name}/${second.name}")))
        fun permission(target: Uri, flags: Int) = context.checkUriPermission(target, -1, info.uid, flags)
        var retained = false
        try {
            if (phase != "revoke") {
                state.writeText(JSONObject().put("folder", folder.name).put("uri", uri.toString())
                    .put("sibling", sibling.toString()).put("original", original.toString())
                    .put("expectedHex", "0102037fff").put("ownerUid", Process.myUid())
                    .put("callerUid", info.uid).toString())
                if (phase == "plan") {
                    assertEquals(-1, permission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    retained = true
                    return
                }
                context.grantUriPermission(receiver, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                assertEquals(0, permission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                assertEquals(-1, permission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                assertEquals(-1, permission(sibling, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                assertEquals(-1, permission(original, Intent.FLAG_GRANT_READ_URI_PERMISSION))
                if (phase == "grant") {
                    retained = true
                    // The already-running ordinary caller reads during this bounded fixture window. Starting an
                    // instrumentation process force-stops its recipient first, so grants cannot precede that start.
                    android.os.SystemClock.sleep(3_000)
                    return
                }
            }
            context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            assertEquals(-1, permission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION))
            assertArrayEquals(byteArrayOf(1, 2, 3, 127, -1), first.readBytes())
            assertArrayEquals(byteArrayOf(9, 8, 7), second.readBytes())
        } finally {
            if (!retained) {
                context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // Never remove an unexpected file or changed bytes, even in this app's own generated fixture.
                assertEquals(setOf("First.tap", "Second.tap"), folder.list()?.toSet())
                assertArrayEquals(byteArrayOf(1, 2, 3, 127, -1), first.readBytes())
                assertArrayEquals(byteArrayOf(9, 8, 7), second.readBytes())
                assertTrue(first.delete())
                assertTrue(second.delete())
                assertTrue(folder.delete())
                if (state.exists()) assertTrue(state.delete())
            }
        }
    }

    @Test fun aliasesCannotEscapeASelectedTreeOrRetargetItsFilename() {
        val source = document("internal:Games/First.tap")
        val wrapped = requireNotNull(NamedGameDocuments.wrap(appId, source))
        assertNull(NamedGameDocuments.resolve(appId, wrapped.buildUpon().appendPath("Second.tap").build()))
        assertNull(NamedGameDocuments.resolve(appId, wrapped.buildUpon().path(
            wrapped.path!!.substringBeforeLast('/') + "/Second.tap").build()))
        assertNull(NamedGameDocuments.resolve(appId,
            wrapped.buildUpon().appendQueryParameter("file", "Second.tap").build()))
        assertNull(NamedGameDocuments.resolve(appId, wrapped.buildUpon().fragment("First.tap").build()))
        assertNull(NamedGameDocuments.resolve("com.goldenageretro.launcher", wrapped))
        for (id in listOf("internal:../settings.xml", "internal:Games/../settings.xml", "internal:Games//First.tap",
            "internal:Games/First\\Second.tap", "internal:Games/First\u0000.tap")) {
            assertNull(id, NamedGameDocuments.wrap(appId, document(id)))
        }
        val narrow = DocumentsContract.buildTreeDocumentUri(authority, "internal:Games/First")
        assertNull(NamedGameDocuments.wrap(appId, DocumentsContract.buildDocumentUriUsingTree(narrow,
            "internal:Games/Second/Game.tap")))
        assertNull(NamedGameDocuments.wrap(appId, Uri.parse("file:///data/local/tmp/Game.tap")))
        assertNull(NamedGameDocuments.wrap(appId, source.buildUpon().authority("org.example.private").build()))
        assertNull(NamedGameDocuments.wrap(appId,
            source.buildUpon().authority(NamedGameDocuments.authority(appId)).build()))
    }
}
