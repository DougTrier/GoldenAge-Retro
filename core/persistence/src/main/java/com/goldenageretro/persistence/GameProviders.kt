/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.UUID

/** Shared-store provider commands and coherent reads; a stored target is never launch or availability proof. */
class GameProviders internal constructor(private val store: DurableStore) {
    suspend fun execute(command: GameProviderCommand): ProviderWrite {
        val frozen = GameProviderCommands.freeze(command) ?: return ProviderWrite.InvalidCommand
        val result = store.callerBoundTransaction { meta ->
            GameProviderTransactions.execute(this, meta, frozen).also {
                TransactionProbe.reached(TransactionStep.BeforeCommit)
            }
        }
        TransactionProbe.reached(TransactionStep.AfterCommitBeforeReply)
        return result
    }

    /** Original retained outcome, not current rows; an unknown outcome never authorizes automatic replay. */
    suspend fun receipt(command: GameProviderCommand): ProviderWrite.Durable? {
        val frozen = GameProviderCommands.freeze(command) ?: return null
        return store.assetTransaction { meta -> GameProviderTransactions.receipt(this, meta, frozen) }
    }

    suspend fun instance(instanceId: UUID): ProviderInstanceRead =
        store.assetTransaction { meta -> GameProviderReader.instance(this, meta, instanceId) }

    suspend fun instances(after: ProviderInstanceCursor? = null): ProviderInstancesRead =
        store.assetTransaction { meta -> GameProviderReader.instances(this, meta, after) }

    suspend fun targets(gameId: UUID, after: ProviderTargetCursor? = null): ProviderTargetsRead =
        store.assetTransaction { meta -> GameProviderReader.targets(this, meta, gameId, after) }

    suspend fun preference(gameId: UUID): ProviderPreferenceRead =
        store.assetTransaction { meta -> GameProviderReader.preference(this, meta, gameId) }

    /** Retained source membership only; missing observations never remove a canonical game. */
    suspend fun bindings(instanceId: UUID, after: ProviderBindingCursor? = null): ProviderBindingsRead =
        store.assetTransaction { meta ->
            check(ProviderLibraryGuards.valid(this)) { "Provider library guards unavailable" }
            ProviderLibraryReader.bindings(this, meta, instanceId, after)
        }

    suspend fun binding(instanceId: UUID, gameItemId: String): ProviderBindingRead =
        store.assetTransaction { meta ->
            check(ProviderLibraryGuards.valid(this)) { "Provider library guards unavailable" }
            ProviderLibraryReader.binding(this, meta, instanceId, gameItemId)
        }

    companion object {
        suspend fun open(context: Context): GameProviders =
            GameProviders(DurableStore.open(context.applicationContext, "goldenage-retro.db"))
        internal fun forTesting(store: DurableStore): GameProviders = GameProviders(store)
    }
}
