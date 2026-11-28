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
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import java.util.UUID

/** Exact addressed rows: SQL bounds values before decoding; corrupt matched rows never become absence. */
internal object GameProviderStored {

    suspend fun instance(db: PooledConnection, id: UUID): GameProviderInstanceRow? = db.usePrepared(
        "SELECT " +
        "CASE WHEN (typeof(kind)='text' AND length(CAST(kind AS BLOB))>0 AND length(CAST(kind AS BLOB))<=64) THEN kind ELSE NULL END, " +
        "CASE WHEN (typeof(label)='text' AND length(CAST(label AS BLOB))>0 AND length(CAST(label AS BLOB))<=1024) THEN label ELSE NULL END, " +
        "CASE WHEN (typeof(configurationRevision)='integer' AND configurationRevision>0 AND configurationRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN configurationRevision ELSE -1 END " +
        "FROM game_provider_instance WHERE instanceId = ?"
    ) {
        it.bindText(1, id.toString())
        if (!it.step()) return@usePrepared null

        if (it.isNull(0) || it.isNull(1)) throw IllegalStateException("Corrupt game_provider_instance types/bounds")
        val configRev = it.getLong(2)
        if (configRev <= 0L) throw IllegalStateException("Corrupt configurationRevision")

        val kind = it.getText(0)
        val label = it.getText(1)
        check(kind.matches(Regex("[a-z][a-z0-9_.-]{0,63}"))) { "Corrupt instance kind" }
        check(label.length <= 256 && GameProviderCommands.validText(label,
            ProviderStoreLimits.MAX_LABEL_POINTS, ProviderStoreLimits.MAX_LABEL_BYTES)) { "Corrupt instance label" }

        GameProviderInstanceRow(id.toString(), kind, label, configRev)
    }

    suspend fun target(db: PooledConnection, id: UUID): GameProviderTargetRow? = db.usePrepared(
        "SELECT " +
        "CASE WHEN (typeof(t.gameId)='text' AND length(CAST(t.gameId AS BLOB))=36) THEN t.gameId ELSE NULL END, " +
        "CASE WHEN (typeof(t.instanceId)='text' AND length(CAST(t.instanceId AS BLOB))=36) THEN t.instanceId ELSE NULL END, " +
        "CASE WHEN (typeof(t.itemId)='text' AND length(CAST(t.itemId AS BLOB))>0 AND length(CAST(t.itemId AS BLOB))<=4096) THEN t.itemId ELSE NULL END, " +
        "CASE WHEN (typeof(t.observedLabel)='text' AND length(CAST(t.observedLabel AS BLOB))>0 AND length(CAST(t.observedLabel AS BLOB))<=1024) THEN t.observedLabel ELSE NULL END, " +
        "CASE WHEN (typeof(t.locator)='blob' AND length(t.locator)>0 AND length(t.locator)<=4096) THEN t.locator ELSE NULL END, " +
        "CASE WHEN (typeof(t.locatorDigest)='text' AND length(CAST(t.locatorDigest AS BLOB))=64) THEN t.locatorDigest ELSE NULL END, " +
        "CASE WHEN (typeof(t.configurationRevision)='integer' AND t.configurationRevision>0 AND t.configurationRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN t.configurationRevision ELSE -1 END, " +
        "CASE WHEN (typeof(t.observationRevision)='integer' AND t.observationRevision>0 AND t.observationRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN t.observationRevision ELSE -1 END, " +
        "CASE WHEN (typeof(i.configurationRevision)='integer' AND i.configurationRevision>0 AND " +
        "i.configurationRevision<=(SELECT revision FROM store_meta WHERE id=1) AND " +
        "t.configurationRevision<=i.configurationRevision) THEN i.configurationRevision ELSE NULL END, " +
        "CASE WHEN (typeof(i.kind)='text' AND length(CAST(i.kind AS BLOB))>0 AND length(CAST(i.kind AS BLOB))<=64) THEN i.kind ELSE NULL END " +
        "FROM game_provider_target t LEFT JOIN game_provider_instance i ON t.instanceId = i.instanceId WHERE t.targetId = ?"
    ) {
        it.bindText(1, id.toString())
        if (!it.step()) return@usePrepared null
        parseTargetRow(id.toString(), it)
    }?.also { validateInstance(db, it) }

