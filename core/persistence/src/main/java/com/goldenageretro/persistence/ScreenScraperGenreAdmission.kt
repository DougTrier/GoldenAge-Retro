/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.GenreProvenance.Resolution
import com.goldenageretro.persistence.GenreProvenance.SourceAuthorization
import com.goldenageretro.persistence.GenreProvenance.SourceGenres
import com.goldenageretro.persistence.ScreenScraperGenreMap.Observation

/**
 * One ScreenScraper genre observation admitted, or not, as canonical source genres (GENRE-CONTRACT.md; baseline 130;
 * INV-47/89/90/152/157/159/166/332). The source is always ScreenScraper; the observation must be for the exact game,
 * under ScreenScraper's current authorization epoch, at the current mapping and catalog versions, and agree with the
 * reviewed table: its canonical and unmapped IDs are rebuilt from its source IDs and compared only as bounded copies.
 * Any unmapped ID withholds the whole observation. Absence, an explicit empty answer and a malformed one stay distinct.
 *
 * Pure: no clock, file, network, Android or storage access, and no argument is changed or kept. An accepted result is
 * an observation for [GenreProvenance.resolve], where the user's own choice still wins; it never authorizes a write.
 */
object ScreenScraperGenreAdmission {
    /** The one source these observations come from. */
    const val SOURCE_ID: String = "screenscraper"

    /** Which game an observation is for, the authorization [epoch] it was made under, and its revision and time. */
    data class Stamp(val gameId: String, val epoch: Long, val revision: Long, val atMillis: Long)

    /** Why an observation is set aside without being an error. */
    enum class Ignore { Absent, Disabled, WrongSource, StaleEpoch }

    /** Why an observation cannot be admitted; never any of its input. */
    enum class Refusal {
        InvalidStamp, InvalidAuthorization, Rejected, MappingVersion, CatalogVersion, InvalidSourceIds,
        InvalidUnmappedIds, InvalidCanonicalIds, Inconsistent, Unmapped
    }

    /** What one observation came to. */
    sealed interface Admission {
        /** ScreenScraper's canonical genres for the game, from the reviewed table [mappingVersion] and [sourceIds]. */
        data class Accepted(val source: SourceGenres, val mappingVersion: Int, val sourceIds: Set<Int>) : Admission

        /** Set aside: the answer said nothing, or ScreenScraper is not the current enabled source at this epoch. */
        data class Ignored(val reason: Ignore) : Admission

        /** Malformed, stale, inconsistent or unmapped: nothing is admitted; [provenance] or [mapping] says more. */
        data class Unavailable(val refusal: Refusal, val provenance: GenreProvenance.Reason? = null,
            val mapping: ScreenScraperGenreMap.Reason? = null) : Admission
    }

    /**
     * [observation] for [expectedGameId] under [stamp], given ScreenScraper's [currentAuthorization] (null when it is
     * not enabled). The stamp is checked first, then the authorization, then whether this source is current; only then
     * is the observation itself read.
     */
    fun admit(expectedGameId: String, stamp: Stamp, observation: Observation,
        currentAuthorization: SourceAuthorization?): Admission =
        stampRefusal(expectedGameId, stamp) ?: authorizationRefusal(expectedGameId, currentAuthorization)
            ?: outOfScope(stamp, currentAuthorization) ?: when (observation) {
                is Observation.Absent -> Admission.Ignored(Ignore.Absent)
                is Observation.Rejected -> Admission.Unavailable(Refusal.Rejected, mapping = observation.reason)
                is Observation.Complete -> versioned(stamp, observation)
            }

    /** The stamp checked by the shared resolver, as an empty ScreenScraper observation under its own epoch. */
    private fun stampRefusal(expectedGameId: String, stamp: Stamp): Admission? =
        unavailable(GenreProvenance.resolve(expectedGameId, null, listOf(observed(stamp, emptyList())),
            listOf(SourceAuthorization(SOURCE_ID, stamp.epoch))), Refusal.InvalidStamp)

