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
import android.content.Intent
import android.os.Process
import android.os.UserManager
import androidx.core.net.toUri
import com.goldenageretro.launcher.apps.PlatformAndroidGameStartPort
import com.goldenageretro.launcher.keys.SteamLauncher
import com.goldenageretro.launcher.shortcuts.GameShortcut
import com.goldenageretro.launcher.shortcuts.GameShortcuts
import com.goldenageretro.persistence.GameProviderCommand
import com.goldenageretro.persistence.GameProviders
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.MixedLaunchChoiceCommand
import com.goldenageretro.persistence.MixedLaunchChoices
import com.goldenageretro.persistence.MixedLaunchChoiceWrite
import com.goldenageretro.persistence.ProviderAction
import com.goldenageretro.persistence.ProviderPreferenceRead
import com.goldenageretro.persistence.ProviderReadStamp
import com.goldenageretro.persistence.ProviderTargetCursor
import com.goldenageretro.persistence.ProviderTargetView
import com.goldenageretro.persistence.ProviderTargetsRead
import com.goldenageretro.persistence.ProviderWrite
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_PROVIDER_PLAY_TARGETS = 128
private const val MAX_PROVIDER_PLAY_LABEL = 256

/** One exact observed target. Catalog presence and a successful start request never certify gameplay. */
internal data class ProviderPlayOption(val view: ProviderTargetView, val label: String,
    val choice: ProviderPlayChoice?, val available: Boolean)

/** A bounded coherent target/preference read, never a live authorization. */
internal class ProviderPlayOptions(val stamp: ProviderReadStamp, val gameId: UUID, val identity: Long?,
    options: List<ProviderPlayOption>, val preferred: UUID?, val revision: Long, val ask: Boolean,
    val outdated: Boolean = false, val localExpected: LaunchChoiceSnapshot? = null) {
    val options: List<ProviderPlayOption> = Collections.unmodifiableList(ArrayList(options))

    fun command(option: ProviderPlayOption, ask: Boolean): GameProviderCommand? {
        val link = identity
        return if (link != null && option.available && options.any { it === option }) {
            GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(), System.currentTimeMillis(),
                ProviderAction.Choose(gameId, link, if (ask) null else option.view.target.targetId, revision))
        } else null
    }

    fun matchesCommand(option: ProviderPlayOption,
        command: GameProviderCommand): Boolean {
        val action = command.action as? ProviderAction.Choose ?: return false
        return options.any { it === option } && option.available &&
            command.generation == stamp.generation &&
            command.epoch == stamp.epoch && action.gameId == gameId &&
            action.identityLinkRevision == identity && action.expectedRevision == revision &&
            (action.targetId == null || action.targetId == option.view.target.targetId)
    }

    fun samePreference(other: ProviderPlayOptions): Boolean = stamp == other.stamp && revision == other.revision &&
        preferred == other.preferred

    fun sameTargets(other: ProviderPlayOptions): Boolean = gameId == other.gameId && identity == other.identity &&
        options.map { it.view } == other.options.map { it.view }
}

/** One acknowledged choice plus its exact explicit selection; each authorization can dispatch at most once. */
internal class ProviderPlaySaved(val command: GameProviderCommand, val receipt: ProviderWrite.Durable,
    val shown: ProviderPlayOptions, val option: ProviderPlayOption) {
    private val consumed = AtomicBoolean(false)
    fun consume(): Boolean = consumed.compareAndSet(false, true)
}

internal sealed interface ProviderPlaySave {
    data class Saved(val value: ProviderPlaySaved) : ProviderPlaySave
    data object SavedNotSent : ProviderPlaySave
    data object Changed : ProviderPlaySave
    data object Unknown : ProviderPlaySave
}

/** Existing provider commands/receipts; no schema, private source or external launch writes. */
internal class ProviderPlayWithStore(context: Context) {
    private val app = context.applicationContext
    private val android = PlatformAndroidGameStartPort(app)

    /** Cheap coherent presence check; pure local callers keep their existing local preference owner. */
    suspend fun retained(gameId: UUID): Boolean? = guarded {
        val owner = GameProviders.open(app)
        val page = owner.targets(gameId) as? ProviderTargetsRead.Ready ?: return@guarded null
        val policy = preference(owner, gameId, TargetPages(page.stamp, page.currentIdentityLinkRevision, page.items))
            ?: return@guarded null
        page.items.isNotEmpty() || policy.revision > 0
    }

