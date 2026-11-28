/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.XMLReader

private const val BOM_BYTES = 3
private const val BOM_CHAR = '\uFEFF'
private const val DOCTYPE = "<!DOCTYPE"
private const val XML_DECLARATION = "<?xml"
private const val DECLARATION_END = "?>"
private const val UTF_8 = "UTF-8"
private val ENCODING = Regex("""encoding\s*=\s*(["'])(.*?)\1""")
private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

/**
 * Parses one complete, bounded GameStream `applist` response body for a caller-proved [MoonlightHostFence].
 *
 * The bytes are data only: they never establish host trust, pairing, authentication, current source identity or launch
 * authority, and nothing in them is executed, fetched or logged. The caller must authenticate the source and re-check
 * its fences after reading. Input is decoded strictly and parsed from an owned string; no URI reaches the parser.
 */
object MoonlightAppListParser {
    /** Admission bound on the response body; an admission limit, not a measured protocol size. */
    const val MAX_RESPONSE_BYTES = 262_144

    /** Parses [response] with the platform's secure SAX reader. */
    fun parse(host: MoonlightHostFence, response: ByteArray): MoonlightAppListResult =
        parse(host, response, MoonlightXmlReaders::platformReader)

    /** As [parse], with the reader supplied by [newReader]; a reader that rejects a protection is never used. */
    internal fun parse(
        host: MoonlightHostFence,
        response: ByteArray,
        newReader: () -> XMLReader,
    ): MoonlightAppListResult =
        when (val input = preflight(response)) {
            is Preflight.Refused -> MoonlightAppListResult.Refused(input.reason)
            is Preflight.Text -> {
                val handler = MoonlightAppListHandler()
                when (val setup = MoonlightXmlReaders.create(handler, newReader)) {
                    is MoonlightReaderSetup.Unavailable -> MoonlightAppListResult.ParserUnavailable(setup.stage)
                    is MoonlightReaderSetup.Ready -> run(setup.reader, handler, host, input.value)
                }
            }
        }

    private sealed interface Preflight {
        data class Text(val value: String) : Preflight
        data class Refused(val reason: MoonlightAppListRefusal) : Preflight
    }

    /**
     * Size is checked before the owned copy and decoding. One UTF-8 BOM is accepted; strict UTF-8, an absent or UTF-8
     * encoding declaration, and no literal `<!DOCTYPE` anywhere (a conservative refusal that also covers comments and
     * CDATA, at some availability cost) are required before any parser sees the text.
     */
    private fun preflight(response: ByteArray): Preflight {
        val owned = if (response.size in 1..MAX_RESPONSE_BYTES) response.copyOf() else ByteArray(0)
        val body = if (owned.startsWith(UTF8_BOM)) owned.copyOfRange(BOM_BYTES, owned.size) else owned
        val text = if (owned.isEmpty()) null else decodeStrict(body)
        return when {
            response.isEmpty() -> Preflight.Refused(MoonlightAppListRefusal.EmptyInput)
            response.size > MAX_RESPONSE_BYTES -> Preflight.Refused(MoonlightAppListRefusal.InputTooLarge)
            text == null -> Preflight.Refused(MoonlightAppListRefusal.MalformedUtf8)
            text.startsWith(BOM_CHAR) -> Preflight.Refused(MoonlightAppListRefusal.MalformedXml)
            !supportedEncoding(text) -> Preflight.Refused(MoonlightAppListRefusal.UnsupportedEncoding)
            text.contains(DOCTYPE, ignoreCase = true) -> Preflight.Refused(MoonlightAppListRefusal.DoctypeRejected)
            else -> Preflight.Text(text)
        }
    }

    /** Only specific parser and input failures become refusals; Errors and cancellation are never caught. */
    private fun run(
        reader: XMLReader,
        handler: MoonlightAppListHandler,
        host: MoonlightHostFence,
        text: String,
    ): MoonlightAppListResult = try {
        reader.parse(InputSource(StringReader(text)))
        MoonlightAppListResult.Observed(MoonlightAppListObservation(host, handler.observedApps()))
    } catch (rejection: MoonlightAppListRejection) {
        MoonlightAppListResult.Refused(rejection.reason)
    } catch (_: SAXException) {
        MoonlightAppListResult.Refused(MoonlightAppListRefusal.MalformedXml)
    } catch (_: IOException) {
        MoonlightAppListResult.Refused(MoonlightAppListRefusal.UnreadableInput)
    }

    /** No declaration, or a declaration without encoding, or one naming UTF-8 in any letter case. */
    private fun supportedEncoding(text: String): Boolean {
        val declaration = if (text.startsWith(XML_DECLARATION)) {
            text.substring(0, text.indexOf(DECLARATION_END).takeIf { it >= 0 } ?: text.length)
        } else {
            ""
        }
        val declared = ENCODING.find(declaration)?.groupValues?.get(2)
        return declared == null || declared.equals(UTF_8, ignoreCase = true)
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    /** Coder results, not exceptions, report malformed input; UTF-8 never needs more UTF-16 units than bytes. */
    private fun decodeStrict(bytes: ByteArray): String? {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes)
        val output = CharBuffer.allocate(bytes.size)
        val complete = !decoder.decode(input, output, true).isError && !decoder.flush(output).isError &&
            !input.hasRemaining()
        // The statement form keeps Buffer.flip's older non-covariant return out of the expression.
        output.flip()
        return if (complete) output.toString() else null
    }
}
