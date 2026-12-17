/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.content.Context
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionEditorEdit
import com.goldenageretro.persistence.CollectionEditorOpen
import com.goldenageretro.persistence.CollectionEditorStatus
import com.goldenageretro.persistence.CollectionMemberEditorOpen
import com.goldenageretro.persistence.CollectionOutcome
import com.goldenageretro.persistence.CollectionWrite
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollectionEditors
import com.goldenageretro.persistence.LibraryCollectionMemberEditors
import com.goldenageretro.persistence.LibraryGamePreview
import java.util.UUID
import kotlinx.coroutines.flow.first

/** A queued collection command is never an applied restore result; keep the store's exact acknowledgment. */
internal object BackupCollectionWrites {
    /** One create's result: made, refused because the device keeps the most collections it can, or anything else. */
    enum class Created { YES, FULL, NO }

    /**
     * Refusals/uncertainty are [Created.NO]; only this CREATE's durable APPLIED receipt is [Created.YES]. The store's
     * capacity refusal is [Created.FULL] (INV-614), so a restore can say why, not report it as a failure.
     */
    suspend fun create(context: Context, name: String, position: Long, id: UUID): Created {
        val admission = LibraryCollectionCreate.submit(context, name, position, id)
        if (admission !is CollectionCreateAdmission.Accepted) return Created.NO
        val outcome = admission.handle.await()
        val write = (outcome as? CollectionCreateOutcome.Written)?.write
        if (write == CollectionWrite.Capacity) return Created.FULL
        return if (write is CollectionWrite.Durable && write.outcome == CollectionOutcome.APPLIED &&
            write.operationId == admission.handle.request.operationId &&
            write.revision > admission.handle.request.expectedRevision) Created.YES else Created.NO
    }

    /** Reactivates a soft-deleted collection UUID during an explicit user-confirmed restore (INV-FA-05). */
    suspend fun reactivate(context: Context, id: UUID): Boolean {
        val opened = LibraryCollectionEditors.open(context, id) as? CollectionEditorOpen.Opened ?: return false
        val editor = opened.editor
        return try {
            if (editor.setActive(true) != CollectionEditorEdit.Accepted) false
            else {
                val settled = editor.state.first { it.active.status != CollectionEditorStatus.PENDING }
                settled.active.status == CollectionEditorStatus.KEPT
            }
        } finally { editor.close() }
    }

    /** Wait for the admitted member's terminal state; detaching this editor never cancels store-owned work. */
    suspend fun member(context: Context, id: UUID, game: LibraryGamePreview): Boolean {
        val opened = LibraryCollectionMemberEditors.open(context, id, game.gameId, game.identityLinkRevision)
        if (opened !is CollectionMemberEditorOpen.Opened) return false
        val editor = opened.editor
        return try {
            if (editor.setPresent(true) != CollectionEditorEdit.Accepted) false
            else {
                val finished = editor.state.first { it.status != CollectionEditorStatus.PENDING }
                finished.status == CollectionEditorStatus.KEPT && finished.durable && finished.pairRevision > 0
            }
        } finally { editor.close() }
    }
}
