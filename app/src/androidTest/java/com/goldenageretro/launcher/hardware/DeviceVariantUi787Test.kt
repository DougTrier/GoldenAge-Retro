/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hardware

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ProfileVariant
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual compiled picker and controls; only its data and I/O scheduling are controlled. */
@RunWith(AndroidJUnit4::class)
class DeviceVariantUi787Test {
    @get:Rule val ui = createComposeRule()
    private val app787 get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme787 = ThemeResolver.bundled().resolve(emptyMap()).theme
    private lateinit var root787: File
    private lateinit var file787: File
    private lateinit var store787: DeviceVariantChoice
    private val lane787 = HeldIo787()
    private var shown787 by mutableStateOf(true)
    private var content787 = false
    private val variants787 = listOf(ProfileVariant("center787", "Center787"),
        ProfileVariant("left787", "Left787"), ProfileVariant("right787", "Right787"))

    private class HeldIo787 : CoroutineDispatcher() {
        val tasks787 = ConcurrentLinkedDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks787.addLast(block) }
    }

    @Before fun admitUi787() {
        assumeTrue("explicit variant UI operator787",
            InstrumentationRegistry.getArguments().getString("variant787-mode") == "operator")
        assertEquals("com.goldenageretro.launcher.proof", app787.packageName)
        root787 = File(app787.noBackupFilesDir, "variant-ui787-" + UUID.randomUUID())
        assertTrue(root787.mkdir())
        file787 = File(root787, "choice.json")
        store787 = DeviceVariantChoice(file787)
        assertTrue(store787.write("ui787", "center787"))
    }

    @After fun removeUi787() {
        if (!::root787.isInitialized) return
        if (content787) {
            ui.runOnIdle { shown787 = false }
            drain787()
        }
        assertTrue(lane787.tasks787.isEmpty())
        assertEquals(app787.noBackupFilesDir.canonicalFile, root787.parentFile?.canonicalFile)
        Files.walk(root787.toPath()).use { paths787 ->
            paths787.sorted(Comparator.reverseOrder()).forEach { entry787 ->
                assertTrue(entry787.toAbsolutePath().normalize().startsWith(root787.toPath().toAbsolutePath().normalize()))
                Files.delete(entry787)
            }
        }
    }

    private fun show787(other787: DeviceVariantChoice? = null) {
        content787 = true
        ui.setContent {
            Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                if (shown787) {
                    Column(Modifier.testTag("first787")) {
                        DeviceVariantChoices(theme787, "ui787", variants787, store787, lane787)
                    }
                    if (other787 != null) Column(Modifier.testTag("second787")) {
                        DeviceVariantChoices(theme787, "ui787", variants787, other787, lane787)
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    private fun node787(label787: String, section787: String = "first787") =
        ui.onNode(hasText(label787) and hasAnyAncestor(hasTestTag(section787)))

    private fun click787(label787: String, section787: String = "first787") {
        node787(label787, section787).performScrollTo().assertIsDisplayed().performClick()
        ui.waitForIdle()
    }

    private fun has787(label787: String, section787: String = "first787"): Boolean =
        ui.onAllNodes(hasText(label787) and hasAnyAncestor(hasTestTag(section787)))
            .fetchSemanticsNodes().isNotEmpty()

    private fun version787(label787: String) = app787.getString(R.string.device502_variant_is, label787)

    private fun next787() {
        ui.waitForIdle()
        val work787 = checkNotNull(lane787.tasks787.pollLast()) { "fixture787 no queued I/O" }
        work787.run()
        ui.waitForIdle()
    }

    private fun drain787() {
        repeat(32) {
            ui.waitForIdle()
            val work787 = lane787.tasks787.pollLast() ?: return
            work787.run()
        }
        error("fixture787 I/O did not quiesce")
    }

    private fun untilFailure787() {
        repeat(16) {
            if (has787(app787.getString(R.string.device502_not_saved))) return
            next787()
        }
        error("fixture787 failure presentation not observed")
    }

    @Test fun newerSelectionSurvivesReorderedIo() {
        show787()
        drain787()
        click787("Left787")
        click787("Right787")
        drain787()
        assertEquals("variant787 latest disk choice", "right787", store787.read("ui787"))
        assertTrue("variant787 latest displayed choice", has787(version787("Right787")))
    }

    @Test fun newerFailureCannotReviveOlderQueuedChoice() {
        show787()
        drain787()
        click787("Left787")
        click787("Right787")
        Os.chmod(file787.path, 0)
        try { untilFailure787() } finally { Os.chmod(file787.path, 384) }
        drain787()
        assertEquals("variant787 failure does not revive old choice", "center787", store787.read("ui787"))
        assertTrue("variant787 failed desired remains visible", has787(version787("Right787")))
        assertTrue(has787(app787.getString(R.string.device502_not_saved)))
    }

    @Test fun acceptedSelectionSurvivesConsumerRemoval() {
        show787()
        drain787()
        click787("Right787")
        ui.runOnIdle { shown787 = false }
        ui.waitForIdle()
        drain787()
        assertEquals("variant787 accepted choice survives removal", "right787", store787.read("ui787"))
    }

    @Test fun lateInitialReadCannotReplaceFailedDesired() {
        show787()
        click787("Right787")
        Os.chmod(file787.path, 0)
        try { untilFailure787() } finally { Os.chmod(file787.path, 384) }
        drain787()
        assertEquals("center787", store787.read("ui787"))
        assertTrue("variant787 initial read cannot replace failed desired", has787(version787("Right787")))
        assertTrue(has787(app787.getString(R.string.device502_not_saved)))
    }

    @Test fun pendingDesiredIsTruthfulAndReadable() {
        show787()
        drain787()
        click787("Right787")
        assertTrue("variant787 pending desired is visible", has787(version787("Right787")))
        val layouts787 = mutableListOf<TextLayoutResult>()
        node787(app787.getString(R.string.device787_saving)).performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts787) }
        assertEquals(1, layouts787.size)
        val layout787 = layouts787.single()
        assertFalse("variant787 pending layout " + listOf(layout787.size, layout787.lineCount,
            layout787.didOverflowWidth, layout787.didOverflowHeight, layout787.layoutInput.constraints,
            layout787.layoutInput.style.fontSize, layout787.layoutInput.density.fontScale,
            layout787.layoutInput.maxLines, layout787.getLineBottom(0)).toString(), layout787.hasVisualOverflow)
        assertEquals("pending has not claimed a different durable choice", "center787", store787.read("ui787"))
        drain787()
        assertEquals("right787", store787.read("ui787"))
        assertFalse(has787(app787.getString(R.string.device787_saving)))
    }

    @Test fun twoConsumersConvergeOnNewestApplicationChoice() {
        val wrapped787 = object : ContextWrapper(app787) {
            override fun getFilesDir(): File = root787
            override fun getApplicationContext(): Context = this
        }
        file787 = File(root787, "hardware/device-variant.json")
        store787 = DeviceVariantChoice.open(wrapped787)
        assertTrue(store787.write("ui787", "center787"))
        val other787 = DeviceVariantChoice.open(wrapped787)
        show787(other787)
        drain787()
        click787("Left787")
        click787("Right787", "second787")
        drain787()
        assertEquals("variant787 shared latest disk choice", "right787", store787.read("ui787"))
        assertTrue(has787(version787("Right787")))
        assertTrue("variant787 both consumers share newest choice", has787(version787("Right787"), "second787"))
    }
}
