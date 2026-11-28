/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.InputStream

/** Why one export discovery attempt produced no observation; never evidence that a game is absent. */
internal enum class SteamExportRefusal {
    ProfileMismatch,
    GrantMissing,
    SourceChanged,
    TooManyRows,
    TooManyCandidates,
    DuplicateDocument,
    UnexpectedParent,
    UnprovenDocument,
    MalformedMarker,
    OversizeMarker,
    StalledRead,
    OpenUnavailable,
    IoFailure,
    AccessDenied,
    ProviderFailure,
}

/** Aborts the whole attempt, including a provider listing through its sink; mapped to a typed outcome by the owner. */
internal class SteamExportRefused(val reason: SteamExportRefusal) : RuntimeException()

internal fun refuseSteamExportIf(condition: Boolean, reason: SteamExportRefusal) {
    if (condition) throw SteamExportRefused(reason)
}

/**
 * Bounded marker reads without Android types. The 17th byte only proves the payload exceeds the parser's 16-byte
 * bound; provider size metadata, available() and whole-stream reads are never trusted.
 */
internal object SteamMarkerPayload {
    const val BUFFER_BYTES = 17
    const val SUFFIX = ".steam"
    private const val MAX_NAME_LENGTH = 512

    /** Exact parser suffix; other names are foreign files that are never opened. */
    fun relevant(name: String?): Boolean = name != null && name.endsWith(SUFFIX)

    /** The parser's name rules, checked before any open so a hostile name never costs a provider read. */
    fun boundedName(name: String): Boolean = name.length <= MAX_NAME_LENGTH &&
        name.removeSuffix(SUFFIX).isNotBlank() && name.none { it == '/' || it == '\\' || it.isISOControl() }

    /**
     * Reads one complete payload into the caller's reusable [buffer]. [checkpoint] runs before every read and after
     * EOF; it throws to stop. Short positive reads accumulate; zero progress and impossible counts refuse.
     */
    fun read(stream: InputStream, buffer: ByteArray, checkpoint: () -> Unit): ByteArray {
        require(buffer.size == BUFFER_BYTES)
        var total = 0
        var count = 0
        while (count >= 0 && total < BUFFER_BYTES) {
            checkpoint()
            val remaining = BUFFER_BYTES - total
            count = stream.read(buffer, total, remaining)
            refuseSteamExportIf(count == 0 || count < -1, SteamExportRefusal.StalledRead)
            refuseSteamExportIf(count > remaining, SteamExportRefusal.ProviderFailure)
            if (count > 0) total += count
        }
        checkpoint()
        refuseSteamExportIf(total == BUFFER_BYTES, SteamExportRefusal.OversizeMarker)
        refuseSteamExportIf(total == 0, SteamExportRefusal.MalformedMarker)
        return buffer.copyOf(total)
    }
}
