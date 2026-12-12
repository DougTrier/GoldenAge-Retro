/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.os.Process
import android.os.UserManager
import com.goldenageretro.launcher.apps.AndroidGameList
import com.goldenageretro.launcher.keys.SteamGamesCache
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.launcher.shortcuts.GameShortcuts
import com.goldenageretro.persistence.LibraryPages
import com.goldenageretro.persistence.ListedGameEntry
import com.goldenageretro.persistence.ListedGameSource
import com.goldenageretro.persistence.ListedGameSync
import com.goldenageretro.persistence.ListedGameSyncResult
import com.goldenageretro.persistence.providers.AppShortcutLocator
import com.goldenageretro.persistence.providers.SteamLibraryLocator
import kotlinx.coroutines.launch
import com.goldenageretro.persistence.UnifiedLibraryGroupsView
import com.goldenageretro.persistence.UnifiedLibrarySelection
import com.goldenageretro.persistence.providers.GameProviderKind

/**
 * The Library sidebar's provider rows (step 3 of docs/plans/UNIFIED-LIBRARY-UI.md): one per provider with games, in
 * [LibraryPages.PROVIDER_ROWS]' order, as its reserved key and count. A refused read shows none; the retro platforms and
 * All platforms stay, so every view is still in reach.
 */
internal object UnifiedProviderRows {
    /** Every game All platforms lists, other apps' games included (INV-609); null when the read was refused. */
    fun allGames(read: UnifiedLibraryGroupsView): Long? =
        (read as? UnifiedLibraryGroupsView.Ready)?.summary?.totals?.games

    fun of(read: UnifiedLibraryGroupsView): List<Pair<String, Long>> {
        val ready = read as? UnifiedLibraryGroupsView.Ready ?: return emptyList()
        val counts = ready.groups.mapNotNull { group ->
            (group.selection as? UnifiedLibrarySelection.ProviderKind)?.let { it.kind to group.games }
        }.toMap()
        return LibraryPages.PROVIDER_ROWS.mapNotNull { kind ->
            counts[kind]?.takeIf { it > 0 }?.let { LibraryPages.providerKey(kind) to it }
        }
    }
}

/**
 * Step 5: the lists Goldenage keeps, as provider games, so they come into the unified Library with the rest: the game
 * shortcuts (Moonlight, GameNative, Steam Link, Xbox) and the owned Steam games, which belong to this profile. A stored
 * entry with the same label writes nothing; a malformed kept entry is left out rather than guessed. A list already
 * synced whole in this run is not read again until it changes (a Steam library can hold thousands). It runs on its own
 * job, one at a time, so the Library never waits for it; a new admission joins the unified index then, not at the next
 * scan.
 */
internal object UnifiedListedGames {
    private val synced = java.util.concurrent.ConcurrentHashMap<ListedGameSource, List<ListedGameEntry>>()
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    private val androidSynced = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Starts a pass unless one is running; a failed pass is tried again at the next Library read. */
    fun start(context: Context) {
        if (!running.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            try {
                if (androidSynced.compareAndSet(false, true)) {
                    try {
                        AndroidGameList.read(app)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        androidSynced.set(false)
                        throw cancelled
                    } catch (_: Exception) {
                        androidSynced.set(false)
                    }
                }
                sync(app)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { } finally { running.set(false) }
        }
    }

    private suspend fun sync(context: Context) {
        // Approvals a stopped process left are settled first, so no row Android never accepted is brought in (18-03).
        GameShortcuts.reconcileApprovals(context)
        val shortcuts = GameShortcuts.kept(context).mapNotNull { kept ->
            entry(kept.label) { AppShortcutLocator(kept.packageName, kept.shortcutId, kept.userSerial) }
        }
        var imported = sync(context, ListedGameSource.SHORTCUTS, shortcuts)
        val serial = runCatching {
            context.getSystemService(UserManager::class.java)?.getSerialNumberForUser(Process.myUserHandle())
        }.getOrNull()
        if (serial != null) {
            // Only the signed-in account's own list comes into the Library (Codex release re-audit 18, finding 18-07);
            // while who is signed in cannot be read, the Library's Steam games are left as they are until it can.
            val observed = UserKeyLogin.steam(context).observe()
            if (observed is CredentialResult.Success) {
                val account = observed.value.takeIf { it.signedIn }?.user
                val steam = SteamGamesCache(context).read(account).mapNotNull { game ->
                    entry(game.name) { SteamLibraryLocator(game.appId, serial) }
                }
                imported = sync(context, ListedGameSource.STEAM, steam) || imported
            }
        }
        if (imported) AndroidGameList.refreshUnified(context.applicationContext)
    }

    /** True when a game was newly admitted; a list is remembered only after a pass with nothing refused. */
    private suspend fun sync(context: Context, source: ListedGameSource, entries: List<ListedGameEntry>): Boolean {
        if (synced[source] == entries) return false
        val result = ListedGameSync.open(context, source).sync(entries)
        if (result is ListedGameSyncResult.Done && result.refused == 0) synced[source] = entries
        return result is ListedGameSyncResult.Done && result.imported > 0
    }

    private fun entry(label: String, locator: () -> com.goldenageretro.persistence.providers.GameProviderLocator) =
        try { ListedGameEntry(locator(), label) } catch (_: IllegalArgumentException) { null }
}

/** A provider's name in the sidebar and the filter chip. */
@Composable
internal fun providerRowName(kind: GameProviderKind): String = stringResource(providerRowNameRes(kind))

/**
 * A provider row's name, never a place row's (INV-839; Doug, 2026-11-05: "PC and Steam is on the list twice"): the place
 * opens its page (PC and Steam, Android), the provider row narrows the Library to those games.
 */
internal fun providerRowNameRes(kind: GameProviderKind): Int = when (kind) {
    GameProviderKind.ANDROID -> R.string.unified1152_android_games
    GameProviderKind.MOONLIGHT -> R.string.unified_provider_moonlight
    GameProviderKind.APP_SHORTCUT -> R.string.unified1152_shortcuts
    else -> R.string.unified_provider_steam
}
