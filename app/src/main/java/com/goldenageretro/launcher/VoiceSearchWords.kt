/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.SearchLibraryRead

/**
 * The voice screen's search and its authority (baseline 248, INV-166): the words the shown results came from, the
 * recognizer session whose hold searched them, the token that names each search, what it looks through, and the library
 * read made for exactly that token. Every new search, cancel, restore or scope change is a new token, also for the same
 * words again, so a title check or "go to" can only ever use the read made for its own search. Memory only.
 */
internal class VoiceSearchWords(words: String?, scope: LocalSearchScope) {
    /** The words the shown results came from: heard now, or restored after a game; null after a cancel. */
    var words by mutableStateOf(words)
        private set

    /** The recognizer session whose hold searched [words]; restored words have none (only that hold may "go to"). */
    var session by mutableStateOf<Long?>(null)
        private set

    /** Names the current search. */
    var token by mutableStateOf(Any())
        private set

    /** What the search looks through: the same five scopes as the Library. */
    var scope by mutableStateOf(scope)
        private set

    /** The library read made for the search its token names, or null. */
    var readFor by mutableStateOf<VoiceRead?>(null)
        private set

    /** A hold's [text], heard in recognizer [heardIn], is the new search. */
    fun searchHeard(text: String, heardIn: Long) {
        words = text
        session = heardIn
        token = Any()
    }

    /** "cancel": no words and no session; a new token so nothing older acts. */
    fun cancel() {
        words = null
        session = null
        token = Any()
    }

    /** A return from a game restores [query] in [restoredScope], with no session and no read yet. */
    fun restore(query: String?, restoredScope: LocalSearchScope) {
        words = query
        scope = restoredScope
        session = null
        token = Any()
        readFor = null
    }

    /** The scope changes to [next]: a fresh token, no session and no read, so a scope change never acts by itself. */
    fun changeScope(next: LocalSearchScope) {
        readFor = null
        session = null
        token = Any()
        scope = next
    }

    /** [read] was made for the search [madeFor] names. */
    fun readMade(madeFor: Any, read: SearchLibraryRead) {
        readFor = VoiceRead(madeFor, read)
    }

    /** The read made for the search [forToken] names, or null when the last read was made for another. */
    fun readOf(forToken: Any): SearchLibraryRead? = readFor?.takeIf { it.token === forToken }?.read
}

/** A library [read] and the search [token] it was made for. */
internal class VoiceRead(val token: Any, val read: SearchLibraryRead)
