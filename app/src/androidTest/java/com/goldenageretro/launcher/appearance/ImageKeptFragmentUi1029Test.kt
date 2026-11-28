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
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The existing import/resume protocol creates the retained fragment and its audit evidence. */
@RunWith(AndroidJUnit4::class)
class ImageKeptFragmentUi1029Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var fixture: ImageNamespaceScene1026
    private lateinit var kept: File
    private lateinit var receipt: File
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun ownKept1029() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-kept-fragment1029-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        fixture = ImageNamespaceScene1026()
        assertTrue(fixture.restore1026 {
            if (it == "namespace-created:payload") throw IOException("CUT1029 private copy")
        } is ImagePending1008)
        assertEquals(ImageJournalBlocked1007, fixture.journal.read())
        assertTrue(fixture.maintenance.resume() is ImageRecovered1009)
        val names = checkNotNull(fixture.maintenance.archives()).names
        assertEquals(1, names.size)
        receipt = File(fixture.root, names.single())
        val fragments = checkNotNull(receipt.listFiles()).filter { it.name.startsWith("kept-payload-") }
        assertEquals(1, fragments.size)
        kept = fragments.single()
        assertEquals(0L, kept.length())
        val intent = imageNamespaceIntent1026(fixture.context.noBackupFilesDir, receipt)
        assertEquals(fixture.record, intent.source)
        assertEquals(intent.derived, fixture.current1026())
    }

    @After fun releaseKept1029() {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        if (::fixture.isInitialized) {
            var cleaned = false
            ui.waitUntil(10_000) {
                ImagePublicationLane1008.run(fixture.journal) {
                    ImageHistoryLane1022.run {
                        synchronized(ImageJournal1007.lock1007) { fixture.close(); cleaned = true }
                        ImageReclaimed1010
                    }
                }
                cleaned
            }
        }
    }

    private fun click1029(text: String) {
        ui.waitUntil(10_000) {
            val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()
            val host = (node?.root as? ViewRootForTest)?.view
            host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
        }
        val node = ui.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    @Test fun normalHistoryReviewsAndExplicitlyDiscardsOnlyTheInterruptedPrivateCopy1029() {
        val source = fixture.files1026()
        val before = fixture.files1026(fixture.root)
        val current = fixture.journal.read()
        val public = fixture.store.bytes.mapValues { it.value.toList() }
        val rows = fixture.store.rows.toMap()
        val input = ImageInput1006("Fragment1029", "", "", fixture.scene.look,
            LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        click1029(real.getString(R.string.image1014_history))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(receipt.name).fetchSemanticsNodes().isNotEmpty() }
        val label = "Review interrupted copies"
        assertTrue("1029 archived recovery must offer explicit interrupted-copy review",
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty())
        assertEquals(before, fixture.files1026(fixture.root))
        click1029(label)
        click1029("Discard interrupted copy")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(
            "Interrupted private copy removed. Recovery files and shared files are kept.")
            .fetchSemanticsNodes().isNotEmpty() }
        assertFalse(kept.exists())
        assertEquals(before - kept.relativeTo(fixture.root).path, fixture.files1026(fixture.root))
        assertEquals(source, fixture.files1026())
        assertEquals(current, fixture.journal.read())
        assertEquals(public, fixture.store.bytes.mapValues { it.value.toList() })
        assertEquals(rows, fixture.store.rows)
        assertTrue(fixture.store.removed1011.isEmpty())
    }
}
