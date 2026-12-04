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
import com.goldenageretro.persistence.rootReadAccess

/** Select the reviewed original-JAR entry unless a native converted library was explicitly linked. */
internal object JavaMeEntryPoint {
    private val editions = mapOf("j2me-loader.converted" to "ru.playsoftware.j2meloader",
        "jl-mod.converted" to "ru.woesss.j2meloader")

    private fun applies(route: EmulatorRoute): Boolean = route.handoff == Handoff.ConvertedJavaDirectory &&
        editions[route.id] == route.packageName

    /** Called on the existing package-discovery IO lane; no native private folder is read. */
    fun resolve(context: Context, route: EmulatorRoute, usable: (EmulatorRoute) -> Boolean): EmulatorRoute {
        if (!applies(route)) return route
        val linked = try {
            ConvertedJavaGames.installation(context, route.packageName)?.let {
                ConvertedJavaGames.read(context, route.packageName, it)
            }?.let { rootReadAccess(context.contentResolver, it.tree) } == true
        } catch (_: RuntimeException) { false }
        return resolve(route, linked, usable)
    }

    /** Keep one stable choice per edition. Its existing fingerprint detects any changed activity or protocol. */
    fun resolve(route: EmulatorRoute, linked: Boolean, usable: (EmulatorRoute) -> Boolean): EmulatorRoute {
        if (!applies(route) || (linked && usable(route))) return route
        val original = route.copy(activity = "ru.playsoftware.j2meloader.MainActivity",
            handoff = Handoff.ViewData(mimeType = "application/java-archive", clearTask = true, clipData = true,
                requiredExtension = "jar"))
        return if (usable(original)) original else route
    }
}
