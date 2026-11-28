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
import androidx.compose.ui.test.assertIsDisplayed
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
class ImageCleanup1018Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var receipt: ImageJournalRecord1007
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val snapshot get() = File(root, "snapshot-" + receipt.plan.snapshot)

    @Before fun ownCleanup1018() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-cleanup1018-mode"))
        ui.waitUntil(20_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        receipt = (ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImageSaved1008).record
        assertEquals(ImageRetired1009, ImageMaintenance1009(scene.context).retire(receipt))
    }

    @After fun releaseCleanup1018() {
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

    private fun mount1018() {
        val input = ImageInput1006("Cleanup1018", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        ui.onNodeWithText(real.getString(R.string.image1014_history)).performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(real.getString(R.string.image1014_empty))
            .fetchSemanticsNodes().isNotEmpty() }
    }

    private fun clean1018(message: String) {
        val label = "Clean verified temporary copy"
        assertTrue("Private history must offer verified temporary-copy cleanup",
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty())
        val button = ui.onNodeWithText(label)
        if (!button.isDisplayed()) button.performScrollTo()
        button.assertIsDisplayed().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        val result = ui.onNodeWithText(message)
        if (!result.isDisplayed()) result.performScrollTo()
        result.assertIsDisplayed()
    }

    @Test fun explicitHistoryCleanupRemovesOnlyVerifiedTemporaryCopy1018() {
        val archive = checkNotNull(ImageMaintenance1009(scene.context).archives()).names.single()
        val before = files1018(File(root, archive))
        val public = store.bytes.mapValues { it.value.toList() }
        mount1018()
        assertTrue(snapshot.isDirectory)
        clean1018("Verified temporary copy removed. Shared files and history are kept.")
        assertFalse(snapshot.exists())
        assertEquals(before, files1018(File(root, archive)))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertTrue(store.removed1011.isEmpty())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        ui.onNodeWithText(real.getString(R.string.image1014_back)).performClick()
    }

    @Test fun refusedCleanupKeepsChangedPrivateDataAndReportsNoRemoval1018() {
        File(snapshot, "unknown1018").writeText("PRESERVE1018")
        val before = files1018(root)
        val public = store.bytes.mapValues { it.value.toList() }
        mount1018()
        clean1018("Temporary cleanup unfinished. Any remaining private copy is kept for another attempt. " +
            "Shared files and history are kept.")
        assertEquals(before, files1018(root))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved))
            .fetchSemanticsNodes().isEmpty())
        assertTrue(store.removed1011.isEmpty())
    }

    private fun files1018(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }
}
