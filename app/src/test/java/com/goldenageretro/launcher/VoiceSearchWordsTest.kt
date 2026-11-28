/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.SearchLibraryRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** INV-869, baseline 248, INV-166: the voice search's words and the authority each search carries. */
class VoiceSearchWordsTest {
    private val search = VoiceSearchWords("cloud harbor", LocalSearchScope.ALL)

    @Test
    fun aHeldSearchCarriesItsSessionAndANewToken() {
        val before = search.token
        assertNull("restored or initial words have no session", search.session)
        search.searchHeard("sonic", 7L)
        assertEquals("sonic", search.words)
        assertEquals(7L, search.session)
        assertNotSame(before, search.token)
    }

    @Test
    fun theSameWordsAgainAreANewSearch() {
        search.searchHeard("sonic", 7L)
        val first = search.token
        search.searchHeard("sonic", 8L)
        assertNotSame("a repeat search never shares a token", first, search.token)
    }

    @Test
    fun cancelClearsTheWordsAndSession() {
        search.searchHeard("sonic", 7L)
        val before = search.token
        search.cancel()
        assertNull(search.words)
        assertNull(search.session)
        assertNotSame(before, search.token)
    }

    @Test
    fun aReadCountsOnlyForTheSearchItWasMadeFor() {
        val asked = search.token
        search.readMade(asked, SearchLibraryRead.NoLibrary)
        assertSame(SearchLibraryRead.NoLibrary, search.readOf(asked))
        search.searchHeard("kirby", 2L)
        assertNull("a newer search never borrows the older read", search.readOf(search.token))
        assertSame(SearchLibraryRead.NoLibrary, search.readOf(asked))
    }

    @Test
    fun aRestoreHasNoSessionAndNoRead() {
        search.searchHeard("sonic", 7L)
        search.readMade(search.token, SearchLibraryRead.Unavailable)
        val before = search.token
        search.restore("metroid", LocalSearchScope.GAMES)
        assertEquals("metroid", search.words)
        assertEquals(LocalSearchScope.GAMES, search.scope)
        assertNull("restored words have no session", search.session)
        assertNull("nothing read yet for the restored search", search.readFor)
        assertNotSame(before, search.token)
    }

    @Test
    fun aScopeChangeNeverActsByItself() {
        search.searchHeard("settings", 4L)
        search.readMade(search.token, SearchLibraryRead.NoLibrary)
        val before = search.token
        search.changeScope(LocalSearchScope.SETTINGS)
        assertEquals(LocalSearchScope.SETTINGS, search.scope)
        assertEquals("the words stay", "settings", search.words)
        assertNull("no session, so no go-to acts by itself", search.session)
        assertNull(search.readFor)
        assertNotSame(before, search.token)
    }
}
