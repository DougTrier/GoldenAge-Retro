/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline 618: every page built in October 2026 has a readable, findable Manual topic. */
@RunWith(AndroidJUnit4::class)
class ManualFeatureTopicsTest {
    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun phrasesUseTheCheckedLiteralTopicsAndPreserveRefusals() {
        val literal = ManualSearchTopics.catalog(resources) as ManualCatalog.Ready
        val phrases = ManualSynonymTopics.fromLiteral(literal) as ManualSynonymCatalog.Ready
        val leaving = literal.index.topics.single { it.id == "manual.leaving" }
        val matches = phrases.search.search("quit game") as ManualSearchResult.Matches
        assertSame(leaving, matches.topics.single { it.id == leaving.id })
        val refused = ManualCatalog.Invalid(ManualCatalogProblem.DUPLICATE_ID)
        assertEquals(ManualSynonymCatalog.TopicsInvalid(refused.reason), ManualSynonymTopics.fromLiteral(refused))
    }

    @Test fun eachPageHasOneTopicInThisOrder() {
        assertEquals(listOf("manual.recordings", "manual.transfer", "manual.backup", "manual.look",
            "manual.achievements", "manual.steam", "manual.custom_source", "manual.panels", "manual.discover",
            "manual.collections", "manual.copies", "manual.share", "manual.bios",
            "manual.about", "manual.notice", "manual.licence_apache", "manual.licence_mpl_one",
            "manual.licence_mpl_two", "manual.licence_androidx", "manual.licence_monoton",
            "manual.licence_selawik", "manual.licence_vt", "manual.sound_credits", "manual.third_party",
            "manual.random_game"),
            ManualFeatureTopics.ALL.map { it.id })
    }

    /**
     * Baseline 1066: the help described the old Appearance page ("Type a colour as #RRGGBB") two days after the page
     * became Theming with sliders. Each topic now names its page's own words, read from the page's own strings.
     */
    @Test fun theThemingAndBiosTopicsDescribeTheirPagesAsTheyAre() {
        val look = resources.getString(ManualFeatureTopics.ALL.single { it.id == "manual.look" }.body)
        for (word in listOf(R.string.theming1052_elements, R.string.theming1052_words, R.string.theming1052_show_code,
            R.string.theming1052_reset_element)) {
            assertTrue("the Theming topic names ${resources.getString(word)}", resources.getString(word) in look)
        }
        assertTrue("Match all" in look && "Theming" in look)
        assertFalse("no typed #RRGGBB: colours are slid, the code is optional", "#RRGGBB" in look)
        val bios = ManualFeatureTopics.ALL.single { it.id == "manual.bios" }
        assertEquals(resources.getString(R.string.bios1051_title), resources.getString(bios.title))
        assertTrue("never says where to get a BIOS file", "never says where to get" in resources.getString(bios.body))
    }

    @Test fun computerThemeEditingHelpExplainsConnectionRecoveryAndSafeScope() {
        val body = resources.getString(ManualFeatureTopics.ALL.single { it.id == "manual.look" }.body)
        for (label in listOf(R.string.theme_color_title, R.string.theme_color_start, R.string.theme_color_stop)) {
            assertTrue("Offline help must name ${resources.getString(label)}", resources.getString(label) in body)
        }
        for (step in listOf("fingerprint", "pairing code", "Basic", "Advanced", "Restore previous",
            "Use theme default", "Main", "Second", "Both", "Undo", "draft", "Stop",
            "Download recovery copy", "Open recovery copy", "same verified handheld", "empty PC workspace",
            "does not change the handheld theme", "Retry this picture")) {
            assertTrue("Offline help must explain $step", step in body)
        }
        assertTrue("The PC scope stays theming-only", "does not launch games" in body)
        assertTrue("A PC draft is distinct from device durability", "Saved on device" in body)
        assertTrue("No account or website dependency", "No website account" in body)
    }

    @Test fun computerThemeEditingTasksFindTheExistingOfflineTopic() {
        val search = ManualSynonymNativeFixture.bundled(resources)
        for (query in listOf("computer theme editor", "restore previous picture", "theme editor disconnected",
            "portable recovery copy")) {
            assertTrue("'$query' must find the offline Theming instructions",
                "manual.look" in ManualSynonymNativeFixture.ids(search, query, withOctober = true))
        }
    }

    @Test fun titlesAndBodiesAreReadableAndWithinBounds() {
        for (topic in ManualFeatureTopics.ALL) {
            val title = resources.getString(topic.title)
            val body = resources.getString(topic.body)
            assertFalse(topic.id, title.isBlank() || body.isBlank())
            assertTrue(topic.id, title.codePointCount(0, title.length) <= ManualSearch.MAX_TITLE)
            assertTrue(topic.id, body.codePointCount(0, body.length) <= ManualSearch.MAX_BODY)
        }
    }

    @Test fun phrasesAreFewUniqueLowercaseAndTheWholePhraseSearchStillBuilds() {
        for (topic in ManualFeatureTopics.ALL) {
            assertTrue(topic.id, topic.phrases.isNotEmpty() && topic.phrases.size <= 8)
            assertEquals(topic.id, topic.phrases.size, topic.phrases.distinct().size)
            for (phrase in topic.phrases) {
                assertEquals(phrase, phrase.lowercase(Locale.ROOT), phrase)
                assertTrue(phrase, phrase.codePointCount(0, phrase.length) <= ManualSynonymSearch.MAX_PHRASE)
            }
        }
        // The search refuses a repeated or malformed phrase, an unknown topic and too much in all: it must still build.
        val built = ManualSynonymTopics.catalog(resources)
        assertTrue("$built", built is ManualSynonymCatalog.Ready)
    }

    /** Each October topic is found by every one of its own phrases, typed or heard, and by its title. */
    @Test fun eachTopicIsFoundByItsOwnPhrasesAndTitle() {
        val search = ManualSynonymNativeFixture.bundled(resources)
        for (topic in ManualFeatureTopics.ALL) {
            for (phrase in topic.phrases) {
                assertTrue("'$phrase' finds ${topic.id}",
                    topic.id in ManualSynonymNativeFixture.ids(search, phrase, withOctober = true))
            }
            val title = resources.getString(topic.title)
            assertTrue("its title finds ${topic.id}",
                topic.id in ManualSynonymNativeFixture.ids(search, title, withOctober = true))
        }
    }
}
