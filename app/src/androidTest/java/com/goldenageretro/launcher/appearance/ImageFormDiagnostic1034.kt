/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.os.Process
import android.system.Os
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import java.io.File

/** Passive timeout evidence, only in a newly created private proof/operator handoff. */
internal fun imageFormDiagnostic1034(activity: MainActivity, description: String,
    windowRoot: View = activity.window.decorView) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    check(activity.packageName == "com.goldenageretro.launcher.proof")
    check(windowRoot.context.packageName == activity.packageName)
    check(InstrumentationRegistry.getArguments().getString("image-form1034-mode") == "operator")
    val folder = File(activity.filesDir, "image1034-handoff")
    check(folder.mkdir())
    check(folder.canonicalFile.parentFile == activity.filesDir.canonicalFile)
    check(Os.lstat(folder.path).st_uid == Process.myUid())
    File(folder, "canary").writeBytes(byteArrayOf(10, 34, 20, 26))
    File(folder, "field.txt").writeText(description)
    fun ownedWindow(): Boolean {
        var owned = false
        instrumentation.runOnMainSync {
            val view = windowRoot
            owned = view.isAttachedToWindow && view.hasWindowFocus() && view.display?.displayId == 0
        }
        return owned
    }
    if (!ownedWindow()) return
    val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
    try {
        if (ownedWindow()) File(folder, "field.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally { bitmap.recycle() }
}
