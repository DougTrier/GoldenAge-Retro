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
class GraphicsInspection888Test {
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
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("graphics888-mode"))
        root = File(real.filesDir, "graphics888-" + UUID.randomUUID()).apply { check(mkdir()) }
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
                    check(slot.release.await(20, TimeUnit.SECONDS)) { "888 bounded provider was never released" }
                    if (slot.fail) throw FileNotFoundException("owned888 denied fixture")
                    return ParcelFileDescriptor.open(File(root, slot.id), ParcelFileDescriptor.MODE_READ_ONLY)
                        .also { slot.descriptors += it }
                } finally { slot.done.set(true) }
            }
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("888 provider write")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
                error("888 provider write")
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int =
                error("888 provider write")
        }.apply { attachInfo(real, ProviderInfo().apply {
            authority = real.packageName + ".graphics888"; exported = false
        }) }
        wrapped = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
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
            assertEquals(slots.keys.toSet(), root.list()!!.toSet())
        }
    }

    private fun zip(id: String): ByteArray {
        val metadata = JSONObject().put("schemaVersion", 1).put("name", id).put("description", "Owned888")
            .put("author", "Fixture").put("packageVersion", "1").put("vendor", "Fixture")
            .put("driverVersion", "Owned").put("minApi", 30).put("libraryName", "owned888.so").toString().toByteArray()
        val elf = ByteArray(4096)
        fun number(at: Int, value: Long, width: Int = 2) {
            repeat(width) { elf[at + it] = (value ushr (8 * it)).toByte() }
        }
        elf[0] = 0x7f; elf[1] = 69; elf[2] = 76; elf[3] = 70; elf[4] = 2; elf[5] = 1; elf[6] = 1
        number(16, 3); number(18, 183); number(20, 1, 4); number(32, 64, 8); number(40, 3904, 8)
        number(52, 64); number(54, 56); number(56, 1); number(58, 64); number(60, 3); number(62, 2)
        return ByteArrayOutputStream().also { output -> ZipOutputStream(output).use { archive ->
            for ((name, data) in listOf("meta.json" to metadata, "owned888.so" to elf)) {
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
                    if (visible) GraphicsPage(theme) else Text("Detached888")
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
            picker.next = slot?.let { Uri.parse("content://" + real.packageName + ".graphics888/" + it.id) }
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

    @Test fun olderSuccessCannotReplaceNewerSourceAndHash() {
        val old = slot("Old888", slow = true); val newest = slot("New888")
        show(); choose(old); entered(old); choose(newest); shown(newest)
        old.release.countDown(); settled()
        ui.onNodeWithText(line(newest)).assertIsDisplayed()
        ui.onNodeWithText(line(old)).assertDoesNotExist()
    }

    @Test fun olderFailureCannotReplaceNewerSuccessfulClaims() {
        val old = slot("Fail888", slow = true, fail = true); val newest = slot("Current888")
        show(); choose(old); entered(old); choose(newest); shown(newest)
        old.release.countDown(); settled()
        ui.onNodeWithText(line(newest)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.graphics550_refused_unreadable), substring = true).assertDoesNotExist()
    }

    @Test fun newestFailureStaysTruthfulAndRetryUsesItsOwnSource() {
        val old = slot("OldSuccess888", slow = true); val failed = slot("NewestDenied888", fail = true)
        val retry = slot("Retry888")
        show(); choose(old); entered(old); choose(failed)
        val refusal = ui.activity.getString(R.string.graphics550_package_refused,
            text(R.string.graphics550_refused_unreadable))
        ui.waitUntil(5_000) { has(refusal) }
        old.release.countDown(); settled()
        ui.onNodeWithText(refusal).assertIsDisplayed()
        ui.onNodeWithText(line(old)).assertDoesNotExist()
        choose(retry); shown(retry)
    }

    @Test fun chooserCancelPreservesResultAndDisposedPageCannotReviveWork() {
        val prior = slot("Prior888"); val slow = slot("Disposed888", slow = true); val fresh = slot("Fresh888")
        val kept = slot("Kept888", slow = true)
        show(); choose(prior); shown(prior); choose(null)
        ui.onNodeWithText(line(prior)).assertIsDisplayed()
        choose(kept); entered(kept); choose(null); kept.release.countDown(); shown(kept)
        choose(slow); entered(slow); ui.runOnIdle { visible = false }
        ui.onNodeWithText("Detached888").assertIsDisplayed()
        slow.release.countDown(); settled(); ui.runOnIdle { visible = true }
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
        ui.onNodeWithText(line(slow)).assertDoesNotExist()
        ui.onNodeWithText(line(kept)).assertDoesNotExist()
        choose(fresh); shown(fresh)
    }

    @Test fun boundedBurstAndHeldNavigationWithTouchKeepOnlyLatestResult() {
        val older = (1..4).map { slot("Burst888$it", slow = true) }; val latest = slot("Latest888")
        show()
        for (source in older) { choose(source); entered(source) }
        ui.onNodeWithText(text(R.string.graphics550_package_choose)).performKeyInput { keyDown(Key.DirectionUp) }
        try { choose(latest) } finally {
            ui.onNodeWithText(text(R.string.graphics550_package_choose)).performKeyInput { keyUp(Key.DirectionUp) }
        }
        shown(latest); older.forEach { it.release.countDown() }; settled()
        ui.onNodeWithText(line(latest)).assertIsDisplayed()
        older.forEach { ui.onNodeWithText(line(it)).assertDoesNotExist() }
        ui.runOnIdle { assertEquals(5, picker.launches) }
    }
}
