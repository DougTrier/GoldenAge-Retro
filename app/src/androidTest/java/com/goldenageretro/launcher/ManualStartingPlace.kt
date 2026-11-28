/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualSearchHarness.Companion.FACTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.WAIT_MS
import com.goldenageretro.persistence.ManualKeepAdmission
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue

/**
 * The documented clean start for harnesses that open the Manual through the actual shell (baseline 533). The Manual's
 * own remembered place lives in the app's durable store, which every case in the instrumentation process shares and
 * which outlives a run, so a place an earlier case left behind (a typed search showing results instead of the reading
 * page, or a reading place far down the page) would otherwise decide where this case's Manual opens.
 *
 * Before the Manual page is first composed, [atTheContents] sets that place to the empty place, the Manual's contents
 * at its top, through the same public facade the product's keeper writes through (`ManualPlaces.open`, then `keep`),
 * exactly as `ManualSearchHarness.remember` sets a starting place. The process's own keeper is first let finish any
 * place an earlier case left on its way (baseline 536): until it ends, that place is the newest and is what a restore
 * answers, and its write would land after this one. Work already accepted on that session is then drained, so an
 * earlier case's last write cannot land after it; each wait is bounded and fails by name. Nothing is deleted or
 * bypassed, and no product reset or test-only route exists for this.
 */
internal object ManualStartingPlace {
    fun atTheContents(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        keeperSettled(context)
        val places = (ManualPlaces.open(context) as? ManualPlacesOpen.Opened)?.places
        assertTrue("prerequisite: the Manual's own place can be opened", places != null)
        val drained = withTimeoutOrNull(WAIT_MS) { checkNotNull(places).drain() } != null
        assertTrue("prerequisite: earlier writes to the Manual's place finish within $WAIT_MS ms", drained)
        val admission = checkNotNull(places).keep(ManualPlace(), FACTS, false)
        assertTrue("prerequisite: the clean starting place is accepted ($admission)",
            admission is ManualKeepAdmission.Accepted)
        val result = withTimeoutOrNull(WAIT_MS) { (admission as ManualKeepAdmission.Accepted).ticket.await() }
        assertTrue("prerequisite: the clean starting place is kept within $WAIT_MS ms ($result)",
            result is ManualKeepResult.Kept)
    }

    /**
     * Waits until the process's own keeper has no place on its way (baseline 536), so a place an earlier case left
     * queued is neither restored nor written over the starting place set next. Bounded; fails by name.
     */
    suspend fun keeperSettled(context: Context) {
        val keeper = ManualPlaceKeeper.shared(context)
        val settled = withTimeoutOrNull(WAIT_MS) { keeper.onItsWay.first { !it } } != null
        assertTrue("prerequisite: the Manual's own keeper has no place on its way within $WAIT_MS ms", settled)
    }
}
