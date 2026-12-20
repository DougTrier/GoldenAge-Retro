/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File

/** One detected storage drive (Internal Storage or removable microSD/USB). */
data class DetectedDrive(
    val volumeId: String,
    val label: String,
    val isPrimary: Boolean,
    val rootDir: File?,
)

/** One verified existing ROM or BIOS candidate folder found on a mounted drive. */
data class DetectedFolderCandidate(
    val driveLabel: String,
    val volumeId: String,
    val relativePath: String,
    val isPrimaryDrive: Boolean,
    val hasVerifiedFiles: Boolean = false,
) {
    val displayPath: String get() = "$driveLabel / $relativePath"
    val documentId: String get() = DeviceStorageProbe.buildExternalDocumentId(volumeId, relativePath)
}

/** Snapshot of drives and verified existing ROM/BIOS/Keys/Launcher-Art folders (strictly read-only, Rule #1). */
data class StorageDiscoverySnapshot(
    val drives: List<DetectedDrive>,
    val romCandidates: List<DetectedFolderCandidate>,
    val biosCandidates: List<DetectedFolderCandidate>,
    val keysCandidates: List<DetectedFolderCandidate> = emptyList(),
    val launcherArtCandidates: List<DetectedFolderCandidate> = emptyList(),
)

/**
 * Multi-drive ROM and BIOS folder discovery using Android's official StorageManager (API 30+).
 *
 * Only surfaces folders verified to exist on disk so SAF `EXTRA_INITIAL_URI` jumps directly into
 * a selectable folder instead of hitting Android's "Can't use this folder" root screen.
 */
internal object DeviceStorageProbe {
    internal const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    val ROM_FOLDER_NAMES = listOf("ROMs", "Roms", "roms", "Games", "games", "Emulation/roms", "Emulation")
    val BIOS_FOLDER_NAMES = listOf("BIOS", "bios", "Bios Files", "BIOS Files", "Emulation/bios")
    val KEYS_FOLDER_NAMES = listOf("Keys", "keys", "Switch Keys", "Firmware", "firmware", "Emulation/keys")
    val LAUNCHER_ART_FOLDER_NAMES = listOf("ES-DE/downloaded_media", "RetroArch/thumbnails", "Daijisho", "media")

    fun buildExternalDocumentId(volumeId: String, relativePath: String): String {
        val cleanRel = relativePath.trim('/').replace('\\', '/')
        return "$volumeId:$cleanRel"
    }

