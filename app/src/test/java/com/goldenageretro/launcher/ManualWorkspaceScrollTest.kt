/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-563 (amended baseline 801): one Manual reading owner must not wrap the Settings workspace. This architectural
 * guard catches the old shared-owner shape; actual finite measurement and independent scrolling are qualified by
 * ManualWideSettingsTest and ManualHelpLinks801Test, not by a source-text assertion.
 */
class ManualWorkspaceScrollTest {
    private val shell = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/FoundationShell.kt",
        until = "phase 4: MainActivity's state holder (Q09)")
    private val workspace = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/ManualWorkspace.kt",
        until = "phase 4: MainActivity's state holder (Q09)")

    @Test fun theSingleManualReadingOwnerIsSeparateFromTheBoundedWorkspacePanes() {
        assertEquals("one Manual reading owner", 1,
            Regex("\\.manualReading\\(reading\\)").findAll(shell + workspace).count())
        val page = shell.substring(shell.indexOf("Page.MANUAL -> {"), shell.indexOf("ShowIncomingBoard(theme)"))
        assertFalse("the whole workspace must not borrow Manual scrolling", page.contains("manualReading(reading)"))
        // Since 75b1ef73 the workspace's header and body go through ManualViewport945, whose ShellViewports measures the
        // body with a fixed remaining height; the body fills exactly that allocation.
        val compact = workspace.replace(Regex("\\s+"), " ")
        val expectedHeader =
            "header = { Box(Modifier.onSizeChanged { onWorkspaceBarHeight(it.height) }) { ManualWorkspaceBar("
        assertTrue(
            "the workspace allots its body through the bounded Manual viewport",
            compact.contains("ManualViewport945( theme, \"workspace\"") && compact.contains(expectedHeader),
        )
        assertTrue("the bounded body keeps the remaining pane allocation",
            compact.contains("Box(Modifier.fillMaxSize()) { ManualWorkspacePanels("))
        val viewport = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/ManualViewport945.kt",
            until = "phase 4: MainActivity's state holder (Q09)")
        assertTrue("the Manual viewport hands its page to ShellViewports", viewport.contains("ShellViewports(") &&
            viewport.contains("page = content)"))
    }
}
