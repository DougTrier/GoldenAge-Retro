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
class ImageNamespaceCleanupUi1028Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var record: ImageJournalRecord1007
    private lateinit var archive: File
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private lateinit var receiptName: String
    private val snapshot get() = File(archive, "snapshot-" + record.plan.snapshot)

    @Before fun ownNested1028() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-namespace-cleanup1028-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        val maintenance = ImageMaintenance1009(scene.context)
        record = (ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImageSaved1008).record
        assertEquals(ImageRetired1009, maintenance.retire(record))
        receiptName = checkNotNull(maintenance.archives()).names.single()
        val prepared = scene.ready()
        val current = imageRecord1008(prepared)
        assertTrue(ImageJournal1007(scene.context).create(current))
        ImageFrozen1008(scene.context, current.plan).promote(prepared)
        val marker = File(root, "active.json.recovery").apply { check(mkdir()) }
        File(marker, "ready").writeText("UNKNOWN1028")
        val before = files1028(root)
        assertEquals(ImageRecoveryPreserved1009,
            maintenance.preserveUnready(checkNotNull(maintenance.inspect()).token))
        archive = File(scene.context.noBackupFilesDir, checkNotNull(maintenance.archives()).namespaces.single())
        assertEquals(before, files1028(archive))
        assertTrue(snapshot.isDirectory)
    }

    @After fun releaseNested1028() {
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

    private fun click1028(text: String) {
        ui.waitUntil(10_000) {
            val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()
            val host = (node?.root as? ViewRootForTest)?.view
            host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
        }
        val node = ui.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    @Test fun explicitNestedReceiptCleanupReclaimsOnlyItsVerifiedOriginalSnapshot1028() {
        val before = files1028(archive)
        val public = store.bytes.mapValues { it.value.toList() }
        val rows = store.rows.toMap()
        val input = ImageInput1006("Nested1028", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        click1028(real.getString(R.string.image1014_history))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(archive.name).fetchSemanticsNodes().isNotEmpty() }
        click1028("Browse preserved history")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(receiptName).fetchSemanticsNodes().isNotEmpty() }
        val image = real.getString(R.string.image1015_image_file, record.plan.image.name)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(image).fetchSemanticsNodes().isNotEmpty() }
        val label = "Clean verified temporary copy"
        assertTrue("1028 nested completed receipt must offer verified original snapshot cleanup",
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty())
        assertEquals(before, files1028(archive))
        click1028(label)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(
            "Verified temporary copy removed. Shared files and history are kept.")
            .fetchSemanticsNodes().isNotEmpty() }
        assertFalse(snapshot.exists())
        val removedPrefix = "snapshot-" + record.plan.snapshot + File.separator
        assertEquals(before.filterKeys { !it.startsWith(removedPrefix) }, files1028(archive))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertEquals(rows, store.rows)
        assertTrue(store.removed1011.isEmpty())
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
    }

    private fun files1028(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }
}
