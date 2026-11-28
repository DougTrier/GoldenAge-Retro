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

/** Fixed editor authority, independent of a displayed title, collection position or a screen's coroutine. */
data class CollectionEditorIdentity(val generation: UUID, val epoch: Long,
    val collectionId: UUID, val editorId: UUID)

/** Whether a collection field's shown value is saved, waiting for the store, or not saved. */
enum class CollectionEditorStatus { KEPT, PENDING, FAILED }
/** Why a collection field's shown value is not saved. */
enum class CollectionEditorFailure {
    UNKNOWN, CONFLICT, BUSY, CLOSED, DEPENDENCY, INVALID, INACTIVE, WRONG_GENERATION,
    EXPIRED, OPERATION_REUSED, NOT_FOUND, REVISION_EXHAUSTED, CAPACITY, INVALID_ACKNOWLEDGMENT,
}
/** Why a collection editor could not be opened. */
enum class CollectionEditorUnavailable { UNREADABLE, CHANGED, NOT_FOUND, CLOSED, RECOVERY_REQUIRED, STORAGE }

/** Text remains a recoverable draft even when it is not a valid durable collection name. */
data class CollectionNameView(val desired: String, val durableDraft: String, val durableName: String,
    val draftRevision: Long, val nameRevision: Long, val status: CollectionEditorStatus,
    val failure: CollectionEditorFailure?)
/** The collection's place in the list: the shown and durable positions and whether the shown one is saved. */
data class CollectionPositionView(val desired: Long, val durable: Long, val revision: Long,
    val status: CollectionEditorStatus, val failure: CollectionEditorFailure?)
/** Whether the collection is shown in the Library: the shown and durable values and whether the shown one is saved. */
data class CollectionActiveView(val desired: Boolean, val durable: Boolean, val revision: Long,
    val status: CollectionEditorStatus, val failure: CollectionEditorFailure?)

/** Each field acknowledges its own receipt; unrelated field completions cannot replace the latest intent. */
data class CollectionEditorView(val identity: CollectionEditorIdentity, val name: CollectionNameView,
    val position: CollectionPositionView, val active: CollectionActiveView, val publication: Long)

/** Whether a collection editor took an edit; Accepted is not yet saved. */
sealed interface CollectionEditorEdit {
    data object Accepted : CollectionEditorEdit
    data class Refused(val reason: CollectionEditorFailure) : CollectionEditorEdit
}
