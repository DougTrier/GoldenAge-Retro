/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real bar/Follow holder in a unique proof-private root; no original preferences, reader or device changes. */
@RunWith(AndroidJUnit4::class)
class ManualBar871Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val state = ManualWorkspaceState(true).apply { openTopic = "manual.panels"; goTo("panels") }
    private lateinit var root: File
    private lateinit var context: Context
    private var closes = 0
    private var saves = 0

    @Before fun prepare() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        root = File(real.filesDir, "manual-bar871-" + runId).apply { check(isDirectory || mkdir()) }
        val privateFiles = File(root, "no_backup").apply { check(isDirectory || mkdir()) }
        context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getNoBackupFilesDir(): File = privateFiles
        }
        assertTrue(ManualFollow(context).save(true))
    }

    companion object { private val runId = UUID.randomUUID().toString() }

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun closeIsReachableWithoutScrollingTheToolbar() {
        mount()
        openMoreIfPresent()
        whole(real.getString(R.string.workspace_close))
        ui.onNodeWithText(real.getString(R.string.workspace_close)).performClick()
        ui.runOnIdle { assertEquals(1, closes); assertEquals(0, saves) }
        assertEquals("1", File(root, "manual-follow").readText())
    }

    @Test fun directReturnKeepsTheSettingsRouteAndTopicWithoutAWrite() {
        mount()
        whole(real.getString(R.string.workspace_switch_pane))
        whole(real.getString(R.string.workspace_go_to, real.getString(R.string.panels_title)))
        whole(real.getString(R.string.workspace_return))
        ui.onNodeWithText(real.getString(R.string.workspace_return)).performClick()
        ui.runOnIdle {
            assertEquals(WorkspacePane.MANUAL, state.active)
            assertEquals(listOf("panels"), state.settingsRoute)
            assertEquals("manual.panels", state.openTopic)
            assertEquals(0, closes)
            assertEquals(0, saves)
        }
    }

    @Test fun failedFollowKeepsDesiredAndSavedVisibleOutsideTheMenuAndRetriesExplicitly() {
        val blocker = File(root, "manual-follow.new").apply { check(mkdir()) }
        mount(300)
        openMoreIfPresent()
        val follow = real.getString(R.string.workspace_follow) + ": " + real.getString(R.string.panels_on)
        ui.onNodeWithText(follow).performClick()
        val failed = real.getString(R.string.manual798_not_kept)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(failed).assertIsDisplayed()
        ui.onNodeWithText(real.getString(R.string.workspace871_more, real.getString(R.string.panels_off)))
            .assertIsDisplayed()
        ui.onNodeWithText(real.getString(R.string.manual798_saved, real.getString(R.string.panels_on)))
            .assertIsDisplayed()
        whole(real.getString(R.string.manual798_retry))
        assertEquals("1", File(root, "manual-follow").readText())
        assertEquals(1, saves)
        check(blocker.delete())
        ui.onNodeWithText(real.getString(R.string.manual798_retry)).performClick()
        ui.waitUntil(10_000) { File(root, "manual-follow").readText() == "0" &&
            ui.onAllNodesWithText(failed).fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle {
            assertEquals(2, saves)
            assertEquals(0, closes)
            assertEquals(listOf("panels"), state.settingsRoute)
            assertEquals("manual.panels", state.openTopic)
        }
    }

    private fun more() = real.getString(R.string.workspace871_more, real.getString(R.string.panels_on))

    private fun openMoreIfPresent() {
        if (ui.onAllNodesWithText(more()).fetchSemanticsNodes().isEmpty()) return
        ui.onNodeWithText(more()).assertIsDisplayed().performClick()
        ui.waitUntil(5_000) {
            ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
                val type = (it.layoutParams as? WindowManager.LayoutParams)?.type
                it.hasWindowFocus() && type == WindowManager.LayoutParams.TYPE_APPLICATION
            } }
        }
    }

    private fun whole(value: String) {
        val node = ui.onNodeWithText(value).assertIsDisplayed()
        assertEquals("Whole toolbar/menu target: $value", theme.metric(MetricRole.ACTION),
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    private fun mount(height: Int = 70) {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalContext provides context, LocalDensity provides Density(1f, 1f)) {
                    Box(Modifier.requiredSize(683.dp, height.dp)) {
                        ManualWorkspaceBar(theme, state, { desired ->
                            saves++
                            ManualFollow(context).save(desired)
                        }, { closes++ })
                    }
                }
            }
        }
        val oldLabel = real.getString(R.string.workspace_follow) + ": " + real.getString(R.string.panels_on)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(more()).fetchSemanticsNodes().isNotEmpty() ||
            ui.onAllNodesWithText(oldLabel).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }
}
