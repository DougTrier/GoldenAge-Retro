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

/** Explicit single-field collection intent. Optional fields must exactly match [action] before admission. */
data class CollectionCommand(val generation: UUID, val epoch: Long, val operationId: UUID,
    val collectionId: UUID, val action: CollectionAction, val expectedRevision: Long,
    val committedAtMillis: Long, val name: String? = null, val position: Long? = null,
    val active: Boolean? = null, val gameId: UUID? = null, val identityLinkRevision: Long? = null,
    val present: Boolean? = null)

/** Which collection change a command asks for. */
enum class CollectionAction { CREATE, NAME, ORDER, ACTIVE, MEMBER }
/** What a collection command left: the change applied, or kept as a draft. */
enum class CollectionOutcome { APPLIED, DRAFT_RETAINED }

/** Immutable validated request; the digest binds raw draft input as well as the exact field revision. */
internal class FrozenCollectionCommand(val request: CollectionCommand, val digest: String, val validName: String?)

/** A typed receipt is the original committed outcome, not a projection of a later current collection. */
sealed interface CollectionWrite {
    data class Durable(val operationId: UUID, val revision: Long, val outcome: CollectionOutcome) : CollectionWrite
    data class Conflict(val actualRevision: Long) : CollectionWrite
    data object InvalidCommand : CollectionWrite
    data object OperationIdReused : CollectionWrite
    data object WrongGeneration : CollectionWrite
    data object OutcomeExpired : CollectionWrite
    data object Capacity : CollectionWrite
    data object RevisionExhausted : CollectionWrite
    data object Changed : CollectionWrite
    data object IdentityChanged : CollectionWrite
    data object NotPublished : CollectionWrite
    data object NotFound : CollectionWrite
    data object Inactive : CollectionWrite
}

/** Read-only snapshot identity; neither a cursor nor a stamp grants a write or a launch. */
data class CollectionReadStamp(val generation: UUID, val epoch: Long, val storeRevision: Long,
    val collectionsRevision: Long)

/** Name and its retained unfinished draft are distinct from the durable collection identity and members. */
data class LibraryCollectionView(val stamp: CollectionReadStamp, val collectionId: UUID, val name: String,
    val draftName: String, val nameRevision: Long, val draftRevision: Long, val revision: Long,
    val position: Long, val orderRevision: Long, val active: Boolean, val activeRevision: Long,
    val createdAtMillis: Long, val memberCount: Long)

/** Where the next page of collections starts, at one read stamp. */
data class CollectionListCursor(val stamp: CollectionReadStamp, val includeInactive: Boolean,
    val afterPosition: Long, val afterCollectionId: UUID)

/** Where the next page of a collection's games starts, at one read stamp. */
data class CollectionMemberCursor(val stamp: CollectionReadStamp, val collectionId: UUID, val afterGameId: UUID)

/** Current identity evidence is independent of retained membership and never establishes launchability. */
enum class CollectionMemberIdentity { STABLE, MISSING, RELINKED, TOMBSTONED, UNSUPPORTED }

/** One game in a collection, and what the store knows of its identity now. */
data class LibraryCollectionMember(val gameId: UUID, val identityLinkRevision: Long, val revision: Long,
    val identity: CollectionMemberIdentity)

/** One page of collections, or why it could not be read. */
sealed interface CollectionListRead {
    class Ready(val stamp: CollectionReadStamp, items: List<LibraryCollectionView>,
        val next: CollectionListCursor?) : CollectionListRead {
        val items: List<LibraryCollectionView> = Collections.unmodifiableList(ArrayList(items))
        init { require(items.size <= 48) }
    }
    data object Changed : CollectionListRead
    data object Unknown : CollectionListRead
}

/** One collection, or why it could not be read. */
sealed interface CollectionOneRead {
    data class Ready(val view: LibraryCollectionView) : CollectionOneRead
    data object NotFound : CollectionOneRead
    data object Unknown : CollectionOneRead
}

/** One page of a collection's games, or why it could not be read. */
sealed interface CollectionMembersRead {
    class Ready(val stamp: CollectionReadStamp, val collectionId: UUID, val memberCount: Long,
        items: List<LibraryCollectionMember>, val next: CollectionMemberCursor?) : CollectionMembersRead {
        val items: List<LibraryCollectionMember> = Collections.unmodifiableList(ArrayList(items))
        init { require(items.size <= 48 && memberCount >= items.size) }
    }
    data object Changed : CollectionMembersRead
    data object Unknown : CollectionMembersRead
}
