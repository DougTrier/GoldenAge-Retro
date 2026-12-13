/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Persisted game-query context. Its specification is compared exactly, never treated as launch/write authority. */
data class LibrarySelectionContext(val id: UUID, val specification: String) {
    internal fun encoded(): ByteArray {
        require(specification.isNotBlank() && specification.length <= MAX_SPEC_BYTES)
        val bytes = specification.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_SPEC_BYTES && String(bytes, Charsets.UTF_8) == specification)
        require('\u0000' !in specification)
        return bytes
    }

    internal companion object { const val MAX_SPEC_BYTES = 4096 }
}

/** An absent context has revision/count zero. Clear keeps the existing positive revision as a tombstone. */
data class LibrarySelectionSnapshot(val generation: UUID, val epoch: Long, val context: LibrarySelectionContext,
    val revision: Long, val selectedCount: Long) {
    /** Inspection only: restoring this draft never resumes Select mode, a Favorite job, or a held activation. */
    val inspectionOnly: Boolean get() = true
}

/** Desired draft edits; Clear retains the context revision rather than resetting it. */
enum class LibrarySelectionAction { Select, Unselect, Clear }

/** Keep this exact command after an uncertain reply; a new operation ID is a new explicit edit. */
data class LibrarySelectionCommand(val operationId: UUID, val expected: LibrarySelectionSnapshot,
    val action: LibrarySelectionAction, val gameId: UUID? = null, val identityLinkRevision: Long? = null) {
    internal fun digest(): String {
        val specification = expected.context.encoded()
        require(expected.epoch > 0 && expected.revision >= 0 && expected.selectedCount >= 0)
        require(expected.selectedCount <= LibrarySelectionRows.MAX_TARGETS)
        require(expected.revision != 0L || expected.selectedCount == 0L)
        require(if (action == LibrarySelectionAction.Clear) gameId == null && identityLinkRevision == null
            else gameId != null && identityLinkRevision != null && identityLinkRevision > 0)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(1)
            for (id in listOf(expected.generation, expected.context.id, operationId)) {
                output.writeLong(id.mostSignificantBits); output.writeLong(id.leastSignificantBits)
            }
            output.writeLong(expected.epoch); output.writeLong(expected.revision)
            output.writeLong(expected.selectedCount)
            output.writeInt(specification.size); output.write(specification)
            output.writeUTF(action.name)
            gameId?.let { output.writeLong(it.mostSignificantBits); output.writeLong(it.leastSignificantBits) }
            identityLinkRevision?.let(output::writeLong)
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}

/** Historical IDs remain in the draft when their current release identity is missing or has changed. */
enum class LibrarySelectionIdentity { Current, Missing, Relinked }
/** The originally selected release and a read-only observation of its current identity. */
data class LibrarySelectedGame(val gameId: UUID, val identityLinkRevision: Long, val identity: LibrarySelectionIdentity)
/** Continue only the exact same committed draft, ordered by stable game UUID. */
data class LibrarySelectionCursor(val snapshot: LibrarySelectionSnapshot, val afterGameId: UUID)
/** A bounded draft page. Missing/relinked targets remain selected until an explicit edit. */
data class LibrarySelectionPage(val snapshot: LibrarySelectionSnapshot, val games: List<LibrarySelectedGame>,
    val next: LibrarySelectionCursor?)

/** Durable acknowledges a current persisted receipt; uncertain replies retain the original operation identity. */
sealed interface LibrarySelectionResult {
    /** The exact committed draft edit is still current. */
    data class Durable(val snapshot: LibrarySelectionSnapshot, val operationId: UUID) : LibrarySelectionResult
    /** The caller's generation or draft snapshot no longer owns a write. */
    data class Conflict(val current: LibrarySelectionSnapshot?) : LibrarySelectionResult
    /** This operation was recorded, but another explicit draft edit followed it. */
    data class Superseded(val current: LibrarySelectionSnapshot) : LibrarySelectionResult
    /** COMMIT acknowledgment could not be established; resolve the same operation. */
    data class Unknown(val operationId: UUID) : LibrarySelectionResult
    /** The command does not satisfy the bounded draft protocol. */
    data object InvalidCommand : LibrarySelectionResult
    /** The operation UUID already names a different payload/context. */
    data object OperationIdReused : LibrarySelectionResult
    /** A new selection no longer names the same live canonical release. */
    data object IdentityChanged : LibrarySelectionResult
    /** New draft storage would exceed its accounted limit; existing work is retained. */
    data object Capacity : LibrarySelectionResult
    /** A monotonic draft or receipt revision cannot advance safely. */
    data object RevisionExhausted : LibrarySelectionResult
}

/** Durable, paged selection drafts share the existing writer; they never change a game's Favorite or hidden state. */
class LibrarySelections internal constructor(private val store: DurableStore) {
    /** Missing is a known empty draft only after a successful atomic read; read failures propagate. */
    suspend fun read(context: LibrarySelectionContext): LibrarySelectionSnapshot {
        context.encoded()
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> LibrarySelectionRows.snapshot(this, meta, context) }
    }

    /** The count and visible ticks must describe one draft, even while another page commits. */
    suspend fun readVisible(
        context: LibrarySelectionContext,
        ids: List<UUID>,
    ): Pair<LibrarySelectionSnapshot, Set<UUID>> {
        context.encoded()
        require(ids.size <= 144 && ids.distinct().size == ids.size)
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta ->
            val draft = LibrarySelectionRows.snapshot(this, meta, context)
            draft to LibrarySelectionCopyRows.visible(this, meta, draft, ids)
        }
    }

    /** Exact generation/revision-bound keyset paging, with at most48 targets and one lookahead in memory. */
    suspend fun page(expected: LibrarySelectionSnapshot, after: LibrarySelectionCursor? = null): LibrarySelectionPage {
        expected.context.encoded()
        require(after == null || after.snapshot == expected)
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> LibrarySelectionRows.page(this, meta, expected, after?.afterGameId) }
    }

    /** Compare the displayed draft before mutation; an admitted transaction retains normal store durability. */
    suspend fun edit(command: LibrarySelectionCommand): LibrarySelectionResult = applyCommand(command, mutate = true)

    /** Read the exact persisted acknowledgment without replaying the command. */
    suspend fun resolve(command: LibrarySelectionCommand): LibrarySelectionResult = applyCommand(command, mutate = false)

    /** Membership for at most three visible48-card pages, compared to the exact inspected draft. */
    suspend fun visible(expected: LibrarySelectionSnapshot, ids: List<UUID>): Set<UUID> {
        expected.context.encoded()
        require(ids.size <= 144 && ids.distinct().size == ids.size)
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> LibrarySelectionCopyRows.visible(this, meta, expected, ids) }
    }

    /** Invalidation is a hint only. Consumers re-read the exact context and snapshot. */
    fun hints(): kotlinx.coroutines.flow.Flow<Unit> = store.librarySelectionHints()

    suspend fun copy(command: LibrarySelectionCopy): LibrarySelectionResult = copyCommand(command, true)
    suspend fun resolve(command: LibrarySelectionCopy): LibrarySelectionResult = copyCommand(command, false)

    private suspend fun copyCommand(command: LibrarySelectionCopy, mutate: Boolean): LibrarySelectionResult {
        val digest = try { command.digest() } catch (_: IllegalArgumentException) { return LibrarySelectionResult.InvalidCommand }
        currentCoroutineContext().ensureActive()
        return try {
            if (mutate) store.callerBoundTransaction { meta -> LibrarySelectionCopyRows.copy(this, meta, command, digest, true) }
            else store.assetTransaction { meta -> LibrarySelectionCopyRows.copy(this, meta, command, digest, false) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { LibrarySelectionResult.Unknown(command.operationId) }
    }

    private suspend fun applyCommand(command: LibrarySelectionCommand, mutate: Boolean): LibrarySelectionResult {
        val digest = try { command.digest() } catch (_: IllegalArgumentException) {
            return LibrarySelectionResult.InvalidCommand
        }
        currentCoroutineContext().ensureActive()
        return try {
            if (mutate) store.callerBoundTransaction { meta -> LibrarySelectionRows.edit(this, meta, command, digest) }
            else store.assetTransaction { meta -> LibrarySelectionRows.resolve(this, meta, command, digest) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The exception cannot establish whether COMMIT took effect. Resolve this same operation before retry.
            LibrarySelectionResult.Unknown(command.operationId)
        }
    }
}
