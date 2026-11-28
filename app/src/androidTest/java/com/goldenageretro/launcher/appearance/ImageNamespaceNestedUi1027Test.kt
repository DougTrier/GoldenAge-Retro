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
class ImageNamespaceNestedUi1027Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var record: ImageJournalRecord1007
    private lateinit var archive: File
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val target = "active.json.preserved-ffffffff-ffff-ffff-ffff-ffffffffffff"

    @Before fun ownNested1027() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-namespace-nested1027-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        store = ImageStoreFault1008()
        val maintenance = ImageMaintenance1009(scene.context)
        record = (ImagePublisher1008(scene.context, store).confirm(scene.ready()) as ImageSaved1008).record
        assertEquals(ImageRetired1009, maintenance.retire(record))
        val saved = checkNotNull(maintenance.archives()).names.single()
        assertTrue(File(root, saved).renameTo(File(root, target)))
        store.failImagePublication = true
        assertTrue(ImagePublisher1008(scene.context, store).confirm(scene.ready()) is ImagePending1008)
        assertEquals(ImageRecoveryPreserved1009,
            maintenance.preserveUnresolved(checkNotNull(maintenance.inspect()).token))
        val pending = checkNotNull(maintenance.archives()).names.single { it != target }
        val first = "active.json.preserved-00000000-0000-0000-0000-000000000000"
        assertTrue(File(root, pending).renameTo(File(root, first)))
        repeat(128) { index ->
            val name = "active.json.preserved-00000000-0000-0000-0000-" + (index + 1).toString().padStart(12, '0')
            File(root, name).apply { check(mkdir()); File(this, "note").writeText("KEEP1027") }
        }
        val prepared = scene.ready()
        val current = imageRecord1008(prepared)
        assertTrue(ImageJournal1007(scene.context).create(current))
        ImageFrozen1008(scene.context, current.plan).promote(prepared)
        val marker = File(root, "active.json.recovery").apply { check(mkdir()) }
        File(marker, "ready").writeText("UNKNOWN1027")
        val before = files1027(root)
        assertEquals(ImageRecoveryPreserved1009,
            maintenance.preserveUnready(checkNotNull(maintenance.inspect()).token))
        archive = File(scene.context.noBackupFilesDir, checkNotNull(maintenance.archives()).namespaces.single())
        assertEquals(before, files1027(archive))
    }

    @After fun releaseNested1027() {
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

    private fun click1027(text: String) {
        ui.waitUntil(10_000) {
            val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()
            val host = (node?.root as? ViewRootForTest)?.view
            host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
        }
        val node = ui.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    @Test fun nestedHistoryReachesLaterBatchAndRestoresItsOuterSnapshotWithoutPublishing1027() {
        val before = files1027(archive)
        val public = store.bytes.mapValues { it.value.toList() }
        val rows = store.rows.toMap()
        val input = ImageInput1006("Nested1027", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        click1027(real.getString(R.string.image1014_history))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(archive.name).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("1027 preserved namespace needs reachable nested receipt history",
            ui.onAllNodesWithText("Browse preserved history").fetchSemanticsNodes().isNotEmpty())
        click1027("Browse preserved history")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Later preserved history").fetchSemanticsNodes().isNotEmpty() }
        click1027("Later preserved history")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty() }
        val image = real.getString(R.string.image1015_image_file, record.plan.image.name)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(image).fetchSemanticsNodes().isNotEmpty() }
        click1027("Earlier preserved history")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isEmpty() }
        click1027("Later preserved history")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before, files1027(archive))
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        click1027("Restore current status")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(
            "Saved export status restored. Choose Continue separately to check or finish publication.")
            .fetchSemanticsNodes().isNotEmpty() }
        val restored = (ImageJournal1007(scene.context).read() as ImageJournalLoaded1007).record
        assertEquals(record.copy(plan = record.plan.copy(snapshot = restored.plan.snapshot)), restored)
        assertFalse(record.plan.snapshot == restored.plan.snapshot)
        assertEquals(before, files1027(archive))
        assertEquals(public, store.bytes.mapValues { it.value.toList() })
        assertEquals(rows, store.rows)
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved)).fetchSemanticsNodes().isEmpty())
    }

    private fun files1027(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }
}
