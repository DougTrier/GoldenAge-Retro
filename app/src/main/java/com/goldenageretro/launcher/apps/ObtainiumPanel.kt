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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.fontFamily
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.keyboardField
import com.goldenageretro.launcher.keyboardHost
import com.goldenageretro.launcher.rememberKeyboardOnRequest
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import java.text.NumberFormat
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the dialog says now; every case names exactly what happened, never more (baseline 257 UI R1). */
internal sealed interface ObtainiumStatus {
    /** Nothing has been attempted for the draft shown. */
    data object Idle : ObtainiumStatus
    /** One Send is checking Obtainium on this device. */
    data object Checking : ObtainiumStatus
    /** A Send for the draft shown ended with [result]. */
    data class Sent(val result: ObtainiumResult) : ObtainiumStatus
    /** A Send was retired because Goldenage left the screen before dispatch: nothing was sent. */
    data object Stopped : ObtainiumStatus
    /** The draft edit was refused because it would pass the length limit; the draft is unchanged. */
    data object TooLong : ObtainiumStatus
    /** The explicit official-website action's outcome. */
    data class Website(val outcome: ObtainiumWebsite) : ObtainiumStatus
}

/** One admitted Send, owned by one modal and one exact draft; compared by identity. */
internal class ObtainiumSend(val source: String) {
    var job: Job? = null
}

/**
 * One opening of the App sources dialog (baseline 257 UI R1): its memory-only source draft, status and at most one
 * pending Send. Never saved, logged or turned into a setting or a game/provider association. Main thread only. Once
 * [retire]d, nothing it began may act or publish; a new opening is a new object.
 */
internal class ObtainiumModal {
    var draft by mutableStateOf("")
        private set
    var status by mutableStateOf<ObtainiumStatus>(ObtainiumStatus.Idle)
        private set
    var pending by mutableStateOf<ObtainiumSend?>(null)
        private set
    var retired = false
        private set

    /** An edit retires the pending Send and the old outcome first; over the limit it is refused whole, never trimmed. */
    fun edit(text: String) {
        if (retired || text == draft) return
        cancelPending()
        if (text.length > ObtainiumBridge.MAX_URL_LENGTH) { status = ObtainiumStatus.TooLong; return }
        draft = text
        status = ObtainiumStatus.Idle
    }

    /** Admits one Send for the exact draft, or nothing (retired, already pending, or not a valid source). */
    fun begin(): ObtainiumSend? {
        if (retired || pending != null || !ObtainiumBridge.validSource(draft)) return null
        return ObtainiumSend(draft).also { pending = it; status = ObtainiumStatus.Checking }
    }

    /** True while [send] is still this live modal's pending Send for the same draft. */
    fun owns(send: ObtainiumSend): Boolean = !retired && pending === send && draft == send.source

    fun attach(send: ObtainiumSend, job: Job) { if (owns(send)) send.job = job else job.cancel() }

    fun finish(send: ObtainiumSend, result: ObtainiumResult) {
        if (!owns(send)) return
        pending = null
        status = ObtainiumStatus.Sent(result)
    }

    /**
     * Goldenage left the screen: the Send not yet dispatched ends, and says nothing was sent. No resume or retry. With
     * [send], only that exact Send of this live modal and draft ends (257 C2: the preflight's own early return).
     */
    fun stop(send: ObtainiumSend? = null) {
        if (retired || pending == null || (send != null && !owns(send))) return
        cancelPending()
        status = ObtainiumStatus.Stopped
    }

    fun website(outcome: ObtainiumWebsite) { if (!retired && pending == null) status = ObtainiumStatus.Website(outcome) }

    /** Ends this opening: its pending Send is cancelled and nothing it began can act again. */
    fun retire() { if (!retired) { cancelPending(); retired = true } }

    private fun cancelPending() {
        pending?.job?.cancel()
        if (pending != null) pending = null
    }
}

