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
import android.content.res.Resources
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementChoices
import com.goldenageretro.hardware.ArrangementState
import com.goldenageretro.hardware.CapabilityObservation
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.LayoutChoice
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.ProfileMatch
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.capture.CaptureControl
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.launcher.hardware.DeviceProfileSection
import com.goldenageretro.launcher.hardware.DeviceProfiles
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class SetupStep { Identify, Arrange, Preview, Restored, Unavailable }

/**
 * Settings → Arrange your screens (WF-02, IMPLEMENTATION-BASELINE-27). Built on [ArrangementPreview]: nothing is kept
 * until Keep, elapsing is never consent, and the previous layout returns after the window. [clock] is monotonic
 * milliseconds and is injectable so the timeout is testable without waiting.
 *
 * A timely Keep is remembered only on the store's exact receipt (baseline 164; INV-90/91/92): until then the previous
 * layout stays in use and the page says Remembering, then Remembered, Not remembered or Unconfirmed. Every attempt, set
 * of screens and Check again has its own [SetupLease]; anything that finishes for an older one changes nothing.
 * [openStore] and [beforeConfirm] default to the real store and nothing; they let the qualification tests hold or race
 * the real store, never replace it.
 */
@Composable
internal fun ScreenSetupPanel(theme: Theme, clock: () -> Long = SystemClock::elapsedRealtime,
    observe: (() -> CapabilityObservation)? = null,
    openStore: suspend (Context) -> DisplayArrangements = { DisplayArrangements.open(it) },
    onSetupContinue: ((Arrangement?, CompanionEntry?) -> Unit)? = null,
    beforeConfirm: suspend (ArrangementRequest) -> Unit = {}) {
    val sourceBack = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val occupation = LocalCompanionSurface.current?.occupation
    val back: () -> Unit = {
        if (onSetupContinue != null) onSetupContinue(null, null) else sourceBack?.onBackPressed()
    }
    ScreenSetupHost(theme, observe, onBack = back, setup = onSetupContinue != null) {
        val entry = LocalCompanionEntry.current
        val finish: ((Arrangement?) -> Unit)? = onSetupContinue?.let { next -> { saved -> next(saved, entry) } }
        ScreenSetupContent(theme, clock, observe, openStore, beforeConfirm, finish, occupation)
    }
}

