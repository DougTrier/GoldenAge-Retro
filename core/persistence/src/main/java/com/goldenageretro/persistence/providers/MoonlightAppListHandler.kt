/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.ext.LexicalHandler
import org.xml.sax.helpers.DefaultHandler

private const val ROOT = "root"
private const val APP = "App"
private const val ID = "ID"
private const val TITLE = "AppTitle"
private const val XMLNS = "xmlns"
private const val STATUS_CODE = "status_code"
private const val STATUS_OK = "200"
private const val MAX_APPS = 1024
private const val MAX_DEPTH = 8
private const val MAX_ELEMENT_STARTS = 8192
private const val MAX_ATTRIBUTES = 16
private const val MAX_ATTRIBUTE_CHARS = 1024
private const val MAX_ID_CHARS = 10
private const val MAX_TITLE_CHARS = 512
private val XML_WHITESPACE = setOf(' ', '\t', '\n', '\r')

/** Stops SAX at the first refusal; carries only the reason, never response text. */
internal class MoonlightAppListRejection(val reason: MoonlightAppListRefusal) :
    SAXException("Moonlight application list refused: $reason")

private fun refuse(reason: MoonlightAppListRefusal): Nothing = throw MoonlightAppListRejection(reason)

/**
 * SECURITY (INV-14/48/49/117): registered as the reader's lexical handler so a document type declaration is refused
 * as soon as the parser reports it, before any entity is declared or expanded. Every other lexical event is inert.
 */
internal object DtdRefusingLexicalHandler : LexicalHandler {
    override fun startDTD(name: String?, publicId: String?, systemId: String?) {
        refuse(MoonlightAppListRefusal.DoctypeRejected)
    }

    override fun endDTD() = Unit

    override fun startEntity(name: String?) = Unit

    override fun endEntity(name: String?) = Unit

    override fun startCDATA() = Unit

    override fun endCDATA() = Unit

    override fun comment(ch: CharArray?, start: Int, length: Int) = Unit
}

/** Element-count, depth, attribute and namespace admission, checked before an element is entered. */
private class MoonlightElementBounds {
    private var starts = 0

    fun admit(qName: String, attributes: Attributes, openDepth: Int) {
        if (starts == MAX_ELEMENT_STARTS) refuse(MoonlightAppListRefusal.TooManyElements)
        starts++
        if (openDepth == MAX_DEPTH) refuse(MoonlightAppListRefusal.TooDeep)
        if (attributes.length > MAX_ATTRIBUTES) refuse(MoonlightAppListRefusal.TooManyAttributes)
        val names = listOf(qName) + (0 until attributes.length).map { attributes.getQName(it) }
        if (names.any { ':' in it || it == XMLNS }) refuse(MoonlightAppListRefusal.NamespaceRejected)
        if ((0 until attributes.length).any { attributes.getValue(it).length > MAX_ATTRIBUTE_CHARS }) {
            refuse(MoonlightAppListRefusal.AttributeTooLong)
        }
    }
}

/** Field value rules: the canonical GameStream ID and the exact observed label. */
private object MoonlightAppFields {
    /** Positive ASCII decimal Int with no sign, whitespace, leading zero or other digit system. */
    fun canonicalId(value: String): Int {
        val canonical = value.isNotEmpty() && value.first() != '0' && value.all { it in '0'..'9' }
        return value.takeIf { canonical }?.toIntOrNull() ?: refuse(MoonlightAppListRefusal.InvalidId)
    }

    /** Exact text, or null when blank; illegal controls and malformed surrogates refuse the whole response. */
    fun observedLabel(value: String): String? {
        if (!legalTitle(value)) refuse(MoonlightAppListRefusal.IllegalTitleCharacter)
        return value.takeUnless { it.isBlank() }
    }

    /** XML whitespace is legal; every other C0 control, DEL, C1 control or unpaired surrogate is not. */
    private fun legalTitle(value: String): Boolean {
        var index = 0
        var legal = true
        while (legal && index < value.length) {
            val unit = value[index]
            legal = when {
                unit.isHighSurrogate() -> index + 1 < value.length && value[index + 1].isLowSurrogate()
                unit.isLowSurrogate() -> false
                else -> !unit.isISOControl() || unit in XML_WHITESPACE
            }
            index += if (unit.isHighSurrogate()) 2 else 1
        }
        return legal
    }
}

/**
 * Strict GameStream `applist` schema: one `root` whose `status_code` is exactly 200, `App` records as its direct
 * children, and exactly one `ID` and one `AppTitle` as direct children of each App. Unknown non-namespaced elements
 * are skipped, never interpreted. Every bound is enforced before anything is stored or the parser descends; field
 * text is appended exactly across arbitrary SAX splits, the bound checked before each append.
 *
 * SECURITY: entity resolution is refused rather than answered with null, recoverable errors refuse, and nothing in the
 * response is executed, fetched or logged. The DTD refusal is [DtdRefusingLexicalHandler].
 */
