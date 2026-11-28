/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Goldenage never says it starts a game in an app that cannot be told which game to start (INV-744). On the Thor,
 * 2026-11-03, Steam Link 1.4.5 handles no `steam://run` link and publishes no shortcuts, and the Xbox app 2610.2.3
 * publishes none and documents no game link: Goldenage can only open them, so the words say the player chooses the
 * game there, and that the app, not Goldenage, is why.
 */
class StreamingAppsCopyTest {
    private val values = SourceRule.directory("src/main/res/values",
        rule = "no screen names a streaming app it does not support")
    private fun string(name: String): String = values.listFiles()!!.filter { it.extension == "xml" }
        .firstNotNullOf { file -> Regex("<string name=\"$name\">(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .find(file.readText())?.groupValues?.get(1) }

    @Test fun steamGamesAreNeverSaidToStartInSteamLink() {
        for (name in listOf("steam_tile_line", "manual617_steam_body")) {
            val text = string(name).lowercase()
            assertFalse(name, "started through steam link" in text || "starts them through steam link" in text)
        }
        assertTrue(string("manual617_steam_body").contains("choose the game in Steam Link"))
    }

    @Test fun onlyAppsThatOfferGameShortcutsAreNamedForThem() {
        for (name in listOf("shortcuts_subtitle", "manual617_steam_body")) {
            val text = string(name)
            assertFalse(name, Regex("Moonlight, GameNative, Steam Link or the Xbox app").containsMatchIn(text))
            assertTrue(name, text.contains("Steam Link and the Xbox app don\u2019t offer game shortcuts") ||
                text.contains("Steam Link and the Xbox app don\\'t offer game shortcuts"))
        }
    }
}
