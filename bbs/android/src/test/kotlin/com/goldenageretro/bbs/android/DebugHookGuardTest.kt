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

import android.content.pm.ApplicationInfo
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and negative regression tests for TASK-024 (U-026 / GA-IND-015):
 * DebugHookGuard admits test hooks in debuggable builds and blocks them in release builds.
 */
class DebugHookGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").exists() }

    @Test fun releaseFlagsBlockTestHooksAndDebuggableFlagsAdmitThem() {
        assertFalse("release build (FLAG_DEBUGGABLE unset) must block test hooks",
            DebugHookGuard.isDebuggable(0))
        assertFalse("non-debuggable application flags must block test hooks",
            DebugHookGuard.isDebuggable(ApplicationInfo.FLAG_ALLOW_BACKUP or ApplicationInfo.FLAG_HARDWARE_ACCELERATED))
        assertTrue("debuggable build admits test hooks",
            DebugHookGuard.isDebuggable(ApplicationInfo.FLAG_DEBUGGABLE))
        assertTrue("combined flags with FLAG_DEBUGGABLE admit test hooks",
            DebugHookGuard.isDebuggable(ApplicationInfo.FLAG_DEBUGGABLE or ApplicationInfo.FLAG_HARDWARE_ACCELERATED))
    }

    @Test fun bbsServiceAndAndroidBbsGateMutableHooksBehindDebugHookGuard() {
        val repoRoot = checkNotNull(root) { "repository root not found" }
        val service = File(repoRoot, "bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/BbsService.kt").readText()
        val androidBbs = File(repoRoot, "bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/AndroidBbs.kt").readText()
        assertTrue("BbsService.factory must check DebugHookGuard.isDebuggable",
            "factory.takeIf { DebugHookGuard.isDebuggable(applicationContext) }" in service)
        assertTrue("AndroidBbs.engine must gate fixtureRelay behind DebugHookGuard.isDebuggable",
            "fixtureRelay.takeIf { DebugHookGuard.isDebuggable(context) }" in androidBbs)
        assertTrue("AndroidBbs.dial must gate callFactory behind debuggable check",
            "callFactory.takeIf { debuggable }" in androidBbs)
    }
}
