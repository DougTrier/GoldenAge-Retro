/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.ScreenScraperGenreMap.Observation
import com.goldenageretro.persistence.ScreenScraperGenreMap.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ScreenScraper's numeric genres to Goldenage's canonical genres (baseline 122; INV-09/47/48/89/90/152/166/332): only
 * the shipped, reviewed table maps an ID; an unknown positive ID is kept as unmapped and never guessed from a
 * neighbour; bad or too many IDs reject the whole observation; results are immutable and sorted. The expected table
 * below is the reviewed baseline-122 table written out, never read back from the product. Fixed values only; nothing
 * is read or written.
 */
class ScreenScraperGenreMapTest {
    /** The reviewed mapped rows of baseline 122, written out: source ID to canonical ID. */
    private val mapped = mapOf(
        1 to "beat-em-up", 7 to "platform", 8 to "role-playing", 10 to "action", 13 to "adventure", 14 to "fighting",
        26 to "puzzle", 27 to "strategy", 28 to "racing", 30 to "educational", 31 to "pinball", 32 to "light-gun",
        33 to "board-card", 34 to "compilation", 40 to "simulation", 42 to "board-card", 79 to "shoot-em-up",
        320 to "casino", 425 to "music", 685 to "sports", 2646 to "shooter", 2647 to "board-card", 2650 to "sports",
        2846 to "american-football", 2847 to "football", 2851 to "shoot-em-up", 2852 to "basketball",
        2853 to "baseball", 2860 to "casino", 2861 to "wrestling", 2864 to "puzzle", 2867 to "tennis",
        2869 to "board-card", 2870 to "shoot-em-up", 2871 to "racing", 2872 to "casino", 2874 to "fighting",
        2875 to "skating", 2876 to "shooter", 2877 to "sports", 2878 to "sports", 2881 to "shooter",
        2882 to "board-card", 2883 to "sports", 2884 to "racing", 2885 to "fighting", 2887 to "platform",
        2888 to "racing", 2889 to "shooter", 2891 to "puzzle", 2892 to "shooter", 2893 to "racing",
        2896 to "platform", 2897 to "platform", 2899 to "shooter", 2900 to "shooter", 2901 to "sports",
        2902 to "sports", 2903 to "run-and-gun", 2906 to "sports", 2909 to "action", 2910 to "shooter",
        2911 to "racing", 2912 to "puzzle", 2913 to "golf", 2914 to "fighting", 2915 to "platform", 2917 to "action",
        2918 to "sports", 2919 to "sports", 2920 to "fighting", 2921 to "shooter", 2922 to "fighting",
        2923 to "puzzle", 2924 to "racing", 2925 to "music", 2928 to "shooter", 2929 to "boxing", 2932 to "casino",
        2933 to "hockey", 2934 to "shooter", 2937 to "action", 2938 to "shooter", 2940 to "shooter",
        2943 to "racing", 2944 to "casino", 2945 to "shooter", 2947 to "sports", 2948 to "sports",
        2949 to "board-card", 2950 to "casino", 2953 to "racing", 2955 to "shoot-em-up", 2956 to "board-card",
        2957 to "fighting", 2958 to "board-card", 2960 to "sports", 2961 to "board-card", 2966 to "sports",
        2968 to "sports", 2970 to "sports", 2971 to "sports", 2973 to "racing", 3024 to "shooter", 3028 to "sports",
        3034 to "sports", 3237 to "point-and-click", 3566 to "action-adventure", 20670 to "adventure",
        20672 to "adventure", 20674 to "visual-novel", 20676 to "adventure", 20678 to "adventure",
        20680 to "adventure", 20682 to "simulation", 20684 to "life-sim", 20688 to "action-rpg",
        20690 to "role-playing", 20692 to "dungeon-crawler", 20694 to "tactical-rpg", 20696 to "role-playing",
        20698 to "role-playing", 20700 to "simulation", 20702 to "simulation", 23258 to "sports", 23278 to "sports",
        25726 to "sports", 26363 to "shooter", 26635 to "sports", 26638 to "sports", 27530 to "sports",
        28579 to "music", 28582 to "music", 28585 to "music",
    )

