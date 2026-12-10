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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Opening reads the current collection; it never creates, restores or replays an edit. */
sealed interface CollectionEditorOpen {
    data class Opened(val editor: LibraryCollectionEditor) : CollectionEditorOpen
    data class Unavailable(val reason: CollectionEditorUnavailable) : CollectionEditorOpen
}

/** App-facing access to the process store's collection editors (baseline287; INV-89–96/332). */
object LibraryCollectionEditors {
    /** An inactive collection can be opened for an explicit restore; its other edits remain refused. */
    suspend fun open(context: Context, collectionId: UUID,
        editorId: UUID = UUID.randomUUID()): CollectionEditorOpen = guarded {
        opened(DurableStore.open(context.applicationContext, "goldenage-retro.db"), collectionId, editorId)
    }

    internal suspend fun forTesting(store: DurableStore, collectionId: UUID,
        editorId: UUID = UUID.randomUUID()): CollectionEditorOpen = guarded {
        opened(store, collectionId, editorId)
    }

    private suspend fun opened(store: DurableStore, id: UUID, editorId: UUID): CollectionEditorOpen {
        coroutineContext.ensureActive()
        val before = store.snapshot()
        val queue = store.collectionEdits()
        val read = queue.read(id)
        val after = store.snapshot()
        coroutineContext.ensureActive()
        if (before.generation != after.generation || before.epoch != after.epoch) {
            return unavailable(CollectionEditorUnavailable.CHANGED)
        }
        return when (read) {
            CollectionOneRead.NotFound -> unavailable(CollectionEditorUnavailable.NOT_FOUND)
            CollectionOneRead.Unknown -> unavailable(CollectionEditorUnavailable.UNREADABLE)
            is CollectionOneRead.Ready -> {
                val view = read.view
                if (view.collectionId != id || view.stamp.generation != after.generation ||
                    view.stamp.epoch != after.epoch) unavailable(CollectionEditorUnavailable.CHANGED)
                else CollectionEditorOpen.Opened(LibraryCollectionEditor(queue, view, editorId))
            }
        }
    }

    /** Fixed read failures remain unavailable; cancellation is never converted into a product result. */
    private suspend fun guarded(block: suspend () -> CollectionEditorOpen): CollectionEditorOpen = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: DatabaseRecoveryRequired) {
        unavailable(CollectionEditorUnavailable.RECOVERY_REQUIRED)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        unavailable(CollectionEditorUnavailable.CLOSED)
    } catch (_: Exception) {
        unavailable(CollectionEditorUnavailable.STORAGE)
    }

    private fun unavailable(reason: CollectionEditorUnavailable) = CollectionEditorOpen.Unavailable(reason)
}
