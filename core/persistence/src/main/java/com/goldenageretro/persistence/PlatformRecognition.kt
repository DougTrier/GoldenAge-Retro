/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.text.Normalizer
import java.util.Locale

/** Which evidence decided a platform, strongest first. The user's own choice is applied before this and always wins. */
internal enum class PlatformEvidenceTier { Header, FolderAndExtension, SingleSystemExtension }

internal sealed interface PlatformRecognitionResult {
    /**
     * A platform decided automatically. [mismatchFolderPlatform] is set when a single-system extension sits in a
     * recognised folder of another system: the extension decides, and the user is offered one choice for the group.
     */
    data class Recognised(
        val platformId: String,
        val tier: PlatformEvidenceTier,
        val mismatchFolderPlatform: String? = null,
    ) : PlatformRecognitionResult

    /** Nothing decides; the user is asked. [candidates] are the systems whose extensions include this one. */
    data class NeedsPlatform(val candidates: List<String>) : PlatformRecognitionResult
}

/**
 * INV-132 as amended (docs/critical/PLATFORM-EVIDENCE.md Part F): a pinned header reader, then the nearest recognised system
 * folder whose system uses the file's extension, then an extension only one system uses; otherwise ask. Folder
 * names are untrusted text, matched exactly against the shipped table after normalisation, never by substring.
 */
internal object PlatformRecognition {
    const val MAX_FOLDER_NAME_LENGTH: Int = 64
    const val MAX_ANCESTOR_DEPTH: Int = 8
    const val MAX_FILE_NAME_LENGTH: Int = 255

    private val FOLDER_TO_PLATFORM: Map<String, String> = buildMap {
        for (entry in PlatformTable.ENTRIES) for (folder in entry.folderNames) {
            val key = requireNotNull(normaliseFolder(folder)) { "Shipped folder name does not normalise: $folder" }
            check(put(key, entry.platformId) == null) { "Folder name claimed twice: $folder" }
        }
    }

    private val SINGLE_SYSTEM: Map<String, String> = buildMap {
        for (entry in PlatformTable.ENTRIES) for (ext in entry.singleSystemExtensions) {
            check(put(ext, entry.platformId) == null) { "Single-system extension claimed twice: $ext" }
        }
    }

    /**
     * A system that also plays another system's own files, in its own folder (INV-811): SuperGrafx plays PC Engine
     * HuCards, and its games are often dumped as .pce, so a .pce in a SuperGrafx folder is SuperGrafx. Elsewhere .pce stays
     * PC Engine's single-system extension, as the approved table says. [FOLDER_RULES_VERSION] is in the publication basis,
     * so an unchanged library is checked again once.
     */
    private val PLAYS_IN_ITS_FOLDER: Map<String, Set<String>> = mapOf("supergrafx" to setOf(".pce"))
    const val FOLDER_RULES_VERSION: Int = 2

    private val USERS_OF: Map<String, List<String>> = buildMap<String, MutableList<String>> {
        for (entry in PlatformTable.ENTRIES) for (ext in entry.singleSystemExtensions + entry.sharedExtensions) {
            getOrPut(ext) { mutableListOf() }.add(entry.platformId)
        }
    }.mapValues { (_, ids) -> ids.distinct().sorted() }

    /** Maker words a folder name may start with, normalised; each maps to the maker named in the table. */
    private val MAKERS: Map<String, String> = PlatformTable.ENTRIES.map { it.maker }.filter { it != "Various" }.distinct()
        .associateBy { requireNotNull(normaliseFolder(it)) }

    /** Archives inside a recognised system folder belong to that system (table revision 2). */
    private val ARCHIVES = setOf(".zip", ".7z")

    /**
     * The shipped system a folder name means, or null: an exact match of its short or full name, or a maker word
     * followed by a name of a system by that maker ("Sega Genesis" yes, "Sony Genesis" no). Control, format and
     * oversized names never match.
     */
    fun folderPlatform(folderName: String): String? {
        val key = normaliseFolder(folderName) ?: return null
        FOLDER_TO_PLATFORM[key]?.let { return it }
        for ((prefix, maker) in MAKERS) {
            if (!key.startsWith(prefix) || key.length == prefix.length) continue
            val system = FOLDER_TO_PLATFORM[key.substring(prefix.length)] ?: continue
            if (PlatformTable.BY_ID.getValue(system).maker == maker) return system
        }
        return null
    }

