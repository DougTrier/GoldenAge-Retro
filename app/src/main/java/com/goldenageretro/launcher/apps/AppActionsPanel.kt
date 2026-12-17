/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.themedSurface
import android.view.KeyEvent
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Apps page's one active dialog (baseline 258): exactly one of these owns input at a time, compared by identity, so
 * an older dialog's work can never act for a newer one. App sources keeps its own reviewed Obtainium state unchanged.
 */
internal sealed class AppsModal {
    class Sources(val modal: ObtainiumModal) : AppsModal()
    class Actions(val modal: AppActionsModal) : AppsModal()
    class Home(val modal: HomeModal) : AppsModal()

    /** Ends this dialog: unsent work is cancelled and nothing it began can act again. */
    fun retire() {
        when (this) {
            is Sources -> modal.retire()
            is Actions -> modal.retire()
            is Home -> modal.retire()
        }
    }

    /** Goldenage left the screen: unsent work ends and says nothing was sent or opened. No resume or retry. */
    fun stop() {
        when (this) {
            is Sources -> modal.stop()
            is Actions -> modal.stop()
            is Home -> modal.stop()
        }
    }
}

/** One admitted platform request of a dialog (an App info preparation or a Home read); compared by identity. */
internal class AppOperation {
    var job: Job? = null
}

/** What the App actions dialog says now; each case names exactly what happened (baseline 258). */
internal sealed interface AppActionsStatus {
    data object Idle : AppActionsStatus
    /** One App info request is being checked. */
    data object Checking : AppActionsStatus
    /** Android's answer to the App info request: accepted only, or a named refusal. */
    data class Answered(val outcome: AppManagementOutcome) : AppActionsStatus
    /** The app could not be opened; it may have just been removed. */
    data object OpenFailed : AppActionsStatus
    /** Goldenage left the screen before asking Android: nothing was opened. */
    data object Stopped : AppActionsStatus
    /** The app list was read again before Android was asked: nothing was opened. */
    data object ListChanged : AppActionsStatus
}

/**
 * One opening of App actions for exactly [entry], the activity and profile shown on its tile, and the list occurrence it
 * was shown in (baseline 258). Memory only; never saved. Main thread only. Once [retire]d nothing it began may act.
 * When the list is read again it follows the new occurrence only while the exact entry is still listed; otherwise it
 * is [gone] and offers only Close.
 */
internal class AppActionsModal(val entry: AppEntry, occurrence: Any) {
    var occurrence: Any = occurrence
        private set
    var status by mutableStateOf<AppActionsStatus>(AppActionsStatus.Idle)
        private set
    var pending by mutableStateOf<AppOperation?>(null)
        private set
    var gone by mutableStateOf(false)
        private set
    var retired = false
        private set
    /**
     * The rendered actions' occurrence (258 C2): every Open/App info callback carries the token it was rendered with.
     * Admitting one, and every status change, replaces it at once, so a duplicate or older callback never acts again;
     * the re-rendered actions carry the new token.
     */
    var token by mutableStateOf(Any())
        private set

    /** True while Open and App info may act for the [current] list occurrence. */
    fun canAct(current: Any): Boolean = !retired && !gone && pending == null && occurrence === current

    /** Admits one action rendered with [rendered] for the [current] occurrence, retiring that rendering; else false. */
    fun admit(rendered: Any, current: Any): Boolean {
        if (rendered !== token || !canAct(current)) return false
        token = Any()
        return true
    }

    /** Begins the App info request just admitted, or nothing. */
    fun begin(current: Any): AppOperation? {
        if (!canAct(current)) return null
        return AppOperation().also { pending = it; show(AppActionsStatus.Checking) }
    }

    /** True while [op] is this live dialog's pending request. */
    fun pendingIs(op: AppOperation): Boolean = !retired && pending === op

    fun attach(op: AppOperation, job: Job) { if (pendingIs(op)) op.job = job else job.cancel() }

    fun finish(op: AppOperation, outcome: AppManagementOutcome) {
        if (!pendingIs(op)) return
        pending = null
        show(AppActionsStatus.Answered(outcome))
    }

    /** The screen stopped: the unsent request (or only [op], when given) ends; nothing was opened. */
    fun stop(op: AppOperation? = null) {
        if (retired || (op != null && pending !== op)) return
        token = Any()
        if (pending == null) return
        cancelPending()
        show(AppActionsStatus.Stopped)
    }

