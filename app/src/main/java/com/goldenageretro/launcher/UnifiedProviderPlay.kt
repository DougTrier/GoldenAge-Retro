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
import androidx.annotation.StringRes
import com.goldenageretro.launcher.apps.AndroidGameRefusal
import com.goldenageretro.launcher.apps.AndroidGameStart
import com.goldenageretro.launcher.apps.AndroidGameStarts
import com.goldenageretro.launcher.apps.PlatformAndroidGameStartPort
import com.goldenageretro.launcher.keys.SteamLauncher
import com.goldenageretro.launcher.keys.SteamStart
import com.goldenageretro.launcher.shortcuts.GameShortcut
import com.goldenageretro.launcher.shortcuts.GameShortcuts
import com.goldenageretro.launcher.shortcuts.ShortcutStart
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.AppShortcutLocator
import com.goldenageretro.persistence.providers.GameProviderTarget
import com.goldenageretro.persistence.providers.SteamLibraryLocator
import java.util.UUID

/** Which of a provider-only game's targets Play starts (step 4 of docs/plans/UNIFIED-LIBRARY-UI.md). */
internal sealed interface ProviderPlayChoice {
    data class Android(val locator: AndroidGameLocator) : ProviderPlayChoice

    /** A kept app shortcut, started only as its app defined it (step 5). */
    data class Shortcut(val locator: AppShortcutLocator) : ProviderPlayChoice

    /** An owned Steam game, started through Steam's own link or Steam Link (step 5). */
    data class Steam(val locator: SteamLibraryLocator) : ProviderPlayChoice

    /** A paired Sunshine host's title, started through Moonlight (baseline 1147, INV-836). */
    data class Moonlight(val locator: com.goldenageretro.persistence.providers.MoonlightGameLocator) : ProviderPlayChoice

    /** The game has no provider target: it is a local game with no system yet, as before. */
    data object NoProvider : ProviderPlayChoice

    /** Its targets start from their own app's page (another provider, or more than one copy in this profile). */
    data object Elsewhere : ProviderPlayChoice
}

internal object ProviderPlayChoices {
    /**
     * The person's remembered provider choice first, when Goldenage can start it here (an Android game, a kept
     * shortcut or an owned Steam game). An unavailable remembered target is never substituted (INV-148).
     * Without a remembered choice, only the one such copy in this profile is eligible (INV-501),
     * and with several copies here nothing is guessed.
     */
    fun choose(targets: List<GameProviderTarget>, preferred: UUID?, currentUserSerial: Long?): ProviderPlayChoice {
        if (targets.isEmpty()) return ProviderPlayChoice.NoProvider
        if (preferred != null) {
            return startable(targets.firstOrNull { it.targetId == preferred }, currentUserSerial)
                ?: ProviderPlayChoice.Elsewhere
        }
        return targets.mapNotNull { startable(it, currentUserSerial) }.singleOrNull() ?: ProviderPlayChoice.Elsewhere
    }

    private fun startable(target: GameProviderTarget?, currentUserSerial: Long?): ProviderPlayChoice? =
        when (val locator = target?.locator) {
            is AndroidGameLocator ->
                locator.takeIf { it.userSerial == currentUserSerial }?.let { ProviderPlayChoice.Android(it) }
            is AppShortcutLocator ->
                locator.takeIf { it.userSerial == currentUserSerial }?.let { ProviderPlayChoice.Shortcut(it) }
            is SteamLibraryLocator ->
                locator.takeIf { it.userSerial == currentUserSerial }?.let { ProviderPlayChoice.Steam(it) }
            // A host's title by its verified numeric ID only; a name alone is never sent (INV-836).
            is com.goldenageretro.persistence.providers.MoonlightGameLocator ->
                locator.takeIf { it.app is com.goldenageretro.persistence.providers.MoonlightApplication.VerifiedId }
                    ?.let { ProviderPlayChoice.Moonlight(it) }
            else -> null
        }
}

/** What Play on a provider-only card did. Sent means only that Android accepted the request (INV-18). */
internal sealed interface UnifiedProviderStart {
    data object Sent : UnifiedProviderStart
    data object NoProvider : UnifiedProviderStart
    data object Elsewhere : UnifiedProviderStart
    data class NeedsChoice(val choices: ProviderPlayOptions) : UnifiedProviderStart
    data object Unavailable : UnifiedProviderStart
    data class Refused(val reason: AndroidGameRefusal) : UnifiedProviderStart

    /** A kept shortcut or Steam game: [text] says what happened in its own page's words. */
    data class Said(@StringRes val text: Int) : UnifiedProviderStart

    /** Goldenage was no longer in front, so nothing was started and nothing is said. */
    data object NotInFront : UnifiedProviderStart
}

/** What the Library and its search say after Play on a provider game; null says nothing (a handoff, or not in front). */
@StringRes
internal fun UnifiedProviderStart.text(): Int? = when (this) {
    UnifiedProviderStart.Sent, UnifiedProviderStart.NotInFront -> null
    UnifiedProviderStart.NoProvider -> R.string.launch_needs_system
    UnifiedProviderStart.Elsewhere -> R.string.unified_play_elsewhere
    is UnifiedProviderStart.NeedsChoice -> R.string.provider847_choose
    UnifiedProviderStart.Unavailable -> R.string.provider847_unreadable
    is UnifiedProviderStart.Refused -> com.goldenageretro.launcher.apps.refusalText(reason)
    is UnifiedProviderStart.Said -> text
}

/**
 * Play on a card the unified Library shows with no local file (step 4): its provider target read from the store, then
 * started through the same checks as the Android page ([AndroidGameStarts], INV-501). A refusal is the provider's, said
 * in its own words, never ours (INV-177).
 */
