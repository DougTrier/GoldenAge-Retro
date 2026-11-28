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
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageDiscardCleanup1020Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var receipt: ImageJournalRecord1007
    private lateinit var removedBefore: List<String>
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val snapshot get() = File(root, "snapshot-" + receipt.plan.snapshot)

    @Before fun ownCleanup1020() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-cleanup1020-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        store.beforePublish = { throw IOException("HOLD1020") }
        val pending = ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImagePending1008
        receipt = (pending.observed as ImageJournalLoaded1007).record
        store.beforePublish = null
        assertTrue(ImageDiscard1011(scene.context, store).discard(receipt) is ImageDiscarded1011)
        removedBefore = store.removed1011.toList()
    }

    @After fun releaseCleanup1020() {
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

    private fun mount1020() {
        val input = ImageInput1006("Cleanup1020", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        ui.onNodeWithText(real.getString(R.string.image1014_history)).performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(real.getString(R.string.image1014_empty))
            .fetchSemanticsNodes().isNotEmpty() }
    }

    private fun focused1020(text: String): Boolean {
        val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()
        val host = (node?.root as? ViewRootForTest)?.view
        return host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
    }

    private fun clean1020(message: String) {
        val label = "Clean verified temporary copy"
        assertTrue("1020 discarded record must offer verified temporary cleanup",
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty())
        ui.waitUntil(10_000) { focused1020(label) }
        val button = ui.onNodeWithText(label)
        if (!button.isDisplayed()) button.performScrollTo()
        button.assertIsDisplayed().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        val result = ui.onNodeWithText(message)
        if (!result.isDisplayed()) result.performScrollTo()
        result.assertIsDisplayed()
    }

    @Test fun explicitHistoryCleanupRemovesOnlyVerifiedTemporaryCopy1020() {
        val archive = checkNotNull(ImageMaintenance1009(scene.context).archives()).discarded.single()
        val before = files1020(File(root, archive))
        val public = store.bytes.mapValues { it.value.toList() }
        mount1020()
        assertTrue(snapshot.isDirectory)
        clean1020("Verified temporary copy removed. Shared files and history are kept.")
        assertFalse(snapshot.exists())
        assertEquals(before, files1020(File(root, archive)))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertEquals(removedBefore, store.removed1011.toList())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        ui.onNodeWithText(real.getString(R.string.image1014_back)).performClick()
    }

    @Test fun refusedCleanupKeepsChangedPrivateDataAndReportsNoRemoval1020() {
        File(snapshot, "unknown1020").writeText("PRESERVE1020")
        val before = files1020(root)
        val public = store.bytes.mapValues { it.value.toList() }
        mount1020()
        clean1020("Temporary cleanup unfinished. Any remaining private copy is kept for another attempt. " +
            "Shared files and history are kept.")
        assertEquals(before, files1020(root))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved))
            .fetchSemanticsNodes().isEmpty())
        assertEquals(removedBefore, store.removed1011.toList())
    }

    private fun files1020(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }
}
