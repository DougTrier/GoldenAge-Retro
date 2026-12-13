/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import java.text.Normalizer
import java.util.Collections
import java.util.Locale

/** What a navigation query found. No case carries an action, a value or anything to run. */
sealed interface NavigationResult {
    /** Ordinary ranked hits, possibly none; never the whole catalog for a blank query. */
    data class Search(val hits: List<NavigationHit>) : NavigationResult

    /** "Go to" named exactly one exposed page or setting. */
    data class GoTo(val route: NavigationRoute) : NavigationResult

    /** "Go to" named more than one: every one of them, in a fixed order, and none chosen. */
    data class Ambiguous(val hits: List<NavigationHit>) : NavigationResult

    /** "Go to" named nothing exposed, or nothing at all. */
    data object Missing : NavigationResult

    /** The query itself was refused; [reason] names none of it. */
    data class Unavailable(val reason: NavigationRefusal) : NavigationResult
}

/**
 * Bounded text folding shared by queries, labels and aliases (baseline 126): a raw length check first, then malformed
 * surrogates and non-whitespace control or format characters are refused (never silently deleted), then NFKC and
 * Locale.ROOT lower case, bounded again, and finally letters, digits and their marks are kept while every run of
 * anything else becomes one separating space. No accent folding, fuzzy matching or device locale.
 */
internal object NavigationText {
    /** The longest folded text, after compatibility expansion and lower case. */
    const val MAX_NORMALIZED = 512

    sealed interface Result
    data class Normalized(val text: String) : Result
    data class Refused(val reason: NavigationRefusal) : Result

    fun normalize(raw: String, maxRaw: Int, tooLong: NavigationRefusal = NavigationRefusal.TEXT_TOO_LONG): Result =
        when (val checked = normalized(raw, maxRaw, tooLong)) {
            is Refused -> checked
            is Normalized -> Normalized(words(checked.text))
        }

    /** Checked NFKC/root-case text before word separation, shared by legacy and scalar queries (baseline253). */
    fun normalized(raw: String, maxRaw: Int, tooLong: NavigationRefusal): Result =
        when {
            raw.length > maxRaw -> Refused(tooLong)
            !wellFormed(raw) -> Refused(NavigationRefusal.INVALID_TEXT)
            else -> fold(Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT))
        }

    /** True when every surrogate is paired and no character is a non-whitespace control or a format character. */
    private fun wellFormed(raw: String): Boolean {
        var ok = true
        var i = 0
        while (ok && i < raw.length) {
            val c = raw[i]
            val paired = Character.isHighSurrogate(c) && i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1])
            ok = paired || !Character.isSurrogate(c)
            val codePoint = if (paired) Character.toCodePoint(c, raw[i + 1]) else c.code
            if (ok) ok = allowed(codePoint)
            i += if (paired) 2 else 1
        }
        return ok
    }

    private fun allowed(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return type != Character.FORMAT.toInt() &&
            (type != Character.CONTROL.toInt() || Character.isWhitespace(codePoint))
    }

    private fun fold(folded: String): Result =
        if (folded.length > MAX_NORMALIZED) Refused(NavigationRefusal.NORMALIZED_TOO_LONG)
        else Normalized(folded)

    /** Letters, digits and marks kept; every other run becomes one space, none at either end. */
    fun words(folded: String): String {
        val out = StringBuilder(folded.length)
        var separated = false
        var i = 0
        while (i < folded.length) {
            val codePoint = folded.codePointAt(i)
            i += Character.charCount(codePoint)
            if (Character.isLetterOrDigit(codePoint) || isMark(codePoint)) {
                if (separated && out.isNotEmpty()) out.append(' ')
                separated = false
                out.appendCodePoint(codePoint)
            } else separated = true
        }
        return out.toString()
    }

    private fun isMark(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt() -> true
        else -> false
    }
}