    /** A supplied authorization checked by the shared resolver, absent observation or not. */
    private fun authorizationRefusal(expectedGameId: String, authorization: SourceAuthorization?): Admission? =
        authorization?.let {
            unavailable(GenreProvenance.resolve(expectedGameId, null, emptyList(), listOf(it)),
                Refusal.InvalidAuthorization)
        }

    private fun outOfScope(stamp: Stamp, authorization: SourceAuthorization?): Admission? = when {
        authorization == null -> Admission.Ignored(Ignore.Disabled)
        authorization.sourceId != SOURCE_ID -> Admission.Ignored(Ignore.WrongSource)
        authorization.epoch != stamp.epoch -> Admission.Ignored(Ignore.StaleEpoch)
        else -> null
    }

    /** Versions first, so a stale observation's sets are never read. */
    private fun versioned(stamp: Stamp, supplied: Observation.Complete): Admission = when {
        supplied.mappingVersion != ScreenScraperGenreMap.VERSION -> Admission.Unavailable(Refusal.MappingVersion)
        supplied.catalogVersion != ScreenScraperGenreMap.CATALOG_VERSION ->
            Admission.Unavailable(Refusal.CatalogVersion)
        else -> when (val expected = ScreenScraperGenreMap.map(supplied.sourceIds)) {
            is Observation.Complete -> withUnmapped(stamp, supplied, expected)
            else -> Admission.Unavailable(Refusal.InvalidSourceIds, mapping = rejection(expected))
        }
    }

    /** The supplied unmapped IDs as the mapper's own bounded, distinct, sorted copy. */
    private fun withUnmapped(stamp: Stamp, supplied: Observation.Complete, expected: Observation.Complete): Admission =
        when (val unmapped = ScreenScraperGenreMap.map(supplied.unmappedSourceIds)) {
            is Observation.Complete -> withCanonical(stamp, supplied, expected, unmapped.sourceIds)
            else -> Admission.Unavailable(Refusal.InvalidUnmappedIds, mapping = rejection(unmapped))
        }

    /** The supplied canonical IDs as the resolver's own bounded, validated, sorted copy. */
    private fun withCanonical(stamp: Stamp, supplied: Observation.Complete, expected: Observation.Complete,
        unmapped: Set<Int>): Admission =
        when (val canonical = GenreProvenance.resolve(stamp.gameId, null,
            listOf(observed(stamp, supplied.canonicalIds)), listOf(SourceAuthorization(SOURCE_ID, stamp.epoch)))) {
            is Resolution.Resolved -> decided(stamp, expected, canonical.genreIds, unmapped)
            is Resolution.Unavailable -> Admission.Unavailable(Refusal.InvalidCanonicalIds, canonical.reason)
            Resolution.None -> Admission.Unavailable(Refusal.InvalidCanonicalIds)
        }

    /** Only the copies are compared; then any unmapped ID, even a deliberately unmapped one, withholds all. */
    private fun decided(stamp: Stamp, expected: Observation.Complete, canonical: Set<String>, unmapped: Set<Int>):
        Admission = when {
        expected.canonicalIds != canonical || expected.unmappedSourceIds != unmapped ->
            Admission.Unavailable(Refusal.Inconsistent)
        unmapped.isNotEmpty() -> Admission.Unavailable(Refusal.Unmapped)
        else -> Admission.Accepted(observed(stamp, canonical), expected.mappingVersion, expected.sourceIds)
    }

    private fun observed(stamp: Stamp, genreIds: Collection<String>) = SourceGenres(SOURCE_ID, stamp.epoch,
        stamp.gameId, ScreenScraperGenreMap.CATALOG_VERSION, genreIds, stamp.revision, stamp.atMillis)

    private fun unavailable(resolution: Resolution, refusal: Refusal): Admission? =
        (resolution as? Resolution.Unavailable)?.let { Admission.Unavailable(refusal, it.reason) }

    private fun rejection(observation: Observation): ScreenScraperGenreMap.Reason? =
        (observation as? Observation.Rejected)?.reason
}
