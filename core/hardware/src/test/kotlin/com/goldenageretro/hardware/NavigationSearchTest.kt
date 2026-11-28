/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local navigation search and exact go-to (IMP-28.08, baseline 126; INV-09/130/162–166/172): one pure policy for
 * typed and spoken text over a frozen, bounded catalog of shipped page, setting and manual descriptors. Only a
 * whole "go to"/"goto" followed by exactly one exposed page or setting name is a direct target; everything else
 * is an ordinary ranked search, an explicit Missing or Ambiguous, or a bounded refusal that names none of its
 * input. Synthetic descriptors only; special characters are built from code points.
 */
class NavigationSearchTest {
    private fun page(key: String, label: String, vararg aliases: String, exposed: Boolean = true) =
        NavigationTarget(NavigationKind.PAGE, "page.$key", label, aliases.toList(), exposed)
    private fun setting(key: String, label: String, vararg aliases: String, exposed: Boolean = true) =
        NavigationTarget(NavigationKind.SETTING, "setting.$key", label, aliases.toList(), exposed)
    private fun manual(key: String, label: String, vararg aliases: String, exposed: Boolean = true) =
        NavigationTarget(NavigationKind.MANUAL, "manual.$key", label, aliases.toList(), exposed)

    private fun freeze(targets: Collection<NavigationTarget>) = NavigationCatalog.freeze(targets)
    private fun catalog(targets: Collection<NavigationTarget>) =
        (freeze(targets) as NavigationCatalogFreeze.Frozen).catalog
    private fun catalog(vararg targets: NavigationTarget) = catalog(targets.toList())
    private fun refused(targets: Collection<NavigationTarget>) =
        (freeze(targets) as NavigationCatalogFreeze.Refused).reason

    private val standard = listOf(page("library", "Library"), page("voice", "Voice search", "Search by voice"),
        setting("display", "Display"), setting("display-scale", "Display scale", "Text size"),
        manual("controller", "Controller help"), page("settings", "Settings"),
        setting("scraper", "ScreenScraper", "Game art"), page("hidden", "Hidden games", exposed = false))
    private val shipped = catalog(standard)

    private fun find(query: String, strong: Boolean = false, from: NavigationCatalog = shipped) =
        NavigationSearch.find(from, query, strong)
    private fun keys(result: NavigationResult) = (result as NavigationResult.Search).hits.map { it.route.key }
    private fun goTo(kind: NavigationKind, key: String) = NavigationResult.GoTo(NavigationRoute(kind, key))
    private val empty = NavigationResult.Search(emptyList())

    /** A text of [codePoints], so no escape sequence appears in this source. */
    private fun text(vararg codePoints: Int) = codePoints.joinToString("") { String(Character.toChars(it)) }

    /** A finite collection that reports [reported] items but offers [offered], counting each one handed out. */
    private class Lying<T>(private val reported: Int, private val offered: List<T>) : AbstractCollection<T>() {
        var visits = 0
            private set
        override val size: Int get() = reported
        override fun iterator(): Iterator<T> = object : Iterator<T> {
            private var next = 0
            override fun hasNext() = next < offered.size
            override fun next(): T {
                if (!hasNext()) throw NoSuchElementException()
                visits++
                return offered[next++]
            }
        }
    }

    // Ordinary search.

    @Test fun `an empty catalog finds nothing and goes nowhere`() {
        val none = catalog(emptyList())
        assertEquals(empty, find("settings", from = none))
        assertEquals(NavigationResult.Missing, find("go to settings", from = none))
    }

    @Test fun `a blank query is an empty search, not the whole catalog`() {
        for (blank in listOf("", " ", "   ", "\t", "\n", ". , !")) assertEquals("'$blank'", empty, find(blank))
    }

    @Test fun `an unknown query is an empty search`() {
        assertEquals(empty, find("weather forecast"))
    }

    @Test fun `a page is found by its exact label`() {
        assertEquals(listOf("page.library"), keys(find("Library")))
    }

    @Test fun `a setting is found by its exact label`() {
        assertEquals("setting.display", keys(find("Display")).first())
    }

    @Test fun `a manual topic is found by its exact label`() {
        assertEquals(listOf("manual.controller"), keys(find("Controller help")))
    }

    @Test fun `an alias finds its descriptor`() {
        assertEquals(listOf("setting.display-scale"), keys(find("text size")))
        assertEquals(listOf("setting.scraper"), keys(find("game art")))
    }

