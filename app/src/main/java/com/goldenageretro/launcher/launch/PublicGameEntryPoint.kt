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
import android.content.Intent
import androidx.core.net.toUri

/**
 * A standard file-opening contract can survive an activity rename. Query only the registered emulator's own broad
 * content handler, then apply the same current-user/export/permission checks as an explicit route. No file is opened,
 * no grant is issued and a special extra/path protocol is never converted into VIEW. Multiple handlers require an
 * explicit integration rather than an arbitrary first match. The saved route ID stays stable.
 */
internal object PublicGameEntryPoint {
    fun resolve(context: Context, route: EmulatorRoute): EmulatorRoute {
        val availability = EmulatorAvailability(context)
        return resolve(route, availability::entryPoint) {
            val handoff = route.handoff as Handoff.ViewData
            val query = Intent(Intent.ACTION_VIEW).setPackage(route.packageName)
                .setDataAndType("content://goldenage.capability/game".toUri(), handoff.mimeType)
            context.packageManager.queryIntentActivities(query, 0).mapNotNull { result ->
                result.activityInfo?.let { it.packageName to it.name }
            }
        }
    }

    /** Pure selection seam: package-manager results are candidates, never availability proof. */
    fun resolve(route: EmulatorRoute, usable: (EmulatorRoute) -> Boolean,
        handlers: () -> List<Pair<String, String>>): EmulatorRoute {
        val handoff = route.handoff
        if (handoff !is Handoff.ViewData || handoff.path || handoff.titleDirectory || handoff.namedDocument ||
            handoff.requiredExtension != null || handoff.systemExtra != null ||
            handoff.action != Intent.ACTION_VIEW || usable(route)) {
            return route
        }
        val candidates = try { handlers() } catch (unreadable: RuntimeException) { return route }
        val eligible = candidates.filter { it.first == route.packageName }
            .distinct().map { route.copy(activity = it.second) }.filter(usable)
        return eligible.singleOrNull() ?: route
    }
}
