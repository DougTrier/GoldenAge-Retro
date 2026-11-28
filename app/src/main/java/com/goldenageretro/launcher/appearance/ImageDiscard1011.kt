/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import java.io.File

internal data class ImageDiscarded1011(val record: ImageJournalRecord1007,
    val archive: String) : ImagePublication1008

/** Explicit pending-only removal. Published, changed and ambiguous items remain untouched. */
internal class ImageDiscard1011(private val context: Context,
    private val store: ImagePublicStore1008 = ImageMediaStore1008(context),
    private val checkpoint1011: (String) -> Unit = {}) {
    private val journal = ImageJournal1007(context)
    private val files = ImageDiscardFiles1011(context, checkpoint1011)

    fun discard(expected: ImageJournalRecord1007): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        synchronized(ImageJournal1007.lock1007) {
            require(expected.phase != ImageJournalPhase1007.Completed)
            val intent = if (files.exists()) files.load(expected) else {
                require(journal.read() == ImageJournalLoaded1007(expected))
                val image = target1011(expected, expected.plan.image, expected.imageUri)
                val credits = target1011(expected, expected.plan.credits, expected.creditsUri)
                ImageDiscardIntent1011(expected, image, credits).also(files::prepare)
            }
            check1011(intent.image, expected.plan.image)
            check1011(intent.credits, expected.plan.credits)
            remove1011(intent.image, expected.plan.image)
            checkpoint1011("image-removed")
            remove1011(intent.credits, expected.plan.credits)
            checkpoint1011("credits-removed")
            require(intent.image == null || store.row(intent.image) == null)
            require(intent.credits == null || store.row(intent.credits) == null)
            ImageDiscarded1011(expected, files.archive(expected))
        }
    }

    fun preserveInterrupted(expectedToken: String): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        synchronized(ImageJournal1007.lock1007) {
            require(files.exists())
            if (ImageRecoverySlots1009(context.noBackupFilesDir).preserveNamespace(expectedToken))
                ImageRecoveryPreserved1009 else ImagePending1008(journal.read())
        }
    }

    private fun target1011(record: ImageJournalRecord1007, artifact: ImageJournalArtifact1007,
        bound: String?): String? {
        return if (bound != null) { check1011(bound, artifact); bound }
        else {
            if (record.phase != ImageJournalPhase1007.Confirmed) {
                val snapshot = File(context.noBackupFilesDir, "image-exports/snapshot-" + record.plan.snapshot)
                imageRecoveryDirectory1009(snapshot)
            }
            val frozen = ImageFrozen1008(context, record.plan)
            val found = store.find(artifact.name)
            if (!frozen.hasInsertionIntent(artifact)) {
                if (found.isNotEmpty()) imageFailure1008("Unidentified existing image preserved")
                null
            } else {
                val candidate = found.singleOrNull()
                    ?: imageFailure1008("Unresolved inserted image preserved")
                require(imageOwned1008(candidate, artifact, store.owner) && candidate.pending)
                check1011(candidate.uri, artifact)
                candidate.uri
            }
        }
    }

    private fun check1011(uri: String?, artifact: ImageJournalArtifact1007) {
        if (uri == null) return
        val row = store.row(uri) ?: return
        if (!imageOwned1008(row, artifact, store.owner) || !row.pending)
            imageFailure1008("Published or changed image preserved")
    }

    private fun remove1011(uri: String?, artifact: ImageJournalArtifact1007) {
        if (uri != null && !store.removePending1011(uri, artifact))
            imageFailure1008("Image removal incomplete; explicit retry required")
    }
}
