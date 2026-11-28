/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xml.sax.helpers.AttributesImpl

/** Shared fixtures: hand-written GameStream-shaped responses for one caller-proved host. No host is contacted. */
internal object MoonlightFixtures {
    val host = MoonlightHostFence(UUID(0, 42), 5, 9)

    fun parse(xml: String): MoonlightAppListResult = MoonlightAppListParser.parse(host, xml.toByteArray(Charsets.UTF_8))

    fun app(id: String, title: String) = "<App><AppTitle>$title</AppTitle><ID>$id</ID></App>"

    fun doc(vararg apps: String) =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><root status_code=\"200\">${apps.joinToString("")}</root>"

    fun refused(reason: MoonlightAppListRefusal) = MoonlightAppListResult.Refused(reason)

    fun observed(result: MoonlightAppListResult): MoonlightAppListObservation {
        assertTrue("expected an observed list, got $result", result is MoonlightAppListResult.Observed)
        return (result as MoonlightAppListResult.Observed).observation
    }

    fun apps(xml: String): List<MoonlightAppObservation> = observed(parse(xml)).apps

    fun attributes(vararg pairs: Pair<String, String>) = AttributesImpl().apply {
        pairs.forEach { (name, value) -> addAttribute("", "", name, "CDATA", value) }
    }
}

/** Schema, identity and label rules over complete responses. Model evidence only: no network, pairing or launch. */
class MoonlightAppListParserTest {
    private val fixtures = MoonlightFixtures

    @Test fun aRealSchemaListIsObservedInOrderWithItsFence() {
        val xml = """
            |<?xml version="1.0" encoding="utf-8"?>
            |<root status_code="200">
            |<App>
            |<IsHdrSupported>0</IsHdrSupported>
            |<AppTitle>Desktop</AppTitle>
            |<ID>881448767</ID>
            |</App>
            |<App>
            |<IsHdrSupported>1</IsHdrSupported>
            |<AppTitle>Steam Big Picture</AppTitle>
            |<ID>1093255277</ID>
            |</App>
            |</root>
            |""".trimMargin()
        val observation = fixtures.observed(fixtures.parse(xml))
        assertEquals("both applications in response order", listOf(MoonlightAppObservation(881448767, "Desktop"),
            MoonlightAppObservation(1093255277, "Steam Big Picture")), observation.apps)
        assertEquals("the caller's host fence is echoed exactly", MoonlightHostFence(UUID(0, 42), 5, 9),
            observation.host)
        assertFalse("absence is never authoritative", observation.absenceAuthoritative)
    }

    @Test fun anEmptyListIsPresenceOnly() {
        val observation = fixtures.observed(fixtures.parse(fixtures.doc()))
        assertEquals("no applications were listed", emptyList<MoonlightAppObservation>(), observation.apps)
        assertFalse("an empty list does not mean every application is gone", observation.absenceAuthoritative)
    }

    @Test fun blankTitlesBecomeNullLabels() {
        val xml = fixtures.doc(fixtures.app("1", "   "), "<App><ID>2</ID><AppTitle/></App>",
            "<App><ID>3</ID><AppTitle></AppTitle></App>", fixtures.app("4", "\t\n"))
        assertEquals("blank titles give no label", (1..4).map { MoonlightAppObservation(it, null) }, fixtures.apps(xml))
    }

    @Test fun distinctIdsMayShareATitle() {
        assertEquals("one title, two applications", listOf(MoonlightAppObservation(1, "Desktop"),
            MoonlightAppObservation(2, "Desktop")), fixtures.apps(fixtures.doc(fixtures.app("1", "Desktop"),
            fixtures.app("2", "Desktop"))))
    }

    @Test fun theLargestIntIdIsAccepted() {
        assertEquals("Int.MAX_VALUE is a valid GameStream ID", listOf(MoonlightAppObservation(Int.MAX_VALUE, "Max")),
            fixtures.apps(fixtures.doc(fixtures.app("2147483647", "Max"))))
    }

