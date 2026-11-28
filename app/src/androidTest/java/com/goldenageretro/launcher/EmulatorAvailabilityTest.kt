/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorAvailability
import com.goldenageretro.launcher.launch.EmulatorAvailability.EntryPointFacts
import com.goldenageretro.launcher.launch.EmulatorRoute
import com.goldenageretro.launcher.launch.EmulatorRoutes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An entry point is available only when its exact activity can be opened now, for this user (baseline 280, INV-13/377).
 * The decision is tested on each refused fact; the package-manager reading is tested on this device's real packages.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorAvailabilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val availability = EmulatorAvailability(context)
    private val duckstation = EmulatorRoutes.ALL.single { it.id == "duckstation.boot" }
    private val usable = EntryPointFacts(packageName = duckstation.packageName, activity = duckstation.activity,
        installed = true, applicationEnabled = true, activityEnabled = true, exported = true, suspended = false,
        permissionGranted = true)

    @Test fun anEntryPointWithEveryConditionIsUsable() {
        assertTrue(EmulatorAvailability.usable(duckstation, usable))
    }

    @Test fun eachMissingConditionRefusesTheEntryPoint() {
        listOf(
            usable.copy(packageName = "com.github.stenzek.duckstation.other") to "wrong package",
            usable.copy(activity = "com.github.stenzek.duckstation.MainActivity") to "wrong activity",
            usable.copy(installed = false) to "not installed for this user",
            usable.copy(applicationEnabled = false) to "application disabled",
            usable.copy(activityEnabled = false) to "activity disabled",
            usable.copy(exported = false) to "not exported",
            usable.copy(suspended = true) to "suspended",
            usable.copy(permissionGranted = false) to "protected by a permission Goldenage lacks",
        ).forEach { (facts, why) -> assertFalse(why, EmulatorAvailability.usable(duckstation, facts)) }
    }

    @Test fun anExplicitEnabledSettingWinsOverTheManifest() {
        assertTrue(EmulatorAvailability.effective(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, false))
        assertTrue(EmulatorAvailability.effective(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, true))
        assertFalse(EmulatorAvailability.effective(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, false))
        listOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED).forEach {
            assertFalse("setting $it", EmulatorAvailability.effective(it, true))
        }
    }

    @Test fun aPackageThatIsNotHereIsUnavailable() {
        val absent = EmulatorRoute("absent.view", "com.goldenageretro.launcher.absent280", "com.goldenageretro.launcher.absent280.Main",
            setOf("nes"))
        assertFalse(availability.entryPoint(absent))
    }

    /** An installed package is not enough: a class it does not register is not an entry point. */
    @Test fun anInstalledPackageWithoutTheActivityIsUnavailable() {
        val wrong = EmulatorRoute("wrong.view", context.packageName, "${context.packageName}.NoSuchActivity280", setOf("nes"))
        assertFalse(availability.entryPoint(wrong))
    }

    /** A real exported, enabled activity on this device: Goldenage's own launcher entry, read from the package manager. */
    @Test fun aRealOpenableActivityIsAvailable() {
        val launcher = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
        assumeNotNull(launcher)
        assertTrue(availability.entryPoint(EmulatorRoute("own.launcher", launcher!!.packageName, launcher.className, setOf("nes"))))
    }

    /** A real activity that is not exported cannot be opened by another app and is refused. */
    @Suppress("DEPRECATION")
    @Test fun aRealUnexportedActivityIsUnavailable() {
        val hidden = context.packageManager.getPackageInfo(context.packageName,
            PackageManager.GET_ACTIVITIES).activities?.firstOrNull { !it.exported }
        assumeTrue("this build has no unexported activity", hidden != null)
        assertFalse(availability.entryPoint(EmulatorRoute("own.hidden", hidden!!.packageName, hidden.name, setOf("nes"))))
    }

    /** Whatever is installed here, reading every registered route answers, and never throws. */
    @Test fun everyRegisteredRouteAnswersWithoutThrowing() {
        EmulatorRoutes.ALL.forEach { availability.entryPoint(it) }
    }
}
