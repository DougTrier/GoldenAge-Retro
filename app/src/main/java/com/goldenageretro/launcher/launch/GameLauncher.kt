/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.provider.DocumentsContract
import com.goldenageretro.launcher.storage.GameCopies
import com.goldenageretro.launcher.storage.keptCopiesOffered
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LaunchRequest
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.SearchLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** What happened to one press. Only [Sent] reached an emulator, and it means sent, never "playing" (INV-18). */
internal sealed interface LaunchOutcome {
    /**
     * Android accepted the start. [returnRecorded] false means the journal did not acknowledge the dispatch, so the
     * return from this game may not be restored; the emulator did not refuse anything (baseline 249).
     */
    data class Sent(val emulator: String, val returnRecorded: Boolean = true) : LaunchOutcome
    /** [format] is the file type no offered emulator can open, for [Reason.UnsupportedFormat] only (baseline 498). */
    /** [emulator] names the emulator; for [Reason.CoreMissing], the RetroArch builds and cores not installed. */
    data class Refused(val reason: Reason, val emulator: String? = null, val format: String? = null,
        val platformProblem: PlatformLaunchProblem? = null) : LaunchOutcome
    /** No game was sent or journal prepared; the exact current chooser must receive a new explicit confirmation. */
    data class NeedsChoice(val choices: RouteChoices) : LaunchOutcome
    /** Another launch is already being sent; this press does nothing (INV-11 to INV-17). */
    data object Busy : LaunchOutcome

    enum class Reason {
        NoEmulator, NotInLibrary, FolderUnavailable, EmulatorRefused, NeedsDeviceStorage, NeedsTitleFolder,
        NeedsPs3Folder, NeedsPandaLibrary, NeedsConvertedJava, NeedsEmulatorPackage, NeedsSymbianLaunchFile,
        NeedsJavaJar,
        CoreMissing, CoreUnknown, Unavailable, UnsupportedFormat, TimedOut, FileMissing, Incomplete, NeedsNativeTarget,
        GraphicsPaused, BiosMissing, Encrypted,
        /** The game's network share does not answer and no copy is kept (INV-830). */
        ShareAway }
}

internal sealed interface OptionsOutcome {
    data class Ready(val choices: RouteChoices) : OptionsOutcome {
        val options: List<RouteOption> get() = choices.options
    }
    data object Unavailable : OptionsOutcome
}

/** One emulator a game can be played with: its route, its name as installed, and whether it is the game's current one. */
internal data class RouteOption(val routeId: String, val label: String, val current: Boolean, val fingerprint: String? = null,
    val recommended: Boolean = false, val packageName: String = routeId)

/** A game to launch: its stable identity and system, captured when it was chosen. */
internal data class LaunchTarget(val gameId: String, val platformId: String)

/**
 * Starts one game in its emulator (IMPLEMENTATION-BASELINE-52). The launch is recorded durably before dispatch, sent
 * through the emulator's public route in our own task, and every failure is caught here: nothing an emulator does, and
 * nothing that goes wrong on the way, can crash the launcher or be reported as anything but what it was (INV-177).
 * Which press may send, and when, is decided by [LaunchOwnership] (baseline 249).
 */
