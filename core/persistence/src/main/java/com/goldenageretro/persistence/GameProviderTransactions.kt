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

/**
 * Addressed provider writes under the existing caller-bound store transaction. All ownership, CAS and capacity
 * checks precede receipt admission and any catalog write. Observations never delete or mutate preferences.
 * Exact typed and shared receipts, then every written row, are read back before commit acknowledgment.
 */
internal object GameProviderTransactions {
    suspend fun execute(db: PooledConnection, meta: StoreMeta, c: FrozenProviderCommand): ProviderWrite {
        if (meta.generation != c.generation.toString()) return ProviderWrite.WrongGeneration
        OperationReceipts.find(db, c.operationId)?.let { global ->
            if (global.digest != c.digest) return ProviderWrite.OperationIdReused
            check(global.epoch == c.epoch && global.revision in 1..meta.revision) { "Provider shared receipt corrupt" }
            return typed(db, c, global.revision) ?: ProviderWrite.OperationIdReused
        }
        if (c.epoch != meta.epoch || c.epoch <= meta.retiredThrough) return ProviderWrite.OutcomeExpired
        if (meta.revision == Long.MAX_VALUE) return ProviderWrite.RevisionExhausted
        val refusal = when (val a = c.action) {
            is FrozenProviderAction.Admit -> admitPreflight(db, meta, a)
            is FrozenProviderAction.Configure -> configurePreflight(db, meta, a)
            is FrozenProviderAction.Observe -> observePreflight(db, meta, a)
            is FrozenProviderAction.Choose -> choicePreflight(db, meta, a)
        }
        if (refusal != null) return refusal
        if (!OperationReceipts.admit(db, meta, c.epoch, ProviderStoreLimits.RECEIPT_BYTES)) {
            return ProviderWrite.OutcomeExpired
        }
        val revision = meta.revision + 1
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        when (val a = c.action) {
            is FrozenProviderAction.Admit -> admit(db, a, revision, c.committedAtMillis)
            is FrozenProviderAction.Configure -> configure(db, a, revision)
            is FrozenProviderAction.Observe -> observe(db, a, revision)
            is FrozenProviderAction.Choose -> choose(db, a, revision)
        }
        TransactionProbe.reached(TransactionStep.AfterFieldWrite)
        record(db, c, revision)
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        verifyWritten(db, c.action, revision)
        if (c.action is FrozenProviderAction.Admit && c.action.expectedBindingRevision == 0L) {
            check(ProviderLibraryStored.birth(db, c.action.gameId)?.firstSeenMillis == c.committedAtMillis) { "Birth date changed" }
        }
        val durable = checkNotNull(typed(db, c, revision)) { "Provider outcome was not retained exactly" }
        val global = checkNotNull(OperationReceipts.find(db, c.operationId)) { "Provider shared receipt missing" }
        check(global.digest == c.digest && global.epoch == c.epoch && global.revision == revision) {
            "Provider shared receipt changed"
        }
        verifyMeta(db, meta, c, revision)
        return durable
    }

    suspend fun receipt(db: PooledConnection, meta: StoreMeta,
        c: FrozenProviderCommand): ProviderWrite.Durable? {
        if (meta.generation != c.generation.toString()) return null
        val global = OperationReceipts.find(db, c.operationId) ?: return null
        if (global.digest != c.digest) return null
        check(global.epoch == c.epoch && global.revision in 1..meta.revision) { "Provider shared receipt corrupt" }
        return typed(db, c, global.revision)
    }