    @Test fun everyNonCanonicalIdIsRefused() {
        // "+1" precedes "-1": a non-digit ID must fail by its named assertion before any negative value is reached.
        listOf("0", "+1", "-1", "01", " 1", "1 ", "１", "٣", "2147483648", "", "1.0", "0x1").forEach {
            assertEquals("ID '$it' is refused", fixtures.refused(MoonlightAppListRefusal.InvalidId),
                fixtures.parse(fixtures.doc(fixtures.app(it, "Game"))))
        }
        assertEquals("an eleven-character ID stops at the bound", fixtures.refused(MoonlightAppListRefusal.IdTooLong),
            fixtures.parse(fixtures.doc(fixtures.app("12345678901", "Game"))))
    }

    @Test fun missingAndRepeatedFieldsRefuseTheWholeResponse() {
        assertEquals("an application without an ID", fixtures.refused(MoonlightAppListRefusal.MissingId),
            fixtures.parse(fixtures.doc(fixtures.app("1", "Ok"), "<App><AppTitle>No ID</AppTitle></App>")))
        assertEquals("an application without a title", fixtures.refused(MoonlightAppListRefusal.MissingTitle),
            fixtures.parse(fixtures.doc("<App><ID>1</ID></App>")))
        assertEquals("two IDs in one application", fixtures.refused(MoonlightAppListRefusal.RepeatedField),
            fixtures.parse(fixtures.doc("<App><ID>1</ID><ID>2</ID><AppTitle>A</AppTitle></App>")))
        assertEquals("two titles in one application", fixtures.refused(MoonlightAppListRefusal.RepeatedField),
            fixtures.parse(fixtures.doc("<App><ID>1</ID><AppTitle>A</AppTitle><AppTitle>B</AppTitle></App>")))
    }

    @Test fun duplicateIdsRefuseEvenWhenIdentical() {
        assertEquals("one ID listed twice identically", fixtures.refused(MoonlightAppListRefusal.DuplicateId),
            fixtures.parse(fixtures.doc(fixtures.app("7", "A"), fixtures.app("7", "A"))))
        assertEquals("one ID with two titles", fixtures.refused(MoonlightAppListRefusal.DuplicateId),
            fixtures.parse(fixtures.doc(fixtures.app("7", "A"), fixtures.app("7", "B"))))
    }

    @Test fun titlesAreKeptExactly() {
        val xml = fixtures.doc(fixtures.app("1", "A &amp; B"), fixtures.app("2", "&lt;Halo&gt;"),
            fixtures.app("3", "<![CDATA[A & <B>]]>"), fixtures.app("4", "ゲーム 😀"),
            fixtures.app("5", "  Padded  "), fixtures.app("6", "Ha<!-- note -->lo"))
        assertEquals("escapes, CDATA, Unicode, padding and split text are exact", listOf(
            MoonlightAppObservation(1, "A & B"), MoonlightAppObservation(2, "<Halo>"),
            MoonlightAppObservation(3, "A & <B>"), MoonlightAppObservation(4, "ゲーム 😀"),
            MoonlightAppObservation(5, "  Padded  "), MoonlightAppObservation(6, "Halo"),
        ), fixtures.apps(xml))
    }

    @Test fun knownFieldsMustSitExactlyWhereTheSchemaPutsThem() {
        mapOf(
            "an application inside an application" to "<App><App><ID>1</ID><AppTitle>A</AppTitle></App></App>",
            "an ID inside an extension" to "<App><Meta><ID>1</ID></Meta><ID>2</ID><AppTitle>A</AppTitle></App>",
            "an application inside an extension" to "<Group>${fixtures.app("1", "A")}</Group>",
            "an element inside a title" to "<App><ID>1</ID><AppTitle>A<b>x</b></AppTitle></App>",
            "an element inside an ID" to "<App><ID>1<x/></ID><AppTitle>A</AppTitle></App>",
            "a nested root" to "<root status_code=\"200\"/>",
            "an ID directly under the root" to "<ID>1</ID>",
        ).forEach { (case, body) ->
            assertEquals(case, fixtures.refused(MoonlightAppListRefusal.NestedField),
                fixtures.parse(fixtures.doc(body)))
        }
    }