/**
 * Sends [modal]'s draft once (baseline 257 UI R1). The package preflight runs off the main thread; when it returns,
 * the Send must still be [modal]'s own for the same draft and the screen still started ([started], read live), and
 * only then is it dispatched, at once, on the main thread. Edits, stop, Close and a new opening retire it first. If
 * the screen is no longer started when the preflight returns, this exact Send ends as stopped (nothing was sent) even
 * without a stop observer, so progress never stays forever (257 C2). Cancellation propagates; nothing here catches an
 * fatal [Error]: an ordinary RuntimeException ends this exact Send as unavailable; cancellation propagates.
 */
internal fun sendToObtainium(modal: ObtainiumModal, bridge: ObtainiumBridge, scope: CoroutineScope, started: () -> Boolean) {
    if (!started()) return
    val send = modal.begin() ?: return
    val job = scope.launch {
        try {
            val prepared = withContext(Dispatchers.IO) { bridge.prepare(send.source) }
            if (!modal.owns(send)) return@launch
            if (!started()) { modal.stop(send); return@launch }
            val result = when (prepared) {
                is ObtainiumPreparation.Prepared -> bridge.dispatch(prepared)
                is ObtainiumPreparation.Refusal -> prepared.result
            }
            modal.finish(send, result)
        } catch (cancelled: CancellationException) {
            // Cancelled before dispatch (page or scope gone): this exact Send, if still pending, ends as not sent.
            modal.stop(send)
            throw cancelled
        } catch (_: RuntimeException) {
            // Ordinary platform/read failures belong to this exact Send; fatal Errors still propagate.
            modal.finish(send, ObtainiumResult.Unavailable)
        }
    }
    modal.attach(send, job)
}

/**
 * True only while a known [lifecycle] is at least started (257 C2): an unknown owner fails closed, so nothing is
 * dispatched, opened or admitted without a live foreground screen.
 */
internal fun liveStarted(lifecycle: Lifecycle?): Boolean = lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true

/**
 * Moves focus to [requester]'s action (257 C2). Focus that cannot be placed yet (the action not attached) is an
 * expected refusal and changes nothing; cancellation and every other failure propagate.
 */
internal fun focusIfPossible(requester: FocusRequester) {
    try {
        requester.requestFocus()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        // Not attached yet: the person keeps the focus they have.
    }
}

/**
 * The App sources dialog (baseline 257 UI R1): what Obtainium is, one source draft, the exact address it would
 * receive, Send to Obtainium, the separate official website, and Close. Close sits in the pinned header and the
 * actions in a pinned row, outside the bounded scroll, in every state; Back and outside touches close it too. The
 * dialog's own window routes controller input through MainActivity's shared press policy, as the Genres editor does.
 */
@Composable
internal fun ObtainiumSourcesDialog(theme: Theme, modal: ObtainiumModal, onSend: () -> Unit, onWebsite: () -> Unit,
    onClose: () -> Unit) {
    val close = remember { FocusRequester() }
    val gap = theme.metric(MetricRole.GAP).dp
    Dialog(onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ObtainiumDialogInput()
        RegisterLocalCompanionInput()
        com.goldenageretro.launcher.typewriter.TypewriterDialogHost {
        Column(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND)).padding(gap / 2)
            .themedSurface(theme)
            .padding(gap), verticalArrangement = Arrangement.spacedBy(gap / 2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap / 2),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Copy(stringResource(R.string.obtainium_title), theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
                }
                // The focus requester sits on Close itself (257 C2), so initial focus is exactly this action.
                Action(stringResource(R.string.view_close), theme, compact = true, modifier = Modifier.focusRequester(close),
                    action = onClose)
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(gap / 2)) {
                Copy(stringResource(R.string.obtainium_intro), theme)
                Copy(stringResource(R.string.obtainium_field_label), theme, MetricRole.CAPTION, ColorRole.MUTED)
                SourceField(theme, modal.draft, editable = modal.pending == null, onEdit = modal::edit)
                Copy(stringResource(R.string.obtainium_limit, NumberFormat.getIntegerInstance().format(modal.draft.length),
                    NumberFormat.getIntegerInstance().format(ObtainiumBridge.MAX_URL_LENGTH)), theme, MetricRole.CAPTION, ColorRole.MUTED)
                SourceReview(theme, modal.draft)
                obtainiumStatusText(modal.status)?.let {
                    Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                }
                Copy(stringResource(R.string.obtainium_website_note), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap / 2),
                verticalArrangement = Arrangement.spacedBy(gap / 2)) {
                val pending = modal.pending != null
                // Send is offered only for a valid, reviewed draft with no Send pending; while checking it says so.
                if (pending) Copy(stringResource(R.string.obtainium_checking), theme, MetricRole.CAPTION, ColorRole.MUTED)
                else if (ObtainiumBridge.validSource(modal.draft)) {
                    Action(stringResource(R.string.obtainium_send), theme, primary = true, compact = true, action = onSend)
                }
                if (!pending) Action(stringResource(R.string.obtainium_website), theme, compact = true, action = onWebsite)
            }
        }
        // Focus lands on Close, never on the field, so no keyboard opens by itself (INV-307).
        LaunchedEffect(close) { focusIfPossible(close) }
        }
    }
}

