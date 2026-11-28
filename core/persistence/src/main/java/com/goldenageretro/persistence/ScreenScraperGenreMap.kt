/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Collections
import java.util.TreeSet

/**
 * ScreenScraper's numeric genre IDs to Goldenage's canonical genres (GENRE-CONTRACT.md; baseline 122; INV-152/166/332).
 * Only the shipped table below, reviewed against ScreenScraper's `genresListe` of 2026-10-01 (159 IDs; the service
 * reported no version), maps an ID. Its names, languages and parents are never consulted at run time: an ID not in the
 * table is kept as unmapped, never guessed from a parent, a name or a neighbouring number. Broad source genres stay
 * broad. The table must be reviewed again, with a new [VERSION], when ScreenScraper's taxonomy changes.
 *
 * Pure: it maps IDs it is given and keeps nothing; storing an observation, and whether a source may be used, are
 * separate.
 */
object ScreenScraperGenreMap {
    /** The reviewed table's revision. */
    const val VERSION: Int = 1

    /** The canonical catalog ([GenreWords.VERSION]) the table maps into. */
    const val CATALOG_VERSION: Int = GenreWords.VERSION

    /** The most genre entries one observation may hold, repeats included. */
    const val MAX_ENTRIES: Int = 64

    /** Why an observation was refused; never any of its input. */
    enum class Reason { InvalidId, TooManyEntries, MalformedPayload }

    /** What one source answer says about a game's genres. */
    sealed interface Observation {
        /** The answer said nothing about genres: not the same as saying there are none. */
        data object Absent : Observation

        /**
         * Every entry was read: its distinct [sourceIds], the [canonicalIds] the table gives them, and the
         * [unmappedSourceIds] it gives nothing. Each set is unmodifiable and iterates in sorted order; all may be
         * empty.
         */
        data class Complete(val mappingVersion: Int, val catalogVersion: Int, val sourceIds: Set<Int>,
            val canonicalIds: Set<String>, val unmappedSourceIds: Set<Int>) : Observation

        /** The genres could not be read; nothing from the answer is kept. */
        data class Rejected(val reason: Reason) : Observation
    }

    /** True when [sourceId] is in the reviewed table, mapped or deliberately not. */
    fun reviewed(sourceId: Int): Boolean = TABLE.containsKey(sourceId)

    /** The canonical genre the reviewed table gives [sourceId], or null for an unmapped or unknown ID. */
    fun canonical(sourceId: Int): String? = TABLE[sourceId]

    /**
     * [sourceIds] mapped as one observation. The reported size is not trusted: at most [MAX_ENTRIES] + 1 entries are
     * visited and [MAX_ENTRIES] kept, and more is refused. An ID below one refuses the whole observation. Repeats are
     * one genre. Nothing of [sourceIds] is changed or retained.
     */
    fun map(sourceIds: Collection<Int>): Observation {
        val sources = TreeSet<Int>()
        val refusal = collect(sourceIds, sources)
        if (refusal != null) return Observation.Rejected(refusal)
        val canonical = TreeSet<String>()
        val unmapped = TreeSet<Int>()
        for (id in sources) {
            val genre = TABLE[id]
            if (genre == null) unmapped += id else canonical += genre
        }
        return Observation.Complete(VERSION, CATALOG_VERSION, Collections.unmodifiableSortedSet(sources),
            Collections.unmodifiableSortedSet(canonical), Collections.unmodifiableSortedSet(unmapped))
    }

    /**
     * The distinct IDs of [ids] into [into], or why they are refused. The cap is checked before each entry is kept, so
     * a collection that understates its size is read no further than one entry past it.
     */
    private fun collect(ids: Collection<Int>, into: MutableSet<Int>): Reason? {
        var refusal = if (ids.size > MAX_ENTRIES) Reason.TooManyEntries else null
        val iterator = ids.iterator()
        var entries = 0
        while (refusal == null && iterator.hasNext()) {
            val id = iterator.next()
            entries++
            refusal = when {
                entries > MAX_ENTRIES -> Reason.TooManyEntries
                id < 1 -> Reason.InvalidId
                else -> null
            }
            if (refusal == null) into += id
        }
        return refusal
    }

