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
import androidx.room.PooledConnection
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import com.goldenageretro.persistence.providers.LocalGameLocator
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Both rendered policy families own a mixed choice. A null local command changes only the canonical target. */
data class MixedLaunchChoiceCommand(val provider: GameProviderCommand, val localExpected: LaunchChoiceSnapshot,
    val local: LaunchChoiceCommand? = null)

/** The atomic choice outcome; only Durable acknowledges both requested policy families. */
sealed interface MixedLaunchChoiceWrite {
    /** Both requested policy writes are acknowledged by their original receipts. */
    data class Durable(val provider: ProviderWrite.Durable, val local: LaunchChoiceResult.Durable?) : MixedLaunchChoiceWrite
    /** A displayed identity or policy changed; no partial choice was committed. */
    data object Changed : MixedLaunchChoiceWrite
    /** The same operation ID belongs to different input. */
    data object OperationIdReused : MixedLaunchChoiceWrite
    /** Malformed or incompatible policy input was refused. */
    data object InvalidCommand : MixedLaunchChoiceWrite
    /** The command belongs to a retired store scope. */
    data object OutcomeExpired : MixedLaunchChoiceWrite
    /** The reply is uncertain; retain this operation ID and resolve without replay. */
    data class Unknown(val operationId: UUID) : MixedLaunchChoiceWrite
}

/** Existing tables and admitted writer; local emulator settings and the canonical target commit together. */
class MixedLaunchChoices internal constructor(private val store: DurableStore) {
    private class Refused(val result: MixedLaunchChoiceWrite) : RuntimeException()
    private class Frozen(val command: MixedLaunchChoiceCommand, val provider: FrozenProviderCommand,
        val localDigest: String?)