    fun buildDirectFolderSafIntent(candidate: DetectedFolderCandidate?): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
            if (candidate != null) {
                val uri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, candidate.documentId)
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri)
            }
        }

    fun discover(context: Context): StorageDiscoverySnapshot = discoverFromDrives(drives(context))

    /** Picker hints only. Never enumerate files or look for BIOS, artwork or keys during Library startup. */
    fun gameHints(context: Context): List<DetectedFolderCandidate> =
        sortGameHintsForQuickScan(
            drives(context, mountedOnly = true).mapNotNull(::gameHint).distinctBy { it.volumeId.lowercase() },
        )

    /**
     * INV-ONB-13: Prioritize drives with a verified non-empty ROM folder so a populated microSD card
     * automatically beats an empty Internal Storage fallback on handhelds.
     */
    internal fun sortGameHintsForQuickScan(
        candidates: List<DetectedFolderCandidate>,
    ): List<DetectedFolderCandidate> = candidates.sortedWith(
        compareByDescending<DetectedFolderCandidate> { it.hasVerifiedFiles }
            .thenByDescending { it.isPrimaryDrive },
    )

    internal fun gameHint(drive: DetectedDrive): DetectedFolderCandidate? {
        if (!drive.volumeId.matches(Regex("[a-zA-Z0-9_-]+")) ||
            drive.isPrimary != drive.volumeId.equals("primary", ignoreCase = true)) return null
        val root = drive.rootDir ?: return null
        // INV-ONB-04: Prefer an existing non-empty game directory (so a populated ROMs folder beats an empty
        // Games folder), falling back to the first existing directory (Games before ROMs), then "Games".
        val candidates = listOf("Games", "games", "ROMs", "Roms", "roms", "Emulation/roms")
        val existing = candidates.mapNotNull { path ->
            val child = File(root, path)
            val valid = try { child.isDirectory && child.canonicalFile == File(root.canonicalFile, path) }
                catch (_: java.io.IOException) { false }
                catch (_: SecurityException) { false }
            if (valid) path to child else null
        }
        val nonEmpty = existing.firstOrNull { (_, dir) ->
            try { !dir.list().isNullOrEmpty() } catch (_: SecurityException) { false }
        }
        val hint = nonEmpty?.first ?: existing.firstOrNull()?.first ?: "Games"
        return DetectedFolderCandidate(
            drive.label, drive.volumeId, hint, drive.isPrimary, hasVerifiedFiles = nonEmpty != null,
        )
    }

    private fun drives(context: Context, mountedOnly: Boolean = false): List<DetectedDrive> {
        val sm = context.getSystemService(StorageManager::class.java)
            ?: return emptyList()
        val drives = ArrayList<DetectedDrive>()
        for (vol in sm.storageVolumes) {
            if (mountedOnly && vol.state != Environment.MEDIA_MOUNTED &&
                vol.state != Environment.MEDIA_MOUNTED_READ_ONLY) continue
            val dir = vol.directory ?: continue
            val isPrimary = vol.isPrimary
            val volumeId = if (isPrimary) "primary" else (vol.uuid ?: dir.name)
            val rawLabel = if (isPrimary) "Internal Storage" else (vol.getDescription(context) ?: "SD Card")
            val label = if (!isPrimary && rawLabel.equals("disk", ignoreCase = true)) "SD Card" else rawLabel
            drives += DetectedDrive(volumeId = volumeId, label = label, isPrimary = isPrimary, rootDir = dir)
        }
        return drives
    }

    internal fun discoverFromDrives(drives: List<DetectedDrive>): StorageDiscoverySnapshot {
        val roms = ArrayList<DetectedFolderCandidate>()
        val bios = ArrayList<DetectedFolderCandidate>()
        val keys = ArrayList<DetectedFolderCandidate>()
        val art = ArrayList<DetectedFolderCandidate>()
        for (drive in drives) {
            val root = drive.rootDir ?: continue
            findCandidates(drive, root, ROM_FOLDER_NAMES, roms)
            findCandidates(drive, root, BIOS_FOLDER_NAMES, bios)
            findCandidates(drive, root, KEYS_FOLDER_NAMES, keys)
            findCandidates(drive, root, LAUNCHER_ART_FOLDER_NAMES, art)
        }
        return StorageDiscoverySnapshot(
            drives = drives,
            romCandidates = roms,
            biosCandidates = bios,
            keysCandidates = keys,
            launcherArtCandidates = art,
        )
    }

    private fun findCandidates(
        drive: DetectedDrive,
        root: File,
        names: List<String>,
        out: MutableList<DetectedFolderCandidate>,
    ) {
        val seenLower = HashSet<String>()
        val canonRoot = try {
            root.canonicalFile
        } catch (_: Exception) {
            root
        }
        for (rel in names) {
            val f = File(root, rel)
            if (f.exists() && f.isDirectory) {
                val actualRel = try {
                    f.canonicalFile.relativeTo(canonRoot).path.replace('\\', '/')
                } catch (_: Exception) {
                    rel
                }
                val key = "${drive.volumeId}:${actualRel.lowercase()}"
                if (seenLower.add(key)) {
                    out += DetectedFolderCandidate(
                        driveLabel = drive.label,
                        volumeId = drive.volumeId,
                        relativePath = actualRel,
                        isPrimaryDrive = drive.isPrimary,
                    )
                }
            }
        }
    }
}
