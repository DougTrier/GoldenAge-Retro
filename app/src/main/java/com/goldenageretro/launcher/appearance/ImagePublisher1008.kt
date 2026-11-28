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
import android.system.ErrnoException
import com.goldenageretro.peer.relay.JsonException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface ImagePublication1008
internal data object ImageBusy1008 : ImagePublication1008
internal data object ImageFailed1008 : ImagePublication1008
internal data class ImageSaved1008(val record: ImageJournalRecord1007) : ImagePublication1008
internal data class ImagePending1008(val observed: ImageJournalRead1007) : ImagePublication1008

/** Explicit calls only, on the appearance IO lane. Confirmation is never queued or inferred from a receipt. */
internal class ImagePublisher1008(private val context: Context,
    private val store: ImagePublicStore1008 = ImageMediaStore1008(context)) {
    private val journal = ImageJournal1007(context)
    fun inspect(): ImageJournalRead1007 = journal.read()

    fun confirm(prepared: ImagePrepared1006): ImagePublication1008 = lane1008 {
        val record = imageRecord1008(prepared)
        if (!journal.create(record)) imageFailure1008("Image confirmation not durable")
        run1008(record, prepared, recover = false)
    }

    fun continueConfirmed(expected: ImageJournalRecord1007): ImagePublication1008 = lane1008 {
        if (journal.read() != ImageJournalLoaded1007(expected)) imageFailure1008("Image operation changed")
        run1008(expected, null, recover = true)
    }

    private fun run1008(initial: ImageJournalRecord1007, prepared: ImagePrepared1006?,
        recover: Boolean): ImageSaved1008 {
        var current = initial
        val files = ImageFrozen1008(context, current.plan)
        if (current.phase == ImageJournalPhase1007.Confirmed) {
            files.promote(prepared)
            current = advance1008(current, current.copy(phase = ImageJournalPhase1007.Staged))
        }
        if (current.phase == ImageJournalPhase1007.Staged) {
            val uri = insert1008(current.plan.image, recover, files)
            current = advance1008(current, current.copy(phase = ImageJournalPhase1007.ImageInserted, imageUri = uri))
        }
        if (current.phase == ImageJournalPhase1007.ImageInserted) {
            payload1008(checkNotNull(current.imageUri), current.plan.image) { files.promote(); files.image() }
            val uri = insert1008(current.plan.credits, recover, files)
            current = advance1008(current,
                current.copy(phase = ImageJournalPhase1007.CreditsInserted, creditsUri = uri))
        }
        if (current.phase == ImageJournalPhase1007.CreditsInserted) {
            payload1008(checkNotNull(current.imageUri), current.plan.image) { files.promote(); files.image() }
            payload1008(checkNotNull(current.creditsUri), current.plan.credits) { files.promote(); files.credits() }
            if (!store.publish(checkNotNull(current.creditsUri), current.plan.credits))
                imageFailure1008("Image credits not published")
            published1008(checkNotNull(current.creditsUri), current.plan.credits)
            current = advance1008(current, current.copy(phase = ImageJournalPhase1007.CreditsPublished))
        }
        if (current.phase == ImageJournalPhase1007.CreditsPublished) {
            published1008(checkNotNull(current.creditsUri), current.plan.credits)
            payload1008(checkNotNull(current.imageUri), current.plan.image) { files.promote(); files.image() }
            if (!store.publish(checkNotNull(current.imageUri), current.plan.image))
                imageFailure1008("Image not published")
            published1008(checkNotNull(current.imageUri), current.plan.image)
            current = advance1008(current, current.copy(phase = ImageJournalPhase1007.Completed))
        }
        published1008(checkNotNull(current.imageUri), current.plan.image)
        published1008(checkNotNull(current.creditsUri), current.plan.credits)
        if (journal.read() != ImageJournalLoaded1007(current)) imageFailure1008("Image receipt changed")
        return ImageSaved1008(current)
    }

    private fun insert1008(artifact: ImageJournalArtifact1007, recover: Boolean, files: ImageFrozen1008): String {
        val found = store.find(artifact.name)
        val uri = if (found.isEmpty()) {
                if (files.hasInsertionIntent(artifact)) imageFailure1008("Uncertain previous insert; preserved")
                files.recordInsertionIntent(artifact)
                store.insert(artifact) ?: imageFailure1008("Image destination unavailable")
            }
            else {
                val row = found.singleOrNull()
                if (!recover || !files.hasInsertionIntent(artifact))
                    imageFailure1008("Image insertion authority missing")
                if (!imageOwned1008(row, artifact, store.owner) || row?.pending != true)
                    imageFailure1008("Image name conflict preserved")
                files.recordInsertionIntent(artifact)
                row.uri
            }
        if (!imageItem1008(uri)) imageFailure1008("Invalid image item")
        val row = store.row(uri)
        if (!imageOwned1008(row, artifact, store.owner) || row?.pending != true)
            imageFailure1008("Image destination changed")
        return uri
    }

    private fun payload1008(uri: String, artifact: ImageJournalArtifact1007, blob: () -> ImageBlob1006) {
        val row = store.row(uri)
        if (!imageOwned1008(row, artifact, store.owner)) imageFailure1008("Image destination changed")
        if (!store.verified(uri, artifact)) {
            if (row?.pending != true) imageFailure1008("Published image changed; preserved")
            store.write(uri, artifact, blob())
        }
        if (!imageOwned1008(store.row(uri), artifact, store.owner) || !store.verified(uri, artifact))
            imageFailure1008("Image bytes not verified")
    }

    private fun published1008(uri: String, artifact: ImageJournalArtifact1007) {
        val row = store.row(uri)
        if (!imageOwned1008(row, artifact, store.owner) || row?.pending != false || !store.verified(uri, artifact))
            imageFailure1008("Published image not verified")
    }

    private fun advance1008(old: ImageJournalRecord1007, next: ImageJournalRecord1007): ImageJournalRecord1007 {
        if (!journal.advance(old, next)) imageFailure1008("Image progress not durable")
        return next
    }

    private fun lane1008(action: () -> ImagePublication1008): ImagePublication1008 =
        ImagePublicationLane1008.run(journal, action)
}

/** Publication and explicit maintenance share one nonqueued process lane. */
internal object ImagePublicationLane1008 {
    private val lock1008 = AtomicBoolean()
    fun run(journal: ImageJournal1007, action: () -> ImagePublication1008): ImagePublication1008 {
        if (!lock1008.compareAndSet(false, true)) return ImageBusy1008
        try {
            return try { action() }
                catch (_: IOException) { failed1008(journal) }
                catch (_: ErrnoException) { failed1008(journal) }
                catch (_: SecurityException) { failed1008(journal) }
                catch (_: IllegalArgumentException) { failed1008(journal) }
                catch (_: JsonException) { failed1008(journal) }
        } finally { lock1008.set(false) }
    }

    private fun failed1008(journal: ImageJournal1007): ImagePublication1008 = when (val observed = journal.read()) {
        ImageJournalMissing1007 -> ImageFailed1008
        else -> ImagePending1008(observed)
    }

}
