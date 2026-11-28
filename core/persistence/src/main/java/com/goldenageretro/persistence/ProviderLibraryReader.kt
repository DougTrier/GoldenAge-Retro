/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import java.util.UUID

/** Stored provider catalog reader implementing bounded 48+1 page lookaheads and strict stamp checks. */
internal object ProviderLibraryReader {
    private const val PAGE_SIZE = ProviderStoreLimits.PAGE_SIZE
    private const val LOOKAHEAD = ProviderStoreLimits.PAGE_SIZE + 1

    suspend fun bindings(
        db: PooledConnection,
        meta: StoreMeta,
        instanceId: UUID,
        after: ProviderBindingCursor?
    ): ProviderBindingsRead {
        if (!GameProviderCommands.canonicalUuid(meta.generation)) throw IllegalStateException("Corrupt meta generation")
        val generation = UUID.fromString(meta.generation)
        if (meta.epoch <= 0L || meta.revision < 0L) throw IllegalStateException("Corrupt meta")
        val currentStamp = ProviderReadStamp(generation, meta.epoch, meta.revision)

        if (after != null && (after.stamp != currentStamp || after.instanceId != instanceId)) {
            return ProviderBindingsRead.Changed
        }

        if (after != null) {
            if (!GameProviderCommands.validText(after.afterGameItemId, ProviderStoreLimits.MAX_ITEM_POINTS, ProviderStoreLimits.MAX_ITEM_BYTES) || after.afterGameItemId.length > 1024) {
                throw IllegalStateException("Invalid cursor gameItemId bounds")
            }
        }

        val sql = if (after == null) {
            "SELECT " +
            "CASE WHEN (typeof(gameItemId)='text' AND length(CAST(gameItemId AS BLOB))>0 AND length(CAST(gameItemId AS BLOB))<=4096) THEN gameItemId ELSE NULL END " +
            "FROM game_provider_library_binding WHERE instanceId = ? ORDER BY gameItemId ASC LIMIT ?"
        } else {
            "SELECT " +
            "CASE WHEN (typeof(gameItemId)='text' AND length(CAST(gameItemId AS BLOB))>0 AND length(CAST(gameItemId AS BLOB))<=4096) THEN gameItemId ELSE NULL END " +
            "FROM game_provider_library_binding WHERE instanceId = ? AND gameItemId > ? ORDER BY gameItemId ASC LIMIT ?"
        }

        val rawViews = db.usePrepared(sql) { statement ->
            if (after == null) {
                statement.bindText(1, instanceId.toString())
                statement.bindLong(2, LOOKAHEAD.toLong())
            } else {
                statement.bindText(1, instanceId.toString())
                statement.bindText(2, after.afterGameItemId)
                statement.bindLong(3, LOOKAHEAD.toLong())
            }

            val result = ArrayList<String>()
            while (statement.step()) {
                if (statement.isNull(0)) throw IllegalStateException("Corrupt gameItemId bounds")
                val gameItemId = statement.getText(0)
                if (!GameProviderCommands.validText(gameItemId, ProviderStoreLimits.MAX_ITEM_POINTS, ProviderStoreLimits.MAX_ITEM_BYTES) || gameItemId.length > 1024) {
                    throw IllegalStateException("Corrupt gameItemId bounds")
                }
                result.add(gameItemId)
            }
            result
        }.map { gameItemId ->
            val binding = ProviderLibraryStored.binding(db, instanceId, gameItemId)
                ?: throw IllegalStateException("Binding vanished during read")
            if (binding.bindingRevision > meta.revision) throw IllegalStateException("Binding ahead of store")

            val gameId = UUID.fromString(binding.gameId)
            val birth = ProviderLibraryStored.birth(db, gameId)
                ?: throw IllegalStateException("Missing birth for binding")
            if (birth.birthRevision > meta.revision) throw IllegalStateException("Birth ahead of store")

            val currentLink = ProviderLibraryStored.canonicalLink(db, gameId)
            if (currentLink != null && currentLink > meta.revision) throw IllegalStateException("Link ahead of store")

            ProviderBindingView(
                instanceId,
                gameItemId,
                gameId,
                binding.bindingRevision,
                birth.firstSeenMillis,
                birth.birthRevision,
                currentLink
            )
        }

        val items: List<ProviderBindingView>
        val nextCursor: ProviderBindingCursor?
        if (rawViews.size > PAGE_SIZE) {
            items = rawViews.subList(0, PAGE_SIZE)
            nextCursor = ProviderBindingCursor(currentStamp, instanceId, items.last().gameItemId)
        } else {
            items = rawViews
            nextCursor = null
        }

        return ProviderBindingsRead.Ready(currentStamp, instanceId, items, nextCursor)
    }

    suspend fun binding(
        db: PooledConnection,
        meta: StoreMeta,
        instanceId: UUID,
        gameItemId: String
    ): ProviderBindingRead {
        if (!GameProviderCommands.canonicalUuid(meta.generation)) throw IllegalStateException("Corrupt meta generation")
        val generation = UUID.fromString(meta.generation)
        if (meta.epoch <= 0L || meta.revision < 0L) throw IllegalStateException("Corrupt meta")
        val currentStamp = ProviderReadStamp(generation, meta.epoch, meta.revision)

        if (!GameProviderCommands.validText(gameItemId, ProviderStoreLimits.MAX_ITEM_POINTS, ProviderStoreLimits.MAX_ITEM_BYTES) || gameItemId.length > 1024) {
            throw IllegalStateException("Invalid caller gameItemId bounds")
        }

        val binding = ProviderLibraryStored.binding(db, instanceId, gameItemId)
            ?: return ProviderBindingRead.Absent(currentStamp, instanceId, gameItemId)
        if (binding.bindingRevision > meta.revision) throw IllegalStateException("Binding ahead of store")

        val gameId = UUID.fromString(binding.gameId)
        val birth = ProviderLibraryStored.birth(db, gameId)
            ?: throw IllegalStateException("Missing birth for binding")
        if (birth.birthRevision > meta.revision) throw IllegalStateException("Birth ahead of store")

        val currentLink = ProviderLibraryStored.canonicalLink(db, gameId)
        if (currentLink != null && currentLink > meta.revision) throw IllegalStateException("Link ahead of store")

        return ProviderBindingRead.Ready(
            currentStamp,
            ProviderBindingView(
                instanceId,
                gameItemId,
                gameId,
                binding.bindingRevision,
                birth.firstSeenMillis,
                birth.birthRevision,
                currentLink
            )
        )
    }
}