    /** The reviewed rows of baseline 122 deliberately left unmapped. */
    private val unmapped = setOf(39, 171, 323, 413, 2648, 2649, 2844, 2855, 2879, 2890, 2894, 2895, 2904, 2931, 2951,
        2952, 2954, 2962, 2964, 2965, 2967, 2969, 2974, 3192, 3511)

    /** Every ID up to well past the highest reviewed one: enough to find any row the product added. */
    private val scanned = 1..40_000

    private fun complete(sources: Set<Int>, canonical: Set<String>, unknown: Set<Int>) =
        Observation.Complete(1, 1, sources.toSortedSet(), canonical.toSortedSet(), unknown.toSortedSet())
    private fun map(vararg ids: Int) = ScreenScraperGenreMap.map(ids.toList())
    private fun rejected(reason: Reason) = Observation.Rejected(reason)

    /** A finite list that reports one ID but offers [offered], counting each one handed out. */
    private class UnderReported(private val offered: Int, private val id: (Int) -> Int) :
        java.util.AbstractList<Int>() {
        var visits = 0
            private set
        override val size: Int get() = 1
        override fun get(index: Int): Int = id(index)
        override fun iterator(): MutableIterator<Int> = object : MutableIterator<Int> {
            private var next = 0
            override fun hasNext() = next < offered
            override fun next(): Int {
                if (!hasNext()) throw NoSuchElementException()
                visits++
                return id(next++)
            }
            override fun remove() = throw UnsupportedOperationException()
        }
    }

    @Test fun `the mapping and catalog versions are both one`() {
        assertEquals(1, ScreenScraperGenreMap.VERSION)
        assertEquals(1, ScreenScraperGenreMap.CATALOG_VERSION)
        assertEquals(GenreWords.VERSION, ScreenScraperGenreMap.CATALOG_VERSION)
        assertEquals(64, ScreenScraperGenreMap.MAX_ENTRIES)
    }

    @Test fun `every reviewed mapped row gives exactly its canonical genre`() {
        assertEquals(134, mapped.size)
        for ((source, canonical) in mapped) assertEquals("$source", canonical, ScreenScraperGenreMap.canonical(source))
    }

    @Test fun `every reviewed unmapped row stays unmapped`() {
        assertEquals(25, unmapped.size)
        for (source in unmapped) {
            assertTrue("$source is reviewed", ScreenScraperGenreMap.reviewed(source))
            assertNull("$source", ScreenScraperGenreMap.canonical(source))
        }
        assertEquals(complete(unmapped, emptySet(), unmapped), ScreenScraperGenreMap.map(unmapped))
    }

    @Test fun `exactly the hundred and fifty nine reviewed IDs are reviewed and mapped as the table says`() {
        assertEquals(mapped.keys + unmapped, scanned.filter { ScreenScraperGenreMap.reviewed(it) }.toSet())
        assertEquals(mapped, scanned.mapNotNull { id -> ScreenScraperGenreMap.canonical(id)?.let { id to it } }.toMap())
    }

    @Test fun `every output is a canonical genre of the shipped catalog`() {
        assertTrue(mapped.values.all { it in GenreWords.IDS })
        assertTrue(scanned.mapNotNull { ScreenScraperGenreMap.canonical(it) }.all { it in GenreWords.IDS })
    }

    @Test fun `an unknown positive ID is valid and unmapped`() {
        assertFalse(ScreenScraperGenreMap.reviewed(5_000))
        assertEquals(complete(setOf(5_000), emptySet(), setOf(5_000)), map(5_000))
    }

    @Test fun `an unknown ID next to a known one is never guessed from it`() {
        for (near in listOf(2, 6, 9, 2645, 2898, 20671, 20689, 28580)) {
            assertNull("$near", ScreenScraperGenreMap.canonical(near))
            assertEquals("$near", complete(setOf(near), emptySet(), setOf(near)), map(near))
        }
    }

    @Test fun `zero is refused`() {
        assertEquals(rejected(Reason.InvalidId), map(0))
        assertNull(ScreenScraperGenreMap.canonical(0))
    }

    @Test fun `a negative ID is refused`() {
        assertEquals(rejected(Reason.InvalidId), map(-1))
        assertEquals(rejected(Reason.InvalidId), map(Int.MIN_VALUE))
        assertEquals("never a negated known ID", rejected(Reason.InvalidId), map(-8))
    }

