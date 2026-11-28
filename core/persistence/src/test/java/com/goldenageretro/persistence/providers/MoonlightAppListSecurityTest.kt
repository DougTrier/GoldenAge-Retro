/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import javax.xml.parsers.ParserConfigurationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.xml.sax.ContentHandler
import org.xml.sax.DTDHandler
import org.xml.sax.EntityResolver
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXNotRecognizedException
import org.xml.sax.SAXNotSupportedException
import org.xml.sax.SAXParseException
import org.xml.sax.XMLReader
import org.xml.sax.ext.EntityResolver2

private const val EXTERNAL_GENERAL = "http://xml.org/sax/features/external-general-entities"
private const val EXTERNAL_PARAMETER = "http://xml.org/sax/features/external-parameter-entities"
private const val LEXICAL_HANDLER = "http://xml.org/sax/properties/lexical-handler"

/**
 * Test-owned XMLReader standing in for a platform reader: it records every setting and refuses [rejectAt] with
 * [rejection]. Its parse only counts calls, so any parse after a refused protection is visible.
 */
private class RecordingReader(
    private val rejectAt: String? = null,
    private val rejection: (String) -> SAXException = { SAXNotSupportedException(it) },
) : XMLReader {
    val features = linkedMapOf<String, Boolean>()
    val properties = linkedMapOf<String, Any?>()
    var parseCalls = 0
    // Field names differ from the XMLReader accessors so no generated member can clash with them.
    private var resolverSet: EntityResolver? = null
    private var dtdSet: DTDHandler? = null
    private var contentSet: ContentHandler? = null
    private var errorSet: ErrorHandler? = null

    override fun getFeature(name: String): Boolean = features[name] ?: false

    override fun setFeature(name: String, value: Boolean) {
        if (name == rejectAt) throw rejection(name)
        features[name] = value
    }

    override fun getProperty(name: String): Any? = properties[name]

    override fun setProperty(name: String, value: Any?) {
        if (name == rejectAt) throw rejection(name)
        properties[name] = value
    }

    override fun setEntityResolver(resolver: EntityResolver?) {
        resolverSet = resolver
    }

    override fun getEntityResolver(): EntityResolver? = resolverSet

    override fun setDTDHandler(handler: DTDHandler?) {
        dtdSet = handler
    }

    override fun getDTDHandler(): DTDHandler? = dtdSet

    override fun setContentHandler(handler: ContentHandler?) {
        contentSet = handler
    }

    override fun getContentHandler(): ContentHandler? = contentSet

    override fun setErrorHandler(handler: ErrorHandler?) {
        errorSet = handler
    }

    override fun getErrorHandler(): ErrorHandler? = errorSet

    override fun parse(input: InputSource?) {
        parseCalls++
    }

    override fun parse(systemId: String?) {
        parseCalls++
    }
}

/**
 * DTD, entity and setup defenses. DTD fixtures use only a harmless INTERNAL entity or an unresolvable `urn:` system
 * identifier; no file, URL, server or expansion bomb is referenced. JVM evidence only: Android Expat support is a
 * separate native gate.
 */
class MoonlightAppListSecurityTest {
    private val fixtures = MoonlightFixtures
    private val valid = fixtures.doc(fixtures.app("1", "A")).toByteArray(Charsets.UTF_8)

    @Test fun aHarmlessInternalEntityDoctypeIsRefused() {
        val xml = "<?xml version=\"1.0\"?><!DOCTYPE root [<!ENTITY t \"Harmless\">]>" +
            "<root status_code=\"200\"><App><ID>1</ID><AppTitle>&t;</AppTitle></App></root>"
        assertEquals("an internal-entity DTD is refused, not expanded",
            fixtures.refused(MoonlightAppListRefusal.DoctypeRejected), fixtures.parse(xml))
    }

    @Test fun doctypeVariantsAreRefusedConservatively() {
        mapOf(
            "an external DTD" to "<!DOCTYPE root SYSTEM \"urn:goldenage:test:no-resource\"><root status_code=\"200\"/>",
            "a lowercase doctype" to "<!doctype root><root status_code=\"200\"/>",
            "doctype text in a comment" to "<!-- <!DOCTYPE note --><root status_code=\"200\"/>",
            "doctype text in a title" to fixtures.doc(fixtures.app("1", "<![CDATA[<!DOCTYPE]]>")),
        ).forEach { (case, xml) ->
            assertEquals(case, fixtures.refused(MoonlightAppListRefusal.DoctypeRejected), fixtures.parse(xml))
        }
    }

    @Test fun theLexicalHandlerRefusesADtd() {
        val refusal = assertThrows("the lexical handler refuses a DTD", MoonlightAppListRejection::class.java) {
            DtdRefusingLexicalHandler.startDTD("root", null, "urn:goldenage:test:no-resource")
        }
        assertEquals("a reported DTD is refused by the lexical handler", MoonlightAppListRefusal.DoctypeRejected,
            refusal.reason)
    }

