/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ComponentName
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Process
import android.system.Os
import android.view.WindowManager
import android.view.ContextThemeWrapper
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.AppActionsDialog
import com.goldenageretro.launcher.apps.AppActionsModal
import com.goldenageretro.launcher.apps.AppEntry
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

/** Full production dialog; only its private icon control is activated, with external launches refused. */
@RunWith(AndroidJUnit4::class)
class AppIconDialog1000Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var root: File
    private lateinit var proofFiles1000: File
    private val originals1000 = linkedMapOf<String, ByteArray?>()
    private var captured1000 = false
    private var blockerCreated1000 = false
    private var monitor1000: Instrumentation.ActivityMonitor? = null
    private val external = AtomicInteger()
    private val canary = byteArrayOf(10, 0, 0, 20, 26)
    private var scene1000 = "unmounted"

    @Before fun own1000() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        wait1000(context.getString(R.string.library))
        root = File(context.cacheDir, "app-icon-dialog1000-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwned1000()
        File(root, "canary").writeBytes(canary)
        proofFiles1000 = context.applicationContext.filesDir
        assertProof1000()
        for (name in PROOF_FILES1000) {
            val source1000 = File(proofFiles1000, name)
            assertPlain1000(source1000)
            originals1000[name] = source1000.takeIf { it.exists() }?.readBytes()
        }
        captured1000 = true
        val filter1000 = IntentFilter().apply {
            addAction(Intent.ACTION_DELETE); addAction(Intent.ACTION_VIEW)
            addDataScheme("package"); addDataScheme("market")
        }
        monitor1000 = instrumentation.addMonitor(filter1000,
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        Appearance.load(context)
        assertTrue(IconPacks.choose(context, "org.goldenage.unavailable1000"))
    }

    @After fun retire1000() {
        val ownsWindow1000 = ui.runOnIdle {
            WindowInspector.getGlobalWindowViews().any { view ->
                val params = view.layoutParams
                params is WindowManager.LayoutParams && params.type == WindowManager.LayoutParams.TYPE_APPLICATION &&
                    view.hasWindowFocus()
            }
        }
        if (ownsWindow1000 && ui.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()) {
            capture1000("$scene1000-terminal")
        }
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        try {
            if (::root.isInitialized) {
                assertOwned1000()
                assertArrayEquals(canary, File(root, "canary").readBytes())
                check(root.deleteRecursively())
            }
        } finally {
            val hits1000 = monitor1000?.hits ?: 0
            monitor1000?.let { instrumentation.removeMonitor(it) }
            restoreProof1000()
            Appearance.load(context)
            assertEquals(0, external.get())
            assertEquals(0, hits1000)
        }
    }

    @Test fun actualDialogFailureRetryAndCloseAtStandardText1000() = exercise1000(1f, "standard")

    @Test fun actualDialogFailureRetryAndCloseAtEnlargedText1000() = exercise1000(2f, "enlarged")

    private fun exercise1000(font: Float, label: String) {
        scene1000 = label
        val component = ComponentName(context.packageName, MainActivity::class.java.name)
        val modal = ui.runOnIdle {
            AppActionsModal(AppEntry("Owned app1000", component, Process.myUserHandle()), Any())
        }
        val shown = mutableStateOf(true)
        val before = File(proofFiles1000, "appearance.json").readBytes()
        val blocker = File(proofFiles1000, "icon-pack-own").apply { check(mkdir()) }
        blockerCreated1000 = true
        val marker = File(blocker, "canary1000").apply { writeText("retained1000") }
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity ->
            val window1000 = ContextThemeWrapper(activity, activity.theme)
            window1000.applyOverrideConfiguration(Configuration().apply { fontScale = font })
            activity.setContentView(ComposeView(window1000).apply {
                setContent {
                    if (shown.value) AppActionsDialog(theme, modal, null,
                        onOpen = { external.incrementAndGet() }, onInfo = { external.incrementAndGet() },
                        onClose = { modal.retire(); shown.value = false })
                }
            })
        }
        readyDialog1000()
        val actualFont1000 = layout1000("Owned app1000").layoutInput.density.fontScale
        File(context.cacheDir, "app-icon-dialog1000-font-$label.json").writeText(
            JSONObject().put("case", label).put("expected_font_scale", font)
                .put("actual_font_scale", actualFont1000).toString())
        assertEquals("Actual dialog text scale is a prerequisite", font, actualFont1000, 0.01f)
        if (font == 1f) assertTrue("Standard rendering cannot qualify enlarged text", actualFont1000 < 2f)
        val own = context.getString(R.string.app_icon_own)
        wait1000(own)
        inDialog1000(context.getString(R.string.view_close))
        inDialog1000(own, allowScroll1000 = true)
        ui.onNodeWithText(own).performClick()
        val failed = context.getString(R.string.app_icon_not_saved)
        wait1000(failed)
        val retry = context.getString(R.string.app_icon_retry, own)
        for (text in listOf(context.getString(R.string.view_close), retry, failed)) inDialog1000(text)
        assertArrayEquals(before, File(proofFiles1000, "appearance.json").readBytes())
        assertEquals("retained1000", marker.readText())
        assertTrue(IconPacks.ownIcons(context).isEmpty())
        capture1000("$label-failed")
        check(marker.delete()); check(blocker.delete())
        ui.onNodeWithText(retry).performClick()
        ui.waitUntil(READY_MS) { IconPacks.ownIcons(context) == setOf(component.flattenToString()) }
        wait1000(context.getString(R.string.app_icon_pack))
        inDialog1000(context.getString(R.string.app_icon_pack), allowScroll1000 = true)
        assertTrue(ui.onAllNodesWithText(failed).fetchSemanticsNodes().isEmpty())
        assertArrayEquals(before, File(proofFiles1000, "appearance.json").readBytes())
        capture1000("$label-kept")
        ui.onNodeWithText(context.getString(R.string.view_close)).performClick()
        ui.waitUntil(READY_MS) { ui.runOnIdle { !shown.value } }
        assertEquals(0, external.get())
        assertEquals(0, monitor1000?.hits ?: 0)
    }

    private fun inDialog1000(label: String, allowScroll1000: Boolean = false) {
        scrollInitial1000(label, allowScroll1000)
        val frame = ui.onNode(isDialog()).getUnclippedBoundsInRoot()
        val item = ui.onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
        val contained = item.top >= frame.top && item.bottom <= frame.bottom &&
            item.left >= frame.left && item.right <= frame.right
        val text1000 = layout1000(label)
        val node1000 = ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
        val fullNode1000 = kotlin.math.abs(node1000.size.width - node1000.boundsInRoot.width) <= 0.5f &&
            kotlin.math.abs(node1000.size.height - node1000.boundsInRoot.height) <= 0.5f
        val fullText1000 = text1000.lineCount > 0 &&
            text1000.getLineEnd(text1000.lineCount - 1, visibleEnd = true) == label.length &&
            (0..(text1000.lineCount - 1)).none { text1000.isLineEllipsized(it) }
        val fullGlyphs1000 = label.indices.all { index1000 ->
            val glyph1000 = text1000.getBoundingBox(index1000)
            glyph1000.left >= -0.5f && glyph1000.top >= -0.5f &&
                glyph1000.right <= node1000.size.width + 0.5f && glyph1000.bottom <= node1000.size.height + 0.5f
        }
        val complete1000 = contained && fullNode1000 && fullText1000 && fullGlyphs1000
        if (!complete1000) capture1000("$scene1000-bounds-failure")
        val nodeSize1000 = node1000.size
        val layoutSize1000 = text1000.size
        assertTrue("Whole dialog control/text must fit $label: item=$item frame=$frame " +
            "node=$nodeSize1000 layout=$layoutSize1000 fullNode=$fullNode1000 " +
            "fullText=$fullText1000 fullGlyphs=$fullGlyphs1000", complete1000)
    }

    private fun scrollInitial1000(label: String, allowed: Boolean) {
        if (allowed && ui.onAllNodes(hasText(label) and hasAnyAncestor(hasScrollAction()))
                .fetchSemanticsNodes().isNotEmpty()) ui.onNodeWithText(label).performScrollTo()
    }

    private fun layout1000(label1000: String): TextLayoutResult {
        val layouts1000 = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label1000, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts1000) }
        assertEquals(1, layouts1000.size)
        return layouts1000.single()
    }

    private fun readyDialog1000() {
        ui.waitUntil(READY_MS) { ui.runOnIdle {
            WindowInspector.getGlobalWindowViews().any { view ->
                val params = view.layoutParams
                params is WindowManager.LayoutParams && params.type == WindowManager.LayoutParams.TYPE_APPLICATION &&
                    view.hasWindowFocus()
            }
        } }
    }

    private fun wait1000(label: String) {
        ui.waitUntil(STARTUP_MS) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture1000(label: String) {
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(context.cacheDir, "app-icon-dialog1000-$label.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    private fun assertOwned1000() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }

    private fun assertProof1000() {
        assertEquals("com.goldenageretro.launcher.proof", context.applicationContext.packageName)
        assertEquals(context.applicationContext.filesDir.canonicalFile, proofFiles1000.canonicalFile)
        assertTrue(Files.isDirectory(proofFiles1000.toPath(), NOFOLLOW_LINKS))
        assertEquals(Process.myUid(), Os.lstat(proofFiles1000.path).st_uid)
    }

    private fun assertPlain1000(file1000: File) {
        assertTrue(Files.notExists(file1000.toPath(), NOFOLLOW_LINKS) ||
            (Files.isRegularFile(file1000.toPath(), NOFOLLOW_LINKS) && Os.lstat(file1000.path).st_nlink == 1L))
    }

    private fun restoreProof1000() {
        if (!captured1000) return
        assertProof1000()
        val blocker1000 = File(proofFiles1000, "icon-pack-own")
        if (blockerCreated1000 && Files.isDirectory(blocker1000.toPath(), NOFOLLOW_LINKS)) {
            val marker1000 = File(blocker1000, "canary1000")
            if (marker1000.exists()) {
                assertEquals("retained1000", marker1000.readText())
                check(marker1000.delete())
            }
            assertTrue(checkNotNull(blocker1000.list()).isEmpty())
            check(blocker1000.delete())
        }
        for ((name1000, bytes1000) in originals1000) {
            val target1000 = File(proofFiles1000, name1000)
            assertPlain1000(target1000)
            if (bytes1000 == null) check(!target1000.exists() || target1000.delete())
            else target1000.writeBytes(bytes1000)
        }
        for ((name1000, bytes1000) in originals1000) {
            val target1000 = File(proofFiles1000, name1000)
            if (bytes1000 == null) assertTrue(Files.notExists(target1000.toPath(), NOFOLLOW_LINKS))
            else assertArrayEquals(bytes1000, target1000.readBytes())
        }
    }

    private companion object {
        const val STARTUP_MS = 20_000L
        const val READY_MS = 10_000L
        val PROOF_FILES1000 = listOf("appearance.json", "appearance.json.bak", "appearance.json.new",
            "icon-pack", "icon-pack.bak", "icon-pack.new", "icon-pack-own", "icon-pack-own.bak", "icon-pack-own.new")
    }
}