    @Test fun `the largest ID is valid and unknown`() {
        assertEquals(complete(setOf(Int.MAX_VALUE), emptySet(), setOf(Int.MAX_VALUE)), map(Int.MAX_VALUE))
    }

    @Test fun `no IDs is a complete empty observation`() {
        val empty = map()
        assertEquals(complete(emptySet(), emptySet(), emptySet()), empty)
        assertEquals(1, (empty as Observation.Complete).mappingVersion)
        assertEquals(1, empty.catalogVersion)
    }

    @Test fun `a repeated ID is one genre`() {
        assertEquals(complete(setOf(8, 5_000), setOf("role-playing"), setOf(5_000)), map(8, 5_000, 8, 5_000, 8))
    }

    @Test fun `several IDs for one genre give it once`() {
        assertEquals(complete(setOf(14, 2874, 2885, 2914), setOf("fighting"), emptySet()), map(2914, 14, 2885, 2874))
    }

    @Test fun `every result set iterates in sorted order`() {
        val result = map(28585, 7, 9_999, 2913, 1, 4_444) as Observation.Complete
        assertEquals(listOf(1, 7, 2913, 4_444, 9_999, 28585), result.sourceIds.toList())
        assertEquals(listOf("beat-em-up", "golf", "music", "platform"), result.canonicalIds.toList())
        assertEquals(listOf(4_444, 9_999), result.unmappedSourceIds.toList())
    }

    @Test fun `the order IDs arrive in never matters`() {
        val forward = map(8, 2913, 5_000, 32)
        val backward = map(32, 5_000, 2913, 8)
        assertEquals(complete(setOf(8, 32, 2913, 5_000), setOf("golf", "light-gun", "role-playing"), setOf(5_000)),
            forward)
        assertEquals(forward, backward)
        assertEquals((forward as Observation.Complete).canonicalIds.toList(),
            (backward as Observation.Complete).canonicalIds.toList())
    }

    @Test fun `changing the input afterwards changes nothing`() {
        val ids = mutableListOf(8, 5_000)
        val result = ScreenScraperGenreMap.map(ids)
        assertEquals("the input is untouched", listOf(8, 5_000), ids)
        ids.clear()
        ids += 28
        assertEquals(complete(setOf(8, 5_000), setOf("role-playing"), setOf(5_000)), result)
    }

    @Test fun `the canonical set cannot be changed`() {
        val result = map(8)
        assertEquals(complete(setOf(8), setOf("role-playing"), emptySet()), result)
        val exposed = (result as Observation.Complete).canonicalIds as MutableSet<String>
        assertTrue(runCatching { exposed.add("racing") }.exceptionOrNull() is UnsupportedOperationException)
        assertEquals(setOf("role-playing"), result.canonicalIds)
    }

    @Test fun `the source set cannot be changed`() {
        val result = map(8)
        assertEquals(complete(setOf(8), setOf("role-playing"), emptySet()), result)
        val exposed = (result as Observation.Complete).sourceIds as MutableSet<Int>
        assertTrue(runCatching { exposed.add(28) }.exceptionOrNull() is UnsupportedOperationException)
        assertEquals(setOf(8), result.sourceIds)
    }

    @Test fun `the unmapped set cannot be changed`() {
        val result = map(5_000)
        assertEquals(complete(setOf(5_000), emptySet(), setOf(5_000)), result)
        val exposed = (result as Observation.Complete).unmappedSourceIds as MutableSet<Int>
        assertTrue(runCatching { exposed.remove(5_000) }.exceptionOrNull() is UnsupportedOperationException)
        assertEquals(setOf(5_000), result.unmappedSourceIds)
    }

    @Test fun `sixty four entries are accepted`() {
        val ids = (1..64).map { 10_000 + it }
        assertEquals(complete(ids.toSet(), emptySet(), ids.toSet()), ScreenScraperGenreMap.map(ids))
        val repeats = List(64) { 8 }
        assertEquals("entries, not distinct IDs, are counted", complete(setOf(8), setOf("role-playing"), emptySet()),
            ScreenScraperGenreMap.map(repeats))
    }

    @Test fun `sixty five entries are refused`() {
        assertEquals(rejected(Reason.TooManyEntries), ScreenScraperGenreMap.map((1..65).map { 10_000 + it }))
        assertEquals("repeats count too", rejected(Reason.TooManyEntries), ScreenScraperGenreMap.map(List(65) { 8 }))
    }

