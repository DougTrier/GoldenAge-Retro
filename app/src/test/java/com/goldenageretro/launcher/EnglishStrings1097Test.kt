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
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * QA-02.03, INV-725 (baseline 1097): the one advertised language, English (decided October 13), passes the automated
 * placeholder, plural and wording checks across every string the app and the BBS ship. Android Lint's own string checks
 * (format matching, plurals, typography) run with warnings as errors beside this; the fit tests cover clipping.
 */
class EnglishStrings1097Test {
    private val root: File? = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").exists() }

    private class Text(val file: String, val name: String, val value: String)

    /** Every string and plural item in the shipped English resources, with the file it is in. */
    private fun texts(): List<Text> {
        val top = requireNotNull(root)
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return RESOURCES.flatMap { dir -> File(top, dir).listFiles { f -> f.extension == "xml" }.orEmpty().toList() }
            .flatMap { file ->
                val doc = builder.parse(file)
                val strings = doc.getElementsByTagName("string").let { list -> (0 until list.length).map { list.item(it) as Element } }
                    .map { Text(file.name, it.getAttribute("name"), it.textContent) }
                val plurals = doc.getElementsByTagName("plurals").let { list -> (0 until list.length).map { list.item(it) as Element } }
                    .flatMap { plural ->
                        val items = plural.getElementsByTagName("item")
                        (0 until items.length).map { Text(file.name, plural.getAttribute("name") + "/" +
                            (items.item(it) as Element).getAttribute("quantity"), items.item(it).textContent) }
                    }
                strings + plurals
            }
    }

    @Test fun aStringWithSeveralPlaceholdersNumbersEveryOne() {
        assumeTrue("no source tree on this machine", root != null)
        val unnumbered = texts().filter { text ->
            val specs = PLACEHOLDER.findAll(text.value).map { it.value }.filter { it != "%%" }.toList()
            specs.size > 1 && specs.any { !it.contains('$') }
        }.map { "${it.file}: ${it.name}" }
        assertEquals("placeholders a translation could not reorder", emptyList<String>(), unnumbered)
    }

    @Test fun everyPluralHasItsOneAndOtherForms() {
        assumeTrue("no source tree on this machine", root != null)
        val forms = texts().filter { '/' in it.name }.groupBy({ it.name.substringBefore('/') }, { it.name.substringAfter('/') })
        assertTrue("the app has plurals", forms.isNotEmpty())
        val missing = forms.filterValues { !it.containsAll(listOf("one", "other")) }.keys.sorted()
        assertEquals("plurals without both English forms", emptyList<String>(), missing)
    }

    @Test fun noShippedStringIsEmptyOrDeveloperText() {
        assumeTrue("no source tree on this machine", root != null)
        val all = texts()
        assertTrue("the walk found the strings", all.size > MIN_STRINGS)
        val bad = all.filter { it.value.isBlank() || DEVELOPER.containsMatchIn(it.value) }.map { "${it.file}: ${it.name}" }
        assertEquals("empty or developer text on screen", emptyList<String>(), bad)
    }

    private companion object {
        val RESOURCES = listOf("app/src/main/res/values", "bbs/android/src/main/res/values")
        /** A Java format placeholder, as Android's getString formats it. */
        val PLACEHOLDER = Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z%]")
        val DEVELOPER = Regex("\\b(TODO|FIXME|TBD|lorem ipsum|placeholder text)\\b", RegexOption.IGNORE_CASE)
        const val MIN_STRINGS = 500
    }
}