/**
 * Local navigation search and exact go-to (IMP-28.08, baseline 126): one pure policy for typed and spoken text over
 * a frozen [NavigationCatalog]. Only a whole "go to" or "goto" followed by exactly the name of one exposed page or
 * setting is a direct target; a manual topic, a prefix, extra words or a near spelling never is. Anything else is an
 * ordinary ranked search: an exact name, then a whole-word phrase prefix, then all words as whole words of one name.
 * A strong game title keeps the existing game policy first: then even "go to" words are only searched. Nothing here
 * changes state, launches, opens settings, reads files or the network, or keeps the query.
 */
object NavigationSearch {
    /** The longest query, in UTF-16 units. */
    const val MAX_QUERY = 256

    private const val EXACT = 0
    private const val PREFIX = 1
    private const val ALL_WORDS = 2

    private val ORDER = compareBy<Pair<NavigationCatalog.Entry, Int>>({ it.second }, { it.first.normalizedLabel },
        { it.first.hit.route.key })

    /** What [query] finds in [catalog]; [strongGameTitle] is true when the words already name a game strongly. */
    fun find(catalog: NavigationCatalog, query: String, strongGameTitle: Boolean = false): NavigationResult =
        when (val normalized = NavigationText.normalize(query, MAX_QUERY, NavigationRefusal.QUERY_TOO_LONG)) {
            is NavigationText.Refused -> NavigationResult.Unavailable(normalized.reason)
            is NavigationText.Normalized -> findNormalized(catalog, normalized.text, strongGameTitle)
        }

    /** The app's scalar-bounded query, using the same exact go-to and ranking as [find] (baseline253). */
    fun findScalars(catalog: NavigationCatalog, query: String, strongGameTitle: Boolean = false): NavigationResult =
        when (val admitted = NavigationQueryAdmission.admit(query)) {
            NavigationQueryAdmission.Blank -> search(catalog, "")
            is NavigationQueryAdmission.Refused -> NavigationResult.Unavailable(admitted.reason)
            is NavigationQueryAdmission.Admitted -> findNormalized(catalog, admitted.normalized, strongGameTitle)
        }

    /** Recognize explicit navigation with the matcher's exact rules, before consulting any catalog. */
    fun isDirectRequest(admitted: NavigationQueryAdmission.Admitted): Boolean =
        directTarget(admitted.normalized) != null

    private fun findNormalized(catalog: NavigationCatalog, text: String, strongGameTitle: Boolean): NavigationResult {
        val target = if (strongGameTitle) null else directTarget(text)
        return if (target == null) search(catalog, text) else direct(catalog, target)
    }

    /** The words after a whole "go to" or "goto": empty for the bare form, null when [text] is not one. */
    private fun directTarget(text: String): String? = when {
        text == "goto" || text == "go to" -> ""
        text.startsWith("goto ") -> text.removePrefix("goto ")
        text.startsWith("go to ") -> text.removePrefix("go to ")
        else -> null
    }

    private fun direct(catalog: NavigationCatalog, target: String): NavigationResult {
        val found = catalog.entries.filter {
            target.isNotEmpty() && it.exposed && it.hit.route.kind != NavigationKind.MANUAL && target in it.names
        }.map { it to EXACT }.sortedWith(ORDER)
        return when (found.size) {
            0 -> NavigationResult.Missing
            1 -> NavigationResult.GoTo(found.single().first.hit.route)
            else -> NavigationResult.Ambiguous(Collections.unmodifiableList(found.map { it.first.hit }))
        }
    }

    private fun search(catalog: NavigationCatalog, text: String): NavigationResult.Search {
        val words = text.split(' ')
        val scored = if (text.isEmpty()) emptyList() else catalog.entries.filter { it.exposed }.mapNotNull { entry ->
            entry.names.mapNotNull { score(it, text, words) }.minOrNull()?.let { entry to it }
        }
        return NavigationResult.Search(Collections.unmodifiableList(scored.sortedWith(ORDER).map { it.first.hit }))
    }

    /** How well one normalized [name] matches: exact, whole-word phrase prefix, all words, or not at all. */
    private fun score(name: String, text: String, words: List<String>): Int? = when {
        name == text -> EXACT
        name.startsWith("$text ") -> PREFIX
        name.split(' ').containsAll(words) -> ALL_WORDS
        else -> null
    }
}
