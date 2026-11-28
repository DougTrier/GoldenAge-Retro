/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals

/** Observe the text inside its actual surface; requested parent density is not a rendered witness. */
internal fun requireRenderedDialogFont1002(node: SemanticsNodeInteraction, expected: Float, case: String) {
    val layouts = mutableListOf<TextLayoutResult>()
    node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    assertEquals("PREREQUISITE_NOT_MET: one rendered text layout required", 1, layouts.size)
    val actual = layouts.single().layoutInput.density.fontScale
    dialogFontReceipt1002(case)?.writeText(JSONObject().put("case", case)
        .put("expected_font_scale", expected).put("actual_font_scale", actual).toString())
    assertEquals("PREREQUISITE_NOT_MET: rendered dialog font scale", expected, actual, 0.01f)
}

/** Default tests do no new I/O. Optional receipts are fixed names in the explicitly owned proof app. */
private fun dialogFontReceipt1002(case: String): File? {
    val args = InstrumentationRegistry.getArguments()
    if (args.getString("dialog1002-mode") != "operator") return null
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    assertEquals("com.goldenageretro.launcher.proof", context.packageName)
    require(case == "export900" || case == "chooser872" ||
        case == "import987-installed" || case == "import987-own")
    return File(context.cacheDir, "dialog-font1002-$case.json")
}
