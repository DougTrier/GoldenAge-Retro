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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageRecoveryUi1021Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var scene: ImageScene1008
    private lateinit var record: ImageJournalRecord1007
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")
    private val journal get() = ImageJournal1007(scene.context)

    @Before fun ownRecovery1021() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-recovery-ui1021-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImageScene1008()
        val prepared = scene.ready()
        record = imageRecord1008(prepared)
        assertTrue(journal.create(record))
        ImageFrozen1008(scene.context, record.plan).promote(prepared)
    }

    @After fun releaseRecovery1021() {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        if (::scene.isInitialized) {
            var cleaned = false
            ui.waitUntil(10_000) {
                ImagePublicationLane1008.run(journal) {
                    synchronized(ImageJournal1007.lock1007) { scene.close(); cleaned = true }
                    ImageReclaimed1010
                }
                cleaned
            }
        }
    }

    private fun mount1021() {
        val input = ImageInput1006("Recovery1021", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) {
                ImageShare1014(ThemeResolver.bundled().resolve(emptyMap()).theme, input)
            }
        } }
        press1021(R.string.image1014_history)
        visible1021(R.string.image1014_blocked)
        for (id in listOf(R.string.image1014_continue, R.string.image1014_remove, R.string.image1014_saved)) {
            assertTrue(ui.onAllNodesWithText(real.getString(id)).fetchSemanticsNodes().isEmpty())
        }
    }

    private fun visible1021(id: Int) {
        val text = real.getString(id)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        val node = ui.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed()
    }

    private fun press1021(id: Int) {
        visible1021(id)
        val text = real.getString(id)
        ui.waitUntil(10_000) {
            val node = ui.onNodeWithText(text).fetchSemanticsNode()
            val host = (node.root as? ViewRootForTest)?.view
            host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
        }
        ui.onNodeWithText(text).performClick()
    }

    private fun files1021(directory: File) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }

    @Test fun explicitRecoveryKeepsOriginalsAndDoesNotPublish1021() {
        val base = File(root, "active.json").readBytes()
        val newer = record.copy(phase = ImageJournalPhase1007.Staged)
        val pending = ImageJournalCodec1007.encode(newer)
        File(root, "active.json.new").writeBytes(pending)
        val before = files1021(root)
        mount1021()
        assertEquals(before, files1021(root))
        assertEquals(ImageJournalBlocked1007, journal.read())
        press1021(R.string.image1014_recover)
        visible1021(R.string.image1014_pending)
        assertEquals(ImageJournalLoaded1007(newer), journal.read())
        assertEquals(before.filterKeys { it.startsWith("snapshot-") },
            files1021(root).filterKeys { it.startsWith("snapshot-") })
        val archive = File(root, checkNotNull(ImageMaintenance1009(scene.context).archives()).names.single())
        assertArrayEquals(base, File(archive, "active.json").readBytes())
        assertArrayEquals(pending, File(archive, "active.json.new").readBytes())
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved)).fetchSemanticsNodes().isEmpty())
        visible1021(R.string.image1014_continue)
        press1021(R.string.image1014_back)
    }

    @Test fun explicitResumeKeepsAlreadyInstalledPrivateStatus1021() {
        val token = checkNotNull(ImageMaintenance1009(scene.context).inspect()).token
        val protocol = ImageRecovery1009(scene.context.noBackupFilesDir) {
            if (it == "installed") throw IOException("CUT1021")
        }
        try { protocol.recover(token); error("1021 cut not reached") }
        catch (expected: IOException) { assertEquals("CUT1021", expected.message) }
        val before = files1021(root)
        val installed = File(root, "active.json").let { it.lastModified() to it.readBytes().toList() }
        mount1021()
        assertEquals(before, files1021(root))
        assertEquals(ImageJournalBlocked1007, journal.read())
        press1021(R.string.image1014_resume_recovery)
        visible1021(R.string.image1014_pending)
        assertEquals(ImageJournalLoaded1007(record), journal.read())
        assertEquals(before.filterKeys { it.startsWith("snapshot-") },
            files1021(root).filterKeys { it.startsWith("snapshot-") })
        assertEquals(installed, File(root, "active.json").let { it.lastModified() to it.readBytes().toList() })
        assertEquals(1, checkNotNull(ImageMaintenance1009(scene.context).archives()).names.size)
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun explicitPreservationKeepsDamagedReadyAndWholeNamespaceOpaque1021() {
        val marker = File(root, "active.json.recovery").apply { check(mkdir()) }
        File(marker, "ready").writeText("UNKNOWN1021")
        File(root, "unknown1021").writeText("KEEP1021")
        val before = files1021(root)
        mount1021()
        assertEquals(before, files1021(root))
        assertEquals(ImageJournalBlocked1007, journal.read())
        press1021(R.string.image1014_preserve)
        visible1021(R.string.image1014_preserved)
        assertEquals(ImageJournalMissing1007, journal.read())
        val archives = checkNotNull(ImageMaintenance1009(scene.context).archives())
        assertTrue(archives.names.isEmpty())
        assertEquals(before, files1021(File(scene.context.noBackupFilesDir, archives.namespaces.single())))
        visible1021(R.string.image1016_namespace)
        visible1021(R.string.image1016_unverified)
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1018_clean)).fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved)).fetchSemanticsNodes().isEmpty())
    }
}
