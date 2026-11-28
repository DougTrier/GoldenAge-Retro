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
import com.goldenageretro.persistence.providers.AppShortcutLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator
import com.goldenageretro.persistence.providers.SteamLibraryLocator
import java.util.UUID

// The file keeps its baseline 640 name, which the impact map tracks; it holds both kept lists since baseline 641.

/** One game in a list Goldenage keeps, and the label its source gave it. */
data class ListedGameEntry(val locator: GameProviderLocator, val label: String)

/**
 * A provider source whose games Goldenage keeps a list of (step 5 of docs/plans/UNIFIED-LIBRARY-UI.md): the kept game
 * shortcuts and the owned Steam games. Each has one source of its own kind, and only its own locators.
 */
enum class ListedGameSource(val kind: GameProviderKind, internal val sourceLabel: String, private val prefix: String) {
    SHORTCUTS(GameProviderKind.APP_SHORTCUT, "Shortcuts", "shortcut"),
    STEAM(GameProviderKind.STEAM, "Steam", "steam-owned"),

    /** A paired Sunshine host's app list (IMP-30.04, baseline 646), by the host's numeric GameStream ID. */
    SUNSHINE(GameProviderKind.MOONLIGHT, "Sunshine", "gamestream");

    /** The game's binding key, or null when the locator is not this source's or exceeds a bound. */
    fun group(locator: GameProviderLocator): String? = identity(locator)?.let { key("$prefix-group-v1:$it") }

    /** The game's one target key, or null as for [group]. */
    fun target(locator: GameProviderLocator): String? = identity(locator)?.let { key("$prefix-target-v1:$it") }

    /** Exact literal identity; length prefixes keep any character in a package or shortcut id from running on. */
    private fun identity(locator: GameProviderLocator): String? = when {
        this == SHORTCUTS && locator is AppShortcutLocator -> {
            if (!GameProviderCommands.validText(locator.packageName, 256, 1024)) null
            else if (!GameProviderCommands.validText(locator.shortcutId, 512, 2048)) null
            else "${locator.userSerial}:${locator.packageName.length}:${locator.packageName}:" +
                "${locator.shortcutId.length}:${locator.shortcutId}"
        }
        this == STEAM && locator is SteamLibraryLocator -> "${locator.userSerial}:${locator.appId}"
        this == SUNSHINE && locator is MoonlightGameLocator && locator.app is MoonlightApplication.VerifiedId ->
            "${locator.hostId}:${locator.app.id}"
        else -> null
    }

    private fun key(value: String): String? =
        value.takeIf { it.length <= 1024 && GameProviderCommands.validText(it, 1024, 4096) }
}

/**
 * Brings one kept list into the provider store, so the unified Library shows its games with the rest (step 5;
 * IMP-30.03, IMP-26.05). The source is configured the first time; each entry is one game with one target. An entry
 * already stored with the same label writes nothing (INV-504). A binding keeps its canonical game, birth and remembered
 * choice; a label never identifies or merges games. Nothing is ever removed here: an entry taken off the list keeps its
 * stored game, as Android games do. Nothing here starts a game or decides it is available.
 */
