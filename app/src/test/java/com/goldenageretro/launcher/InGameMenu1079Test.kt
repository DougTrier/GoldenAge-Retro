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
import java.io.File

/**
 * INV-698 (baseline 1079, IMP-32.15 closed as not feasible): Goldenage draws nothing over a running game and reads no
 * input outside its own windows. An overlay that takes the controller takes key focus from the game; one that does not
 * gets no buttons; touches through it are blocked from Android 12; and an accessibility service to watch input is
 * restricted to tools for people with disabilities. The manifest therefore asks for neither.
 */
class InGameMenu1079Test {
    private val manifest = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map(::File)
        .first { it.isFile }.readText()

    @Test fun theAppAsksForNoOverlayOverOtherAppsAndRunsNoAccessibilityService() {
        assertTrue("the real manifest was read", manifest.contains("<manifest") && manifest.contains("MainActivity"))
        assertFalse("no drawing over other apps", manifest.contains("android.permission.SYSTEM_ALERT_WINDOW"))
        assertFalse("no accessibility service", manifest.contains("android.permission.BIND_ACCESSIBILITY_SERVICE"))
        assertFalse("no accessibility service", manifest.contains("android.accessibilityservice.AccessibilityService"))
    }
}