    @Test fun everyEntityResolutionIsDeniedAndNeverNull() {
        listOf<Pair<String?, String?>>(null to "urn:goldenage:test:no-resource", "-//Test//EN" to null, null to null)
            .forEach { (publicId, systemId) ->
                val refusal = assertThrows("the resolver throws for $publicId/$systemId",
                    MoonlightAppListRejection::class.java) { DenyingEntityResolver.resolveEntity(publicId, systemId) }
                assertEquals("the resolver denies $publicId/$systemId", MoonlightAppListRefusal.EntityResolutionDenied,
                    refusal.reason)
            }
        val inherited = assertThrows("the handler's inherited resolver throws", MoonlightAppListRejection::class.java) {
            MoonlightAppListHandler().resolveEntity(null, "urn:goldenage:test:no-resource")
        }
        assertEquals("the handler's inherited resolver also denies", MoonlightAppListRefusal.EntityResolutionDenied,
            inherited.reason)
        val resolver: EntityResolver = DenyingEntityResolver
        assertFalse("no EntityResolver2 entry point exists to fall back through", resolver is EntityResolver2)
    }

    @Test fun everyProtectionIsInstalledOnTheActualReader() {
        val reader = RecordingReader()
        val handler = MoonlightAppListHandler()
        assertNull("every protection is installed", MoonlightXmlReaders.configure(reader, handler))
        assertEquals("external entities are disabled on the reader",
            mapOf(EXTERNAL_GENERAL to false, EXTERNAL_PARAMETER to false), reader.features)
        assertSame("the DTD-refusing lexical handler is registered", DtdRefusingLexicalHandler,
            reader.properties[LEXICAL_HANDLER])
        assertSame("the handler receives content", handler, reader.getContentHandler())
        assertSame("the handler receives errors", handler, reader.getErrorHandler())
        assertSame("the denying resolver is installed", DenyingEntityResolver, reader.getEntityResolver())
    }

    @Test fun eachRejectedProtectionIsParserUnavailableAndNeverParses() {
        mapOf(
            EXTERNAL_GENERAL to MoonlightXmlSetupStage.ExternalGeneralEntities,
            EXTERNAL_PARAMETER to MoonlightXmlSetupStage.ExternalParameterEntities,
            LEXICAL_HANDLER to MoonlightXmlSetupStage.LexicalHandler,
        ).forEach { (key, stage) ->
            listOf<(String) -> SAXException>({ SAXNotSupportedException(it) }, { SAXNotRecognizedException(it) })
                .forEach { rejection ->
                    val reader = RecordingReader(key, rejection)
                    assertEquals("a reader refusing $key is unavailable",
                        MoonlightAppListResult.ParserUnavailable(stage),
                        MoonlightAppListParser.parse(fixtures.host, valid) { reader })
                    assertEquals("the unprotected reader never parses ($key)", 0, reader.parseCalls)
                    assertNull("nothing further is configured after $key", reader.getContentHandler())
                }
        }
    }

    @Test fun aFactoryFailureIsParserUnavailable() {
        assertEquals("a parser configuration failure is unavailable",
            MoonlightAppListResult.ParserUnavailable(MoonlightXmlSetupStage.Factory),
            MoonlightAppListParser.parse(fixtures.host, valid) { throw ParserConfigurationException("no SAX") })
        assertEquals("a SAX factory failure is unavailable",
            MoonlightAppListResult.ParserUnavailable(MoonlightXmlSetupStage.Factory),
            MoonlightAppListParser.parse(fixtures.host, valid) { throw SAXException("no reader") })
    }

    @Test fun theJvmPlatformReaderAcceptsEveryProtection() {
        assertNull("the JVM reader accepts every required protection",
            MoonlightXmlReaders.configure(MoonlightXmlReaders.platformReader(), MoonlightAppListHandler()))
        assertEquals("and parses a valid list with it", listOf(MoonlightAppObservation(1, "A")),
            fixtures.observed(MoonlightAppListParser.parse(fixtures.host, valid)).apps)
    }

    @Test fun namespacesAreRefused() {
        mapOf(
            "a default namespace" to "<root xmlns=\"urn:x\" status_code=\"200\"/>",
            "a prefixed element" to fixtures.doc("<g:App xmlns:g=\"urn:x\"><ID>1</ID><AppTitle>A</AppTitle></g:App>"),
            "a prefixed attribute" to "<root status_code=\"200\" xml:lang=\"en\"/>",
        ).forEach { (case, xml) ->
            assertEquals(case, fixtures.refused(MoonlightAppListRefusal.NamespaceRejected), fixtures.parse(xml))
        }
    }

    @Test fun recoverableParserErrorsAreRefusals() {
        val refusal = assertThrows("a recoverable error throws", MoonlightAppListRejection::class.java) {
            MoonlightAppListHandler().error(SAXParseException("recoverable", null))
        }
        assertEquals("a recoverable error is not skipped", MoonlightAppListRefusal.MalformedXml, refusal.reason)
    }

    @Test fun aRefusalCarriesNoResponseText() {
        val result = fixtures.parse(fixtures.doc(fixtures.app("7", "SECRET-TITLE"), fixtures.app("7", "SECRET-TITLE")))
        assertEquals("only the reason is reported", fixtures.refused(MoonlightAppListRefusal.DuplicateId), result)
        assertFalse("no response text is carried", result.toString().contains("SECRET"))
    }
}