    /**
     * Ends exactly [op] because the list no longer offers this app as it was (258 C2): read again, or the entry is no
     * longer listed even under the same occurrence. Nothing was opened; unlisted makes the dialog [gone].
     */
    fun endUnlisted(op: AppOperation, next: Any, stillListed: Boolean) {
        if (!pendingIs(op)) return
        cancelPending()
        show(AppActionsStatus.ListChanged)
        occurrence = next
        if (!stillListed) gone = true
    }

    /** The list was read again: unsent work ends; the dialog follows [next] only if its exact entry is [stillListed]. */
    fun listChanged(next: Any, stillListed: Boolean) {
        if (retired || next === occurrence) return
        if (pending != null) { cancelPending(); show(AppActionsStatus.ListChanged) } else token = Any()
        occurrence = next
        if (!stillListed) gone = true
    }

    fun openFailed() { if (!retired && pending == null) show(AppActionsStatus.OpenFailed) }

    fun retire() { if (!retired) { cancelPending(); retired = true; token = Any() } }

    private fun show(next: AppActionsStatus) { status = next; token = Any() }

    private fun cancelPending() {
        pending?.job?.cancel()
        if (pending != null) pending = null
    }
}

/**
 * Asks Android for [modal]'s exact app's information screen, once (baseline 258). The adapter's preparation runs off
 * the main thread; back on the main thread, with no suspension before the request, it must still be [modal]'s pending
 * request, for the same list occurrence ([occurrence], read live), with the exact entry still listed ([listed]) and the
 * page alive and started ([started]); only then is `details` called. Otherwise this exact request ends, named, as not
 * sent; it never stays Checking (258 C2). Call it only after [AppActionsModal.admit].
 * Cancellation propagates first; an ordinary RuntimeException ends this request as unavailable; fatal Errors propagate.
 */
internal fun openAppInfo(modal: AppActionsModal, management: AppManagement, scope: CoroutineScope,
    occurrence: () -> Any, listed: () -> Boolean, started: () -> Boolean) {
    val current = occurrence()
    if (!started() || !listed()) return
    val op = modal.begin(current) ?: return
    val job = scope.launch {
        try {
            val prepared = withContext(Dispatchers.IO) { management.prepare(modal.entry) }
            if (!modal.pendingIs(op)) return@launch
            val now = occurrence()
            if (modal.occurrence !== now || !listed()) { modal.endUnlisted(op, now, listed()); return@launch }
            if (!started()) { modal.stop(op); return@launch }
            val outcome = when (prepared) {
                // The prepared entry must be exactly this dialog's activity and profile; never another one.
                is AppManagementPreparation.Prepared ->
                    if (prepared.entry == modal.entry) management.details(prepared) else AppManagementOutcome.Unsupported
                is AppManagementPreparation.Rejected -> prepared.outcome
            }
            modal.finish(op, outcome)
        } catch (cancelled: CancellationException) {
            modal.stop(op)
            throw cancelled
        } catch (_: RuntimeException) {
            modal.finish(op, AppManagementOutcome.Unavailable)
        }
    }
    modal.attach(op, job)
}

/**
 * The App actions dialog (baseline 258): the exact app's name ([label]: Android's profile-badged name when it could be
 * read, else the app's own name, never called badged) and package, Open, App info, what Android controls, and Close,
 * pinned in every state; Back closes it too. Open and App info carry the token they were rendered with (258 C2).
 * Nothing here uninstalls, updates or changes an app.
 */
