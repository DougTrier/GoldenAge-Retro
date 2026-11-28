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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Read-only normal history route; generated private art and an injected store only. */
@RunWith(AndroidJUnit4::class)
class ImageArchive1016Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun ownArchive1016() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-archive1016-mode"))
        ui.waitUntil(20_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
    }

    @After fun releaseArchive1016() {
        try { ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle() }
        finally { if (::scene.isInitialized) scene.close() }
    }

    @Test fun privateHistoryIdentifiesFilesWithoutChangingOrResumingAnything1016() {
        val store = ImageStoreFault1008()
        val prepared = scene.ready()
        val saved = ImagePublisher1008(scene.context, store).confirm(prepared) as ImageSaved1008
        assertEquals(ImageRetired1009, ImageMaintenance1009(scene.context).retire(saved.record))
        val root = File(scene.context.noBackupFilesDir, "image-exports")
        val archive = checkNotNull(ImageMaintenance1009(scene.context).archives()).names.single()
        val before = files1016(root)
        val public = store.bytes.mapValues { it.value.toList() }
        val input = ImageInput1006("Archive1016", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        ui.onNodeWithText(real.getString(R.string.image1014_history)).performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(real.getString(R.string.image1014_empty))
            .fetchSemanticsNodes().isNotEmpty() }
        for (text in listOf(archive, saved.record.plan.image.name, saved.record.plan.credits.name)) {
            val node = ui.onNodeWithText(text, substring = true)
            assertTrue("Private history must identify $text", ui.onAllNodesWithText(text, substring = true)
                .fetchSemanticsNodes().isNotEmpty())
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed()
        }
        ui.onNodeWithText(real.getString(R.string.image1014_back)).performClick()
        assertEquals(before, files1016(root))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertTrue(store.removed1011.isEmpty())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }

    private fun files1016(root: File): Map<String, Pair<Long, List<Byte>>> = root.walkTopDown()
        .filter { it.isFile }.associate { it.relativeTo(root).path to (it.lastModified() to it.readBytes().toList()) }
}
