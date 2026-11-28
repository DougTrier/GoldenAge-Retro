/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A card's art load that was cancelled is passed on as its cancellation, never an empty card (INV-203), even when it
 * failed another way as it was cancelled (INV-564, October 15, 2026: on API 30 such a load still handed back an empty
 * card, which can write "No picture" over the newer load's picture).
 */
class CancelledCardLoadTest {
    @Test fun aLoadCancelledWhileItFailsAnotherWayHandsBackNothing() = runBlocking {
        var handed: GameCardArt? = null
        val load = launch(start = CoroutineStart.UNDISPATCHED) {
            handed = GameArt.emptyOnFailure {
                currentCoroutineContext().job.cancel()
                throw IOException("the read broke as the load was cancelled")
            }
        }
        load.join()
        assertNull("a cancelled load handed the card $handed", handed)
        assertTrue("the load ended as cancelled", load.isCancelled)
    }

    @Test fun aFailureThatWasNotCancelledIsStillAnEmptyCard() = runBlocking {
        assertEquals(GameCardArt(null, null), GameArt.emptyOnFailure { throw IOException("an unreadable picture") })
    }
}
