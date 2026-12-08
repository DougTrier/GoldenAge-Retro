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

/** A durable route preference, including a retained revision when the route has been cleared (baseline264). */
data class LaunchPreference(val routeId: String?, val routeFingerprint: String?, val askEveryTime: Boolean?,
    val revision: Long)

/** One atomic read of both scopes; the exact revisions shown to a chooser own its later write. */
data class LaunchChoiceSnapshot(val generation: UUID, val epoch: Long, val gameId: String, val platformId: String,
    val browseId: UUID, val browseRevision: Long, val game: LaunchPreference, val system: LaunchPreference) {
    /** A per-game route outranks the system default; clearing never invents a replacement. */
    val desired: LaunchPreference get() = if (game.routeId != null) game else system
    /** An explicit game preference overrides the system's Ask setting; otherwise it is inherited. */
    val askEveryTime: Boolean get() = game.askEveryTime ?: system.askEveryTime ?: false
}

/** Selecting System sets its default and explicitly returns this game to that default in one transaction. */
enum class LaunchChoiceScope { Game, System }

/** The unchanged operation ID must be retained when resolving an uncertain save; never retry with a fresh ID. */
data class LaunchChoiceCommand(val operationId: UUID, val expected: LaunchChoiceSnapshot, val scope: LaunchChoiceScope,
    val routeId: String?, val routeFingerprint: String?, val askEveryTime: Boolean?) {
    internal fun digest(): String {
        // A malformed command is refused as InvalidCommand, never with the projection's own exception (INV-489).
        require(LibraryProjectionQueries.canonicalUuid(expected.gameId))
        require(expected.platformId == SearchLibrary.canonicalSystem(expected.platformId))
        require(expected.platformId.matches(Regex("[a-z0-9][a-z0-9-]{0,127}")))
        require(expected.epoch > 0 && expected.browseRevision > 0 && expected.game.revision >= 0 && expected.system.revision >= 0)
        require(routeId == null && routeFingerprint == null ||
            routeId != null && routeId.length in 1..64 && routeId.all { it.isLetterOrDigit() || it in "._:-" } &&
            routeFingerprint?.matches(Regex("[0-9a-f]{64}")) == true)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            fun text(value: String) {
                val encoded = value.toByteArray(Charsets.UTF_8)
                output.writeInt(encoded.size); output.write(encoded)
            }
            output.writeInt(1)
            text(expected.generation.toString()); output.writeLong(expected.epoch)
            text(expected.gameId); text(expected.platformId)
            text(expected.browseId.toString()); output.writeLong(expected.browseRevision)
            output.writeLong(expected.game.revision); output.writeLong(expected.system.revision)
            text(scope.name); text(routeId ?: ""); text(routeFingerprint ?: "")
            output.writeByte(when (askEveryTime) { null -> 0; false -> 1; true -> 2 })
        }
        check(bytes.size() <= 1024)
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Durable is current, not merely a historical successful write; every other outcome forbids automatic dispatch. */
sealed interface LaunchChoiceResult {
    data class Durable(val snapshot: LaunchChoiceSnapshot, val operationId: UUID) : LaunchChoiceResult
    data class Conflict(val current: LaunchChoiceSnapshot) : LaunchChoiceResult
    data class Superseded(val current: LaunchChoiceSnapshot) : LaunchChoiceResult
    data class Unknown(val operationId: UUID) : LaunchChoiceResult
    data object InvalidCommand : LaunchChoiceResult
    data object OperationIdReused : LaunchChoiceResult
    data object RevisionExhausted : LaunchChoiceResult
}

/**
 * Game/system choices share the existing durable store. A cleared choice retains its revision; a stale or repeated
 * prompt cannot turn an old choice into a newer one. The bounded receipt resolves ambiguous commit acknowledgment.
 */
class LaunchPreferences internal constructor(private val store: DurableStore) {
    /** Read an existing operation's acknowledgment without replaying or creating a write. */
    suspend fun resolve(command: LaunchChoiceCommand): LaunchChoiceResult {
        val digest = try { command.digest() } catch (_: IllegalArgumentException) {
            return LaunchChoiceResult.InvalidCommand
        }
        currentCoroutineContext().ensureActive()
        return try {
            store.assetTransaction { meta -> LaunchChoiceRows.resolve(this, meta, command, digest) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LaunchChoiceResult.Unknown(command.operationId)
        }
    }
    /** No missing preference is fabricated from a failed read; ordinary failures propagate to the typed UI reader. */
    suspend fun read(gameId: String, platformId: String): LaunchChoiceSnapshot {
        LibraryProjectionQueries.requireCanonicalUuid(gameId)
        val canonical = SearchLibrary.canonicalSystem(platformId)
        require(canonical.matches(Regex("[a-z0-9][a-z0-9-]{0,127}")))
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> LaunchChoiceRows.snapshot(this, meta, gameId, canonical) }
    }

    /**
     * The choices a Needs review trial reads (IMP-32.22, INV-796): for [platformId], the system being tried, with no
     * game choice (that belongs to the game's library system) and only that system's default. Read only.
     */
    suspend fun readForTrial(gameId: String, platformId: String): LaunchChoiceSnapshot {
        LibraryProjectionQueries.requireCanonicalUuid(gameId)
        val canonical = SearchLibrary.canonicalSystem(platformId)
        require(canonical.matches(Regex("[a-z0-9][a-z0-9-]{0,127}")))
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> LaunchChoiceRows.snapshot(this, meta, gameId, canonical, trial = true) }
    }

    /** Compare the rendered revisions before BEGIN-owned writes; accepted store work keeps its usual durability. */
    suspend fun choose(command: LaunchChoiceCommand): LaunchChoiceResult {
        val digest = try { command.digest() } catch (_: IllegalArgumentException) {
            return LaunchChoiceResult.InvalidCommand
        }
        currentCoroutineContext().ensureActive()
        return try {
            store.callerBoundTransaction { meta -> LaunchChoiceRows.choose(this, meta, command, digest) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An exception cannot prove COMMIT rolled back. Keep the operation identity for exact resolution.
            LaunchChoiceResult.Unknown(command.operationId)
        }
    }

    /** Read all saved per-system default routes (keyed by canonical platformId). */
    suspend fun allSystemDefaults(): Map<String, LaunchPreference> {
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { LaunchChoiceRows.allSystemDefaults(this) }
    }

    /** Durably set (or clear when [routeId] is null) a system's default emulator route. */
    suspend fun setSystemDefault(platformId: String, routeId: String?, routeFingerprint: String?): Boolean {
        val canonical = SearchLibrary.canonicalSystem(platformId)
        if (!canonical.matches(Regex("[a-z0-9][a-z0-9-]{0,127}"))) return false
        if (routeId == null && routeFingerprint != null) return false
        if (routeId != null && (routeId.length !in 1..64 || !routeId.all { it.isLetterOrDigit() || it in "._:-" } ||
                routeFingerprint?.matches(Regex("[0-9a-f]{64}")) != true)) return false
        currentCoroutineContext().ensureActive()
        return try {
            store.callerBoundTransaction {
                LaunchChoiceRows.setSystemDefault(this, canonical, routeId, routeFingerprint)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }
}
