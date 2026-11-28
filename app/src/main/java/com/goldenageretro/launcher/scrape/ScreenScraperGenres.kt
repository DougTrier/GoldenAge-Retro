/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.persistence.ScreenScraperGenreMap
import com.goldenageretro.persistence.ScreenScraperGenreMap.Observation
import com.goldenageretro.persistence.ScreenScraperGenreMap.Reason
import org.json.JSONArray
import org.json.JSONObject

/**
 * The `genres` of a ScreenScraper game answer (`jeuInfos`) as one observation (baseline 122; INV-09/48/90/166).
 * Missing is [Observation.Absent]; an empty list is complete and empty; anything else not a list of entries, each an
 * object with a positive numeric `id`, refuses the whole list rather than keeping its valid part. Only `id` is read:
 * names, short names, parents and the main flag are ignored and never kept. At most [ScreenScraperGenreMap.MAX_ENTRIES]
 * entries are read from the already parsed answer; this is an entry bound, not a defence against deep JSON.
 */
internal object ScreenScraperGenres {
    private const val MAX_DIGITS = 10

    fun read(game: JSONObject): Observation =
        if (game.has("genres")) observation(game.opt("genres")) else Observation.Absent

    /**
     * The list's length is asked once, checked, and that count alone bounds the reading (baseline 122 C1): a list
     * whose length later changes can neither be read past the cap nor end early into a shorter, complete-looking one.
     */
    private fun observation(genres: Any?): Observation {
        val ids = ArrayList<Int>()
        val count = (genres as? JSONArray)?.length()
        val refusal = when {
            genres !is JSONArray || count == null -> Reason.MalformedPayload
            count > ScreenScraperGenreMap.MAX_ENTRIES -> Reason.TooManyEntries
            else -> collect(genres, count, ids)
        }
        return if (refusal != null) Observation.Rejected(refusal) else ScreenScraperGenreMap.map(ids)
    }

    /**
     * The IDs of the first [count] entries into [ids] in order, stopping at the first entry that refuses the whole
     * list; an entry missing within [count] is one of them.
     */
    private fun collect(genres: JSONArray, count: Int, ids: MutableList<Int>): Reason? {
        var refusal: Reason? = null
        var index = 0
        while (refusal == null && index < count) {
            val id = (genres.opt(index++) as? JSONObject)?.opt("id")
            val parsed = idOf(id)
            if (parsed != null) ids += parsed
            refusal = when {
                parsed != null -> null
                id is String || id is Int || id is Long -> Reason.InvalidId
                else -> Reason.MalformedPayload
            }
        }
        return refusal
    }

    /**
     * An entry's `id` as Android's JSON parsed it: a whole number in Int range, or a string of one to ten ASCII digits
     * without a sign, space or leading zero, its length checked before it is converted. Zero and negative numbers pass
     * through for the map to refuse; anything else, including a fraction or a Boolean, is null.
     */
    private fun idOf(value: Any?): Int? = when (value) {
        is Int -> value
        is Long -> value.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        is String -> value.takeIf { it.length in 1..MAX_DIGITS && it[0] in '1'..'9' && it.all { c -> c in '0'..'9' } }
            ?.toLong()?.takeIf { it <= Int.MAX_VALUE }?.toInt()
        else -> null
    }
}
