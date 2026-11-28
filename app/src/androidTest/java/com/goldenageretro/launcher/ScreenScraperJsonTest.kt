/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.ScreenScraperClient
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bounded JSON nesting in ScreenScraper answers (baseline 123; INV-09/48/90): before Android's JSONObject reads an
 * answer, the client admits at most 64 open objects and arrays at once, the root included, counted the way Android's
 * own JSONTokener reads the text, so strings, comments and unquoted literals hide nothing and count nothing, and text
 * after the first root is ignored as before. Every case is finite and nests at most 65 deep: no stack is ever
 * exhausted. Synthetic answers only, through the real response consumer on a test-owned connection; no network.
 */
@RunWith(AndroidJUnit4::class)
class ScreenScraperJsonTest {
    /** [n] nested arrays around [inner]. */
    private fun arrays(n: Int, inner: String = "1") = "[".repeat(n) + inner + "]".repeat(n)

    /** [n] nested objects, each `{"a": … }`, around [inner]. */
    private fun objects(n: Int, inner: String = "1") = """{"a":""".repeat(n) + inner + "}".repeat(n)

    /** [n] containers alternating object and array, an object first, around [inner]. */
    private fun mixed(n: Int, inner: String = "1"): String {
        val open = StringBuilder()
        val close = StringBuilder()
        for (level in 0 until n) {
            if (level % 2 == 0) { open.append("""{"a":"""); close.insert(0, "}") }
            else { open.append("["); close.insert(0, "]") }
        }
        return "$open$inner$close"
    }

    private fun parse(text: String): JSONObject = try {
        ScreenScraperJson.parseObject(text)
    } catch (failure: JSONException) {
        throw AssertionError("Expected the finite JSON positive control to be admitted", failure)
    }
    private fun refused(text: String): Throwable? =
        runCatching { ScreenScraperJson.parseObject(text) }.exceptionOrNull()
    private fun assertRefused(text: String) {
        val failure = refused(text)
        assertTrue("refused as unreadable JSON: $failure", failure is JSONException)
    }

    /** Follows [levels] nested arrays from [array] and gives the innermost one. */
    private fun innermost(array: JSONArray, levels: Int): JSONArray =
        (1..levels).fold(array) { inner, _ -> inner.getJSONArray(0) }

    // Depth.

    @Test fun anEmptyObjectIsRead() {
        assertEquals(0, parse("{}").length())
        assertEquals(0, parse(" \n\t{ } ").length())
    }

    @Test fun theRootAndSixtyThreeArraysAreSixtyFourAndRead() {
        val json = parse("""{"a":${arrays(63, "42")}}""")
        assertEquals(42, innermost(json.getJSONArray("a"), 62).getInt(0))
    }

    @Test fun theRootAndSixtyFourArraysAreSixtyFiveAndRefused() {
        assertRefused("""{"a":${arrays(64)}}""")
    }

    @Test fun sixtyFourNestedObjectsAreRead() {
        var json = parse(objects(64, "\"deep\""))
        repeat(63) { json = json.getJSONObject("a") }
        assertEquals("deep", json.getString("a"))
    }

    @Test fun sixtyFiveNestedObjectsAreRefused() {
        assertRefused(objects(65))
    }

    @Test fun sixtyFourMixedContainersAreRead() {
        var value: Any = parse(mixed(64, "7"))
        repeat(64) {
            val current = value
            value = if (current is JSONObject) current.get("a") else (current as JSONArray).get(0)
        }
        assertEquals(7, value)
    }

    @Test fun sixtyFiveMixedContainersAreRefused() {
        assertRefused(mixed(65))
    }

    @Test fun manyShallowSiblingArraysAreRead() {
        val json = parse("""{"a":[${List(5_000) { "[1,[2]]" }.joinToString(",")}]}""")
        assertEquals(5_000, json.getJSONArray("a").length())
        assertEquals(2, json.getJSONArray("a").getJSONArray(4_999).getJSONArray(1).getInt(0))
    }

