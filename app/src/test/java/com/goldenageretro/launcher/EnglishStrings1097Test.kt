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

    /** Every string, text array entry (including navigation aliases) and plural item, with its source file. */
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
                val arrays = doc.getElementsByTagName("string-array").let { list ->
                    (0 until list.length).flatMap { i ->
                        val array = list.item(i) as Element
                        val items = array.getElementsByTagName("item")
                        (0 until items.length).map { index ->
                            Text(file.name, array.getAttribute("name") + "[$index]", items.item(index).textContent)
                        }
                    }
                }
                strings + plurals + arrays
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

    @Test fun noEnglishResourceContainsBrokenUnicode() {
        assumeTrue("no source tree on this machine", root != null)
        val all = texts()
        assertTrue("arrays are included", all.any { it.name.startsWith("navigation_aliases_device_setup[") })
        val broken = all.filter { BROKEN_TEXT.containsMatchIn(it.value) }.map { "${it.file}: ${it.name}" }
        assertEquals("replacement characters or misdecoded UTF-8", emptyList<String>(), broken)
    }

    @Test fun setupActionsUseResourcesAndHaveTheirOwnControllerHint() {
        val source = SourceRule.structural(
            "src/main/java/com/goldenageretro/launcher/setup/DeviceSetupPanel.kt",
            rule = "setup has translatable buttons and the correct controller commands",
        )
        assertTrue("no literal button labels", !Regex("\\bAction\\(\\s*\"").containsMatchIn(source))
        assertTrue("controller hint for setup", "R.string.device_setup_hint" in source)
        assertTrue("no Manual-only controller shortcuts", "R.string.hint_manual_bar" !in source)
        assertTrue("no placeholder plural endings", !Regex("""(?i)(?:emulator|folder)\(s\)""").containsMatchIn(source))
    }

    private companion object {
        val RESOURCES = listOf("app/src/main/res/values", "bbs/android/src/main/res/values")
        /** A Java format placeholder, as Android's getString formats it. */
        val PLACEHOLDER = Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z%]")
        val DEVELOPER = Regex("\\b(TODO|FIXME|TBD|lorem ipsum|placeholder text)\\b", RegexOption.IGNORE_CASE)
        // U+FFFD and common byte pairs from reading UTF-8 as Latin-1 or Windows-1252.
        val BROKEN_TEXT = Regex("""\uFFFD|[\u00C2\u00C3][\u0080-\u00BF]|\u00E2[\u0080\u20AC]|\u00F0\u0178""")
        const val MIN_STRINGS = 500
    }
}
