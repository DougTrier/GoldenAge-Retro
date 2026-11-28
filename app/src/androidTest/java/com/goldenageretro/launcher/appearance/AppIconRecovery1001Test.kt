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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

/** Actual recovered-choice dialog with measured text and preserved private proof settings. */
@RunWith(AndroidJUnit4::class)
class AppIconRecovery1001Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var root: File
    private lateinit var proofFiles1001: File
    private val originals1001 = linkedMapOf<String, ByteArray?>()
    private var captured1001 = false
    private var monitor1001: Instrumentation.ActivityMonitor? = null
    private val external = AtomicInteger()
    private val canary = byteArrayOf(10, 0, 0, 20, 26)
    private var scene1001 = "unmounted"
    private val component1001 get() = ComponentName(context.packageName, MainActivity::class.java.name)
    private val other1001 get() = ComponentName(context.packageName, "UnrelatedRecovery1001")
    private val journal1001 get() = IconIntentFiles1001(proofFiles1001, component1001.flattenToString())

    @Before fun own1001() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        wait1001(context.getString(R.string.library))
        root = File(context.cacheDir, "app-icon-recovery1001-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwned1001()
        File(root, "canary").writeBytes(canary)
        proofFiles1001 = context.applicationContext.filesDir
        assertProof1001()
        for (name in PROOF_FILES1001 + listOf("", ".bak", ".new").map { journal1001.name + it }) {
            val source1001 = File(proofFiles1001, name)
            assertPlain1001(source1001)
            originals1001[name] = source1001.takeIf { it.exists() }?.readBytes()
        }
        captured1001 = true
        val filter1001 = IntentFilter().apply {
            addAction(Intent.ACTION_DELETE); addAction(Intent.ACTION_VIEW)
            addDataScheme("package"); addDataScheme("market")
        }
        monitor1001 = instrumentation.addMonitor(filter1001,
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        Appearance.load(context)
        assertTrue(IconPacks.choose(context, "org.goldenage.unavailable1001"))
    }

    @After fun retire1001() {
        val ownsWindow1001 = ui.runOnIdle {
            WindowInspector.getGlobalWindowViews().any { view ->
                val params = view.layoutParams
                params is WindowManager.LayoutParams && params.type == WindowManager.LayoutParams.TYPE_APPLICATION &&
                    view.hasWindowFocus()
            }
        }
        if (ownsWindow1001 && ui.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()) {
            capture1001("$scene1001-terminal")
        }
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        try {
            if (::root.isInitialized) {
                assertOwned1001()
                assertArrayEquals(canary, File(root, "canary").readBytes())
                check(root.deleteRecursively())
            }
        } finally {
            val hits1001 = monitor1001?.hits ?: 0
            monitor1001?.let { instrumentation.removeMonitor(it) }
            restoreProof1001()
            Appearance.load(context)
            assertEquals(0, external.get())
            assertEquals(0, hits1001)
        }
    }

    @Test fun recoveredConfirmationFitsActualStandardDialog1001() = exercise1001(1f, "confirm-standard", true)

    @Test fun recoveredConfirmationFitsActualEnlargedDialog1001() = exercise1001(2f, "confirm-enlarged", true)

    @Test fun recoveredDiscardFitsActualStandardDialog1001() = exercise1001(1f, "discard-standard", false)

    @Test fun recoveredDiscardFitsActualEnlargedDialog1001() = exercise1001(2f, "discard-enlarged", false)

    private fun exercise1001(font: Float, label: String, confirm: Boolean) {
        scene1001 = label
        val appearance = File(proofFiles1001, "appearance.json").readBytes()
        val saved = seed1001()
        val draft = File(proofFiles1001, journal1001.name).readBytes()
        val shown = mount1001(font, label)
        val value = context.getString(R.string.app_icon_value_own1001)
        val confirmation = context.getString(R.string.app_icon_confirm_recovered1001, value)
        wait1001(confirmation)
        review1001(label, confirmation)
        assertArrayEquals(saved, File(proofFiles1001, "icon-pack-own").readBytes())
        assertArrayEquals(draft, File(proofFiles1001, journal1001.name).readBytes())
        val action = if (confirm) confirmation else context.getString(R.string.app_icon_keep_current1001)
        inDialog1001(action, allowScroll1001 = true)
        capture1001("$label-action")
        ui.onNodeWithText(action).performClick()
        ui.waitUntil(READY_MS) { journal1001.read() == null }
        val expected = if (confirm) setOf(other1001.flattenToString(), component1001.flattenToString())
            else setOf(other1001.flattenToString())
        assertEquals(expected, IconPacks.ownIcons(context))
        if (!confirm) assertArrayEquals(saved, File(proofFiles1001, "icon-pack-own").readBytes())
        val result = context.getString(if (confirm) R.string.app_icon_pack else R.string.app_icon_own)
        wait1001(result)
        inDialog1001(result, allowScroll1001 = true)
        assertTrue(ui.onAllNodesWithText(context.getString(R.string.app_icon_recovered1001))
            .fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText(context.getString(R.string.app_icon_not_saved))
            .fetchSemanticsNodes().isEmpty())
        assertArrayEquals(appearance, File(proofFiles1001, "appearance.json").readBytes())
        assertNull(journal1001.read())
        capture1001("$label-done")
        inDialog1001(context.getString(R.string.view_close))
        ui.onNodeWithText(context.getString(R.string.view_close)).performClick()
        ui.waitUntil(READY_MS) { ui.runOnIdle { !shown.value } }
        assertEquals(0, external.get())
        assertEquals(0, monitor1001?.hits ?: 0)
    }

    private fun seed1001(): ByteArray {
        assertTrue(IconPacks.ownIcons(context).isEmpty())
        assertTrue(IconPacks.keepOwn(context, other1001, true))
        val saved = File(proofFiles1001, "icon-pack-own").readBytes()
        val store = IconOwnStorage1001(proofFiles1001, component1001)
        val before = store.snapshot1001(context)
        assertEquals(false, before.saved)
        val blocker = File(proofFiles1001, "icon-pack-own.new").apply { check(mkdir()) }
        val marker = File(blocker, "canary1001").apply { writeBytes(canary) }
        val refused = try { store.attempt1001(context, true, before.stamp, { true }) }
        finally {
            assertArrayEquals(canary, marker.readBytes())
            check(marker.delete()); check(blocker.delete())
        }
        assertFalse(refused.kept || refused.retired)
        assertTrue(refused.retained)
        assertArrayEquals(saved, File(proofFiles1001, "icon-pack-own").readBytes())
        return saved
    }

    private fun mount1001(font: Float, label: String): androidx.compose.runtime.MutableState<Boolean> {
        val modal = ui.runOnIdle {
            AppActionsModal(AppEntry("Owned recovery1001", component1001, Process.myUserHandle()), Any())
        }
        val shown = mutableStateOf(true)
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity ->
            val window1001 = ContextThemeWrapper(activity, activity.theme)
            window1001.applyOverrideConfiguration(Configuration().apply { fontScale = font })
            activity.setContentView(ComposeView(window1001).apply {
                setContent {
                    if (shown.value) AppActionsDialog(theme, modal, null,
                        onOpen = { external.incrementAndGet() }, onInfo = { external.incrementAndGet() },
                        onClose = { modal.retire(); shown.value = false })
                }
            })
        }
        readyDialog1001()
        val actual = layout1001("Owned recovery1001").layoutInput.density.fontScale
        File(context.cacheDir, "app-icon-recovery1001-font-$label.json").writeText(
            JSONObject().put("case", label).put("expected_font_scale", font)
                .put("actual_font_scale", actual).toString())
        assertEquals("Actual dialog text scale is a prerequisite", font, actual, 0.01f)
        if (font == 1f) assertTrue(actual < 2f)
        return shown
    }

    private fun review1001(label: String, confirmation: String) {
        val current = context.getString(R.string.app_icon_current1001,
            context.getString(R.string.app_icon_value_pack1001))
        inDialog1001(context.getString(R.string.view_close))
        inDialog1001(current, allowScroll1001 = true)
        capture1001("$label-current")
        inDialog1001(context.getString(R.string.app_icon_recovered1001), allowScroll1001 = true)
        inDialog1001(confirmation, allowScroll1001 = true)
    }

    private fun inDialog1001(label: String, allowScroll1001: Boolean = false) {
        scrollInitial1001(label, allowScroll1001)
        val frame = ui.onNode(isDialog()).getUnclippedBoundsInRoot()
        val item = ui.onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
        val contained = item.top >= frame.top && item.bottom <= frame.bottom &&
            item.left >= frame.left && item.right <= frame.right
        val text1001 = layout1001(label)
        val node1001 = ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
        val fullNode1001 = kotlin.math.abs(node1001.size.width - node1001.boundsInRoot.width) <= 0.5f &&
            kotlin.math.abs(node1001.size.height - node1001.boundsInRoot.height) <= 0.5f
        val fullText1001 = text1001.lineCount > 0 &&
            text1001.getLineEnd(text1001.lineCount - 1, visibleEnd = true) == label.length &&
            (0..(text1001.lineCount - 1)).none { text1001.isLineEllipsized(it) }
        val fullGlyphs1001 = label.indices.all { index1001 ->
            val glyph1001 = text1001.getBoundingBox(index1001)
            glyph1001.left >= -0.5f && glyph1001.top >= -0.5f &&
                glyph1001.right <= node1001.size.width + 0.5f && glyph1001.bottom <= node1001.size.height + 0.5f
        }
        val complete1001 = contained && fullNode1001 && fullText1001 && fullGlyphs1001
        if (!complete1001) capture1001("$scene1001-bounds-failure")
        val nodeSize1001 = node1001.size
        val layoutSize1001 = text1001.size
        assertTrue("Whole dialog control/text must fit $label: item=$item frame=$frame " +
            "node=$nodeSize1001 layout=$layoutSize1001 fullNode=$fullNode1001 " +
            "fullText=$fullText1001 fullGlyphs=$fullGlyphs1001", complete1001)
    }

    private fun scrollInitial1001(label: String, allowed: Boolean) {
        if (allowed && ui.onAllNodes(hasText(label) and hasAnyAncestor(hasScrollAction()))
                .fetchSemanticsNodes().isNotEmpty()) ui.onNodeWithText(label).performScrollTo()
    }

    private fun layout1001(label1001: String): TextLayoutResult {
        val layouts1001 = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label1001, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts1001) }
        assertEquals(1, layouts1001.size)
        return layouts1001.single()
    }

    private fun readyDialog1001() {
        ui.waitUntil(READY_MS) { ui.runOnIdle {
            WindowInspector.getGlobalWindowViews().any { view ->
                val params = view.layoutParams
                params is WindowManager.LayoutParams && params.type == WindowManager.LayoutParams.TYPE_APPLICATION &&
                    view.hasWindowFocus()
            }
        } }
    }

    private fun wait1001(label: String) {
        ui.waitUntil(STARTUP_MS) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture1001(label: String) {
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(context.cacheDir, "app-icon-recovery1001-$label.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    private fun assertOwned1001() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }

    private fun assertProof1001() {
        assertEquals("com.goldenageretro.launcher.proof", context.applicationContext.packageName)
        assertEquals(context.applicationContext.filesDir.canonicalFile, proofFiles1001.canonicalFile)
        assertTrue(Files.isDirectory(proofFiles1001.toPath(), NOFOLLOW_LINKS))
        assertEquals(Process.myUid(), Os.lstat(proofFiles1001.path).st_uid)
    }

    private fun assertPlain1001(file1001: File) {
        assertTrue(Files.notExists(file1001.toPath(), NOFOLLOW_LINKS) ||
            (Files.isRegularFile(file1001.toPath(), NOFOLLOW_LINKS) && Os.lstat(file1001.path).st_nlink == 1L))
    }

    private fun restoreProof1001() {
        if (!captured1001) return
        assertProof1001()
        for ((name1001, bytes1001) in originals1001) {
            val target1001 = File(proofFiles1001, name1001)
            assertPlain1001(target1001)
            if (bytes1001 == null) check(!target1001.exists() || target1001.delete())
            else target1001.writeBytes(bytes1001)
        }
        for ((name1001, bytes1001) in originals1001) {
            val target1001 = File(proofFiles1001, name1001)
            if (bytes1001 == null) assertTrue(Files.notExists(target1001.toPath(), NOFOLLOW_LINKS))
            else assertArrayEquals(bytes1001, target1001.readBytes())
        }
    }

    private companion object {
        const val STARTUP_MS = 20_000L
        const val READY_MS = 10_000L
        val PROOF_FILES1001 = listOf("appearance.json", "appearance.json.bak", "appearance.json.new",
            "icon-pack", "icon-pack.bak", "icon-pack.new", "icon-pack-own", "icon-pack-own.bak", "icon-pack-own.new")
    }
}
