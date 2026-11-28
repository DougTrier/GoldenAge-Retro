/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Collections
import java.util.UUID

/** Stored source identity, never request permission or an automatically active provider. */
enum class ScrapeRunProvider(val wireId: Int) {
    FREE_ART(ScrapeRunWire.FREE_ART), SCREEN_SCRAPER(ScrapeRunWire.SCREEN_SCRAPER),
}

/** No persisted Running state or execution capability exists in this record family. */
enum class ScrapeRunState(val wireId: Int) {
    PAUSED(ScrapeRunWire.PAUSED), CANCELLED(ScrapeRunWire.CANCELLED),
    COMPLETE(ScrapeRunWire.COMPLETE), INTERRUPTED(ScrapeRunWire.INTERRUPTED),
}

/** Explicit bits remain stable if the presentation's media ordering changes. */
enum class ScrapeRunRole(val bit: Int) {
    PICTURE(ScrapeRunWire.PICTURE), BOX(ScrapeRunWire.BOX), PHYSICAL(ScrapeRunWire.PHYSICAL),
    SCREENSHOT(ScrapeRunWire.SCREENSHOT), FANART(ScrapeRunWire.FANART), LOGO(ScrapeRunWire.LOGO),
    VIDEO(ScrapeRunWire.VIDEO), MANUAL(ScrapeRunWire.MANUAL), BOX3D(ScrapeRunWire.BOX3D),
}

/** Original sealed scope; the writer must still bind it to its actual current store before any action. */
data class ScrapeRunIdentity(val jobId: UUID, val generation: UUID, val captureId: UUID,
    val snapshotId: UUID, val epoch: Long) {
    init { require(epoch > 0) }
}

/** A credential revision is a reference, never a password, account name or authorization to send a request. */
data class ScrapeRunOptions(val provider: ScrapeRunProvider, val roles: Int, val details: Boolean,
    val credentialRevision: Long, val credentialBinding: String? = null) {
    init {
        require(roles and KNOWN_ROLES.inv() == 0)
        require(roles != 0 || details)
        require(credentialBinding == null || BINDING.matches(credentialBinding))
        when (provider) {
            ScrapeRunProvider.FREE_ART -> {
                require(roles == FREE_ROLES)
                require(!details && credentialRevision == NO_CREDENTIAL && credentialBinding == null)
            }
            ScrapeRunProvider.SCREEN_SCRAPER -> require(credentialRevision >= 0)
        }
    }

    /** Legacy unbound observations remain inspectable but cannot identify a resumed account. */
    fun matchesCredential(revision: Long, fingerprint: String): Boolean =
        provider == ScrapeRunProvider.SCREEN_SCRAPER && credentialRevision == revision &&
            credentialBinding == fingerprint

    /** Stable role and legacy absence bounds; the fingerprint carries no credential bytes. */
    companion object {
        const val KNOWN_ROLES = 511
        const val FREE_ROLES = 10 // Existing Box and Screenshot fallback route.
        const val NO_CREDENTIAL = -1L
        private val BINDING = Regex("[0-9a-f]{64}")
    }
}

/** Immutable original target scope and choices for one inert durable job. */
data class ScrapeRunPlan(val identity: ScrapeRunIdentity, val total: Long, val options: ScrapeRunOptions) {
    init { require(total in 0..LibraryCaptureRows.MAX_TARGETS) }
}

/** Only acknowledged outcomes belong here; uncertain attempts remain separate. */
data class ScrapeRunCounts(val saved: Long, val notFound: Long, val skipped: Long, val failed: Long,
    val requests: Long) {
    val outcomes: List<Long> get() = listOf(saved, notFound, skipped, failed)
    val processed: Long get() = outcomes.fold(0L) { sum, value -> Math.addExact(sum, value) }
    init { require(outcomes.all { it >= 0 } && requests >= 0) }
}

/** An interrupted intent describes uncertainty; it cannot resume itself or prove a completed request. */
data class ScrapeRunPending(val gameId: UUID, val attemptId: UUID, val ordinal: Long)

/** Owned value boundary only: no writer, I/O, scheduling, live lease or provider call. */
class ScrapeRunRecord(val plan: ScrapeRunPlan, val revision: Long, val state: ScrapeRunState,
    val counts: ScrapeRunCounts, val claimed: Long, pending: List<ScrapeRunPending>) {
    val pending: List<ScrapeRunPending> = freeze(pending)

    init {
        require(revision > 0)
        require(counts.outcomes.all { it <= plan.total })
        require(claimed in 0..plan.total)
        require(counts.processed + this.pending.size == claimed)
        require(this.pending.all { it.ordinal in 0 until claimed })
        require(this.pending.map { it.gameId }.distinct().size == this.pending.size)
        require(this.pending.map { it.attemptId }.distinct().size == this.pending.size)
        require(this.pending.map { it.ordinal }.distinct().size == this.pending.size)
        if (state == ScrapeRunState.COMPLETE) {
            require(counts.processed == plan.total && this.pending.isEmpty())
        }
    }

    /** Bounded owned snapshots, independent of any live execution owner. */
    companion object {
        const val MAX_PENDING = 4

        private fun freeze(source: List<ScrapeRunPending>): List<ScrapeRunPending> {
            require(source.size <= MAX_PENDING)
            val owned = source.take(MAX_PENDING + 1)
            require(owned.size <= MAX_PENDING)
            return Collections.unmodifiableList(owned)
        }
    }
}

/** Named GSJ1/v1 wire assignments; changing presentation enum order must not change these bytes. */
private object ScrapeRunWire {
    const val FREE_ART = 1
    const val SCREEN_SCRAPER = 2
    const val PAUSED = 1
    const val CANCELLED = 2
    const val COMPLETE = 3
    const val INTERRUPTED = 4
    const val PICTURE = 1
    const val BOX = 2
    const val PHYSICAL = 4
    const val SCREENSHOT = 8
    const val FANART = 16
    const val LOGO = 32
    const val VIDEO = 64
    const val MANUAL = 128
    const val BOX3D = 256
}
