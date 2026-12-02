/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.net.toUri
import com.goldenageretro.bbs.FileInbox
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsStorageFolderBrowser
import com.goldenageretro.bbs.android.OwnedBbsStorage
import com.goldenageretro.bbs.android.ui.BbsPage
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import com.goldenageretro.bbs.android.R as BbsR

/** Real BBS Manage folder control, with personal BBS state outside the debug fixture lease (INV-313/314/375). */
class BbsFolderSelectionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var lease: AndroidBbsTestStorage.Lease? = null
    private var personal = emptyMap<String, String>()
    private fun personalData() = listOf("bbs", "bbs-calls").flatMap { name ->
        File(context.noBackupFilesDir, name).walkTopDown().filter { it.isFile }.toList()
    }.associate { it.relativeTo(context.noBackupFilesDir).path to FileInbox.hash(it).joinToString("") { byte -> "%02x".format(byte) } }
    @get:Rule(order = 0) val storage = object : ExternalResource() {
        override fun before() { personal = personalData(); lease = AndroidBbsTestStorage.open(context) }
        override fun after() {
            lease?.close()
            assertEquals("personal BBS bytes changed", personal, personalData())
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private fun grants() = context.contentResolver.persistedUriPermissions.map {
        Triple(it.uri.toString(), it.isReadPermission, it.isWritePermission)
    }.sortedBy { it.first }
    private fun present(text: String) = ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun press(text: String) {
        val target = ui.onNodeWithText(text)
        runCatching { target.performScrollTo() }
        target.performClick()
    }
    private fun open(resolver: ((Intent) -> ComponentName?)? = null) {
        ui.activityRule.scenario.onActivity { activity -> activity.setContent { BbsPage(theme, bbsUiHost(resolver)) } }
        val manage = context.getString(BbsR.string.bbs_manage)
        ui.waitUntil(15_000) { present(manage) }
        press(manage)
        press(context.getString(BbsR.string.bbs_settings_storage))
        val choose = context.getString(BbsR.string.bbs_folder_choose)
        ui.waitUntil(10_000) { present(choose) }
        press(choose)
    }
    private fun key(code: Int) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(automation.injectInputEvent(KeyEvent(time, time, action, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD), true))
        }
        ui.waitForIdle()
    }
    private fun fallback() {
        ui.waitUntil(10_000) { present(context.getString(R.string.storage_bbs_title)) }
        ui.waitUntil(10_000) { present("GoldenAge BBS files · internal") }
        ui.waitForIdle(); ui.onNodeWithText("Cancel").assertIsFocused()
    }
    @Test fun bbsOffersRelayCompatibleStorageEvenWithAWorkingAndroidPicker() {
        val component = checkNotNull(folderPickerComponent(context, Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)))
        val before = AndroidBbs.folder(context)
        val permissions = grants()
        var resolutions = 0
        open { resolutions++; component }
        fallback()
        assertEquals("BBS receiving must not dispatch the incompatible system tree picker", 0, resolutions)
        assertFalse(present(context.getString(R.string.storage_picker_unavailable)))
        assertFalse(present(context.getString(R.string.storage_picker_failed)))
        key(KeyEvent.KEYCODE_BACK)
        assertEquals(before, AndroidBbs.folder(context)); assertEquals(permissions, grants())
    }
    @Test fun actualBbsBrowserCancellationLeavesStorageAndGrantsUnchanged() {
        val before = AndroidBbs.folder(context)
        val permissions = grants()
        open()
        fallback()
        key(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(10_000) { present(context.getString(BbsR.string.bbs_folder_choose)) && !present(context.getString(R.string.storage_bbs_title)) }
        assertEquals(before, AndroidBbs.folder(context)); assertEquals(permissions, grants())
    }
    @Test fun bbsBrowserDpadSelectionSupportsVerifiedReceiveWithoutOverwrite() {
        val permissions = grants()
        open { null }; fallback()
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.waitUntil(10_000) { present("Use this folder") }; ui.waitForIdle()
        key(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.waitUntil(10_000) { AndroidBbs.folder(context) != null }
        val root = AndroidBbs.folder(context)!!
        assertTrue(OwnedBbsStorage.isOwned(root))
        val directory = OwnedBbsStorage.directory(context, root)!!
        val name = "bbs-folder-test-${UUID.randomUUID()}.bin"
        val payload = byteArrayOf(9, 7, 5, 3)
        val copies = listOf(File(directory, name), File(directory, name.removeSuffix(".bin") + " (2).bin"))
        assertTrue(copies.none { it.exists() })
        try {
            val inbox = AndroidBbs.downloads(context)!!
            for (copy in copies) {
                val incoming = inbox.begin(name, payload.size.toLong())!!
                assertTrue(incoming.write(0, payload))
                val received = incoming.finish(MessageDigest.getInstance("SHA-256").digest(payload))!!
                assertEquals(copy.name, received.name); assertArrayEquals(payload, received.readBytes())
            }
            assertArrayEquals(payload, copies.first().readBytes())
        } finally { copies.forEach { check(!it.exists() || it.delete()) } }
        assertEquals("owned filesystem capability must not fabricate SAF permissions", permissions, grants())
    }
    @Test fun bbsBrowserControllerCancellationDoesNotConfigureStorage() {
        val before = AndroidBbs.folder(context); val permissions = grants()
        open { null }; fallback(); key(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.waitUntil(10_000) { !present(context.getString(R.string.storage_bbs_title)) }
        assertEquals(before, AndroidBbs.folder(context)); assertEquals(permissions, grants())
    }
    @Test fun bbsBrowserNeverDispatchesADisappearingSystemPicker() {
        val before = AndroidBbs.folder(context); val permissions = grants()
        var resolutions = 0
        open { resolutions++; ComponentName(context.packageName, context.packageName + ".MissingFolderPicker") }
        fallback()
        assertEquals(0, resolutions)
        assertFalse(present(context.getString(R.string.storage_picker_failed)))
        key(KeyEvent.KEYCODE_BACK)
        assertEquals(before, AndroidBbs.folder(context)); assertEquals(permissions, grants())
    }
    @Test fun deviceStorageChoiceReceivesIntoItsExactManagedDirectoryWithoutSafGrants() {
        val permissions = grants()
        val browser = BbsStorageFolderBrowser(context)
        val locations = runBlocking { browser.locations() }
        assertTrue(locations.all { OwnedBbsStorage.isOwned(it.location.toUri()) })
        val target = OwnedBbsStorage.uri(context, "primary", "")
        val offered = locations.single { it.location == target.toString() }
        open(); fallback(); press(offered.name)
        ui.waitUntil(10_000) { present(context.getString(R.string.storage_choose)) }
        press(context.getString(R.string.storage_choose))
        ui.waitUntil(10_000) { AndroidBbs.folder(context) == target }
        val directory = checkNotNull(OwnedBbsStorage.directory(context, target))
        assertEquals(context.getExternalFilesDir("bbs-files")!!.canonicalFile, directory.canonicalFile)
        val payload = byteArrayOf(3, 1, 4, 1, 5, 9)
        val file = File(directory, "bbs-device-folder-test-${UUID.randomUUID()}.bin")
        assertFalse(file.exists())
        try {
            val incoming = checkNotNull(AndroidBbs.downloads(context)).begin(file.name, payload.size.toLong())!!
            assertTrue(incoming.write(0, payload))
            val received = checkNotNull(incoming.finish(MessageDigest.getInstance("SHA-256").digest(payload)))
            assertEquals(file.name, received.name)
            assertArrayEquals(payload, file.readBytes())
        } finally { check(!file.exists() || file.delete()) }
        assertEquals(permissions, grants())
    }
    @Test fun inaccessibleAndEscapingBbsLocationsRefuseWithoutConfigurationMutation() {
        val permissions = grants()
        val good = OwnedBbsStorage.uri(context, "internal", "")
        assertTrue(AndroidBbs.setFolder(context, good))
        for (bad in listOf(OwnedBbsStorage.uri(context, "internal", "../bbs"),
            "goldenage-owned-bbs://other.app/internal%3A".toUri(),
            "content://missing.provider/tree/forbidden".toUri(),
            "file:///sdcard/Download".toUri())) {
            assertFalse(AndroidBbs.setFolder(context, bad))
            assertEquals(good, AndroidBbs.folder(context))
        }
        val base = OwnedBbsStorage.directory(context, good)!!
        val link = File(base, "escape-test-${UUID.randomUUID()}")
        android.system.Os.symlink(context.noBackupFilesDir.absolutePath, link.absolutePath)
        try {
            assertFalse(AndroidBbs.setFolder(context, OwnedBbsStorage.uri(context, "internal", link.name)))
            assertEquals(good, AndroidBbs.folder(context))
        } finally { check(link.delete()) }
        assertEquals(permissions, grants())
    }
}
