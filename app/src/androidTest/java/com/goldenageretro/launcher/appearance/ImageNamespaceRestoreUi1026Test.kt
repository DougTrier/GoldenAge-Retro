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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageNamespaceRestoreUi1026Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageStoreFault1008
    private lateinit var record: ImageJournalRecord1007
    private lateinit var archive: File
    private lateinit var other: ImageJournalRecord1007
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")

    @Before fun ownPartial1026() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-namespace-restore1026-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        store = ImageStoreFault1008().apply { failImagePublication = true }
        assertFalse(ImagePublisher1008(scene.context, store).confirm(scene.ready()) is ImageSaved1008)
        record = (ImageJournal1007(scene.context).read() as ImageJournalLoaded1007).record
        assertEquals(ImageJournalPhase1007.CreditsPublished, record.phase)
        other = imageRecord1008(scene.ready())
        File(root, "active.json.bak").writeBytes(ImageJournalCodec1007.encode(other))
        val marker = File(root, "active.json.recovery").apply { check(mkdir()) }
        File(marker, "ready").writeText("UNKNOWN1026")
        File(root, "unknown1026").writeText("KEEP1026")
        val before = files1026(root)
        val maintenance = ImageMaintenance1009(scene.context)
        assertEquals(ImageRecoveryPreserved1009,
            maintenance.preserveUnready(checkNotNull(maintenance.inspect()).token))
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        archive = File(scene.context.noBackupFilesDir, checkNotNull(maintenance.archives()).namespaces.single())
        assertEquals(before, files1026(archive))
    }

    @After fun releasePartial1026() {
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

    private fun click1026(text: String) {
        ui.waitUntil(10_000) {
            val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()
            val host = (node?.root as? ViewRootForTest)?.view
            host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
        }
        val node = ui.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }

    @Test fun chosenCurrentNamespaceStatusRestoresCopiedSnapshotWithoutPublishing1026() {
        val archiveBefore = files1026(archive)
        val publicBefore = store.bytes.mapValues { it.value.toList() }
        val rowsBefore = store.rows.toMap()
        val publishedBefore = store.published.toList()
        val input = ImageInput1006("Review1026", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        click1026(real.getString(R.string.image1014_history))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(archive.name).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(archiveBefore, files1026(archive))
        assertTrue("1026 preserved namespace needs explicit read-only status review",
            ui.onAllNodesWithText("Review preserved export group").fetchSemanticsNodes().isNotEmpty())
        click1026("Review preserved export group")
        for (known in listOf(record, other)) {
            val name = real.getString(R.string.image1015_image_file, known.plan.image.name)
            ui.waitUntil(10_000) { ui.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
        }
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        assertTrue("1026 reviewed namespace record needs explicit restore action",
            ui.onAllNodesWithText("Restore current status").fetchSemanticsNodes().isNotEmpty())
        click1026("Restore current status")
        ui.waitUntil(10_000) { ui.onAllNodesWithText(
            "Saved export status restored. Choose Continue separately to check or finish publication.")
            .fetchSemanticsNodes().isNotEmpty() }
        val restored = (ImageJournal1007(scene.context).read() as ImageJournalLoaded1007).record
        assertEquals(record.copy(plan = record.plan.copy(snapshot = restored.plan.snapshot)), restored)
        assertFalse(record.plan.snapshot == restored.plan.snapshot)
        val originalSnapshot = File(archive, "snapshot-" + record.plan.snapshot)
        val copiedSnapshot = File(root, "snapshot-" + restored.plan.snapshot)
        assertEquals(files1026(originalSnapshot).mapValues { it.value.second },
            files1026(copiedSnapshot).mapValues { it.value.second })
        assertEquals(archiveBefore, files1026(archive))
        assertEquals(publicBefore, store.bytes.mapValues { it.value.toList() })
        assertEquals(rowsBefore, store.rows)
        assertEquals(publishedBefore, store.published)
        assertTrue(store.removed1011.isEmpty())
        for (id in listOf(R.string.image1014_saved)) {
            assertTrue(ui.onAllNodesWithText(real.getString(id)).fetchSemanticsNodes().isEmpty())
        }
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_continue))
            .fetchSemanticsNodes().isNotEmpty())
    }

    private fun files1026(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }
}
