/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Production-resource and catalog regression tests for ManualLauncherTopics (IMPLEMENTATION-BASELINE-284 C1).
 *
 * Verifies:
 * - Unconditional exact 35 topic reading order in production ManualSearchTopics, with preserved 29-topic prefix.
 * - Independent specification of all 35 topic IDs and phrase-to-ID table for all six new topics.
 * - Reachability through production ManualSearchTopics.catalog and ManualSynonymTopics.catalog containing all 35.
 * - Resource title and body string bindings within code-point limits (<=256 title, <=16384 body).
 * - Up to 8 whole task phrases per topic, unique, normalized, within phrase length bounds (<=256).
 * - Defensive immutability of both topic list and individual phrase lists.
 * - English fallback under Turkish locale configuration.
 * - Literal execution of quoted and punctuation-laden queries on the production index.
 * - Complete absence of duplicate IDs or phrases.
 */
@RunWith(AndroidJUnit4::class)
class ManualLauncherTopicsTest {

    private val context by lazy { InstrumentationRegistry.getInstrumentation().targetContext }
    private val resources by lazy { context.resources }

    private val expectedPrevious29 = listOf(
        "manual.home", "manual.leaving", "manual.arrange", "manual.keep",
        "manual.remembering", "manual.not_remembered", "manual.unconfirmed",
        "manual.unavailable", "manual.folders", "manual.scanning",
        "manual.controller", "manual.voice", "manual.scraper",
        "manual.appearance", "manual.artwork",
        "manual.library_browse", "manual.library_search", "manual.library_filters",
        "manual.library_choices", "manual.game_launch", "manual.game_genres",
        "manual.game_media", "manual.library_recovery",
        "manual.apps", "manual.app_sources", "manual.android_home",
        "manual.bbs_start", "manual.bbs_call", "manual.bbs_content"
    )

    private val expectedNew6 = listOf(
        "manual.cover_style",
        "manual.emulator_capabilities",
        "manual.folder_access",
        "manual.favorite_jobs",
        "manual.voice_input",
        "manual.protected_account"
    )

    private val expectedFull35 = expectedPrevious29 + expectedNew6

    private val expectedPhrasesByTopic: Map<String, List<String>> = mapOf(
        "manual.cover_style" to listOf(
            "cover style", "3d box", "cartridge art", "game covers",
            "flat cover", "box art style", "disc art", "change cover art"
        ),
        "manual.emulator_capabilities" to listOf(
            "emulator choice", "play with", "retroarch cores", "missing core",
            "verify cores", "recommended emulator", "installed emulators", "core access"
        ),
        "manual.folder_access" to listOf(
            "game folders", "folder browser", "sd card games", "system picker",
            "rom directory", "storage access", "choose folder", "add rom folder"
        ),
        "manual.favorite_jobs" to listOf(
            "favorite games", "add all favorites", "favorite progress", "undo favorites",
            "resume favorites", "cancel favorite job", "bulk favorites", "add selected favorites"
        ),
        "manual.voice_input" to listOf(
            "voice search", "microphone permission", "speech recognizer", "voice privacy",
            "talk button", "voice not working", "offline voice", "hold to talk"
        ),
        "manual.protected_account" to listOf(
            "screenscraper login", "sign out", "account password", "scraper account",
            "optional account", "sign in", "account retry", "protected account"
        )
    )

    @Test
    fun productionCatalog_spellsFull35Order_with29PrefixAnd6NewTopics() {
        assertEquals("Full expected catalog has exactly 35 topics", 35, expectedFull35.size)
        assertEquals("All 35 expected topic IDs are unique", 35, expectedFull35.distinct().size)

        // Verify the 6 new topics in ManualLauncherTopics match the defined sequence
        val authoredIds = ManualLauncherTopics.ALL.map { it.id }
        assertEquals("Authored topics match expected 6 new IDs in order", expectedNew6, authoredIds)

        // Unconditionally assert exact 35 reading order and preserved 29 prefix on production catalog
        when (val catalog = ManualSearchTopics.catalog(resources)) {
            is ManualCatalog.Ready -> {
                val catalogIds = catalog.index.topics.map { it.id }
                assertEquals("Catalog prefix must match preserved 29 topics", expectedPrevious29, catalogIds.take(29))
                // The 35 keep their exact order; the October 2026 pages' topics follow them (baseline 618), and nothing
                // else is added or reordered.
                assertEquals("Integrated catalog must keep the exact 35 reading order", expectedFull35, catalogIds.take(35))
                assertEquals("Only ManualFeatureTopics follow the 35, in order",
                    ManualFeatureTopics.ALL.map { it.id }, catalogIds.drop(35))
            }
            is ManualCatalog.Invalid -> fail("ManualSearchTopics catalog refused: ${catalog.reason}")
        }
    }

