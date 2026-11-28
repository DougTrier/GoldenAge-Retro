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
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import com.goldenageretro.persistence.providers.GameProviderTarget
import java.util.UUID

/** Read-only keyset pages in the facade's one pinned transaction; retained rows confer no launch authority. */
internal object GameProviderReader {
    /** Addressed configuration avoids enumerating every provider before each native import. */
    suspend fun instance(db: PooledConnection, meta: StoreMeta, instanceId: UUID): ProviderInstanceRead {
        val current = stamp(meta)
        val row = GameProviderStored.instance(db, instanceId)
            ?: return ProviderInstanceRead.Absent(current, instanceId)
        check(row.configurationRevision <= meta.revision) { "Instance is ahead of read stamp" }
        return ProviderInstanceRead.Ready(current, ProviderInstanceView(instance(row), row.configurationRevision))
    }

    suspend fun instances(db: PooledConnection, meta: StoreMeta,
        after: ProviderInstanceCursor?): ProviderInstancesRead {
        val stamp = stamp(meta)
        if (after != null && after.stamp != stamp) return ProviderInstancesRead.Changed
        val ids = ids(db, "game_provider_instance", "instanceId", null, after?.afterInstanceId)
        val rows = ids.map { id ->
            val row = checkNotNull(GameProviderStored.instance(db, id)) { "Instance vanished in pinned read" }
            check(row.configurationRevision <= meta.revision) { "Instance is ahead of read stamp" }
            ProviderInstanceView(instance(row), row.configurationRevision)
        }
        val items = rows.take(ProviderStoreLimits.PAGE_SIZE)
        val next = if (rows.size > items.size) ProviderInstanceCursor(stamp, items.last().instance.instanceId) else null
        return ProviderInstancesRead.Ready(stamp, items, next)
    }

    suspend fun targets(db: PooledConnection, meta: StoreMeta, gameId: UUID,
        after: ProviderTargetCursor?): ProviderTargetsRead {
        val stamp = stamp(meta)
        if (after != null && (after.stamp != stamp || after.gameId != gameId)) return ProviderTargetsRead.Changed
        val link = GameProviderStored.canonicalLink(db, gameId)
        val ids = ids(db, "game_provider_target", "targetId", gameId, after?.afterTargetId)
        val rows = ids.map { id ->
            val row = checkNotNull(GameProviderStored.target(db, id)) { "Target vanished in pinned read" }
            check(row.gameId == gameId.toString() && row.observationRevision <= meta.revision &&
                row.configurationRevision <= meta.revision) { "Target ownership/revision changed" }
            val source = checkNotNull(GameProviderStored.instance(db, UUID.fromString(row.instanceId))) { "Source missing" }
            val locator = checkNotNull(GameProviderLocatorCodec.decode(row.locator)) { "Stored locator unreadable" }
            ProviderTargetView(GameProviderTarget(id, gameId, instance(source), row.itemId, locator),
                row.observedLabel, row.configurationRevision, row.observationRevision)
        }
        val items = rows.take(ProviderStoreLimits.PAGE_SIZE)
        val next = if (rows.size > items.size) ProviderTargetCursor(stamp, gameId, items.last().target.targetId) else null
        return ProviderTargetsRead.Ready(stamp, gameId, link, items, next)
    }

    suspend fun preference(db: PooledConnection, meta: StoreMeta, gameId: UUID): ProviderPreferenceRead {
        val stamp = stamp(meta)
        val link = GameProviderStored.canonicalLink(db, gameId)
        val row = GameProviderStored.preference(db, gameId) ?: return ProviderPreferenceRead.Absent(stamp, gameId, link)
        check(row.choiceRevision <= meta.revision && row.identityLinkRevision <= meta.revision) {
            "Preferred choice is ahead of read stamp"
        }
        val targetId = row.targetId?.let(UUID::fromString)
        if (targetId != null) {
            val target = checkNotNull(GameProviderStored.target(db, targetId)) { "Preferred target missing" }
            check(target.gameId == gameId.toString()) { "Preferred target belongs to another game" }
        }
        return ProviderPreferenceRead.Ready(ProviderPreferenceView(stamp, gameId, targetId,
            row.identityLinkRevision, link, row.choiceRevision))
    }

    private fun stamp(meta: StoreMeta): ProviderReadStamp {
        check(GameProviderCommands.canonicalUuid(meta.generation) && meta.epoch > 0 && meta.revision >= 0) {
            "Provider read metadata corrupt"
        }
        return ProviderReadStamp(UUID.fromString(meta.generation), meta.epoch, meta.revision)
    }

    private fun instance(row: GameProviderInstanceRow) =
        GameProviderInstance(UUID.fromString(row.instanceId), GameProviderKind(row.kind), row.label)

    /** Only fixed local identifiers enter SQL. A corrupt ID is projected NULL and refused, never filtered away. */
    private suspend fun ids(db: PooledConnection, table: String, column: String,
        gameId: UUID?, after: UUID?): List<UUID> {
        val conditions = listOfNotNull(if (gameId != null) "gameId=?" else null,
            if (after != null) "$column>?" else null)
        val where = if (conditions.isEmpty()) "" else " WHERE " + conditions.joinToString(" AND ")
        val sql = "SELECT CASE WHEN typeof($column)='text' AND length(CAST($column AS BLOB))=36 " +
            "THEN $column ELSE NULL END FROM $table$where ORDER BY $column LIMIT ?"
        return db.usePrepared(sql) { statement ->
            var index = 1
            if (gameId != null) statement.bindText(index++, gameId.toString())
            if (after != null) statement.bindText(index++, after.toString())
            statement.bindLong(index, (ProviderStoreLimits.PAGE_SIZE + 1).toLong())
            val ids = ArrayList<UUID>(ProviderStoreLimits.PAGE_SIZE + 1)
            while (statement.step()) {
                check(!statement.isNull(0)) { "Provider page ID type/bounds corrupt" }
                val text = statement.getText(0)
                check(GameProviderCommands.canonicalUuid(text)) { "Provider page ID format corrupt" }
                ids.add(UUID.fromString(text))
            }
            ids
        }
    }
}
