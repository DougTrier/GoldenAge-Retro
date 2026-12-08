/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-557 (baseline 654): whether the keyboard is shown is read from the window's own insets
 * ([rememberKeyboardShown]), never Compose's `WindowInsets.ime` or `isImeVisible`. Goldenage is not drawn edge to edge,
 * so those read 0 on the Odin and the Thor; found October 14, 2026 when the BBS header never stepped aside.
 */
class KeyboardInsetsSourceTest {
    private val roots = listOf("src/main/java", "../bbs/android/src/main/java", "../bbs/android/src/main/kotlin").map(::File)
    private val forbidden = Regex("""WindowInsets\.ime\b|\bisImeVisible\b""")

    @Test fun noScreenReadsComposesKeyboardInsets() {
        val sources = roots.filter { it.isDirectory }.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }
        assertTrue("the app's sources were found", sources.size > 100)
        fun code(line: String) = line.trim().let { if (it.startsWith("*") || it.startsWith("/*")) "" else line.substringBefore("//") }
        val readers = sources.filter { file -> file.readLines().any { line -> forbidden.containsMatchIn(code(line)) } }
            .map { it.name }
        assertEquals("Compose keyboard insets read in", emptyList<String>(), readers)
    }

    @Test fun theBbsHeaderAndTheLibraryReadTheWindowsOwnInsets() {
        for (name in listOf("FoundationShell.kt", "LibraryBrowserRegions.kt")) {
            assertTrue(name, SourceRule.structural("src/main/java/com/goldenageretro/launcher/$name",
                rule = "pages with text entry read the window's own insets").contains("rememberKeyboardShown()"))
        }
    }
}