/** The original acknowledgement owner is created only on its admitted, unobscured question surface. */
@Composable
private fun ScreenSetupContent(theme: Theme, clock: () -> Long,
    observe: (() -> CapabilityObservation)?, openStore: suspend (Context) -> DisplayArrangements,
    beforeConfirm: suspend (ArrangementRequest) -> Unit, onSetupContinue: ((Arrangement?) -> Unit)?,
    occupation: CompanionOccupation?) {
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    val observeNow = observe ?: { AndroidCapabilityObserver(context).observe() }
    val observation = remember(attempt) {
        try { observeNow() } catch (_: RuntimeException) { null }
    }
    if (observation == null) {
        Copy(res.getString(R.string.screen1230_unavailable), theme)
        Action(res.getString(R.string.arrange_try_again), theme) { attempt++ }
        if (onSetupContinue != null) Action(res.getString(R.string.setup_screen_skip), theme) { onSetupContinue(null) }
        return
    }
    val usable = remember(observation) { UsableSurfaces.usable(observation) }
    val first = usable.firstOrNull { it.isDefault } ?: usable.firstOrNull()
    val second = usable.firstOrNull { it != first }?.takeIf {
        first != null && DisplaySignature.of(first) != DisplaySignature.of(it)
    }
    // A second screen this page has seen and that is gone now is away, not missing (October 14): it keeps INV-496's
    // words, while a device that showed one screen all along says one screen is in use.
    var sawSecond by remember { mutableStateOf(false) }
    if (second != null) SideEffect { sawSecond = true }
    // A second screen that refused the setup's window is not retried by itself: it stays unavailable until the screens
    // change (a new ID) or the person presses Try again. Retrying at once rebuilt the window in a loop until the app ran
    // out of memory when Goldenage started on an external screen and the built-in one was the second (baseline 564).
    var refusedOn by remember { mutableStateOf<Int?>(null) }
    var step by remember(attempt) {
        mutableStateOf(if (second == null || second.sessionId == refusedOn) SetupStep.Unavailable else SetupStep.Identify)
    }
    var choice by remember { mutableStateOf(LayoutChoice.TwoOnTop) }
    var gamesFirstPosition by remember { mutableStateOf(true) }
    var libraryFirstPosition by remember { mutableStateOf(false) }
    var seconds by remember { mutableIntStateOf(0) }
    var oneScreen by remember { mutableStateOf(false) }
    val owner = remember { ScreenSetupAcknowledgementOwner(scope, clock, beforeConfirm) }

    val labels: Map<Label, DisplaySignature> = listOfNotNull(first?.let { Label.One to DisplaySignature.of(it) },
        second?.let { Label.Two to DisplaySignature.of(it) }).toMap()
    val digest = if (labels.isEmpty()) null else DisplayArrangements.configurationDigest(Arrangement.configurationKey(labels.values))

    fun candidate() = setupCandidate(labels, choice, gamesFirstPosition, libraryFirstPosition)

    fun rolesText(arrangement: Arrangement): String = rolesTextFor(res, arrangement)

    // The saved arrangement for this exact set of screens is the restore point, read under this attempt's own lease.
    val lease = remember(attempt, digest, owner.rechecks) { SetupLease(UUID.randomUUID(), digest) }
    LaunchedEffect(lease) { owner.leases.load(lease, context, openStore) }
    DisposableEffect(owner) { onDispose { owner.leases.revoke() } }
    if (onSetupContinue != null && waitingForSetupRead(
            theme, owner, lease, observation, occupation, onSetupContinue,
        )) return

    // The second screen shows its number, then the same Keep / Undo question during a preview.
    val targetDisplay = second?.sessionId?.takeUnless { it == refusedOn }
    val presentation = remember(targetDisplay, attempt) {
        targetDisplay?.let { context.getSystemService(DisplayManager::class.java).getDisplay(it) }
            ?.takeIf { it.isValid }
            ?.let { IdentifyPresentation(context, it, theme) }
    }
    DisposableEffect(targetDisplay, presentation) {
        // A second screen that left, or will not take a window, cannot show the setup: count the screens once more, and
        // never again for the same screen until the screens change or the person asks.
        if (targetDisplay != null && presentation?.showOnScreen() != true) {
            owner.leases.revoke()
            refusedOn = targetDisplay
            attempt++
        } else presentation?.showIdentify(2)
        onDispose { presentation?.dismiss() }
    }

    fun keep() {
        if (!owner.leases.isCurrent(lease)) return
        if (onSetupContinue != null && !sameSetupScreens(observation, observeNow)) {
            owner.leases.revoke()
            onSetupContinue(null)
            return
        }
        when (owner.keep()) {
            KeepResult.Reverted -> { step = SetupStep.Restored; presentation?.showIdentify(2) }
            // The second screen goes back to its number: its Keep cannot be pressed again while remembering.
            KeepResult.Remembering -> presentation?.showIdentify(2)
            KeepResult.Noted, KeepResult.Nothing -> Unit
        }
    }

    fun undo() {
        if (!owner.undo()) return
        step = SetupStep.Restored
        presentation?.showIdentify(2)
    }

    ObserveSetupDisplay(second?.sessionId) {
        owner.leases.revoke()
        attempt++
    }

    // A press on the second screen counts only for the lease it was shown under.
    presentation?.onKeep = { if (owner.leases.isCurrent(lease)) keep() }
    presentation?.onUndo = { if (owner.leases.isCurrent(lease)) undo() }

    LaunchedEffect(step) {
        while (step == SetupStep.Preview) {
            val preview = owner.preview as? ArrangementState.Previewing ?: break
            seconds = (((preview.deadlineMs - clock()) + 999) / 1000).toInt().coerceAtLeast(0)
            presentation?.showPreview(seconds, rolesText(preview.candidate))
            if (owner.tick()) { step = SetupStep.Restored; presentation?.showIdentify(2); break }
            delay(200)
        }
    }

    Copy(res.getString(R.string.arrange_title), theme, MetricRole.TITLE)
    // The device's measured top screen, when the catalog names one (INV-832): an answer that contradicts it is named,
    // never changed.
    val topScreen = rememberMeasuredTop(context)
    // This device against the bundled device catalog (IMP-02.02).
    if (onSetupContinue == null) DeviceProfileSection(theme)
    else if (step == SetupStep.Identify && owner.status == RememberStatus.None) {
        Copy(res.getString(R.string.setup_screen_layout), theme, MetricRole.CAPTION)
    }
    // A remembered arrangement reaches the recording control at once (INV-750).
    LaunchedEffect(owner.status) {
        if (owner.status == RememberStatus.Remembered) {
            CaptureControl.arrangementChanged()
            owner.inUse?.let { occupation?.confirmed(it) }
        }
    }
    if (owner.status != RememberStatus.None && step != SetupStep.Unavailable) {
        RememberStep(theme, res, owner.status, owner.inUse,
            onTryAgain = { owner.dismiss(); step = SetupStep.Identify; presentation?.showIdentify(2) },
            onCheckAgain = owner::recheck)
        if (onSetupContinue != null && owner.status != RememberStatus.Remembering) {
            val saved = owner.status == RememberStatus.Remembered
            val label = if (saved) R.string.setup_screen_continue else R.string.setup_screen_skip
            Action(res.getString(label), theme, primary = true) {
                val current = owner.status == RememberStatus.Remembered && owner.leases.isCurrent(lease)
                onSetupContinue(owner.inUse?.takeIf { saved && current && sameSetupScreens(observation, observeNow) })
            }
        }
        return
    }
    when (step) {
        SetupStep.Unavailable -> ScreenSetupUnavailableStep(
            theme = theme, res = res, oneAllAlong = second == null && !sawSecond, oneScreen = oneScreen,
            onUseOneScreen = { oneScreen = true },
            onTryAgain = { oneScreen = false; refusedOn = null; attempt++ },
        )
        SetupStep.Identify -> ScreenSetupIdentifyStep(
            theme = theme, res = res,
            onChoose = { value ->
                choice = value
                gamesFirstPosition = true
                val vertical = value == LayoutChoice.OneOnTop || value == LayoutChoice.TwoOnTop
                val quick = onSetupContinue != null && vertical
                libraryFirstPosition = quick || value == LayoutChoice.OneScreen
                // The quick choice is a preview. Only the regular timed Keep action can make it durable.
                step = if (quick && owner.propose(candidate())) SetupStep.Preview else SetupStep.Arrange
            },
        )
        SetupStep.Arrange -> {
            TopCheck(theme, res, candidate(), topScreen)
            ArrangeStep(
                theme, res, candidate(), choice,
                onGames = { gamesFirstPosition = it }, onLibrary = { libraryFirstPosition = it },
                onIdentify = { step = SetupStep.Identify; presentation?.showIdentify(2) },
                onSwap = {
                    choice = when (choice) {
                        LayoutChoice.TwoOnTop -> LayoutChoice.OneOnTop
                        LayoutChoice.OneOnTop -> LayoutChoice.TwoOnTop
                        else -> choice
                    }
                },
                onKeep = { if (owner.propose(candidate())) step = SetupStep.Preview },
            )
        }
        SetupStep.Preview -> SetupPreview(theme, res, owner, topScreen, seconds, ::keep, ::undo)
        SetupStep.Restored -> {
            Copy(res.getString(R.string.arrange_restored), theme, color = ColorRole.ACCENT)
            (owner.preview as? ArrangementState.Settled)?.confirmed?.let { Copy(rolesText(it), theme) }
            Action(res.getString(R.string.arrange_try_again), theme) {
                step = SetupStep.Identify; presentation?.showIdentify(2)
            }
        }
    }
    if (onSetupContinue != null && step != SetupStep.Preview) {
        Action(res.getString(R.string.setup_screen_skip), theme) { onSetupContinue(null) }
    }
}

