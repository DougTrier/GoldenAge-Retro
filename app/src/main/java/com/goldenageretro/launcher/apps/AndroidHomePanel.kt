/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Android home chooser knows now (baseline 258). */
internal sealed interface HomeState {
    /** The current profile's Home screens are being read. */
    data object Reading : HomeState
    /** A complete read: [read]'s targets, possibly none; never confused with a failed read. */
    class Ready(val read: AndroidHomeRead.Complete) : HomeState
    /** The read failed with a named outcome; nothing is listed and nothing is guessed. */
    class Failed(val outcome: AppManagementOutcome) : HomeState
    /** Goldenage left the screen before the read finished; nothing was read or opened. */
    data object Stopped : HomeState
}

/**
 * One opening of the Android home chooser (baseline 258). Memory only; main thread only. At most one read is pending;
 * a target may be chosen only from the exact complete read shown, by the target object itself (its ComponentName is the
 * dispatch identity; its label is only shown). Once [retire]d nothing it began may act.
 */
internal class HomeModal {
    var state by mutableStateOf<HomeState>(HomeState.Reading)
        private set
    var pending by mutableStateOf<AppOperation?>(null)
        private set
    /** Android's answer to the last explicit request made from this dialog, if any. */
    var outcome by mutableStateOf<AppManagementOutcome?>(null)
        private set
    var retired = false
        private set
    /**
     * The rendered dialog's occurrence (258 C2): every row, Read again and Home settings callback carries the token it
     * was rendered with. Admitting one, and every state or answer change, replaces it at once, so a duplicate or older
     * callback can never dispatch again or replace a later read or answer; re-rendered actions carry the new token.
     */
    var token by mutableStateOf(Any())
        private set

    /** Admits choosing [target] from the actions rendered with [rendered], retiring that rendering; else false. */
    fun admitChoice(rendered: Any, target: AndroidHomeTarget): Boolean {
        if (rendered !== token || !canChoose(target)) return false
        token = Any()
        return true
    }

    /** Admits Read again or Home settings rendered with [rendered], retiring that rendering; else false. */
    fun admitAction(rendered: Any): Boolean {
        if (rendered !== token || !canAsk()) return false
        token = Any()
        return true
    }

    fun beginRead(): AppOperation? {
        if (retired || pending != null) return null
        outcome = null
        state = HomeState.Reading
        token = Any()
        return AppOperation().also { pending = it }
    }

    fun pendingIs(op: AppOperation): Boolean = !retired && pending === op

    fun attach(op: AppOperation, job: kotlinx.coroutines.Job) { if (pendingIs(op)) op.job = job else job.cancel() }

    fun finishRead(op: AppOperation, read: AndroidHomeRead) {
        if (!pendingIs(op)) return
        pending = null
        state = when (read) {
            is AndroidHomeRead.Complete -> HomeState.Ready(read)
            is AndroidHomeRead.Failed -> HomeState.Failed(read.outcome)
        }
        token = Any()
    }

    /** The screen stopped: the unfinished read (or only [op], when given) ends; nothing was opened. */
    fun stop(op: AppOperation? = null) {
        if (retired || (op != null && pending !== op)) return
        token = Any()
        if (pending == null) return
        pending?.job?.cancel()
        pending = null
        state = HomeState.Stopped
        token = Any()
    }

    /** True when [target] is one of the targets of the exact complete read shown and nothing is pending. */
    fun canChoose(target: AndroidHomeTarget): Boolean {
        val ready = state as? HomeState.Ready ?: return false
        return !retired && pending == null && ready.read.targets.any { it === target }
    }

    /** True while an explicit main-thread request (open a target, Home settings) may be made from this dialog. */
    fun canAsk(): Boolean = !retired && pending == null

    fun answered(result: AppManagementOutcome) { if (canAsk()) { outcome = result; token = Any() } }

    fun retire() {
        if (retired) return
        pending?.job?.cancel()
        pending = null
        retired = true
        token = Any()
    }
}

/**
 * Reads the current profile's Home screens once, off the main thread (baseline 258). The result is shown only while it
 * is still [modal]'s pending read and the page alive and started ([started]); a stop ends it as not read. Cancellation
 * propagates first; an ordinary RuntimeException is an unavailable read; fatal Errors propagate. No retry by itself.
 */
internal fun readHomes(modal: HomeModal, management: AppManagement, scope: CoroutineScope, started: () -> Boolean) {
    if (!started()) return
    val op = modal.beginRead() ?: return
    val job = scope.launch {
        try {
            val read = withContext(Dispatchers.IO) { management.homes() }
            if (!modal.pendingIs(op)) return@launch
            if (!started()) { modal.stop(op); return@launch }
            modal.finishRead(op, read)
        } catch (cancelled: CancellationException) {
            modal.stop(op)
            throw cancelled
        } catch (_: RuntimeException) {
            modal.finishRead(op, AndroidHomeRead.Failed(AppManagementOutcome.Unavailable))
        }
    }
    modal.attach(op, job)
}

/**
 * The Android home chooser (baseline 258): the other Home screens on this profile, each by its name and package, chosen
 * explicitly; Android's own Home app settings as a separate action; Close pinned in every state. Goldenage never picks
 * a Home screen by itself, never sends a plain Home request that could come back here, and changes no default. Every
 * callback carries the token it was rendered with (258 C2). An empty list means only that Android listed none to
 * Goldenage on this profile, never that none is installed.
 */
@Composable
internal fun AndroidHomeDialog(theme: Theme, modal: HomeModal, onChoose: (Any, AndroidHomeTarget) -> Unit,
    onReadAgain: (Any) -> Unit, onSettings: (Any) -> Unit, onClose: () -> Unit) {
    val rendered = modal.token
    AppsDialogFrame(theme, stringResource(R.string.apps_home_title), null, onClose,
        content = {
            Copy(stringResource(R.string.apps_home_help), theme, MetricRole.CAPTION, ColorRole.MUTED)
            modal.outcome?.let { Copy(stringResource(outcomeText(it)), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            when (val state = modal.state) {
                HomeState.Reading -> Copy(stringResource(R.string.apps_home_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
                HomeState.Stopped -> Copy(stringResource(R.string.apps_home_stopped), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                is HomeState.Failed -> Copy(stringResource(R.string.apps_home_failed, stringResource(outcomeText(state.outcome))),
                    theme, MetricRole.CAPTION, ColorRole.ACCENT)
                is HomeState.Ready -> if (state.read.targets.isEmpty()) {
                    Copy(stringResource(R.string.apps_home_none), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                } else state.read.targets.forEach { target ->
                    // One row per exact component: the name to recognise it, the package to tell equal names apart.
                    Row(Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Copy(target.label, theme, maxLines = 2)
                            Copy(target.component.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
                        }
                        Action(stringResource(R.string.apps_home_open_this), theme, compact = true,
                            description = stringResource(R.string.apps_home_open_named, target.label)) { onChoose(rendered, target) }
                    }
                }
            }
        },
        actions = {
            if (modal.pending == null) {
                if (modal.state !is HomeState.Reading) {
                    Action(stringResource(R.string.apps_home_read_again), theme, compact = true) { onReadAgain(rendered) }
                }
                Action(stringResource(R.string.apps_home_settings), theme, compact = true) { onSettings(rendered) }
            }
        })
}
