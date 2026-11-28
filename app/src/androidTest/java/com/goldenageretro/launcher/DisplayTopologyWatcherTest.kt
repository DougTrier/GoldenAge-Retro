/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.Resolution
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.launcher.hardware.DisplayTopologyWatcher
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** docs/baselines/IMPLEMENTATION-BASELINE-14.md §4: re-resolution on real overlay display add and remove. */
@RunWith(AndroidJUnit4::class)
class DisplayTopologyWatcherTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private fun shell(command: String) = automation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
    }

    private fun await(queue: LinkedBlockingQueue<Resolution>, predicate: (Resolution) -> Boolean): Resolution {
        // 20 s, not 10: in a full suite the display service can be that slow under load (FLAKY, 2026-09-25).
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        val seen = ArrayList<String>()
        while (System.nanoTime() < deadline) {
            val next = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
            if (predicate(next)) return next
            seen += next.javaClass.simpleName + (if (next is Resolution.Deferred) "(" + next.current.javaClass.simpleName + ")" else "")
        }
        fail("Expected resolution did not arrive; saw $seen"); throw AssertionError()
    }

    /**
     * Turns the overlay second display on or off and waits until Android has really added or removed it. Setup only:
     * a slow system is reported as such here, never mistaken for a watcher defect later.
     */
    private fun overlay(on: Boolean) {
        shell(if (on) "settings put global overlay_display_devices 1280x720/213" else "settings delete global overlay_display_devices")
        val observer = AndroidCapabilityObserver(context)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while ((observer.observe().displays.size > 1) != on) {
            check(System.nanoTime() < deadline) { "Environment: the overlay display was not ${if (on) "added" else "removed"} within 20 s" }
            Thread.sleep(100)
        }
    }

    private fun withWatcher(records: List<Arrangement>, gameplay: () -> Boolean, test: (LinkedBlockingQueue<Resolution>) -> Unit) {
        val observer = AndroidCapabilityObserver(context)
        // Start from one screen: a previous test's overlay may still be disappearing.
        overlay(false)
        assertEquals("A leftover overlay display is still present", 1, observer.observe().displays.size)
        val thread = HandlerThread("topology-test").also { it.start() }
        val queue = LinkedBlockingQueue<Resolution>()
        val main = observer.observe().displays.single { it.isDefault }.sessionId
        val watcher = DisplayTopologyWatcher(context.getSystemService(DisplayManager::class.java), observer, { records },
            gameplay, { main }, { queue.put(it) })
        Handler(thread.looper).post { watcher.start(Handler(thread.looper)) }
        try { test(queue) } finally {
            shell("settings delete global overlay_display_devices")
            Handler(thread.looper).post { watcher.stop() }
            thread.quitSafely()
        }
    }

    @org.junit.After fun removeOverlay() { OverlayScreens.remove() }

    @Test fun addingAndRemovingASecondScreenReResolvesWithoutWriting() {
        withWatcher(emptyList(), { false }) { queue ->
            val start = await(queue) { true }
            assertTrue(start is Resolution.SingleScreen)
            shell("settings put global overlay_display_devices 1280x720/213")
            await(queue) { it is Resolution.NeedsSetup }
            shell("settings delete global overlay_display_devices")
            await(queue) { it is Resolution.SingleScreen }
        }
    }

    @Test fun aConfirmedTwoScreenRecordReturnsWithTheScreenAndIsKeptWhileItIsAway() {
        // Record the overlay's own signature by adding it once and observing it.
        overlay(true)
        val observed = AndroidCapabilityObserver(context).observe()
        val main = observed.displays.single { it.isDefault }
        val second = observed.displays.single { !it.isDefault }
        val record = Arrangement(mapOf(Label.One to DisplaySignature.of(main), Label.Two to DisplaySignature.of(second)),
            PhysicalLayout.Vertical(Label.Two, Label.One), ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))
        overlay(false)
        withWatcher(listOf(record), { false }) { queue ->
            val away = await(queue) { it is Resolution.SingleScreen } as Resolution.SingleScreen
            assertEquals(listOf(record), away.preserved)
            shell("settings put global overlay_display_devices 1280x720/213")
            val back = await(queue) { it is Resolution.Apply } as Resolution.Apply
            assertEquals(record, back.arrangement)
        }
    }

    @Test fun aScreenArrivingDuringGameplayIsDeferred() {
        withWatcher(emptyList(), { true }) { queue ->
            await(queue) { it is Resolution.SingleScreen }
            shell("settings put global overlay_display_devices 1280x720/213")
            val deferred = await(queue) { it is Resolution.Deferred } as Resolution.Deferred
            assertTrue(deferred.current is Resolution.SingleScreen)
        }
    }
}
