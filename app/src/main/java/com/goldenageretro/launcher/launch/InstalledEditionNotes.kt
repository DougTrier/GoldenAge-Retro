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
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/** Installed editions without a usable direct entry must not be described as uninstalled. Read-only, on IO. */
internal object InstalledEditionNotes {
    data class Edition(val label: String, val version: String)
    sealed interface Read {
        data object Loading : Read
        data object Unavailable : Read
        data class Ready(val editions: List<Edition>) : Read
    }

    // These are presence diagnostics, not launch routes. Do not infer a working protocol from a package or label.
    private val additional = mapOf(
        "nintendo-3ds" to setOf("org.gamerytb.citra_emu"),
        "playstation-2" to setOf("xyz.aethersx2.android", "xyz.aethersx2.custom", "com.izzy2lost.psx2"),
    )

    fun read(context: Context, system: String): Read = try {
        val manager = context.packageManager
        val availability = EmulatorAvailability(context)
        val routes = EmulatorRoutes.installedSystem(context, system) + CustomRoutes.forSystem(context, system)
        read(routes, additional[system].orEmpty(), availability::entryPoint) { pkg ->
            try {
                val app = manager.getApplicationInfo(pkg, 0)
                if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0) null else {
                    val label = manager.getApplicationLabel(app).toString().take(80)
                    val version = manager.getPackageInfo(pkg, 0).versionName?.take(60).orEmpty()
                    Edition(label, version)
                }
            } catch (missing: PackageManager.NameNotFoundException) { null }
        }
    } catch (unreadable: RuntimeException) { Read.Unavailable }

    /** A missing/hidden app produces no installed claim; an unreadable inventory is never an empty one. */
    fun read(routes: List<EmulatorRoute>, additional: Set<String>, usable: (EmulatorRoute) -> Boolean,
        installed: (String) -> Edition?): Read = try {
        val packages = routes.filterNot { it.handoff is Handoff.RetroArchCore }.groupBy { it.packageName }
        Read.Ready((packages.keys + additional).mapNotNull { pkg ->
            if (packages[pkg].orEmpty().any(usable)) null else installed(pkg)
        })
    } catch (unreadable: RuntimeException) { Read.Unavailable }
}
