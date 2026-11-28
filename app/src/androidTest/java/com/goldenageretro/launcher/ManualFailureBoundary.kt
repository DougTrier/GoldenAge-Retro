/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Handler
import android.os.Looper
import com.goldenageretro.persistence.ManualPlacesOpen
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Manual's state at a failure's own boundary (baseline 186; INV-288/329/330): read once, when the harness's bounded
 * wait has just timed out, before the case's own cleanup (`@After` disposal of its gates, keepers and slots) and
 * before the failure is thrown. Nothing waits for Compose to be idle, so no frame, recomposition or settle happens
 * because of the reading. Each part is read or named missing, never invented:
 * - the page owner, on the main thread within [MAIN_MS]: scroll value, range and viewport, whether a scroll is in
 *   progress, reader intents and consumed moves, the reader's and the app's own scrolled totals, own reveals asked,
 *   in flight and the last outcome, and whether an anchor waits or all is settled;
 * - the case's keeper: its keep status and restore notice, as they stand;
 * - the case's own store slot, read through the real facade within [STORE_MS]; never the Manual's own place.
 * Semantics (the focused node, titles shown) are not read here, because every semantics read waits for idle.
 */
internal object ManualFailureBoundary {
    const val MAIN_MS = 2_000L
    const val STORE_MS = 2_000L

    fun capture(reading: ManualReading?, keeper: ManualPlaceKeeper?, workspace: UUID?,
        manual: ManualSearchHarness): String =
        "page owner: ${page(reading)}; keeper: ${keeper(keeper)}; store: ${store(workspace, manual)}"

    private fun page(reading: ManualReading?): String {
        val owner = reading ?: return "not observed (no Manual page shown)"
        return onMain {
            "scroll ${owner.scroll.value}/${owner.scroll.maxValue} viewport ${owner.scroll.viewportSize} " +
                "in progress ${owner.scroll.isScrollInProgress}, intents ${owner.intents}, moves ${owner.moves}, " +
                "reader scrolled ${owner.readerScrolled}, own revealed ${owner.ownRevealed}, own reveals " +
                "${owner.ownReveals} (in flight ${owner.revealing}, last ${owner.lastReveal}), anchor pending " +
                "${owner.anchorPending}, settled ${owner.settled}"
        } ?: "not observed (the main thread did not answer within $MAIN_MS ms)"
    }

    private fun keeper(keeper: ManualPlaceKeeper?): String =
        keeper?.let { "status ${it.keep.value.status}, notice ${it.notice.value}" }
            ?: "not observed (the Manual's own keeper, not this case's)"

    private fun store(workspace: UUID?, manual: ManualSearchHarness): String {
        val slot = workspace ?: return "not read (no case slot; the Manual's own place is never read here)"
        return runCatching {
            runBlocking {
                withTimeoutOrNull(STORE_MS) {
                    (manual.session(slot) as? ManualPlacesOpen.Opened)?.places?.restore(ManualSearchHarness.FACTS)
                }
            }
        }.fold({ it?.toString() ?: "not read (not open, or no answer within $STORE_MS ms)" },
            { "unreadable (${it.javaClass.simpleName}: ${it.message})" })
    }

    /** [read] on the main thread, unwaited for idle; null when the main thread does not answer in time. */
    private fun onMain(read: () -> String): String? {
        var seen: String? = null
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            seen = runCatching(read).getOrElse { "unreadable (${it.javaClass.simpleName}: ${it.message})" }
            done.countDown()
        }
        return if (done.await(MAIN_MS, TimeUnit.MILLISECONDS)) seen else null
    }
}
