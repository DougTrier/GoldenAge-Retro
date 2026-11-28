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

/**
 * INV-772: the Settings group menu's handler stays the same object across redraws. The menu treats a new handler as a
 * new menu and closes; keyed on the tiles, which are rebuilt on every redraw, it never opened on the Thor (2026-11-03),
 * where the counting tiles redraw often, though the emulator's landing test passed. A JVM source check.
 */
class SettingsGroupMenu1111Test {
    private val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }

    @Test fun theGroupHandlerIsKeyedOnTheChosenGroupOnly() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val text = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/SettingsTiles.kt").readText()
        val start = text.indexOf("val choose = remember(")
        assertTrue("the handler is remembered", start >= 0)
        val keys = text.substring(start + "val choose = remember(".length, text.indexOf(')', start))
        assertTrue("keyed on the group", keys.trim() == "category")
        assertFalse("never on the rebuilt tiles", "tiles" in keys)
        assertTrue("the tiles are read live", "val liveTiles by rememberUpdatedState(tiles)" in text)
    }
}