internal class GameLauncher(
    private val context: Context,
    private val launches: GameLaunches,
    // Test hooks only: the real package manager and startActivity by default.
    private val installedVersion: (String) -> String? = { packageVersion(context, it) },
    private val start: (Intent) -> Unit = { startWithPath(context, it) },
    // The person's own apps and cores for a system follow the ones Goldenage knows (IMP-32.10, baseline 1090).
    private val routes: (String) -> List<EmulatorRoute> = {
        EmulatorRoutes.installedSystem(context, it) + CustomRoutes.forSystem(context, it)
    },
    private val now: () -> Long = System::currentTimeMillis,
    private val sourceOf: suspend (String) -> LaunchSource = { launches.source(it) },
    private val choiceOf: suspend (String) -> String? = { launches.choice(it) },
    private val later: (Long, () -> Unit) -> Unit = { delay, send -> Handler(Looper.getMainLooper()).postDelayed(send, delay) },
    private val installationIdentity: (String) -> String? = { packageIdentity(context, it) },
    private val entryPointAvailable: (EmulatorRoute) -> Boolean = EmulatorAvailability(context)::entryPoint,
    private val corePresence: suspend (EmulatorRoute) -> CorePresence = RetroArchCoreInventory(context)::inspect,
    private val prepareCoreAccess: suspend (String) -> RetroArchCoreAccessRequest? = RetroArchCoreAccess(context)::prepare,
    // Read-only fixture seam; production always reads the same durable launch-choice store.
    private val readPreferences: suspend (String, String) -> LaunchChoiceSnapshot = { game, system ->
        launches.preferences().read(game, system)
    },
    // A Needs review trial's read (INV-796): the tried system's default only; a fixture gives it explicitly.
    private val readTrialPreferences: suspend (String, String) -> LaunchChoiceSnapshot = { game, system ->
        launches.preferences().readForTrial(game, system)
    },
    // Play history (baseline497): told of acknowledged dispatches and returns only after they are decided; never consulted.
    private val sessions: PlaySessions? = null,
    // Read-only fixture seam beside [readPreferences]; production always resolves a confirmed choice in the same store.
    private val resolveChoice: (suspend (LaunchChoiceCommand) -> LaunchChoiceResult)? = null,
    // Test hooks only: the clock and budget that bound getting a game ready (baseline 503, INV-419).
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val preparationBudgetMs: Long = PREPARATION_BUDGET_MS,
    // Whether Goldenage itself still holds read access to a game's folder (INV-418); a fixture gives it explicitly.
    private val holdsAccess: (String) -> Boolean = { tree -> holdsFolderAccess(context, tree) },
    // Whether the game's file is still there: true, false (missing) or null (not known; never blocks a send).
    private val documentExists: (String, String) -> Boolean? = { tree, doc -> documentPresent(context, tree, doc) },
    // Whether a game is on one of the person's network shares (baseline 1141); no network is touched to say so.
    private val shareGame: (String, String) -> Boolean = { tree, doc -> networkShareGame(context, tree, doc) },
    // Whether that share's server answers now; a missing file is still an answer (baseline 1141).
    private val shareAnswers: (String, String) -> Boolean = { tree, doc -> networkShareAnswers(context, tree, doc) },
    // A kept copy of a network game to send instead of its original, or null for the original (baseline 613, INV-531);
    // never one in 1.33.0.0, where kept copies are not offered.
    private val copyFor: (String, String, String, Boolean?) -> Pair<String, String>? = keptCopyProof(context),
    // Whether the kept copy chosen for this press is still the one whose bytes were verified (Codex re-audit 8).
    private val copyUnchanged: (String, Pair<String, String>) -> Boolean = { game, copy ->
        GameCopies.unchangedSinceVerified(context, game, copy.first, copy.second)
    },
    // The arrangement's games screen for this game on two screens, or null to keep the caller's (IMP-05.02). Production
    // passes GameScreens; the default keeps every existing start, and its test hooks, exactly as they were.
    private val gamesScreen: suspend (String, String) -> Int? = { _, _ -> null },
    private val startOn: (Intent, Int) -> Unit = { intent, display -> startWithPath(context, intent, preferred = display) },
    // A bundled graphics observation that pauses Play for this route, build and GPU (IMP-04.02); never by default.
    private val graphicsPause: suspend (EmulatorRoute) -> Boolean = { false },
    /** Which BIOS files are in RetroArch's chosen system folder; null when none is chosen or it cannot be read (INV-630). */
    private val biosFiles: suspend (List<String>) -> Set<String>? = { RetroArchSystemFolder.present(context, it) },
    /** A store game's ID read from its small ID file, or null when it is not one (baseline 1082). */
    private val storeIdOf: (Uri) -> String? = { StoreIds.read(context.contentResolver, it) },
    /** A disc's own product number from the start of its file, for a route that finds a game by it (INV-800). */
    private val gameCodeOf: (Uri) -> String? = { GameCodes.read(context.contentResolver, it) },
    /** Where each launch's report is kept for seven days (IMP-32.20, INV-782); none by default, so tests are unchanged. */
    private val reports: LaunchReports? = null,
    /** A small explicit native descriptor, read under the same deadline as other launch preparation. */
    private val nativeTargetOf: (Uri) -> String? = { ScummVmTargets.read(context.contentResolver, it) },
    /** Read-only native-library seams; production uses the current grants and complete file bytes. */
    private val convertedJavaOf: suspend (String, String, Uri) -> ConvertedJavaGames.Target? = { pkg, identity, uri ->
        ConvertedJavaGames.resolve(context, pkg, identity, uri) },
    private val convertedJavaCurrent: suspend (ConvertedJavaGames.Target) -> Boolean = {
        ConvertedJavaGames.matches(context, it) },
) {
    private val preferences = launches.preferences()
    private suspend fun resolve(command: LaunchChoiceCommand): LaunchChoiceResult =
        resolveChoice?.invoke(command) ?: preferences.resolve(command)

    /** Where a read runs apart from its caller, so a read that cannot be interrupted never holds the launch (INV-419). */
    private val reads = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * [block] on the IO lane, waited for at most until [deadline]. A provider or store read may block its thread and
     * ignore cancellation (a cancelled withContext still waits for it), so the wait is on its answer: past the deadline
     * the read is cancelled and left to end on its own, its answer discarded, and [PreparationTimeout] is thrown.
     */
    private suspend fun <T> bounded(deadline: Long, block: suspend () -> T): T {
        val left = deadline - elapsed()
        if (left <= 0) throw PreparationTimeout()
        val read = reads.async { block() }
        try {
            // Wrapped: a read may answer null (no proof, no choice), which must never read as the bound having passed.
            return (withTimeoutOrNull(left) { Answer(read.await()) } ?: throw PreparationTimeout()).value
        } finally {
            if (!read.isCompleted) read.cancel()
        }
    }

    private class Answer<T>(val value: T)

    /**
     * [block] within a network share's answer time and the press's own budget, or null when it did not answer in time
     * (INV-830): a switched-off server can hold a read for its whole socket timeout, longer than the press.
     */
    private suspend fun <T> briefly(deadline: Long, block: suspend () -> T): Answer<T>? =
        withTimeoutOrNull(minOf(SHARE_ANSWER_MS, deadline - elapsed()).coerceAtLeast(1)) { Answer(bounded(deadline, block)) }

    /** Getting a game ready passed its budget; nothing was sent. Not a cancellation: the press itself still ends normally. */
    private class PreparationTimeout : Exception()
    private data class CurrentPress(val ticket: LaunchTicket, val caller: Job?)
    private val currentPress = AtomicReference<CurrentPress?>(null)

    /**
     * A UI stop/disposal may retire this instance's pending unsent request. False means Android already accepted it;
     * its acknowledgment and bounded handoff must finish. Never retires another instance or claims a game is running.
     */
    fun retireBeforeDispatch(): Boolean {
        val press = currentPress.get() ?: return true
        if (!LaunchOwnership.retireBeforeDispatch(press.ticket)) return false
        press.caller?.cancel()
        return true
    }

    /**
     * Sends the current remembered game/system route, or the sole available route. Multiple unchosen routes, Ask,
     * and missing/changed desired installations return NeedsChoice before any send. An explicit [routeId] requires
     * the current guarded [confirmation] receipt; a bare route ID never bypasses the chooser (INV-148; baseline264).
     *
     * Stages are reported where they happened (baseline 249): anything before Android accepted the start is a refusal
     * of this press, and its prepared record is closed while this press still owns it; once Android accepted the start
     * the game was sent, and a journal failure only makes [LaunchOutcome.Sent.returnRecorded] false. Cancellation always
     * propagates and retires this press, leaving a prepared record as the truthful abandoned startup it is.
     */
    suspend fun launch(target: LaunchTarget, returnSurface: String, returnQuery: String?, routeId: String? = null,
        confirmation: RouteConfirmation? = null, ownsInput: () -> Boolean = { true }): LaunchOutcome =
        launchAuthorized(target, returnSurface, returnQuery, routeId, confirmation, ownsInput, null)

    /**
     * A trial from Needs review (IMP-32.22, INV-796): [target]'s platform is the system the person is trying, not the
     * library's, and nothing is saved, neither the system nor an emulator choice. [routeId] names the installed emulator
     * the person picked when several play that system; without one, the system's one installed or already chosen
     * emulator is used, or the choices come back as [LaunchOutcome.NeedsChoice]. Every other check of a launch runs as
     * ever: the file, the emulator and its version, the file type, BIOS, the hand-off.
     */
    suspend fun trial(target: LaunchTarget, routeId: String? = null, ownsInput: () -> Boolean = { true }): LaunchOutcome =
        launchAuthorized(target, RETURN_TRIAL, null, routeId, null, ownsInput, null, trial = true)

    /** A mixed route also rechecks its canonical target at the existing final, bounded dispatch fence. */
    suspend fun launchCanonical(target: LaunchTarget, returnSurface: String, returnQuery: String?,
        canonicalCurrent: suspend () -> Boolean, routeId: String? = null, confirmation: RouteConfirmation? = null,
        ownsInput: () -> Boolean = { true }): LaunchOutcome =
        launchAuthorized(target, returnSurface, returnQuery, routeId, confirmation, ownsInput, canonicalCurrent)

    /** What one press checked and sent, for its report (INV-782). */
    private class Trace {
        var title: String? = null
        var packageName: String? = null
        var route: String? = null
        var version: String? = null
        var sent: String? = null
        var launchId: String? = null
        /** The emulator named so far, for a refusal after a time-out or failure. */
        var emulator: String? = null
    }

    /**
     * Every launch that was handed over or refused leaves a report saying which (IMP-32.20, INV-782; Doug, 2026-11-04:
     * "GoldenAge Retro must always be able to demonstrate whether a launch failure occurred before or after emulator
     * handoff"). A busy press or an open chooser launched nothing and leaves none. Writing it never changes the outcome.
     */
    private suspend fun launchAuthorized(target: LaunchTarget, returnSurface: String, returnQuery: String?, routeId: String?,
        confirmation: RouteConfirmation?, ownsInput: () -> Boolean, canonicalCurrent: (suspend () -> Boolean)?,
        trial: Boolean = false): LaunchOutcome {
        val trace = Trace()
        val ticket = LaunchOwnership.admit() ?: return LaunchOutcome.Busy
        val caller = currentCoroutineContext()[Job]
        val press = CurrentPress(ticket, caller)
        currentPress.set(press)
        try {
            val outcome = launchTraced(target, returnSurface, returnQuery, routeId, confirmation, ownsInput,
                canonicalCurrent, trace, press, trial)
            report(target, outcome, trace)
            return outcome
        } finally {
            currentPress.compareAndSet(press, null)
            LaunchOwnership.release(ticket)
        }
    }

    private suspend fun report(target: LaunchTarget, outcome: LaunchOutcome, trace: Trace) {
        val reports = reports ?: return
        val system = SearchLibrary.canonicalSystem(target.platformId)
        val report = when (outcome) {
            is LaunchOutcome.Sent -> LaunchReport(LaunchReports.newId(), target.gameId, system, trace.title, now(), true, null,
                null, outcome.emulator, trace.packageName, trace.version, trace.route, trace.sent, trace.launchId)
            is LaunchOutcome.Refused -> LaunchReport(LaunchReports.newId(), target.gameId, system, trace.title, now(), false,
                outcome.reason.name, outcome.format, outcome.emulator, trace.packageName, trace.version, trace.route, trace.sent,
                trace.launchId)
            else -> return
        }
        try {
            withContext(NonCancellable + Dispatchers.IO) { reports.write(report) }
        } catch (_: Exception) { }
    }

    private suspend fun launchTraced(target: LaunchTarget, returnSurface: String, returnQuery: String?, routeId: String?,
        confirmation: RouteConfirmation?, ownsInput: () -> Boolean, canonicalCurrent: (suspend () -> Boolean)?,
        trace: Trace, press: CurrentPress, trial: Boolean): LaunchOutcome {
        val ticket = press.ticket
        val caller = press.caller
        var record: LaunchRecord? = null
        // Set inside the Main block the moment start returns, before anything else can cancel or fail (baseline 249).
        var accepted = false
        var returnRecorded = false
        return try {
            // Getting the game ready is bounded; a read that never answers ends the press as timed out (INV-419).
            val deadline = elapsed() + preparationBudgetMs
            val checked = when (val step = prepare(target, routeId, confirmation, trace, trial, deadline)) {
                is LaunchPreparation.Stopped -> return step.outcome
                is LaunchPreparation.Ready -> step
            }
            val system = checked.system
            val source = checked.source
            val ready = checked.ready
            val choices = checked.choices
            val option = checked.option
            val route = checked.route
            val name = checked.name
            val version = checked.version
            val intent = checked.outgoingIntent
            // Durable before dispatch: the app may be killed while the game runs, and the return must never relaunch it.
            val prepared = bounded(deadline) {
                launches.prepare(LaunchRequest(target.gameId, system, route.packageName, version, route.id, returnSurface, returnQuery), now())
            }
            record = prepared
            trace.launchId = prepared.launchId
            // The emulator recorded is the one sent: an update or removal while preparing refuses without dispatch.
            if (installedVersion(route.packageName) != version) {
                closePrepared(ticket, prepared, UNAVAILABLE)
                return LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator, name)
            }
            // On two screens the game goes to the arrangement's games screen, or the library's when its own order is
            // swapped (IMP-05.02); a read that cannot answer keeps the caller's screen, as before. Read before the
            // last check, so nothing waits between that check and the start (Codex release re-audit 8).
            val screen = bounded(deadline) { gamesScreen(target.gameId, system) }
            // The game's file and folder as they are now, read once with the route's proof: a change since the press
            // was prepared is said as what happened to the storage, never as an emulator to choose (Codex release
            // re-audit 7; the pre-release sweep before re-audit 13).
            var sourceNow: LaunchSource? = null
            val dispatchProof = bounded(deadline) {
                val proof = inspectRoute(route).proof
                val current = sourceOf(target.gameId)
                sourceNow = current
                if (proof?.fingerprint == option.fingerprint && current == source &&
                    (if (trial) readTrialPreferences else readPreferences)(target.gameId, system) == choices.preferences &&
                    (confirmation == null || resolve(confirmation.command) == confirmation.saved) &&
                    (canonicalCurrent == null || canonicalCurrent()) &&
                    (checked.convertedJava == null || convertedJavaCurrent(checked.convertedJava))) proof else null
            }
            if (dispatchProof == null) {
                closePrepared(ticket, prepared, UNAVAILABLE)
                val moved = sourceNow
                if (moved != null && moved != source) return storageChanged(moved)
                return LaunchOutcome.NeedsChoice(bounded(deadline) { currentChoices(target, trial) })
            }
            // The screen observer is registered before the reading at dispatch that it must cover.
            sessions?.prepare()
            // A kept copy sent is still the one whose bytes were verified, checked off the main thread, where the copy
            // record and storage are never read (Codex release re-audits 8, 9 and 10). No press carries one in
            // 1.33.0.0, where kept copies are not offered (keptCopiesOffered).
            val copyWithdrawn =
                checked.keptCopy?.let { copy -> !bounded(deadline) { copyUnchanged(target.gameId, copy) } } == true
            // The last check is on the main thread, at the send itself (INV-12, INV-13).
            var installed = false
            try {
                withContext(Dispatchers.Main) {
                    installed = ownsInput() && matchesInstallation(route, dispatchProof)
                    if (installed && !copyWithdrawn && LaunchOwnership.startIfCurrent(ticket, caller, repeat = false) {
                            if (screen != null) startOn(intent, screen) else start(intent)
                        }) accepted = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ActivityNotFoundException) {
                closePrepared(ticket, prepared, REFUSED)
                return LaunchOutcome.Refused(LaunchOutcome.Reason.EmulatorRefused, name)
            } catch (_: SecurityException) {
                // Android raises the same exception when the sender lacks the read grant it passes on, so the emulator
                // is named only while Goldenage still holds the folder (INV-418).
                val ours = !holdsAccess(ready.treeUri)
                closePrepared(ticket, prepared, if (ours) UNAVAILABLE else REFUSED)
                return if (ours) LaunchOutcome.Refused(LaunchOutcome.Reason.FolderUnavailable)
                    else LaunchOutcome.Refused(LaunchOutcome.Reason.EmulatorRefused, name)
            }
            if (copyWithdrawn && installed) {
                // Nothing sent: an away original is refused as away; a reachable one plays on the next press.
                closePrepared(ticket, prepared, UNAVAILABLE)
                return if (checked.copyNeeded) LaunchOutcome.Refused(
                    if (shareGame(ready.treeUri, ready.documentId)) LaunchOutcome.Reason.ShareAway
                    else LaunchOutcome.Reason.FolderUnavailable)
                else LaunchOutcome.Refused(LaunchOutcome.Reason.Unavailable)
            }
            if (!accepted) {
                // A retired input/window cannot send; cancellation propagates, otherwise close this unsent preparation.
                currentCoroutineContext().ensureActive()
                closePrepared(ticket, prepared, UNAVAILABLE)
                return LaunchOutcome.Refused(LaunchOutcome.Reason.Unavailable, name)
            }
            // Android accepted the start: from here the game was sent, whatever the prepared or scheduler does.
            val sentAt = sessions?.now()
            returnRecorded = try {
                withContext(Dispatchers.IO) { launches.dispatched(prepared.launchId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            // A session starts only at a dispatch the prepared acknowledged, so its return can end it (INV-34).
            if (returnRecorded && sentAt != null) {
                sessions.started(prepared.launchId, target.gameId, system, ready.title, route.packageName, sentAt)
            }
            // The return's notice names this game (INV-770); memory only.
            if (returnRecorded) StillOpenNotice.sent(prepared.launchId, ready.title)
            // RetroArch 1.22 and later closes itself when a different game arrives while one runs, and expects the front-end
            // to send the game again (its source: "exit cleanly and let launcher restart us"). The same request is sent once
            // more: RetroArch ignores it when it is already running this game, and starts it when it has just closed
            // (EMULATOR-CONTRACTS.md; INV-183). Nothing is ever killed. Only an acknowledged dispatch is repeated: an
            // unrecorded one is never sent again (baseline 249).
            if (returnRecorded && route.handoff is Handoff.RetroArchCore && RetroArchVersion.relaunches(version)) {
                scheduleRepeat(ticket, caller, route, version, target.gameId, source, checked.keptCopy, intent,
                    choices.preferences, checked.fingerprint, trial, screen)
            }
            LaunchOutcome.Sent(name, returnRecorded)
        } catch (cancelled: CancellationException) {
            LaunchOwnership.retire(ticket)
            throw cancelled
        } catch (_: PreparationTimeout) {
            // Nothing was sent. A record prepared before the bound stays preparing and the next launch abandons it
            // (baseline 249); closing it here could wait on the same store that did not answer.
            LaunchOutcome.Refused(LaunchOutcome.Reason.TimedOut, trace.emulator)
        } catch (_: Exception) {
            val sentTo = trace.emulator
            if (accepted && sentTo != null) {
                // Already sent: an unexpected failure afterwards never becomes a refusal or a second transition.
                LaunchOutcome.Sent(sentTo, returnRecorded)
            } else {
                // Anything else on the way: the launcher stays up and says so; a prepared record is closed, never replayed.
                record?.let { closePrepared(ticket, it, UNAVAILABLE) }
                LaunchOutcome.Refused(LaunchOutcome.Reason.Unavailable, trace.emulator)
            }
        }
    }

    /**
     * Everything a press checks before anything is prepared (baselines 249, 617, 622; INV-418, INV-419, INV-541,
     * INV-630, INV-796, INV-830): the game's file and folder, its share, its system, the emulator chosen or the
     * choices, the route's installed proof, the request, the version, a graphics pause and the BIOS. It reads only,
     * within [deadline], and either stops the press with its outcome or hands [launchTraced] what it sends.
     */
    private suspend fun prepare(target: LaunchTarget, routeId: String?, confirmation: RouteConfirmation?,
        trace: Trace, trial: Boolean, deadline: Long): LaunchPreparation {
        val system = SearchLibrary.canonicalSystem(target.platformId)
        val source = bounded(deadline) { sourceOf(target.gameId) }
        // A copy the person showed once never plays in this game's place (baseline 622 is off in 1.33.0.0: Doug,
        // 2026-11-25, after Codex's seventh release re-audit). A game whose folder cannot be read is refused as such;
        // unhiding the copy in the Library's Hidden view brings it back to be played as itself.
        // The kept copy found because the original is away: it is the one sent, never looked up again (Codex
        // re-audit 8).
        var awayCopy: Pair<String, String>? = null
        val ready = when (source) {
            is LaunchSource.Ready -> source
            LaunchSource.NotInLibrary -> return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.NotInLibrary))
            LaunchSource.FolderUnavailable -> return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.FolderUnavailable))
            // A share that is away would play from a verified copy kept on this device (baseline 617; not in 1.33.0.0,
            // where [copyFor] finds none), or is refused as before. The Library's own record still names the game's
            // system, checked below as ever.
            is LaunchSource.FolderAway -> {
                awayCopy = bounded(deadline) { copyFor(target.gameId, source.treeUri, source.documentId, null) }
                if (awayCopy == null) {
                    return stop(LaunchOutcome.Refused(
                        if (shareGame(source.treeUri, source.documentId)) LaunchOutcome.Reason.ShareAway
                        else LaunchOutcome.Reason.FolderUnavailable))
                } else LaunchSource.Ready(source.treeUri, source.documentId, source.title, source.platformId)
            }
            LaunchSource.Incomplete -> return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.Incomplete))
            LaunchSource.Unavailable -> return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.Unavailable))
        }
        // The game's current classification must still be the system it was chosen under: a missing or changed
        // platform is never remapped or sent to another system's route.
        // Goldenage's own access to the folder comes first: without it the send would fail as the emulator's fault
        // (INV-418), and nothing is prepared.
        if (!bounded(deadline) { holdsAccess(ready.treeUri) }) {
            return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.FolderUnavailable))
        }
        // A file moved or deleted since the last scan is said as such, before anything is prepared (INV-418).
        // An away share is not asked: its provider can hold a read past the whole budget, and it is known away.
        // A network share switched off since the scan is not known away: it answered "missing", so Play said the file
        // was gone and never used the kept copy (the Thor, 2026-11-05). Its server gets a short time to answer; one
        // that does not is away, and is refused as out of reach (INV-830); a kept copy would play instead, not in
        // 1.33.0.0.
        val onShare = source !is LaunchSource.FolderAway && shareGame(ready.treeUri, ready.documentId)
        val checked = when {
            source is LaunchSource.FolderAway -> Answer(null)
            onShare -> briefly(deadline) { documentExists(ready.treeUri, ready.documentId) }
            else -> Answer(bounded(deadline) { documentExists(ready.treeUri, ready.documentId) })
        }
        val shareAway = onShare && checked?.value != true &&
            briefly(deadline) { shareAnswers(ready.treeUri, ready.documentId) }?.value != true
        if (shareAway) {
            awayCopy = bounded(deadline) { copyFor(target.gameId, ready.treeUri, ready.documentId, null) }
                ?: return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.ShareAway))
        }
        val present = if (shareAway) null else checked?.value
        if (present == false) {
            return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.FileMissing))
        }
        trace.title = ready.title
        // A trial is sent under the system the person is trying (INV-796); any other launch only under the library's.
        if (!trial) {
            val currentPlatform = ready.platformId
                ?: return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.Unavailable))
            if (SearchLibrary.canonicalSystem(currentPlatform) != system) {
                return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.Unavailable))
            }
        }
        val choices = bounded(deadline) { currentChoices(target, trial) }
        if (choices.options.isEmpty()) {
            val refusal = choices.formatRefusal
            return stop(when {
                // RetroArch's cores come first: granting access or installing a core can make the game playable
                // as it is, without changing the player's file. When Goldenage can ask for that access, Play opens
                // Play with, whose Verify cores asks for it: a refusal alone was a dead end (Oct 27 run; INV-621).
                choices.coreInventoryUnknown && choices.coreAccessRequests.isNotEmpty() ->
                    LaunchOutcome.NeedsChoice(choices)
                choices.coreInventoryUnknown -> LaunchOutcome.Refused(LaunchOutcome.Reason.CoreUnknown)
                // Which core is missing is said, "build · core" (INV-842), so the person knows what to install.
                choices.missingCores -> LaunchOutcome.Refused(LaunchOutcome.Reason.CoreMissing,
                    choices.missingCoresIn.joinToString(", ").ifEmpty { null }, platformProblem = choices.platformProblem)
                // Installed emulators that cannot open this file type were left out; said before anything is
                // prepared, with the next step (INV-13, INV-395).
                refusal != null -> LaunchOutcome.Refused(
                    if (refusal.encrypted) LaunchOutcome.Reason.Encrypted else LaunchOutcome.Reason.UnsupportedFormat,
                    refusal.emulators.joinToString(", "), refusal.extension)
                else -> LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator, platformProblem = choices.platformProblem)
            })
        }
        val option = if (trial && routeId != null) {
            // The emulator the person picked for this trial, as installed now; no choice is saved (INV-796).
            choices.options.singleOrNull { it.routeId == routeId } ?: return stop(LaunchOutcome.NeedsChoice(choices))
        } else if (routeId != null) {
            val confirmed = confirmation ?: return stop(LaunchOutcome.NeedsChoice(choices))
            val durable = confirmed.saved
            if (confirmed.command.operationId != durable.operationId ||
                confirmed.command.expected.gameId != target.gameId || confirmed.command.expected.platformId != system ||
                durable.snapshot != choices.preferences || durable.snapshot.desired.routeId != routeId ||
                bounded(deadline) { resolve(confirmed.command) } != durable) {
                return stop(LaunchOutcome.NeedsChoice(choices))
            }
            choices.options.singleOrNull { it.routeId == routeId && it.current }
                ?: return stop(LaunchOutcome.NeedsChoice(choices))
        } else when (choices.reason) {
            RouteChoiceReason.Current -> choices.options.singleOrNull { it.current }
            RouteChoiceReason.SingleEmulator -> choices.automaticDefault
            else -> return stop(LaunchOutcome.NeedsChoice(choices))
        } ?: return stop(LaunchOutcome.NeedsChoice(choices))
        if (option.fingerprint == null) return stop(LaunchOutcome.NeedsChoice(choices))
        val route = routes(system).singleOrNull { it.id == option.routeId && system in it.systems }
            ?: return stop(LaunchOutcome.NeedsChoice(choices))
        val name = label(route.packageName)
        trace.emulator = name
        trace.packageName = route.packageName
        trace.route = route.id
        // A network game's kept copy goes in its place while the original is unchanged or out of reach (baseline 613).
        val copy = awayCopy ?: bounded(deadline) { copyFor(target.gameId, ready.treeUri, ready.documentId, present) }
        val handTree = copy?.first ?: ready.treeUri
        val handDocument = copy?.second ?: ready.documentId
        val document = DocumentsContract.buildDocumentUriUsingTree(handTree.toUri(), handDocument)
        val inspected = bounded(deadline) { inspectRoute(route).proof }
        if (inspected == null || inspected.fingerprint != option.fingerprint) {
            return stop(LaunchOutcome.NeedsChoice(bounded(deadline) { currentChoices(target, trial) }))
        }
        val storeId = if (route.handoff is Handoff.StoreId) bounded(deadline) { storeIdOf(document) } else null
        val gameCode = if ((route.handoff as? Handoff.ExtraLink)?.gameCodeExtra != null) {
            bounded(deadline) { gameCodeOf(document) }
        } else null
        val version = installedVersion(route.packageName)
            ?: return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator))
        val nativeTarget = if (route.handoff == Handoff.ScummVmTarget) {
            bounded(deadline) { nativeTargetOf(document) }
                ?: return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.NeedsNativeTarget, name))
        } else if (route.handoff == Handoff.PandaLibraryTarget) {
            val library = bounded(deadline) { PandaLibrary.read(context, inspected.identity) }
            if (library?.digest != inspected.mappingDigest) {
                return stop(LaunchOutcome.NeedsChoice(bounded(deadline) { currentChoices(target, trial) }))
            }
            library?.target(document)
                ?: return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.NeedsPandaLibrary, name))
        } else null
        val convertedJava = if (route.handoff == Handoff.ConvertedJavaDirectory) {
            val selected = bounded(deadline) { convertedJavaOf(route.packageName, inspected.identity, document) }
                ?: return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.NeedsConvertedJava, name))
            if (selected.indexDigest != inspected.mappingDigest) {
                return stop(LaunchOutcome.NeedsChoice(bounded(deadline) { currentChoices(target, trial) }))
            }
            selected
        } else null
        val namedDocument = if ((route.handoff as? Handoff.ViewData)?.namedDocument == true) {
            NamedGameDocuments.wrap(context.packageName, document)
        } else null
        val intent = EmulatorRoutes.intent(route, handTree, handDocument, document, inspected.corePath, storeId,
            gameCode, retroArchDocument = RetroArchVersion.playDocumentLaunch(version), nativeTarget = nativeTarget,
            namedDocument = namedDocument, convertedJava = convertedJava, nativeGameName = ready.title,
            system = system)
            ?: return stop(LaunchOutcome.Refused(
                when {
                    (route.handoff as? Handoff.ViewData)?.titleDirectory == true ->
                        LaunchOutcome.Reason.NeedsTitleFolder
                    (route.handoff as? Handoff.ExtraLink)?.ps3Directory == true -> LaunchOutcome.Reason.NeedsPs3Folder
                    route.id in setOf("eka2l1.file", "eka2l1-dualstick.file") ->
                        LaunchOutcome.Reason.NeedsSymbianLaunchFile
                    (route.handoff as? Handoff.ViewData)?.requiredExtension == "jar" ->
                        LaunchOutcome.Reason.NeedsJavaJar
                    (route.handoff as? Handoff.ViewData)?.requiredExtension == "8bw" ->
                        LaunchOutcome.Reason.NeedsEmulatorPackage
                    (route.handoff as? Handoff.ViewData)?.requiredExtension == "uae" &&
                        RouteFormats.extension(handDocument) != "uae" -> LaunchOutcome.Reason.UnsupportedFormat
                    route.handoff == Handoff.ScummVmTarget -> LaunchOutcome.Reason.NeedsNativeTarget
                    route.handoff == Handoff.ConvertedJavaDirectory -> LaunchOutcome.Reason.NeedsConvertedJava
                    else -> LaunchOutcome.Reason.NeedsDeviceStorage
                }, name))
        trace.sent = LaunchReports.sentSummary(intent)
        trace.version = version
        // A known graphics problem for this exact GPU, emulator version and route pauses before anything is prepared.
        if (bounded(deadline) { graphicsPause(route) }) {
            return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.GraphicsPaused, name))
        }
        // A BIOS file the RetroArch core declares it cannot start without, missing from the system folder the person
        // chose, is said as the reason before anything is prepared (INV-630). No folder chosen or an unreadable one
        // checks nothing; a file the core lists as optional is never named.
        (route.handoff as? Handoff.RetroArchCore)?.core?.let { core ->
            val needs = RetroArchFirmware.requirement(core) ?: return@let
            val present = bounded(deadline) { biosFiles(needs.files) } ?: return@let
            RetroArchFirmware.missing(needs, present)?.let { absent ->
                return stop(LaunchOutcome.Refused(LaunchOutcome.Reason.BiosMissing, core, absent.joinToString(", ")))
            }
        }
        return LaunchPreparation.Ready(system, source, ready, choices, option, option.fingerprint, route, name, version,
            intent, copy, awayCopy != null, convertedJava)
    }

    /**
     * Closes [record] as refused with [failure], only while [ticket] still owns it. A journal failure here never
     * replaces the refusal being reported; cancellation propagates.
     */
    private suspend fun closePrepared(ticket: LaunchTicket, record: LaunchRecord, failure: String) {
        if (!LaunchOwnership.owns(ticket)) return
        try {
            withContext(Dispatchers.IO) { launches.refused(record.launchId, failure) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The record stays preparing: an unsent startup, never replayed (INV-21).
        }
    }

    /**
     * Authorizes [ticket]'s one RetroArch repeat and hands it to [later]. A scheduler failure retires the repeat and
     * changes nothing else: the game was sent and its dispatch acknowledged. A scheduler that runs the callback at once
     * (test hooks) is waited for, so the repeat finishes inside this press; Android's delayed handler never does that.
     */
    private suspend fun scheduleRepeat(ticket: LaunchTicket, caller: Job?, route: EmulatorRoute, version: String, gameId: String,
        source: LaunchSource, keptCopy: Pair<String, String>?, intent: Intent, choice: LaunchChoiceSnapshot,
        fingerprint: String, trial: Boolean, screen: Int?) {
        val job = LaunchOwnership.authorizeRepeat(ticket, caller) ?: return
        try {
            later(RETROARCH_REPEAT_MS) {
                repeat(ticket, route, version, gameId, source, keptCopy, intent, choice, fingerprint, trial, screen)
            }
        } catch (cancelled: CancellationException) {
            LaunchOwnership.retire(ticket)
            throw cancelled
        } catch (_: Exception) {
            LaunchOwnership.retire(ticket)
            return
        }
        if (LaunchOwnership.repeatClaimed(ticket)) job.join()
    }

    /**
     * What a press says when the game's file or folder changed between its preparation and its send: the same reason
     * a fresh press would give, never an emulator to choose. A game still ready but changed (moved, renamed or
     * reclassified by a scan) is not sent; the next press prepares it again.
     */
    private fun storageChanged(now: LaunchSource): LaunchOutcome = LaunchOutcome.Refused(when (now) {
        LaunchSource.NotInLibrary -> LaunchOutcome.Reason.NotInLibrary
        LaunchSource.FolderUnavailable -> LaunchOutcome.Reason.FolderUnavailable
        is LaunchSource.FolderAway -> if (shareGame(now.treeUri, now.documentId)) LaunchOutcome.Reason.ShareAway
            else LaunchOutcome.Reason.FolderUnavailable
        LaunchSource.Incomplete -> LaunchOutcome.Reason.Incomplete
        LaunchSource.Unavailable, is LaunchSource.Ready -> LaunchOutcome.Reason.Unavailable
    })

    /**
     * The delayed RetroArch repeat: the exact original request, at most once, only while its ticket is still the
     * authorized owner. Its bounded Job is cancelled by a newer press, a return or cancellation at any point, including
     * while it reads the source. The installed version and the current read-only source must be exactly what was sent;
     * any mismatch or expected failure ends it with nothing else sent. It always releases only its own ownership.
     * A trial's choices are read as a trial's, as at the first send, and the game goes to the same screen as the first
     * send (the pre-release sweep before Codex release re-audit 13).
     */
    private fun repeat(ticket: LaunchTicket, route: EmulatorRoute, version: String, gameId: String,
        source: LaunchSource, keptCopy: Pair<String, String>?, intent: Intent, choice: LaunchChoiceSnapshot,
        fingerprint: String, trial: Boolean, screen: Int?) {
        val job = LaunchOwnership.claimRepeat(ticket) ?: return
        CoroutineScope(Dispatchers.Main + job).launch {
            try {
                if (installedVersion(route.packageName) != version) return@launch
                // The original as it was when sent (away or ready), and the kept copy sent still the one verified.
                val current = withContext(Dispatchers.IO) { sourceOf(gameId) }
                if (current != source) return@launch
                val preference = withContext(Dispatchers.IO) {
                    (if (trial) readTrialPreferences else readPreferences)(gameId, choice.platformId)
                }
                val proof = withContext(Dispatchers.IO) { inspectRoute(route).proof }
                if (preference != choice || proof?.fingerprint != fingerprint ||
                    !matchesInstallation(route, proof)) return@launch
                // Last, right before the second send and off the main thread: the kept copy is still the one
                // verified (Codex release re-audits 9 and 10).
                if (keptCopy != null && !withContext(Dispatchers.IO) { copyUnchanged(gameId, keptCopy) }) return@launch
                LaunchOwnership.startIfCurrent(ticket, null, repeat = true) {
                    if (screen != null) startOn(intent, screen) else start(intent)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An expected package, source or start failure ends the repeat; it is never retried or reported as a refusal.
            } finally {
                LaunchOwnership.finishRepeat(ticket)
            }
        }
    }

    /**
     * The return from the last launch, claimed once (INV-21; baseline 117): only the newest launch, and only while
     * it is dispatched, moves to returned in one durable transaction whose single changed row is checked
     * ([GameLaunches.takeReturn]). The record comes back only after that move committed, so the caller can restore
     * the place it recorded; nothing is dispatched or replayed here. Null when there is nothing to return to, the
     * move was not acknowledged or the journal failed; cancellation propagates. The IO switch keeps the caller's own
     * job, so a cancellation up to the journal's final pre-BEGIN check consumes nothing (baseline 119).
     * Coming back retires any pending RetroArch repeat first, so an old title is never sent again (baseline 249).
     * Play history is told what was claimed, read at this moment, after the claim and without waiting (baseline497).
     */
    suspend fun returned(): LaunchRecord? = try {
        LaunchOwnership.returned()
        val backAt = sessions?.now()
        withContext(Dispatchers.IO) { launches.takeReturn(now()) }.also { back ->
            if (backAt != null) sessions.returned(back, backAt)
            // The report of the launch just claimed says when Goldenage had the screen back (INV-782); never blocks it.
            val reports = reports
            if (back != null && reports != null) try {
                withContext(NonCancellable + Dispatchers.IO) { reports.returned(back.launchId, back.returnedMillis ?: now()) }
            } catch (_: Exception) { }
        }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

    /**
     * The installed emulators for [target]'s system, distinguishing ready from unavailable.
     */
    suspend fun readOptions(target: LaunchTarget): OptionsOutcome = try {
        OptionsOutcome.Ready(bounded(elapsed() + preparationBudgetMs) { currentChoices(target) })
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { OptionsOutcome.Unavailable }

    private suspend fun currentChoices(target: LaunchTarget, trial: Boolean = false): RouteChoices {
        val system = SearchLibrary.canonicalSystem(target.platformId)
        val snapshot = (if (trial) readTrialPreferences else readPreferences)(target.gameId, system)
        val candidates = routes(system).filter { system in it.systems }
        check(candidates.size <= 64 && candidates.map { it.id }.distinct().size == candidates.size)
        val desired = snapshot.desired
        var unknown = false
        var missing = false
        var unresolvedRoute = false
        // Which RetroArch builds cannot be checked and which cores are missing, so the note names them (INV-622).
        val unknownIn = LinkedHashSet<String>()
        val missingIn = LinkedHashSet<String>()
        val access = LinkedHashMap<String, RetroArchCoreAccessRequest>()
        val prepared = HashSet<String>()
        // The game's file type, from the library's own record of it; a route that cannot open it is never offered (INV-395).
        val known = sourceOf(target.gameId)
        val extension = when (known) {
            is LaunchSource.Ready -> RouteFormats.extension(known.documentId)
            is LaunchSource.FolderAway -> RouteFormats.extension(known.documentId)
            else -> null
        }
        val cannotOpen = ArrayList<EmulatorRoute>()
        // An encrypted 3DS file, read from its header once and only where an emulator refuses one (INV-742): the
        // player hears why from Goldenage instead of meeting the emulator's error. Unreadable is unknown, and sent.
        val encrypted = if (extension in ThreeDsCrypto.CONTAINERS && known is LaunchSource.Ready &&
            candidates.any { it.formats.refusesEncrypted }) {
            withContext(Dispatchers.IO) { threeDsEncrypted(context, known.treeUri, known.documentId) }
        } else null
        val refusesThisFile = ArrayList<EmulatorRoute>()
        val options = candidates.mapNotNull { route ->
            val inspection = inspectRoute(route)
            unknown = unknown || inspection.core == CorePresence.Unknown
            missing = missing || inspection.core == CorePresence.Missing
            if (inspection.core == null && inspection.proof == null && installedVersion(route.packageName) != null) {
                unresolvedRoute = true
            }
            if (inspection.core == CorePresence.Unknown) unknownIn += label(route.packageName)
            if (inspection.core == CorePresence.Missing) missingIn += label(route.packageName) +
                ((route.handoff as? Handoff.RetroArchCore)?.core?.let { " · $it" } ?: "")
            if (inspection.core == CorePresence.Unknown && prepared.add(route.packageName)) {
                prepareCoreAccess(route.packageName)?.takeIf {
                    it.packageName == route.packageName && entryPointAvailable(route) && installationIdentity(route.packageName) != null
                }?.let {
                    access[route.packageName] = it
                }
            }
            val proof = inspection.proof ?: return@mapNotNull null
            if (route.formats.answer(extension) == FormatAnswer.Unsupported) {
                cannotOpen += route
                return@mapNotNull null
            }
            if (encrypted == true && route.formats.refusesEncrypted) {
                refusesThisFile += route
                return@mapNotNull null
            }
            val core = (route.handoff as? Handoff.RetroArchCore)?.core
            RouteOption(route.id, label(route.packageName) + (core?.let { " · $it" } ?: ""),
                desired.routeId == route.id && desired.routeFingerprint == proof.fingerprint, proof.fingerprint,
                packageName = route.packageName)
        }
        val reason = when {
            desired.routeId != null && (cannotOpen + refusesThisFile).any { it.id == desired.routeId } ->
                RouteChoiceReason.ChosenCannotOpen
            desired.routeId != null && options.none { it.routeId == desired.routeId } -> RouteChoiceReason.ChosenMissing
            desired.routeId != null && options.none { it.current } -> RouteChoiceReason.InstallationChanged
            snapshot.askEveryTime -> RouteChoiceReason.AskEveryTime
            desired.routeId != null -> RouteChoiceReason.Current
            automaticEmulatorDefault(options) != null -> RouteChoiceReason.SingleEmulator
            else -> RouteChoiceReason.Unchosen
        }
        val refusal = extension?.let { type ->
            when {
                refusesThisFile.isNotEmpty() -> FormatRefusal(type, refusesThisFile.map { label(it.packageName) }.distinct(),
                    encrypted = true)
                cannotOpen.isNotEmpty() -> FormatRefusal(type, cannotOpen.map { label(it.packageName) }.distinct())
                else -> null
            }
        }
        val hasUsableRoute = options.isNotEmpty() || cannotOpen.isNotEmpty() || refusesThisFile.isNotEmpty()
        val platformProblem = platformLaunchProblem(hasUsableRoute = hasUsableRoute,
            unresolved = unknown || unresolvedRoute || (!hasUsableRoute && !CustomRoutes.inventoryReadable(context)),
            missingCore = missing, hasDeclaredRoute = candidates.isNotEmpty())
        return RouteChoices(snapshot, options, reason, unknown, missing, access.values.toList(), refusal,
            unknownIn.toList(), missingIn.toList(), platformProblem)
    }

    /** A rendered command is never silently refreshed; changes require a new read and explicit confirmation. */
    suspend fun choose(command: LaunchChoiceCommand): LaunchChoiceResult = chooseWithWriter(command, null)

    /** Keep installation/fingerprint preflight before the joint local/canonical transaction. */
    suspend fun chooseCanonical(command: LaunchChoiceCommand,
        writer: suspend (LaunchChoiceCommand) -> LaunchChoiceResult): LaunchChoiceResult = chooseWithWriter(command, writer)

    private suspend fun chooseWithWriter(command: LaunchChoiceCommand,
        writer: (suspend (LaunchChoiceCommand) -> LaunchChoiceResult)?): LaunchChoiceResult = try {
        withContext(Dispatchers.IO) {
            val route = routes(command.expected.platformId).singleOrNull {
                it.id == command.routeId && command.expected.platformId in it.systems
            }
            if (route == null || command.routeFingerprint == null || routeFingerprint(route) != command.routeFingerprint) {
                LaunchChoiceResult.InvalidCommand
            } else if (writer == null) preferences.choose(command) else writer(command)
        }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
        LaunchChoiceResult.Unknown(command.operationId)
    }

    /** Current identity and actual core bytes, read only on the IO lane; no metadata-only proof reuse. */
    internal suspend fun routeFingerprint(route: EmulatorRoute): String? = inspectRoute(route).proof?.fingerprint

    private data class RouteProof(val identity: String, val fingerprint: String, val corePath: String?,
        val mappingDigest: String? = null)
    private data class RouteInspection(val proof: RouteProof?, val core: CorePresence? = null)

    /** No available route from a catalog/package alone. Core Unknown and Missing remain separate UI facts. */
    private suspend fun inspectRoute(route: EmulatorRoute): RouteInspection {
        val identity = installationIdentity(route.packageName)
        if (identity == null || identity.length !in 1..512 || installedVersion(route.packageName) == null ||
            !entryPointAvailable(route)) return RouteInspection(null)
        val core = if (route.handoff is Handoff.RetroArchCore) corePresence(route) else null
        if (core != null && core !is CorePresence.Verified) return RouteInspection(null, core)
        val verified = core
        if (verified != null && (!Regex("[0-9a-f]{64}").matches(verified.sha256) ||
                !validCorePath(route, verified.path))) return RouteInspection(null, CorePresence.Unknown)
        if (installationIdentity(route.packageName) != identity || !entryPointAvailable(route)) {
            return RouteInspection(null, if (core != null) CorePresence.Unknown else null)
        }
        val mapping = when (route.handoff) {
            Handoff.PandaLibraryTarget -> PandaLibrary.read(context, identity)?.digest
            Handoff.ConvertedJavaDirectory -> ConvertedJavaGames.read(context, route.packageName, identity)?.digest
            else -> null
        }
        val fingerprint = fingerprint(route, identity, verified, mapping) ?: return RouteInspection(null,
            if (core != null) CorePresence.Unknown else null)
        return RouteInspection(RouteProof(identity, fingerprint, verified?.path, mapping), core)
    }

    /** The selected locator must name this package and this exact installed core, never a downloaded/shared binary. */
    private fun validCorePath(route: EmulatorRoute, path: String): Boolean {
        val handoff = route.handoff as? Handoff.RetroArchCore ?: return false
        if (path.length !in 1..512) return false
        return EmulatorRoutes.isRetroArchCorePath(path, route.packageName, handoff.core)
    }

    /** Cheap public installation fence on Main. Full actual core reading stays immediately before it on IO. */
    private fun matchesInstallation(route: EmulatorRoute, proof: RouteProof): Boolean =
        entryPointAvailable(route) && installationIdentity(route.packageName) == proof.identity &&
            (when (route.handoff) {
                Handoff.PandaLibraryTarget -> PandaLibrary.currentDigest(context) == proof.mappingDigest
                Handoff.ConvertedJavaDirectory ->
                    ConvertedJavaGames.currentDigest(context, route.packageName) == proof.mappingDigest
                else -> true
            })

    private fun fingerprint(route: EmulatorRoute, identity: String, core: CorePresence.Verified?,
        mappingDigest: String? = null): String? {
        val fields = listOf("GoldenageRetro/launch-installation/v1", identity, route.id, route.packageName,
            route.activity) + route.systems.sorted() + when (val handoff = route.handoff) {
            // "bare" is appended only for a bare-path route, so every other route's fingerprint is unchanged. A fresh task
            // (INV-738) is left out: it changes how Android starts the emulator, not which app or file gets the game, so a
            // player's remembered Azahar choice still holds.
            is Handoff.ViewData -> listOf("view", handoff.mimeType, handoff.path.toString()) +
                (if (handoff.bare) listOf("bare") else emptyList()) +
                (if (handoff.action != Intent.ACTION_VIEW) listOf("file-action", handoff.action) else emptyList()) +
                (if (handoff.clipData) listOf("read-attachment") else emptyList()) +
                (if (handoff.titleDirectory) listOf("wii-u-title-directory") else emptyList()) +
                (if (handoff.namedDocument) listOf("named-document/v1") else emptyList()) +
                (handoff.requiredExtension?.let { listOf("native-package-extension/v1", it) } ?: emptyList()) +
                (handoff.systemExtra?.let { listOf("system-extra/v1", it) } ?: emptyList())
            // "clear-task" is appended only for a route that clears its task, so every earlier route's is unchanged.
            is Handoff.ExtraLink -> listOf("extra", handoff.action, handoff.extra, handoff.category ?: "",
                handoff.path.toString()) + handoff.booleans.toSortedMap().flatMap { listOf(it.key, it.value.toString()) } +
                (if (handoff.clearTask) listOf("clear-task") else emptyList()) +
                (if (handoff.integers.isEmpty()) emptyList() else listOf("integer-extras") +
                    handoff.integers.toSortedMap().flatMap { listOf(it.key, it.value.toString()) }) +
                (if (handoff.ps3Directory) listOf("ps3-title-directory") else emptyList()) +
                (handoff.systemExtra?.let { listOf("system-extra/v1", it) } ?: emptyList())
            is Handoff.StoreId -> listOf("store", handoff.action, handoff.idExtra, handoff.asInt.toString(),
                handoff.sourceExtra ?: "") + handoff.sources.toSortedMap().flatMap { listOf(it.key, it.value) } +
                handoff.alsoIn + handoff.booleans.toSortedMap().flatMap { listOf(it.key, it.value.toString()) }
            is Handoff.TitleId -> listOf("title", handoff.extra)
            Handoff.ScummVmTarget -> listOf("scummvm-target-file/v1")
            Handoff.PandaLibraryTarget -> listOf("panda-native-library/v1", mappingDigest ?: "unconfigured")
            Handoff.ConvertedJavaDirectory -> listOf("java-converted-directory/v1", mappingDigest ?: "unconfigured")
            is Handoff.RetroArchCore -> listOf("retroarch/core-presence/v2", handoff.core, core?.path ?: return null,
                core.sha256)
        }
        if (fields.size > 128 || fields.any { it.length > 512 }) return null
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(fields.size)
            fields.forEach { field -> val encoded = field.toByteArray(Charsets.UTF_8)
                output.writeInt(encoded.size); output.write(encoded) }
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /**
     * Compatibility list view of the typed read. Current means the exact remembered game/system installation matches;
     * an unchosen or changed installation never becomes a remembered default by position (INV-148).
     */
    suspend fun options(target: LaunchTarget): List<RouteOption> =
        (readOptions(target) as? OptionsOutcome.Ready)?.options ?: emptyList()

    /** Compatibility write only; new choosers use the revision/installation-bound command (INV-148). */
    suspend fun choose(gameId: String, routeId: String): Boolean = try {
        withContext(Dispatchers.IO) { launches.choose(gameId, routeId) }; true
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }

    /** Whether [gameId]'s last launch came back within half a minute, so another emulator is offered first. */
    suspend fun lastWasQuick(gameId: String): Boolean = try {
        withContext(Dispatchers.IO) { launches.latestFor(gameId)?.quickReturn == true }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }

    private fun label(packageName: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) { packageName }

    companion object {
        /** The return surface of a Needs review trial (IMP-32.22). */
        const val RETURN_TRIAL = "review-trial"
        private const val REFUSED = "EmulatorRefused"
        private const val UNAVAILABLE = "Unavailable"

        fun open(context: Context): GameLauncher = GameLaunches.open(context).let { launches ->
            GameLauncher(context, launches, sessions = PlaySessions.open(context, launches), reports = LaunchReports(context),
                gamesScreen = { game, system -> GameScreens.forGame(context, launches.screenOrders(), game, system) },
                graphicsPause = { route -> com.goldenageretro.launcher.graphics.GraphicsCheck.pauses(context, route.id, route.packageName) })
        }

        private fun packageVersion(context: Context, packageName: String): String? = try {
            context.packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown"
        } catch (_: PackageManager.NameNotFoundException) { null }

        private fun packageIdentity(context: Context, packageName: String): String? = try {
            val info = context.packageManager.getPackageInfo(packageName, 0)
            val version = info.versionName ?: ""
            if (version.length > 256 || info.longVersionCode < 0 || info.lastUpdateTime < 0) null
            else "${info.longVersionCode}\n${info.lastUpdateTime}\n$version"
        } catch (_: PackageManager.NameNotFoundException) { null }
    }
}

/**
 * Starts [intent]. Android refuses a file:// link in an intent from an app built for Android 7 or later; for the routes
 * that need one (an emulator that opens the link's path as a file), that one check is off only for this call and put back
 * at once. No read permission rides on such a link: the emulator reads the path with its own storage access.
 */
internal fun startWithPath(context: android.content.Context, intent: Intent,
    // Test hook only: Android's start on the named screen by default; a test records each request and the screen it names.
    send: (Intent, Int?) -> Unit = { request, display -> startOnDisplay(context, request, display) },
    // The arrangement's games screen for this game (IMP-05.02), used only while it is still there.
    preferred: Int? = null) {
    // Library400: details may own the companion window, but the caller remains the Library Activity. Bind to that
    // live display for a multi-screen handoff, including an emulator task already running on a different display.
    val display = preferred?.takeIf { displayPresent(context, it) } ?: launchDisplay(context)
    //406: a focused companion is a separate task. Launching from it can move that task onto Main's display.
    // This synchronous explicit-Play transition keeps the original Main caller and unchanged external intent;
    // no deferred callback, background focus observation or task-flag rewrite grants launch authority.
    val sourceLaunch = (context as? com.goldenageretro.launcher.MainActivity)
        ?.let(com.goldenageretro.launcher.CompanionEntries::prepareSourceLaunch)
    fun dispatch() {
        // A game starting never shares its storage with background hashing (INV-541).
        com.goldenageretro.launcher.storage.ContentHashWork.stop()
        try {
            startOnScreenThatRemains(context, intent, display, send)
        } catch (refused: RuntimeException) {
            sourceLaunch?.let {
                it.sourceLaunchPending = false
                it.sourceLaunchDeparted = true
                com.goldenageretro.launcher.CompanionActivity.restoreInputFromSource(it)
            }
            throw refused
        }
    }
    if (intent.data?.scheme != "file") return dispatch()
    val policy = android.os.StrictMode.getVmPolicy()
    try {
        android.os.StrictMode.setVmPolicy(android.os.StrictMode.VmPolicy.LAX)
        dispatch()
    } finally {
        android.os.StrictMode.setVmPolicy(policy)
    }
}

/** The live screen of [context] to name for the start while more than one screen is on; null lets Android choose. */
private fun launchDisplay(context: android.content.Context): Int? {
    val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
    if ((manager?.displays?.count { it.isValid && it.state != android.view.Display.STATE_OFF } ?: 0) < 2) return null
    val display = try { context.display } catch (_: UnsupportedOperationException) { null }
    return display?.takeIf { it.isValid }?.displayId
}

/**
 * Android's start of [intent] through [send], naming the screen [display] (null names none). Shared by the game's start
 * and the companion's return to the Library (baselines 547 and 559); [send] is Android's own start outside tests.
 */
internal fun startOnScreenThatRemains(context: android.content.Context, intent: Intent, display: Int?,
    send: (Intent, Int?) -> Unit) {
    try {
        send(intent, display)
    } catch (refused: SecurityException) {
        // The screen named for the start left between being chosen and Android's check, and Android refuses a
        // start on a screen that no longer exists; nothing was started (baseline 547, INV-68). The request goes
        // once more with no screen named, to where Android places it: never to the missing screen, never lost.
        // A refusal while the screen is still there stays what it was (the emulator's or the folder's, INV-418).
        if (display == null || displayPresent(context, display)) throw refused
        send(intent, null)
    }
}

/** Whether the screen [displayId] is still there, as Android reports it now. */
private fun displayPresent(context: android.content.Context, displayId: Int): Boolean =
    context.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(displayId)?.isValid == true

/** Android's start of [intent], on the screen [displayId] when one is named. */
internal fun startOnDisplay(context: android.content.Context, intent: Intent, displayId: Int?) {
    // The launch animation, when on, rides on the start itself (baseline 1085); off, the start is as it was.
    val options = com.goldenageretro.launcher.launchOptions(context, displayId)
    if (options == null) context.startActivity(intent) else context.startActivity(intent, options.toBundle())
}

/** RetroArch's version name ("1.22.2_GIT"), read as major and minor to know how it takes a second game (INV-183). */
internal object RetroArchVersion {
    /** Longest version name read at all; anything longer is unknown and never repeated. */
    private const val MAX_LENGTH = 32

    /**
     * The whole name must be major.minor, an optional .patch and an optional "_GIT" (the documented 1.16.0_GIT and
     * 1.22.2_GIT forms), each part at most four ASCII digits. Any other suffix, a newline, or a longer part is unknown.
     */
    private val GRAMMAR = Regex("""([0-9]{1,4})\.([0-9]{1,4})(?:\.[0-9]{1,4})?(?:_GIT)?""")

    private val PLAY_NAME = Regex("""[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4} \(([0-9]{4}-[0-9]{2}-[0-9]{2})\)""")
    private val FIRST_REVIEWED_PLAY_DOCUMENT_BUILD = java.time.LocalDate.of(2026, 10, 30)

    /** The dated Play series includes upstream PR 18805. Keep stable and Git APKs on their existing route. */
    fun playDocumentLaunch(versionName: String): Boolean {
        if (versionName.length > MAX_LENGTH) return false
        val date = PLAY_NAME.matchEntire(versionName)?.groupValues?.get(1) ?: return false
        val built = try { java.time.LocalDate.parse(date) } catch (_: java.time.format.DateTimeParseException) { return false }
        return built >= FIRST_REVIEWED_PLAY_DOCUMENT_BUILD
    }

    /** True from 1.22, where a different game makes RetroArch close itself and wait to be sent the game again. */
    fun relaunches(versionName: String): Boolean {
        if (versionName.length > MAX_LENGTH) return false
        val match = GRAMMAR.matchEntire(versionName) ?: return false
        val major = match.groupValues[1].toIntOrNull() ?: return false
        val minor = match.groupValues[2].toIntOrNull() ?: return false
        return major > 1 || (major == 1 && minor >= 22)
    }
}

/** How long after the first send the same RetroArch request is sent again: RetroArch closes within a second on the Odin. */
internal const val RETROARCH_REPEAT_MS = 2_000L

/**
 * Exact game-root access (INV-418), using the Library's shared predicate: a persisted read grant or a live
 * same-UID owned-folder proof. Neither an authority name nor an old scan grants access. Non-tree sources remain
 * outside this check, as before.
 */
internal fun holdsFolderAccess(context: android.content.Context, tree: String): Boolean {
    val uri = tree.toUri()
    if (uri.authority == null || !DocumentsContract.isTreeUri(uri)) return true
    return com.goldenageretro.persistence.rootReadAccess(context.contentResolver, uri)
}

/**
 * Whether [document] under the folder [tree] still exists (INV-418): true when the provider lists it, false when it
 * answers that the file is missing, and null when that cannot be known (no folder grant, another kind of source, any
 * other failure), so an unknown never blocks a send. Android's external storage provider answers a missing document
 * with an IllegalArgumentException carrying its FileNotFoundException (seen on the Odin, Android 11, 2026-10-10).
 */
internal fun documentPresent(context: android.content.Context, tree: String, document: String): Boolean? {
    val treeUri = tree.toUri()
    if (treeUri.authority == null || !DocumentsContract.isTreeUri(treeUri)) return null
    return try {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, document)
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.count > 0 }
    } catch (missing: IllegalArgumentException) {
        if (missing.message?.contains("FileNotFoundException") == true) false else null
    } catch (_: java.io.FileNotFoundException) {
        false
    } catch (_: Exception) {
        null
    }
}

/**
 * Whether the 3DS file [document] under [tree] is encrypted (INV-742), from its two headers only; null when it is not
 * a 3DS container, cannot be read by position, or anything fails, so an unknown never blocks a send.
 */
internal fun threeDsEncrypted(context: android.content.Context, tree: String, document: String): Boolean? {
    val treeUri = tree.toUri()
    if (treeUri.authority == null || !DocumentsContract.isTreeUri(treeUri)) return null
    return try {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, document)
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).channel.use { channel ->
            ThreeDsCrypto.encrypted { offset, length ->
                val buffer = java.nio.ByteBuffer.allocate(length)
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer, offset + buffer.position()) <= 0) break
                }
                buffer.array().copyOf(buffer.position())
            }
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * Play's kept-copy lookup, the one production uses (baseline 613): none while kept copies are not offered, as in
 * 1.33.0.0 (Doug, November 26, 2026: "Turn it off").
 */