    suspend fun read(gameId: UUID, localExpected: LaunchChoiceSnapshot? = null): ProviderPlayOptions? = guarded {
        val providers = GameProviders.open(app)
        val page = targetPages(providers, gameId) ?: return@guarded null
        val policy = preference(providers, gameId, page) ?: return@guarded null
        val serial = app.getSystemService(UserManager::class.java)?.getSerialNumberForUser(Process.myUserHandle())
        val options = page.rows.map { view ->
            val exact = ProviderPlayChoices.choose(listOf(view.target), view.target.targetId, serial)
            val choice = exact.takeUnless { it == ProviderPlayChoice.Elsewhere || it == ProviderPlayChoice.NoProvider }
            val eligible = page.identity != null && choice != null && available(choice)
            ProviderPlayOption(view, label(view), choice, eligible)
        }
        if (localExpected != null && (localExpected.gameId != gameId.toString() ||
                localExpected.generation != page.stamp.generation || localExpected.epoch != page.stamp.epoch ||
                GameLaunches.open(app).preferences().read(gameId.toString(), localExpected.platformId) != localExpected))
            return@guarded null
        ProviderPlayOptions(page.stamp, gameId, page.identity, options, policy.target, policy.revision,
            policy.revision > 0 && policy.target == null, policy.outdated, localExpected)
    }

    private data class TargetPages(val stamp: ProviderReadStamp, val identity: Long?,
        val rows: List<ProviderTargetView>)

    private suspend fun targetPages(providers: GameProviders, gameId: UUID): TargetPages? {
        val rows = ArrayList<ProviderTargetView>()
        var cursor: ProviderTargetCursor? = null
        var first: ProviderTargetsRead.Ready? = null
        var valid = true
        do {
            val page = providers.targets(gameId, cursor) as? ProviderTargetsRead.Ready
            if (page == null) valid = false else {
                if (first == null) first = page
                val same = page.stamp == first.stamp &&
                    page.currentIdentityLinkRevision == first.currentIdentityLinkRevision
                valid = same && rows.size + page.items.size <= MAX_PROVIDER_PLAY_TARGETS
                if (valid) { rows.addAll(page.items); cursor = page.next }
            }
        } while (valid && cursor != null)
        return if (valid) first?.let { TargetPages(it.stamp, it.currentIdentityLinkRevision, rows) } else null
    }

    private suspend fun preference(providers: GameProviders, gameId: UUID, page: TargetPages): ProviderPlayPolicy? =
        providerPlayPolicy(providers.preference(gameId), page.stamp, page.identity)

    suspend fun choose(shown: ProviderPlayOptions, option: ProviderPlayOption,
        command: GameProviderCommand): ProviderPlaySave = guarded {
        if (!shown.matchesCommand(option, command)) return@guarded ProviderPlaySave.Changed
        val current = read(shown.gameId) ?: return@guarded ProviderPlaySave.Unknown
        val stillAvailable = current.options.any { it.view == option.view && it.available }
        if (!shown.samePreference(current) || !shown.sameTargets(current) || !stillAvailable) {
            return@guarded ProviderPlaySave.Changed
        }
        val result = if (shown.localExpected == null) GameProviders.open(app).execute(command) else {
            when (val combined = MixedLaunchChoices.open(app).choose(
                MixedLaunchChoiceCommand(command, shown.localExpected))) {
                is MixedLaunchChoiceWrite.Durable -> combined.provider
                is MixedLaunchChoiceWrite.Unknown -> return@guarded ProviderPlaySave.Unknown
                else -> return@guarded ProviderPlaySave.Changed
            }
        }
        if (result !is ProviderWrite.Durable) return@guarded ProviderPlaySave.Changed
        verify(shown, option, command, result)
    } ?: ProviderPlaySave.Unknown

    /** An uncertain write is resolved by its receipt only; this path never executes its command again. */
    suspend fun resolve(shown: ProviderPlayOptions, option: ProviderPlayOption,
        command: GameProviderCommand): ProviderPlaySave = guarded {
        if (!shown.matchesCommand(option, command)) return@guarded ProviderPlaySave.Changed
        if (shown.localExpected != null) {
            return@guarded when (MixedLaunchChoices.open(app).resolve(MixedLaunchChoiceCommand(command, shown.localExpected))) {
                is MixedLaunchChoiceWrite.Durable -> ProviderPlaySave.SavedNotSent
                is MixedLaunchChoiceWrite.Unknown -> ProviderPlaySave.Unknown
                else -> ProviderPlaySave.Changed
            }
        }
        GameProviders.open(app).receipt(command) ?: return@guarded ProviderPlaySave.Unknown
        ProviderPlaySave.SavedNotSent
    } ?: ProviderPlaySave.Unknown

    suspend fun current(saved: ProviderPlaySaved): Boolean = guarded {
        if (!acknowledged(saved.shown, saved.command, saved.receipt)) return@guarded false
        val now = read(saved.shown.gameId, saved.shown.localExpected) ?: return@guarded false
        val action = saved.command.action as? ProviderAction.Choose ?: return@guarded false
        saved.shown.sameTargets(now) && now.stamp.generation == saved.command.generation &&
            now.stamp.epoch == saved.command.epoch && now.revision == saved.receipt.revision &&
            now.preferred == action.targetId && now.options.any { it.view == saved.option.view && it.available }
    } ?: false