    suspend fun item(db: PooledConnection, instanceId: UUID, itemId: String): GameProviderTargetRow? = db.usePrepared(
        "SELECT " +
        "CASE WHEN (typeof(t.gameId)='text' AND length(CAST(t.gameId AS BLOB))=36) THEN t.gameId ELSE NULL END, " +
        "CASE WHEN (typeof(t.instanceId)='text' AND length(CAST(t.instanceId AS BLOB))=36) THEN t.instanceId ELSE NULL END, " +
        "CASE WHEN (typeof(t.itemId)='text' AND length(CAST(t.itemId AS BLOB))>0 AND length(CAST(t.itemId AS BLOB))<=4096) THEN t.itemId ELSE NULL END, " +
        "CASE WHEN (typeof(t.observedLabel)='text' AND length(CAST(t.observedLabel AS BLOB))>0 AND length(CAST(t.observedLabel AS BLOB))<=1024) THEN t.observedLabel ELSE NULL END, " +
        "CASE WHEN (typeof(t.locator)='blob' AND length(t.locator)>0 AND length(t.locator)<=4096) THEN t.locator ELSE NULL END, " +
        "CASE WHEN (typeof(t.locatorDigest)='text' AND length(CAST(t.locatorDigest AS BLOB))=64) THEN t.locatorDigest ELSE NULL END, " +
        "CASE WHEN (typeof(t.configurationRevision)='integer' AND t.configurationRevision>0 AND t.configurationRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN t.configurationRevision ELSE -1 END, " +
        "CASE WHEN (typeof(t.observationRevision)='integer' AND t.observationRevision>0 AND t.observationRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN t.observationRevision ELSE -1 END, " +
        "CASE WHEN (typeof(i.configurationRevision)='integer' AND i.configurationRevision>0 AND " +
        "i.configurationRevision<=(SELECT revision FROM store_meta WHERE id=1) AND " +
        "t.configurationRevision<=i.configurationRevision) THEN i.configurationRevision ELSE NULL END, " +
        "CASE WHEN (typeof(i.kind)='text' AND length(CAST(i.kind AS BLOB))>0 AND length(CAST(i.kind AS BLOB))<=64) THEN i.kind ELSE NULL END, " +
        "CASE WHEN (typeof(t.targetId)='text' AND length(CAST(t.targetId AS BLOB))=36) THEN t.targetId ELSE NULL END " +
        "FROM game_provider_target t LEFT JOIN game_provider_instance i ON t.instanceId = i.instanceId WHERE t.instanceId = ? AND t.itemId = ?"
    ) {
        it.bindText(1, instanceId.toString())
        it.bindText(2, itemId)
        if (!it.step()) return@usePrepared null
        if (it.isNull(10)) throw IllegalStateException("Corrupt targetId type or bounds")
        val targetId = it.getText(10)
        if (!GameProviderCommands.canonicalUuid(targetId)) throw IllegalStateException("Corrupt targetId format")
        parseTargetRow(targetId, it)
    }?.also { validateInstance(db, it) }

    private suspend fun validateInstance(db: PooledConnection, row: GameProviderTargetRow) {
        val current = checkNotNull(instance(db, UUID.fromString(row.instanceId))) { "Target instance missing" }
        check(row.configurationRevision <= current.configurationRevision) { "Target configuration is ahead of source" }
        check(GameProviderLocatorCodec.decode(row.locator)?.kind?.wire == current.kind) { "Target kind changed" }
    }

    private fun parseTargetRow(targetId: String, it: androidx.sqlite.SQLiteStatement): GameProviderTargetRow {
        if (it.isNull(0) || it.isNull(1) || it.isNull(2) || it.isNull(3) || it.isNull(4) || it.isNull(5)) {
            throw IllegalStateException("Corrupt types or bounds in game_provider_target")
        }
        val configRev = it.getLong(6)
        val obsRev = it.getLong(7)
        if (configRev <= 0L || obsRev <= 0L) throw IllegalStateException("Corrupt revisions in game_provider_target")

        if (it.isNull(8) || it.isNull(9)) throw IllegalStateException("Corrupt or missing joined instance")

        val gameId = it.getText(0)
        val instanceId = it.getText(1)
        val itemId = it.getText(2)
        val observedLabel = it.getText(3)
        val locator = it.getBlob(4)
        val locatorDigest = it.getText(5)
        val instanceKind = it.getText(9)

        if (!GameProviderCommands.canonicalUuid(gameId) || !GameProviderCommands.canonicalUuid(instanceId)) {
            throw IllegalStateException("Corrupt target UUIDs")
        }

        check(itemId.length <= 1024 && GameProviderCommands.validText(itemId,
            ProviderStoreLimits.MAX_ITEM_POINTS, ProviderStoreLimits.MAX_ITEM_BYTES)) { "Corrupt target item" }
        check(configRev <= obsRev) { "Observation predates its source configuration" }

        // Observed labels are separate from the public instance label and may use 256 supplementary codepoints.
        if (!GameProviderCommands.validText(observedLabel, ProviderStoreLimits.MAX_LABEL_POINTS, ProviderStoreLimits.MAX_LABEL_BYTES)) {
            throw IllegalStateException("Corrupt observedLabel format")
        }

        val digest = GameProviderCommands.sha256(locator)
        if (digest != locatorDigest) throw IllegalStateException("Corrupt locatorDigest mismatch")

        val decoded = GameProviderLocatorCodec.decode(locator)
            ?: throw IllegalStateException("Locator decoding failed")

        if (decoded.kind.wire != instanceKind) {
            throw IllegalStateException("Locator kind mismatch against instance")
        }

        return GameProviderTargetRow(targetId, gameId, instanceId, itemId, observedLabel, locator, locatorDigest, configRev, obsRev)
    }

