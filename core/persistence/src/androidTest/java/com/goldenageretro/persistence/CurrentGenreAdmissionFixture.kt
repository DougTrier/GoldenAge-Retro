/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals

/** Ordered current-admission observations, not an authority or a reusable transaction context. */
internal class Genre479Published(val ids: List<UUID>, val values: List<Boolean>)

/**
 * Baseline479 measures the actual449 Batch: exactly one new context per owned assetTransaction callback.
 * Construction runs no SQL. Original447 direct publication is a separate, explicitly uncached reference.
 * No full input/capture retry, mutation, new fixture, production hook or changed visibility.
 */
internal class Genre479Current(private val store: DurableStore) {
    suspend fun published(list: Genre447Lookups): Genre479Published = store.assetTransaction { meta ->
        val admission = UnifiedLibraryGameAdmission.Batch(this, meta)
        val ids = ArrayList<UUID>()
        val values = ArrayList<Boolean>()
        for (lookup in list.lookups) {
            ids += lookup.gameId
            values += admission.published(lookup.gameId)
        }
        Genre479Published(ids, values)
    }

    /** Independent planned48 cardinality and request identities; never derives a size from returned values. */
    fun assertPublished(list: Genre447Lookups, result: Genre479Published) {
        assertEquals("current admission returned all 48 answers", GENRE447_BATCH, result.values.size)
        assertEquals("current admission retained exact ordered identities", list.ids, result.ids)
        assertEquals("every planned currently published game remains admitted",
            List(GENRE447_BATCH) { true }, result.values)
    }
}

/** Raw diagnostic series only. Three counted samples follow one discarded first, every outcome verified. */
internal class Genre479Report(private val scale: Int) {
    fun emit(line: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
        putString("stream", "GENRE479 scale=$scale $line\n")
    })

    fun series(samples: LargeSamples, list: Genre447Lookups, scope: String) {
        assertEquals("three counted observations per bounded series", GENRE447_SAMPLES, samples.rest.size)
        emit("component=${samples.label} position=${list.position} lookups=${list.lookups.size} " +
            "discardedFirstNanos=${samples.first} samples=${samples.rest.size} " +
            "quantile=${LargeSamples.CONVENTION} p50Nanos=${samples.p50} p95Nanos=${samples.p95} " +
            "maxNanos=${samples.max} scope=$scope sqlStatements=UNKNOWN pss=UNKNOWN osCache=UNKNOWN " +
            "notSummed=true timingThreshold=NONE")
    }
}
