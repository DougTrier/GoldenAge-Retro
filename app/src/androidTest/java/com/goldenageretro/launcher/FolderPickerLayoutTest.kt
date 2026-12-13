/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The real folder actions and instructions, without granting access or adding anything to the library. */
@RunWith(AndroidJUnit4::class)
class FolderPickerLayoutTest {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun firstFolderNeedsNoIntroductoryScrollAndNetworkShareHasItsOwnTouchTarget() {
        val compact = mutableStateOf(false)
        val calls = mutableListOf<String>()
        ui.setContent {
            val narrow = compact.value
            CompositionLocalProvider(
                LocalDensity provides Density(1f, if (narrow) 2f else 1f),
                LocalLayoutDirection provides if (narrow) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                Box(if (narrow) Modifier.requiredSize(288.dp, 260.dp) else Modifier.requiredSize(760.dp, 322.dp)) {
                    LibraryPageLayout(theme, firstRun = true, addFolder = { calls += "add" },
                        addShare = { calls += "share" }, actions = null,
                        folders = { Copy(stringResource(R.string.first_run_line), theme) },
                        library = { Copy(stringResource(R.string.library_head_empty), theme) })
                }
            }
        }
        for (narrow in listOf(false, true)) {
            ui.runOnIdle { compact.value = narrow }
            for (id in listOf(R.string.add_folder, R.string.smb_open)) {
                val label = context.getString(id)
                val action = ui.onNodeWithText(label)
                if (id == R.string.smb_open) action.performScrollTo()
                val node = action.assertIsDisplayed().fetchSemanticsNode()
                assertEquals(label, node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
                assertEquals(label, node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
                ui.onNodeWithText(label, useUnmergedTree = true).assertWholeLabel(label)
                action.performTouchInput { click() }
            }
        }
        ui.runOnIdle { assertEquals(listOf("add", "share", "add", "share"), calls) }
    }
}
