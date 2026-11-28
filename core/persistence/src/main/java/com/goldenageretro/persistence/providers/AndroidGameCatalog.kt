/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

/**
 * The pure native Android game catalog (baseline 293; INV-02/07/09/17/27/191). One observation of public launcher
 * game entries becomes one group per exact package and profile, each keeping every exact launcher target. A label is
 * presentation only: equal titles never merge packages or profiles, and a title never becomes identity. Admitted
 * strings are kept exactly, never cleaned. Exact repeated records count once; a target observed with contradictory
 * titles is excluded with every one of its records rejected, never resolved by picking a winner. The result is a
 * copied presence-only observation: it never asserts absence, creates an identity, persists, reads Android or launches.
 */
object AndroidGameCatalog {
    const val MAX_RECORDS = 8192
    const val MAX_PACKAGE = 256
    const val MAX_ACTIVITY = 512
    const val MAX_TITLE = 256

    /** Throws IllegalArgumentException, before any processing, for more than [MAX_RECORDS] records. */
    fun collect(candidates: List<AndroidGameCandidate>): AndroidGameCatalogResult {
        require(candidates.size <= MAX_RECORDS) { "at most $MAX_RECORDS candidate records" }
        val records = candidates.toList()
        var rejected = 0
        val admitted = ArrayList<AndroidGameCandidate>(records.size)
        for (record in records) if (admissible(record)) admitted += record else rejected++
        // Every admitted record per exact target, then that target's distinct titles.
        val byTarget = admitted.groupBy { it.locator }
        val targets = ArrayList<AndroidGameCandidate>(byTarget.size)
        for ((_, observations) in byTarget) {
            if (observations.map { it.observedTitle }.toSet().size == 1) targets += observations.first()
            else rejected += observations.size
        }
        // One group per exact profile and package, ordered by profile serial, then package name.
        val groups = targets.groupBy { it.locator.userSerial to it.locator.packageName }
            .toSortedMap(compareBy<Pair<Long, String>>({ it.first }, { it.second }))
            .map { (key, members) ->
                val sorted = members.sortedBy { it.locator.activityName }
                AndroidGameGroup(key.second, key.first, sorted.first().observedTitle, sorted.map { it.locator })
            }
        return AndroidGameCatalogResult(groups, rejected)
    }

    /** Nonblank, control-free and bounded package, activity and title, judged on the exact admitted strings. */
    private fun admissible(record: AndroidGameCandidate): Boolean {
        val locator = record.locator
        return valid(locator.packageName, MAX_PACKAGE) && valid(locator.activityName, MAX_ACTIVITY) &&
            valid(record.observedTitle, MAX_TITLE)
    }

    private fun valid(value: String, max: Int): Boolean =
        value.length <= max && value.isNotBlank() && value.none { Character.isISOControl(it) }
}
