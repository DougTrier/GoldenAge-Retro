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

/** Zero revision means no stored pair; an absent tombstone retains its actual positive revision. */
data class CollectionMemberSnapshot(val stamp: CollectionReadStamp, val collectionId: UUID,
    val gameId: UUID, val identityLinkRevision: Long, val pairRevision: Long, val present: Boolean)

/** Why a game's membership of a collection cannot be read or edited. */
enum class CollectionMemberUnavailable {
    NOT_FOUND, INACTIVE, IDENTITY_CHANGED, CHANGED, UNREADABLE, CLOSED, RECOVERY_REQUIRED, STORAGE,
}

/** A game's membership of a collection as stored, or why it cannot be read. */
sealed interface CollectionMemberRead {
    data class Ready(val snapshot: CollectionMemberSnapshot) : CollectionMemberRead
    data class Refused(val reason: CollectionMemberUnavailable) : CollectionMemberRead
}

/** One editor, queue and exact canonical game/link own the entire automatic membership chain. */
data class CollectionMemberEditorIdentity(val generation: UUID, val epoch: Long, val collectionId: UUID,
    val gameId: UUID, val identityLinkRevision: Long, val editorId: UUID)

/** A completion may advance durable evidence but cannot overwrite a newer desired value. */
data class CollectionMemberEditorView(val identity: CollectionMemberEditorIdentity, val desired: Boolean,
    val durable: Boolean, val pairRevision: Long, val status: CollectionEditorStatus,
    val failure: CollectionEditorFailure?, val publication: Long)

/** Opening a membership editor: the editor, or why there is none. */
sealed interface CollectionMemberEditorOpen {
    data class Opened(val editor: LibraryCollectionMemberEditor) : CollectionMemberEditorOpen
    data class Unavailable(val reason: CollectionMemberUnavailable) : CollectionMemberEditorOpen
}
