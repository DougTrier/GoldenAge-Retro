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
import com.goldenageretro.persistence.KnownGoodGeneration
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A one-time maintenance step Doug approved for the Odin (2026-09-29; IMPLEMENTATION-BASELINE-85): release the database's
 * rollback copy through the store's own tested release, with the app not running. It runs only when asked by name
 * (`-e releaseRollbackCopy yes`); in every ordinary test run it is skipped.
 */
@RunWith(AndroidJUnit4::class)
class OdinReleaseRollbackCopy {
    @Test fun releaseTheRollbackCopy() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("only when asked by name", arguments.getString("releaseRollbackCopy") == "yes")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val result = KnownGoodGeneration.releasePrevious(context, context.noBackupFilesDir)
        android.util.Log.i("GoldenageRelease", "result=$result")
        assertTrue("released: $result", result is KnownGoodGeneration.Release.Released)
    }
}
