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
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXNotRecognizedException
import org.xml.sax.SAXNotSupportedException
import org.xml.sax.XMLReader

/**
 * Refuses every entity resolution; it never returns null, which SAX treats as "resolve it yourself".
 *
 * SECURITY: deliberately only [EntityResolver]. Some parsers call `EntityResolver2.getExternalSubset` even for
 * documents without a DOCTYPE, where denying would refuse valid input and returning null would be the forbidden null
 * fallback. Document types are refused before parsing and again by [DtdRefusingLexicalHandler], so no external subset
 * is ever wanted.
 */
internal object DenyingEntityResolver : EntityResolver {
    override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
        throw MoonlightAppListRejection(MoonlightAppListRefusal.EntityResolutionDenied)
}

/** A configured reader, or the secure-setup step that could not be installed. */
internal sealed interface MoonlightReaderSetup {
    data class Ready(val reader: XMLReader) : MoonlightReaderSetup
    data class Unavailable(val stage: MoonlightXmlSetupStage) : MoonlightReaderSetup
}

/**
 * Builds the platform's standard SAX reader (JDK Xerces on the JVM, Expat on Android) with every required protection
 * installed on the actual [XMLReader]. Nothing changes global system properties, and no XInclude or validation is
 * requested. Native Android feature support is a separate device gate, not inferred from the JVM (INV-14/48/49/117).
 */
internal object MoonlightXmlReaders {
    private const val EXTERNAL_GENERAL = "http://xml.org/sax/features/external-general-entities"
    private const val EXTERNAL_PARAMETER = "http://xml.org/sax/features/external-parameter-entities"
    private const val LEXICAL_HANDLER = "http://xml.org/sax/properties/lexical-handler"

    /** The platform reader; a factory failure is [MoonlightXmlSetupStage.Factory]. Errors are never caught. */
    fun platformReader(): XMLReader = SAXParserFactory.newInstance().apply {
        isNamespaceAware = false
        isValidating = false
    }.newSAXParser().xmlReader

    /** Creates a reader with [newReader] and configures it, mapping only the specific setup exceptions. */
    fun create(handler: MoonlightAppListHandler, newReader: () -> XMLReader): MoonlightReaderSetup {
        // A factory that cannot build a reader is reported as Factory; its exception carries no response data.
        val reader = try {
            newReader()
        } catch (_: ParserConfigurationException) {
            null
        } catch (_: SAXException) {
            null
        }
        return when (reader) {
            null -> MoonlightReaderSetup.Unavailable(MoonlightXmlSetupStage.Factory)
            else -> configure(reader, handler)?.let { MoonlightReaderSetup.Unavailable(it) }
                ?: MoonlightReaderSetup.Ready(reader)
        }
    }

    /**
     * Installs, in order: no external general entities, no external parameter entities, the lexical handler that
     * refuses a DTD, then the content/error handlers and the denying resolver. Returns the first step the reader
     * rejected, or null when every protection is installed; after a rejection nothing further is configured.
     */
    fun configure(reader: XMLReader, handler: MoonlightAppListHandler): MoonlightXmlSetupStage? {
        var stage = MoonlightXmlSetupStage.ExternalGeneralEntities
        return try {
            reader.setFeature(EXTERNAL_GENERAL, false)
            stage = MoonlightXmlSetupStage.ExternalParameterEntities
            reader.setFeature(EXTERNAL_PARAMETER, false)
            stage = MoonlightXmlSetupStage.LexicalHandler
            reader.setProperty(LEXICAL_HANDLER, DtdRefusingLexicalHandler)
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = DenyingEntityResolver
            null
        } catch (_: SAXNotRecognizedException) {
            stage
        } catch (_: SAXNotSupportedException) {
            stage
        }
    }
}
