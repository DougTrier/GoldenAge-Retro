/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

/** A public game-category observation, not a canonical identity, access grant or launch qualification. */
data class AndroidGameCandidate(val locator: AndroidGameLocator, val observedTitle: String)

/** One observed package/profile; alternate launcher activities remain separate exact targets. */
class AndroidGameGroup internal constructor(
    val packageName: String,
    val userSerial: Long,
    val observedTitle: String,
    targets: List<AndroidGameLocator>,
) {
    val targets: List<AndroidGameLocator> = targets.toList()
}

/** A copied presence-only catalog; even complete-empty enumeration cannot delete durable user state. */
class AndroidGameCatalogResult internal constructor(groups: List<AndroidGameGroup>, val rejected: Int) {
    val groups: List<AndroidGameGroup> = groups.toList()
    val absenceAuthoritative: Boolean = false

    init { require(rejected >= 0) }
}

/** Read completeness is separate from the presence of any games. No variant grants dispatch authority. */
sealed interface AndroidGameInventory {
    /** Every supplied visible profile and candidate was read successfully. */
    data class Complete(val catalog: AndroidGameCatalogResult) : AndroidGameInventory

    /** Retain the admitted observations and report exactly which read boundaries were incomplete. */
    data class Partial(
        val catalog: AndroidGameCatalogResult,
        val unreadProfiles: Int,
        val unreadActivities: Int,
    ) : AndroidGameInventory {
        init {
            require(unreadProfiles >= 0 && unreadActivities >= 0)
            require(unreadProfiles > 0 || unreadActivities > 0)
        }
    }

    /** Services/profile enumeration or every supplied profile could not be read; never successful empty. */
    data object Unavailable : AndroidGameInventory
}

/**
 * The same inventory without the apps in [packages], except those the person added by hand ([kept], package and
 * profile): emulators tag themselves as games but open games rather than being one (baseline 615), so they are never
 * admitted as games. A partial or unavailable read stays exactly as partial or unavailable.
 */
fun AndroidGameInventory.leavingOut(packages: Set<String>, kept: Set<Pair<String, Long>>): AndroidGameInventory {
    fun filtered(catalog: AndroidGameCatalogResult) = AndroidGameCatalogResult(
        catalog.groups.filter { it.packageName !in packages || (it.packageName to it.userSerial) in kept }, catalog.rejected)
    return when (this) {
        AndroidGameInventory.Unavailable -> this
        is AndroidGameInventory.Complete -> AndroidGameInventory.Complete(filtered(catalog))
        is AndroidGameInventory.Partial -> copy(catalog = filtered(catalog))
    }
}
