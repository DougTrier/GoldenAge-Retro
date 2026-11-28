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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline733: old help cannot deny full theming just because a later topic describes it correctly. */
@RunWith(AndroidJUnit4::class)
class ManualAppearanceHelpCurrentTest {
    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun theOriginalAppearanceTopicNamesTheLiveEditorAndKeptEdits() {
        val body = resources.getString(R.string.manual_appearance)
        assertTrue("old appearance help names Settings and Appearance", body.contains("Settings › Theming"))
        assertTrue("ordinary edits are kept without Save", body.contains("kept") && body.contains("soon"))
        assertTrue("Undo is explained", body.contains("Undo"))
        assertTrue("Reset is explained", body.contains("Reset"))
        assertFalse("help must not deny the shipped controls", body.contains("no theme choices"))
        assertTrue("Android font-size guidance stays", body.contains("Text follows Android’s own font size setting"))
    }

    @Test fun bothAppearanceTopicsRemainFindableInTheBundledSearch() {
        val built = ManualSearchTopics.catalog(resources)
        assertTrue("the bundled catalog builds", built is ManualCatalog.Ready)
        if (built is ManualCatalog.Ready) {
            val matches = built.index.search("Goldenage")
            assertTrue("appearance help has search results", matches is ManualSearchResult.Matches)
            if (matches is ManualSearchResult.Matches) {
                val ids = matches.topics.map { it.id }
                assertTrue("original appearance topic stays", "manual.appearance" in ids)
                assertTrue("new appearance topic stays", "manual.look" in ids)
            }
        }
    }
}
