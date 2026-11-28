/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1064 (INV-670): on the Thor's short top screen the code opened below the fold. The real nearby page is
 * started; in a short scrolling page whose panel begins below the fold, its code is brought into view.
 */
@RunWith(AndroidJUnit4::class)
class NearbyPanelInView1064Test {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @After fun stop() {
        NearbyShare.stop(context)
        ui.waitUntil(15_000) { NearbyShare.now.value !is Nearby.Open }
    }

    @Test fun theCodeIsBroughtIntoViewWhenThePageOpens() {
        ui.setContent {
            Box(Modifier.requiredSize(785.dp, 300.dp)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(400.dp))
                    NearbyPanel(theme)
                }
            }
        }
        NearbyShare.start(context)
        ui.waitUntil(30_000) { NearbyShare.now.value is Nearby.Open }
        val open = NearbyShare.now.value as Nearby.Open
        ui.waitForIdle()
        ui.onNodeWithText(context.getString(R.string.share1063_code, open.code)).assertIsDisplayed()
    }
}