internal class UnifiedProviderPlay(context: Context, private val inFront: () -> Boolean) {
    private val app = context.applicationContext
    private val starts = AndroidGameStarts(PlatformAndroidGameStartPort(app), inFront)

    private val choices = ProviderPlayWithStore(app)

    suspend fun options(gameId: UUID): ProviderPlayOptions? = choices.read(gameId)

    suspend fun start(gameId: UUID, ownsInput: () -> Boolean = { true }): UnifiedProviderStart =
        startRead(gameId, ownsInput, null)

    /** A mixed Play must not replace the exact canonical choice observed by its current press. */
    suspend fun startCurrent(gameId: UUID, shown: ProviderPlayOptions,
        ownsInput: () -> Boolean): UnifiedProviderStart = startRead(gameId, ownsInput, shown)

    private suspend fun startRead(gameId: UUID, ownsInput: () -> Boolean,
        shown: ProviderPlayOptions?): UnifiedProviderStart {
        if (!inFront() || !ownsInput()) return UnifiedProviderStart.NotInFront
        val snapshot = choices.read(gameId, shown?.localExpected)
        return when {
            !inFront() || !ownsInput() -> UnifiedProviderStart.NotInFront
            snapshot == null -> UnifiedProviderStart.Unavailable
            shown != null && (!shown.samePreference(snapshot) || !shown.sameTargets(snapshot)) -> UnifiedProviderStart.Unavailable
            snapshot.options.isEmpty() -> UnifiedProviderStart.NoProvider
            snapshot.ask || snapshot.outdated -> UnifiedProviderStart.NeedsChoice(snapshot)
            else -> {
                val exact = if (snapshot.preferred == null) snapshot.options.filter { it.available }.singleOrNull()
                    else snapshot.options.singleOrNull { it.view.target.targetId == snapshot.preferred && it.available }
                if (exact == null) UnifiedProviderStart.NeedsChoice(snapshot) else send(exact.choice, ownsInput)
            }
        }
    }

    suspend fun startSelected(saved: ProviderPlaySaved, ownsInput: () -> Boolean): UnifiedProviderStart {
        if (!inFront() || !ownsInput() || !saved.consume()) return UnifiedProviderStart.NotInFront
        return if (choices.current(saved)) send(saved.option.choice, ownsInput) else UnifiedProviderStart.Unavailable
    }

    private fun send(choice: ProviderPlayChoice?, ownsInput: () -> Boolean): UnifiedProviderStart {
        if (!inFront() || !ownsInput()) return UnifiedProviderStart.NotInFront
        return when (choice) {
            ProviderPlayChoice.NoProvider -> UnifiedProviderStart.NoProvider
            ProviderPlayChoice.Elsewhere, null -> UnifiedProviderStart.Elsewhere
            is ProviderPlayChoice.Android -> when (val started = starts.start(choice.locator)) {
                AndroidGameStart.HandoffSent -> UnifiedProviderStart.Sent
                is AndroidGameStart.Refused -> UnifiedProviderStart.Refused(started.reason)
            }
            is ProviderPlayChoice.Shortcut -> shortcut(choice.locator)
            is ProviderPlayChoice.Steam -> steam(choice.locator)
            is ProviderPlayChoice.Moonlight -> moonlight(choice.locator)
        }
    }

    /** Moonlight's own entry point for the title; what it says when it cannot is Moonlight's or the pairing's. */
    private fun moonlight(locator: com.goldenageretro.persistence.providers.MoonlightGameLocator): UnifiedProviderStart {
        if (!inFront()) return UnifiedProviderStart.NotInFront
        return when (com.goldenageretro.launcher.shortcuts.MoonlightStarts.start(app, locator)) {
            com.goldenageretro.launcher.shortcuts.MoonlightStart.Sent -> UnifiedProviderStart.Sent
            com.goldenageretro.launcher.shortcuts.MoonlightStart.NoMoonlight -> UnifiedProviderStart.Said(R.string.moonlight1147_no_app)
            com.goldenageretro.launcher.shortcuts.MoonlightStart.NoHost -> UnifiedProviderStart.Said(R.string.moonlight1147_no_host)
            com.goldenageretro.launcher.shortcuts.MoonlightStart.Refused -> UnifiedProviderStart.Said(R.string.moonlight1147_refused)
        }
    }

    /** Only from a press while Goldenage is in front, as on the Android page; the label is not needed to start it. */
    private fun shortcut(locator: AppShortcutLocator): UnifiedProviderStart {
        if (!inFront()) return UnifiedProviderStart.NotInFront
        val kept = GameShortcut(locator.packageName, locator.shortcutId, locator.userSerial, "")
        return when (GameShortcuts.start(app, kept)) {
            ShortcutStart.Sent -> UnifiedProviderStart.Sent
            ShortcutStart.NotHome -> UnifiedProviderStart.Said(R.string.shortcuts_not_home)
            ShortcutStart.Gone -> UnifiedProviderStart.Said(R.string.shortcuts_gone)
            ShortcutStart.Refused -> UnifiedProviderStart.Said(R.string.shortcuts_refused)
        }
    }

    /** As on the Steam page: Steam's own link, else Steam Link opened to its library, said plainly. */
    private fun steam(locator: SteamLibraryLocator): UnifiedProviderStart {
        if (!inFront()) return UnifiedProviderStart.NotInFront
        return when (SteamLauncher.start(app, locator.appId)) {
            SteamStart.Sent -> UnifiedProviderStart.Sent
            SteamStart.OpenedSteamLink -> UnifiedProviderStart.Said(R.string.steam_opened_link)
            SteamStart.NoSteamApp -> UnifiedProviderStart.Said(R.string.steam_no_app)
        }
    }

}