@Composable
internal fun AppActionsDialog(theme: Theme, modal: AppActionsModal, label: String?, onOpen: (Any) -> Unit,
    onInfo: (Any) -> Unit, onClose: () -> Unit) {
    val rendered = modal.token
    AppsDialogFrame(theme, label ?: modal.entry.label, modal.entry.component.packageName, onClose,
        adaptiveActions = true,
        content = {
            Copy(stringResource(R.string.apps_actions_help), theme, MetricRole.CAPTION, ColorRole.MUTED)
            if (modal.gone) Copy(stringResource(R.string.apps_actions_gone), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            actionsStatus(modal.status)?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        },
        actions = {
            when {
                modal.gone -> Unit
                modal.pending != null -> Copy(stringResource(R.string.apps_actions_checking), theme, MetricRole.CAPTION, ColorRole.MUTED)
                else -> {
                    Action(stringResource(R.string.apps_actions_open), theme, primary = true, compact = true) { onOpen(rendered) }
                    Action(stringResource(R.string.apps_actions_info), theme, compact = true) { onInfo(rendered) }
                    // Add to or Remove from Library, Uninstall and Store page (IMP-07.07, baseline 590).
                    AppLibraryActions(theme, modal.entry)
                    // With an icon pack chosen: keep this app's own icon, or take the pack's (current profile only, INV-5D-12).
                    if (modal.entry.user == android.os.Process.myUserHandle()) {
                        com.goldenageretro.launcher.appearance.AppIconChoice(theme, modal.entry.component)
                    }
                }
            }
        })
}

/** The dialog's status line, or none while idle or checking (the action row says "checking"). */
private fun actionsStatus(status: AppActionsStatus): Int? = when (status) {
    AppActionsStatus.Idle, AppActionsStatus.Checking -> null
    AppActionsStatus.OpenFailed -> R.string.apps_actions_open_failed
    AppActionsStatus.Stopped -> R.string.apps_actions_stopped
    AppActionsStatus.ListChanged -> R.string.apps_actions_list_changed
    is AppActionsStatus.Answered -> outcomeText(status.outcome)
}

/**
 * Android's answer, said truthfully (258 C2): accepted means only that Android accepted the request, not that its screen
 * visibly opened or anything changed; refusals are named.
 */
internal fun outcomeText(outcome: AppManagementOutcome): Int = when (outcome) {
    AppManagementOutcome.OpenedAppInfo -> R.string.apps_info_opened
    AppManagementOutcome.OpenedHome -> R.string.apps_home_opened
    AppManagementOutcome.OpenedHomeSettings -> R.string.apps_home_settings_opened
    AppManagementOutcome.Unavailable -> R.string.apps_manage_unavailable
    AppManagementOutcome.Unsupported -> R.string.apps_manage_unsupported
    AppManagementOutcome.Refused -> R.string.apps_manage_refused
}

/**
 * The Apps dialogs' shared frame (baseline 258): a themed full-window dialog with its title and pinned Close (which takes
 * focus first, directly on the action), a bounded scrolling body, and a pinned wrapping action row, so Close and the
 * actions stay reachable with large text and small windows. Its window routes controller input through MainActivity's
 * shared press policy, as the Genres and App sources dialogs do.
 */
@Composable
internal fun AppsDialogFrame(theme: Theme, title: String, subtitle: String?, onClose: () -> Unit,
    adaptiveActions: Boolean = false,
    content: @Composable ColumnScope.() -> Unit, actions: @Composable FlowRowScope.() -> Unit) {
    val close = remember { FocusRequester() }
    val gap = theme.metric(MetricRole.GAP).dp
    Dialog(onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        AppsDialogInput()
        RegisterLocalCompanionInput()
        Column(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND)).padding(gap / 2)
            .themedSurface(theme)
            .padding(gap), verticalArrangement = Arrangement.spacedBy(gap / 2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap / 2),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Copy(title, theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 3)
                    subtitle?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2) }
                }
                Action(stringResource(R.string.view_close), theme, compact = true, modifier = Modifier.focusRequester(close),
                    action = onClose)
            }
            if (adaptiveActions) AppsDialogOverflow1000(theme, content, actions) else {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(gap / 2), content = content)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 2), content = actions)
            }
        }
        // Focus lands on Close, so no action acts by itself when the dialog appears.
        LaunchedEffect(close) { focusIfPossible(close) }
    }
}

/** Owns this dialog's input callback only; a replacement window's callback is never cleared (Genres/App sources pattern). */
@Composable
private fun AppsDialogInput() {
    val activity = LocalActivity.current as? MainActivity
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(activity, window) {
        val previous = window?.callback
        val installed = if (activity != null && previous != null) object : Window.Callback by previous {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean = activity.dispatchControllerInput(event) {
                if (window.callback === this) previous.dispatchKeyEvent(it) else true
            }
        } else null
        if (window != null && installed != null) window.callback = installed
        onDispose {
            if (window != null && installed != null && window.callback === installed) window.callback = previous
        }
    }
}

/** Where focus may return when a dialog closes: a still-current header control, or one exact tile by its key. */
internal sealed interface FocusReturn {
    class Control(val requester: FocusRequester) : FocusReturn
    class Tile(val key: String) : FocusReturn
}

/** A tile's stable key: its exact activity and profile serial, as the grid keys it (INV-5D-12). */
internal fun tileKey(entry: AppEntry): String = entry.component.flattenToString() + "/" + entry.userSerial

/**
 * A visible presentation value (badged label or icon, 258 C2) read off the main thread, or null when Android could not
 * provide it now: the caller then shows its truthful fallback. Cancellation propagates first, so an obsolete read never
 * publishes; an ordinary RuntimeException is an unavailable presentation; fatal Errors propagate.
 */
internal suspend fun <T> presentationOrNull(read: () -> T?): T? = try {
    withContext(Dispatchers.IO) { read() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: RuntimeException) {
    null
}