private fun setupCandidate(labels: Map<Label, DisplaySignature>, choice: LayoutChoice,
    gamesFirst: Boolean, libraryFirst: Boolean): Arrangement {
    val base = ArrangementChoices.build(labels, choice)
    val positions = when (val layout = base.layout) {
        is PhysicalLayout.Vertical -> layout.top to layout.bottom
        is PhysicalLayout.SideBySide -> layout.left to layout.right
        is PhysicalLayout.Single -> layout.label to layout.label
    }
    return base.withRoles(ContentRoles(if (gamesFirst) positions.first else positions.second,
        if (libraryFirst) positions.first else positions.second))
}

@Composable
private fun SetupPreview(theme: Theme, res: Resources, owner: ScreenSetupAcknowledgementOwner,
    topScreen: String?, seconds: Int, keep: () -> Unit, undo: () -> Unit) {
    val preview = owner.preview as? ArrangementState.Previewing
    Copy(res.getString(R.string.arrange_keep_question), theme, MetricRole.TITLE, ColorRole.ACCENT)
    keepNoteText(owner.note)?.let { Copy(res.getString(it), theme, color = ColorRole.ACCENT) }
    preview?.let { Copy(rolesTextFor(res, it.candidate), theme) }
    TopCheck(theme, res, preview?.candidate, topScreen)
    Copy(res.getQuantityString(R.plurals.arrange_countdown, seconds, seconds), theme, color = ColorRole.MUTED)
    Action(res.getString(R.string.arrange_keep), theme, keep)
    Action(res.getString(R.string.arrange_undo), theme, undo)
}

