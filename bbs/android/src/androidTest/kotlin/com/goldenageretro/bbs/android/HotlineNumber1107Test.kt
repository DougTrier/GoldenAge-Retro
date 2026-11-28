/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Abuse Hotline answers its number however it is typed (INV-754). Found on the Thor, 2026-11-03: Doug dialled
 * 800-555-0199 and was told the number was not found, because the dial box hands on "800-555-0199" and the hotline
 * compared it with "8005550199". The dial box's own path is covered end to end by `BbsPageTest`'s hotline test.
 */
@RunWith(AndroidJUnit4::class)
class HotlineNumber1107Test {
    @Test fun theHotlineAnswersItsNumberAsTheDialBoxHandsItOn() {
        for (typed in listOf("800-555-0199", "8005550199", "(800) 555 0199", "800 555 0199")) {
            assertTrue(typed, AbuseHotline.answers(typed))
        }
    }

    @Test fun anotherNumberIsNeverTheHotline() {
        assertFalse(AbuseHotline.answers("529-655-3322"))
        assertFalse(AbuseHotline.answers("800-555-0198"))
    }
}