internal fun keptCopyProof(context: android.content.Context): (String, String, String, Boolean?) ->
    Pair<String, String>? = { game, tree, doc, present ->
    if (keptCopiesOffered) GameCopies.forLaunch(context, game, tree, doc, present) else null
}

/** Getting a game ready, from the press to the send, never takes longer (DOC-22.03, DOC-23.05; baseline 503, INV-419). */
internal const val PREPARATION_BUDGET_MS = 15_000L

/** How long a network share has to answer before Play treats it as away (INV-830). */
internal const val SHARE_ANSWER_MS = 4_000L

/** Whether [document] under [tree] is on one of the person's network shares, by its names alone (INV-830). */
internal fun networkShareGame(context: Context, tree: String, document: String): Boolean =
    tree.toUri().authority == context.packageName + ".ownedfolders" &&
        com.goldenageretro.persistence.NetworkShares.parse(document) != null

/** Whether the server of [document]'s network share answers now (INV-830); false for any other folder. */
internal fun networkShareAnswers(context: Context, tree: String, document: String): Boolean {
    if (!networkShareGame(context, tree, document)) return false
    val (share, path) = com.goldenageretro.persistence.NetworkShares.parse(document) ?: return false
    return com.goldenageretro.launcher.smb.SmbShares.get(context).answers(share, path)
}

/** A preparation that ends the press with [outcome]. */
private fun stop(outcome: LaunchOutcome): LaunchPreparation = LaunchPreparation.Stopped(outcome)

/** What [GameLauncher]'s preparation came to: the press stops with [Stopped.outcome], or sends what is [Ready]. */
private sealed interface LaunchPreparation {
    class Stopped(val outcome: LaunchOutcome) : LaunchPreparation

    /** The checked game, its route and the request to send, all read within the press's deadline. */
    class Ready(val system: String, val source: LaunchSource, val ready: LaunchSource.Ready, val choices: RouteChoices,
        val option: RouteOption, val fingerprint: String, val route: EmulatorRoute, val name: String,
        val version: String, val outgoingIntent: Intent,
        /** The kept copy sent in the original's place, or null for the original's own document. */
        val keptCopy: Pair<String, String>? = null,
        /** Whether the kept copy was needed because the original is away (so no original can stand in). */
        val copyNeeded: Boolean = false,
        /** Exact original/native byte match, revalidated before final dispatch. */
        val convertedJava: ConvertedJavaGames.Target? = null) : LaunchPreparation
}
