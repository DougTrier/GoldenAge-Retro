/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.util.Collections

/**
 * The bundled Manual's Library help (baseline 259): eight passive topics, in their fixed reading order, appended by the
 * root after the original fifteen. Each binds a stable id to its English title and body resources and to reviewed whole
 * task phrases. Pure data: no Context, Resources, Compose, effect or clock; reading a topic never acts. Every list here
 * is an unmodifiable copy, so nothing outside can change the catalog.
 */
internal object ManualLibraryTopics {
    val ALL: List<ManualBundledTopic> = frozen(
        topic("manual.library_browse", R.string.manual259_library_browse_title, R.string.manual259_library_browse_body,
            "browse games", "platform list", "game cards", "all platforms", "change platform", "game details"),
        topic("manual.library_search", R.string.manual259_library_search_title, R.string.manual259_library_search_body,
            "search games", "find a game", "letters", "sort a to z", "restore ranking", "search scope", "go to page"),
        topic("manual.library_filters", R.string.manual259_library_filters_title, R.string.manual259_library_filters_body,
            "show all", "filter", "clear filter", "reset view", "filters reset", "why did my list change"),
        topic("manual.library_choices", R.string.manual259_library_choices_title, R.string.manual259_library_choices_body,
            "favorite", "remove favorite", "hide game", "hidden games", "show game again", "unhide", "hide platform"),
        topic("manual.game_launch", R.string.manual259_game_launch_title, R.string.manual259_game_launch_body,
            "play game", "play with", "choose emulator", "game wont start", "emulator not installed", "back from game"),
        topic("manual.game_genres", R.string.manual259_game_genres_title, R.string.manual259_game_genres_body,
            "genres", "edit genres", "use metadata", "no genre", "genre not saved", "check saved choice"),
        topic("manual.game_media", R.string.manual259_game_media_title, R.string.manual259_game_media_body,
            "screenscraper", "scrape game", "scrape all titles", "game manual", "my own artwork", "fan art",
            "media choices"),
        topic("manual.library_recovery", R.string.manual259_library_recovery_title, R.string.manual259_library_recovery_body,
            "library unavailable", "game not on device", "folder unavailable", "library paused", "scan stopped",
            "empty library", "nothing matches"),
    )

    private fun topic(id: String, title: Int, body: Int, vararg phrases: String): ManualBundledTopic =
        ManualBundledTopic(id, title, body, frozen(*phrases))

    private fun <T> frozen(vararg items: T): List<T> = Collections.unmodifiableList(items.toList())
}
