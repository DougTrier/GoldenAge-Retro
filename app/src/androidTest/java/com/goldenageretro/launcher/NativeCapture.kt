/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream

/**
 * Observation-only native frames (baseline 181): with the instrumentation argument `nativeCapture=true`, and only
 * then, a case calls [frame] at a point its own assertions have already settled, and the device's real screen is
 * written as a PNG to the owned package's own cache, `native-capture/<package>__<method>__<profile>__<frame>.png`,
 * with one line appended to `native-capture/manifest.tsv` for the runner to pull. A capture's own failure is recorded
 * in that line and never thrown: it neither fails nor rescues the case. No accessibility flag is changed (a
 * screenshot needs none); the bitmap is always recycled.
 */
internal object NativeCapture {
    const val ARGUMENT = "nativeCapture"
    const val FOLDER = "native-capture"
    const val MANIFEST = "manifest.tsv"
    private const val QUALITY = 100

    fun enabled(): Boolean = InstrumentationRegistry.getArguments().getString(ARGUMENT) == "true"

    fun frame(method: String, profile: String, frame: String) {
        if (!enabled()) return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, FOLDER)
        val name = "${context.packageName}__${method}__${profile}__$frame.png"
        var bitmap: Bitmap? = null
        val outcome = try {
            runCatching {
                folder.mkdirs()
                instrumentation.waitForIdleSync()
                bitmap = instrumentation.uiAutomation.takeScreenshot()
                write(checkNotNull(bitmap) { "no screenshot" }, File(folder, name))
            }.fold({ it }, { "FAILED ${it.javaClass.simpleName}: ${it.message}" })
        } finally {
            bitmap?.recycle()
        }
        runCatching {
            File(folder, MANIFEST).appendText("$name\t$method\t$profile\t$frame\t${context.packageName}\t$outcome\n")
        }
    }

    private fun write(bitmap: Bitmap, file: File): String {
        FileOutputStream(file).use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, QUALITY, it)) { "PNG refused" }
            it.fd.sync()
        }
        return "CAPTURED ${bitmap.width}x${bitmap.height}"
    }
}