/** The first-run shortcut has no authority to edit a choice found by the setup owner's own current read. */
@Composable
private fun waitingForSetupRead(theme: Theme, owner: ScreenSetupAcknowledgementOwner, lease: SetupLease,
    observation: CapabilityObservation, occupation: CompanionOccupation?, finish: (Arrangement?) -> Unit): Boolean {
    if (owner.status != RememberStatus.None) return false
    val current = owner.confirmation?.takeIf { owner.leases.isCurrent(lease) }
    val unsuitable = setupScreenPair(observation) == null
    if (!unsuitable && current != null && current.acknowledgement.durable == null) return false
    if (unsuitable || owner.unreadable || current != null) {
        LaunchedEffect(lease) {
            owner.inUse?.takeIf { current != null }?.let { occupation?.confirmed(it) }
            finish(null)
        }
    }
    Action(stringResource(R.string.setup_screen_skip), theme, primary = true) { finish(null) }
    return true
}

internal fun sameSetupScreens(original: CapabilityObservation, observe: () -> CapabilityObservation): Boolean {
    val expected = setupScreenPair(original) ?: return false
    return try { expected == setupScreenPair(observe()) } catch (_: RuntimeException) { false }
}

/** Loss withdraws the active preview and its lease before another display can take its place. */
@Composable
private fun ObserveSetupDisplay(leaving: Int?, onRemoved: () -> Unit) {
    val context = LocalContext.current
    DisposableEffect(leaving) {
        val manager = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) {
                if (displayId == leaving) onRemoved()
            }
        }
        if (leaving != null) manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { if (leaving != null) manager.unregisterDisplayListener(listener) }
    }
}

