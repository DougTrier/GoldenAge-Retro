/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.printToString
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_RESULTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.CLEAR
import com.goldenageretro.launcher.ManualSearchHarness.Companion.HINT
import com.goldenageretro.launcher.ManualSearchHarness.Companion.NO_RESULTS_HINT
import com.goldenageretro.launcher.ManualSearchHarness.Companion.SCREEN
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TITLES
import com.goldenageretro.launcher.ManualSearchHarness.Companion.found
import com.goldenageretro.launcher.ManualSearchHarness.Companion.noResults
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.launcher.ManualSearchHarness.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual's search at twice-size text (baseline 178; INV-23/44/51/307): the band, each result's title and snippet,
 * the no-results text and topics, and an article's title and Back are each revealed whole into the Manual page's own
 * scrolling viewport; every target is at least the action height; and focus still opens no keyboard. Where the real
 * keyboard covers the page, nothing is hidden or closed to pass a case: the keyboard's own transition is a stated
 * prerequisite. Profiles: 01, 03 and 05 F2_320; 02, 04 and 06 F2_360.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchLargeTextTest {
    @get:Rule(order = 0) val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)

    /** Observe only opted-in failures while the outer activity rule still owns the failed screen. */
    @get:Rule(order = 1) val failureState = object : TestWatcher() {
        override fun failed(error: Throwable, description: Description) {
            if (InstrumentationRegistry.getArguments().getString("manualViewportCapture944") != "true") return
            runCatching { captureFailure(description.methodName.orEmpty()) }
                .exceptionOrNull()?.let(error::addSuppressed)
        }
    }

    private fun captureFailure(method: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val name = method.filter { it.isLetterOrDigit() }.take(80)
        val folder = File(instrumentation.targetContext.cacheDir, "manual944-$name")
        check(folder.mkdir())
        File(folder, "semantics.txt").writeText(ui.onMainRoot().printToString(maxDepth = 40).take(65_536))
        ui.runOnUiThread {
            val view = ui.activity.window.decorView
            val insets = ViewCompat.getRootWindowInsets(view)
            File(folder, "window.txt").writeText("focus=${view.hasWindowFocus()} attached=${view.isAttachedToWindow} " +
                "root=${view.width}x${view.height} ime=${insets?.isVisible(WindowInsetsCompat.Type.ime())} " +
                "imeBottom=${insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom} " +
                "density=${ui.activity.resources.displayMetrics.density} " +
                "font=${ui.activity.resources.configuration.fontScale}")
        }
        val pixels = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(folder, "screen.png").outputStream().use {
                check(pixels.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { pixels.recycle() }
    }

    // 01
    @Test fun twiceSize320TheSearchBandIsWhole() {
        manual.show(Profile.F2_320)
        manual.assertWhole(HINT)
        manual.type("talk")
        manual.assertWhole(CLEAR)
        manual.assertInView(manual.reveal(manual.field()), "the field")
    }

    // 02
    @Test fun twiceSize360EachResultTitleIsWhole() {
        manual.show(Profile.F2_360)
        manual.type("screen")
        manual.expect("the results") { manual.drawn(found(SCREEN.size)) }
        manual.assertWhole(found(SCREEN.size))
        for (each in SCREEN) {
            manual.assertWhole(title(each))
        }
    }

    // 03
    @Test fun twiceSize320NoResultsTextAndEveryTopicAreWhole() {
        manual.show(Profile.F2_320)
        manual.type("wifi transfer")
        manual.expect("no results") { manual.drawn(noResults("wifi transfer")) }
        manual.assertWhole(noResults("wifi transfer"))
        manual.assertWhole(NO_RESULTS_HINT)
        TITLES.forEach { manual.assertWhole(it) }
    }

    // 04
    @Test fun twiceSize360AnArticlesTitleAndBackAreWhole() {
        manual.show(Profile.F2_360)
        manual.type("talk")
        manual.expect("its two results") { manual.drawn(found(2)) }
        manual.open(title("manual.voice"))
        manual.expect("the article") { manual.drawn(BACK_TO_RESULTS) }
        manual.assertWhole(BACK_TO_RESULTS)
        manual.assertWhole(title("manual.voice"))
    }

    // 05
    @Test fun twiceSize320EveryTargetIsAtLeastTheActionHeight() {
        manual.show(Profile.F2_320)
        manual.type("wifi transfer")
        manual.expect("no results") { manual.drawn(noResults("wifi transfer")) }
        for (each in TITLES) {
            val row = manual.reveal(manual.row(each))
            assertTrue("'$each' is at least the action height", row.size.height >= manual.actionHeight() - 1f)
            assertEquals("'$each' is one target", 1, manual.rowCount(each))
        }
    }

    // 06
    @Test fun twiceSize360FocusStillOpensNoKeyboard() {
        manual.show(Profile.F2_360)
        manual.keyboardMode()
        try {
            ui.onNode(manual.byId(manual.fieldBox().id)).performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            manual.assertNothingDispatched("after focus alone")
            assertTrue("prerequisite: the search box has focus", manual.focused(manual.fieldBox()))
            assertFalse("focus alone opens no keyboard (INV-307)", manual.keyboardUp())
            assertEquals("nothing typed", "", manual.query())
        } finally {
            manual.restoreTouchMode()
        }
    }
}