/** The source field: shows the draft; A, the D-pad centre or a touch opens the keyboard, focus alone never does. */
@Composable
private fun SourceField(theme: Theme, draft: String, editable: Boolean, onEdit: (String) -> Unit) {
    val entry = rememberKeyboardOnRequest()
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val body = theme.typography(TypeRole.BODY)
    val name = stringResource(R.string.obtainium_field_label)
    Box(Modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .background(theme.ink(ColorRole.INSET), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(if (focused || entry.typing) ColorRole.FOCUS else ColorRole.SURFACE), shape)
        .onFocusChanged { focused = it.isFocused }
        .keyboardHost(entry).padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
        if (draft.isEmpty()) Copy(stringResource(R.string.obtainium_field_hint), theme, color = ColorRole.MUTED)
        BasicTextField(draft, { if (editable) onEdit(it) }, Modifier.fillMaxWidth().keyboardField(entry)
            .semantics { contentDescription = name }, readOnly = !editable,
            textStyle = TextStyle(color = theme.ink(ColorRole.TEXT), fontSize = theme.metric(MetricRole.BODY).sp,
                fontFamily = fontFamily(body), fontWeight = FontWeight(body.weight)),
            cursorBrush = SolidColor(theme.ink(ColorRole.FOCUS)),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }))
    }
}

/** The exact address Obtainium would receive, in full, or why the draft is not yet sendable; never repaired. */
@Composable
private fun SourceReview(theme: Theme, draft: String) {
    when {
        draft.isEmpty() -> Copy(stringResource(R.string.obtainium_review_empty), theme, MetricRole.CAPTION, ColorRole.MUTED)
        ObtainiumBridge.validSource(draft) -> {
            Copy(stringResource(R.string.obtainium_review_title), theme, MetricRole.CAPTION, ColorRole.MUTED)
            Copy(draft, theme, color = ColorRole.TEXT)
        }
        else -> Copy(stringResource(R.string.obtainium_review_invalid), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
}

/** The dialog's status line, or none while idle or checking (the action row says "checking"). */
internal fun obtainiumStatusText(status: ObtainiumStatus): Int? = when (status) {
    ObtainiumStatus.Idle, ObtainiumStatus.Checking -> null
    ObtainiumStatus.Stopped -> R.string.obtainium_stopped
    ObtainiumStatus.TooLong -> R.string.obtainium_too_long
    is ObtainiumStatus.Website -> when (status.outcome) {
        ObtainiumWebsite.Opened -> R.string.obtainium_website_opened
        ObtainiumWebsite.Refused -> R.string.obtainium_website_refused
    }
    is ObtainiumStatus.Sent -> when (status.result) {
        ObtainiumResult.OpenedForReview -> R.string.obtainium_opened
        ObtainiumResult.Missing -> R.string.obtainium_missing
        ObtainiumResult.Unavailable -> R.string.obtainium_unavailable
        ObtainiumResult.Untrusted -> R.string.obtainium_untrusted
        ObtainiumResult.Unsupported -> R.string.obtainium_unsupported
        ObtainiumResult.Refused -> R.string.obtainium_refused
        ObtainiumResult.InvalidSource -> R.string.obtainium_review_invalid
    }
}

/** Owns this dialog's input callback only, as the Genres editor does; a replacement window's callback is never cleared. */
@Composable
private fun ObtainiumDialogInput() {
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
