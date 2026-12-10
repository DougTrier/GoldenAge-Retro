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
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

/** One strict transaction exposes the current pair, including retained absence, without a write or access grant. */
internal object LibraryCollectionMemberAccess {
    private val identityColumns = listOf(ObservedOutcomeRows.text("gameId", 36),
        ObservedOutcomeRows.text("kind", 64), ObservedOutcomeRows.text("canonicalGameId", 36, nullable = true),
        ObservedOutcomeRows.number("linkRevision"), ObservedOutcomeRows.number("tombstoned"))

    suspend fun read(store: DurableStore, collectionId: UUID, gameId: UUID,
        identityLinkRevision: Long): CollectionMemberRead {
        coroutineContext.ensureActive()
        if (identityLinkRevision <= 0) return refused(CollectionMemberUnavailable.IDENTITY_CHANGED)
        return try {
            val read = store.assetTransaction { meta ->
                val row = LibraryCollectionStored.current(this, collectionId)
                    ?: return@assetTransaction refused(CollectionMemberUnavailable.NOT_FOUND)
                if (!row.active) return@assetTransaction refused(CollectionMemberUnavailable.INACTIVE)
                val proof = checkNotNull(LibraryCollectionScopeQueries.read(this, meta,
                    LibraryCollectionSelector(collectionId)))
                val identity = ObservedOutcomeRows(this, coroutineContext).read("game_identity", identityColumns,
                    "gameId=?", listOf(gameId.toString()), 1).singleOrNull()
                    ?: return@assetTransaction refused(CollectionMemberUnavailable.IDENTITY_CHANGED)
                val canonical = identity.optionalText(2)
                if (identity.text(0) != gameId.toString() ||
                    canonical != null && !LibraryCollectionCommands.canonicalUuid(canonical) ||
                    identity.number(3) <= 0 || identity.number(4) !in 0..1) ObservedOutcomeRows.invalid()
                if (identity.text(1) != "local_library" || canonical != null || identity.number(4) != 0L ||
                    identity.number(3) != identityLinkRevision) {
                    return@assetTransaction refused(CollectionMemberUnavailable.IDENTITY_CHANGED)
                }
                val pair = LibraryCollectionStored.member(this, collectionId, gameId)
                if (pair != null && pair.identityLinkRevision != identityLinkRevision) {
                    return@assetTransaction refused(CollectionMemberUnavailable.IDENTITY_CHANGED)
                }
                CollectionMemberRead.Ready(CollectionMemberSnapshot(CollectionReadStamp(proof.generation,
                    proof.epoch, meta.revision, proof.collectionsRevision), collectionId, gameId,
                    identityLinkRevision, pair?.revision ?: 0L, pair?.present ?: false))
            }
            coroutineContext.ensureActive()
            read
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: DatabaseRecoveryRequired) {
            refused(CollectionMemberUnavailable.RECOVERY_REQUIRED)
        } catch (_: ObservedOutcomeInvalid) {
            refused(CollectionMemberUnavailable.UNREADABLE)
        } catch (_: LibraryCollectionScopeQueries.Invalid) {
            refused(CollectionMemberUnavailable.UNREADABLE)
        } catch (_: LibraryCollectionScopeQueries.Unavailable) {
            refused(CollectionMemberUnavailable.UNREADABLE)
        } catch (_: LibraryCollectionScopeQueries.Changed) {
            refused(CollectionMemberUnavailable.UNREADABLE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            refused(CollectionMemberUnavailable.CLOSED)
        } catch (_: Exception) {
            refused(CollectionMemberUnavailable.STORAGE)
        }
    }

    private fun refused(reason: CollectionMemberUnavailable) = CollectionMemberRead.Refused(reason)
}
