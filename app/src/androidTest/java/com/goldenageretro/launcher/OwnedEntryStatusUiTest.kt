/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.ScanProgressReader
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** INV-432/175: the real themed Library status, within its ordinary scrolling Pane at Odin panel size. */
class OwnedEntryStatusUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Test fun blockedLeafNamesTheProblemAndExplicitRecoveryStep() { show("back\\\\slash.gbc") }

    @Test fun maximumOrdinaryLeafNameIsNotEllipsizedOrHorizontallyClipped() {
        show("L".repeat(251) + ".gbc")
    }

    private fun show(label: String) {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val expected = context.getString(R.string.scan_status_entry_unavailable, label)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(Modifier.requiredSize(384.dp, 322.dp)) {
                    Pane(theme, "Your library", Modifier.fillMaxSize()) {
                        LibraryState(theme, scanning = false, firstRun = false, stopped = true,
                            status = LibraryScanStatus.EntryUnavailable(label), files = null,
                            progress = ScanProgressReader.open(context), openReview = {})
                    }
                }
            }
        }
        val node = ui.onNodeWithText(expected)
        node.performScrollTo().assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(expected.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = false))
        assertFalse("full label wraps without visual truncation", layout.hasVisualOverflow)
    }
}
