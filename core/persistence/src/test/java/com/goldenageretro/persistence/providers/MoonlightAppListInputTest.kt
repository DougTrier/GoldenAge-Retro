/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import org.junit.Assert.assertEquals
import org.junit.Test

/** Byte, encoding, document-shape and admission bounds. Every one-over case refuses the whole response. */
class MoonlightAppListInputTest {
    private val fixtures = MoonlightFixtures
    private val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    private fun parseBytes(bytes: ByteArray) = MoonlightAppListParser.parse(fixtures.host, bytes)

    private fun withTitleBytes(vararg titleBytes: Int): ByteArray =
        "<root status_code=\"200\"><App><ID>1</ID><AppTitle>".toByteArray(Charsets.UTF_8) +
            ByteArray(titleBytes.size) { titleBytes[it].toByte() } +
            "</AppTitle></App></root>".toByteArray(Charsets.UTF_8)

    @Test fun emptyAndOversizedResponsesAreRefusedBeforeDecoding() {
        assertEquals("an empty body refuses", fixtures.refused(MoonlightAppListRefusal.EmptyInput),
            parseBytes(ByteArray(0)))
        assertEquals("one byte over the bound refuses before decoding",
            fixtures.refused(MoonlightAppListRefusal.InputTooLarge), parseBytes(ByteArray(262_145) { 0xFF.toByte() }))
        val head = "<root status_code=\"200\">${fixtures.app("1", "A")}"
        val tail = "</root>"
        val exact = head + " ".repeat(262_144 - head.length - tail.length) + tail
        assertEquals("exactly 262144 bytes are accepted", 262_144, exact.toByteArray(Charsets.UTF_8).size)
        assertEquals("the full-size body parses", listOf(MoonlightAppObservation(1, "A")),
            fixtures.observed(parseBytes(exact.toByteArray(Charsets.UTF_8))).apps)
    }

    @Test fun malformedUtf8Refuses() {
        listOf(intArrayOf(0xC3, 0x28), intArrayOf(0xC0, 0xAF), intArrayOf(0xED, 0xA0, 0x80), intArrayOf(0xFF)).forEach {
            assertEquals("bytes ${it.joinToString(",")} refuse",
                fixtures.refused(MoonlightAppListRefusal.MalformedUtf8), parseBytes(withTitleBytes(*it)))
        }
        assertEquals("valid multibyte UTF-8 parses", listOf(MoonlightAppObservation(1, "é")),
            fixtures.observed(parseBytes(withTitleBytes(0xC3, 0xA9))).apps)
    }

    @Test fun oneByteOrderMarkIsAcceptedButNotTwo() {
        val body = fixtures.doc(fixtures.app("1", "A")).toByteArray(Charsets.UTF_8)
        assertEquals("one leading BOM is accepted", listOf(MoonlightAppObservation(1, "A")),
            fixtures.observed(parseBytes(bom + body)).apps)
        assertEquals("a second BOM refuses", fixtures.refused(MoonlightAppListRefusal.MalformedXml),
            parseBytes(bom + bom + body))
        assertEquals("a BOM alone is not a document", fixtures.refused(MoonlightAppListRefusal.MalformedXml),
            parseBytes(bom))
    }

    @Test fun onlyUtf8EncodingDeclarationsAreAccepted() {
        val root = "<root status_code=\"200\">${fixtures.app("1", "A")}</root>"
        listOf("", "<?xml version=\"1.0\"?>", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>", "<?xml version='1.0' encoding='Utf-8'?>").forEach {
            assertEquals("declaration '$it' is accepted", listOf(MoonlightAppObservation(1, "A")),
                fixtures.apps(it + root))
        }
        listOf("ISO-8859-1", "UTF-16", "UTF8", "us-ascii").forEach {
            assertEquals("encoding $it refuses", fixtures.refused(MoonlightAppListRefusal.UnsupportedEncoding),
                fixtures.parse("<?xml version=\"1.0\" encoding=\"$it\"?>$root"))
        }
    }

