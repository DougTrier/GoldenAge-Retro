/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchChoiceResult
import java.util.Collections
import java.util.UUID

/** A blocking condition that applies to the platform, independent of one game's file. */
internal enum class PlatformLaunchProblem { NoEmulator, CoreMissing, NoRoute }

internal fun platformLaunchProblem(hasUsableRoute: Boolean, unresolved: Boolean, missingCore: Boolean,
    hasDeclaredRoute: Boolean): PlatformLaunchProblem? = when {
    hasUsableRoute || unresolved -> null
    missingCore -> PlatformLaunchProblem.CoreMissing
    !hasDeclaredRoute -> PlatformLaunchProblem.NoRoute
    else -> PlatformLaunchProblem.NoEmulator
}

/**
 * Why a complete route read asks for a choice; no inferred missing-emulator message from an unchosen list (264).
 * [ChosenCannotOpen]: the recorded route is installed but its emulator cannot open this game's file type (baseline 498).
 */
internal enum class RouteChoiceReason { Unchosen, Current, SingleEmulator, AskEveryTime, ChosenMissing, InstallationChanged, ChosenCannotOpen }

/**
 * Routes are already in catalog order and filtered for the game, installed activity and available core.
 * INV-ONB-10: Auto-defaults when a single package is installed OR when a single clearly recommended
 * route exists alongside non-recommended alternatives (always overridable via Play with...).
 */
internal fun automaticEmulatorDefault(options: List<RouteOption>): RouteOption? {
    val first = options.firstOrNull() ?: return null
    if (options.all { it.packageName == first.packageName && it.fingerprint != null }) return first
    return options.filter { it.recommended && it.fingerprint != null }.singleOrNull()
}

/**
 * Installed [emulators] left out because they cannot open this game's [extension] (INV-395), or, when [encrypted],
 * because this file is an encrypted 3DS game they refuse (INV-742); names are presentation only.
 */
internal data class FormatRefusal(val extension: String, val emulators: List<String>, val encrypted: Boolean = false)

/** Keep the exact admitted command with its acknowledgment; dispatch rechecks the stored receipt read-only. */
internal data class RouteConfirmation(val command: LaunchChoiceCommand, val saved: LaunchChoiceResult.Durable)

/**
 * The immutable read offered by one chooser. Its exact option objects and durable revisions own a later command;
 * labels are presentation only. A fingerprint detects installation/contract drift, never launch qualification.
 */
internal class RouteChoices internal constructor(val preferences: LaunchChoiceSnapshot, offered: List<RouteOption>,
    val reason: RouteChoiceReason, val coreInventoryUnknown: Boolean = false, val missingCores: Boolean = false,
    coreAccessRequests: List<RetroArchCoreAccessRequest> = emptyList(), val formatRefusal: FormatRefusal? = null,
    /** The RetroArch builds whose cores cannot be checked yet, by label (INV-622); presentation only. */
    val unknownCoresIn: List<String> = emptyList(),
    /** The RetroArch routes whose core is not installed, "build · core" (INV-622); presentation only. */
    val missingCoresIn: List<String> = emptyList(),
    val platformProblem: PlatformLaunchProblem? = null) {
    val options: List<RouteOption> = Collections.unmodifiableList(ArrayList(offered))
    val automaticDefault: RouteOption? get() = if (reason == RouteChoiceReason.SingleEmulator) {
        automaticEmulatorDefault(options)
    } else null

    /** Play, Controls and optional setup use the same installed route, including user-added cores. */
    val directPlayOption: RouteOption? get() {
        if (preferences.askEveryTime) return null
        val candidate = when (reason) {
            RouteChoiceReason.Current -> options.singleOrNull { it.current }
            RouteChoiceReason.SingleEmulator -> automaticEmulatorDefault(options)
            else -> null
        }
        return candidate?.takeIf { !it.fingerprint.isNullOrBlank() && it.packageName.isNotBlank() }
    }

    /** A first choice or a replacement for a missing system default applies to the platform. */
    val initialScope: LaunchChoiceScope get() = when {
        preferences.game.routeId != null || preferences.askEveryTime -> LaunchChoiceScope.Game
        preferences.system.routeId == null || reason == RouteChoiceReason.ChosenMissing ||
            reason == RouteChoiceReason.InstallationChanged -> LaunchChoiceScope.System
        else -> LaunchChoiceScope.Game
    }
    /** Exact prepared access requests, not available routes or permission grants (281). */
    val coreAccessRequests: List<RetroArchCoreAccessRequest> = Collections.unmodifiableList(ArrayList(coreAccessRequests))

    /** Capture once on explicit confirmation; retain this command, including its operation ID, for uncertain Retry. */
    fun command(option: RouteOption, scope: LaunchChoiceScope, askEveryTime: Boolean,
        operationId: UUID = UUID.randomUUID()): LaunchChoiceCommand? {
        if (options.none { it === option } || option.fingerprint == null) return null
        return LaunchChoiceCommand(operationId, preferences, scope, option.routeId, option.fingerprint, askEveryTime)
    }
}