    @Test fun `case does not matter`() {
        assertEquals(keys(find("library")), keys(find("LIBRARY")))
        assertEquals(keys(find("library")), keys(find("LiBrArY")))
    }

    @Test fun `compatibility forms are normalized`() {
        val fullWidth = "LIBRARY".map { Char(it.code + 0xFEE0) }.joinToString("")
        assertEquals(listOf("page.library"), keys(find(fullWidth)))
        // A decomposed accent (e and a combining acute) and the precomposed letter are one spelling under NFKC;
        // an accent is never folded away, so plain "cafe" stays a different word.
        val composed = "Caf" + text(0xE9)
        val decomposed = "Caf" + text(0x65, 0x301)
        val c = catalog(page("cafe", composed))
        assertEquals(listOf("page.cafe"), keys(find(decomposed, from = c)))
        assertEquals(listOf("page.cafe"), keys(find(composed.uppercase(Locale.ROOT), from = c)))
        assertEquals(goTo(NavigationKind.PAGE, "page.cafe"), find("go to $decomposed", from = c))
        assertEquals(empty, find("cafe", from = c))
    }

    @Test fun `punctuation separates words`() {
        assertEquals(listOf("page.voice"), keys(find("voice-search!")))
        assertEquals(listOf("page.voice"), keys(find("(voice) search.")))
    }

    @Test fun `whitespace runs are one separator`() {
        assertEquals(listOf("page.voice"), keys(find("  voice \t\n  search  ")))
    }

