/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Manual workspace's two panes (baseline 649): IA-26 Go to setting moves Settings and never reloads the Manual;
 * IA-27 Back stays inside the Settings pane until its entry, where it closes; IA-29 contextual help follows the latest
 * setting once, never echoing a Go to back into the Manual, and Follow Off leaves the reader's page alone.
 */
class ManualWorkspaceStateLogicTest {
    @Test fun goToMovesSettingsAndNeverAsksTheManualToReload() {
        val state = ManualWorkspaceState(follow = true)
        state.openTopic = "manual.scraper"
        state.goTo("scraper")
        assertEquals("scraper", state.section)
        assertEquals(WorkspacePane.SETTINGS, state.active)
        assertTrue(state.fromGoTo)
        assertNull("the topic that sent Go to is not reopened", state.followRequest)
        state.returnToInstructions()
        assertEquals(WorkspacePane.MANUAL, state.active)
        state.goTo("scraper")
        assertEquals("the same section is not stacked twice", listOf("scraper"), state.settingsRoute)
    }

    @Test fun backStaysInsideSettingsUntilItsEntry() {
        val state = ManualWorkspaceState(follow = false)
        state.opened("storage")
        state.opened("graphics")
        assertTrue(state.back())
        assertEquals("storage", state.section)
        assertTrue(state.back())
        assertFalse("at its entry route Back closes the workspace", state.back())
        assertFalse(state.fromGoTo)
    }

    @Test fun followShowsTheLatestSettingsTopicOnceAndOffLeavesTheReaderAlone() {
        val state = ManualWorkspaceState(follow = true)
        state.opened("arrange")
        assertEquals("manual.arrange", state.followRequest?.topicId)
        state.followRequest = null
        state.openTopic = "manual.arrange"
        state.opened("arrange")
        assertNull("the topic already open is not reloaded", state.followRequest)
        state.opened("cover-style")
        assertEquals("the latest setting wins", "manual.cover_style", state.followRequest?.topicId)
        state.followRequest = null
        state.opened("storage")
        assertNull("a section with no topic asks for nothing", state.followRequest)

        val off = ManualWorkspaceState(follow = false)
        off.opened("scraper")
        assertNull(off.followRequest)
        off.followChanged(true)
        assertEquals("turning Follow on synchronizes once to the section shown", "manual.scraper", off.followRequest?.topicId)
    }

    @Test fun goToOnlyNamesSectionsThePaneShowsInPlace() {
        for (topic in listOf("manual.arrange", "manual.scraper", "manual.cover_style")) {
            val section = checkNotNull(ManualSettingLinks.section(topic))
            assertTrue(section, section in ManualSettingLinks.IN_PLACE)
            assertEquals(topic, ManualSettingLinks.topic(section))
        }
        assertEquals("the cover-style topic opens its own setting", "cover-style",
            ManualSettingLinks.section("manual.cover_style"))
        assertNull("platform-menu artwork help must not open unrelated cover-style settings",
            ManualSettingLinks.section("manual.artwork"))
        assertNull(ManualSettingLinks.section("manual.unknown"))
        assertNull(ManualSettingLinks.section(null))
    }
}