    /**
     * Baseline 122's reviewed rows, mapping revision 1 of 2026-10-01: source ID to canonical ID, null where the review
     * deliberately mapped nothing (quiz, casual, adult, hunting and fishing, various, system, utilities, demo and
     * unknown or unnamed genres). First-person and plane-racing genres map only to shooter and racing.
     */
    private val TABLE: Map<Int, String?> = mapOf(
        1 to "beat-em-up", 7 to "platform", 8 to "role-playing", 10 to "action", 13 to "adventure", 14 to "fighting",
        26 to "puzzle", 27 to "strategy", 28 to "racing", 30 to "educational", 31 to "pinball", 32 to "light-gun",
        33 to "board-card", 34 to "compilation", 39 to null, 40 to "simulation", 42 to "board-card",
        79 to "shoot-em-up", 171 to null, 320 to "casino", 323 to null, 413 to null, 425 to "music", 685 to "sports",
        2646 to "shooter", 2647 to "board-card", 2648 to null, 2649 to null, 2650 to "sports", 2844 to null,
        2846 to "american-football", 2847 to "football", 2851 to "shoot-em-up", 2852 to "basketball",
        2853 to "baseball", 2855 to null, 2860 to "casino", 2861 to "wrestling", 2864 to "puzzle", 2867 to "tennis",
        2869 to "board-card", 2870 to "shoot-em-up", 2871 to "racing", 2872 to "casino", 2874 to "fighting",
        2875 to "skating", 2876 to "shooter", 2877 to "sports", 2878 to "sports", 2879 to null, 2881 to "shooter",
        2882 to "board-card", 2883 to "sports", 2884 to "racing", 2885 to "fighting", 2887 to "platform",
        2888 to "racing", 2889 to "shooter", 2890 to null, 2891 to "puzzle", 2892 to "shooter", 2893 to "racing",
        2894 to null, 2895 to null, 2896 to "platform", 2897 to "platform", 2899 to "shooter", 2900 to "shooter",
        2901 to "sports", 2902 to "sports", 2903 to "run-and-gun", 2904 to null, 2906 to "sports", 2909 to "action",
        2910 to "shooter", 2911 to "racing", 2912 to "puzzle", 2913 to "golf", 2914 to "fighting",
        2915 to "platform", 2917 to "action", 2918 to "sports", 2919 to "sports", 2920 to "fighting",
        2921 to "shooter", 2922 to "fighting", 2923 to "puzzle", 2924 to "racing", 2925 to "music",
        2928 to "shooter", 2929 to "boxing", 2931 to null, 2932 to "casino", 2933 to "hockey", 2934 to "shooter",
        2937 to "action", 2938 to "shooter", 2940 to "shooter", 2943 to "racing", 2944 to "casino",
        2945 to "shooter", 2947 to "sports", 2948 to "sports", 2949 to "board-card", 2950 to "casino", 2951 to null,
        2952 to null, 2953 to "racing", 2954 to null, 2955 to "shoot-em-up", 2956 to "board-card",
        2957 to "fighting", 2958 to "board-card", 2960 to "sports", 2961 to "board-card", 2962 to null, 2964 to null,
        2965 to null, 2966 to "sports", 2967 to null, 2968 to "sports", 2969 to null, 2970 to "sports",
        2971 to "sports", 2973 to "racing", 2974 to null, 3024 to "shooter", 3028 to "sports", 3034 to "sports",
        3192 to null, 3237 to "point-and-click", 3511 to null, 3566 to "action-adventure", 20670 to "adventure",
        20672 to "adventure", 20674 to "visual-novel", 20676 to "adventure", 20678 to "adventure",
        20680 to "adventure", 20682 to "simulation", 20684 to "life-sim", 20688 to "action-rpg",
        20690 to "role-playing", 20692 to "dungeon-crawler", 20694 to "tactical-rpg", 20696 to "role-playing",
        20698 to "role-playing", 20700 to "simulation", 20702 to "simulation", 23258 to "sports", 23278 to "sports",
        25726 to "sports", 26363 to "shooter", 26635 to "sports", 26638 to "sports", 27530 to "sports",
        28579 to "music", 28582 to "music", 28585 to "music",
    )
}
