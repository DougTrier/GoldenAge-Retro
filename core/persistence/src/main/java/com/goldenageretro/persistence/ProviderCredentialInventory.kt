/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/**
 * Immutable bounded observation of provider identities and opaque credential references.
 * Contains no configuration or secret bytes. Cleanup authority exists only inside the actual
 * [ProviderStore.withCredentialInventory] callback that holds ordinary writer admission;
 * a retained observation is historical data and cannot authorize later deletion or secret use.
 */
class ProviderCredentialInventory internal constructor(entries: Map<UUID, ProviderCredentialReference?>) {
    private val providers = entries.toMap()

    /** Includes configured providers with no credential, so their completion proof can be retained. */
    fun hasProvider(id: UUID): Boolean = providers.containsKey(id)

    /** Any alias pins the generation, regardless of the row's claimed secret revision. */
    fun references(vault: UUID, generation: UUID): Boolean =
        providers.values.any { it?.vault == vault && it.generation == generation }

    override fun toString(): String = "ProviderCredentialInventory(redacted)"
}