    /** Commits the frozen canonical and optional local choice in one admitted transaction. */
    suspend fun choose(command: MixedLaunchChoiceCommand): MixedLaunchChoiceWrite {
        currentCoroutineContext().ensureActive()
        val frozen = freeze(command) ?: return MixedLaunchChoiceWrite.InvalidCommand
        return try {
            val result = store.callerBoundTransaction { meta ->
                write(this, meta, frozen).also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
            }
            TransactionProbe.reached(TransactionStep.AfterCommitBeforeReply)
            result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (refused: Refused) { refused.result }
        catch (_: Exception) { MixedLaunchChoiceWrite.Unknown(command.provider.operationId) }
    }

    /** Receipt resolution is strictly read-only; it cannot finish or replay an interrupted command. */
    suspend fun resolve(command: MixedLaunchChoiceCommand): MixedLaunchChoiceWrite {
        currentCoroutineContext().ensureActive()
        val frozen = freeze(command) ?: return MixedLaunchChoiceWrite.InvalidCommand
        return try { store.assetTransaction { meta -> retained(this, meta, frozen) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { MixedLaunchChoiceWrite.Unknown(command.provider.operationId) }
    }

    private fun freeze(command: MixedLaunchChoiceCommand): Frozen? {
        return try {
            val original = GameProviderCommands.freeze(command.provider) ?: return null
            val action = original.action as? FrozenProviderAction.Choose ?: return null
            val expected = command.localExpected
            if (expected.gameId != action.gameId.toString() || expected.generation != original.generation ||
                expected.epoch != original.epoch) return null
            val local = command.local
            if (local != null && (local.operationId != original.operationId || local.expected != expected ||
                    local.routeId == null || local.routeFingerprint == null || local.askEveryTime == null ||
                    action.targetId != if (local.askEveryTime == true) null else localTarget(action.gameId))) return null
            val snapshot = snapshotDigest(expected, original.operationId)
            val localDigest = local?.digest()
            val digest = MessageDigest.getInstance("SHA-256").digest(
                ("mixed-launch-choice-v1\u0000" + original.digest + "\u0000" + snapshot + "\u0000" +
                    (localDigest ?: "provider-only")).toByteArray(UTF_8)).joinToString("") { "%02x".format(it) }
            Frozen(command, FrozenProviderCommand(original.generation, original.epoch, original.operationId,
                original.committedAtMillis, original.action, digest), localDigest)
        } catch (_: IllegalArgumentException) { null }
    }

    /** Bind the complete displayed values too; equal counters cannot make a changed envelope the original request. */
    private fun snapshotDigest(expected: LaunchChoiceSnapshot, operation: UUID): String {
        val base = LaunchChoiceCommand(operation, expected, LaunchChoiceScope.Game, null, null, null).digest()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeUTF(base)
            for (row in listOf(expected.game, expected.system)) {
                for (value in listOf(row.routeId, row.routeFingerprint)) {
                    require(value == null || GameProviderCommands.validText(value, 64, 256))
                    if (value == null) output.writeInt(-1) else {
                        val text = value.toByteArray(UTF_8)
                        output.writeInt(text.size); output.write(text)
                    }
                }
                output.writeByte(when (row.askEveryTime) { null -> 0; false -> 1; true -> 2 })
            }
        }
        check(bytes.size() <= 1024)
        return GameProviderCommands.sha256(bytes.toByteArray())
    }

    private suspend fun write(db: PooledConnection, meta: StoreMeta, frozen: Frozen): MixedLaunchChoiceWrite {
        val c = frozen.provider
        if (OperationReceipts.find(db, c.operationId) != null) return retained(db, meta, frozen)
        if (hasLocalReceipt(db, c.operationId)) return MixedLaunchChoiceWrite.OperationIdReused
        if (meta.generation != c.generation.toString() || meta.epoch != c.epoch || c.epoch <= meta.retiredThrough)
            return MixedLaunchChoiceWrite.OutcomeExpired
        if (LaunchChoiceRows.snapshot(db, meta, frozen.command.localExpected.gameId,
                frozen.command.localExpected.platformId) != frozen.command.localExpected)
            return MixedLaunchChoiceWrite.Changed
        val action = c.action as FrozenProviderAction.Choose
        val preferred = GameProviderStored.preference(db, action.gameId)
        if ((preferred?.choiceRevision ?: 0) != action.expectedRevision ||
            GameProviderStored.canonicalLink(db, action.gameId) != action.identityLinkRevision)
            return MixedLaunchChoiceWrite.Changed
        var localResult: LaunchChoiceResult.Durable? = null
        frozen.command.local?.let { local ->
            val result = LaunchChoiceRows.choose(db, meta, local, checkNotNull(frozen.localDigest))
            localResult = result as? LaunchChoiceResult.Durable ?: throw Refused(MixedLaunchChoiceWrite.Changed)
            if (action.targetId != null) ensureLocalTarget(db, frozen, action)
        }
        val result = GameProviderTransactions.execute(db, store.metadata(db), c)
        val durable = result as? ProviderWrite.Durable ?: throw Refused(refusal(result))
        val exact = current(db, store.metadata(db), frozen, durable, localResult)
        if (exact !is MixedLaunchChoiceWrite.Durable) throw Refused(exact)
        return exact
    }

    private suspend fun retained(db: PooledConnection, meta: StoreMeta, frozen: Frozen): MixedLaunchChoiceWrite {
        val global = OperationReceipts.find(db, frozen.provider.operationId)
            ?: return MixedLaunchChoiceWrite.Unknown(frozen.provider.operationId)
        if (global.digest != frozen.provider.digest) return MixedLaunchChoiceWrite.OperationIdReused
        val provider = GameProviderTransactions.receipt(db, meta, frozen.provider)
            ?: return MixedLaunchChoiceWrite.Unknown(frozen.provider.operationId)
        val local = frozen.command.local?.let {
            val result = LaunchChoiceRows.resolve(db, meta, it, checkNotNull(frozen.localDigest))
            if (result is LaunchChoiceResult.OperationIdReused) return MixedLaunchChoiceWrite.OperationIdReused
            result as? LaunchChoiceResult.Durable ?: return MixedLaunchChoiceWrite.Changed
        }
        if (frozen.command.local == null && hasLocalReceipt(db, frozen.provider.operationId))
            return MixedLaunchChoiceWrite.OperationIdReused
        return current(db, meta, frozen, provider, local)
    }

    private suspend fun current(db: PooledConnection, meta: StoreMeta, frozen: Frozen,
        provider: ProviderWrite.Durable, local: LaunchChoiceResult.Durable?): MixedLaunchChoiceWrite {
        val action = frozen.provider.action as FrozenProviderAction.Choose
        val now = GameProviderStored.preference(db, action.gameId) ?: return MixedLaunchChoiceWrite.Changed
        if (now.choiceRevision != provider.revision || now.targetId != action.targetId?.toString() ||
            now.identityLinkRevision != action.identityLinkRevision ||
            GameProviderStored.canonicalLink(db, action.gameId) != action.identityLinkRevision)
            return MixedLaunchChoiceWrite.Changed
        val expected = local?.snapshot ?: frozen.command.localExpected
        if (LaunchChoiceRows.snapshot(db, meta, expected.gameId, expected.platformId) != expected)
            return MixedLaunchChoiceWrite.Changed
        return MixedLaunchChoiceWrite.Durable(provider, local)
    }

    /** Only explicit local confirmation creates this retained target; no scan or source identity is fabricated. */
    private suspend fun ensureLocalTarget(db: PooledConnection, frozen: Frozen, choice: FrozenProviderAction.Choose) {
        var source = GameProviderStored.instance(db, LOCAL_INSTANCE)
        if (source == null) {
            executeHelper(db, frozen, "source", ProviderAction.Configure(
                GameProviderInstance(LOCAL_INSTANCE, GameProviderKind.LOCAL, "Local library"), 0))
            source = checkNotNull(GameProviderStored.instance(db, LOCAL_INSTANCE))
        }
        if (source.kind != GameProviderKind.LOCAL.wire) throw Refused(MixedLaunchChoiceWrite.Changed)
        val target = localTarget(choice.gameId)
        val previous = GameProviderStored.target(db, target)
        if (previous != null && (previous.instanceId != LOCAL_INSTANCE.toString() ||
                previous.gameId != choice.gameId.toString() || previous.itemId != choice.gameId.toString() ||
                GameProviderLocatorCodec.decode(previous.locator) != LocalGameLocator(choice.gameId)))
            throw Refused(MixedLaunchChoiceWrite.Changed)
        executeHelper(db, frozen, "local-target", ProviderAction.Observe(LOCAL_INSTANCE, source.configurationRevision,
            listOf(ProviderObservation(target, choice.gameId, choice.identityLinkRevision, choice.gameId.toString(),
                "Local library", LocalGameLocator(choice.gameId), previous?.observationRevision ?: 0))))
    }

    private suspend fun executeHelper(db: PooledConnection, frozen: Frozen, purpose: String, action: ProviderAction) {
        val c = frozen.provider
        val operation = UUID.nameUUIDFromBytes(("mixed-launch-helper-v1/" + c.operationId + "/" + purpose).toByteArray(UTF_8))
        val command = GameProviderCommand(c.generation, c.epoch, operation, c.committedAtMillis, action)
        val prepared = checkNotNull(GameProviderCommands.freeze(command))
        val result = GameProviderTransactions.execute(db, store.metadata(db), prepared)
        if (result !is ProviderWrite.Durable) throw Refused(refusal(result))
    }

    private suspend fun hasLocalReceipt(db: PooledConnection, operation: UUID): Boolean =
        db.usePrepared("SELECT 1 FROM launch_choice_receipt WHERE operationId=?") {
            it.bindText(1, operation.toString()); it.step()
        }

    private fun refusal(result: ProviderWrite): MixedLaunchChoiceWrite = when (result) {
        ProviderWrite.OperationIdReused -> MixedLaunchChoiceWrite.OperationIdReused
        ProviderWrite.OutcomeExpired, ProviderWrite.WrongGeneration -> MixedLaunchChoiceWrite.OutcomeExpired
        ProviderWrite.InvalidCommand -> MixedLaunchChoiceWrite.InvalidCommand
        else -> MixedLaunchChoiceWrite.Changed
    }

    /** Opens the existing store and derives owned local target identities. */
    companion object {
        private val LOCAL_INSTANCE = UUID.nameUUIDFromBytes("goldenage-local-choice-v1".toByteArray(UTF_8))
        /** Stable exact content identity, not title matching or authorization. */
        fun localTarget(gameId: UUID): UUID =
            UUID.nameUUIDFromBytes(("goldenage-local-target-v1/" + gameId).toByteArray(UTF_8))
        /** Uses the caller's existing durable store; no second database is created. */
        suspend fun open(context: Context): MixedLaunchChoices =
            MixedLaunchChoices(DurableStore.open(context.applicationContext, "goldenage-retro.db"))
        internal fun forTesting(store: DurableStore): MixedLaunchChoices = MixedLaunchChoices(store)
    }
}