    internal fun normaliseFolder(name: String): String? {
        if (name.isEmpty() || name.length > MAX_FOLDER_NAME_LENGTH) return null
        // Every control and format character is refused: bidirectional overrides, isolates, marks and zero-width
        // characters can make a name display as something it is not.
        if (name.any { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() }) return null
        val folded = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val key = folded.filterNot { it == ' ' || it == '-' || it == '_' || it == '.' }
        return key.ifEmpty { null }
    }

    /** The shipped systems whose files use this extension, sorted: Needs review suggestions, never a guess. */
    fun usersOf(extension: String): List<String> = USERS_OF[extension].orEmpty()

    /** Lower-case final extension including the dot, or null. Only the last segment counts: `.tar.gz` is `.gz`. */
    internal fun extensionOf(fileName: String): String? {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.length - 1) return null
        return fileName.substring(dot).lowercase(Locale.ROOT)
    }

    /**
     * Why a file is not a game, or null. Operating-system companions (`._Game.sfc`, `.DS_Store`) are always ignored.
     * A listed extension is not ignored when the nearest recognised system folder's system natively uses it, so a
     * `pico8/cart.png` stays a game. A name with control or format characters is never ignored; it stays reviewable.
     */
    private const val BIOS_FOLDER = "bios"

    fun nonGame(fileName: String, ancestorFolders: List<String>): NonGameGroup? {
        if (fileName.isEmpty() || fileName.length > MAX_FILE_NAME_LENGTH ||
            fileName.any { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() }) return null
        // Everything in a folder named "bios" is firmware, as emulators and front-ends lay it out (Doug, 2026-09-27).
        if (ancestorFolders.asSequence().take(MAX_ANCESTOR_DEPTH).any { it.equals(BIOS_FOLDER, ignoreCase = true) }) return NonGameGroup.Bios
        // Everything inside a PS3 or PSP game's data folder belongs to that game, never a game of its own (INV-611).
        if (ancestorFolders.asSequence().take(MAX_ANCESTOR_DEPTH).any { it.lowercase(Locale.ROOT) in NonGameFiles.GAME_DATA_FOLDERS }) return NonGameGroup.GameData
        val group = NonGameFiles.group(fileName) ?: return EmulatorDataFiles.group(fileName, ancestorFolders)
        if (group == NonGameGroup.SystemFile || group == NonGameGroup.Bios) return group
        val ext = extensionOf(fileName) ?: return null
        val folder = ancestorFolders.asSequence().take(MAX_ANCESTOR_DEPTH).mapNotNull(::folderPlatform).firstOrNull()
        return group.takeUnless { folder != null && folder in USERS_OF[ext].orEmpty() }
    }

    /**
     * Decides a platform for one file. [ancestorFolders] are the file's folder names from nearest to farthest;
     * only the first [MAX_ANCESTOR_DEPTH] are considered. [readerPlatform] is a pinned reader's validated platform.
     */
    fun decide(fileName: String, ancestorFolders: List<String>, readerPlatform: String? = null): PlatformRecognitionResult {
        if (readerPlatform != null) return PlatformRecognitionResult.Recognised(readerPlatform, PlatformEvidenceTier.Header)
        val ext = extensionOf(fileName) ?: return PlatformRecognitionResult.NeedsPlatform(emptyList())
        val users = USERS_OF[ext].orEmpty()
        val nearestSystemFolder = ancestorFolders.asSequence().take(MAX_ANCESTOR_DEPTH).mapNotNull(::folderPlatform).firstOrNull()
        val single = SINGLE_SYSTEM[ext]
        if (single != null) {
            // A system that plays another's files and lists that extension as its own decides in its own folder: a .pce in
            // a SuperGrafx folder is SuperGrafx (INV-811; Doug's Daimakai Mura was sent to the PC Engine core, white).
            if (nearestSystemFolder != null && nearestSystemFolder != single && ext in PLAYS_IN_ITS_FOLDER[nearestSystemFolder].orEmpty()) {
                return PlatformRecognitionResult.Recognised(nearestSystemFolder, PlatformEvidenceTier.FolderAndExtension)
            }
            val mismatch = nearestSystemFolder?.takeIf { it != single }
            return PlatformRecognitionResult.Recognised(single, PlatformEvidenceTier.SingleSystemExtension, mismatch)
        }
        if (nearestSystemFolder != null && (nearestSystemFolder in users || ext in ARCHIVES)) {
            return PlatformRecognitionResult.Recognised(nearestSystemFolder, PlatformEvidenceTier.FolderAndExtension)
        }
        return PlatformRecognitionResult.NeedsPlatform(users)
    }
}