    @Test fun theRootAndItsStatusAreExact() {
        assertEquals("a missing status refuses", fixtures.refused(MoonlightAppListRefusal.StatusMissing),
            fixtures.parse("<root>${fixtures.app("1", "A")}</root>"))
        listOf("401", " 200", "200 ", "2000").forEach {
            assertEquals("status '$it' refuses", fixtures.refused(MoonlightAppListRefusal.StatusNotOk),
                fixtures.parse("<root status_code=\"$it\">${fixtures.app("1", "A")}</root>"))
        }
        assertEquals("an error response refuses without its text",
            fixtures.refused(MoonlightAppListRefusal.StatusNotOk),
            fixtures.parse("<root status_code=\"503\" status_message=\"Host busy\"/>"))
        assertEquals("another root name refuses", fixtures.refused(MoonlightAppListRefusal.WrongRoot),
            fixtures.parse("<Root status_code=\"200\"/>"))
    }

    @Test fun unexpectedTextRefusesButWhitespaceDoesNot() {
        assertEquals("text directly in the root", fixtures.refused(MoonlightAppListRefusal.UnexpectedText),
            fixtures.parse(fixtures.doc("junk")))
        assertEquals("text directly in an application", fixtures.refused(MoonlightAppListRefusal.UnexpectedText),
            fixtures.parse(fixtures.doc("<App>junk<ID>1</ID><AppTitle>A</AppTitle></App>")))
        assertEquals("extension text is skipped", listOf(MoonlightAppObservation(1, "A")),
            fixtures.apps(fixtures.doc("<Note>anything</Note>", "<App>\n <ID>1</ID>\n <AppTitle>A</AppTitle>\n</App>")))
    }

    @Test fun illegalTitleCharactersRefuse() {
        listOf("&#x7F;", "&#x85;", "&#x9F;").forEach {
            assertEquals("title control $it refuses", fixtures.refused(MoonlightAppListRefusal.IllegalTitleCharacter),
                fixtures.parse(fixtures.doc(fixtures.app("1", "A${it}B"))))
        }
        listOf("&#x1;", "&#xD800;").forEach {
            assertEquals("XML-illegal $it is malformed", fixtures.refused(MoonlightAppListRefusal.MalformedXml),
                fixtures.parse(fixtures.doc(fixtures.app("1", "A${it}B"))))
        }
    }

    @Test fun splitCharacterCallbacksAccumulateExactly() {
        val handler = MoonlightAppListHandler()
        val chars = "xx12x3xHalox".toCharArray()
        handler.startElement("", "", "root", fixtures.attributes("status_code" to "200"))
        handler.startElement("", "", "App", fixtures.attributes())
        handler.startElement("", "", "ID", fixtures.attributes())
        handler.characters(chars, 2, 2)
        handler.characters(chars, 5, 1)
        handler.endElement("", "", "ID")
        handler.startElement("", "", "AppTitle", fixtures.attributes())
        handler.characters(chars, 7, 2)
        handler.characters(chars, 9, 1)
        handler.characters(chars, 10, 1)
        handler.endElement("", "", "AppTitle")
        handler.endElement("", "", "App")
        handler.endElement("", "", "root")
        assertEquals("split ID and title text is appended exactly", listOf(MoonlightAppObservation(123, "Halo")),
            handler.observedApps())
    }

    @Test fun aSplitTitleStopsAtTheBoundBeforeAppending() {
        val handler = MoonlightAppListHandler()
        handler.startElement("", "", "root", fixtures.attributes("status_code" to "200"))
        handler.startElement("", "", "App", fixtures.attributes())
        handler.startElement("", "", "AppTitle", fixtures.attributes())
        handler.characters(CharArray(300) { 'a' }, 0, 300)
        val refusal = assertThrows("the 513th title character throws before appending",
            MoonlightAppListRejection::class.java) { handler.characters(CharArray(213) { 'b' }, 0, 213) }
        assertEquals("the 513th title character refuses", MoonlightAppListRefusal.TitleTooLong, refusal.reason)
    }

    @Test fun observedApplicationsAreImmutable() {
        val observation = fixtures.observed(fixtures.parse(fixtures.doc(fixtures.app("1", "A"))))
        val exposed = observation.apps as MutableList<MoonlightAppObservation>
        assertThrows(UnsupportedOperationException::class.java) { exposed.add(MoonlightAppObservation(2, "B")) }
    }
}