    /** All exact source/birth/target preconditions are checked before the shared receipt can admit a write. */
    private suspend fun admitPreflight(db: PooledConnection, meta: StoreMeta,
        a: FrozenProviderAction.Admit): ProviderWrite? {
        check(ProviderLibraryGuards.valid(db)) { "Provider library guards unavailable" }
        val instance = GameProviderStored.instance(db, a.instanceId) ?: return ProviderWrite.NotFound
        check(instance.configurationRevision <= meta.revision) { "Provider configuration ahead of store" }
        if (instance.configurationRevision != a.configurationRevision) return ProviderWrite.Conflict(instance.configurationRevision)
        val binding = ProviderLibraryStored.binding(db, a.instanceId, a.gameItemId)
        if (binding == null) {
            if (a.expectedBindingRevision != 0L) return ProviderWrite.Conflict(0)
            if (a.identityLinkRevision != 0L) return ProviderWrite.IdentityChanged
            if (identityExists(db, a.gameId) || ProviderLibraryStored.birth(db, a.gameId) != null ||
                GameProviderStored.preference(db, a.gameId) != null) return ProviderWrite.OwnershipChanged
            if (ProviderLibraryStored.birthCount(db) >= ProviderStoreLimits.MAX_TARGETS ||
                ProviderLibraryStored.bindingCount(db) >= ProviderStoreLimits.MAX_TARGETS) return ProviderWrite.Capacity
        } else {
            if (binding.gameId != a.gameId.toString()) return ProviderWrite.OwnershipChanged
            if (binding.bindingRevision != a.expectedBindingRevision) return ProviderWrite.Conflict(binding.bindingRevision)
            if (ProviderLibraryStored.canonicalLink(db, a.gameId) != a.identityLinkRevision) return ProviderWrite.IdentityChanged
        }
        var additions = 0L
        for (o in a.observations) {
            val locator = checkNotNull(GameProviderLocatorCodec.decode(o.locatorBytes())) { "Frozen locator unreadable" }
            if (locator.kind.wire != instance.kind) return ProviderWrite.KindChanged
            val byId = GameProviderStored.target(db, o.targetId)
            val byItem = GameProviderStored.item(db, a.instanceId, o.itemId)
            if (byId == null) {
                if (byItem != null) return ProviderWrite.OwnershipChanged
                if (o.expectedObservationRevision != 0L) return ProviderWrite.Conflict(0)
                additions++
            } else {
                // A newly proposed identity must not adopt even an orphaned retained target.
                check(byId.observationRevision <= meta.revision) { "Provider observation ahead of store" }
                if (binding == null || byId.gameId != a.gameId.toString() ||
                    byId.instanceId != a.instanceId.toString() || byId.itemId != o.itemId ||
                    byItem?.targetId != byId.targetId) return ProviderWrite.OwnershipChanged
                if (byId.observationRevision != o.expectedObservationRevision) return ProviderWrite.Conflict(byId.observationRevision)
            }
        }
        if (GameProviderStored.targetCount(db) > ProviderStoreLimits.MAX_TARGETS - additions ||
            GameProviderStored.gameTargetCount(db, a.gameId) > ProviderStoreLimits.MAX_GAME_TARGETS - additions) {
            return ProviderWrite.Capacity
        }
        return null
    }

    private suspend fun identityExists(db: PooledConnection, gameId: UUID): Boolean =
        db.usePrepared("SELECT 1 FROM game_identity WHERE gameId=?") {
            it.bindText(1, gameId.toString()); it.step()
        }

    /** First admission writes each owner once; reaffirmation changes only addressed observed targets. */
    private suspend fun admit(db: PooledConnection, a: FrozenProviderAction.Admit, revision: Long, atMillis: Long) {
        if (a.expectedBindingRevision == 0L) {
            db.usePrepared("INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) " +
                "VALUES (?,'provider_library',NULL,?,0)") {
                it.bindText(1, a.gameId.toString()); it.bindLong(2, revision); it.step()
            }
            exactlyOne(db)
            GameLibraryArrivals.recordNew(db, a.gameId)
            db.usePrepared("INSERT INTO game_library_birth(gameId,firstSeenMillis,birthRevision) VALUES (?,?,?)") {
                it.bindUserGenreValues(a.gameId.toString(), atMillis, revision); it.step()
            }
            exactlyOne(db)
            db.usePrepared("INSERT INTO game_provider_library_binding(instanceId,gameItemId,gameId,bindingRevision) " +
                "VALUES (?,?,?,?)") {
                it.bindUserGenreValues(a.instanceId.toString(), a.gameItemId, a.gameId.toString(), revision); it.step()
            }
            exactlyOne(db)
        }
        observe(db, FrozenProviderAction.Observe(a.instanceId, a.configurationRevision, a.observations), revision)
    }

    private suspend fun verifyAdmitted(db: PooledConnection, a: FrozenProviderAction.Admit, revision: Long) {
        val binding = checkNotNull(ProviderLibraryStored.binding(db, a.instanceId, a.gameItemId)) { "Binding missing" }
        val expectedBirthRevision = if (a.expectedBindingRevision == 0L) revision else a.expectedBindingRevision
        check(binding.gameId == a.gameId.toString() && binding.bindingRevision == expectedBirthRevision) { "Binding changed" }
        val birth = checkNotNull(ProviderLibraryStored.birth(db, a.gameId)) { "Birth missing" }
        check(birth.birthRevision == expectedBirthRevision) { "Original birth revision changed" }
        val link = if (a.identityLinkRevision == 0L) revision else a.identityLinkRevision
        check(ProviderLibraryStored.canonicalLink(db, a.gameId) == link) { "Canonical admission link changed" }
        verifyWritten(db, FrozenProviderAction.Observe(a.instanceId, a.configurationRevision, a.observations), revision)
    }

