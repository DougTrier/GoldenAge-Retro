/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementPreview
import com.goldenageretro.hardware.ArrangementState
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.PreviewOutcome
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangementResult
import com.goldenageretro.persistence.DisplayArrangements
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * docs/baselines/IMPLEMENTATION-BASELINE-12.md §6: the app composes observation, the preview state machine, the
 * codec and the store. Only a confirmed preview reaches storage, and what is stored decodes back exactly.
 */
@RunWith(AndroidJUnit4::class)
class ArrangementStorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun aConfirmedPreviewIsStoredAndReadBackExactly() = runBlocking {
        val main = AndroidCapabilityObserver(context).observe().displays.single { it.isDefault }
        val arrangement = Arrangement(mapOf(Label.One to DisplaySignature.of(main)), PhysicalLayout.Single(Label.One),
            ContentRoles(Label.One, Label.One))
        val store = DisplayArrangements.open(context)
        val digest = DisplayArrangements.configurationDigest(arrangement.configurationKey)
        val current = store.read(digest)

        // A cancelled preview produces nothing to persist.
        val start = ArrangementState.Settled(current?.encoded?.let(ArrangementCodec::decode), null)
        val cancelled = ArrangementPreview.cancel(ArrangementPreview.propose(start, arrangement, 0, false).state)
        assertEquals(PreviewOutcome.Reverted, cancelled.outcome)
        assertEquals(current, store.read(digest))

        val confirmed = ArrangementPreview.confirm(ArrangementPreview.propose(start, arrangement, 0, false).state, 1).outcome
            as PreviewOutcome.Confirmed
        val result = store.confirm(digest, ArrangementCodec.encode(confirmed.arrangement), current?.encoded,
            current?.revision ?: 0, UUID.randomUUID())
        val recorded = (result as DisplayArrangementResult.Recorded).record
        assertEquals((current?.revision ?: 0) + 1, recorded.revision)
        assertEquals(arrangement, ArrangementCodec.decode(requireNotNull(store.read(digest)).encoded))
    }
}