    suspend fun preference(db: PooledConnection, gameId: UUID): GameProviderPreferenceRow? = db.usePrepared(
        "SELECT " +
        "CASE WHEN (targetId IS NULL OR (typeof(targetId)='text' AND length(CAST(targetId AS BLOB))=36)) THEN targetId ELSE 'CORRUPT' END, " +
        "CASE WHEN (typeof(identityLinkRevision)='integer' AND identityLinkRevision>0 AND identityLinkRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN identityLinkRevision ELSE -1 END, " +
        "CASE WHEN (typeof(choiceRevision)='integer' AND choiceRevision>0 AND choiceRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN choiceRevision ELSE -1 END " +
        "FROM game_provider_preference WHERE gameId = ?"
    ) {
        it.bindText(1, gameId.toString())
        if (!it.step()) return@usePrepared null

        val targetIdText = if (it.isNull(0)) null else it.getText(0)
        if (targetIdText == "CORRUPT") throw IllegalStateException("Corrupt targetId type/length in preference")

        val identityLinkRevision = it.getLong(1)
        val choiceRevision = it.getLong(2)

        if (identityLinkRevision <= 0L || choiceRevision <= 0L) {
            throw IllegalStateException("Corrupt revisions in game_provider_preference")
        }

        if (targetIdText != null && !GameProviderCommands.canonicalUuid(targetIdText)) {
            throw IllegalStateException("Corrupt preference targetId format")
        }
        GameProviderPreferenceRow(gameId.toString(), targetIdText, identityLinkRevision, choiceRevision)
    }

    suspend fun typedReceipt(db: PooledConnection, id: UUID): GameProviderReceiptRow? = db.usePrepared(
        "SELECT " +
        "CASE WHEN (typeof(kind)='text' AND length(CAST(kind AS BLOB))>0 AND length(CAST(kind AS BLOB))<=64) THEN kind ELSE NULL END, " +
        "CASE WHEN (gameId IS NULL OR (typeof(gameId)='text' AND length(CAST(gameId AS BLOB))=36)) THEN gameId ELSE 'CORRUPT' END, " +
        "CASE WHEN (instanceId IS NULL OR (typeof(instanceId)='text' AND length(CAST(instanceId AS BLOB))=36)) THEN instanceId ELSE 'CORRUPT' END, " +
        "CASE WHEN (targetId IS NULL OR (typeof(targetId)='text' AND length(CAST(targetId AS BLOB))=36)) THEN targetId ELSE 'CORRUPT' END, " +
        "CASE WHEN (typeof(resultRevision)='integer' AND resultRevision>0 AND resultRevision<=(SELECT revision FROM store_meta WHERE id=1)) THEN resultRevision ELSE -1 END, " +
        "CASE WHEN (typeof(committedAtMillis)='integer' AND committedAtMillis>=0) THEN committedAtMillis ELSE -1 END " +
        "FROM game_provider_receipt WHERE operationId = ?"
    ) {
        it.bindText(1, id.toString())
        if (!it.step()) return@usePrepared null

        if (it.isNull(0)) throw IllegalStateException("Corrupt kind in receipt")
        val kind = it.getText(0)
        check(ProviderActionKind.entries.any { action -> action.wire == kind }) { "Corrupt receipt kind" }
        val gameId = if (it.isNull(1)) null else it.getText(1)
        val instanceId = if (it.isNull(2)) null else it.getText(2)
        val targetId = if (it.isNull(3)) null else it.getText(3)
        if (gameId == "CORRUPT" || instanceId == "CORRUPT" || targetId == "CORRUPT") {
            throw IllegalStateException("Corrupt UUID type/length in receipt")
        }

        val resultRevision = it.getLong(4)
        val committedAtMillis = it.getLong(5)
        if (resultRevision <= 0L || committedAtMillis < 0L) {
            throw IllegalStateException("Corrupt numerics in receipt")
        }

        if ((gameId != null && !GameProviderCommands.canonicalUuid(gameId)) ||
            (instanceId != null && !GameProviderCommands.canonicalUuid(instanceId)) ||
            (targetId != null && !GameProviderCommands.canonicalUuid(targetId))) {
            throw IllegalStateException("Corrupt UUID format in receipt")
        }

        GameProviderReceiptRow(id.toString(), kind, gameId, instanceId, targetId, resultRevision, committedAtMillis)
    }