    private suspend fun configurePreflight(db: PooledConnection, meta: StoreMeta,
        a: FrozenProviderAction.Configure): ProviderWrite? {
        val before = GameProviderStored.instance(db, a.instance.instanceId)
        if (before == null) {
            if (a.expectedRevision != 0L) return ProviderWrite.Conflict(0)
            if (GameProviderStored.instanceCount(db) >= ProviderStoreLimits.MAX_INSTANCES) return ProviderWrite.Capacity
        } else {
            check(before.configurationRevision <= meta.revision) { "Provider configuration is ahead of store" }
            if (before.kind != a.instance.kind.wire) return ProviderWrite.KindChanged
            if (before.configurationRevision != a.expectedRevision) return ProviderWrite.Conflict(before.configurationRevision)
        }
        return null
    }

    private suspend fun observePreflight(db: PooledConnection, meta: StoreMeta,
        a: FrozenProviderAction.Observe): ProviderWrite? {
        val instance = GameProviderStored.instance(db, a.instanceId) ?: return ProviderWrite.NotFound
        check(instance.configurationRevision <= meta.revision) { "Provider configuration is ahead of store" }
        if (instance.configurationRevision != a.configurationRevision) return ProviderWrite.Conflict(instance.configurationRevision)
        var newRows = 0L
        val newByGame = mutableMapOf<UUID, Long>()
        for (o in a.observations) {
            if (GameProviderStored.canonicalLink(db, o.gameId) != o.identityLinkRevision) return ProviderWrite.IdentityChanged
            val locator = checkNotNull(GameProviderLocatorCodec.decode(o.locatorBytes())) { "Frozen locator unreadable" }
            if (locator.kind.wire != instance.kind) return ProviderWrite.KindChanged
            val byId = GameProviderStored.target(db, o.targetId)
            val byItem = GameProviderStored.item(db, a.instanceId, o.itemId)
            if (byId == null) {
                if (byItem != null) return ProviderWrite.OwnershipChanged
                if (o.expectedObservationRevision != 0L) return ProviderWrite.Conflict(0)
                newRows++
                newByGame[o.gameId] = (newByGame[o.gameId] ?: 0L) + 1
            } else {
                check(byId.observationRevision <= meta.revision) { "Provider observation is ahead of store" }
                if (byId.gameId != o.gameId.toString() || byId.instanceId != a.instanceId.toString() ||
                    byId.itemId != o.itemId || byItem?.targetId != byId.targetId) return ProviderWrite.OwnershipChanged
                if (byId.observationRevision != o.expectedObservationRevision) return ProviderWrite.Conflict(byId.observationRevision)
            }
        }
        if (newRows > 0) {
            val actual = GameProviderStored.targetCount(db)
            if (actual > ProviderStoreLimits.MAX_TARGETS - newRows) return ProviderWrite.Capacity
            for ((game, added) in newByGame) {
                if (GameProviderStored.gameTargetCount(db, game) > ProviderStoreLimits.MAX_GAME_TARGETS - added) {
                    return ProviderWrite.Capacity
                }
            }
        }
        return null
    }

    private suspend fun choicePreflight(db: PooledConnection, meta: StoreMeta,
        a: FrozenProviderAction.Choose): ProviderWrite? {
        if (GameProviderStored.canonicalLink(db, a.gameId) != a.identityLinkRevision) return ProviderWrite.IdentityChanged
        val before = GameProviderStored.preference(db, a.gameId)
        val actual = before?.choiceRevision ?: 0L
        check(actual <= meta.revision) { "Provider choice is ahead of store" }
        if (actual != a.expectedRevision) return ProviderWrite.Conflict(actual)
        if (a.targetId != null) {
            val target = GameProviderStored.target(db, a.targetId) ?: return ProviderWrite.NotFound
            check(target.observationRevision <= meta.revision) { "Preferred target is ahead of store" }
            if (target.gameId != a.gameId.toString()) return ProviderWrite.OwnershipChanged
        }
        return null
    }

