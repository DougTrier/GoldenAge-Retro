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
import com.goldenageretro.hardware.ArrangementResolver
import com.goldenageretro.hardware.CapabilityObservation
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplayObservation
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.Observed
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.Resolution
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.launcher.hardware.DisplayTopologyWatcher
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Screen identity on real overlay screens (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-543): a screen Android hands a
 * new ID (T67), the same screens listed in the other order (T66, T67) and a screen attached and detached again and again
 * (T22, T68). Reads only: nothing is stored and no activity is started.
 */
@RunWith(AndroidJUnit4::class)
class DisplayIdentityChangesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val observer = AndroidCapabilityObserver(context)
    private fun shell(command: String) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
    }

    @After fun removeOverlay() { OverlayScreens.remove() }

    /** True when this screen's current mode is [width] x [height], in either orientation. */
    private fun DisplayObservation.isMode(width: Int, height: Int) =
        (currentMode as? Observed.Known)?.value?.let { setOf(it.widthPx, it.heightPx) == setOf(width, height) } == true

    /**
     * Sets the overlay screens to [value] and waits until Android shows exactly [modes] beside the built-in screen, none of
     * them under an ID in [retired]. Setup only: a slow system is reported as such, never mistaken for an identity defect.
     */
    private fun overlays(value: String, modes: List<Pair<Int, Int>>, retired: Set<Int> = emptySet()): CapabilityObservation {
        shell("settings put global overlay_display_devices $value")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) {
            val observed = observer.observe()
            val others = observed.displays.filter { !it.isDefault }
            if (others.size == modes.size && others.none { it.sessionId in retired } &&
                modes.all { (width, height) -> others.count { it.isMode(width, height) } == 1 }) return observed
            check(System.nanoTime() < deadline) { "Environment: the overlay screens '$value' were not all present under new IDs within 20 s" }
            Thread.sleep(100)
        }
    }

    /** Main on the bottom with the Library, [second] on top with games: a confirmed record as Arrange your screens keeps it. */
    private fun record(main: DisplayObservation, second: DisplayObservation) = Arrangement(
        mapOf(Label.One to DisplaySignature.of(main), Label.Two to DisplaySignature.of(second)),
        PhysicalLayout.Vertical(Label.Two, Label.One), ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))

    private fun await(queue: LinkedBlockingQueue<Resolution>, what: String, predicate: (Resolution) -> Boolean): Resolution {
        // 20 s, as DisplayTopologyWatcherTest: in a full suite the display service can be that slow under load.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        val seen = ArrayList<String>()
        while (System.nanoTime() < deadline) {
            val next = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
            if (predicate(next)) return next
            seen += next.javaClass.simpleName
        }
        throw AssertionError("$what: the expected resolution did not arrive; saw $seen")
    }

    @Test fun aScreenBackUnderANewIdKeepsItsConfirmedRolesAndAThirdScreenIsLeftAlone() {
        val before = overlays("1280x720/213", listOf(1280 to 720))
        val main = before.displays.single { it.isDefault }
        val second = before.displays.single { !it.isDefault }
        val record = record(main, second)
        // Android re-creates every overlay screen when the setting changes: the same screen returns under a new ID,
        // now beside a third one.
        val after = overlays("1280x720/213;800x600/160", listOf(1280 to 720, 800 to 600), retired = setOf(second.sessionId))
        val returned = after.displays.single { !it.isDefault && it.isMode(1280, 720) }
        val third = after.displays.single { !it.isDefault && it.isMode(800, 600) }
        // Android renames an overlay screen every time it re-creates it, so the emulator cannot show the same screen
        // returning: applying the record to it and asking are both accepted, the third screen taking a role never is
        // (Doug's decision 28, 2026-10-12; as listingTheScreensInTheOtherOrder... already allows).
        when (val resolution = ArrangementResolver.resolve(after, listOf(record), gameplayActive = false)) {
            is Resolution.Apply -> {
                assertEquals(record, resolution.arrangement)
                assertEquals("the roles follow the screen, not its old ID",
                    mapOf(Label.One to main.sessionId, Label.Two to returned.sessionId), resolution.assignment)
                assertFalse("the third screen is left alone", third.sessionId in resolution.assignment.values)
            }
            is Resolution.NeedsSetup, is Resolution.NeedsIdentification -> Unit
            else -> throw AssertionError("with a third screen the record applies to its screen under ID " +
                "${returned.sessionId} (was ${second.sessionId}) or the setup asks; got $resolution")
        }
    }

    @Test fun listingTheScreensInTheOtherOrderNeverHandsOneScreensRoleToTheOther() {
        val listed = overlays("1280x720/213;800x600/160", listOf(1280 to 720, 800 to 600))
        val main = listed.displays.single { it.isDefault }
        val large = listed.displays.single { !it.isDefault && it.isMode(1280, 720) }
        val small = listed.displays.single { !it.isDefault && it.isMode(800, 600) }
        val record = record(main, large)
        assertEquals("in the order it was confirmed, the record applies",
            mapOf(Label.One to main.sessionId, Label.Two to large.sessionId),
            (ArrangementResolver.resolve(listed, listOf(record), gameplayActive = false) as? Resolution.Apply)?.assignment)
        val reversed = overlays("800x600/160;1280x720/213", listOf(1280 to 720, 800 to 600), retired = setOf(large.sessionId, small.sessionId))
        val largeNow = reversed.displays.single { !it.isDefault && it.isMode(1280, 720) }
        // Recovering the mapping and asking are both allowed; giving the larger screen's role to the smaller one never is.
        when (val resolution = ArrangementResolver.resolve(reversed, listOf(record), gameplayActive = false)) {
            is Resolution.Apply -> assertEquals("a recovered mapping follows the screen, not its place in the list",
                mapOf(Label.One to main.sessionId, Label.Two to largeNow.sessionId), resolution.assignment)
            is Resolution.NeedsSetup, is Resolution.NeedsIdentification -> Unit
            else -> throw AssertionError("three usable screens either apply the record or ask; got $resolution")
        }
    }

    @Test fun fiveAttachAndDetachCyclesEachReResolveAndKeepTheConfirmedRecord() {
        val present = overlays("1280x720/213", listOf(1280 to 720))
        val main = present.displays.single { it.isDefault }
        val record = record(main, present.displays.single { !it.isDefault })
        OverlayScreens.remove()
        val thread = HandlerThread("hotplug-cycles").also { it.start() }
        val queue = LinkedBlockingQueue<Resolution>()
        val watcher = DisplayTopologyWatcher(context.getSystemService(DisplayManager::class.java), observer, { listOf(record) },
            { false }, { main.sessionId }, { queue.put(it) })
        Handler(thread.looper).post { watcher.start(Handler(thread.looper)) }
        try {
            await(queue, "start") { it is Resolution.SingleScreen }
            // A crash or a silent listener on the third attach is the failure others have shipped: five, not one.
            repeat(5) { index ->
                val cycle = "cycle ${index + 1}"
                shell("settings put global overlay_display_devices 1280x720/213")
                val back = await(queue, "$cycle, attach") { it is Resolution.Apply } as Resolution.Apply
                assertEquals("$cycle: the confirmed record returns with its screen", record, back.arrangement)
                assertEquals("$cycle: the main screen keeps its role", main.sessionId, back.assignment[Label.One])
                shell("settings delete global overlay_display_devices")
                val away = await(queue, "$cycle, detach") { it is Resolution.SingleScreen } as Resolution.SingleScreen
                assertEquals("$cycle: everything stays usable on the main screen", main.sessionId, away.sessionId)
                assertEquals("$cycle: the record is kept for the screen's return", listOf(record), away.preserved)
                OverlayScreens.remove()
            }
        } finally {
            shell("settings delete global overlay_display_devices")
            Handler(thread.looper).post { watcher.stop() }
            thread.quitSafely()
        }
    }
}