@Composable
private fun ScreenSetupUnavailableStep(
    theme: Theme,
    res: Resources,
    oneAllAlong: Boolean,
    oneScreen: Boolean,
    onUseOneScreen: () -> Unit,
    onTryAgain: () -> Unit,
) {
    Copy(
        res.getString(if (oneAllAlong) R.string.arrange_one_screen_only else R.string.arrange_unavailable),
        theme, color = ColorRole.ACCENT,
    )
    Copy(
        res.getString(if (oneAllAlong) R.string.arrange_one_screen_only_body else R.string.arrange_unavailable_body),
        theme,
    )
    Action(res.getString(R.string.arrange_one_screen), theme, action = onUseOneScreen)
    Action(res.getString(R.string.arrange_try_again), theme, action = onTryAgain)
    Copy(
        res.getString(R.string.arrange_nothing_changed), theme,
        color = if (oneScreen) ColorRole.ACCENT else ColorRole.MUTED,
    )
}

@Composable
private fun rememberMeasuredTop(context: Context): String? {
    var name by remember(context) { mutableStateOf<String?>(null) }
    LaunchedEffect(context) {
        name = withContext(Dispatchers.IO) {
            (DeviceProfiles.match(context) as? ProfileMatch.Matched)?.profile?.topScreen
        }
    }
    return name
}

@Composable
private fun TopCheck(theme: Theme, res: Resources, arrangement: Arrangement?, topScreen: String?) {
    val real = arrangement?.let { ArrangementChoices.contradictedTop(it, topScreen) } ?: return
    Copy(res.getString(R.string.arrange_top_check, real), theme, color = ColorRole.ACCENT)
}

@Composable
private fun ScreenSetupIdentifyStep(
    theme: Theme,
    res: Resources,
    onChoose: (LayoutChoice) -> Unit,
) {
    Copy(res.getString(R.string.arrange_look), theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
    Copy(
        res.getString(R.string.arrange_numbers_shown) + " " + res.getString(R.string.arrange_numbers_nothing),
        theme, MetricRole.CAPTION, ColorRole.MUTED,
    )
    Copy(res.getString(R.string.arrange_which_top), theme, color = ColorRole.ACCENT, weight = 600)
    val choices = listOf(
        R.string.arrange_one_top to LayoutChoice.OneOnTop,
        R.string.arrange_two_top to LayoutChoice.TwoOnTop,
        R.string.arrange_side to LayoutChoice.SideBySide,
        R.string.arrange_one_screen to LayoutChoice.OneScreen,
    )
    androidx.compose.foundation.layout.BoxWithConstraints(androidx.compose.ui.Modifier.fillMaxWidth()) {
        val twoCols = maxWidth >= 480.dp
        androidx.compose.foundation.layout.Column(
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(theme.tight()),
        ) {
            choices.chunked(if (twoCols) 2 else 1).forEach { row ->
                val rowGap = androidx.compose.foundation.layout.Arrangement.spacedBy(theme.tight())
                androidx.compose.foundation.layout.Row(
                    androidx.compose.ui.Modifier.fillMaxWidth(), horizontalArrangement = rowGap,
                ) {
                    row.forEach { (label, value) ->
                        Action(
                            res.getString(label), theme, androidx.compose.ui.Modifier.weight(1f), compact = true,
                        ) { onChoose(value) }
                    }
                    if (twoCols && row.size == 1) {
                        androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.weight(1f))
                    }
                }
            }
        }
    }
    Copy(res.getString(R.string.arrange_again_hint), theme, MetricRole.CAPTION, ColorRole.MUTED)
}

/** The note's text, or null when there is none. */
private fun keepNoteText(note: KeepNote): Int? = when (note) {
    KeepNote.None -> null
    KeepNote.StorageNotReady -> R.string.arrange_storage_not_ready
    KeepNote.SavedUnreadable -> R.string.arrange_saved_unreadable
    KeepNote.CannotRemember -> R.string.arrange_cannot_remember
}