    private suspend fun configure(db: PooledConnection, a: FrozenProviderAction.Configure, revision: Long) {
        val id = a.instance.instanceId.toString()
        if (a.expectedRevision == 0L) {
            db.usePrepared("INSERT INTO game_provider_instance(instanceId,kind,label,configurationRevision) VALUES (?,?,?,?)") {
                it.bindUserGenreValues(id, a.instance.kind.wire, a.instance.label, revision); it.step()
            }
        } else {
            db.usePrepared("UPDATE game_provider_instance SET label=?,configurationRevision=? " +
                "WHERE instanceId=? AND configurationRevision=? AND kind=?") {
                it.bindUserGenreValues(a.instance.label, revision, id, a.expectedRevision, a.instance.kind.wire); it.step()
            }
        }
        exactlyOne(db)
    }

    private suspend fun observe(db: PooledConnection, a: FrozenProviderAction.Observe, revision: Long) {
        for (o in a.observations) {
            val bytes = o.locatorBytes()
            if (o.expectedObservationRevision == 0L) {
                db.usePrepared("INSERT INTO game_provider_target(targetId,gameId,instanceId,itemId,observedLabel," +
                    "locator,locatorDigest,configurationRevision,observationRevision) VALUES (?,?,?,?,?,?,?,?,?)") {
                    it.bindUserGenreValues(o.targetId.toString(), o.gameId.toString(), a.instanceId.toString(),
                        o.itemId, o.observedLabel)
                    it.bindBlob(6, bytes); it.bindText(7, o.locatorDigest)
                    it.bindLong(8, a.configurationRevision); it.bindLong(9, revision); it.step()
                }
            } else {
                db.usePrepared("UPDATE game_provider_target SET observedLabel=?,locator=?,locatorDigest=?," +
                    "configurationRevision=?,observationRevision=? WHERE targetId=? AND gameId=? AND instanceId=? " +
                    "AND itemId=? AND observationRevision=?") {
                    it.bindText(1, o.observedLabel); it.bindBlob(2, bytes); it.bindText(3, o.locatorDigest)
                    it.bindLong(4, a.configurationRevision); it.bindLong(5, revision)
                    it.bindText(6, o.targetId.toString()); it.bindText(7, o.gameId.toString())
                    it.bindText(8, a.instanceId.toString()); it.bindText(9, o.itemId)
                    it.bindLong(10, o.expectedObservationRevision); it.step()
                }
            }
            exactlyOne(db)
        }
    }

    private suspend fun choose(db: PooledConnection, a: FrozenProviderAction.Choose, revision: Long) {
        val game = a.gameId.toString()
        if (a.expectedRevision == 0L) {
            db.usePrepared("INSERT INTO game_provider_preference(gameId,targetId,identityLinkRevision,choiceRevision) " +
                "VALUES (?,?,?,?)") {
                it.bindText(1, game)
                if (a.targetId == null) it.bindNull(2) else it.bindText(2, a.targetId.toString())
                it.bindLong(3, a.identityLinkRevision); it.bindLong(4, revision); it.step()
            }
        } else {
            db.usePrepared("UPDATE game_provider_preference SET targetId=?,identityLinkRevision=?,choiceRevision=? " +
                "WHERE gameId=? AND choiceRevision=?") {
                if (a.targetId == null) it.bindNull(1) else it.bindText(1, a.targetId.toString())
                it.bindLong(2, a.identityLinkRevision); it.bindLong(3, revision)
                it.bindText(4, game); it.bindLong(5, a.expectedRevision); it.step()
            }
        }
        exactlyOne(db)
    }

