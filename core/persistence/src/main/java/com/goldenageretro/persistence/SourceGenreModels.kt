/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/** Current source preference and ordinary provider observation; no secret or network capability (434). */
data class SourceGenreState(val generation: UUID, val receiptEpoch: Long, val sourceEpoch: Long,
    val sourceRevision: Long, val providerRevision: Long, val enabled: Boolean,
    val everConfigured: Boolean, val canEnable: Boolean) {
    val authorized: Boolean get() = enabled && canEnable
}

/** Explicit preference CAS. Repeating an unchanged preference must not erase source observations. */
data class SourceGenreControl(val generation: UUID, val receiptEpoch: Long, val operationId: UUID,
    val sourceEpoch: Long, val providerRevision: Long, val enabled: Boolean, val atMillis: Long)

/** Freeze before fetching: canonical game/link, source epoch/provider row and prior observation revision. */
@ConsistentCopyVisibility
data class SourceGenreScope internal constructor(val generation: UUID, val receiptEpoch: Long, val sourceEpoch: Long,
    val providerRevision: Long, val gameId: UUID, val identityLinkRevision: Long, val expectedGenreRevision: Long)

/** Numeric provider observation, not title-derived classification; copied and revalidated before admission. */
data class SourceGenreRequest(val scope: SourceGenreScope, val operationId: UUID,
    val observation: ScreenScraperGenreMap.Observation, val atMillis: Long)

/** Ordinary transaction result only; a retained acknowledgment is never current fetch authority. */
sealed interface SourceGenreWrite {
    /** Exact shared operation revision, acknowledged after COMMIT or inspected from its historical receipt. */
    data class Durable(val revision: Long) : SourceGenreWrite
    /** No requested source mutation applied. Storage/recovery/cancellation errors propagate separately. */
    data class Refused(val reason: Reason) : SourceGenreWrite
    /** Stable domain refusals, separate from propagated storage failures. */
    enum class Reason {
        INVALID, WRONG_GENERATION, OUTCOME_EXPIRED, OPERATION_REUSED, SOURCE_CHANGED, PROVIDER_CHANGED,
        UNAUTHORIZED, IDENTITY_CHANGED, NOT_PUBLISHED, CONFLICT, ABSENT, UNMAPPED, CAPACITY, UNREADABLE
    }
}

/** Verified single-game source observation, or structural unreadability; absence is not an empty genre set. */
sealed interface SourceGenreRead {
    /** Coherent state plus a verified observation, or null when there is no currently usable source observation. */
    data class Ready(val state: SourceGenreState, val observation: GenreProvenance.SourceGenres?) : SourceGenreRead
    /** Malformed source metadata must not be presented as a verified empty set. */
    data object Unreadable : SourceGenreRead
}
