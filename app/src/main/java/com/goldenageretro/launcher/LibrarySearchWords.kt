/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The Library's search words and where they came from (baseline 248 C1, INV-162). Typed words live in [typed], which
 * the screen saves, so they survive recreation; heard words live only in [heard], memory the screen never saves, and
 * while there are any they are the words shown and searched. Nothing heard is ever written to [typed].
 */
internal class LibrarySearchWords(private val typed: MutableState<String>, private val heard: MutableState<String?>) {
    /** The words last heard whole, searched at once; edited or typed words settle first. Memory only. */
    private var lastHeard by mutableStateOf<String?>(null)

    /** The words in force: the heard ones, if any, else the typed ones. Read live. */
    val words: String get() = heard.value ?: typed.value

    /** The heard words in force, or null while the words are typed. */
    val heardWords: String? get() = heard.value

    /** True while the words in force were heard. */
    val isHeard: Boolean get() = heard.value != null

    /** Only a live typed search should survive a background provider publication. */
    val hasTypedQuery: Boolean get() = !isHeard && typed.value.isNotBlank()

    /** The field changed to [text]: an edit of heard words stays heard until the field is cleared; else it is typed. */
    fun edit(text: String) {
        if (text != words) lastHeard = null
        if (heard.value != null && text.isNotEmpty()) {
            heard.value = text
        } else {
            heard.value = null
            typed.value = text
        }
    }

    /** Words heard by voice replace the field, in memory only, and clear the typed words so they cannot come back. */
    fun hear(text: String) {
        lastHeard = text
        heard.value = text
        typed.value = ""
    }

    /** True when [asked] are the words just heard, which arrive whole and are searched without settling. */
    fun searchesAtOnce(asked: String): Boolean = isHeard && asked == lastHeard

    /** Show all: no words, typed or heard. */
    fun clear() {
        lastHeard = null
        heard.value = null
        typed.value = ""
    }

    /** A navigation Back hands back [query]: heard words to memory only, typed words to the saved field. */
    fun restore(query: String?, wasHeard: Boolean) {
        if (wasHeard) heard.value = query else typed.value = query.orEmpty()
    }
}
