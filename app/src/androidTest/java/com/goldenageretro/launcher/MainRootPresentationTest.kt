/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Presentation
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The main-root matcher beside Android 11's companion screen (nightly 10-14, API 30): the companion there is a
 * Presentation built on the application's context, with no activity behind it, and the profile runs failed because the
 * old matcher kept it as a second main root. Here a Presentation on a private virtual display stands in for it, so
 * the case runs on any device without a second physical screen.
 */
@RunWith(AndroidJUnit4::class)
class MainRootPresentationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.applicationContext
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null

    @After fun close() {
        instrumentation.runOnMainSync { presentation?.dismiss() }
        display?.release()
        reader?.close()
    }

    @Test fun anApplicationPresentationIsNeverTheMainRoot() {
        ui.setContent { BasicText("main window") }
        val images = ImageReader.newInstance(640, 480, PixelFormat.RGBA_8888, 2).also { reader = it }
        val virtual = context.getSystemService(DisplayManager::class.java).createVirtualDisplay("main-root-test",
            640, 480, 160, images.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION).also { display = it }
        instrumentation.runOnMainSync {
            presentation = Presentation(context, virtual.display).apply {
                // As the companion window does from its host: the activity's lifecycle, view model and saved state.
                setContentView(ComposeView(this.context).apply {
                    setViewTreeLifecycleOwner(ui.activity)
                    setViewTreeViewModelStoreOwner(ui.activity)
                    setViewTreeSavedStateRegistryOwner(ui.activity)
                    setContent { BasicText("companion screen") }
                })
                show()
            }
        }
        ui.waitUntil(10_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes().size == 2 }
        assertEquals("prerequisite: two roots, the activity's and the presentation's", 2,
            ui.onAllNodes(isRoot()).fetchSemanticsNodes().size)
        // Exactly one main root, and it holds the activity's content, not the presentation's.
        ui.onMainRoot().assert(hasAnyDescendant(hasText("main window")))
    }
}
