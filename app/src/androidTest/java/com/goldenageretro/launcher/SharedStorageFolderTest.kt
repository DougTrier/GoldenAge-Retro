/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.AndroidStorageFolderBrowser
import com.goldenageretro.persistence.LibraryFolderTestAccess
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.SharedStorageAccess
import com.goldenageretro.persistence.StorageSourceKind
import com.goldenageretro.persistence.StorageFolderBrowser
import com.goldenageretro.persistence.StorageBrowserFolder
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsStorageFolderBrowser
import com.goldenageretro.bbs.android.OwnedBbsStorage
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

/** Owner-provided path/hash arguments stay private. Reads original fixture; isolated database only. */
class SharedStorageFolderTest {
    private var storageLease: AndroidBbsTestStorage.Lease? = null
    @get:Rule(order = 0) val storage = object : ExternalResource() {
        override fun before() { storageLease = AndroidBbsTestStorage.open(context) }
        override fun after() { storageLease?.close() }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private fun grants() = context.contentResolver.persistedUriPermissions.map { Triple(it.uri.toString(), it.isReadPermission, it.isWritePermission) }
    private fun key(code: Int) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(instrumentation.uiAutomation.injectInputEvent(
                KeyEvent(time, time, action, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD), true))
        }
        ui.waitForIdle()
    }
    private fun focus(name: String) {
        repeat(150) {
            if (ui.onAllNodes(isFocused() and hasText(name)).fetchSemanticsNodes().isNotEmpty()) return
            key(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        fail("D-pad could not reach folder " + name + ": " + tree())
    }
    private fun tree(): String {
        val roots = ui.onAllNodes(isRoot())
        return roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString(maxDepth = 12) }
    }

    private fun chooseWithDpad(browser: StorageFolderBrowser, root: StorageBrowserFolder, names: List<String>,
        writable: Boolean, choose: suspend (StorageBrowserFolder) -> Boolean) {
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            StorageFolderSheet(ThemeResolver.bundled().resolve(emptyMap()).theme, browser, FolderPickerRoute.Unavailable,
                choose = choose, cancel = { fail("Unexpected cancellation") }, writable = writable)
        } }
        ui.waitUntil(15_000) { ui.onAllNodesWithText(root.name).fetchSemanticsNodes().isNotEmpty() }
        for (name in listOf(root.name) + names) {
            // A lazy list composes only visible rows. D-pad scrolling must reveal later folders.
            focus(name); key(KeyEvent.KEYCODE_DPAD_CENTER)
            try {
                ui.waitUntil(10_000) { ui.onAllNodesWithText("Use this folder").fetchSemanticsNodes().isNotEmpty() }
            } catch (failure: Throwable) {
                throw AssertionError("Folder transition failed after D-pad selection: " + tree(), failure)
            }
            ui.waitForIdle()
        }
        // Slow removable storage may still be loading while the disabled label is visible.
        ui.waitUntil(10_000) { ui.onAllNodes(hasClickAction() and hasText("Use this folder")).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10_000) { ui.onAllNodes(isFocused() and hasText("Cancel")).fetchSemanticsNodes().isNotEmpty() }
        key(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue("D-pad must focus the enabled selection action: " + tree(),
            ui.onAllNodes(isFocused() and hasText("Use this folder")).fetchSemanticsNodes().isNotEmpty())
        key(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    @Test fun bbsDirectFolderSelectionUsesLegitimatePathWithoutSafGrantOrOriginalWrites() = runBlocking {
        assertTrue(Environment.isExternalStorageManager())
        val path = File(requireNotNull(arguments.getString("sharedFolder"))).canonicalFile
        val id = requireNotNull(SharedStorageAccess.document(context, path))
        val permissions = grants()
            val browser = BbsStorageFolderBrowser(context)
            val root = browser.locations().single { it.sourceKind == StorageSourceKind.DirectPath &&
                it.location == OwnedBbsStorage.uri(context, id.substringBefore(':'), "").toString() }
            val names = id.substringAfter(':').split('/').filter { it.isNotEmpty() }
            var folder = root
            for (name in names) folder = browser.children(folder).folders.single { it.name == name }
            val selection = requireNotNull(browser.selection(folder))
            assertEquals(0, selection.flags)
            assertEquals("goldenage-path-bbs", selection.data?.scheme)
            assertEquals(path, OwnedBbsStorage.directory(context, requireNotNull(selection.data)))
            var chosen = 0
            chooseWithDpad(browser, root, names, true) { selected ->
                val result = requireNotNull(browser.selection(selected))
                assertEquals(selection.data, result.data)
                assertTrue(AndroidBbs.setFolder(context, requireNotNull(result.data)))
                chosen++; true
            }
            ui.waitUntil(10_000) { chosen == 1 }
            assertEquals(selection.data, AndroidBbs.folder(context))
            assertEquals(permissions, grants())
    }

    @Test fun authorizedSharedFolderIsBrowsableSelectableReadableAndHasNoSafGrant() = runBlocking {
        assertTrue("Explicit Android shared-storage permission required", Environment.isExternalStorageManager())
        val path = File(requireNotNull(arguments.getString("sharedFolder")))
        val leaf = requireNotNull(arguments.getString("sharedGame"))
        val expected = requireNotNull(arguments.getString("sharedSha256"))
        require(leaf == File(leaf).name && expected.matches(Regex("[0-9a-f]{64}")))
        val before = grants()
        val browser = AndroidStorageFolderBrowser(context)
        val id = requireNotNull(SharedStorageAccess.document(context, path))
        assertEquals(id, SharedStorageAccess.document(context, File(path.path.replace("/storage/emulated/0", "/sdcard"))))
        val root = browser.locations().single { it.sourceKind == StorageSourceKind.DirectPath && it.document == id.substringBefore(':') + ":" }
        val names = id.substringAfter(':').split('/').filter { it.isNotEmpty() }
        var current = root
        for (name in names) {
            val page = browser.children(current)
            current = page.folders.single { it.name == name }
        }
        val selection = requireNotNull(browser.selection(current))
        assertEquals(0, selection.flags)
        val tree = requireNotNull(selection.data)
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, id + "/" + leaf)
        val actual = context.contentResolver.openInputStream(document)!!.use { stream ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8192)
            while (true) { val count = stream.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
        assertEquals(expected, actual)
        assertThrows(SecurityException::class.java) { context.contentResolver.openFileDescriptor(document, "w") }
        val listing = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        context.contentResolver.query(listing, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)!!.use { cursor ->
            var found = false
            while (cursor.moveToNext()) if (cursor.getString(0) == id + "/" + leaf) found = true
            assertTrue("Scanner document adapter must enumerate the game", found)
        }
        LibraryFolderTestAccess.isolated(context) { folders ->
            assertTrue(folders.accept(selection) is LibraryFolderSelectionResult.Ready)
            assertTrue(folders.accept(selection) is LibraryFolderSelectionResult.AlreadyAdded)
        }
        var chosen = 0
        chooseWithDpad(browser, root, names, false) { picked ->
            assertEquals(id, picked.document); assertNotNull(browser.selection(picked)); chosen++; true
        }
        ui.waitUntil(10_000) { chosen == 1 }
        assertEquals(before, grants())
    }
}
