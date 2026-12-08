/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Intent
import com.goldenageretro.persistence.LaunchSource
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/**
 * Pure route-fingerprinting, RetroArch version parsing, and storage-change reason classification
 * extracted from [GameLauncher] for direct JVM verification.
 */
internal fun validCorePath(route: EmulatorRoute, path: String): Boolean {
    val handoff = route.handoff as? Handoff.RetroArchCore ?: return false
    if (path.length !in 1..512) return false
    return EmulatorRoutes.isRetroArchCorePath(path, route.packageName, handoff.core)
}

/**
 * Computes the deterministic SHA-256 fingerprint binding an installed emulator [identity], [route],
 * verified RetroArch [core], and optional native [mappingDigest]. Returns null if field bounds fail
 * or a RetroArch route lacks a verified core path.
 */
internal fun computeRouteFingerprint(
    route: EmulatorRoute,
    identity: String,
    core: CorePresence.Verified?,
    mappingDigest: String? = null,
): String? {
    val fields = listOf(
        "GoldenageRetro/launch-installation/v1",
        identity,
        route.id,
        route.packageName,
        route.activity,
    ) + route.systems.sorted() + when (val handoff = route.handoff) {
        // "bare" is appended only for a bare-path route, so every other route's fingerprint is unchanged. A fresh task
        // (INV-738) is left out: it changes how Android starts the emulator, not which app or file gets the game, so a
        // player's remembered Azahar choice still holds.
        is Handoff.ViewData -> listOf("view", handoff.mimeType, handoff.path.toString()) +
            (if (handoff.bare) listOf("bare") else emptyList()) +
            (if (handoff.action != Intent.ACTION_VIEW) listOf("file-action", handoff.action) else emptyList()) +
            (if (handoff.clipData) listOf("read-attachment") else emptyList()) +
            (if (handoff.titleDirectory) listOf("wii-u-title-directory") else emptyList()) +
            (if (handoff.namedDocument) listOf("named-document/v1") else emptyList()) +
            (handoff.requiredExtension?.let { listOf("native-package-extension/v1", it) } ?: emptyList()) +
            (handoff.systemExtra?.let { listOf("system-extra/v1", it) } ?: emptyList())
        // "clear-task" is appended only for a route that clears its task, so every earlier route's is unchanged.
        is Handoff.ExtraLink -> listOf(
            "extra", handoff.action, handoff.extra, handoff.category ?: "", handoff.path.toString(),
        ) + handoff.booleans.toSortedMap().flatMap { listOf(it.key, it.value.toString()) } +
            (if (handoff.clearTask) listOf("clear-task") else emptyList()) +
            (if (handoff.integers.isEmpty()) emptyList() else listOf("integer-extras") +
                handoff.integers.toSortedMap().flatMap { listOf(it.key, it.value.toString()) }) +
            (if (handoff.ps3Directory) listOf("ps3-title-directory") else emptyList()) +
            (handoff.systemExtra?.let { listOf("system-extra/v1", it) } ?: emptyList())
        is Handoff.StoreId -> listOf(
            "store", handoff.action, handoff.idExtra, handoff.asInt.toString(), handoff.sourceExtra ?: "",
        ) + handoff.sources.toSortedMap().flatMap { listOf(it.key, it.value) } +
            handoff.alsoIn + handoff.booleans.toSortedMap().flatMap { listOf(it.key, it.value.toString()) }
        is Handoff.TitleId -> listOf("title", handoff.extra)
        Handoff.ScummVmTarget -> listOf("scummvm-target-file/v1")
        Handoff.PandaLibraryTarget -> listOf("panda-native-library/v1", mappingDigest ?: "unconfigured")
        Handoff.ConvertedJavaDirectory -> listOf("java-converted-directory/v1", mappingDigest ?: "unconfigured")
        is Handoff.RetroArchCore -> listOf(
            "retroarch/core-presence/v2", handoff.core, core?.path ?: return null, core.sha256,
        )
    }
    if (fields.size > 128 || fields.any { it.length > 512 }) return null
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { output ->
        output.writeInt(fields.size)
        fields.forEach { field ->
            val encoded = field.toByteArray(Charsets.UTF_8)
            output.writeInt(encoded.size)
            output.write(encoded)
        }
    }
    return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** Maps a [LaunchSource] observed after mid-preparation storage changes to a refusal [LaunchOutcome.Reason]. */
internal fun storageChangedReason(now: LaunchSource, isShare: Boolean): LaunchOutcome.Reason = when (now) {
    LaunchSource.NotInLibrary -> LaunchOutcome.Reason.NotInLibrary
    LaunchSource.FolderUnavailable -> LaunchOutcome.Reason.FolderUnavailable
    is LaunchSource.FolderAway ->
        if (isShare) LaunchOutcome.Reason.ShareAway else LaunchOutcome.Reason.FolderUnavailable
    LaunchSource.Incomplete -> LaunchOutcome.Reason.Incomplete
    LaunchSource.Unavailable, is LaunchSource.Ready -> LaunchOutcome.Reason.Unavailable
}

/** RetroArch's version name ("1.22.2_GIT"), read as major and minor to know how it takes a second game (INV-183). */
internal object RetroArchVersion {
    /** Longest version name read at all; anything longer is unknown and never repeated. */
    private const val MAX_LENGTH = 32

    /**
     * The whole name must be major.minor, an optional .patch and an optional "_GIT" (the documented 1.16.0_GIT and
     * 1.22.2_GIT forms), each part at most four ASCII digits. Any other suffix, a newline, or a longer part is unknown.
     */
    private val GRAMMAR = Regex("""([0-9]{1,4})\.([0-9]{1,4})(?:\.[0-9]{1,4})?(?:_GIT)?""")

    private val PLAY_NAME = Regex("""[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4} \(([0-9]{4}-[0-9]{2}-[0-9]{2})\)""")
    private val FIRST_REVIEWED_PLAY_DOCUMENT_BUILD = java.time.LocalDate.of(2026, 10, 30)

    /** The dated Play series includes upstream PR 18805. Keep stable and Git APKs on their existing route. */
    fun playDocumentLaunch(versionName: String): Boolean {
        if (versionName.length > MAX_LENGTH) return false
        val date = PLAY_NAME.matchEntire(versionName)?.groupValues?.get(1) ?: return false
        val built = try {
            java.time.LocalDate.parse(date)
        } catch (_: java.time.format.DateTimeParseException) {
            return false
        }
        return built >= FIRST_REVIEWED_PLAY_DOCUMENT_BUILD
    }

    /** True from 1.22, where a different game makes RetroArch close itself and wait to be sent the game again. */
    fun relaunches(versionName: String): Boolean {
        if (versionName.length > MAX_LENGTH) return false
        val match = GRAMMAR.matchEntire(versionName) ?: return false
        val major = match.groupValues[1].toIntOrNull() ?: return false
        val minor = match.groupValues[2].toIntOrNull() ?: return false
        return major > 1 || (major == 1 && minor >= 22)
    }
}