internal class MoonlightAppListHandler : DefaultHandler() {
    private enum class Frame { Root, App, Id, Title, Extension }

    private val frames = ArrayDeque<Frame>()
    private val bounds = MoonlightElementBounds()
    private val apps = mutableListOf<MoonlightAppObservation>()
    private val seenIds = mutableSetOf<Int>()
    private val text = StringBuilder()
    private var appStarts = 0
    private var appId: Int? = null
    private var appTitleSeen = false
    private var appLabel: String? = null

    /** The applications observed so far, in response order; meaningful only after a parse completed. */
    fun observedApps(): List<MoonlightAppObservation> = apps.toList()

    override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
        bounds.admit(qName, attributes, frames.size)
        val parent = frames.lastOrNull()
        val frame = when {
            parent == null -> openRoot(qName, attributes)
            qName == ROOT -> refuse(MoonlightAppListRefusal.NestedField)
            parent == Frame.Id || parent == Frame.Title -> refuse(MoonlightAppListRefusal.NestedField)
            qName == APP -> if (parent == Frame.Root) openApp() else refuse(MoonlightAppListRefusal.NestedField)
            qName == ID || qName == TITLE ->
                if (parent == Frame.App) openField(qName) else refuse(MoonlightAppListRefusal.NestedField)
            else -> Frame.Extension
        }
        frames.addLast(frame)
    }

    override fun endElement(uri: String?, localName: String?, qName: String) {
        when (frames.removeLast()) {
            Frame.Id -> appId = MoonlightAppFields.canonicalId(text.toString())
            Frame.Title -> appLabel = MoonlightAppFields.observedLabel(text.toString())
            Frame.App -> closeApp()
            Frame.Root, Frame.Extension -> Unit
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        when (frames.lastOrNull()) {
            Frame.Id -> appendField(ch, start, length, MAX_ID_CHARS, MoonlightAppListRefusal.IdTooLong)
            Frame.Title -> appendField(ch, start, length, MAX_TITLE_CHARS, MoonlightAppListRefusal.TitleTooLong)
            Frame.Root, Frame.App ->
                if ((start until start + length).any { ch[it] !in XML_WHITESPACE }) {
                    refuse(MoonlightAppListRefusal.UnexpectedText)
                }
            Frame.Extension, null -> Unit
        }
    }

    /** Recoverable parser errors are refusals too; nothing is skipped silently. */
    override fun error(e: SAXParseException) {
        refuse(MoonlightAppListRefusal.MalformedXml)
    }

    /** Never answered with null: an inherited default would mean "resolve it yourself". */
    override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
        refuse(MoonlightAppListRefusal.EntityResolutionDenied)

    private fun openRoot(qName: String, attributes: Attributes): Frame {
        if (qName != ROOT) refuse(MoonlightAppListRefusal.WrongRoot)
        when (attributes.getValue(STATUS_CODE)) {
            null -> refuse(MoonlightAppListRefusal.StatusMissing)
            STATUS_OK -> Unit
            else -> refuse(MoonlightAppListRefusal.StatusNotOk)
        }
        return Frame.Root
    }

    private fun openApp(): Frame {
        if (appStarts == MAX_APPS) refuse(MoonlightAppListRefusal.TooManyApps)
        appStarts++
        appId = null
        appTitleSeen = false
        appLabel = null
        return Frame.App
    }

    /**
     * A first ID either set [appId] when it closed or already refused the response, and a field cannot open inside a
     * field, so a non-null [appId] means a repeated ID. A title is marked when it opens.
     */
    private fun openField(qName: String): Frame {
        val repeated = if (qName == ID) appId != null else appTitleSeen
        if (repeated) refuse(MoonlightAppListRefusal.RepeatedField)
        text.setLength(0)
        return if (qName == ID) {
            Frame.Id
        } else {
            appTitleSeen = true
            Frame.Title
        }
    }

    /** Exact accumulation across arbitrary SAX splits; the bound is checked before appending. */
    private fun appendField(ch: CharArray, start: Int, length: Int, limit: Int, refusal: MoonlightAppListRefusal) {
        if (text.length + length > limit) refuse(refusal)
        text.appendRange(ch, start, start + length)
    }

    private fun closeApp() {
        val id = appId ?: refuse(MoonlightAppListRefusal.MissingId)
        if (!appTitleSeen) refuse(MoonlightAppListRefusal.MissingTitle)
        if (!seenIds.add(id)) refuse(MoonlightAppListRefusal.DuplicateId)
        apps += MoonlightAppObservation(id, appLabel)
    }
}