    /** Local scanner links have their own clock; provider-born links remain bounded by their store receipt. */
    suspend fun canonicalLink(db: PooledConnection, gameId: UUID): Long? {
        val identity = db.usePrepared(
        "SELECT " +
        "CASE WHEN (typeof(kind)='text' AND length(CAST(kind AS BLOB))>0 AND length(CAST(kind AS BLOB))<=64) THEN kind ELSE NULL END, " +
        "CASE WHEN (canonicalGameId IS NULL OR (typeof(canonicalGameId)='text' AND length(CAST(canonicalGameId AS BLOB))=36)) THEN canonicalGameId ELSE 'CORRUPT' END, " +
        "CASE WHEN (typeof(linkRevision)='integer' AND linkRevision>0 AND (kind='local_library' OR linkRevision<=(SELECT revision FROM store_meta WHERE id=1))) THEN linkRevision ELSE -1 END, " +
        "CASE WHEN (typeof(tombstoned)='integer' AND tombstoned IN (0,1)) THEN tombstoned ELSE -1 END " +
        "FROM game_identity WHERE gameId = ?"
    ) {
        it.bindText(1, gameId.toString())
        if (!it.step()) return@usePrepared null

        if (it.isNull(0)) throw IllegalStateException("Corrupt kind type or bounds in game_identity")
        val canonicalGameId = if (it.isNull(1)) null else it.getText(1)
        if (canonicalGameId == "CORRUPT") throw IllegalStateException("Corrupt canonicalGameId in game_identity")

        val linkRevision = it.getLong(2)
        val tombstoned = it.getLong(3)
        if (linkRevision <= 0L || tombstoned < 0L) {
            throw IllegalStateException("Corrupt numerics or boolean flag in game_identity")
        }

        val kind = it.getText(0)
        check(GameProviderCommands.validText(kind, 64, 64)) { "Corrupt canonical kind" }
        check(canonicalGameId == null || GameProviderCommands.canonicalUuid(canonicalGameId)) { "Corrupt alias UUID" }
        if (tombstoned == 1L || canonicalGameId != null) return@usePrepared null
        kind to linkRevision
        } ?: return null
        if (identity.first == "provider_library") {
            check(ProviderLibraryGuards.valid(db)) { "Provider library guards unavailable" }
            return ProviderLibraryStored.canonicalLink(db, gameId)
        }
        return if (identity.first == "local_library") identity.second else null
    }

    suspend fun instanceCount(db: PooledConnection): Long = db.usePrepared(
        "SELECT typeof(COUNT(*)), COUNT(*) FROM (SELECT 1 FROM game_provider_instance LIMIT 1025)"
    ) {
        if (!it.step() || it.getText(0) != "integer") throw IllegalStateException("Failed to count instances")
        val c = it.getLong(1)
        if (c < 0L) throw IllegalStateException("Negative count")
        c
    }

    suspend fun targetCount(db: PooledConnection): Long = db.usePrepared(
        "SELECT typeof(COUNT(*)), COUNT(*) FROM (SELECT 1 FROM game_provider_target LIMIT 100001)"
    ) {
        if (!it.step() || it.getText(0) != "integer") throw IllegalStateException("Failed to count targets")
        val c = it.getLong(1)
        if (c < 0L) throw IllegalStateException("Negative count")
        c
    }

    suspend fun gameTargetCount(db: PooledConnection, gameId: UUID): Long = db.usePrepared(
        "SELECT typeof(COUNT(*)), COUNT(*) FROM (SELECT 1 FROM game_provider_target WHERE gameId = ? LIMIT 129)"
    ) {
        it.bindText(1, gameId.toString())
        if (!it.step() || it.getText(0) != "integer") throw IllegalStateException("Failed to count game targets")
        val c = it.getLong(1)
        if (c < 0L) throw IllegalStateException("Negative count")
        c
    }
}