/**
 * Remembering, remembered, not remembered or unconfirmed, with the layout in use (the previous one until a receipt
 * is kept). Only Not remembered offers Try again, a new identification; only Unconfirmed offers Check again, a read.
 */
@Composable
private fun RememberStep(theme: Theme, res: Resources, status: RememberStatus, inUse: Arrangement?,
    onTryAgain: () -> Unit, onCheckAgain: () -> Unit) {
    val (headline, body) = when (status) {
        RememberStatus.Remembered -> R.string.arrange_kept to null
        RememberStatus.NotRemembered -> R.string.arrange_not_remembered to R.string.arrange_not_remembered_body
        RememberStatus.Unconfirmed -> R.string.arrange_unconfirmed to R.string.arrange_unconfirmed_body
        RememberStatus.Remembering, RememberStatus.None ->
            R.string.arrange_remembering to R.string.arrange_remembering_body
    }
    Copy(res.getString(headline), theme, color = ColorRole.ACCENT)
    body?.let { Copy(res.getString(it), theme) }
    inUse?.let { Copy(rolesTextFor(res, it), theme) }
    when (status) {
        RememberStatus.NotRemembered -> Action(res.getString(R.string.arrange_try_again), theme, onTryAgain)
        RememberStatus.Unconfirmed -> Action(res.getString(R.string.arrange_check_again), theme, onCheckAgain)
        else -> Unit
    }
}

@Composable
private fun ArrangeStep(theme: Theme, res: Resources, arrangement: Arrangement, choice: LayoutChoice,
    onGames: (Boolean) -> Unit, onLibrary: (Boolean) -> Unit, onIdentify: () -> Unit, onSwap: () -> Unit, onKeep: () -> Unit) {
    val vertical = arrangement.layout is PhysicalLayout.Vertical
    val single = arrangement.layout is PhysicalLayout.Single
    Copy(res.getString(R.string.arrange_your_screens), theme, color = ColorRole.ACCENT)
    Copy(rolesTextFor(res, arrangement), theme)
    if (!single) {
        val firstLabel = res.getString(if (vertical) R.string.arrange_top_screen else R.string.arrange_left_screen)
        val secondLabel = res.getString(if (vertical) R.string.arrange_bottom_screen else R.string.arrange_right_screen)
        Copy(res.getString(R.string.arrange_games_where), theme, color = ColorRole.ACCENT)
        Action(firstLabel, theme) { onGames(true) }; Action(secondLabel, theme) { onGames(false) }
        Copy(res.getString(R.string.arrange_library_where), theme, color = ColorRole.ACCENT)
        Action(secondLabel, theme) { onLibrary(false) }; Action(firstLabel, theme) { onLibrary(true) }
        Copy(res.getString(R.string.arrange_separate), theme, color = ColorRole.MUTED)
    }
    Action(res.getString(R.string.arrange_identify), theme, onIdentify)
    if (choice == LayoutChoice.OneOnTop || choice == LayoutChoice.TwoOnTop) Action(res.getString(R.string.arrange_swap), theme, onSwap)
    Action(res.getString(R.string.arrange_keep), theme, onKeep)
}

private fun rolesTextFor(res: Resources, arrangement: Arrangement): String {
    fun position(label: Label): String = res.getString(when (val layout = arrangement.layout) {
        is PhysicalLayout.Vertical -> if (layout.top == label) R.string.arrange_pos_top else R.string.arrange_pos_bottom
        is PhysicalLayout.SideBySide -> if (layout.left == label) R.string.arrange_pos_left else R.string.arrange_pos_right
        is PhysicalLayout.Single -> R.string.arrange_pos_only
    })
    fun number(label: Label) = if (label == Label.One) 1 else 2
    return res.getString(R.string.arrange_roles, number(arrangement.roles.gamesOn), position(arrangement.roles.gamesOn),
        number(arrangement.roles.libraryOn), position(arrangement.roles.libraryOn))
}