class ListedGameSync private constructor(
    private val providers: GameProviders,
    private val source: ListedGameSource,
    private val clock: () -> Long,
    private val ids: () -> UUID,
) {
    /** One pass; corruption, cancellation and fatal errors propagate rather than becoming a count. */
    suspend fun sync(entries: List<ListedGameEntry>): ListedGameSyncResult {
        if (entries.isEmpty()) return ListedGameSyncResult.Done(0, 0, 0)
        val instance = when (val found = instance()) {
            is SourceFound.Ready -> found.instanceId
            SourceFound.Ambiguous -> return ListedGameSyncResult.SourceAmbiguous
            SourceFound.Changed -> return ListedGameSyncResult.Changed
        }
        var imported = 0
        var unchanged = 0
        var refused = 0
        for (entry in entries) {
            when (admit(instance, entry)) {
                Step.UNCHANGED -> unchanged++
                Step.IMPORTED -> imported++
                Step.REFUSED -> refused++
            }
        }
        return ListedGameSyncResult.Done(imported, unchanged, refused)
    }

    /** The one source of this kind, configured on first use; two are never guessed between. */
    private suspend fun instance(): SourceFound {
        var found: UUID? = null
        var cursor: ProviderInstanceCursor? = null
        var stamp: ProviderReadStamp? = null
        do {
            val page = providers.instances(cursor) as? ProviderInstancesRead.Ready ?: return SourceFound.Changed
            if (stamp == null) stamp = page.stamp
            for (view in page.items.filter { it.instance.kind == source.kind }) {
                if (found != null) return SourceFound.Ambiguous
                found = view.instance.instanceId
            }
            cursor = page.next
        } while (cursor != null)
        found?.let { return SourceFound.Ready(it) }
        val read = checkNotNull(stamp)
        val id = ids()
        val command = GameProviderCommand(read.generation, read.epoch, ids(), clock(),
            ProviderAction.Configure(GameProviderInstance(id, source.kind, source.sourceLabel), 0))
        return when (providers.execute(command)) {
            is ProviderWrite.Durable -> SourceFound.Ready(id)
            else -> SourceFound.Changed
        }
    }

    /**
     * One ADMIT through the existing writer, prepared from reads that share one stamp. A retained target under this
     * entry's key with another locator is ambiguous ownership and refuses; any refusal or conflict is counted, never
     * retried here.
     */
    private suspend fun admit(instanceId: UUID, entry: ListedGameEntry): Step {
        val locator = entry.locator
        val group = source.group(locator) ?: return Step.REFUSED
        val item = source.target(locator) ?: return Step.REFUSED
        if (!GameProviderCommands.validText(entry.label, ProviderStoreLimits.MAX_LABEL_POINTS,
                ProviderStoreLimits.MAX_LABEL_BYTES)) return Step.REFUSED
        val instance = providers.instance(instanceId) as? ProviderInstanceRead.Ready ?: return Step.REFUSED
        if (instance.view.instance.kind != source.kind) return Step.REFUSED
        val stamp = instance.stamp

        val gameId: UUID
        val bindingRevision: Long
        val linkRevision: Long
        val existing: ProviderTargetView?
        when (val read = providers.binding(instanceId, group)) {
            is ProviderBindingRead.Absent -> {
                if (read.stamp != stamp) return Step.REFUSED
                gameId = ids(); bindingRevision = 0; linkRevision = 0; existing = null
            }
            is ProviderBindingRead.Ready -> {
                if (read.stamp != stamp) return Step.REFUSED
                val link = read.binding.currentIdentityLinkRevision
                if (link == null || link <= 0) return Step.REFUSED
                gameId = read.binding.gameId; bindingRevision = read.binding.bindingRevision; linkRevision = link
                existing = when (val found = retained(gameId, instanceId, item, stamp)) {
                    Retained.Changed -> return Step.REFUSED
                    Retained.None -> null
                    is Retained.Found -> found.view
                }
            }
        }
        if (existing != null) {
            if (existing.target.locator != locator) return Step.REFUSED
            if (existing.observedLabel == entry.label) return Step.UNCHANGED
        }
        val target = ProviderBirthTarget(existing?.target?.targetId ?: ids(), item, entry.label, locator,
            existing?.observationRevision ?: 0)
        val command = GameProviderCommand(stamp.generation, stamp.epoch, ids(), clock(),
            ProviderAction.Admit(instanceId, instance.view.configurationRevision, gameId, group, bindingRevision,
                linkRevision, listOf(target)))
        GameProviderCommands.freeze(command) ?: return Step.REFUSED
        return if (providers.execute(command) is ProviderWrite.Durable) Step.IMPORTED else Step.REFUSED
    }

    /** This source's retained target under [item] for [gameId], read at exactly [stamp]. */
    private suspend fun retained(gameId: UUID, instanceId: UUID, item: String, stamp: ProviderReadStamp): Retained {
        var found: ProviderTargetView? = null
        var cursor: ProviderTargetCursor? = null
        do {
            val page = providers.targets(gameId, cursor) as? ProviderTargetsRead.Ready ?: return Retained.Changed
            if (page.stamp != stamp) return Retained.Changed
            for (view in page.items) {
                if (view.target.instance.instanceId != instanceId || view.target.itemId != item) continue
                if (found != null) return Retained.Changed
                found = view
            }
            cursor = page.next
        } while (cursor != null)
        return found?.let { Retained.Found(it) } ?: Retained.None
    }

    private enum class Step { IMPORTED, UNCHANGED, REFUSED }

    private sealed interface Retained {
        data class Found(val view: ProviderTargetView) : Retained
        data object None : Retained
        data object Changed : Retained
    }

    private sealed interface SourceFound {
        data class Ready(val instanceId: UUID) : SourceFound
        data object Ambiguous : SourceFound
        data object Changed : SourceFound
    }

    companion object {
        suspend fun open(context: Context, source: ListedGameSource): ListedGameSync =
            ListedGameSync(GameProviders.open(context), source, System::currentTimeMillis, UUID::randomUUID)

        internal fun forTesting(store: DurableStore, source: ListedGameSource, clock: () -> Long = { 1_000L },
            ids: () -> UUID = UUID::randomUUID): ListedGameSync =
            ListedGameSync(GameProviders.forTesting(store), source, clock, ids)
    }
}

/** What one sync did; counts are of listed entries, never of installed or startable games. */
sealed interface ListedGameSyncResult {
    /** More than one source of this kind exists; nothing was imported until that is resolved. */
    data object SourceAmbiguous : ListedGameSyncResult

    /** The store changed while the source was read or configured; nothing was imported this pass. */
    data object Changed : ListedGameSyncResult

    data class Done(val imported: Int, val unchanged: Int, val refused: Int) : ListedGameSyncResult
}
