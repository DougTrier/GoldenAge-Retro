/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher

/**
 * The accessible names a Library card's Open and Play controls carry since baseline 282 (INV-374): the action around
 * "<n>. <release>", where n is the card's place in the list shown now and the release is the title with its source
 * label. Written from the app's own resource formats, so a localized build reads the same; the number is never taken
 * as a game's identity. Only qualifier-free labels are named here, as every Library fixture label is.
 */
internal class LibraryCardNames(private val context: Context) {
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    /** The release name a card gives [label] (with a scraped or locked [preferred] title, when it has one). */
    fun name(label: String, preferred: String? = null): String {
        val release = GameTitles.release(label, preferred)
        check(release.qualifiers == null) { "prerequisite: the fixture label $label carries no qualifiers" }
        return if (release.sourceLabel.isNotBlank() && release.sourceLabel != release.title)
            text(R.string.release282_selection_source, release.title, release.sourceLabel) else release.title
    }

    /** The title part of a release [name], before its source label. */
    fun title(name: String): String = name.substringBefore(separator)

    /** [description] read as one card's [action] (Open or Play): its view number and release name, else null. */
    fun read(action: Int, description: String): Pair<Long, String>? {
        val (before, after) = text(action, MARK).split(MARK).let { it.first() to it.last() }
        if (description.length < before.length + after.length || !description.startsWith(before) ||
            !description.endsWith(after)) return null
        val numbered = description.substring(before.length, description.length - after.length)
        if (!numbered.startsWith(lead)) return null
        val digits = numbered.drop(lead.length).takeWhile(Char::isDigit)
        val rest = numbered.drop(lead.length + digits.length)
        if (digits.isEmpty() || !rest.startsWith(middle) || !rest.endsWith(tail) ||
            rest.length < middle.length + tail.length) return null
        val number = digits.fold(0L) { total, digit -> total * 10 + Character.digit(digit, 10) }
        return if (number > 0) number to rest.substring(middle.length, rest.length - tail.length) else null
    }

    /** A card control whose [action] names exactly the release of [label], whatever number the card has now. */
    fun naming(action: Int, label: String, preferred: String? = null): SemanticsMatcher {
        val name = name(label, preferred)
        return SemanticsMatcher("${context.resources.getResourceEntryName(action)} naming $name") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { read(action, it)?.second == name }
        }
    }

    // The numbered name's own pieces around its number and release, from the resource with sample values.
    private val sample = text(R.string.release282_selection_numbered, SAMPLE, MARK)
    private val sampleDigits = String.format(context.resources.configuration.locales[0], "%d", SAMPLE)
    private val lead = sample.substringBefore(sampleDigits)
    private val middle = sample.substringAfter(sampleDigits).substringBefore(MARK)
    private val tail = sample.substringAfter(MARK)
    private val separator = text(R.string.release282_selection_source, MARK, OTHER_MARK).substringAfter(MARK)
        .substringBefore(OTHER_MARK)

    private companion object {
        const val SAMPLE = 271_828L
        const val MARK = "\u0001"
        const val OTHER_MARK = "\u0002"
    }
}
