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
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The Manual's Library help names only what the Library offers now (baseline 553; INV-50, version-matched help).
 * Owner 397 removed the Library's search scope buttons, its Showing line and Show all; owner 399 moved the count under
 * Platforms and Select into a game's options. The help is read as it ships: the bundled English resources with
 * Android's string unescaping, bound through the real [ManualLibraryTopics]. The Library's control labels are read
 * from the same resources, so renaming a control the help names turns this red as well. No Android runtime is used.
 */
class ManualLibraryHelpCurrentTest {
    private val strings = bundledStrings()
    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun text(id: Int): String = strings.getValue(names.getValue(id))
    private fun topic(id: String): ManualBundledTopic = ManualLibraryTopics.ALL.single { it.id == id }
    private fun body(id: String): String = text(topic(id).body)
    private fun label(name: String): String = strings.getValue(name)

    @Test fun noLibraryTopicNamesAControlTheLibraryNoLongerHas() {
        assertEquals("prerequisite: the eight Library topics", 8, ManualLibraryTopics.ALL.size)
        for (topic in ManualLibraryTopics.ALL) {
            val whole = text(topic.title) + "\n" + text(topic.body)
            for (removed in REMOVED) {
                assertFalse("${topic.id} names \"$removed\", which the Library no longer has", removed in whole)
            }
        }
    }

    @Test fun theNarrowingTopicNamesTheWayBackFromEachChoice() {
        val filters = body("manual.library_filters")
        for (name in listOf("browser_favorites_row", "browser_hidden_row", "browser_all_platforms", "browser_platforms",
            "browser_clear")) {
            assertTrue("the narrowing help names ${label(name)}", label(name) in filters)
        }
        assertTrue("the narrowing help names the magnifier, which lets a letter go", "magnifier" in filters)
    }

    @Test fun theSearchTopicNamesTheSearchAsItIsNow() {
        val search = body("manual.library_search")
        for (name in listOf("browser_search", "browser_clear", "browser_hold_y", "browser_letters",
            "browser_restore_ranking", "browser_all_platforms")) {
            assertTrue("the search help names ${label(name)}", label(name) in search)
        }
        val onlyGames = "Search looks only through your games"
        assertTrue("the search help says it looks only through games", onlyGames in search)
        val keepsChoice = "Clear empties the box and keeps that choice"
        assertTrue("the search help says Clear keeps the platform choice", keepsChoice in search)
    }

    @Test fun theCountAndSelectAreNamedWhereTheyAreNow() {
        val count = "count under the platform list"
        assertTrue("the count is under the platform list", count in body("manual.library_browse"))
        val select = "hold a card, or press Select on it, and choose ${label("batch_select")}"
        assertTrue("Select is in a game's options", select in body("manual.library_choices"))
    }

    internal companion object {
        /** What owners 397 and 399 removed from the Library or moved, as the old help named it. */
        val REMOVED = listOf("Show all", "Showing", "Pages, Settings, Help or Platforms", "choose what to look through",
            "line at the bottom")

        /** Every string of the bundled English resources, unescaped as Android does; a malformed file fails. */
        fun bundledStrings(): Map<String, String> {
            val root = generateSequence(File("").absoluteFile) { it.parentFile }
                .first { File(it, "settings.gradle.kts").exists() }
            val factory = DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                isXIncludeAware = false
                isExpandEntityReferences = false
            }
            val found = HashMap<String, String>()
            val files = File(root, "app/src/main/res/values").listFiles { file -> file.extension == "xml" }.orEmpty()
            for (file in files.sortedBy { it.name }) {
                val nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("string")
                for (at in 0 until nodes.length) {
                    val node = nodes.item(at) as Element
                    found[node.getAttribute("name")] = unescape(node.textContent)
                }
            }
            return found
        }

        /** Android's string rules: backslash escapes, unescaped quotes dropped, whitespace runs made one space. */
        fun unescape(raw: String): String {
            val out = StringBuilder()
            var quoted = false
            var space = false
            var at = 0
            while (at < raw.length) {
                val c = raw[at]
                when {
                    c == '\\' && at + 1 < raw.length -> {
                        if (space) { out.append(' '); space = false }
                        when (val next = raw[at + 1]) {
                            'n' -> out.append('\n')
                            't' -> out.append('\t')
                            'u' -> { out.append(raw.substring(at + 2, at + 6).toInt(16).toChar()); at += 4 }
                            else -> out.append(next)
                        }
                        at += 2
                        continue
                    }
                    c == '"' -> quoted = !quoted
                    !quoted && c.isWhitespace() -> space = true
                    else -> {
                        if (space && out.isNotEmpty()) out.append(' ')
                        space = false
                        out.append(c)
                    }
                }
                at++
            }
            return out.toString()
        }
    }
}
