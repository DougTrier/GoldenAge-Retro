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
 * INV-860: a test that reads the project's own source does so only through `SourceRule`, saying whether it checks a
 * structural rule or wiring that a behaviour test will replace, so a check of spelling is never mistaken for proof of
 * behaviour. This test is itself the one structural rule over every module's tests.
 */
class SourceRulesTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    /** A `File("...")` whose path reaches into a module's production sources or resources. */
    private val sourceRead = Regex("""File\(\s*"([^"\n]*\bsrc/main\b[^"\n]*)"""")

    internal fun rawReads(text: String): List<String> = sourceRead.findAll(text).map { it.groupValues[1] }.toList()

    @Test fun everyTestThatReadsProjectSourceGoesThroughSourceRule() {
        val tests = root.walkTopDown()
            .onEnter { it.name !in setOf("build", ".git", ".gradle", "local-only", "node_modules") }
            .filter { it.isFile && it.extension == "kt" }
            .filter { "/src/test/" in it.invariantSeparatorsPath || "/src/androidTest/" in it.invariantSeparatorsPath }
            .filter { it.name != "SourceRule.kt" && it.name != "SourceRulesTest.kt" }
            .toList()
        assertTrue("found the test sources", tests.size > 100)
        val raw = tests.flatMap { file ->
            rawReads(file.readText()).map { "${file.relativeTo(root).invariantSeparatorsPath}: $it" }
        }
        assertEquals("tests reading project source without SourceRule", emptyList<String>(), raw)
    }

    @Test fun theScanFindsARawReadAndIgnoresALabelledOne() {
        assertEquals(listOf("src/main/java/x/Y.kt"), rawReads("""val s = File("src/main/java/x/Y.kt").readText()"""))
        assertEquals(listOf("../bbs/src/main/kotlin/Z.kt"), rawReads("""File("../bbs/src/main/kotlin/Z.kt")"""))
        assertEquals(emptyList<String>(), rawReads("""SourceRule.structural("src/main/java/x/Y.kt", rule = "r")"""))
        assertEquals(emptyList<String>(), rawReads("""File("src/androidTest/assets/fixture.txt")"""))
    }
}
