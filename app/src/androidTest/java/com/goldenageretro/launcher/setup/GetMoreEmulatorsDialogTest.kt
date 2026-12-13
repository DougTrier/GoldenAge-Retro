/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated catalog controls and lifecycle. No external app launch, download, permission request or export. */
@RunWith(AndroidJUnit4::class)
class GetMoreEmulatorsDialogTest {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val close = context.getString(R.string.view_close)
    private val closeFocus = FocusRequester()
    private val groups = emulatorCatalogEntries(emptySet())
    private val actions = mutableListOf<String>()

    @Test fun compactCatalogKeepsCloseVisibleAndIdentifiesEachInstallTarget() {
        mount(width = 320, height = 240, scale = 1.5f)
        val direct = GetMoreFilter.DIRECT_ONLY
        val filter = context.getString(direct.title, groups.getValue(direct).size)
        ui.onNodeWithText(filter).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText(filter).assertIsSelected()
        val last = groups.getValue(direct).last()
        val install = context.getString(R.string.update495_install)
        val description = context.getString(R.string.emulator_catalog_action, install, last.label)
        ui.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(description))
        ui.onNodeWithContentDescription(description).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        assertClose()
        ui.runOnIdle { assertEquals(listOf(last.id, "close"), actions) }
    }

    @Test fun shortRtlCatalogShowsTheFullExportInstructionsAndAllowsDismissal() {
        val name = "goldenage-retro-emulators-obtainium (2).json"
        val status = context.resources.getQuantityString(R.plurals.emulator_catalog_saved, 2, 2, name)
        mount(width = 286, height = 180, scale = 2f, status = status)
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(status, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertFalse(results.single().hasVisualOverflow)
        val export = context.getString(R.string.emulator_catalog_export)
        ui.onNode(hasScrollAction()).performScrollToNode(hasText(export))
        ui.onNodeWithText(export).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        assertClose()
        ui.runOnIdle { assertEquals(listOf("export", "close"), actions) }
    }

    @Test fun resumingAfterObtainiumChangesRefreshesEvenWithoutAnEmulatorChange() {
        val attached = AtomicBoolean(false)
        val observed = AtomicReference<Boolean?>(null)
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        ui.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        ui.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                val installed = rememberObtainiumInstalled { attached.get() }
                SideEffect { observed.set(installed) }
            }
        }
        ui.waitUntil(5_000) { observed.get() == false }
        for (present in listOf(true, false)) {
            ui.runOnIdle {
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                attached.set(present)
                owner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            ui.waitUntil(5_000) { observed.get() == present }
        }
        ui.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
    }

    private fun assertClose() {
        val button = ui.onNodeWithText(close).assertIsDisplayed()
        val node = button.fetchSemanticsNode()
        assertTrue(node.size.height >= theme.metric(MetricRole.ACTION))
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        button.performTouchInput { click() }
    }

    private fun mount(width: Int, height: Int, scale: Float, status: String = "") {
        var filter by mutableStateOf(if (status.isEmpty()) GetMoreFilter.NOT_INSTALLED else GetMoreFilter.OBTAINIUM)
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, scale),
                LocalLayoutDirection provides if (status.isEmpty()) LayoutDirection.Ltr else LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(width.dp, height.dp)) {
                    GetMoreCatalog(
                        theme, emptySet(), true, filter, status, busyId = null, exporting = false,
                        progress = null, closeFocus = closeFocus, onFilter = { filter = it },
                        onExport = { actions += "export" }, onEntry = { actions += it.id },
                        onDismiss = { actions += "close" },
                    )
                }
            }
        }
    }
}
