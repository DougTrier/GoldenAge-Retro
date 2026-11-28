/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.security.MessageDigest
import java.util.UUID

/** Known bounded primitives only: UUIDs, numbers, a boolean and shipped numeric IDs; no free text enters a digest. */
internal object SourceGenreCommands {
    internal data class Import(val scope: SourceGenreScope, val operation: UUID, val atMillis: Long,
        val sourceIds: List<Int>, val genreIds: Set<String>, val digest: String)

    fun controlDigest(request: SourceGenreControl): String? {
        if (request.receiptEpoch <= 0 || request.sourceEpoch < 0 || request.providerRevision < 0 || request.atMillis < 0) {
            return null
        }
        return digest(listOf("source-genre-control1", request.generation, request.receiptEpoch, request.operationId,
            request.sourceEpoch, request.providerRevision, request.enabled, request.atMillis))
    }

    /** Existing pure admission makes bounded immutable copies and distinguishes absent/unmapped from complete empty. */
    fun freeze(request: SourceGenreRequest): Pair<Import?, SourceGenreWrite.Reason?> {
        val s = request.scope
        if (s.receiptEpoch <= 0 || s.sourceEpoch <= 0 || s.providerRevision < 0 || s.identityLinkRevision <= 0 ||
            s.expectedGenreRevision < 0 || s.expectedGenreRevision == Long.MAX_VALUE || request.atMillis < 0) {
            return null to SourceGenreWrite.Reason.INVALID
        }
        val stamp = ScreenScraperGenreAdmission.Stamp(s.gameId.toString(), s.sourceEpoch,
            s.expectedGenreRevision + 1, request.atMillis)
        val admitted = ScreenScraperGenreAdmission.admit(s.gameId.toString(), stamp, request.observation,
            GenreProvenance.SourceAuthorization(ScreenScraperGenreAdmission.SOURCE_ID, s.sourceEpoch))
        if (admitted !is ScreenScraperGenreAdmission.Admission.Accepted) {
            val reason = when (admitted) {
                is ScreenScraperGenreAdmission.Admission.Ignored -> SourceGenreWrite.Reason.ABSENT
                is ScreenScraperGenreAdmission.Admission.Unavailable -> if (
                    admitted.refusal == ScreenScraperGenreAdmission.Refusal.Unmapped) SourceGenreWrite.Reason.UNMAPPED
                    else SourceGenreWrite.Reason.INVALID
            }
            return null to reason
        }
        val ids = admitted.sourceIds.toList()
        val hash = digest(listOf("source-genre-import1", s.generation, s.receiptEpoch, request.operationId,
            s.sourceEpoch, s.providerRevision, s.gameId, s.identityLinkRevision, s.expectedGenreRevision,
            GenreWords.VERSION, ScreenScraperGenreMap.VERSION, request.atMillis, ids.size) + ids)
        return Import(s, request.operationId, request.atMillis, ids, admitted.source.genreIds.toSet(), hash) to null
    }

    private fun digest(parts: List<Any>): String = MessageDigest.getInstance("SHA-256")
        .digest(parts.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
