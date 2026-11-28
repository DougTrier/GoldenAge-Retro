/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.GameProviderCommand
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.MixedLaunchChoiceCommand
import com.goldenageretro.persistence.MixedLaunchChoices
import com.goldenageretro.persistence.MixedLaunchChoiceWrite
import com.goldenageretro.persistence.ProviderAction
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.LocalGameLocator
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A route family, never a dispatch authorization or inferred availability. */
internal enum class MixedRouteFamily { Local, Provider, Choose, Unavailable }

/** Pure-local policy stays local; a retained canonical choice always wins over legacy emulator settings. */
internal fun mixedRouteFamily(shown: ProviderPlayOptions): MixedRouteFamily {
    val local = shown.localExpected ?: return MixedRouteFamily.Unavailable
    if (shown.identity == null || shown.outdated) return MixedRouteFamily.Choose
    if (shown.ask) return MixedRouteFamily.Choose
    shown.preferred?.let { preferred ->
        val target = shown.options.singleOrNull { it.view.target.targetId == preferred }?.view?.target
            ?: return MixedRouteFamily.Choose
        val locator = target.locator
        return if (locator is LocalGameLocator) {
            if (locator.contentSetId == shown.gameId) MixedRouteFamily.Local else MixedRouteFamily.Choose
        } else MixedRouteFamily.Provider
    }
    if (shown.options.none { it.view.target.locator.kind != GameProviderKind.LOCAL }) return MixedRouteFamily.Local
    return if (local.game.routeId != null && !local.askEveryTime) MixedRouteFamily.Local else MixedRouteFamily.Choose
}

internal sealed interface MixedRouteRead {
    data object LocalOnly : MixedRouteRead
    data object Unavailable : MixedRouteRead
    data class Shared(val choices: ProviderPlayOptions) : MixedRouteRead
}

/** One read/save boundary shared by mixed Library and Voice routes; no storage writes occur while reading. */
internal class MixedGameRoutes(context: Context) {
    private val app = context.applicationContext
    private val providers = ProviderPlayWithStore(app)

    /** Provider identity exists only for canonical UUIDs; every other local ID still faces the old source guards. */
    suspend fun lookup(gameId: String, platform: String): MixedRouteRead {
        val game = try { UUID.fromString(gameId).takeIf { it.toString() == gameId } }
            catch (_: IllegalArgumentException) { null }
        if (game == null) return MixedRouteRead.LocalOnly
        return when (providers.retained(game)) {
            null -> MixedRouteRead.Unavailable
            false -> MixedRouteRead.LocalOnly
            true -> read(game, platform)?.let { MixedRouteRead.Shared(it) } ?: MixedRouteRead.Unavailable
        }
    }

    suspend fun read(game: UUID, platform: String): ProviderPlayOptions? = guarded {
        val local = GameLaunches.open(app).preferences().read(game.toString(), platform)
        providers.read(game, local)
    }

    /** A fresh Play still owns this exact family and local policy at the launcher's final dispatch fence. */
    suspend fun currentLocal(shown: ProviderPlayOptions): Boolean = guarded {
        val expected = shown.localExpected ?: return@guarded false
        val now = read(shown.gameId, expected.platformId) ?: return@guarded false
        now.localExpected == expected && now.identity == shown.identity && now.revision == shown.revision &&
            now.preferred == shown.preferred && mixedRouteFamily(now) == MixedRouteFamily.Local
    } ?: false

    fun localCommand(shown: ProviderPlayOptions, local: LaunchChoiceCommand): MixedLaunchChoiceCommand? {
        val identity = shown.identity ?: return null
        if (shown.localExpected != local.expected || shown.gameId.toString() != local.expected.gameId) return null
        val target = if (local.askEveryTime == true) null else MixedLaunchChoices.localTarget(shown.gameId)
        val command = GameProviderCommand(shown.stamp.generation, shown.stamp.epoch, local.operationId,
            System.currentTimeMillis(), ProviderAction.Choose(shown.gameId, identity, target, shown.revision))
        return MixedLaunchChoiceCommand(command, local.expected, local)
    }

    suspend fun saveLocal(command: MixedLaunchChoiceCommand, resolveOnly: Boolean): LaunchChoiceResult {
        val local = command.local ?: return LaunchChoiceResult.InvalidCommand
        return guarded {
            val owner = MixedLaunchChoices.open(app)
            when (val result = if (resolveOnly) owner.resolve(command) else owner.choose(command)) {
                is MixedLaunchChoiceWrite.Durable -> result.local ?: LaunchChoiceResult.Unknown(local.operationId)
                MixedLaunchChoiceWrite.InvalidCommand -> LaunchChoiceResult.InvalidCommand
                MixedLaunchChoiceWrite.OperationIdReused -> LaunchChoiceResult.OperationIdReused
                is MixedLaunchChoiceWrite.Unknown -> LaunchChoiceResult.Unknown(local.operationId)
                else -> LaunchChoiceResult.Superseded(GameLaunches.open(app).preferences()
                    .read(local.expected.gameId, local.expected.platformId))
            }
        } ?: LaunchChoiceResult.Unknown(local.operationId)
    }

    suspend fun current(command: MixedLaunchChoiceCommand): Boolean = guarded {
        val result = MixedLaunchChoices.open(app).resolve(command)
        result is MixedLaunchChoiceWrite.Durable && result.local != null
    } ?: false

    private suspend fun <T> guarded(block: suspend () -> T): T? = withContext(Dispatchers.IO) {
        try { block() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
}