    @Test
    fun manualLauncherTopics_boundToExpectedResources_withinCharacterBounds() {
        val expectedResourceBindings = listOf(
            Triple("manual.cover_style", R.string.manual284_cover_style_title, R.string.manual284_cover_style_body),
            Triple("manual.emulator_capabilities", R.string.manual284_emulator_capabilities_title, R.string.manual284_emulator_capabilities_body),
            Triple("manual.folder_access", R.string.manual284_folder_access_title, R.string.manual284_folder_access_body),
            Triple("manual.favorite_jobs", R.string.manual284_favorite_jobs_title, R.string.manual284_favorite_jobs_body),
            Triple("manual.voice_input", R.string.manual284_voice_input_title, R.string.manual284_voice_input_body),
            Triple("manual.protected_account", R.string.manual284_protected_account_title, R.string.manual284_protected_account_body)
        )

        assertEquals("Topic count matches expected bindings", expectedResourceBindings.size, ManualLauncherTopics.ALL.size)

        for (i in ManualLauncherTopics.ALL.indices) {
            val topic = ManualLauncherTopics.ALL[i]
            val expected = expectedResourceBindings[i]

            assertEquals("Topic ID matches expected binding", expected.first, topic.id)
            assertEquals("Title resource ID matches", expected.second, topic.title)
            assertEquals("Body resource ID matches", expected.third, topic.body)

            val titleText = resources.getString(topic.title)
            val bodyText = resources.getString(topic.body)

            assertFalse("Title must not be blank for ${topic.id}", titleText.isBlank())
            assertFalse("Body must not be blank for ${topic.id}", bodyText.isBlank())

            val titleCodePoints = titleText.codePointCount(0, titleText.length)
            val bodyCodePoints = bodyText.codePointCount(0, bodyText.length)

            assertTrue("Title exceeds 256 code points for ${topic.id}: $titleCodePoints",
                titleCodePoints <= ManualSearch.MAX_TITLE)
            assertTrue("Body exceeds 16384 code points for ${topic.id}: $bodyCodePoints",
                bodyCodePoints <= ManualSearch.MAX_BODY)
        }
    }

    @Test
    fun manualLauncherTopics_phrasesWithinBounds_uniqueAndNormalized() {
        for (topic in ManualLauncherTopics.ALL) {
            assertTrue("Topic ${topic.id} phrases list must not be empty", topic.phrases.isNotEmpty())
            assertTrue("Topic ${topic.id} has at most 8 phrases", topic.phrases.size <= 8)
            assertEquals("Topic ${topic.id} phrases must be unique", topic.phrases.size, topic.phrases.distinct().size)
            assertEquals("Topic ${topic.id} phrases match independent phrase table",
                expectedPhrasesByTopic[topic.id], topic.phrases)

            for (phrase in topic.phrases) {
                assertFalse("Phrase in ${topic.id} must not be blank", phrase.isBlank())
                val phraseLength = phrase.codePointCount(0, phrase.length)
                assertTrue("Phrase exceeds 256 code points in ${topic.id}: $phraseLength",
                    phraseLength <= ManualSynonymSearch.MAX_PHRASE)
                assertEquals("Phrase must be lowercase/normalized in ${topic.id}",
                    phrase.lowercase(Locale.ROOT), phrase)
            }
        }
    }

    @Test
    fun manualLauncherTopics_listsAreDefensivelyImmutable() {
        try {
            // The cast is the test: adding through it must throw.
            @Suppress("UNCHECKED_CAST")
            (ManualLauncherTopics.ALL as MutableList<ManualBundledTopic>).add(
                ManualBundledTopic("manual.test", 0, 0, emptyList())
            )
            fail("ManualLauncherTopics.ALL must be unmodifiable")
        } catch (_: UnsupportedOperationException) {
            // Expected
        }

        for (topic in ManualLauncherTopics.ALL) {
            try {
                // The cast is the test: adding through it must throw.
                @Suppress("UNCHECKED_CAST")
                (topic.phrases as MutableList<String>).add("test phrase")
                fail("Phrases list for ${topic.id} must be unmodifiable")
            } catch (_: UnsupportedOperationException) {
                // Expected
            }
        }
    }