    @Test fun truncatedTrailingAndMultipleRootsAreMalformed() {
        val whole = fixtures.doc(fixtures.app("1", "A"))
        mapOf(
            "a truncated document" to whole.dropLast(3),
            "an element after the root" to "$whole<App/>",
            "text after the root" to "${whole}x",
            "two roots" to whole + "<root status_code=\"200\"/>",
            "not XML" to "hello",
        ).forEach { (case, xml) ->
            assertEquals(case, fixtures.refused(MoonlightAppListRefusal.MalformedXml), fixtures.parse(xml))
        }
        assertEquals("whitespace and a comment after the root are allowed", listOf(MoonlightAppObservation(1, "A")),
            fixtures.apps("$whole\n<!-- end -->\n"))
    }

    @Test fun theApplicationCountIsBounded() {
        val apps = (1..1025).map { fixtures.app("$it", "Game $it") }
        assertEquals("1024 applications are accepted", 1024,
            fixtures.apps(fixtures.doc(*apps.take(1024).toTypedArray())).size)
        assertEquals("the 1025th application refuses", fixtures.refused(MoonlightAppListRefusal.TooManyApps),
            fixtures.parse(fixtures.doc(*apps.toTypedArray())))
    }

    @Test fun theDepthIsBounded() {
        val eight = "<a>".repeat(7) + "</a>".repeat(7)
        assertEquals("the root plus seven nested levels is accepted", emptyList<MoonlightAppObservation>(),
            fixtures.apps(fixtures.doc(eight)))
        assertEquals("a ninth level refuses", fixtures.refused(MoonlightAppListRefusal.TooDeep),
            fixtures.parse(fixtures.doc("<a>".repeat(8) + "</a>".repeat(8))))
    }

    @Test fun theElementCountIsBounded() {
        assertEquals("the root plus 8191 elements is accepted", emptyList<MoonlightAppObservation>(),
            fixtures.apps(fixtures.doc("<x/>".repeat(8191))))
        assertEquals("the 8193rd element refuses", fixtures.refused(MoonlightAppListRefusal.TooManyElements),
            fixtures.parse(fixtures.doc("<x/>".repeat(8192))))
    }

    @Test fun attributesAreBounded() {
        fun rootWith(extra: Int) = "<root status_code=\"200\"" + (1..extra).joinToString("") { " a$it=\"v\"" } + "/>"
        assertEquals("sixteen attributes are accepted", emptyList<MoonlightAppObservation>(),
            fixtures.apps(rootWith(15)))
        assertEquals("a seventeenth attribute refuses", fixtures.refused(MoonlightAppListRefusal.TooManyAttributes),
            fixtures.parse(rootWith(16)))
        assertEquals("a 1024-character value is accepted", emptyList<MoonlightAppObservation>(),
            fixtures.apps(fixtures.doc("<x v=\"${"a".repeat(1024)}\"/>")))
        assertEquals("a 1025-character value refuses", fixtures.refused(MoonlightAppListRefusal.AttributeTooLong),
            fixtures.parse(fixtures.doc("<x v=\"${"a".repeat(1025)}\"/>")))
    }

    @Test fun titleAndIdLengthsAreBounded() {
        assertEquals("a 512-unit title is accepted", listOf(MoonlightAppObservation(1, "é".repeat(512))),
            fixtures.apps(fixtures.doc(fixtures.app("1", "é".repeat(512)))))
        assertEquals("a 513-unit title refuses", fixtures.refused(MoonlightAppListRefusal.TitleTooLong),
            fixtures.parse(fixtures.doc(fixtures.app("1", "A".repeat(513)))))
        assertEquals("a ten-digit ID is accepted", listOf(MoonlightAppObservation(1234567890, "A")),
            fixtures.apps(fixtures.doc(fixtures.app("1234567890", "A"))))
    }
}
