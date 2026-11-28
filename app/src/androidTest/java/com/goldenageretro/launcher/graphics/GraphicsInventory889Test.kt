/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.system.Os
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.inspector.WindowInspector
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText as Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real page/result callback and read-only descriptors; no emulator launch, report or original content write. */
@RunWith(AndroidJUnit4::class)
class GraphicsInventory889Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val slots = ConcurrentHashMap<String, Slot>()
    private lateinit var root: File
    private lateinit var wrapped: Context
    private lateinit var picker: ReturnedPicker
    private var visible by mutableStateOf(true)

    private class Slot(val id: String, val bytes: ByteArray, slow: Boolean, val fail: Boolean) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(if (slow) 1 else 0)
        val done = AtomicBoolean(false)
        val descriptors = CopyOnWriteArrayList<ParcelFileDescriptor>()
    }

    private class ReturnedPicker : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        var next: Uri? = null
        var launches = 0
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            assertTrue(contract is ActivityResultContracts.OpenDocument)
            launches++
            assertTrue(dispatchResult(requestCode, if (next == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                next?.let { Intent().setData(it) }))
        }
    }

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("graphics889-mode"))
        val phase = InstrumentationRegistry.getArguments().getString("graphics889-phase")
        root = if (phase == null) File(real.filesDir, "graphics889-" + UUID.randomUUID()).apply { check(mkdir()) }
        else File(real.filesDir, "graphics889-process").apply {
            if (phase == "write") check(mkdir()) else check(phase == "read" && isDirectory)
        }
        picker = ReturnedPicker()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/zip"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                assertEquals("r", mode)
                val slot = slots.getValue(requireNotNull(uri.lastPathSegment))
                slot.entered.countDown()
                try {
                    check(slot.release.await(20, TimeUnit.SECONDS)) { "889 bounded provider was never released" }
                    if (slot.fail) throw FileNotFoundException("owned889 denied fixture")
                    return ParcelFileDescriptor.open(File(root, slot.id), ParcelFileDescriptor.MODE_READ_ONLY)
                        .also { slot.descriptors += it }
                } finally { slot.done.set(true) }
            }
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("889 provider write")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
                error("889 provider write")
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int =
                error("889 provider write")
        }.apply { attachInfo(real, ProviderInfo().apply {
            authority = real.packageName + ".graphics889"; exported = false
        }) }
        wrapped = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = File(root, "private").apply { mkdirs() }
            override fun getContentResolver(): ContentResolver = ContentResolver.wrap(provider)
        }
    }

    @After fun retire() {
        slots.values.forEach { it.release.countDown() }
        if (::wrapped.isInitialized) {
            ui.activityRule.scenario.onActivity { it.setContent { } }
            ui.waitUntil(5_000) { slots.values.all { s ->
                s.entered.count != 0L || (s.done.get() && s.descriptors.all { !it.fileDescriptor.valid() })
            } }
            slots.values.forEach { assertArrayEquals(it.bytes, File(root, it.id).readBytes()) }
            assertEquals(slots.keys.toSet(), root.listFiles()!!.filter { it.isFile }.map { it.name }.toSet())
        }
    }

    private fun zip(id: String): ByteArray {
        val metadata = JSONObject().put("schemaVersion", 1).put("name", id).put("description", "Owned889")
            .put("author", "Fixture").put("packageVersion", "1").put("vendor", "Fixture")
            .put("driverVersion", "Owned").put("minApi", 30).put("libraryName", "owned889.so").toString().toByteArray()
        val elf = ByteArray(4096)
        fun number(at: Int, value: Long, width: Int = 2) {
            repeat(width) { elf[at + it] = (value ushr (8 * it)).toByte() }
        }
        elf[0] = 0x7f; elf[1] = 69; elf[2] = 76; elf[3] = 70; elf[4] = 2; elf[5] = 1; elf[6] = 1
        number(16, 3); number(18, 183); number(20, 1, 4); number(32, 64, 8); number(40, 3904, 8)
        number(52, 64); number(54, 56); number(56, 1); number(58, 64); number(60, 3); number(62, 2)
        return ByteArrayOutputStream().also { output -> ZipOutputStream(output).use { archive ->
            for ((name, data) in listOf("meta.json" to metadata, "owned889.so" to elf)) {
                archive.putNextEntry(ZipEntry(name).apply {
                    method = ZipEntry.STORED; size = data.size.toLong(); compressedSize = size
                    crc = CRC32().apply { update(data) }.value
                })
                archive.write(data); archive.closeEntry()
            }
        } }.toByteArray()
    }

    private fun slot(id: String, slow: Boolean = false, fail: Boolean = false): Slot =
        Slot(id, zip(id), slow, fail).also { slots[id] = it; File(root, id).writeBytes(it.bytes) }

    private fun text(id: Int) = ui.activity.getString(id)
    private fun hash(slot: Slot) = MessageDigest.getInstance("SHA-256").digest(slot.bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }.take(16)
    private fun line(slot: Slot) = ui.activity.getString(R.string.graphics550_package_hash, hash(slot))
    private fun has(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun show() {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalContext provides wrapped, LocalActivityResultRegistryOwner provides picker,
                LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(785.dp, 420.dp)) {
                    if (visible) GraphicsPage(theme) else Text("Detached889")
                }
            }
        } }
        ui.waitUntil(5_000) { has(text(R.string.graphics550_own_view)) }
        ui.onNodeWithText(text(R.string.graphics550_gpu_heading), substring = true).performTouchInput { click() }
        ui.waitUntil(5_000) { WindowInspector.getGlobalWindowViews().any {
            it !== ui.activity.window.decorView && it.hasWindowFocus()
        } }
        ui.onNodeWithText(text(R.string.graphics550_package_heading)).performTouchInput { click() }
        ui.waitUntil(5_000) { ui.activity.window.decorView.hasWindowFocus() }
    }

    private fun choose(slot: Slot?) {
        ui.runOnIdle {
            picker.next = slot?.let { Uri.parse("content://" + real.packageName + ".graphics889/" + it.id) }
        }
        ui.onNodeWithText(text(R.string.graphics550_package_choose)).assertIsDisplayed().performTouchInput { click() }
    }

    private fun entered(slot: Slot) { ui.waitUntil(5_000) { slot.entered.count == 0L } }
    private fun shown(slot: Slot) {
        ui.waitUntil(5_000) { has(line(slot)) }
        ui.onNodeWithText(line(slot)).performScrollTo().assertIsDisplayed()
    }
    private fun settled() {
        ui.waitUntil(5_000) { slots.values.all { s ->
            s.entered.count != 0L || (s.done.get() && s.descriptors.all { !it.fileDescriptor.valid() })
        } }
        Thread.sleep(100)
        ui.waitForIdle()
    }

    @Test fun lastFingerprintRemainsHistoricalAfterLeavingPage() {
        val prior = slot("Saved889")
        show(); choose(prior); shown(prior)
        ui.runOnIdle { visible = false }
        ui.onNodeWithText("Detached889").assertIsDisplayed()
        ui.runOnIdle { visible = true }
        ui.waitUntil(5_000) {
            has(text(R.string.graphics550_own_view)) || has(text(R.string.graphics550_package_choose))
        }
        if (!has(text(R.string.graphics550_package_choose))) {
            ui.onNodeWithText(text(R.string.graphics550_gpu_heading), substring = true).performTouchInput { click() }
            ui.waitUntil(5_000) { WindowInspector.getGlobalWindowViews().any {
                it !== ui.activity.window.decorView && it.hasWindowFocus()
            } }
            ui.onNodeWithText(text(R.string.graphics550_package_heading)).performTouchInput { click() }
            ui.waitUntil(5_000) { ui.activity.window.decorView.hasWindowFocus() }
        }
        ui.waitUntil(5_000) { has(historical(prior)) }
        ui.onNodeWithText(historical(prior)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(line(prior)).assertDoesNotExist()
        assertEquals(1, picker.launches)
    }

    private fun historical(slot: Slot) = "Last checked fingerprint: " + hash(slot)
    private fun fullHash(slot: Slot) = MessageDigest.getInstance("SHA-256").digest(slot.bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun historyFile() = File(wrapped.filesDir, "graphics/" + GraphicsPackageHistory889.FILE)
    private fun stored(slot: Slot) {
        assertEquals(GraphicsHistoryRead889.Stored(fullHash(slot)), GraphicsPackageHistory889.open(wrapped).read())
        val raw = historyFile().readText()
        assertEquals("graphics-package-sha256-v1\n" + fullHash(slot) + "\n", raw)
        assertTrue(!raw.contains(slot.id) && !raw.contains("content://") && !raw.contains("Fixture"))
    }

    @Test fun deniedReadAndChooserCancelPreserveStoredFingerprint() {
        val prior = slot("Kept889"); val denied = slot("Denied889", fail = true)
        show(); choose(prior); shown(prior); stored(prior)
        val bytes = historyFile().readBytes()
        choose(denied)
        val refusal = ui.activity.getString(R.string.graphics550_package_refused,
            text(R.string.graphics550_refused_unreadable))
        ui.waitUntil(5_000) { has(refusal) }; choose(null)
        ui.onNodeWithText(refusal).assertIsDisplayed()
        assertArrayEquals(bytes, historyFile().readBytes()); stored(prior)
        assertTrue(denied.descriptors.isEmpty())
    }

    @Test fun failedHistoryPublicationIsVisibleAndExplicitRetryKeepsFullHash() {
        val prior = slot("Retry889")
        val file = historyFile(); check(file.parentFile!!.mkdirs()); check(file.mkdir())
        val sentinel = File(file, "owned-sentinel").apply { writeText("preserve889") }
        show(); choose(prior); shown(prior)
        ui.onNodeWithText(text(R.string.graphics889_hash_not_saved)).performScrollTo().assertIsDisplayed()
        assertEquals("preserve889", sentinel.readText())
        assertEquals(GraphicsHistoryRead889.Unavailable, GraphicsPackageHistory889.open(wrapped).read())
        // Remove only this test's exact newly-created obstruction, then make an explicit fresh selection.
        check(sentinel.delete()); check(file.delete()); choose(prior); shown(prior); stored(prior)
        ui.onNodeWithText(text(R.string.graphics889_hash_not_saved)).assertDoesNotExist()
    }

    @Test fun damagedOversizedAndLinkedRecordsRemainUnavailableWithoutRewrite() {
        val file = historyFile(); check(file.parentFile!!.mkdirs())
        val store = GraphicsPackageHistory889.open(wrapped)
        for (bytes in listOf("invalid889".toByteArray(), ByteArray(4096) { 65 })) {
            file.writeBytes(bytes)
            assertEquals(GraphicsHistoryRead889.Unavailable, store.read())
            assertEquals(GraphicsHistoryWrite889.NotSaved, store.record(store.begin(), "a".repeat(64)))
            assertArrayEquals(bytes, file.readBytes())
        }
        check(file.delete())
        val neighbour = File(root, "link-target889").apply { writeText("untouched889") }
        try {
            Os.symlink(neighbour.path, file.path)
            assertEquals(GraphicsHistoryRead889.Unavailable, store.read())
            assertEquals(GraphicsHistoryWrite889.NotSaved, store.record(store.begin(), "b".repeat(64)))
            assertEquals("untouched889", neighbour.readText())
            Os.remove(file.path)
            Os.symlink(File(root, "absent-target889").path, file.path)
            assertEquals(GraphicsHistoryRead889.Unavailable, store.read())
            Os.remove(file.path)
        } finally {
            // Link targets are proof-owned and never removed through the link.
            if (java.nio.file.Files.isSymbolicLink(file.toPath())) Os.remove(file.path)
            assertEquals("untouched889", neighbour.readText()); check(neighbour.delete())
        }
    }

    @Test fun retiredAdmissionsCannotReplaceNewerStoredIdentity() {
        val first = GraphicsPackageHistory889.open(wrapped); val second = GraphicsPackageHistory889.open(wrapped)
        val old = first.begin(); val current = second.begin(); val a = "a".repeat(64); val b = "b".repeat(64)
        assertEquals(GraphicsHistoryWrite889.Saved, second.record(current, b))
        val bytes = historyFile().readBytes()
        assertEquals(GraphicsHistoryWrite889.Superseded, first.record(old, a))
        assertArrayEquals(bytes, historyFile().readBytes())
        assertEquals(GraphicsHistoryWrite889.NotSaved, second.record(current, "b".repeat(63)))
        assertEquals(GraphicsHistoryRead889.Stored(b), GraphicsPackageHistory889.open(wrapped).read())
        assertEquals(GraphicsHistoryWrite889.Saved, first.record(first.begin(), a))
        assertEquals(GraphicsHistoryRead889.Stored(a), second.read())
    }

    @Test fun coldProcessFingerprintHasNoSourceCapabilityOrMetadata() {
        val phase = InstrumentationRegistry.getArguments().getString("graphics889-phase")
        assertTrue(phase == "write" || phase == "read")
        val prior = if (phase == "write") slot("Cold889") else {
            val file = File(root, "Cold889")
            Slot("Cold889", file.readBytes(), false, false).also { slots[it.id] = it }
        }
        show()
        if (phase == "write") { choose(prior); shown(prior); stored(prior) }
        else {
            ui.waitUntil(5_000) { has(historical(prior)) }
            ui.onNodeWithText(historical(prior)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(text(R.string.graphics889_historical)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(line(prior)).assertDoesNotExist()
            assertEquals(0, picker.launches); assertTrue(prior.descriptors.isEmpty()); stored(prior)
        }
        println("HISTORY889_" + phase + "=" + fullHash(prior))
    }
}
