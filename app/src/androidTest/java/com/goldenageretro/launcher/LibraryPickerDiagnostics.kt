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
import android.app.UiAutomation
import android.graphics.Bitmap
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * What the device actually showed when the system folder picker step failed (baseline 176 C2): the Library card case
 * stays BLOCKED on both APIs where `FixturePicker` cannot find DocumentsUI's "Show roots", and the picker must not be
 * repaired by guessing. [around] runs a step unchanged and, only if it throws, records the resumed activity, every
 * interactive window and a bounded copy of the active window's accessibility tree to logcat (tag [TAG]) and one
 * screenshot, then rethrows the original failure. It never retries, clicks, scans or hides the failure; it reads and
 * records only.
 *
 * The capture needs two UiAutomation flags (interactive windows, view ids). It owns only those: it reads the exact
 * prior flags first, adds the two, and in `finally` puts the prior flags back and reads them back, even when the
 * capture throws (baseline 176 C3). The capture's own outcome and the restore's readback are logged on their own
 * lines; neither changes or replaces the original failure, which is always rethrown unchanged. Nothing here touches
 * system settings or permissions.
 *
 * Baseline 184: each node line names its accessibility actions (DocumentsUI's rows offer ACTION_CLICK through an
 * accessibility delegate while not clickable), and every DocumentsUI row below the tree's depth bound is expanded in
 * full, bounded, so the candidate child's label, id and actions are seen. The screenshot is written to the owned
 * package's private cache, `pick184/<package>__<test method>__<step>__<millis>.png`, with one line in
 * `pick184/manifest.tsv` (package, test method, relative file, outcome) for the runner to pull through the package's
 * own identity; the bitmap is recycled on every path, from the moment it is held (preparing the folder included).
 */
internal object LibraryPickerDiagnostics {
    const val TAG = "PICK176DIAG"
    const val FOLDER = "pick184"
    const val MANIFEST = "manifest.tsv"
    private const val MAX_NODES = 200
    private const val MAX_DEPTH = 14
    private const val MAX_WINDOWS = 12
    private const val MAX_ROWS = 8
    private const val ROW_NODES = 40
    private const val SEARCH_NODES = 600
    private const val NAME_CHARS = 48
    private const val PNG_QUALITY = 100
    private const val ROW_ID = "/item_root"
    private const val CAPTURE_FLAGS = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
        AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS

    /** Runs [block]; a failure is recorded as [step] and then thrown again exactly as it was. */
    fun <T> around(step: String, block: () -> T): T = try {
        block()
    } catch (failure: Throwable) {
        runCatching { record(step, failure) }.onFailure { auxiliary ->
            runCatching { Log.w(TAG, "capture entry failed: $auxiliary") }
        }
        throw failure
    }

