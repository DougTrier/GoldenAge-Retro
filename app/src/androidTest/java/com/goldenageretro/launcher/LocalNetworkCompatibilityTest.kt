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
import com.goldenageretro.bbs.android.LocalNetworkAccess
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** INV-328: Android before API 37 needs no new permission; scoped read-only handheld regression. */
@RunWith(AndroidJUnit4::class)
class LocalNetworkCompatibilityTest {
    @Test fun olderAndroidNeedsNoLocalNetworkGrant() {
        assertTrue("this case requires Android before 17", android.os.Build.VERSION.SDK_INT < 37)
        assertTrue(LocalNetworkAccess.allowed(InstrumentationRegistry.getInstrumentation().targetContext))
    }
}
