/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

/** One further file of a copied set: a disc or track a sheet or playlist names. */
internal data class CopyFile(
    val sourceDoc: String,
    val copyDoc: String,
    val size: Long,
    val modified: Long,
    val sha256: String,
)

/**
 * One verified copy of a network game, kept in the person's chosen folder on this device: its own file, and for a sheet
 * or playlist every file it names ([members]). [size] is the whole set's.
 */
internal data class GameCopy(
    val gameId: String,
    val title: String,
    val sourceTree: String,
    val sourceDoc: String,
    val size: Long,
    val modified: Long,
    val sha256: String,
    val copyTree: String,
    val copyDoc: String,
    val lastUsed: Long,
    val pinned: Boolean,
    val members: List<CopyFile> = emptyList(),
)

/**
 * What an earlier version recorded, from one read of the record (Codex release re-audit 12), for the Storage page's
 * read-only list while kept copies are not offered: the copies folder, each kept copy, each name an interrupted copy
 * journaled, and whether every entry could be read whole. Recorded names only: nothing checks what is at them now.
 */
internal data class EarlierCopies(
    val folder: String?,
    val kept: List<EarlierCopy>,
    val unfinished: List<String>,
    val whole: Boolean,
)

/** One copy an earlier version kept: its title, its size when recorded, and every file name it recorded. */
internal data class EarlierCopy(val title: String, val size: Long?, val docs: List<String>)

/** How a copy run stands, for the game's details and the Storage page. */
internal data class CopyProgress(
    val gameId: String,
    val title: String,
    val total: Long,
    val done: Long = 0,
    val state: CopyState = CopyState.COPYING,
    val run: Long = 0,
)

internal enum class CopyState {
    COPYING, VERIFYING, KEPT, STOPPED, FAILED, CHANGED, NO_ROOM, OVER_LIMIT, SET_INCOMPLETE,
}

/** Why a copy did not start; [OFF] while kept copies are not offered ([keptCopiesOffered]). */
internal enum class CopyStart { STARTED, BUSY, NO_FOLDER, FOLDER_LOST, NOT_NETWORK, UNREADABLE, OFF }

/**
 * Whether kept copies of network games are offered. Not in 1.33.0.0 (Doug, November 26, 2026, after Codex's tenth
 * release re-audit and two more internal review rounds found further defects: "Turn it off"): no copy is made, Play
 * never sends one, and Copy and play is not offered. What an earlier version kept is listed, read only, in Settings,
 * Storage, and nothing there is deleted (Doug, November 26, 2026: "List, don't delete"). The feature's code stays for a
 * later update.
 */
internal val keptCopiesOffered = false
