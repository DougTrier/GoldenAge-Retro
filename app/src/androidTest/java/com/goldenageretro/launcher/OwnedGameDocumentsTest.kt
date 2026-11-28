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
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.AndroidStorageFolderBrowser
import com.goldenageretro.persistence.StorageSourceKind
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dedicated temporary app-owned bytes only; finally removes every file/folder it makes (INV-169/320). */
class OwnedGameDocumentsTest {
    @Test fun exactReadOnlyContentAndTreeContainmentUseTheNormalDocumentContract() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val beforeGrants = resolver.persistedUriPermissions.map {
            Triple(it.uri.toString(), it.isReadPermission, it.isWritePermission)
        }.toSet()
        val games = File(context.filesDir, "games").apply { mkdir() }
        val name = "provider270-${UUID.randomUUID()}"
        val directory = File(games, name).apply { check(mkdir()) }
        val game = File(directory, "game.nes").apply { writeText("unchanged fixture") }
        try {
            val authority = context.packageName + ".ownedfolders"
            val id = "internal:$name"
            val tree = DocumentsContract.buildTreeDocumentUri(authority, id)
            val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
            val document = DocumentsContract.buildDocumentUriUsingTree(tree, "$id/game.nes")
            assertTrue(resolver.call(tree, "goldenage.owned.read.v1", id, null)?.getBoolean("readable") == true)
            assertTrue(DocumentsContract.isChildDocument(resolver, root, document))
            resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), arrayOf(Document.COLUMN_DOCUMENT_ID),
                null, null, null)!!.use { assertTrue(it.moveToFirst()); assertEquals("$id/game.nes", it.getString(0)); assertFalse(it.moveToNext()) }
            assertEquals("unchanged fixture", resolver.openInputStream(document)!!.bufferedReader().use { it.readText() })
            assertThrows(SecurityException::class.java) { resolver.openFileDescriptor(document, "w") }
            val escape = DocumentsContract.buildDocumentUriUsingTree(tree, "internal:")
            assertThrows(SecurityException::class.java) { resolver.query(escape, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null) }
            assertEquals("unchanged fixture", game.readText())
            assertFalse(resolver.persistedUriPermissions.any { it.uri == tree })
            runBlocking {
                val browser = AndroidStorageFolderBrowser(context)
                val internalTree = DocumentsContract.buildTreeDocumentUri(authority, "internal:")
                val internal = browser.locations().single {
                    it.sourceKind == StorageSourceKind.AppOwned && it.document == "internal:" &&
                        it.location == internalTree.toString()
                }
                assertTrue("694 owned internal root can be chosen", internal.canChoose)
                val rootSelection = browser.selection(internal)
                assertNotNull("694 owned internal root selection", rootSelection)
                assertEquals(internalTree, rootSelection!!.data)
                assertEquals(0, rootSelection.flags)
                val child = browser.children(internal).folders.single {
                    it.document == id && it.name == name && it.location == internal.location &&
                        it.sourceKind == StorageSourceKind.AppOwned
                }
                assertTrue("694 generated owned child can be chosen", child.canChoose)
                val childSelection = browser.selection(child)
                assertNotNull("694 owned generated child selection", childSelection)
                assertEquals(tree, childSelection!!.data)
                assertEquals(0, childSelection.flags)
            }
            assertEquals("unchanged fixture", game.readText())
            assertEquals("694 complete persisted URI/read/write set unchanged", beforeGrants,
                resolver.persistedUriPermissions.map {
                    Triple(it.uri.toString(), it.isReadPermission, it.isWritePermission)
                }.toSet())
        } finally { check(game.delete()); check(directory.delete()); check(!directory.exists()) }
    }
}
