/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageHistoryDuplicate1023Test {
    @Before fun operator1023() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-history-duplicate1023-mode"))
    }
    private fun key1023(index: Int) = "0:active.json.preserved-00000000-0000-0000-0000-" +
        index.toString().padStart(12, '0')
    private fun observe1023(request: ImageArchiveRequest1022, values: List<String?>): ImageRecoveryArchives1009 {
        val bounds = ImageHistoryBounds1022(request)
        for (value in values) { bounds.offer(value); assertTrue(bounds.size <= 129) }
        return bounds.finish()
    }

    @Test fun forwardDuplicatesAtCapacityCannotEvictOtherRecordsOrHideContinuation1023() {
        val values = (1..129).map(::key1023)
        val expected = observe1023(ImageArchiveRequest1022(), values)
        assertEquals(128, expected.names.size)
        assertTrue(checkNotNull(expected.window).later)
        val actual = observe1023(ImageArchiveRequest1022(), values + listOf(values[0], values[63], values[127]))
        assertEquals(expected, actual)
    }

    @Test fun reverseDuplicatesAtCapacityCannotEvictOtherRecordsOrHideContinuation1023() {
        val values = (1..129).map(::key1023)
        val request = ImageArchiveRequest1022(before = key1023(130))
        val expected = observe1023(request, values)
        assertEquals(128, expected.names.size)
        assertTrue(checkNotNull(expected.window).earlier)
        val actual = observe1023(request, values + listOf(values[128], values[64], values[1]))
        assertEquals(expected, actual)
    }

    @Test fun nullRepeatedAndExcludedObservationsBelowCapacityKeepAnchorBehavior1023() {
        val values = (1..4).map(::key1023)
        val requests = listOf(ImageArchiveRequest1022(after = key1023(2)),
            ImageArchiveRequest1022(before = key1023(3)),
            ImageArchiveRequest1022(after = key1023(2), inclusive = true))
        for (request in requests) {
            assertEquals(observe1023(request, values),
                observe1023(request, values.reversed() + listOf(null, values[0], values[3], values[0])))
        }
    }
}
