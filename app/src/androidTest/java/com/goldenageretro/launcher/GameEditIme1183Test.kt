/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Independent native IME observation; no external hierarchy dump or product-state injection after the touch. */
@RunWith(AndroidJUnit4::class)
class GameEditIme1183Test {
    @get:Rule val ui = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val id = UUID.randomUUID()
    private val open = mutableStateOf(false)
    private var bound = false
    private var contentBound = false
    private lateinit var frames: File

    @Before fun admitOwnedComponent() {
        assertEquals("operator", arguments.getString("editImeQa-mode"))
        assertEquals("com.goldenageretro.launcher.themeproof", app.packageName)
        assertEquals("THEME TEST - GoldenAge Retro", app.applicationInfo.loadLabel(app.packageManager).toString())
        assertEquals(30, Build.VERSION.SDK_INT)
        assertEquals("ranchu", Build.HARDWARE)
        assertEquals(1.0f.toRawBits(), app.resources.configuration.fontScale.toRawBits())
        val nonce = arguments.getString("editImeQa-capture").orEmpty()
        require(nonce.matches(Regex("[0-9a-f]{32}")))
        assertFalse("new synthetic identity", GameEdits.folder(app, id.toString()).exists())
        frames = File(app.cacheDir, "qa-edit-ime-$nonce")
        check(frames.mkdir())
        bound = true
    }

    @After fun closeOwnedComponent() {
        if (!bound) return
        instrumentation.runOnMainSync { open.value = false }
        if (contentBound) ui.waitForIdle()
        val folder = GameEdits.folder(app, id.toString())
        try { assertFalse("opening and requesting the keyboard writes no edits", folder.exists()) }
        finally { if (folder.exists()) check(folder.deleteRecursively()) }
    }

    @Test fun requestedKeyboardStaysOnTitleInShortWindow() = observe("landscape", 1080, 624, 208)

    @Test fun requestedKeyboardStaysOnTitleInPortraitWindow() = observe("portrait", 1080, 1920, 420)

    private fun observe(point: String, width: Int, height: Int, dpi: Int) {
        assertEquals("explicit point admission", point, arguments.getString("editImeQa-point"))
        assertEquals("effective density", dpi, app.resources.displayMetrics.densityDpi)
        val source = "IME1183 original.gbc"
        val game = LibraryGamePreview(id, "gbc", source, LibraryTitleSource.UNKNOWN, unavailable = false,
            favorite = null, hidden = null, favoriteRevision = 0, hiddenRevision = 0,
            identityLinkRevision = 0, editable = false)
        val drafts = GameEditDrafts()
        open.value = true
        ui.setContent { if (open.value) GameEditDialog(theme, game, GameArt.shared(app), drafts, open) {} }
        contentBound = true
        val expectedTitle = GameTitles.split(source).first
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(expectedTitle)).fetchSemanticsNodes().isNotEmpty() }
        val title = hasContentDescription(app.getString(R.string.edit1073_title))
        val observation = EditImeObservation1183(ui, frames, width, height, theme)
        observation.capture("before", requireHeading = true)
        assertFalse("precondition: the editor starts without an IME", observation.snapshot().ime)
        val result = observation.watch {
            ui.onNode(title).performTouchInput { click() }
        }
        observation.capture("after", requireHeading = false)
        observation.record(point, result, GameEdits.folder(app, id.toString()).exists())
        assertTrue("requested keyboard and selected Title focus persist for 1500ms; sawIme=" + result.sawIme,
            result.stable)
        assertEquals("requesting the keyboard preserves the selected title", expectedTitle, drafts.title.value)
        assertFalse("requesting the keyboard is not a text edit", drafts.dirty.value)
    }
}
