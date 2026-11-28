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
import com.goldenageretro.persistence.LibraryPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-839 (the Thor, 2026-11-05: "PC and Steam is on the list twice", and Android was too): every provider row in the
 * platform list has a name of its own, different from every place row and from every other provider row.
 */
@RunWith(AndroidJUnit4::class)
class ProviderRowNames1152Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun noProviderRowSharesANameWithAPlaceOrAnotherRow() {
        val places = listOf(R.string.reel_title, R.string.android_games_title, R.string.collections_title,
            R.string.discover_title, R.string.shortcuts_title, R.string.browser_all_platforms, R.string.browser_hidden_row,
            R.string.browser_favorites_row).map(context::getString)
        val rows = LibraryPages.PROVIDER_ROWS.map { context.getString(providerRowNameRes(it)) }
        assertEquals("each provider row its own name: $rows", rows.size, rows.toSet().size)
        for (row in rows) assertTrue("\"$row\" is also a place", row !in places)
    }
}
