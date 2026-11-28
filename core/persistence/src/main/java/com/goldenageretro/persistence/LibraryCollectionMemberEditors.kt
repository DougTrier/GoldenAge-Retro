/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

/** Opening obtains a strict current pair; it never submits, re-adds or restores a membership operation. */
object LibraryCollectionMemberEditors {
    suspend fun open(context: Context, collectionId: UUID, gameId: UUID, identityLinkRevision: Long,
        editorId: UUID = UUID.randomUUID()): CollectionMemberEditorOpen = guarded {
        opened(DurableStore.open(context.applicationContext, "goldenage-retro.db"), collectionId, gameId,
            identityLinkRevision, editorId)
    }

    internal suspend fun forTesting(store: DurableStore, collectionId: UUID, gameId: UUID,
        identityLinkRevision: Long, editorId: UUID = UUID.randomUUID()): CollectionMemberEditorOpen = guarded {
        opened(store, collectionId, gameId, identityLinkRevision, editorId)
    }

    private suspend fun opened(store: DurableStore, collectionId: UUID, gameId: UUID,
        identityLinkRevision: Long, editorId: UUID): CollectionMemberEditorOpen {
        coroutineContext.ensureActive()
        val before = store.snapshot()
        val queue = store.collectionEdits()
        val read = LibraryCollectionMemberAccess.read(store, collectionId, gameId, identityLinkRevision)
        val after = store.snapshot()
        coroutineContext.ensureActive()
        if (before.generation != after.generation || before.epoch != after.epoch) {
            return unavailable(CollectionMemberUnavailable.CHANGED)
        }
        return when (read) {
            is CollectionMemberRead.Refused -> unavailable(read.reason)
            is CollectionMemberRead.Ready -> {
                val initial = read.snapshot
                if (initial.stamp.generation != after.generation || initial.stamp.epoch != after.epoch ||
                    initial.collectionId != collectionId || initial.gameId != gameId ||
                    initial.identityLinkRevision != identityLinkRevision) {
                    unavailable(CollectionMemberUnavailable.CHANGED)
                } else CollectionMemberEditorOpen.Opened(LibraryCollectionMemberEditor(queue, initial,
                    { LibraryCollectionMemberAccess.read(store, collectionId, gameId, identityLinkRevision) }, editorId))
            }
        }
    }

    private suspend fun guarded(block: suspend () -> CollectionMemberEditorOpen): CollectionMemberEditorOpen = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: DatabaseRecoveryRequired) {
        unavailable(CollectionMemberUnavailable.RECOVERY_REQUIRED)
    } catch (_: IllegalStateException) {
        unavailable(CollectionMemberUnavailable.CLOSED)
    } catch (_: Exception) {
        unavailable(CollectionMemberUnavailable.STORAGE)
    }

    private fun unavailable(reason: CollectionMemberUnavailable) = CollectionMemberEditorOpen.Unavailable(reason)
}
