/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual production control; owned operation/latches/store fixtures, never a live receiver or original data. */
@RunWith(AndroidJUnit4::class)
class TransferDiscardUi835Test {
    @get:Rule val ui = createComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val work = TransferDiscardWork()
    private val release = CountDownLatch(1)
    private val shown = mutableStateOf(true)
    private val refreshed = AtomicInteger()
    private val probe = AtomicInteger()
    private val uris = mutableListOf<String>()
    private val journal by lazy { File(app.cacheDir, "discard835-${UUID.randomUUID()}.jsonl") }

    @Before fun owned835() {
        assertEquals("com.goldenageretro.launcher.proof", app.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("transfer835-mode"))
    }

    @After fun cleanup835() {
        release.countDown()
        ui.waitUntil(10000) { work.state.value !is TransferDiscardState.Working }
        uris.forEach { app.contentResolver.delete(it.toUri(), null, null) }
        journal.delete()
        File(journal.path + ".next").delete()
    }

    private fun word(id: Int) = app.getString(id)
    private fun done(count: Int) = app.resources.getQuantityString(R.plurals.transfer_discard_done, count, count)

    private fun show(remove: () -> Int) {
        ui.setContent {
            Column {
                if (shown.value) TransferDiscardControls(theme, work, available = true, remove = remove,
                    onFinished = { refreshed.incrementAndGet() })
                Action("835 responsive probe", theme) { probe.incrementAndGet() }
            }
        }
    }

    @Test fun discardRunsOffMainAndRemainsSingleAcrossRemount() {
        val entered = CountDownLatch(1)
        val wasMain = AtomicBoolean()
        val calls = AtomicInteger()
        show {
            wasMain.set(Looper.myLooper() == Looper.getMainLooper())
            calls.incrementAndGet()
            entered.countDown()
            // The original synchronous behavior must fail its thread assertion without hanging the UI runner.
            if (!wasMain.get()) assertTrue(release.await(10, TimeUnit.SECONDS))
            2
        }
        ui.onNodeWithText(word(R.string.transfer_discard)).performClick()
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        assertFalse("Discard must leave the UI thread", wasMain.get())
        ui.onNodeWithText(word(R.string.transfer_discard_pending)).assertExists()
        ui.onNodeWithText(word(R.string.transfer_discard)).assertDoesNotExist()
        assertFalse(work.start { calls.addAndGet(100); 0 })
        ui.onNodeWithText("835 responsive probe").performClick()
        assertEquals(1, probe.get())
        ui.runOnIdle { shown.value = false }
        ui.waitForIdle()
        ui.runOnIdle { shown.value = true }
        ui.onNodeWithText(word(R.string.transfer_discard_pending)).assertExists()
        assertEquals(1, calls.get())
        release.countDown()
        ui.waitUntil(10000) { work.state.value is TransferDiscardState.Done }
        ui.onNodeWithText(done(2)).assertExists()
        assertEquals(1, refreshed.get())
        assertEquals(1, calls.get())
    }

    @Test fun failedDiscardIsVisibleAndOnlyExplicitRetryRunsAgain() {
        val calls = AtomicInteger()
        show {
            assertFalse(Looper.myLooper() == Looper.getMainLooper())
            if (calls.incrementAndGet() == 1) throw IOException("owned835 refusal")
            0
        }
        ui.onNodeWithText(word(R.string.transfer_discard)).performClick()
        ui.waitUntil(10000) { work.state.value is TransferDiscardState.Failed }
        ui.onNodeWithText(word(R.string.transfer_discard_failed)).assertExists()
        assertEquals(1, calls.get())
        ui.onNodeWithText(word(R.string.transfer_discard)).performClick()
        ui.waitUntil(10000) { work.state.value is TransferDiscardState.Done }
        ui.onNodeWithText(done(0)).assertExists()
        ui.onNodeWithText(word(R.string.transfer_discard_failed)).assertDoesNotExist()
        assertEquals(2, calls.get())
    }

    @Test fun realDiscardDeletesOnlyPendingAndKeepsPublishedBytes() {
        val store = TransferStore(app, journal)
        val bytes = byteArrayOf(1, 2, 3, 4)
        val hash = TransferStore.sha256(bytes)
        val published = store.plan("discard835-${UUID.randomUUID()}.bin", 4, 7, hash).first!!
        uris += published.uri!!
        assertNull(store.write(published.id, 0, bytes, bytes.size, hash))
        assertTrue(store.publish(published.id))
        val unfinished = store.plan("discard835-${UUID.randomUUID()}.bin", 4, 7, hash).first!!
        uris += unfinished.uri!!
        val prefix = bytes.copyOf(2)
        assertNull(store.write(unfinished.id, 0, prefix, prefix.size, TransferStore.sha256(prefix)))
        show { store.discardUnfinished() }
        ui.onNodeWithText(word(R.string.transfer_discard)).performClick()
        ui.waitUntil(10000) { work.state.value is TransferDiscardState.Done }
        ui.onNodeWithText(done(1)).assertExists()
        assertEquals(listOf(published.id), store.all().map { it.id })
        assertArrayEquals(bytes, app.contentResolver.openInputStream(published.uri.toUri())!!.use { it.readBytes() })
        assertEquals(ItemState.Published, store.get(published.id)!!.state)
    }
}
