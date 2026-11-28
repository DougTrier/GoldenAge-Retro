/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Main-thread admission only. Callers own IO, exact job resources and finally-based release. */
internal class ImageOwner1013 {
    var view by mutableStateOf<ImageView1013>(ImageClosed1013)
        private set
    private var live = true

    fun open(input: ImageInput1006, inspectOnly: Boolean = false): ImageTicket1013? {
        if (!live || view !== ImageClosed1013) return null
        return ImageTicket1013(frozenImageInput1013(input), inspectOnly).also { view = ImageInspecting1013(it) }
    }

    fun inspected(ticket: ImageTicket1013, snapshot: ImageOwnerSnapshot1013): Boolean {
        if (!live || (view as? ImageInspecting1013)?.ticket !== ticket) return false
        val prepare = !ticket.inspectOnly && snapshot.read == ImageJournalMissing1007 &&
            snapshot.recovery?.fenced != true && !snapshot.discardFence
        view = if (prepare) ImagePreparing1013(ticket) else ImageStatus1013(ticket, snapshot)
        return prepare
    }

    fun prepared(ticket: ImageTicket1013, result: ImagePreparation1006): Boolean {
        if (!live || (view as? ImagePreparing1013)?.ticket !== ticket) return false
        return when (result) {
            is ImageRefused1006 -> { view = ImageRefusal1013(ticket, result.problem); true }
            is ImageReady1006 -> {
                val matches = imagePreparedMatches1013(ticket, result.prepared)
                view = if (matches) ImageReview1013(ticket, result.prepared)
                    else ImageRefusal1013(ticket, ImageProblem1006.InvalidImage)
                matches
            }
        }
    }

    fun mode(ready: ImageReview1013, mode: ImageMode1006): ImageModeChange1013? {
        if (!live || view !== ready || ready.prepared.output.mode == mode) return null
        val ticket = ImageTicket1013(ready.ticket.input.copy(mode = mode))
        view = ImagePreparing1013(ticket)
        return ImageModeChange1013(ticket, ready.prepared)
    }

    fun confirm(ready: ImageReview1013): ImageWork1013? {
        if (!live || view !== ready) return null
        val work = ImageWork1013(ImageTicket1013(ready.ticket.input), ImageOperation1013.Publish, ready.prepared)
        view = ImageWorking1013(work)
        return work
    }

    fun operate(status: ImageStatus1013, operation: ImageOperation1013,
        archive: ImageArchiveEntry1016? = null, namespaceSlot1026: ImageNamespaceSlot1025? = null,
        keptLocation1029: ImageKeptLocation1029? = null, keptChoice1029: ImageKeptChoice1029? = null): ImageWork1013? {
        val selected = imageOwnerSelection1026(status.snapshot, operation, archive, namespaceSlot1026,
            keptLocation1029, keptChoice1029)
        val eligible = status.snapshot.permits(operation) && selected
        if (!live || view !== status || !eligible) return null
        val work = ImageWork1013(ImageTicket1013(status.ticket.input), operation, snapshot = status.snapshot,
            archive = archive, namespaceSlot1026 = namespaceSlot1026,
            keptLocation1029 = keptLocation1029, keptChoice1029 = keptChoice1029)
        view = ImageWorking1013(work)
        return work
    }

    fun finished(work: ImageWork1013, result: ImagePublication1008, snapshot: ImageOwnerSnapshot1013): Boolean {
        if (!live || (view as? ImageWorking1013)?.work !== work) return false
        val outcome = if (result is ImageSaved1008 && !imageSavedMatches1013(work, result.record))
            ImageFailed1008 else result
        val shown = if (outcome is ImageSaved1008) ImageOwnerSnapshot1013(ImageJournalLoaded1007(outcome.record),
            archives = snapshot.archives, archiveDetails = snapshot.archiveDetails) else if (result is ImageSaved1008)
            ImageOwnerSnapshot1013(ImageJournalBlocked1007) else snapshot
        view = ImageStatus1013(work.ticket, shown, outcome)
        return true
    }

    /** Modal Back permits reopening; stale callbacks still cannot match the next occurrence. */
    fun dismiss(): ImagePrepared1006? {
        (view as? ImageWorking1013)?.work?.historyStop1022?.set(true)
        val released = (view as? ImageReview1013)?.prepared
        view = ImageClosed1013
        return released
    }

    /** Component disposal is final. Confirmed jobs retain their own work.prepared until finally. */
    fun close(): ImagePrepared1006? = dismiss().also { live = false }

    /** Hiding retires discovery only; a durable job still owns its completion and bounded readback. */
    fun stopHistoryRead1022() {
        val work = (view as? ImageWorking1013)?.work ?: return
        work.historyStop1022.set(true)
        if (ImageHistoryWindowOps1022.readOnly(work)) dismiss()
    }
}
