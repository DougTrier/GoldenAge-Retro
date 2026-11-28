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

@RunWith(AndroidJUnit4::class)
class ImageFullHistory1022Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private var customControl: ImageControl1014? = null
    private lateinit var store: ImageStoreFault1008
    private lateinit var record: ImageJournalRecord1007
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val target = "active.json.preserved-ffffffff-ffff-ffff-ffff-ffffffffffff"

    @Before fun ownHistory1022() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-full-history1022-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        record = (ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImageSaved1008).record
        assertEquals(ImageRetired1009, ImageMaintenance1009(scene.context).retire(record))
        val old = checkNotNull(ImageMaintenance1009(scene.context).archives()).names.single()
        assertFalse(File(root, target).exists())
        assertTrue(File(root, old).renameTo(File(root, target)))
        repeat(128) { index ->
            val name = "active.json.preserved-00000000-0000-0000-0000-" + (index + 1).toString().padStart(12, '0')
            File(root, name).apply { check(mkdir()); File(this, "note").writeText("KEEP1022") }
        }
    }

    @After fun releaseHistory1022() {
        ui.activityRule.scenario.onActivity { it.setContent {}; customControl?.close() }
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

    private fun focused1022(text: String): Boolean {
        val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()
        val host = (node?.root as? ViewRootForTest)?.view
        return host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
    }

    private fun click1022(text: String) {
        ui.waitUntil(10_000) { focused1022(text) }
        val node = ui.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    private fun mount1022() {
        val input = ImageInput1006("History1022", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        click1022(real.getString(R.string.image1014_history))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(real.getString(R.string.image1014_empty))
            .fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun fullBrowserReachesBeyondInitialCapAndPreservesEveryEarlierGroup1022() {
        val preserved = root.listFiles()!!.filter { it.name.startsWith("active.json.preserved-") }
            .associate { it.name to files1022(it) }
        val public = store.bytes.mapValues { it.value.toList() }
        val snapshot = File(root, "snapshot-" + record.plan.snapshot)
        mount1022()
        assertTrue("1022 full history must remain reachable beyond the initial cap",
            ui.onAllNodesWithText("Browse all private history").fetchSemanticsNodes().isNotEmpty())
        click1022("Browse all private history")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Later history records").fetchSemanticsNodes().isNotEmpty() }
        click1022("Later history records")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty() }
        click1022("Earlier history records")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isEmpty() }
        click1022("Later history records")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty() }
        click1022("Clean verified temporary copy")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(
            "Verified temporary copy removed. Shared files and history are kept.").fetchSemanticsNodes().isNotEmpty() }
        assertFalse(snapshot.exists())
        for ((name, before) in preserved) assertEquals(before, files1022(File(root, name)))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertTrue(store.removed1011.isEmpty())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }

    @Test fun failedRefreshKeepsThePreviousRecordAndExplicitRetryRestoresItsActions1022() {
        val service = ImageService1014(scene.context, store)
        val first = ImageHistoryScan1022(scene.context).read(ImageArchiveRequest1022())
        val last = ImageHistoryScan1022(scene.context).read(
            ImageArchiveRequest1022(after = checkNotNull(first.window).last))
        val prior = service.inspect(catalog = last)
        assertTrue(checkNotNull(prior.archiveDetails).entries.single().reclaimable)
        val input = ImageInput1006("Retry1022", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        val failed = service.inspectWork1022(ImageWork1013(ImageTicket1013(input), ImageOperation1013.Refresh,
            snapshot = prior)) { throw IOException("CUT1022") }
        val before = files1022(root)
        val control = ImageControl1014(scene.context).also { customControl = it }
        ui.activityRule.scenario.onActivity { activity ->
            val ticket = checkNotNull(control.owner.open(input, inspectOnly = true))
            assertFalse(control.owner.inspected(ticket, failed))
            activity.setContent { ImageDialog1014(ThemeResolver.bundled().resolve(emptyMap()).theme, control) }
        }
        val error = real.getString(R.string.image1022_failed)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(ui.onAllNodesWithText("Clean verified temporary copy").fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText("Earlier history records").fetchSemanticsNodes().isEmpty())
        assertEquals(before, files1022(root))
        click1022(real.getString(R.string.image1014_refresh))
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Clean verified temporary copy")
            .fetchSemanticsNodes().isNotEmpty() }
        assertTrue(ui.onAllNodesWithText(error).fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty())
        assertEquals(before, files1022(root))
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved)).fetchSemanticsNodes().isEmpty())
        assertTrue(store.removed1011.isEmpty())
    }

    private fun files1022(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }
}
