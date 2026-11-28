/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.window.DialogWindowProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Explicit diagnostic on the already-admitted own-package dialog; default qualification changes nothing. */
internal class EditorWindowMode1185(private val frames: File) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private var window: Window? = null
    private var previous: Int? = null
    private val observation = JSONObject().put("restored", false)

    fun enter(request: String?) {
        if (request == null) return
        require(request == "nothing")
        instrumentation.runOnMainSync {
            val root = WindowInspector.getGlobalWindowViews().single {
                it.context.packageName == app.packageName && it.hasWindowFocus()
            }
            val provider = descendants(root).filterIsInstance<DialogWindowProvider>().single()
            val target = provider.window
            val original = target.attributes.softInputMode
            assertEquals("measured API30 dialog baseline mode", 16, original)
            previous = original
            window = target
            val requested = (original and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            observation.put("request", request).put("previousMode", original).put("requestedMode", requested)
                .put("provider", provider.javaClass.name)
            target.setSoftInputMode(requested)
            observation.put("effectiveMode", target.attributes.softInputMode)
            assertEquals("explicit own-dialog diagnostic mode", requested, target.attributes.softInputMode)
        }
        record()
    }

    fun restore() {
        val target = window ?: return
        val original = checkNotNull(previous)
        try {
            instrumentation.runOnMainSync {
                observation.put("beforeRestoreMode", target.attributes.softInputMode)
                target.setSoftInputMode(original)
                observation.put("afterRestoreMode", target.attributes.softInputMode)
                    .put("restored", target.attributes.softInputMode == original)
            }
        } finally { record() }
        assertTrue("own dialog mode restored before fixture disposal", observation.getBoolean("restored"))
    }

    private fun record() {
        File(frames, "window-mode-diagnostic.json").writeText(observation.toString(2))
    }

    private fun descendants(root: View): List<View> {
        val pending = ArrayDeque<View>()
        val result = mutableListOf<View>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            check(result.size < 128) { "INCOMPLETE: bounded own dialog view hierarchy" }
            val view = pending.removeFirst()
            result.add(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) pending.add(view.getChildAt(index))
        }
        return result
    }
}
