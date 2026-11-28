/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import java.util.Collections

/** One canonical catalog row; resource labels are presentation, never command values. */
internal data class GenreLabel(val id: String, val resource: Int, val parent: String?)

/** Shipped version1 order and English-fallback Android labels (baseline141; INV-152/166/332). */
internal object GenreLabels {
    val rows: List<GenreLabel> = Collections.unmodifiableList(listOf(
        GenreLabel("action", R.string.genre_label_action, null),
        GenreLabel("beat-em-up", R.string.genre_label_beat_em_up, "action"),
        GenreLabel("hack-and-slash", R.string.genre_label_hack_and_slash, "action"),
        GenreLabel("adventure", R.string.genre_label_adventure, null),
        GenreLabel("point-and-click", R.string.genre_label_point_and_click, "adventure"),
        GenreLabel("action-adventure", R.string.genre_label_action_adventure, "adventure"),
        GenreLabel("visual-novel", R.string.genre_label_visual_novel, "adventure"),
        GenreLabel("fighting", R.string.genre_label_fighting, null),
        GenreLabel("platform", R.string.genre_label_platform, null),
        GenreLabel("shooter", R.string.genre_label_shooter, null),
        GenreLabel("shoot-em-up", R.string.genre_label_shoot_em_up, "shooter"),
        GenreLabel("first-person-shooter", R.string.genre_label_first_person_shooter, "shooter"),
        GenreLabel("light-gun", R.string.genre_label_light_gun, "shooter"),
        GenreLabel("run-and-gun", R.string.genre_label_run_and_gun, "shooter"),
        GenreLabel("racing", R.string.genre_label_racing, null),
        GenreLabel("kart-racing", R.string.genre_label_kart_racing, "racing"),
        GenreLabel("sports", R.string.genre_label_sports, null),
        GenreLabel("football", R.string.genre_label_football, "sports"),
        GenreLabel("american-football", R.string.genre_label_american_football, "sports"),
        GenreLabel("basketball", R.string.genre_label_basketball, "sports"),
        GenreLabel("baseball", R.string.genre_label_baseball, "sports"),
        GenreLabel("golf", R.string.genre_label_golf, "sports"),
        GenreLabel("tennis", R.string.genre_label_tennis, "sports"),
        GenreLabel("hockey", R.string.genre_label_hockey, "sports"),
        GenreLabel("wrestling", R.string.genre_label_wrestling, "sports"),
        GenreLabel("boxing", R.string.genre_label_boxing, "sports"),
        GenreLabel("skating", R.string.genre_label_skating, "sports"),
        GenreLabel("role-playing", R.string.genre_label_role_playing, null),
        GenreLabel("action-rpg", R.string.genre_label_action_rpg, "role-playing"),
        GenreLabel("tactical-rpg", R.string.genre_label_tactical_rpg, "role-playing"),
        GenreLabel("dungeon-crawler", R.string.genre_label_dungeon_crawler, "role-playing"),
        GenreLabel("strategy", R.string.genre_label_strategy, null),
        GenreLabel("real-time-strategy", R.string.genre_label_real_time_strategy, "strategy"),
        GenreLabel("turn-based-strategy", R.string.genre_label_turn_based_strategy, "strategy"),
        GenreLabel("puzzle", R.string.genre_label_puzzle, null),
        GenreLabel("simulation", R.string.genre_label_simulation, null),
        GenreLabel("flight", R.string.genre_label_flight, "simulation"),
        GenreLabel("life-sim", R.string.genre_label_life_sim, "simulation"),
        GenreLabel("music", R.string.genre_label_music, null),
        GenreLabel("pinball", R.string.genre_label_pinball, null),
        GenreLabel("board-card", R.string.genre_label_board_card, null),
        GenreLabel("casino", R.string.genre_label_casino, "board-card"),
        GenreLabel("party", R.string.genre_label_party, null),
        GenreLabel("educational", R.string.genre_label_educational, null),
        GenreLabel("compilation", R.string.genre_label_compilation, null)
    ))
    private val byId = rows.associateBy { it.id }

    /** Unknown IDs are unavailable, never raw IDs presented as a localized genre. */
    fun resource(id: String): Int = byId[id]?.resource ?: R.string.genre_label_unavailable

    /** A bounded actual or desired choice, retaining reset and explicit empty semantics. */
    fun choice(resources: Resources, ids: List<String>?, labels: GenreSqlLabels? = null): String = when {
        ids == null -> resources.getString(R.string.genre_metadata)
        ids.isEmpty() -> resources.getString(R.string.genre_none)
        else -> ids.joinToString(", ") { labels?.label(resources, it) ?: resources.getString(resource(it)) }
    }
}
