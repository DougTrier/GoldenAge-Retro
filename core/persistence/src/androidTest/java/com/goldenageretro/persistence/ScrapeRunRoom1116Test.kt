/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-784: the journal says whether another job of a given size fits, so a start refused for room is told apart from
 * one whose targets could not be read. Found on the Thor, 2026-11-04: with four 27,343-game jobs kept (about 3.5 MB
 * each of a 16 MB budget), a fifth start read "the selected games could not be read".
 */
@RunWith(AndroidJUnit4::class)
class ScrapeRunRoom1116Test {
    @Test fun roomTellsAFullJournalApart1116() = runBlocking {
        withScrape970(1) { _, _, jobs, _ ->
            assertTrue("a small job fits beside the one kept", jobs.room(1))
            // 1,024 + 140,000 x 128 bytes is more than the 16 MB the kept jobs may hold in all.
            assertFalse("a job larger than the whole budget never fits", jobs.room(140_000))
        }
    }
}
