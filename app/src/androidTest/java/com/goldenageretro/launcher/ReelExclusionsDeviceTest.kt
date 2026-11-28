/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReelExclusionsDeviceTest {
    private val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test fun confirmedExclusionAndExplicitReenablePersistAcrossStoreOpenings() = withStore {
        val first = ReelExclusions(it)
        assertEquals(emptyMap<String, PlatformLaunchProblem>(), first.read())
        val values = mapOf("super-nintendo" to PlatformLaunchProblem.CoreMissing)
        assertEquals(values, first.change("super-nintendo", PlatformLaunchProblem.CoreMissing))
        assertEquals(values, ReelExclusions(it).read())
        assertEquals(emptyMap<String, PlatformLaunchProblem>(), ReelExclusions(it).change("super-nintendo", null))
        assertEquals(emptyMap<String, PlatformLaunchProblem>(), ReelExclusions(it).read())
    }

    @Test fun incompleteWriteRecoversAndCorruptDataCannotCreateOrClearAnExclusion() = withStore {
        val atomic = AtomicFile(it)
        val expected = mapOf("nes" to PlatformLaunchProblem.NoRoute)
        assertEquals(expected, ReelExclusions(it).change("nes", PlatformLaunchProblem.NoRoute))
        val pending = atomic.startWrite()
        try {
            pending.write("nes\tCoreMissing".toByteArray())
        } finally {
            atomic.failWrite(pending)
        }
        assertEquals(expected, ReelExclusions(it).read())
        it.writeText("nes\tCoreUnknown")
        assertNull(ReelExclusions(it).read())
        assertNull(ReelExclusions(it).change("nes", null))
        assertEquals("nes\tCoreUnknown", it.readText())
    }

    private fun withStore(check: (File) -> Unit) {
        val f = File(cache, "reel-exclusion-test-${UUID.randomUUID()}")
        try {
            check(f)
        } finally {
            AtomicFile(f).delete()
        }
    }
}
