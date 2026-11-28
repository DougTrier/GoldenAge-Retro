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
import com.goldenageretro.persistence.providers.AndroidGameGroup
import com.goldenageretro.persistence.providers.AndroidGameInventory
import com.goldenageretro.persistence.providers.AndroidGameKeys
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID

/**
 * Brings installed game-tagged Android apps into the provider store (IMP-07.07 slice 1; baseline 569). Uses the one
 * Android source, configuring it the first time, and imports each observed package/profile group through
 * [NativeGameImports]. A group whose stored targets already carry the same title is left untouched, so reading the
 * same apps again writes nothing (INV-504). An unavailable read imports nothing; a partial one imports what it read;
 * neither ever removes a game, choice or target. Nothing here launches, shows a card or decides availability.
 */
class NativeGameSync private constructor(
    private val providers: GameProviders,
    private val imports: NativeGameImports,
    private val clock: () -> Long,
    private val ids: () -> UUID,
) {
    /** One pass over [inventory]; corruption, cancellation and fatal errors propagate rather than becoming a count. */
    suspend fun sync(inventory: AndroidGameInventory): NativeGameSyncResult {
        val groups = when (inventory) {
            AndroidGameInventory.Unavailable -> return NativeGameSyncResult.Unavailable
            is AndroidGameInventory.Complete -> inventory.catalog.groups
            is AndroidGameInventory.Partial -> inventory.catalog.groups
        }
        val source = when (val found = source()) {
            is SourceFound.Ready -> found.instanceId
            SourceFound.Ambiguous -> return NativeGameSyncResult.SourceAmbiguous
            SourceFound.Changed -> return NativeGameSyncResult.Changed
        }
        var imported = 0
        var unchanged = 0
        var refused = 0
        for (group in groups) {
            when {
                stored(source, group) -> unchanged++
                import(source, group) -> imported++
                else -> refused++
            }
        }
        return NativeGameSyncResult.Done(imported, unchanged, refused, partial = inventory is AndroidGameInventory.Partial)
    }

    /** The one Android source, configured on first use; two Android sources are never guessed between. */
    private suspend fun source(): SourceFound {
        var found: UUID? = null
        var cursor: ProviderInstanceCursor? = null
        var stamp: ProviderReadStamp? = null
        do {
            val page = providers.instances(cursor) as? ProviderInstancesRead.Ready ?: return SourceFound.Changed
            if (stamp == null) stamp = page.stamp
            for (view in page.items.filter { it.instance.kind == GameProviderKind.ANDROID }) {
                if (found != null) return SourceFound.Ambiguous
                found = view.instance.instanceId
            }
            cursor = page.next
        } while (cursor != null)
        found?.let { return SourceFound.Ready(it) }
        val read = checkNotNull(stamp)
        val id = ids()
        val command = GameProviderCommand(read.generation, read.epoch, ids(), clock(),
            ProviderAction.Configure(GameProviderInstance(id, GameProviderKind.ANDROID, SOURCE_LABEL), 0))
        return when (providers.execute(command)) {
            is ProviderWrite.Durable -> SourceFound.Ready(id)
            else -> SourceFound.Changed
        }
    }

    /** True when this group's binding exists and every observed target is retained under it with the same title. */
    private suspend fun stored(source: UUID, group: AndroidGameGroup): Boolean {
        val item = AndroidGameKeys.group(group.packageName, group.userSerial) ?: return false
        val binding = (providers.binding(source, item) as? ProviderBindingRead.Ready)?.binding ?: return false
        val retained = HashMap<AndroidGameLocator, String>()
        var cursor: ProviderTargetCursor? = null
        do {
            val page = providers.targets(binding.gameId, cursor) as? ProviderTargetsRead.Ready ?: return false
            for (view in page.items) {
                if (view.target.instance.instanceId != source) continue
                val locator = view.target.locator as? AndroidGameLocator ?: continue
                retained[locator] = view.observedLabel
            }
            cursor = page.next
        } while (cursor != null)
        return group.targets.all { retained[it] == group.observedTitle }
    }

    /** One prepared ADMIT through the existing writer; any refusal or conflict is counted, never retried here. */
    private suspend fun import(source: UUID, group: AndroidGameGroup): Boolean {
        val request = try {
            NativeGameImportRequest(source, group, ids(), clock(), ids(), group.targets.associateWith { ids() })
        } catch (_: IllegalArgumentException) {
            return false
        }
        val ready = imports.prepare(request) as? NativeGameImportPreparation.Ready ?: return false
        return imports.execute(ready) is ProviderWrite.Durable
    }

    private sealed interface SourceFound {
        data class Ready(val instanceId: UUID) : SourceFound
        data object Ambiguous : SourceFound
        data object Changed : SourceFound
    }

    companion object {
        /** The Android source's stored label; not shown as a game or platform name. */
        private const val SOURCE_LABEL = "Android"

        suspend fun open(context: Context): NativeGameSync = NativeGameSync(GameProviders.open(context),
            NativeGameImports.open(context), System::currentTimeMillis, UUID::randomUUID)

        internal fun forTesting(store: DurableStore, clock: () -> Long = { 1_000L },
            ids: () -> UUID = UUID::randomUUID): NativeGameSync =
            NativeGameSync(GameProviders.forTesting(store), NativeGameImports.forTesting(store), clock, ids)
    }
}

/** What one sync did; counts are of observed groups, never of installed or playable games. */
sealed interface NativeGameSyncResult {
    /** Android did not share its apps; nothing was imported or changed. */
    data object Unavailable : NativeGameSyncResult

    /** More than one Android source exists; nothing was imported until that is resolved. */
    data object SourceAmbiguous : NativeGameSyncResult

    /** The store changed while the source was read or configured; nothing was imported this pass. */
    data object Changed : NativeGameSyncResult

    data class Done(val imported: Int, val unchanged: Int, val refused: Int, val partial: Boolean) : NativeGameSyncResult
}