    @Test fun `a collection that understates its size is read no further than sixty five entries`() {
        val lying = UnderReported(1_000) { 8 }
        assertEquals(rejected(Reason.TooManyEntries), ScreenScraperGenreMap.map(lying))
        assertTrue("at most sixty five are taken: ${lying.visits}", lying.visits <= 65)
    }

    @Test fun `one invalid ID refuses the whole batch, never its valid part`() {
        assertEquals(rejected(Reason.InvalidId), map(8, 28, 0))
        assertEquals(rejected(Reason.InvalidId), map(8, -28, 2913))
        assertEquals(rejected(Reason.InvalidId), map(-1, 8))
    }

    @Test fun `known and unknown IDs are kept apart`() {
        assertEquals(complete(setOf(7, 39, 2913, 7_777), setOf("golf", "platform"), setOf(39, 7_777)),
            map(7, 39, 2913, 7_777))
    }

    @Test fun `role playing source genres keep their exact children`() {
        assertEquals(complete(setOf(8, 20688, 20692, 20694),
            setOf("role-playing", "action-rpg", "dungeon-crawler", "tactical-rpg"), emptySet()),
            map(8, 20688, 20692, 20694))
        assertTrue(GenreWords.matches("role-playing", setOf("tactical-rpg")))
    }

    @Test fun `sports source genres keep their exact children`() {
        val children = mapOf(2846 to "american-football", 2847 to "football", 2852 to "basketball",
            2853 to "baseball", 2861 to "wrestling", 2867 to "tennis", 2875 to "skating", 2913 to "golf",
            2929 to "boxing", 2933 to "hockey")
        for ((source, canonical) in children) {
            assertEquals("$source", complete(setOf(source), setOf(canonical), emptySet()), map(source))
            assertEquals("$source", "sports", GenreWords.PARENT[canonical])
        }
    }

    @Test fun `adventure and shooter source genres keep their exact children`() {
        assertEquals(complete(setOf(3237, 3566, 20674), setOf("point-and-click", "action-adventure", "visual-novel"),
            emptySet()), map(3237, 3566, 20674))
        assertEquals(complete(setOf(32, 79, 2903), setOf("light-gun", "shoot-em-up", "run-and-gun"), emptySet()),
            map(32, 79, 2903))
    }

    @Test fun `broad source genres stay broad`() {
        // First-person and plane-racing source genres keep only their broad genre: no subtype is guessed for them.
        for (source in listOf(2646, 2876, 2881, 2889, 2892, 2899, 2900, 2910, 2921, 2928, 2934, 2938, 2940, 2945,
            3024, 26363)) {
            assertEquals("$source", "shooter", ScreenScraperGenreMap.canonical(source))
        }
        for (source in listOf(28, 2871, 2884, 2888, 2893, 2911, 2924, 2943, 2953, 2973)) {
            assertEquals("$source", "racing", ScreenScraperGenreMap.canonical(source))
        }
    }

    @Test fun `absent is not the same as a complete empty observation`() {
        assertNotEquals(Observation.Absent, map())
        assertTrue(map() is Observation.Complete)
    }

    @Test fun `no source ID is ever given a kart, first person, flight or party genre`() {
        val given = scanned.mapNotNull { ScreenScraperGenreMap.canonical(it) }.toSet()
        for (never in listOf("kart-racing", "first-person-shooter", "flight", "party")) {
            assertFalse(never, never in given)
        }
    }

    @Test fun `the same IDs always resolve to the same result`() {
        val first = map(2914, 8, 5_000, 28585)
        repeat(3) {
            val again = map(2914, 8, 5_000, 28585)
            assertEquals(first, again)
            assertEquals((first as Observation.Complete).canonicalIds.toList(),
                (again as Observation.Complete).canonicalIds.toList())
        }
    }

    @Test fun `a refusal carries only its reason, never the input`() {
        val refused = map(8, -123_456_789)
        assertEquals(rejected(Reason.InvalidId), refused)
        assertFalse(refused.toString().contains("123456789"))
        assertFalse(ScreenScraperGenreMap.map(List(65) { 987_654_321 }).toString().contains("987654321"))
    }
}