    @Test fun `the device locale never changes matching`() {
        val prior = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("a Turkish dotless lower case never changes an I", listOf("page.settings"),
                keys(find("SETTINGS")))
            assertEquals(listOf("setting.display-scale"), keys(find("TEXT SIZE")))
        } finally { Locale.setDefault(prior) }
        // A word whose vowel signs are combining marks (Devanagari "hindi") stays one whole word, never split.
        val hindi = text(0x939, 0x93F, 0x902, 0x926, 0x940)
        val c = catalog(setting("language", hindi, "Language"))
        assertEquals(listOf("setting.language"), keys(find(hindi, from = c)))
        assertEquals(goTo(NavigationKind.SETTING, "setting.language"), find("go to $hindi", from = c))
        assertEquals("a letter without its marks is not the word", empty, find(text(0x939), from = c))
        assertEquals(empty, find(text(0x939, 0x926), from = c))
    }

    @Test fun `an exact name comes before a phrase prefix`() {
        assertEquals(listOf("setting.display", "setting.display-scale"), keys(find("display")))
    }

    @Test fun `a phrase prefix ends at a whole word`() {
        val c = catalog(setting("displays", "Displays"), setting("display-scale", "Display scale"))
        assertEquals(listOf("setting.display-scale"), keys(find("display", from = c)))
    }

    @Test fun `all words in any order find a name`() {
        assertEquals(listOf("setting.display-scale"), keys(find("scale display")))
        assertEquals(listOf("page.voice"), keys(find("voice by")))
    }

    @Test fun `part of a word finds nothing`() {
        for (part in listOf("disp", "lib", "rary", "set", "screen")) assertEquals(part, empty, find(part))
    }

    @Test fun `a descriptor is one hit however many of its names match`() {
        val c = catalog(page("voice", "Voice", "Voice", "voice", "VOICE search", "voice"))
        assertEquals(listOf("page.voice"), keys(find("voice", from = c)))
    }

    @Test fun `equal scores sort by label then stable key`() {
        val c = catalog(setting("display", "Display"), page("display", "Display"), page("art", "Display art"))
        assertEquals(listOf("page.display", "setting.display", "page.art"), keys(find("display", from = c)))
    }

    @Test fun `the catalog's order never changes results`() {
        val reordered = catalog(standard.reversed())
        for (query in listOf("display", "voice", "go to library", "text size", "settings")) {
            assertEquals(query, find(query), find(query, from = reordered))
        }
    }

    @Test fun `typed and heard forms of one request give one result`() {
        val forms = listOf("Go to Display", "go to display.", "GO  TO  DISPLAY!", " go to display ")
        val results = forms.map { find(it) }
        assertTrue(results.all { it == results.first() })
        assertEquals(goTo(NavigationKind.SETTING, "setting.display"), results.first())
    }

    // Direct go-to.

    @Test fun `goto reaches an exactly named page`() {
        assertEquals(goTo(NavigationKind.PAGE, "page.library"), find("goto library"))
    }

    @Test fun `go to reaches an exactly named page`() {
        assertEquals(goTo(NavigationKind.PAGE, "page.voice"), find("go to voice search"))
        assertEquals(goTo(NavigationKind.PAGE, "page.voice"), find("go to search by voice"))
    }

    @Test fun `go to reaches an exactly named setting`() {
        assertEquals(goTo(NavigationKind.SETTING, "setting.display-scale"), find("go to text size"))
    }

    @Test fun `goto alone goes nowhere`() {
        assertEquals(NavigationResult.Missing, find("goto"))
    }

    @Test fun `go to alone goes nowhere`() {
        assertEquals(NavigationResult.Missing, find("go to"))
        assertEquals(NavigationResult.Missing, find("Go to."))
    }

    @Test fun `an unknown target is missing, not a search`() {
        assertEquals(NavigationResult.Missing, find("go to weather"))
    }

    @Test fun `a prefix of a name is not a target`() {
        assertEquals(NavigationResult.Missing, find("go to voice"))
        assertEquals(NavigationResult.Missing, find("go to display scale settings extra"))
    }

    @Test fun `extra trailing words refuse a target`() {
        assertEquals(NavigationResult.Missing, find("go to library now"))
        assertEquals(NavigationResult.Missing, find("go to display please"))
    }

    @Test fun `a near spelling is not a target`() {
        for (near in listOf("go to libary", "go to librarys", "go to displays", "go to setting")) {
            assertEquals(near, NavigationResult.Missing, find(near))
        }
    }

    @Test fun `a name shared by two descriptors is ambiguous, never a first winner`() {
        val c = catalog(page("art", "Art", "Pictures"), setting("art", "Game art", "Pictures"))
        val result = find("go to pictures", from = c)
        assertEquals(NavigationResult.Ambiguous(listOf(
            NavigationHit(NavigationRoute(NavigationKind.PAGE, "page.art"), "Art"),
            NavigationHit(NavigationRoute(NavigationKind.SETTING, "setting.art"), "Game art"))), result)
        assertEquals(result, find("go to pictures", from = catalog(setting("art", "Game art", "Pictures"),
            page("art", "Art", "Pictures"))))
    }

    @Test fun `an unexposed descriptor is never found or reached`() {
        assertEquals(empty, find("hidden games"))
        assertEquals(NavigationResult.Missing, find("go to hidden games"))
    }

    @Test fun `a manual topic is found but never a direct target`() {
        assertEquals(NavigationResult.Missing, find("go to controller help"))
        assertEquals(listOf("manual.controller"), keys(find("controller help")))
    }

    @Test fun `a strong game title keeps the words an ordinary search`() {
        val c = catalog(page("library", "Library"), manual("goto", "Go to library guide"))
        assertEquals("without a title match it is a direct target", goTo(NavigationKind.PAGE, "page.library"),
            find("go to library", from = c))
        assertEquals("with one, the same words are only searched", listOf("manual.goto"),
            keys(find("go to library", strong = true, from = c)))
        assertEquals(empty, find("goto", strong = true))
    }

    @Test fun `play, search and start never go anywhere`() {
        for (words in listOf("play settings", "search settings", "start settings", "open library", "show display")) {
            val result = find(words)
            assertTrue("$words: $result", result is NavigationResult.Search)
        }
    }

    @Test fun `stop and cancel never go anywhere`() {
        val c = catalog(standard + page("stopwatch", "Stop watch"))
        for (words in listOf("stop", "cancel", "stop it", "cancel that")) {
            val result = find(words, from = c)
            assertTrue("$words: $result", result is NavigationResult.Search)
        }
        assertEquals(listOf("page.stopwatch"), keys(find("stop", from = c)))
    }

    @Test fun `volume, delete and rename are only words`() {
        for (words in listOf("volume up", "delete library", "rename game", "go to volume", "turn the volume down")) {
            val result = find(words)
            assertTrue("$words: $result", result is NavigationResult.Search || result == NavigationResult.Missing)
        }
        assertEquals("no name holds both words, and no word acts", empty, find("delete library"))
    }

    // Catalog validation.

    @Test fun `a repeated key refuses the whole catalog`() {
        assertEquals(NavigationRefusal.DUPLICATE_KEY,
            refused(listOf(page("library", "Library"), page("library", "Games"))))
        assertEquals("a disabled duplicate too", NavigationRefusal.DUPLICATE_KEY,
            refused(listOf(page("library", "Library"), page("library", "Games", exposed = false))))
    }

    @Test fun `a key of another kind is refused`() {
        assertEquals(NavigationRefusal.INVALID_KEY,
            refused(listOf(NavigationTarget(NavigationKind.PAGE, "setting.display", "Display", emptyList(), true))))
        assertEquals(NavigationRefusal.INVALID_KEY,
            refused(listOf(NavigationTarget(NavigationKind.SETTING, "page.library", "Library", emptyList(), true))))
        assertEquals(NavigationRefusal.INVALID_KEY,
            refused(listOf(NavigationTarget(NavigationKind.MANUAL, "manual.", "Help", emptyList(), true))))
    }

    @Test fun `a route that is not a stable key is refused`() {
        val hostile = listOf("page.https://example.com", "page.../settings", "page.Library", "page.a b",
            "page.android.settings/WIFI", "intent:#Intent;end", "page.a?b=c", "Page.library", ".page.library",
            "page." + "a".repeat(92), "")
        for (key in hostile) {
            assertEquals(key, NavigationRefusal.INVALID_KEY,
                refused(listOf(NavigationTarget(NavigationKind.PAGE, key, "Somewhere", emptyList(), false))))
        }
        assertEquals("ninety-six characters is the limit", "page." + "a".repeat(91),
            catalog(page("a".repeat(91), "Long key")).let { (find("long key", from = it) as NavigationResult.Search)
                .hits.single().route.key })
    }

    @Test fun `a blank label or alias is refused`() {
        assertEquals(NavigationRefusal.BLANK_TEXT, refused(listOf(page("x", ""))))
        assertEquals(NavigationRefusal.BLANK_TEXT, refused(listOf(page("x", " ... "))))
        assertEquals(NavigationRefusal.BLANK_TEXT, refused(listOf(page("x", "Library", "!!"))))
    }

    @Test fun `a label or alias over its length is refused`() {
        assertEquals(NavigationRefusal.TEXT_TOO_LONG, refused(listOf(page("x", "a".repeat(129)))))
        assertEquals(NavigationRefusal.TEXT_TOO_LONG, refused(listOf(page("x", "Library", "b".repeat(129)))))
        assertTrue(freeze(listOf(page("x", "a".repeat(128), "b".repeat(128)))) is NavigationCatalogFreeze.Frozen)
    }

    @Test fun `a query over its length is unavailable`() {
        assertEquals(NavigationResult.Unavailable(NavigationRefusal.QUERY_TOO_LONG), find("a".repeat(257)))
        assertEquals(empty, find("a".repeat(256)))
    }

    @Test fun `a query whose normalized form grows past its bound is unavailable`() {
        // One compatibility character expands to eighteen under NFKC.
        val expanding = text(0xFDFA).repeat(30)
        assertTrue(expanding.length <= 256)
        assertEquals(NavigationResult.Unavailable(NavigationRefusal.NORMALIZED_TOO_LONG), find(expanding))
    }

    @Test fun `control and format characters are refused, never deleted`() {
        val bidi = "Library" + text(0x202E)
        val zeroWidth = "Lib" + text(0x200B) + "rary"
        val bell = "Library" + text(0x07)
        for (bad in listOf(bidi, zeroWidth, bell)) {
            assertEquals(NavigationResult.Unavailable(NavigationRefusal.INVALID_TEXT), find(bad))
        }
        assertEquals(NavigationRefusal.INVALID_TEXT, refused(listOf(page("x", bidi))))
        assertEquals(NavigationRefusal.INVALID_TEXT, refused(listOf(page("x", "Library", zeroWidth))))
    }

    @Test fun `a malformed surrogate is refused`() {
        val lone = "Library" + Char(0xD800)
        val reversed = "Library" + Char(0xDC00) + Char(0xD800)
        for (bad in listOf(lone, reversed)) {
            assertEquals(NavigationResult.Unavailable(NavigationRefusal.INVALID_TEXT), find(bad))
        }
        assertEquals(NavigationRefusal.INVALID_TEXT, refused(listOf(page("x", lone))))
        assertEquals("a whole pair is a character, read as a separator", listOf("page.library"),
            keys(find("Library " + text(0x1F3AE))))
    }

    @Test fun `exactly one hundred twenty eight descriptors are accepted`() {
        val many = (1..128).map { page("p$it", "Page $it") }
        val c = catalog(many)
        assertEquals(128, c.size)
        assertEquals(listOf("page.p128"), keys(find("page 128", from = c)).filter { it == "page.p128" })
    }

    @Test fun `a catalog reporting more than one hundred twenty eight is refused before reading`() {
        val lying = Lying(129, (1..129).map { page("p$it", "Page $it") })
        assertEquals(NavigationRefusal.TOO_MANY_TARGETS, refused(lying))
        assertEquals(0, lying.visits)
    }

    @Test fun `a catalog hiding more than one hundred twenty eight is read no further than one more`() {
        val lying = Lying(1, (1..1_000).map { page("p$it", "Page $it") })
        assertEquals(NavigationRefusal.TOO_MANY_TARGETS, refused(lying))
        assertTrue("at most 129 taken: ${lying.visits}", lying.visits <= 129)
    }

    @Test fun `exactly eight aliases are accepted`() {
        val c = catalog(page("x", "Library", *(1..8).map { "name $it" }.toTypedArray()))
        assertEquals(listOf("page.x"), keys(find("name 8", from = c)))
    }

    @Test fun `aliases reporting more than eight are refused before reading`() {
        val aliases = Lying(9, (1..9).map { "name $it" })
        assertEquals(NavigationRefusal.TOO_MANY_ALIASES,
            refused(listOf(NavigationTarget(NavigationKind.PAGE, "page.x", "Library", aliases, true))))
        assertEquals(0, aliases.visits)
    }

    @Test fun `aliases hiding more than eight are read no further than one more`() {
        val aliases = Lying(1, (1..1_000).map { "name $it" })
        assertEquals(NavigationRefusal.TOO_MANY_ALIASES,
            refused(listOf(NavigationTarget(NavigationKind.PAGE, "page.x", "Library", aliases, true))))
        assertTrue("at most 9 taken: ${aliases.visits}", aliases.visits <= 9)
    }

    // Snapshots.

    @Test fun `changing the caller's catalog after freezing changes nothing`() {
        val targets = mutableListOf(page("library", "Library"))
        val c = catalog(targets)
        targets.clear()
        targets += page("other", "Other")
        assertEquals(listOf("page.library"), keys(find("library", from = c)))
        assertEquals(empty, find("other", from = c))
    }

    @Test fun `changing the caller's aliases after freezing changes nothing`() {
        val aliases = mutableListOf("Books")
        val c = catalog(NavigationTarget(NavigationKind.PAGE, "page.library", "Library", aliases, true))
        aliases.clear()
        aliases += "Magazines"
        assertEquals(goTo(NavigationKind.PAGE, "page.library"), find("go to books", from = c))
        assertEquals(NavigationResult.Missing, find("go to magazines", from = c))
    }

    @Test fun `results cannot be changed`() {
        val search = find("display") as NavigationResult.Search
        assertTrue(runCatching { (search.hits as MutableList<NavigationHit>).clear() }.exceptionOrNull()
            is UnsupportedOperationException)
        val ambiguous = find("go to pictures", from = catalog(page("a", "A", "Pictures"), page("b", "B", "Pictures")))
            as NavigationResult.Ambiguous
        assertTrue(runCatching { (ambiguous.hits as MutableList<NavigationHit>).clear() }.exceptionOrNull()
            is UnsupportedOperationException)
        assertEquals(2, (find("display") as NavigationResult.Search).hits.size)
    }

    @Test fun `a refusal names only its reason, never the input`() {
        val canary = "zq-nav-canary-7f3"
        val results = listOf(find(canary + "x".repeat(300)), find(canary + text(0x202E)))
        for (result in results) {
            assertTrue("$result", result is NavigationResult.Unavailable)
            assertFalse(result.toString().contains(canary))
        }
        val refusal = freeze(listOf(page("x", canary + "y".repeat(200))))
        assertFalse(refusal.toString().contains(canary))
    }

    @Test fun `one whole-word rule for labels and aliases, and routes carry only a kind and key`() {
        val c = catalog(page("art", "Box art", "Cover pictures"))
        assertEquals(listOf("page.art"), keys(find("pictures cover", from = c)))
        assertEquals(listOf("page.art"), keys(find("art box", from = c)))
        assertEquals(empty, find("pict", from = c))
        assertEquals(empty, find("bo", from = c))
        assertEquals(listOf(NavigationKind.PAGE, NavigationKind.SETTING, NavigationKind.MANUAL),
            NavigationKind.values().toList())
        assertEquals("a route has a kind and a key, no value, intent or action", listOf("key", "kind"),
            NavigationRoute::class.java.declaredFields.map { it.name }.filter { !it.startsWith("$") }.sorted())
    }
}
