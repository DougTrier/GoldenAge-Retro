/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.content.pm.PackageManager

/**
 * Which installed emulators play each system, by the names this device shows for them (INV-798; Doug, 2026-11-04: "we
 * should display them for people who do not know"). Goldenage's own routes and the person's own apps and cores are
 * counted; an emulator is named once however many of its routes play a system. Read only: nothing is started or asked.
 */
internal object InstalledEmulators {
    fun bySystem(context: Context, systems: Collection<String>,
        // Test seam: an installed package's name, or null when it is not installed.
        installed: (String) -> String? = { label(context, it) },
        routes: (String) -> List<EmulatorRoute> = {
        EmulatorRoutes.installedSystem(context, it) + CustomRoutes.forSystem(context, it)
    },
    ): Map<String, List<String>> {
        val names = HashMap<String, String?>()
        return systems.associateWith { system ->
            routes(system).mapNotNull { route -> names.getOrPut(route.packageName) { installed(route.packageName) } }.distinct()
        }
    }

    private fun label(context: Context, packageName: String): String? = try {
        val manager = context.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString().take(MAX_NAME)
    } catch (_: PackageManager.NameNotFoundException) { null }

    private const val MAX_NAME = 40
}
