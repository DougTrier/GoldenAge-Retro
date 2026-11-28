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
class ImageArchiveRestoreUi1024Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var record: ImageJournalRecord1007
    private lateinit var archive: File
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")

    @Before fun ownPartial1024() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-archive-restore1024-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        store = ImageStoreFault1008().apply { failImagePublication = true }
        assertFalse(ImagePublisher1008(scene.context, store).confirm(scene.ready()) is ImageSaved1008)
        record = (ImageJournal1007(scene.context).read() as ImageJournalLoaded1007).record
        assertEquals(ImageJournalPhase1007.CreditsPublished, record.phase)
        val maintenance = ImageMaintenance1009(scene.context)
        val token = checkNotNull(maintenance.inspect()).token
        maintenance.preserveUnresolved(token)
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        archive = File(root, checkNotNull(maintenance.archives()).names.single())
    }

    @After fun releasePartial1024() {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        if (::scene.isInitialized) {
            var cleaned = false
            ui.waitUntil(10_000) {
                ImagePublicationLane1008.run(ImageJournal1007(scene.context)) {
                    ImageHistoryLane1022.run {
                        synchronized(ImageJournal1007.lock1007) { scene.close(); cleaned = true }
                        ImageReclaimed1010
                    }
                }
                cleaned
            }
        }
    }

    private fun click1024(text: String) {
        ui.waitUntil(10_000) {
            val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()
            val host = (node?.root as? ViewRootForTest)?.view
            host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
        }
        val node = ui.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    @Test fun preservedPartialStatusCanBeRestoredWithoutPublishingOrChangingItsArchive1024() {
        val archiveBefore = files1024(archive)
        val snapshot = File(root, "snapshot-" + record.plan.snapshot)
        val snapshotBefore = files1024(snapshot)
        val publicBefore = store.bytes.mapValues { it.value.toList() }
        val rowsBefore = store.rows.toMap()
        val publishedBefore = store.published.toList()
        val input = ImageInput1006("Restore1024", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        click1024(real.getString(R.string.image1014_history))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(archive.name).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        assertTrue("1024 preserved partial receipt needs an explicit status restore action",
            ui.onAllNodesWithText("Restore saved export status").fetchSemanticsNodes().isNotEmpty())
        click1024("Restore saved export status")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(
            "Saved export status restored. Choose Continue separately to finish publication.")
            .fetchSemanticsNodes().isNotEmpty() }
        assertEquals(ImageJournalLoaded1007(record), ImageJournal1007(scene.context).read())
        assertEquals(archiveBefore, files1024(archive))
        assertEquals(snapshotBefore, files1024(snapshot))
        assertEquals(publicBefore, store.bytes.mapValues { it.value.toList() })
        assertEquals(rowsBefore, store.rows)
        assertEquals(publishedBefore, store.published)
        assertTrue(store.removed1011.isEmpty())
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved)).fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_continue))
            .fetchSemanticsNodes().isNotEmpty())
    }

    private fun files1024(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }
}