    /** Final readback follows the receipt checkpoint, so a successful statement alone cannot certify the bytes. */
    private suspend fun verifyWritten(db: PooledConnection, a: FrozenProviderAction, revision: Long) {
        when (a) {
            is FrozenProviderAction.Admit -> verifyAdmitted(db, a, revision)
            is FrozenProviderAction.Configure -> {
                val after = checkNotNull(GameProviderStored.instance(db, a.instance.instanceId)) { "Provider instance missing" }
                check(after.instanceId == a.instance.instanceId.toString() && after.kind == a.instance.kind.wire &&
                    after.label == a.instance.label && after.configurationRevision == revision) { "Provider instance write changed" }
            }
            is FrozenProviderAction.Observe -> for (o in a.observations) {
                val after = checkNotNull(GameProviderStored.target(db, o.targetId)) { "Provider target missing" }
                check(after.targetId == o.targetId.toString() && after.gameId == o.gameId.toString() &&
                    after.instanceId == a.instanceId.toString() && after.itemId == o.itemId &&
                    after.observedLabel == o.observedLabel && after.locator.contentEquals(o.locatorBytes()) &&
                    after.locatorDigest == o.locatorDigest && after.configurationRevision == a.configurationRevision &&
                    after.observationRevision == revision) { "Provider observation write changed" }
            }
            is FrozenProviderAction.Choose -> {
                val after = checkNotNull(GameProviderStored.preference(db, a.gameId)) { "Provider choice missing" }
                check(after.gameId == a.gameId.toString() && after.targetId == a.targetId?.toString() &&
                    after.identityLinkRevision == a.identityLinkRevision && after.choiceRevision == revision) {
                    "Provider choice write changed"
                }
            }
        }
    }

    private suspend fun record(db: PooledConnection, c: FrozenProviderCommand, revision: Long) {
        OperationReceipts.record(db, c.operationId, c.digest, c.epoch, revision, ProviderStoreLimits.RECEIPT_BYTES)
        val keys = receiptKeys(c.action)
        db.usePrepared("INSERT INTO game_provider_receipt(operationId,kind,gameId,instanceId,targetId,resultRevision," +
            "committedAtMillis) VALUES (?,?,?,?,?,?,?)") {
            it.bindText(1, c.operationId.toString()); it.bindText(2, c.action.kind.wire)
            for ((index, key) in keys.withIndex()) {
                if (key == null) it.bindNull(index + 3) else it.bindText(index + 3, key)
            }
            it.bindLong(6, revision); it.bindLong(7, c.committedAtMillis); it.step()
        }
        exactlyOne(db)
    }

    private fun receiptKeys(a: FrozenProviderAction): List<String?> = when (a) {
        is FrozenProviderAction.Admit -> listOf(a.gameId.toString(), a.instanceId.toString(), null)
        is FrozenProviderAction.Configure -> listOf(null, a.instance.instanceId.toString(), null)
        is FrozenProviderAction.Observe -> listOf(null, a.instanceId.toString(), null)
        is FrozenProviderAction.Choose -> listOf(a.gameId.toString(), null, a.targetId?.toString())
    }

    private suspend fun typed(db: PooledConnection, c: FrozenProviderCommand,
        revision: Long): ProviderWrite.Durable? {
        val row = GameProviderStored.typedReceipt(db, c.operationId) ?: return null
        val keys = receiptKeys(c.action)
        check(row.operationId == c.operationId.toString() && row.kind == c.action.kind.wire &&
            row.gameId == keys[0] && row.instanceId == keys[1] && row.targetId == keys[2] &&
            row.resultRevision == revision && row.committedAtMillis == c.committedAtMillis) {
            "Provider typed receipt does not bind the original command"
        }
        return ProviderWrite.Durable(c.operationId, revision, c.action.kind)
    }

    private suspend fun exactlyOne(db: PooledConnection) = db.usePrepared("SELECT changes()") {
        check(it.step() && it.getLong(0) == 1L) { "Provider row write did not take exactly once" }
    }

    /** The global writer's revision and counters must include this one receipt, without changing generation/epoch. */
    private suspend fun verifyMeta(db: PooledConnection, before: StoreMeta, c: FrozenProviderCommand, revision: Long) =
        db.usePrepared("SELECT typeof(m.generation)='text' AND m.generation=? AND " +
            "typeof(m.revision)='integer' AND m.revision=? AND typeof(m.epoch)='integer' AND m.epoch=? AND " +
            "typeof(m.retiredThrough)='integer' AND m.retiredThrough=? AND " +
            "typeof(m.receiptCount)='integer' AND m.receiptCount=? AND typeof(m.receiptBytes)='integer' AND " +
            "typeof(r.encodedBytes)='integer' AND r.encodedBytes>0 AND " +
            "m.receiptBytes=?+r.encodedBytes FROM store_meta m JOIN operation_receipt r ON r.operationId=? WHERE m.id=1") {
            it.bindUserGenreValues(before.generation, revision, before.epoch, before.retiredThrough,
                before.receiptCount + 1, before.receiptBytes, c.operationId.toString())
            check(it.step() && it.getLong(0) == 1L) { "Provider metadata advance was not exact" }
        }
}
