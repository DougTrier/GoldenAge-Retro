/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeEntryTest {
    private val main = "android.intent.action.MAIN"
    private val home = setOf("android.intent.category.HOME", "android.intent.category.DEFAULT")
    @Test fun actualRoleAndHomeHeaderRequestOnlyNavigation() {
        assertTrue(homeNavigationRequest(true, main, home))
    }
    @Test fun headersNeverGrantTheHomeRole() {
        assertFalse(homeNavigationRequest(false, main, home))
    }
    @Test fun ordinaryAppTvAndUntrustedActionsNeverRequestHomeNavigation() {
        for (categories in listOf(emptySet(), setOf("android.intent.category.LAUNCHER"), setOf("android.intent.category.LEANBACK_LAUNCHER"))) {
            assertFalse(homeNavigationRequest(true, main, categories))
        }
        assertFalse(homeNavigationRequest(true, "android.intent.action.VIEW", home))
        assertFalse(homeNavigationRequest(true, null, home))
    }
}
