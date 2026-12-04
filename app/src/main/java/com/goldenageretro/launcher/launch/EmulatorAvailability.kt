/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

/**
 * Whether a route's exact entry point can be opened by Goldenage on this device, for the current Android user, now
 * (IMPLEMENTATION-BASELINE-280, INV-13, INV-377). An installed package is not enough: the exact registered activity must
 * exist in that package, be installed for this user, enabled with its application, exported, not suspended, and any
 * permission it requires must be one Goldenage holds. Anything that cannot be read, including a package hidden from
 * Goldenage's package visibility, is unavailable; a lookup failure never becomes availability.
 *
 * This is presence only: it says nothing about cold/warm hand-off qualification (INV-178/183), a RetroArch core
 * ([RetroArchCoreInventory]) or a device recommendation. Package manager calls cross processes; call it off the main thread.
 */
internal class EmulatorAvailability(private val context: Context) {
    fun entryPoint(route: EmulatorRoute): Boolean = try {
        BorrowedEmulatorPackages.allows(context, route) && usable(route, facts(route))
    } catch (missing: PackageManager.NameNotFoundException) {
        false
    } catch (unreadable: RuntimeException) {
        // A visibility, security or remote failure is not evidence of presence.
        false
    }

    private fun facts(route: EmulatorRoute): EntryPointFacts {
        val packages = context.packageManager
        val component = ComponentName(route.packageName, route.activity)
        val activity = packages.activity(component)
        val application = activity.applicationInfo
        val target = activity.targetActivity?.let { ComponentName(route.packageName, it) }
        val activityEnabled = enabled(packages, component, activity) &&
            (target == null || enabled(packages, target, packages.activity(target)))
        val permission = activity.permission
        return EntryPointFacts(
            packageName = activity.packageName,
            activity = activity.name,
            installed = application.flags and ApplicationInfo.FLAG_INSTALLED != 0,
            applicationEnabled = effective(packages.getApplicationEnabledSetting(route.packageName), application.enabled),
            activityEnabled = activityEnabled,
            exported = activity.exported,
            suspended = application.flags and ApplicationInfo.FLAG_SUSPENDED != 0 ||
                packages.isPackageSuspended(route.packageName),
            permissionGranted = permission == null ||
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED,
        )
    }

    private fun enabled(packages: PackageManager, component: ComponentName, info: ActivityInfo): Boolean =
        effective(packages.getComponentEnabledSetting(component), info.enabled)

    // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
    @Suppress("DEPRECATION")
    private fun PackageManager.activity(component: ComponentName): ActivityInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getActivityInfo(component, PackageManager.ComponentInfoFlags.of(LOOKUP_FLAGS.toLong()))
        } else getActivityInfo(component, LOOKUP_FLAGS)

    /** What the package manager says about one entry point, read once; [usable] decides from these alone. */
    internal data class EntryPointFacts(
        val packageName: String,
        val activity: String,
        val installed: Boolean,
        val applicationEnabled: Boolean,
        val activityEnabled: Boolean,
        val exported: Boolean,
        val suspended: Boolean,
        val permissionGranted: Boolean,
    )

    companion object {
        /** Disabled entries are looked up too, so that they are seen and refused rather than missed. */
        private const val LOOKUP_FLAGS =
            PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS

        /** Every condition must hold, for exactly the route's own package and activity. */
        fun usable(route: EmulatorRoute, facts: EntryPointFacts): Boolean =
            facts.packageName == route.packageName && facts.activity == route.activity && facts.installed &&
                facts.applicationEnabled && facts.activityEnabled && facts.exported && !facts.suspended &&
                facts.permissionGranted

        /** The enabled state Android applies: an explicit setting wins; default means the manifest's own value. */
        fun effective(setting: Int, manifest: Boolean): Boolean = when (setting) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifest
            else -> false
        }
    }
}
