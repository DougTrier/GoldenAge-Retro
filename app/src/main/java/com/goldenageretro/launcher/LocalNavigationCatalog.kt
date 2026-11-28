/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import com.goldenageretro.hardware.NavigationCatalog
import com.goldenageretro.hardware.NavigationCatalogFreeze
import com.goldenageretro.hardware.NavigationRoute
import com.goldenageretro.hardware.NavigationTarget
import java.util.Collections

/** What the caller actually has now; both are required, so nothing is shown on a guess. */
internal data class LocalNavigationAvailability(
    /** The game library can be shown. */
    val libraryAvailable: Boolean,
    /** Files needing review can be shown. */
    val reviewAvailable: Boolean,
)

/** Why no catalog was built. */
internal enum class LocalNavigationUnavailable {
    /** A shipped label or alias resource is missing. */
    RESOURCE_MISSING,

    /** The shipped labels or aliases broke the shared catalog's rules. */
    CATALOG_REFUSED,
}

/** What building the local catalog gave: all of it, or nothing and why. */
internal sealed interface LocalNavigationBuild {
    /** Every shipped destination, frozen. */
    data class Ready(val snapshot: LocalNavigationCatalog) : LocalNavigationBuild

    /** No catalog at all; never part of one. */
    data class Unavailable(val reason: LocalNavigationUnavailable) : LocalNavigationBuild
}

/**
 * The shipped local navigation catalog for one availability (IMP-28.08, baseline 128): every
 * [LocalNavigationDestination] frozen into the shared [catalog] with its shipped label and aliases, hidden ones kept
 * but not exposed. [resolve] turns a route back into its one fixed destination only when kind and key match exactly
 * and that destination is exposed; anything else is null, never another destination. Each build is a new catalog
 * object, so a request begun on an earlier one is not delivered against it.
 */
internal class LocalNavigationCatalog private constructor(
    /** The frozen catalog that typed and heard searches use. */
    val catalog: NavigationCatalog,
    private val routes: Map<NavigationRoute, LocalNavigationDestination>,
) {
    /** The exposed destination [route] names exactly, or null. */
    fun resolve(route: NavigationRoute): LocalNavigationDestination? = routes[route]

    /** [build], the only way to make one. */
    companion object {
        /** The catalog of shipped [resources] for [availability], or why there is none. */
        fun build(resources: Resources, availability: LocalNavigationAvailability): LocalNavigationBuild {
            val targets = try {
                LocalNavigationDestination.entries.map { target(resources, it, availability) }
            } catch (_: Resources.NotFoundException) {
                return LocalNavigationBuild.Unavailable(LocalNavigationUnavailable.RESOURCE_MISSING)
            }
            return when (val frozen = NavigationCatalog.freeze(targets)) {
                is NavigationCatalogFreeze.Refused ->
                    LocalNavigationBuild.Unavailable(LocalNavigationUnavailable.CATALOG_REFUSED)
                is NavigationCatalogFreeze.Frozen ->
                    LocalNavigationBuild.Ready(LocalNavigationCatalog(frozen.catalog, exposedRoutes(availability)))
            }
        }
    }
}

/** [destination]'s descriptor, with its shipped label and aliases read from [resources]. */
private fun target(resources: Resources, destination: LocalNavigationDestination,
    availability: LocalNavigationAvailability) = NavigationTarget(destination.kind, destination.key,
    resources.getString(destination.label), resources.getStringArray(destination.aliases).toList(),
    destination.exposedBy(availability))

/** Each destination [availability] exposes, by its exact route. */
private fun exposedRoutes(availability: LocalNavigationAvailability): Map<NavigationRoute, LocalNavigationDestination> =
    Collections.unmodifiableMap(LocalNavigationDestination.entries.filter { it.exposedBy(availability) }
        .associateBy { NavigationRoute(it.kind, it.key) })
