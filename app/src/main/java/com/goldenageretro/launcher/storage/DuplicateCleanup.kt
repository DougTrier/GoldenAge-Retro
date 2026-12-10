/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.content.Context
import android.os.Environment
import androidx.core.net.toUri
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.persistence.GameAliases
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.SharedStorageAccess
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.persistence.ShownOnce
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException

/**
 * Where a game's file is on this device, and how a game folder reads to a person. In 1.33.0.0 games stored twice
 * delete no file (Doug, 2026-11-25, after Codex's release re-audit: "Turn deleting off"): the drive cleanup of INV-828
 * is not offered, and a copy stored twice is only ever shown once, its file untouched. These helpers serve Show
 * once, Game copies and the preference for the copy on this device (INV-829).
 */
internal object DuplicateCleanup {
    /** One side of a pair, on this device: its file and its drive ("primary" or a card's UUID). */
    class Side(val gameId: UUID, val file: File, val drive: String)

    /** Where [gameId]'s file is on this device, or null when it is not a file on this device's own storage. */
    suspend fun side(context: Context, gameId: UUID): Side? {
        val source = try {
            GameLaunches.open(context).source(gameId.toString()) as? LaunchSource.Ready
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return null
        // Only a path on this device's own volumes: a network share's or any provider's document has none (INV-828).
        val path = EmulatorRoutes.devicePath(source.treeUri.toUri(), source.documentId) ?: return null
        val file = File(path)
        val drive = when {
            path.startsWith("${Environment.getExternalStorageDirectory().path}/") -> "primary"
            path.startsWith("/storage/") -> path.removePrefix("/storage/").substringBefore('/')
            else -> return null
        }
        return if (file.isFile) Side(gameId, file, drive) else null
    }

    /** Whether [gameId]'s file was on this device and is gone now (the person deleted or moved it). */
    suspend fun gone(context: Context, gameId: UUID): Boolean {
        val source = try {
            GameLaunches.open(context).source(gameId.toString()) as? LaunchSource.Ready
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return false
        val path = EmulatorRoutes.devicePath(source.treeUri.toUri(), source.documentId) ?: return false
        return !File(path).exists()
    }

    /**
     * A game folder as a person reads it (baseline 1139): "primary:Games" is internal storage, a card's volume is the SD
     * card, and a network share's folder is \\server\share\folder.
     */
    fun folderName(folder: String, internal: String, card: String): String {
        com.goldenageretro.persistence.NetworkShares.parse(folder)?.let { (share, path) ->
            val label = com.goldenageretro.persistence.NetworkShares.backend?.label(share) ?: return folder
            return if (path.isEmpty()) label else label + "\\" + path.replace('/', '\\')
        }
        // Goldenage's own direct device folders name their volume after "shared-" (Codex release re-audit 8).
        val volume = folder.substringBefore(':', "").removePrefix(SharedStorageAccess.PREFIX)
        val rest = folder.substringAfter(':', "")
        val where = when {
            volume == "primary" || volume == "internal" -> internal
            volume.isNotEmpty() && volume.matches(Regex("[A-Za-z0-9-]{1,64}")) -> card
            else -> return folder
        }
        return if (rest.isEmpty()) where else "$where › ${rest.replace("/", " › ")}"
    }
}

/**
 * The copy on this device is preferred to one on a network share (Doug, 2026-11-05: "We prefer on device rather then
 * NAS so if there is a duplicate on NAS and local storage we auto hide the game on the NAS. If game is ever deleted
 * locally then the game on the NAS can be unhidden"; INV-829). Run after each pass that proves copies the same: a
 * network copy of a game that is also a file on this device is shown once, the device copy kept; a network copy hidden
 * so whose device copy is no longer a file here is shown again. No file is ever changed, on the share or here.
 */
internal object PreferDevice {
    /** Whether [gameId]'s file is on a network share. */
    suspend fun onShare(context: Context, gameId: UUID): Boolean {
        val source = try {
            GameLaunches.open(context).source(gameId.toString()) as? LaunchSource.Ready
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return false
        val tree = source.treeUri.toUri()
        if (tree.authority != context.packageName + ".ownedfolders") return false
        return com.goldenageretro.persistence.NetworkShares.isShare(android.provider.DocumentsContract.getTreeDocumentId(tree))
    }

    /** What the pass changed: network copies hidden and shown again. */
    class Changed(val hidden: Int, val shown: Int)

    suspend fun reconcile(context: Context): Changed {
        val aliases = GameAliases.open(context)
        // Every pair and every copy shown once, a page at a time: never only the first page the person's list shows,
        // so pairs that stay undecided cannot keep later ones from their turn (Codex release re-audit 3).
        val hidden = everyPage({ aliases.pairsAfter(it) }, aliases::cursorOf) { pair ->
            if (pair.differences.isNotEmpty()) return@everyPage false
            val oriented = when {
                DuplicateCleanup.side(context, pair.kept.gameId) != null && onShare(context, pair.copy.gameId) -> pair
                DuplicateCleanup.side(context, pair.copy.gameId) != null && onShare(context, pair.kept.gameId) -> aliases.reversed(pair)
                else -> null
            } ?: return@everyPage false
            StoredTwice.showOnce(context, oriented) == StoredTwiceOutcome.DONE
        }
        val shown = everyPage<ShownOnce, UUID>({ aliases.shownOnceAfter(it) }, { it.copy.gameId }) { once ->
            onShare(context, once.copy.gameId) && keptGone(context, aliases, once.keptGameId) &&
                aliases.restoreAutomatic(once) == ShelfWrite.Saved
        }
        return Changed(hidden, shown)
    }

    /** Whether the game a copy was shown once for is proven gone, by [provenGone]. */
    private suspend fun keptGone(context: Context, aliases: GameAliases, keptGameId: UUID): Boolean {
        val read = try { GameLaunches.open(context).source(keptGameId.toString()) to
            aliases.onDeviceStorage(keptGameId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { LaunchSource.Unavailable to null }
        return provenGone(read.first, read.second == true,
            { EmulatorRoutes.devicePath(it.treeUri.toUri(), it.documentId) }) { path ->
            try { File(path).exists() } catch (_: SecurityException) { true }
        }
    }

    /**
     * Whether the kept game is proven gone, so the network copy shown once for it may return (INV-829: the copy on
     * this device is preferred, and the network copy returns when it is gone; Codex release re-audits 4 and 5). The
     * Library no longer lists it; or its recorded folder is on this device's own storage ([onDevice]) and the
     * Library's record says it is incomplete or its folder away or without access, or its file there no longer
     * exists. A lookup that failed, a game in another app's storage, or one on a network share that is away for now
     * proves nothing, and the person's choice stays.
     */
    internal fun provenGone(source: LaunchSource, onDevice: Boolean, devicePath: (LaunchSource.Ready) -> String?,
        exists: (String) -> Boolean): Boolean = when (source) {
        LaunchSource.NotInLibrary -> true
        LaunchSource.Unavailable -> false
        is LaunchSource.Ready -> onDevice && devicePath(source)?.let { !exists(it) } ?: false
        LaunchSource.Incomplete, LaunchSource.FolderUnavailable, is LaunchSource.FolderAway -> onDevice
    }

    /**
     * [act] on every item of every page [page] gives, each page read after the last one's [cursor], until a page comes
     * back short of [size]; the count [act] says it changed. A cursor that does not move ends the pass.
     */
    internal suspend fun <T, C : Any> everyPage(page: suspend (C?) -> List<T>, cursor: (T) -> C,
        size: Int = GameAliases.MAX, act: suspend (T) -> Boolean): Int {
        var after: C? = null
        var changed = 0
        while (true) {
            val items = page(after)
            for (item in items) if (act(item)) changed++
            if (items.size < size) return changed
            val next = cursor(items.last())
            if (next == after) return changed
            after = next
        }
    }
}
