/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry

/** Opens Settings → Game folders, where the folder and scan page lives since the browser became the Library (baseline 55). */
internal fun openGameFolders(ui: AndroidComposeTestRule<*, *>) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    // The first test of a class can arrive before the app's first screen is ready (ScanLifecycleTest, November 1):
    // wait for Settings to be there to press, rather than pressing nothing.
    ui.waitUntil(20_000) {
        ui.onAllNodesWithText(context.getString(R.string.settings)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
    }
    ui.onAllNodesWithText(context.getString(R.string.settings)).filter(hasClickAction()).onFirst().performClick()
    ui.waitForIdle()
    ui.onAllNodesWithText(context.getString(R.string.folders_tile)).filter(hasClickAction()).onFirst().performClick()
    ui.waitForIdle()
}

/** Visits a real Settings landing group; no destination action or system setting is invoked. */
internal fun selectSettingsCategory(ui: ComposeTestRule, category: SettingsCategory882) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    fun label(value: SettingsCategory882) = context.getString(R.string.look872_dropdown, context.getString(value.label))
    fun shown(text: String) = ui.onAllNodesWithText(text).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
    ui.waitUntil(5_000) { SettingsCategory882.entries.any { shown(label(it)) } }
    if (shown(label(category))) return
    val current = SettingsCategory882.entries.first { shown(label(it)) }
    ui.onAllNodesWithText(label(current)).filter(hasClickAction()).onFirst().performScrollTo().performClick()
    val target = context.getString(category.label)
    ui.waitUntil(5_000) { shown(target) }
    ui.onAllNodesWithText(target).filter(hasClickAction()).onFirst().performScrollTo().performClick()
    ui.waitUntil(5_000) { shown(label(category)) }
}

/**
 * The real system picker (DocumentsUI) through accessibility, for tests that grant ScanFixtureProvider's folder the way a
 * user does: its root, Use this folder, Allow. Shared by the scan and browser tests.
 */
