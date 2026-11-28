/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.app.KeyguardManager
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.SettingsCategory882
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Normal Main content only: actual quick actions, Settings category/tile and reversible navigation. */
@RunWith(AndroidJUnit4::class)
class ImageShellEntry1035Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val input = ImageFormInput1034(ui)
    private val library get() = hasText(real.getString(R.string.library)) and hasClickAction()
    private var before: Map<String, ByteArray?> = emptyMap()

    @Before fun ownShell1035() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-shell1035-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        input.anchor = library; input.ready(library)
        before = listOf("appearance.json", "appearance.json.bak").associateWith(::appearanceBytes)
    }

    @After fun preserveShell1035() {
        input.keys.cancelHeld()
        for ((name, bytes) in before) assertArrayEquals(bytes, appearanceBytes(name))
    }

    @Test fun showingKeyguardWitnessRefusesTheOtherwiseFocusedProofRoot1035() {
        val view = input.currentRoot()
        ui.runOnIdle {
            assertFalse("prerequisite: actual proof window is unlocked",
                checkNotNull(real.getSystemService(KeyguardManager::class.java)).isKeyguardLocked)
            requireImageInput1035(view, locked = false)
            assertThrows(IllegalStateException::class.java) { requireImageInput1035(view, locked = true) }
        }
    }

    @Test fun normalMainStartSettingsAndAppearanceShareReturnWithoutEdits1035() {
        input.keys.press(KeyEvent.KEYCODE_BUTTON_START)
        window(R.string.quick_title)
        input.activate(text(R.string.settings) and hasClickAction())
        val category = dropdown(R.string.settings882_library)
        input.anchor = category; input.ready(category)
        input.activate(category)
        window(R.string.look872_cancel)
        input.keys.press(KeyEvent.KEYCODE_DPAD_UP)
        input.activate(text(R.string.settings882_look))
        input.anchor = dropdown(R.string.settings882_look); input.ready(input.anchor)
        input.activate(text(R.string.look_title) and hasClickAction())
        input.anchor = dropdown(R.string.theming1052_elements); input.ready(input.anchor)
        activateImageSection1036(input)
        window(R.string.look872_cancel)
        input.keys.press(KeyEvent.KEYCODE_DPAD_UP)
        input.activate(text(R.string.look_share))
        input.anchor = dropdown(R.string.look_share); input.ready(input.anchor)
        assertEquals(3, input.nodes(hasSetTextAction()).size)
        input.ready(text(R.string.image1014_history))
        assertFalse("Navigation alone must not open IME", ui.runOnIdle {
            ViewCompat.getRootWindowInsets(ui.activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        })
        input.keys.press(KeyEvent.KEYCODE_BUTTON_B)
        input.anchor = SettingsCategory882.entries.map { dropdown(it.label) }.reduce { a, b -> a or b }
        input.ready(input.anchor)
        input.keys.press(KeyEvent.KEYCODE_BUTTON_B)
        input.anchor = library; input.ready(library)
        assertTrue(input.target(library).config.getOrNull(SemanticsProperties.Selected) == true)
    }

    private fun text(id: Int) = hasText(real.getString(id))
    private fun dropdown(id: Int) = hasText(real.getString(R.string.look872_dropdown, real.getString(id)))
    private fun window(id: Int) { input.anchor = text(id); input.ready(input.anchor) }

    private fun appearanceBytes(name: String): ByteArray? {
        val file = File(real.filesDir, name)
        val stat = try { Os.lstat(file.path) }
        catch (error: ErrnoException) { if (error.errno == OsConstants.ENOENT) return null else throw error }
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid())
        check(stat.st_size in 0..APPEARANCE_BOUND1035)
        return file.readBytes()
    }
}

private const val APPEARANCE_BOUND1035 = 1024L * 1024L
