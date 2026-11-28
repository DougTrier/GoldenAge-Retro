/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreState
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The explicit ScreenScraper genre-source preference, for the existing account pane (baseline 440; INV-44/47/52/89–96/
 * 117/152/159/166). It owns one accepted [SourceGenreControlSession] over [access] on the caller's Main [scope] and
 * closes it when it leaves composition. Opening only reads; only the user's Turn on/Turn off sends a control, and only
 * an uncertain command can be retried exactly. A changed [refreshKey] (for example the account's observed sign-in
 * revision) asks for one current read; nothing is ever submitted on composition or refresh.
 *
 * The current preference comes only from the session's last verified read: unknown is never shown as off, an
 * acknowledgment is never shown as the current setting, and an enabled source whose sign-in was revoked is shown as
 * unavailable and never switched back on. Content flows inside the caller's already scrolling pane; this adds no
 * dialog, Save step, palette or timer.
 *
 * Integration (Sol, after handoff): place it in the ScreenScraper account Pane with `refreshKey` bound to the account
 * observation. [scope] defaults to this composition's scope; pass a longer-lived Main owner if admitted store work
 * should outlive the pane. [access] defaults to the process-shared store; tests inject a real disposable store.
 */
@Composable
internal fun SourceGenreControls(theme: Theme, refreshKey: Any?, modifier: Modifier = Modifier,
    access: SourceGenreControlAccess? = null, scope: CoroutineScope = rememberCoroutineScope()) {
    val context = LocalContext.current
    val owner = access ?: remember(context) { SourceGenreControlAccess.open(context) }
    val reads = remember(owner, scope) { FreshReads(owner) }
    val session = remember(reads, scope) { SourceGenreControlSession(scope, reads) }
    DisposableEffect(session) { onDispose { session.close() } }
    val view by session.state.collectAsState()
    val fresh by reads.freshThrough.collectAsState()
    // The key this session opened with is already read; only a later different key asks for one current read.
    val pending = remember(session) { PendingRefresh(refreshKey) }
    LaunchedEffect(session, refreshKey, view.status, fresh) { pending.advance(refreshKey, fresh, session, reads) }
    SourceGenreControlsContent(theme, view, modifier, onEnable = { session.request(true) },
        onDisable = { session.request(false) }, onRetry = { session.retry() }, onRefresh = { session.refresh() })
}

/**
 * One changed account key waiting for a current read (Root C1). It is satisfied only by a read that began after the
 * change: either a refresh the session actually admits, or, while the session is busy, the read that every session
 * operation ends with, which [FreshReads] guarantees started after the request. Never a timer, poll, queue or control.
 */
private class PendingRefresh(var seen: Any?) {
    private var ticket: Long? = null
    private var ticketKey: Any? = null

    fun advance(key: Any?, fresh: Long, session: SourceGenreControlSession, reads: FreshReads) {
        if (seen == key) {
            ticket = null
            ticketKey = null
            return
        }
        val waiting = ticket
        val satisfied = waiting != null && ticketKey == key && fresh >= waiting
        if (satisfied || session.refresh()) {
            seen = key
            ticket = null
            ticketKey = null
        } else if (waiting == null || ticketKey != key) {
            ticket = reads.request()
            ticketKey = key
        }
    }
}

/**
 * The session's access, reading again when a fresh read was requested while a read was already in flight, so a read
 * returned after a request always began after it. Bounded by the requests actually made; controls pass straight
 * through. [freshThrough] is the newest request a completed read is known to cover.
 */
private class FreshReads(private val access: SourceGenreControlAccess) : SourceGenreControlAccess {
    private val issued = AtomicLong()
    val freshThrough = MutableStateFlow(0L)

    fun request(): Long = issued.incrementAndGet()

    override suspend fun state(): SourceGenreState {
        while (true) {
            val before = issued.get()
            val read = access.state()
            if (issued.get() == before) {
                freshThrough.update { maxOf(it, before) }
                return read
            }
        }
    }

    override suspend fun control(request: SourceGenreControl): SourceGenreWrite = access.control(request)
}

/**
 * The presentation of one [view]: section label, short explanation, the verified current setting, a separate line
 * for the user's not yet confirmed choice, the last outcome, and the actions that make sense now. Every word comes from
 * resources; nothing technical (IDs, revisions, codes) is shown.
 */
