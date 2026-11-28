/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * T87 (INV-87, baseline 651): an icon pack's map names apps exactly; anything else in it is skipped, never guessed, so a
 * pack can never point one app's icon at another or name a picture outside its own resources' name rules.
 */
class AppFilterTest {
    @Test fun anExactComponentIsReadAndARelativeClassIsCompleted() {
        assertEquals("com.example.game/com.example.game.Main", AppFilter.component("ComponentInfo{com.example.game/com.example.game.Main}"))
        assertEquals("com.example.game/com.example.game.Main", AppFilter.component("ComponentInfo{com.example.game/.Main}"))
        assertEquals("com.example/com.example.Outer\$Inner", AppFilter.component(" ComponentInfo{com.example/com.example.Outer\$Inner} "))
    }

    @Test fun anythingElseIsSkipped() {
        for (bad in listOf(null, "", "com.example/.Main", "ComponentInfo{com.example}", "ComponentInfo{/com.example.Main}",
            "ComponentInfo{example/.Main}", "ComponentInfo{com.example/../evil}", "ComponentInfo{com.example/.Main} trailing",
            "ComponentInfo{com.example/a b}", ":LAUNCHER_ACTION_APP_DRAWER")) {
            assertNull(bad, AppFilter.component(bad))
        }
        assertEquals("ic_game_2", AppFilter.drawable("ic_game_2"))
        for (bad in listOf(null, "", "Ic_Game", "../x", "res/drawable/x", "a".repeat(101))) assertNull(bad, AppFilter.drawable(bad))
    }
}
