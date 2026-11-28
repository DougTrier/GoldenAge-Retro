/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performScrollTo

/**
 * Scrolls a control into view when it sits in a scrolling area, and leaves it alone when it does not: concept R001's
 * header never scrolls, while panels scroll inside themselves only when they must (IMPLEMENTATION-BASELINE-50).
 */
internal fun SemanticsNodeInteraction.scrollIfNeeded(): SemanticsNodeInteraction = try {
    performScrollTo()
} catch (error: AssertionError) {
    if (error.message?.contains("no parent layout with a Scroll") == true) this else throw error
}