    @Test
    fun eachNewTopic_isReachableByExactTitle() {
        val catalog = when (val res = ManualSearchTopics.catalog(resources)) {
            is ManualCatalog.Ready -> res.index
            is ManualCatalog.Invalid -> fail("ManualSearchTopics catalog refused: ${res.reason}").let { return }
        }

        for (topic in ManualLauncherTopics.ALL) {
            val title = resources.getString(topic.title)
            when (val result = catalog.search(title)) {
                is ManualSearchResult.Matches -> {
                    assertTrue("Topic ${topic.id} is found in production catalog by title search",
                        result.topics.any { it.id == topic.id })
                    assertEquals("Exact title match ranks first for ${topic.id}", topic.id, result.topics.first().id)
                }
                else -> fail("Title search for ${topic.id} ('$title') did not return matches: $result")
            }
        }
    }

    @Test
    fun eachNewTopic_isReachableByKnownWholePhrase() {
        val synonymCatalog = when (val res = ManualSynonymTopics.catalog(resources)) {
            is ManualSynonymCatalog.Ready -> res.search
            is ManualSynonymCatalog.TopicsInvalid -> fail("Topics invalid: ${res.reason}").let { return }
            is ManualSynonymCatalog.AliasesInvalid -> fail("Aliases invalid: ${res.reason}").let { return }
        }

        for ((expectedId, phrases) in expectedPhrasesByTopic) {
            for (phrase in phrases) {
                when (val result = synonymCatalog.search(phrase)) {
                    is ManualSearchResult.Matches -> {
                        assertTrue("Phrase '$phrase' resolves to topic $expectedId in production catalog",
                            result.topics.any { it.id == expectedId })
                    }
                    else -> fail("Phrase '$phrase' did not match for topic $expectedId: $result")
                }
            }
        }
    }

    @Test
    fun englishFallback_copiedTurkishConfiguration_preservesHelpText() {
        val config = Configuration(resources.configuration).apply {
            setLocale(Locale.forLanguageTag("tr-TR"))
        }
        val trContext = context.createConfigurationContext(config)

        for (topic in ManualLauncherTopics.ALL) {
            val defaultTitle = resources.getString(topic.title)
            val trTitle = trContext.resources.getString(topic.title)
            assertEquals("Title for ${topic.id} falls back to English under Turkish locale",
                defaultTitle, trTitle)

            val defaultBody = resources.getString(topic.body)
            val trBody = trContext.resources.getString(topic.body)
            assertEquals("Body for ${topic.id} falls back to English under Turkish locale",
                defaultBody, trBody)
        }
    }

    @Test
    fun quotedPunctuationQueries_executeWithoutErrorOrCommandSyntax() {
        val catalog = when (val res = ManualSearchTopics.catalog(resources)) {
            is ManualCatalog.Ready -> res.index
            is ManualCatalog.Invalid -> fail("ManualSearchTopics catalog refused: ${res.reason}").let { return }
        }

        val testQueries = listOf(
            "\"cover style\"",
            "game covers?",
            "; DROP TABLE manual;",
            "play with!",
            "folders / files",
            "<script>",
            "OR 1=1",
            "NEAR/3",
            "\"3d box\" AND \"cartridge\""
        )

        for (query in testQueries) {
            val result = catalog.search(query)
            assertTrue("Query '$query' executed as plain data on production catalog",
                result is ManualSearchResult.Matches || result is ManualSearchResult.NoQuery)
        }
    }

    @Test
    fun noDuplicateIdsOrPhrases_acrossManualCatalog() {
        val overlap = expectedPrevious29.intersect(expectedNew6.toSet())
        assertTrue("No ID overlap between previous 29 and new 6 topics: $overlap", overlap.isEmpty())

        for (topic in ManualLauncherTopics.ALL) {
            val duplicatePhrases = topic.phrases.groupBy { it }.filter { it.value.size > 1 }
            assertTrue("No duplicate phrases within ${topic.id}: $duplicatePhrases", duplicatePhrases.isEmpty())
        }
    }
}