@Composable
internal fun SourceGenreControlsContent(theme: Theme, view: SourceGenreControlView, modifier: Modifier = Modifier,
    onEnable: () -> Unit, onDisable: () -> Unit, onRetry: () -> Unit, onRefresh: () -> Unit) {
    Column(modifier.fillMaxWidth().testTag(SOURCE_GENRES_TAG),
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        Copy(stringResource(R.string.source_genres_title), theme, MetricRole.BODY, ColorRole.TEXT, weight = 600)
        Copy(stringResource(R.string.source_genres_explanation), theme, MetricRole.CAPTION, ColorRole.MUTED)
        Copy(stringResource(currentText(view)), theme, color = currentColor(view))
        desiredText(view)?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED) }
        statusText(view)?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            val current = view.current
            if (view.status != SourceGenreControlStatus.Closed) {
                // Off can be turned on only when the source may currently be enabled; otherwise sign-in is explained.
                if (current != null && !current.enabled && current.canEnable) {
                    Action(stringResource(R.string.source_genres_turn_on), theme,
                        Modifier.testTag(SOURCE_GENRES_ENABLE), action = onEnable)
                }
                if (current?.enabled == true) {
                    Action(stringResource(R.string.source_genres_turn_off), theme,
                        Modifier.testTag(SOURCE_GENRES_DISABLE), action = onDisable)
                }
                if (view.status is SourceGenreControlStatus.Uncertain) {
                    Action(stringResource(R.string.source_genres_retry), theme,
                        Modifier.testTag(SOURCE_GENRES_RETRY), action = onRetry)
                }
                if (offersRefresh(view)) {
                    Action(stringResource(R.string.source_genres_refresh), theme,
                        Modifier.testTag(SOURCE_GENRES_REFRESH), action = onRefresh)
                }
            }
        }
    }
}

/** Test tags of the component and each of its actions; stable presentation hooks, not user-visible text. */
internal const val SOURCE_GENRES_TAG = "source-genres"
internal const val SOURCE_GENRES_ENABLE = "source-genres-enable"
internal const val SOURCE_GENRES_DISABLE = "source-genres-disable"
internal const val SOURCE_GENRES_RETRY = "source-genres-retry"
internal const val SOURCE_GENRES_REFRESH = "source-genres-refresh"

/** The verified current setting only; unknown and loading are never shown as Off. */
private fun currentText(view: SourceGenreControlView): Int {
    val current = view.current
    return when {
        current == null && view.status == SourceGenreControlStatus.Loading -> R.string.source_genres_current_loading
        current == null -> R.string.source_genres_current_unknown
        current.enabled && current.authorized -> R.string.source_genres_current_on
        current.enabled -> R.string.source_genres_current_unavailable
        current.canEnable -> R.string.source_genres_current_off
        else -> R.string.source_genres_current_off_unavailable
    }
}

private fun currentColor(view: SourceGenreControlView): ColorRole = when {
    view.current == null -> ColorRole.MUTED
    view.current.enabled && view.current.authorized -> ColorRole.ACCENT
    else -> ColorRole.TEXT
}

/** The user's choice while it is not the confirmed current setting, kept apart from it. */
private fun desiredText(view: SourceGenreControlView): Int? {
    val desired = view.desired ?: return null
    if (view.status !is SourceGenreControlStatus.Pending && view.current?.enabled == desired &&
        view.status !is SourceGenreControlStatus.Uncertain) return null
    return if (desired) R.string.source_genres_desired_on else R.string.source_genres_desired_off
}

/** The last outcome in plain words; a reply is only "saved" for an actual acknowledgment. */
private fun statusText(view: SourceGenreControlView): Int? = when (val status = view.status) {
    SourceGenreControlStatus.Loading, SourceGenreControlStatus.Idle, SourceGenreControlStatus.Closed -> null
    is SourceGenreControlStatus.Pending -> R.string.source_genres_status_pending
    is SourceGenreControlStatus.Acknowledged ->
        if (view.current == null) R.string.source_genres_status_saved_unread else R.string.source_genres_status_saved
    is SourceGenreControlStatus.Refused -> refusedText(status.reason)
    is SourceGenreControlStatus.Uncertain -> R.string.source_genres_status_uncertain
    SourceGenreControlStatus.StorageUnavailable -> R.string.source_genres_status_unreadable
}

private fun refusedText(reason: SourceGenreWrite.Reason): Int = when (reason) {
    SourceGenreWrite.Reason.UNAUTHORIZED -> R.string.source_genres_refused_sign_in
    SourceGenreWrite.Reason.WRONG_GENERATION, SourceGenreWrite.Reason.OUTCOME_EXPIRED,
    SourceGenreWrite.Reason.SOURCE_CHANGED, SourceGenreWrite.Reason.PROVIDER_CHANGED,
    SourceGenreWrite.Reason.CONFLICT -> R.string.source_genres_refused_changed
    // Bounded authority count or exhausted revision/epoch counters, not proof that the disk is full.
    SourceGenreWrite.Reason.CAPACITY -> R.string.source_genres_refused_limit
    else -> R.string.source_genres_refused_other
}

/** A current read is offered when the setting is unknown or the last outcome needs checking; never while loading. */
private fun offersRefresh(view: SourceGenreControlView): Boolean = when (view.status) {
    SourceGenreControlStatus.Loading, SourceGenreControlStatus.Closed -> false
    is SourceGenreControlStatus.Refused, is SourceGenreControlStatus.Uncertain,
    SourceGenreControlStatus.StorageUnavailable -> true
    else -> view.current == null
}