internal class FixturePicker(private val instrumentation: Instrumentation) {
    fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText().trim()
    }

    /**
     * The real picker: DocumentsUI, the fixture's root, Use this folder, Allow. DocumentsUI reopens where this app last
     * picked, and a picker opened that way never offers Use this folder until the user navigates, so its remembered
     * state is cleared first. That is the system picker's own data on the disposable emulator; nothing of the app's.
     */
    /**
     * DocumentsUI reopens where this app last picked, and a picker opened that way never offers Use this folder until the
     * user navigates, so its remembered state is cleared first. That is the system picker's own data on the disposable
     * emulator; nothing of the app's. [open] presses the app's own Add folder.
     */
    fun chooseFixtureFolder(open: () -> Unit) {
        // Resolved by the shell: the app itself cannot see the picker's package (Android 11 package visibility).
        val picker = shell("cmd package resolve-activity --brief -a android.intent.action.OPEN_DOCUMENT_TREE").lines().last().substringBefore('/')
        check(shell("pm clear $picker").contains("Success")) { "could not reset the picker $picker" }
        open()
        click("Show roots")
        click(ScanFixtureProvider.TITLE, rootsOnly = true)
        awaitText("Files from ${ScanFixtureProvider.TITLE}")
        click("Use this folder")
        click("Allow")
    }

    /** Grants only the named three-file QA child, using the existing offered accessibility click route. */
    fun chooseOwnedDocumentsChild(name: String, open: () -> Unit) {
        require(Regex("qa-normal-search-[0-9a-f]{32}").matches(name))
        check(android.os.Build.HARDWARE == "ranchu" && android.os.Build.VERSION.SDK_INT == 30)
        open()
        click("Show roots")
        click(android.os.Build.MODEL, rootsOnly = true)
        click("Documents")
        click(name)
        awaitText("Alpha QA.gbc")
        click("Use this folder")
        click("Allow")
    }

    /** One authored QA picture, through the normal file picker; never a tree grant or picker-state reset. */
    fun chooseOwnedVisualPicture(child: String, picture: String, open: () -> Unit) {
        require(Regex("qa-library-art-[0-9a-f]{32}").matches(child))
        require(picture in setOf("portrait-qa.png", "landscape-qa.png", "square-qa.png"))
        check(android.os.Build.HARDWARE == "ranchu" && android.os.Build.VERSION.SDK_INT == 30)
        open()
        click("Show roots")
        click(android.os.Build.MODEL, rootsOnly = true)
        clickVisualEntry("Documents")
        clickVisualEntry(child)
        clickVisualEntry(picture)
    }

    /** Grid rows combine name, size and time; match the exact name only inside the active directory list. */
    private fun clickVisualEntry(label: String) {
        val automation = instrumentation.uiAutomation
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            automation.waitForIdle(100, 1_000)
            val root = automation.rootInActiveWindow
            val owner = root?.packageName?.toString().orEmpty()
            val list = root?.takeIf { owner.endsWith(".documentsui") }
                ?.findAccessibilityNodeInfosByViewId("$owner:id/dir_list")?.singleOrNull()
            if (list != null) {
                check(list.childCount <= 32) { "owned visual directory exceeds its row bound" }
                val matches = (0 until list.childCount).mapNotNull { list.getChild(it) }.mapNotNull { row ->
                    if (row.contentDescription?.toString()?.substringBefore(',') == label) row else find(row, label)
                }
                val node = matches.singleOrNull()
                if (node != null && node.isEnabled &&
                    clickTarget(node, label)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            }
        }
        throw AssertionError("DocumentsUI exact directory entry missing: $label")
    }

    /**
     * The real picker's choice of one child folder of the fixture root (baseline 181), e.g. "System 0" with exactly
     * [ScanFixtureProvider.GAMES] generated cartridges: the same reset and root as [chooseFixtureFolder], then the
     * child itself, waiting for one of its own documents before Use this folder and Allow. The whole-root route above
     * is unchanged.
     */
    fun chooseFixtureChild(child: String, open: () -> Unit) {
        val picker = shell("cmd package resolve-activity --brief -a android.intent.action.OPEN_DOCUMENT_TREE")
            .lines().last().substringBefore('/')
        check(shell("pm clear $picker").contains("Success")) { "could not reset the picker $picker" }
        open()
        click("Show roots")
        click(ScanFixtureProvider.TITLE, rootsOnly = true)
        awaitText("Files from ${ScanFixtureProvider.TITLE}")
        click(child)
        awaitText("Game 0.gbc")
        click("Use this folder")
        click("Allow")
    }

    /** Answers the system permission dialog with "Don't allow" when it appears; returns quietly when it does not. */
    fun declineIfAsked() {
        val automation = instrumentation.uiAutomation
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            automation.waitForIdle(100, 1_000)
            val root = automation.rootInActiveWindow ?: continue
            val node = find(root, "Don\u2019t allow") ?: find(root, "Don't allow") ?: continue
            var clickable: AccessibilityNodeInfo? = node
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { instrumentation.waitForIdleSync(); return }
        }
    }

    private fun click(label: String, rootsOnly: Boolean = false) {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            automation.waitForIdle(100, 1_000)
            // DocumentsUI can replace a row after lookup: look again after a refused click, never repeat a success.
            val node = if (rootsOnly) findInRoots(automation.rootInActiveWindow, label) else find(automation.rootInActiveWindow, label)
            if (node == null || !node.isEnabled) continue
            if (clickTarget(node, label)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
        }
        throw AssertionError("DocumentsUI control missing: $label")
    }

    /**
     * Where an accessibility click on [node] lands (baseline 184): the nearest clickable ancestor, as before; else,
     * only when there is none, the nearest ancestor offering ACTION_CLICK in its action list. DocumentsUI handles
     * its rows with a touch detector and adds ACTION_CLICK through an accessibility delegate without marking them
     * clickable (AOSP DocumentsUI AccessibilityEventRouter); that second route is logged.
     */
    private fun clickTarget(node: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? {
        ancestor(node) { it.isClickable }?.let { return it }
        return ancestor(node) { offered -> offered.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } }
            ?.also { Log.i(LibraryPickerDiagnostics.TAG, "click '$label': by its offered ACTION_CLICK " +
                "(${it.viewIdResourceName}), no clickable ancestor") }
    }

    private fun ancestor(node: AccessibilityNodeInfo,
        test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var at: AccessibilityNodeInfo? = node
        while (at != null && !test(at)) at = at.parent
        return at
    }

    private fun awaitText(label: String) {
        val automation = instrumentation.uiAutomation
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            automation.waitForIdle(100, 1_000)
            if (find(automation.rootInActiveWindow, label) != null) return
        }
        throw AssertionError("DocumentsUI state missing: $label")
    }

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString()?.equals(label, ignoreCase = true) == true ||
            node.contentDescription?.toString()?.equals(label, ignoreCase = true) == true) return node
        for (index in 0 until node.childCount) find(node.getChild(index), label)?.let { return it }
        return null
    }

    private fun findInRoots(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.viewIdResourceName?.endsWith("/roots_list") == true) return find(node, label)
        for (index in 0 until node.childCount) findInRoots(node.getChild(index), label)?.let { return it }
        return null
    }
}
