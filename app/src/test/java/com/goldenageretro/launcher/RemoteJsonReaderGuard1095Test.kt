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
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * INV-714 (baseline 1095): in every source file that talks to a network, JSON read from text goes through the
 * depth-checked `ScreenScraperJson`. Android's own JSONObject reads nesting by recursion with no limit, and 16 KiB of
 * brackets overflowed a File Transfer connection's stack before this. The only direct reads left are the app's own
 * private files, each named here with its exact text.
 */
class RemoteJsonReaderGuard1095Test {
    private val root: File? = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").exists() }

    @Test fun networkCodeReadsJsonOnlyThroughTheDepthCheckedReader() {
        assumeTrue("no source tree on this machine", root != null)
        val top = requireNotNull(root)
        val files = SOURCES.flatMap { File(top, it).walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }
            .filter { file -> file.readText().let { text -> NETWORK.any { it in text } } }
        assertTrue("the walk found the network code", files.size >= MIN_FILES)
        val direct = files.flatMap { file ->
            file.readLines().withIndex().filter { (_, line) -> PARSE.containsMatchIn(line) && line.trim() !in OWN_FILES }
                .map { (index, line) -> "${file.relativeTo(top).invariantSeparatorsPath}:${index + 1}: ${line.trim()}" }
        }
        assertEquals("JSON read from text outside ScreenScraperJson in network code", emptyList<String>(), direct)
    }

    private companion object {
        val SOURCES = listOf("app/src/main/java", "bbs/android/src/main/kotlin")
        /** A file that does any of these talks to a network. */
        val NETWORK = listOf(
            "BoundedHttps", "HttpsRequest", "ServerSocket", "SSLSocket", "DatagramSocket", "WebSocket",
            ".openConnection(",
        )
        /** A JSON object or array made from text: a string, a body, an answer, a line. */
        val PARSE = Regex(
            "(?<![A-Za-z])(JSONTokener\\(|JSON(Object|Array)\\(" +
                "(String\\(|body|text|trimmed|it\\)|json|raw|answer|response|line|bytes|s\\)))",
        )
        /** The app's own private files, written by the app itself; each one reviewed (baseline 1095). */
        val OWN_FILES = setOf(
            // The same reviewed read, through KeptAtomicFile (Codex release re-audit 14).
            "val o = JSONObject(String(KeptAtomicFile(File(folder, \"\$platform.json\")).readFully(), Charsets.UTF_8))",
            "SteamClient.parse(JSONArray(String(file.readFully(), Charsets.UTF_8)))",
            "val o = JSONObject(String(file.readFully(), Charsets.UTF_8))",
            "val json = JSONObject(String(file(context).readFully(), Charsets.UTF_8))",
        )
        const val MIN_FILES = 10
    }
}