    /**
     * Records [failure] with the two capture flags set for exactly as long as the capture runs. If the prior flags
     * cannot be read, nothing is changed and the capture runs without them.
     */
    private fun record(step: String, failure: Throwable) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val prior = runCatching { automation.serviceInfo.flags }
            .onFailure { Log.w(TAG, "flags: the prior flags could not be read, so none were changed: $it") }.getOrNull()
        try {
            if (prior != null) {
                runCatching { setFlags(automation, prior or CAPTURE_FLAGS) }
                    .onFailure { Log.w(TAG, "flags: adding the capture flags failed: $it") }
            }
            runCatching { capture(step, failure) }
                .onSuccess { Log.i(TAG, "capture: complete") }
                .onFailure { Log.w(TAG, "capture: failed part way: $it") }
        } finally {
            if (prior != null) restore(automation, prior)
        }
    }

    /** Puts [prior] back and reads it back; the outcome is logged, never thrown. */
    private fun restore(automation: UiAutomation, prior: Int) {
        runCatching {
            setFlags(automation, prior)
            automation.serviceInfo.flags
        }.onSuccess { now -> Log.i(TAG, "flags: restored $prior, read back $now, exact=${now == prior}") }
            .onFailure { Log.w(TAG, "flags: restoring $prior failed: $it") }
    }

    private fun setFlags(automation: UiAutomation, flags: Int) {
        automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
    }

    private fun capture(step: String, failure: Throwable) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        Log.i(TAG, "step '$step' failed: ${failure.javaClass.simpleName}: ${failure.message}")
        val activities = automation.executeShellCommand("dumpsys activity activities").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        activities.lines().filter { "ResumedActivity" in it || "mFocusedApp" in it }.take(MAX_WINDOWS)
            .forEach { Log.i(TAG, "activity: ${it.trim()}") }
        automation.windows.take(MAX_WINDOWS).forEach { window ->
            Log.i(TAG, "window id=${window.id} type=${window.type} layer=${window.layer} active=${window.isActive} " +
                "focused=${window.isFocused} title=${window.title} package=${window.root?.packageName}")
        }
        val root = automation.rootInActiveWindow
        if (root == null) Log.i(TAG, "no active window root") else {
            dump(root, 0, intArrayOf(0), MAX_NODES, MAX_DEPTH)
            rows(root)
        }
        Log.i(TAG, "screenshot: ${pixels(step)}")
    }

    /** One node per line, depth-first, at most [nodes] nodes and [depth] levels, each with its actions. */
    private fun dump(node: AccessibilityNodeInfo, level: Int, counter: IntArray, nodes: Int, depth: Int) {
        if (level > depth || counter[0] >= nodes) return
        counter[0]++
        Log.i(TAG, "  ".repeat(level) + describe(node))
        for (index in 0 until node.childCount) node.getChild(index)?.let { dump(it, level + 1, counter, nodes, depth) }
    }

    private fun describe(node: AccessibilityNodeInfo) = "${node.className} text=${node.text} " +
        "desc=${node.contentDescription} id=${node.viewIdResourceName} click=${node.isClickable} " +
        "enabled=${node.isEnabled} actions=${node.actionList.map { it.id }} pkg=${node.packageName}"

    /** Every DocumentsUI row (at most [MAX_ROWS]) expanded in full, at most [ROW_NODES] nodes each, by its path. */
    private fun rows(root: AccessibilityNodeInfo) {
        val found = mutableListOf<Pair<String, AccessibilityNodeInfo>>()
        val seen = intArrayOf(0)
        fun search(node: AccessibilityNodeInfo, path: String) {
            if (found.size >= MAX_ROWS || seen[0]++ >= SEARCH_NODES) return
            if (node.viewIdResourceName?.endsWith(ROW_ID) == true) found += path to node
            for (index in 0 until node.childCount) node.getChild(index)?.let { search(it, "$path.$index") }
        }
        search(root, "0")
        Log.i(TAG, "rows: ${found.size} DocumentsUI row(s) found within $SEARCH_NODES nodes")
        found.forEachIndexed { index, (path, row) ->
            Log.i(TAG, "row $index at $path:")
            dump(row, 1, intArrayOf(0), ROW_NODES, Int.MAX_VALUE)
        }
    }

    /**
     * The device's screen now, written as a PNG to the owned package's private cache, with its manifest line; returns
     * the relative file and its outcome. Never throws: a failure is the outcome.
     */
    fun pixels(step: String, method: String = testMethod()): String {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, FOLDER)
        val name = "${context.packageName}__${method}__${safe(step)}__${System.currentTimeMillis()}.png"
        val outcome = runCatching {
            val shot = instrumentation.uiAutomation.takeScreenshot() ?: return@runCatching "UNAVAILABLE no screenshot"
            save(shot, folder, name)
        }.getOrElse { "FAILED ${it.javaClass.simpleName}: ${it.message}" }
        val line = "${context.packageName}\t$method\t$FOLDER/$name\t$outcome"
        runCatching { File(folder, MANIFEST).appendText(line + "\n") }
            .onFailure { Log.w(TAG, "manifest: the line could not be written: $it") }
        return "$FOLDER/$name $outcome"
    }

    /** Writes [shot] as a PNG to the stream [open] gives and recycles it on every path; the outcome when written. */
    fun write(shot: Bitmap, open: () -> OutputStream): String = try {
        open().use { check(shot.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it)) { "PNG refused" } }
        "CAPTURED ${shot.width}x${shot.height}"
    } finally {
        shot.recycle()
    }

    /**
     * Writes [shot] as [name] in [folder], the folder prepared inside the same guaranteed retirement as the write
     * (baseline 184 R1): from the moment the screenshot is held, every step that can fail ends in its one recycle.
     */
    fun save(shot: Bitmap, folder: File, name: String): String = write(shot) { prepared(folder, name) }

    /** [folder] made a directory if it is not one yet (refused when it cannot be), then [name] opened in it. */
    private fun prepared(folder: File, name: String): OutputStream {
        check(folder.isDirectory || folder.mkdirs()) { "the capture folder $folder cannot be prepared" }
        return FileOutputStream(File(folder, name))
    }

    /** The running test method: the outermost frame of a test class on this thread, else "unknown". */
    private fun testMethod(): String = Thread.currentThread().stackTrace.lastOrNull {
        it.className.endsWith("Test") && '$' !in it.className && '$' !in it.methodName
    }?.methodName ?: "unknown"

    private fun safe(step: String) = step.filter { it.isLetterOrDigit() }.take(NAME_CHARS)
}