    private suspend fun verify(shown: ProviderPlayOptions, option: ProviderPlayOption,
        command: GameProviderCommand, receipt: ProviderWrite.Durable): ProviderPlaySave {
        if (!acknowledged(shown, command, receipt)) return if (shown.localExpected != null)
            ProviderPlaySave.SavedNotSent else ProviderPlaySave.Unknown
        val saved = ProviderPlaySaved(command, receipt, shown, option)
        return if (current(saved)) ProviderPlaySave.Saved(saved) else ProviderPlaySave.SavedNotSent
    }

    private suspend fun acknowledged(shown: ProviderPlayOptions, command: GameProviderCommand,
        receipt: ProviderWrite.Durable): Boolean = if (shown.localExpected == null)
        GameProviders.open(app).receipt(command) == receipt else {
            val result = MixedLaunchChoices.open(app).resolve(MixedLaunchChoiceCommand(command, shown.localExpected))
            result is MixedLaunchChoiceWrite.Durable && result.provider == receipt
        }

    private fun available(choice: ProviderPlayChoice): Boolean = try {
        when (choice) {
            is ProviderPlayChoice.Android -> android.startable(choice.locator)
            // Exactly this shortcut, asked of Android: any app may pin one (X360 Mobile's on the Thor), not only the
            // apps whose shortcuts are offered for adding, which judged every other kept shortcut unavailable (INV-627).
            is ProviderPlayChoice.Shortcut -> GameShortcuts.exists(app,
                GameShortcut(choice.locator.packageName, choice.locator.shortcutId, choice.locator.userSerial, ""))
            is ProviderPlayChoice.Steam -> Intent(Intent.ACTION_VIEW, "steam://run/${choice.locator.appId}".toUri())
                .resolveActivity(app.packageManager) != null ||
                app.packageManager.getLaunchIntentForPackage(SteamLauncher.STEAM_LINK) != null
            is ProviderPlayChoice.Moonlight -> com.goldenageretro.launcher.shortcuts.MoonlightStarts.startable(app, choice.locator)
            else -> false
        }
    } catch (_: RuntimeException) { false }

    private fun label(view: ProviderTargetView): String {
        val target = view.target
        if (target.locator is com.goldenageretro.persistence.providers.LocalGameLocator)
            return app.getString(R.string.mixed855_local_copy)
        val packageName = when (val locator = target.locator) {
            is com.goldenageretro.persistence.providers.AndroidGameLocator -> locator.packageName
            is com.goldenageretro.persistence.providers.AppShortcutLocator -> locator.packageName
            else -> null
        }
        val appLabel = packageName?.let { name ->
            try { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(name, 0)).toString() }
            catch (_: android.content.pm.PackageManager.NameNotFoundException) { name }
            catch (_: RuntimeException) { name }
        }
        return GameTitles.clean(appLabel ?: target.instance.label).take(MAX_PROVIDER_PLAY_LABEL)
    }

    private suspend fun <T> guarded(action: suspend () -> T): T? = withContext(Dispatchers.IO) {
        try { action() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
}

internal sealed interface ProviderPlayWithState {
    data object Loading : ProviderPlayWithState
    data class Ready(val choices: ProviderPlayOptions, val hideLocal: Boolean = false) : ProviderPlayWithState
    data class Review(val choices: ProviderPlayOptions, val option: ProviderPlayOption,
        val ask: Boolean) : ProviderPlayWithState
    data class Saving(val choices: ProviderPlayOptions, val option: ProviderPlayOption,
        val command: GameProviderCommand) : ProviderPlayWithState
    data class Failed(val pending: Saving) : ProviderPlayWithState
    data object Changed : ProviderPlayWithState
    data object Unavailable : ProviderPlayWithState
    data class SavedNotSent(val refusal: Int? = null) : ProviderPlayWithState
}

/** Builds only an explicit current review or receipt check, never a replay of an uncertain write. */
internal fun ProviderPlayWithState.pending(resolveOnly: Boolean): ProviderPlayWithState.Saving? = when {
    resolveOnly -> (this as? ProviderPlayWithState.Failed)?.pending
    this is ProviderPlayWithState.Review -> choices.command(option, ask)?.let {
        ProviderPlayWithState.Saving(choices, option, it)
    }
    else -> null
}

/** A retained old identity never blocks a new explicit choice or authorizes automatic dispatch. */
internal data class ProviderPlayPolicy(val target: UUID?, val revision: Long, val outdated: Boolean)

internal fun providerPlayPolicy(read: ProviderPreferenceRead, stamp: ProviderReadStamp,
    identity: Long?): ProviderPlayPolicy? = when (read) {
    is ProviderPreferenceRead.Absent -> if (read.stamp == stamp && read.currentIdentityLinkRevision == identity)
        ProviderPlayPolicy(null, 0, false) else null
    is ProviderPreferenceRead.Ready -> read.view.let { view ->
        if (view.stamp == stamp && view.currentIdentityLinkRevision == identity)
            ProviderPlayPolicy(view.targetId, view.choiceRevision, view.identityLinkRevision != identity) else null
    }
}