    @Test fun manyShallowSiblingObjectsAreRead() {
        val json = parse("""{"a":[${List(5_000) { i -> """{"k":{"v":$i}}""" }.joinToString(",")}]}""")
        assertEquals(4_999, json.getJSONArray("a").getJSONObject(4_999).getJSONObject("k").getInt("v"))
    }

    @Test fun aTooDeepRootIsRefusedWhateverValidTextFollows() {
        assertRefused("""{"a":${arrays(64)}} {"ok":1}""")
        assertRefused(objects(65) + """ {"ok":1}""")
    }

    // Android's own lexical rules.

    @Test fun doubleQuotedBracketsCountNothing() {
        val brackets = "[{".repeat(100)
        assertEquals(brackets, parse("""{"a":"$brackets","b":${arrays(63)}}""").getString("a"))
        assertRefused("""{"a":"$brackets","b":${arrays(64)}}""")
    }

    @Test fun singleQuotedBracketsCountNothing() {
        val brackets = "{[".repeat(100)
        assertEquals(brackets, parse("{'a':'$brackets','b':${arrays(63)}}").getString("a"))
        assertRefused("{'a':'$brackets','b':${arrays(64)}}")
    }

    @Test fun anEscapedQuoteDoesNotEndAString() {
        val json = parse("""{"a":"x\"[{","b":${arrays(63)}}""")
        assertEquals("x\"[{", json.getString("a"))
        assertRefused("""{"a":"x\"[{","b":${arrays(64)}}""")
    }

    @Test fun anEscapedBackslashBeforeTheClosingQuoteEndsTheString() {
        val json = parse("""{"a":"x\\","b":[2]}""")
        assertEquals("x\\", json.getString("a"))
        assertEquals(2, json.getJSONArray("b").getInt(0))
        assertRefused("""{"a":"x\\","b":${arrays(64)}}""")
    }

    @Test fun unicodeEscapedBracketsAreTextNotStructure() {
        val json = parse("""{"a":"{[{","b":${arrays(63)}}""")
        assertEquals("{[{", json.getString("a"))
        assertRefused("""{"a":"{","b":${arrays(64)}}""")
        // The JSON escape spelling itself, built from a backslash and "u" so no tool or compiler decodes it first:
        // the answer text holds backslash-u005b and backslash-u007b, which only JSONObject turns into [ and {.
        val escape = "${'\\'}u"
        val spelled = "${escape}005b$escape" + "007b"
        assertEquals("raw JSON escapes, not brackets", 12, spelled.length)
        assertFalse(spelled.contains('[') || spelled.contains('{'))
        val escaped = parse("""{"a":"$spelled","b":${arrays(63)}}""")
        assertEquals("[{", escaped.getString("a"))
        assertRefused("""{"a":"$spelled","b":${arrays(64)}}""")
    }

    @Test fun bracketsInABlockCommentCountNothing() {
        val json = parse("""{/* ${"[{".repeat(100)} */"a":1,"b":${arrays(63)}}""")
        assertEquals(1, json.getInt("a"))
        assertRefused("""{/* [ */"a":${arrays(64)}}""")
    }

