/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

internal data class ImageJournalArtifact1007(val name: String, val mime: String, val bytes: Long, val sha256: String)
internal data class ImageJournalPlan1007(val id: String, val snapshot: String, val element: String,
    val sourceHash: String, val mode: ImageMode1006, val image: ImageJournalArtifact1007,
    val credits: ImageJournalArtifact1007, val creditBase64: String)
internal enum class ImageJournalPhase1007 {
    Confirmed, Staged, ImageInserted, CreditsInserted, CreditsPublished, Completed
}
internal data class ImageJournalRecord1007(val plan: ImageJournalPlan1007,
    val phase: ImageJournalPhase1007 = ImageJournalPhase1007.Confirmed,
    val imageUri: String? = null, val creditsUri: String? = null)

internal sealed interface ImageJournalRead1007
internal data object ImageJournalMissing1007 : ImageJournalRead1007
internal data object ImageJournalBlocked1007 : ImageJournalRead1007
internal data class ImageJournalLoaded1007(val record: ImageJournalRecord1007) : ImageJournalRead1007

/** A syntactically valid next receipt still needs independent provider evidence from its publisher. */
internal fun imageJournalAdvance1007(old: ImageJournalRecord1007, next: ImageJournalRecord1007): Boolean {
    val frozen = old.plan == next.plan && (old.imageUri == null || old.imageUri == next.imageUri) &&
        (old.creditsUri == null || old.creditsUri == next.creditsUri)
    return frozen && (old == next || next.phase.ordinal == old.phase.ordinal + 1)
}

internal const val IMAGE_JOURNAL_BYTES1007 = 32 * 1024
