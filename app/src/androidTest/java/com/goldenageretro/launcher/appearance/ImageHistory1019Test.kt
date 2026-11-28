/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageHistory1019Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var record: ImageJournalRecord1007
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val target = "active.json.preserved-ffffffff-ffff-ffff-ffff-ffffffffffff"

    @Before fun ownHistory1019() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-history1019-mode"))
        ui.waitUntil(20_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        record = (ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImageSaved1008).record
        assertEquals(ImageRetired1009, ImageMaintenance1009(scene.context).retire(record))
        val old = checkNotNull(ImageMaintenance1009(scene.context).archives()).names.single()
        assertFalse(File(root, target).exists())
        assertTrue(File(root, old).renameTo(File(root, target)))
        repeat(8) { index ->
            val name = "active.json.preserved-00000000-0000-0000-0000-" + (index + 1).toString().padStart(12, '0')
            File(root, name).apply { check(mkdir()); File(this, "note").writeText("KEEP1019") }
        }
    }

    @After fun releaseHistory1019() {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        if (::scene.isInitialized) {
            var cleaned = false
            ui.waitUntil(10_000) {
                ImagePublicationLane1008.run(ImageJournal1007(scene.context)) {
                    synchronized(ImageJournal1007.lock1007) { scene.close(); cleaned = true }
                    ImageReclaimed1010
                }
                cleaned
            }
        }
    }

    private fun focused1019(text: String): Boolean {
        val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()
        val host = (node?.root as? ViewRootForTest)?.view
        return host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
    }

    private fun click1019(text: String) {
        ui.waitUntil(10_000) { focused1019(text) }
        val node = ui.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    private fun mount1019() {
        val input = ImageInput1006("History1019", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        click1019(real.getString(R.string.image1014_history))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(real.getString(R.string.image1014_empty))
            .fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun laterHistoryPageReachesExactNinthCleanupAndPreservesEarlierGroups1019() {
        val preserved = root.listFiles()!!.filter { it.name.startsWith("active.json.preserved-") }
            .associate { it.name to files1019(it) }
        val public = store.bytes.mapValues { it.value.toList() }
        val snapshot = File(root, "snapshot-" + record.plan.snapshot)
        mount1019()
        assertTrue(ui.onAllNodesWithText(target).fetchSemanticsNodes().isEmpty())
        assertTrue("Retained groups must offer next page beyond first eight groups",
            ui.onAllNodesWithText("Next history page").fetchSemanticsNodes().isNotEmpty())
        click1019("Next history page")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty() }
        click1019("Previous history page")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isEmpty() }
        assertTrue(snapshot.isDirectory)
        click1019("Next history page")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty() }
        click1019("Clean verified temporary copy")
        val removed = "Verified temporary copy removed. Shared files and history are kept."
        ui.waitUntil(10_000) { ui.onAllNodesWithText(removed)
            .fetchSemanticsNodes().isNotEmpty() }
        assertFalse(snapshot.exists())
        for ((name, before) in preserved) assertEquals(before, files1019(File(root, name)))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertTrue(store.removed1011.isEmpty())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }

    private fun files1019(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }
}
