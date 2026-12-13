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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Real constraint changes, independent of the device's keyboard, resolution and density. */
class LibraryWidthClassTest {
    @get:Rule val ui = createComposeRule()
    private val viewport = mutableStateOf(IntSize(599, 320))
    private val revision = mutableIntStateOf(0)
    private val commits = mutableListOf<Pair<Boolean, Int>>()
    private var measured = IntSize.Zero

    private fun show() {
        ui.setContent {
            // Capture outside the width boundary as the real page does with its current actions and data.
            val contentRevision = revision.intValue
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Layout(content = {
                    LibraryWidthClass { narrow ->
                        SideEffect { commits.add(narrow to contentRevision) }
                        Box(Modifier.fillMaxSize().onSizeChanged { measured = it })
                    }
                }) { children, constraints ->
                    // Read in measure only, as windowInsetsPadding does during keyboard animation.
                    val size = viewport.value
                    val child = children.single().measure(Constraints.fixed(size.width, size.height))
                    layout(constraints.maxWidth, constraints.maxHeight) { child.place(0, 0) }
                }
            }
        }
        ui.runOnIdle {
            assertEquals(viewport.value, measured)
            assertEquals(listOf(true to 0), commits)
        }
    }

    private fun resize(width: Int, height: Int) {
        val requested = IntSize(width, height)
        ui.runOnIdle { viewport.value = requested }
        ui.runOnIdle { assertEquals("Child must see every size", requested, measured) }
    }

    @Test fun heightOnlyChangesRemeasureWithoutRecomposingTheLibraryContent() {
        show()
        for (height in listOf(300, 224, 173, 90, 210, 320)) resize(599, height)
        ui.runOnIdle { assertEquals(listOf(true to 0), commits) }
    }

    @Test fun widthCrossingsAndUpdatedContentReachTheCurrentViewport() {
        show()
        resize(600, 320)
        resize(610, 180)
        ui.runOnIdle { assertEquals(listOf(true to 0, false to 0), commits) }
        ui.runOnIdle { revision.intValue++ }
        ui.runOnIdle { assertEquals(false to 1, commits.last()) }
        resize(599, 180)
        resize(599, 120)
        ui.runOnIdle { assertEquals(listOf(true to 0, false to 0, false to 1, true to 1), commits) }
    }
}
