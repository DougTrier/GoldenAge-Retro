/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** One file awaiting a decision, labelled by its provider file name (not an identified title). */
internal data class NeedsReviewFile(val gameId: String, val documentId: String, val displayName: String?)

/**
 * Files that share one decision (WF-04). For unresolved groups [key] is the lower-case extension ("" when none) and
 * [likelySystems] are the shipped systems using it; for disputes and mismatches [key] is the platform in effect.
 */
internal data class NeedsReviewGroup(val rootId: String, val folderDocumentId: String?, val key: String,
    val files: List<NeedsReviewFile>, val likelySystems: List<String>)

/** Everything Needs review shows for one published snapshot. Reading it assigns nothing. */
internal data class NeedsReviewModel(val unresolved: List<NeedsReviewGroup>, val disputed: List<NeedsReviewGroup>,
    val mismatched: List<NeedsReviewGroup>) {
    val unresolvedCount: Int get() = unresolved.sumOf { it.files.size }
    val disputedCount: Int get() = disputed.sumOf { it.files.size }
    val mismatchCount: Int get() = mismatched.sumOf { it.files.size }
    /** "Nothing needs review" only when all three counts are exactly zero (WF-04 Empty). */
    val empty: Boolean get() = unresolvedCount == 0 && disputedCount == 0 && mismatchCount == 0
}

/**
 * Pure, deterministic grouping of one pinned snapshot's Library cards (IMPLEMENTATION-BASELINE-22, INV-166): the
 * same cards always give the same groups, order and counts. Ignored files and suppressed members never reach here.
 */
internal object NeedsReview {
    private val FILE_ORDER = compareBy<NeedsReviewFile>({ it.displayName ?: "" }, { it.gameId })
    private val GROUP_ORDER = compareBy<NeedsReviewGroup>({ it.rootId }, { it.folderDocumentId ?: "" }, { it.key })

    fun from(cards: List<LibraryPublishedCard>): NeedsReviewModel {
        val unresolved = ArrayList<LibraryPublishedCard>()
        val disputed = ArrayList<LibraryPublishedCard>()
        val mismatched = ArrayList<LibraryPublishedCard>()
        for (card in cards) {
            val entry = card.entry.base
            when {
                card.entry.disposition !in setOf("visible", "review") -> Unit
                entry.classification == "MappingDisputed" -> disputed += card
                entry.classification == "FolderMismatch" -> mismatched += card
                entry.platformId == null -> unresolved += card
            }
        }
        return NeedsReviewModel(
            group(unresolved, { extension(it) }) { PlatformRecognition.usersOf(it) },
            group(disputed, { requireNotNull(it.entry.base.platformId) }) { emptyList() },
            group(mismatched, { requireNotNull(it.entry.base.platformId) }) { emptyList() },
        )
    }

    private fun extension(card: LibraryPublishedCard): String =
        card.sourceDisplayName?.let(PlatformRecognition::extensionOf) ?: ""

    private fun group(cards: List<LibraryPublishedCard>, key: (LibraryPublishedCard) -> String,
        likely: (String) -> List<String>): List<NeedsReviewGroup> =
        cards.groupBy { Triple(it.entry.base.rootId, it.sourceParentDocumentId, key(it)) }.map { (k, members) ->
            NeedsReviewGroup(k.first, k.second, k.third,
                members.map { NeedsReviewFile(it.entry.base.gameId, it.entry.base.documentId, it.sourceDisplayName) }.sortedWith(FILE_ORDER),
                if (k.third.isEmpty()) emptyList() else likely(k.third))
        }.sortedWith(GROUP_ORDER)
}