    @Test fun bracketsInASlashLineCommentEndingInLineFeedCountNothing() {
        val json = parse("{\"a\":1 // ${"[[".repeat(50)}\n,\"b\":${arrays(63)}}")
        assertEquals(1, json.getInt("a"))
        assertRefused("{\"a\":1 // [[[[\n,\"b\":${arrays(64)}}")
    }

    @Test fun bracketsInASlashLineCommentEndingInCarriageReturnCountNothing() {
        val json = parse("{\"a\":1 // ${"[[".repeat(50)}\r,\"b\":${arrays(63)}}")
        assertEquals(1, json.getInt("a"))
        assertRefused("{\"a\":1 // [[[[\r,\"b\":${arrays(64)}}")
    }

    @Test fun bracketsInAHashLineCommentEndingInLineFeedCountNothing() {
        val json = parse("{\"a\":1 # ${"{{".repeat(50)}\n,\"b\":${arrays(63)}}")
        assertEquals(1, json.getInt("a"))
        assertRefused("{\"a\":1 # {{{{\n,\"b\":${arrays(64)}}")
    }

    @Test fun bracketsInAHashLineCommentEndingInCarriageReturnCountNothing() {
        val json = parse("{\"a\":1 # ${"{{".repeat(50)}\r,\"b\":${arrays(63)}}")
        assertEquals(1, json.getInt("a"))
        assertRefused("{\"a\":1 # {{{{\r,\"b\":${arrays(64)}}")
    }

    @Test fun anInitialByteOrderMarkIsSkippedAndCounted() {
        assertEquals(1, parse("\uFEFF{\"a\":1}").getInt("a"))
        assertEquals(1, parse("\uFEFF{\"a\":${arrays(63, "1")}}").getJSONArray("a").length())
        assertRefused("\uFEFF{\"a\":${arrays(64)}}")
    }

    @Test fun unquotedKeysAndValuesStillRead() {
        val json = parse("{a:b,c:true,d:12,e:null}")
        assertEquals("b", json.getString("a"))
        assertTrue(json.getBoolean("c"))
        assertEquals(12, json.getInt("d"))
        assertTrue(json.isNull("e"))
        assertRefused("{a:${arrays(64)}}")
    }

    @Test fun singleQuotedKeysStillRead() {
        val json = parse("{'a':1,'b c':'d'}")
        assertEquals(1, json.getInt("a"))
        assertEquals("d", json.getString("b c"))
    }

    @Test fun equalsAndArrowSeparatorsStillRead() {
        val json = parse("""{"a"=1,"b"=>[2],"c"=>"{[{"}""")
        assertEquals(1, json.getInt("a"))
        assertEquals(2, json.getJSONArray("b").getInt(0))
        assertEquals("an arrow before a string hides nothing", "{[{", json.getString("c"))
        assertRefused("""{"c"=>"x","b"=>${arrays(64)}}""")
    }

    @Test fun semicolonsAndATrailingArraySeparatorStillRead() {
        val json = parse("""{"a":[1;2,];"b":3,"c":4}""")
        assertEquals(3, json.getJSONArray("a").length())
        assertEquals(2, json.getJSONArray("a").getInt(1))
        assertTrue(json.getJSONArray("a").isNull(2))
        assertEquals(3, json.getInt("b"))
        assertEquals(4, json.getInt("c"))
    }

    @Test fun aDoubleQuoteInsideAnUnquotedKeyHidesNoNesting() {
        // Android reads ke"y as one unquoted name; a quote inside it opens no string.
        assertEquals(1, parse("""{ke"y:${arrays(63)},"z":1}""").getInt("z"))
        assertEquals(1, parse("""{ke"y:${arrays(63)},"z":1}""").getJSONArray("ke\"y").length())
        assertRefused("""{ke"y:${arrays(64)},"z":1}""")
    }

    @Test fun anApostropheInsideAnUnquotedKeyHidesNoNesting() {
        assertEquals(1, parse("""{ke'y:${arrays(63)},'z':1}""").getInt("z"))
        assertRefused("""{ke'y:${arrays(64)},'z':1}""")
    }

    @Test fun textAfterTheFirstCompleteObjectIsStillIgnored() {
        val json = parse("""{"a":1}""" + arrays(65) + " " + objects(65))
        assertEquals(1, json.getInt("a"))
        assertEquals(1, json.length())
    }

    // Malformed answers stay unreadable.

    @Test fun anEmptyAnswerIsUnreadable() {
        assertRefused("")
        assertRefused("  \n ")
    }

    @Test fun anUnclosedObjectIsUnreadable() {
        assertRefused("""{"a":1""")
    }

    @Test fun anUnclosedArrayIsUnreadable() {
        assertRefused("""{"a":[1,2""")
    }

    @Test fun anUnclosedDoubleQuoteIsUnreadable() {
        assertRefused("""{"a":"x}""")
    }

    @Test fun anUnclosedSingleQuoteIsUnreadable() {
        assertRefused("{'a':'x}")
    }

    @Test fun anUnclosedBlockCommentIsUnreadable() {
        assertRefused("""{"a":1 /* x}""")
    }

    // Through the client's own response consumer.

    /** A finite answer body that records whether it was closed. */
    private class Body(bytes: ByteArray) : InputStream() {
        private val input = ByteArrayInputStream(bytes)
        var closed = false
            private set
        override fun read(): Int = input.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len)
        override fun close() { closed = true }
    }

    /** A test-owned connection: [code] and one body; it never touches a network. */
    private class Connection(private val code: Int, private val body: InputStream) :
        HttpsURLConnection(URL("https://${ScreenScraperClient.HOST}/api2/fixture.php")) {
        override fun getResponseCode(): Int = code
        override fun getInputStream(): InputStream =
            if (code in 200..299) body else throw IOException("fixture: no success body")
        override fun getErrorStream(): InputStream? = if (code in 200..299) null else body
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getCipherSuite(): String = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    /** The client's response consumer on one answer, counting how often its reader is called. */
    private class Answer(code: Int, text: String) {
        val body = Body(text.toByteArray(Charsets.UTF_8))
        var calls = 0
            private set
        val result: ScraperResult<String> = ScreenScraperClient.respond(Connection(code, body)) { json ->
            calls++
            json.getString("v")
        }
    }

    @Test fun aSixtyFourDeepAnswerCallsTheReaderOnce() {
        val answer = Answer(200, """{"v":"ok","d":${arrays(63)}}""")
        assertEquals(ScraperResult.Ok("ok"), answer.result)
        assertEquals(1, answer.calls)
        assertTrue(answer.body.closed)
    }

    @Test fun aSixtyFiveDeepAnswerIsUnreadableWithoutTheReader() {
        val answer = Answer(200, """{"v":"ok","d":${arrays(64)}}""")
        assertEquals(ScraperResult.Unreachable("unreadable answer"), answer.result)
        assertEquals(0, answer.calls)
        assertTrue(answer.body.closed)
    }

    @Test fun deeplyNestedObjectsInAnAnswerAreUnreadable() {
        val answer = Answer(200, """{"v":"ok","d":${objects(64)}}""")
        assertEquals(ScraperResult.Unreachable("unreadable answer"), answer.result)
        assertEquals(0, answer.calls)
    }

    @Test fun aMalformedAnswerStaysUnreadable() {
        val answer = Answer(200, """{"v":"ok","d":[1,2""")
        assertEquals(ScraperResult.Unreachable("unreadable answer"), answer.result)
        assertEquals(0, answer.calls)
    }

    @Test fun aRefusalIsStillReadAsPlainText() {
        val text = "synthetic refusal " + arrays(65)
        assertEquals(ScraperResult.Refused(429, text.take(200)), Answer(429, text).result)
        assertEquals(ScraperResult.WrongLogin, Answer(401, arrays(65)).result)
    }

    @Test fun aRefusedAnswerExposesNoneOfItsText() {
        val canary = "zq-json-secret-canary-4b7"
        val text = """{"v":"$canary","d":${arrays(64, "\"$canary\"")}}"""
        val answer = Answer(200, text)
        assertEquals(ScraperResult.Unreachable("unreadable answer"), answer.result)
        assertFalse(answer.result.toString().contains(canary))
        val failure = refused(text)
        assertTrue("$failure", failure is JSONException)
        assertFalse("the refusal names no input", failure?.message.orEmpty().contains(canary))
    }
}
