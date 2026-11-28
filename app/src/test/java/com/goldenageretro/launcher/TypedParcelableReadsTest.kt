/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-865: Android's typed Parcelable and Serializable reads are used only from Android 14. On Android 13 the typed
 * form has a platform bug, and AndroidX's own IntentCompat and BundleCompat call it only from 14 for that reason; below
 * 14 the code reads the untyped form and checks the type itself.
 */
class TypedParcelableReadsTest {
    private val typed = Regex("""\.get(Parcelable|Serializable)\w*\([^)]*::class\.java""")
    private val from14 = Regex("""SDK_INT\s*>=\s*(34|Build\.VERSION_CODES\.UPSIDE_DOWN_CAKE)""")

    /** Each typed read in [text] not guarded for Android 14 within the two lines above it, as "line: code". */
    private fun unguarded(text: String): List<String> {
        val lines = text.lines()
        return lines.indices.filter { typed.containsMatchIn(lines[it]) && "Compat." !in lines[it] }
            .filterNot { at -> (maxOf(0, at - 2)..at).any { from14.containsMatchIn(lines[it]) } }
            .map { "${it + 1}: ${lines[it].trim()}" }
    }

    @Test fun everyTypedReadInTheProductWaitsForAndroid14() {
        val roots = listOf("src/main", "../core", "../bbs").map {
            SourceRule.directory(it, "typed Parcelable reads only from Android 14 (INV-865)")
        }
        val sources = roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }
                .filter { "/src/main/" in "/" + it.invariantSeparatorsPath }.toList()
        }
        assertTrue("the product's sources are found", sources.size > 100)
        val found = sources.flatMap { file -> unguarded(file.readText()).map { "${file.invariantSeparatorsPath}:$it" } }
        assertEquals("typed reads before Android 14", emptyList<String>(), found)
    }

    @Test fun theRuleFindsAnAndroid13Guard() {
        val android13 = """
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        """.trimIndent()
        assertEquals(1, unguarded(android13).size)
        assertEquals(0, unguarded(android13.replace("TIRAMISU", "UPSIDE_DOWN_CAKE")).size)
        assertEquals(0, unguarded("IntentCompat.getParcelableExtra(intent, name, Intent::class.java)").size)
    }
}
