/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/**
 * One selectable release as presented (IMPLEMENTATION-BASELINE-282, INV-374): its display [title], every source
 * qualifier after the name ([qualifiers], null when there are none) and the original file label's basename
 * ([sourceLabel]). Presentation only: never a game identity, launch authority, search key or voice-command address.
 */
internal data class ReleaseLabel(val title: String, val qualifiers: String?, val sourceLabel: String)

/**
 * A game's title for display, from its file name; the file itself is never renamed. Pure and linear in the label's
 * length: no Android services, global state, region/genre/compatibility inference or canonical-release guess.
 */
internal object GameTitles {
    /** The whitespace the original `\s` pattern matched, kept exactly so names split where they always did. */
    private const val SPACE = " \t\n\u000B\u000C\r"
    private const val BRACKETS = "()[]"

    /** Format markers written before the real extension ("Game (USA).xiso.iso", "Game.nkit.iso"), never a title. */
    private val INNER_EXTENSIONS = setOf("xiso", "nkit")

    /** The file name without its extension, or its two when the inner one is a format marker (INV-625). */
    fun clean(label: String): String {
        val name = label.substringAfterLast('/').trim()
        var stem = withoutExtension(name)
        if (stem != name) {
            val inner = stem.substringAfterLast('.', "")
            if (inner.lowercase() in INNER_EXTENSIONS) stem = stem.substring(0, stem.length - inner.length - 1)
        }
        return stem.replace('_', ' ').trim().ifEmpty { name }
    }

    private fun withoutExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot in 2..6 && name.substring(dot + 1).all { it.isLetterOrDigit() }) name.substring(0, dot) else name
    }

    /**
     * The name, and every qualifier after it. The name ends before the first bracket that follows whitespace, exactly as
     * before; a leading tag ("[BIOS] …") stays part of the name. A single balanced tag is shown without its brackets as
     * before ("Sonic (USA)" is "Sonic" and "USA"). Anything more — several tags ("007 - NightFire (USA, Europe)
     * (En,Fr,De)"), revisions, hacks, languages, nested, mixed or unclosed brackets and trailing text — is kept verbatim,
     * so no release distinction is dropped or rewritten (failure research: Daijishou 800).
     */
    fun split(label: String): Pair<String, String?> = parse(clean(label))

    /**
     * The release as presented: [preferredTitle] exactly when it is non-null (a locked or preferred media title is never
     * cleaned, split or replaced), otherwise the name [split] finds. [ReleaseLabel.qualifiers] always come from the source
     * label, and [ReleaseLabel.sourceLabel] is the label's own basename, never a parent directory.
     */
    fun release(label: String, preferredTitle: String? = null): ReleaseLabel {
        val (name, qualifiers) = split(label)
        return ReleaseLabel(preferredTitle ?: name, qualifiers, basename(label))
    }

    /** The name and qualifiers of an already [clean] label, in one pass over its characters. */
    private fun parse(clean: String): Pair<String, String?> {
        val at = tagStart(clean)
        if (at < 0) return clean to null
        val name = clean.substring(0, at).trim()
        if (name.isEmpty()) return clean to null
        return name to qualifiers(clean.substring(at).trim())
    }

    /** The index of the first whitespace character followed by an opening bracket, or -1. */
    private fun tagStart(text: String): Int {
        for (i in 1 until text.length) {
            if ((text[i] == '(' || text[i] == '[') && text[i - 1] in SPACE) return i - 1
        }
        return -1
    }

    /**
     * Everything after the name, which starts with a bracket: a single balanced tag with no other bracket inside and a
     * non-blank content is shown as its trimmed content; anything else is returned exactly as written.
     */
    private fun qualifiers(rest: String): String {
        val close = if (rest[0] == '(') ')' else ']'
        if (rest.length >= 2 && rest.last() == close) {
            val inner = rest.substring(1, rest.length - 1)
            if (inner.none { it in BRACKETS }) inner.trim().takeIf { it.isNotEmpty() }?.let { return it }
        }
        return rest
    }

    /** The label after its last path separator, so a parent directory never reaches presentation. */
    private fun basename(label: String): String {
        val end = label.trimEnd('/', '\\')
        return end.substring(maxOf(end.lastIndexOf('/'), end.lastIndexOf('\\')) + 1)
    }
}
