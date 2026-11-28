/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.content.res.Resources
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.ManualTopic
import com.goldenageretro.persistence.DatabaseUpgradeStatus
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.AppsStatus
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/*
 * The minimal screen's colours and sizes are the default theme's values written here on purpose: this screen must draw
 * when the theme system, the database and every saved setting are broken (IMPLEMENTATION-BASELINE-54 decision 5).
 */
private val Background = Color(0xFF071327)
private val Surface = Color(0xFF10233D)
private val Text = Color(0xFFEEF4FF)
private val Muted = Color(0xFFBCCFE3)
private val Accent = Color(0xFFF1CF8D)
private val Focus = Color(0xFF6AF5EB)

private enum class RecoveryMode { MAIN, HELP, APPS }

/** Data class tracking paired controller key press state. */
private data class ArmedPress(val code: Int, val deviceId: Int, val downTime: Long, val viewToken: Long)

/** The completion closure captures the rendered action from key down, never from a later render. */
private data class ChoicePress(
    val code: Int,
    val deviceId: Int,
    val source: Int,
    val downTime: Long,
    val complete: () -> Unit
)

/** Monotonically increasing opaque token generator to guarantee no A->B->A token reuse. */
private class RecoveryTokens {
    private var sequence: Long = 0L
    fun next(): Long = ++sequence
}

/**
 * Safely resolves a string resource with compiled English fallback.
 * Rethrows cancellation; catches ordinary platform exceptions so the shell always renders.
 * All JVM Errors propagate naturally without catch boilerplate.
 */
internal fun safeString(
    resources: Resources?,
    resId: Int,
    fallback: String,
    vararg formatArgs: Any
): String {
    if (resources == null) return fallback
    return try {
        if (formatArgs.isEmpty()) {
            resources.getString(resId)
        } else {
            resources.getString(resId, *formatArgs)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        if (formatArgs.isEmpty()) {
            fallback
        } else {
            try {
                String.format(fallback, *formatArgs)
            } catch (_: Exception) {
                fallback
            }
        }
    }
}

/**
 * The minimal screen (INV-23 level 4; IMPLEMENTATION-BASELINE-260): reads no database, no theme and no settings,
 * and always offers a way out through Android's own Home chooser, Android settings, and App info.
 *
 * System escapes remain reachable in the same bounded scroller across all sub-views.
 * Supports additive [retryPending], [retryFailed], [starting], and [restoring] arguments for root startup durability integration.
 */
@Composable
internal fun RecoveryScreen(
    tryAgain: () -> Unit,
    retryPending: Boolean = false,
    retryFailed: Boolean = false,
    starting: Boolean = false,
    restoring: Boolean = false,
    upgrading: DatabaseUpgradeStatus.Phase? = null
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val accessibility = remember(context) {
        try {
            context.getSystemService(AccessibilityManager::class.java)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    val scroll = rememberLazyListState()

    val tokens = remember { RecoveryTokens() }

    val alive = remember(view, lifecycle) { AtomicBoolean(true) }
    var hasWindowFocus by remember(view) { mutableStateOf(view.hasWindowFocus()) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }

    var viewToken by remember { mutableStateOf(tokens.next()) }
    var actionToken by remember { mutableStateOf(tokens.next()) }
    var helpReadToken by remember { mutableStateOf(tokens.next()) }
    var appsReadToken by remember { mutableStateOf(tokens.next()) }

    var mode by remember { mutableStateOf(RecoveryMode.MAIN) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var activeArmedPress by remember { mutableStateOf<ArmedPress?>(null) }

    // Focus restoration
    val helpOrigin = remember { FocusRequester() }
    val appsOrigin = remember { FocusRequester() }
    var pendingFocusReturn by remember { mutableStateOf<FocusRequester?>(null) }
    var focusReturnTarget by remember { mutableStateOf<FocusRequester?>(null) }
    var focusReturnViewToken by remember { mutableStateOf(0L) }
    var focusReturnFrameArmed by remember { mutableStateOf(false) }

    // Offline help state
    var helpTopics by remember { mutableStateOf<List<ManualTopic>?>(null) }
    var selectedTopic by remember { mutableStateOf<ManualTopic?>(null) }
    var helpLoadJob by remember { mutableStateOf<Job?>(null) }

    // Installed apps state
    var appsSnapshot by remember { mutableStateOf<RecoveryAppsSnapshot?>(null) }
    var appsLoading by remember { mutableStateOf(false) }
    var appsLoadJob by remember { mutableStateOf<Job?>(null) }

    fun cancelFocusReturn() {
        focusReturnTarget = null
        focusReturnViewToken = 0L
        focusReturnFrameArmed = false
    }

    fun retireHelpRead() {
        helpReadToken = tokens.next()
        helpLoadJob?.cancel()
        helpLoadJob = null
    }

    fun retireAppsRead() {
        appsReadToken = tokens.next()
        appsLoadJob?.cancel()
        appsLoadJob = null
        appsLoading = false
    }

    fun retireAllUnsent() {
        actionToken = tokens.next()
        retireHelpRead()
        retireAppsRead()
        activeArmedPress = null
        cancelFocusReturn()
        pendingFocusReturn = null
    }

    fun returnToMain() {
        viewToken = tokens.next()
        actionToken = tokens.next()
        retireHelpRead()
        retireAppsRead()
        mode = RecoveryMode.MAIN
        selectedTopic = null
        activeArmedPress = null

        val target = pendingFocusReturn
        pendingFocusReturn = null
        if (target != null) {
            focusReturnTarget = target
            focusReturnViewToken = viewToken
            focusReturnFrameArmed = true
        } else {
            cancelFocusReturn()
        }
    }

    fun tryAdmitAction(
        renderedActionToken: Long,
        renderedViewToken: Long,
        renderedMode: RecoveryMode,
        renderedSnapshot: RecoveryAppsSnapshot? = null
    ): Boolean {
        if (!alive.get()) return false
        if (!view.hasWindowFocus()) return false
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        if (viewToken != renderedViewToken) return false
        if (actionToken != renderedActionToken) return false
        if (mode != renderedMode) return false
        if (renderedSnapshot != null && appsSnapshot !== renderedSnapshot) return false

        // Single-use admission: synchronously retire current actionToken and pending focus return
        actionToken = tokens.next()
        cancelFocusReturn()
        return true
    }

    fun launchAppsRead() {
        retireAppsRead()
        // Revoke prior app callbacks synchronously before suspension
        actionToken = tokens.next()

        val capturedReadToken = appsReadToken
        val capturedViewToken = viewToken
        val previous = appsSnapshot
        appsLoading = true
        appsLoadJob = scope.launch {
            if (alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                viewToken == capturedViewToken && appsReadToken == capturedReadToken && mode == RecoveryMode.APPS
            ) {
                val next = withContext(Dispatchers.IO) {
                    RecoveryApps.read(context, previous)
                }
                if (alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    viewToken == capturedViewToken && appsReadToken == capturedReadToken && mode == RecoveryMode.APPS
                ) {
                    appsSnapshot = next
                    // Publishing replacement list retires prior action authority
                    actionToken = tokens.next()
                }
            }
            if (appsReadToken == capturedReadToken) {
                appsLoading = false
                appsLoadJob = null
            }
        }
    }

    fun launchHelpRead() {
        retireHelpRead()
        val capturedReadToken = helpReadToken
        val capturedViewToken = viewToken
        helpLoadJob = scope.launch {
            if (alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                viewToken == capturedViewToken && helpReadToken == capturedReadToken && mode == RecoveryMode.HELP
            ) {
                val loaded = withContext(Dispatchers.IO) {
                    RecoveryHelp.loadTopics(resources)
                }
                if (alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    viewToken == capturedViewToken && helpReadToken == capturedReadToken && mode == RecoveryMode.HELP
                ) {
                    helpTopics = loaded
                }
            }
            if (helpReadToken == capturedReadToken) {
                helpLoadJob = null
            }
        }
    }

    BackHandler(enabled = mode != RecoveryMode.MAIN) {
        if (alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            returnToMain()
        }
    }

    // A foreground occurrence restarts reads after drawing; accepted actions are never replayed.
    LaunchedEffect(mode, hasWindowFocus, resumed, alive) {
        if (hasWindowFocus && resumed && alive.get()) {
            withFrameNanos { }
            if (alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                when (mode) {
                    RecoveryMode.HELP -> if (helpTopics == null && helpLoadJob == null) launchHelpRead()
                    RecoveryMode.APPS -> if (appsLoadJob == null) launchAppsRead()
                    RecoveryMode.MAIN -> Unit
                }
            }
        }
    }

    // Bring the exact origin into the lazy viewport, then recheck ownership after layout.
    LaunchedEffect(focusReturnFrameArmed, focusReturnViewToken) {
        val target = focusReturnTarget
        val owner = focusReturnViewToken
        fun current() = focusReturnFrameArmed && target != null && focusReturnTarget === target &&
            focusReturnViewToken == owner && viewToken == owner && mode == RecoveryMode.MAIN && alive.get() &&
            view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            accessibility?.isTouchExplorationEnabled == false
        if (current()) {
            withTimeoutOrNull(2_000L) {
                withFrameNanos { }
                if (!current()) return@withTimeoutOrNull
                scroll.scrollToItem(if (statusMessage == null) 3 else 4)
                withFrameNanos { }
                if (!current()) return@withTimeoutOrNull
                try {
                    target?.requestFocus()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IllegalStateException) {
                    // Origin component detached or not in layout
                }
            }
        }
        if (focusReturnViewToken == owner) cancelFocusReturn()
    }

    // Window focus observation via ViewTreeObserver
    DisposableEffect(view, alive) {
        val windowFocusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            hasWindowFocus = focused
            if (!focused) {
                retireAllUnsent()
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(windowFocusListener)
        onDispose {
            alive.set(false)
            view.viewTreeObserver.removeOnWindowFocusChangeListener(windowFocusListener)
            retireAllUnsent()
        }
    }

    // Lifecycle observer to trigger refresh on resume or cancel active jobs on stop/pause
    DisposableEffect(lifecycle, alive) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    resumed = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    retireAllUnsent()
                }
                Lifecycle.Event.ON_STOP -> {
                    viewToken = tokens.next()
                    resumed = false
                    retireAllUnsent()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            alive.set(false)
            retireAllUnsent()
        }
    }

    val currentViewToken = viewToken
    val currentActionToken = actionToken
    val currentMode = mode

    Box(
        Modifier
            .fillMaxSize()
            .background(Background)
            .padding(16.dp)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        cancelFocusReturn()
                    }
                }
            }
            .onPreviewKeyEvent { event ->
                cancelFocusReturn()
                val native = event.nativeKeyEvent
                val code = native.keyCode
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                    when (event.type) {
                        KeyEventType.KeyDown -> {
                            if (native.repeatCount == 0 && mode != RecoveryMode.MAIN &&
                                alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                            ) {
                                activeArmedPress = ArmedPress(code, native.deviceId, native.downTime, currentViewToken)
                            }
                        }
                        KeyEventType.KeyUp -> {
                            val armed = activeArmedPress
                            activeArmedPress = null
                            val valid = armed != null &&
                                armed.code == code &&
                                armed.deviceId == native.deviceId &&
                                armed.downTime == native.downTime &&
                                armed.viewToken == currentViewToken &&
                                (native.flags and KeyEvent.FLAG_CANCELED == 0) &&
                                alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

                            if (valid && mode != RecoveryMode.MAIN) {
                                returnToMain()
                                return@onPreviewKeyEvent true
                            }
                        }
                    }
                }
                false
            },
        contentAlignment = Alignment.Center
    ) {
        // Single top-level bounded LazyColumn preserving viewport laziness for apps and topics
        LazyColumn(
            state = scroll,
            modifier = Modifier
                .widthIn(max = 700.dp)
                .fillMaxWidth()
                .background(Surface, RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header: Title and explanation
            item(key = "header_title") {
                if (restoring) {
                    Line(
                        text = safeString(resources, R.string.restoring_title, "Restoring your library from the last good start"),
                        size = 22,
                        color = Accent,
                        bold = true
                    )
                    Line(
                        text = safeString(
                            resources,
                            R.string.restoring_body,
                            "Goldenage had trouble starting several times in a row, so it is going back to your library as it was the last time it started well. The newer copy is kept. This can take a minute on a large library."
                        ),
                        size = 15,
                        color = Text
                    )
                } else if (starting && upgrading != null) {
                    Line(safeString(resources, R.string.recovery_updating_title, "Applying a library update"),
                        size = 22, color = Accent, bold = true)
                    Line(safeString(resources, R.string.recovery_updating_body,
                        "This update happens once. Your library is being prepared for this version of Goldenage. Your game files and saves stay unchanged."),
                        size = 15, color = Text)
                    val phase = when (upgrading) {
                        DatabaseUpgradeStatus.Phase.Checking -> safeString(resources, R.string.recovery_update_checking, "Checking your library…")
                        DatabaseUpgradeStatus.Phase.Copying -> safeString(resources, R.string.recovery_update_copying, "Making a recovery copy…")
                        DatabaseUpgradeStatus.Phase.Updating -> safeString(resources, R.string.recovery_update_applying, "Updating your library…")
                        DatabaseUpgradeStatus.Phase.Verifying -> safeString(resources, R.string.recovery_update_verifying, "Checking the updated library…")
                        DatabaseUpgradeStatus.Phase.Finishing -> safeString(resources, R.string.recovery_update_finishing, "Finishing the update…")
                    }
                    Box(Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
                        Line(phase, size = 15, color = Accent)
                    }
                } else if (starting) {
                    Line(
                        text = safeString(resources, R.string.recovery_starting_title, "Starting Goldenage Retro…"),
                        size = 22,
                        color = Accent,
                        bold = true
                    )
                    Line(
                        text = safeString(
                            resources,
                            R.string.recovery_starting_body,
                            "Preparing to start. If startup takes a while or stops, safe recovery options remain available."
                        ),
                        size = 15,
                        color = Text
                    )
                } else {
                    Line(
                        text = safeString(resources, R.string.recovery_title, "Goldenage Retro is in safe mode"),
                        size = 22,
                        color = Accent,
                        bold = true
                    )

                    if (retryFailed) {
                        Line(
                            text = safeString(resources, R.string.recovery_retry_failed, "The start request was not acknowledged. Safe mode remains active."),
                            size = 14,
                            color = Accent
                        )
                    } else if (retryPending) {
                        Line(
                            text = safeString(resources, R.string.recovery_retry_pending, "A start attempt is in progress…"),
                            size = 14,
                            color = Muted
                        )
                    } else {
                        Line(
                            text = safeString(
                                resources,
                                R.string.recovery_body,
                                "Goldenage had trouble starting normally and opened this safe recovery screen. Safe mode does not delete your game files or saves."
                            ),
                            size = 15,
                            color = Text
                        )
                    }
                }
            }

            // Shared Escapes Shell: Accessible in MAIN, HELP, APPS, starting, and restoring
            item(key = "header_escapes") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val retryEnabled = !starting && !restoring && !retryPending

                    Choice(
                        label = safeString(resources, R.string.recovery_try_again, "Try Goldenage again"),
                        primary = true,
                        enabled = retryEnabled,
                        actionToken = currentActionToken,
                        viewToken = currentViewToken,
                        mode = currentMode,
                        admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                    ) {
                        tryAgain()
                    }

                    Choice(
                        label = safeString(resources, R.string.recovery_change_home, "Change Home app"),
                        actionToken = currentActionToken,
                        viewToken = currentViewToken,
                        mode = currentMode,
                        admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                    ) {
                        val homeName = safeString(resources, R.string.recovery_screen_name_home, "Change Home app")
                        val outcome = RecoveryEscapes.openHomeSettings(context)
                        statusMessage = when (outcome) {
                            EscapeOutcome.AcceptedDirect -> safeString(
                                resources,
                                R.string.recovery_escape_accepted,
                                "Android accepted opening %1\$s.",
                                homeName
                            )
                            EscapeOutcome.AcceptedFallbackSettings -> safeString(
                                resources,
                                R.string.recovery_escape_fallback,
                                "%1\$s was unavailable; Android accepted opening Android settings instead.",
                                homeName
                            )
                            EscapeOutcome.Refused -> safeString(
                                resources,
                                R.string.recovery_escape_refused,
                                "Android refused to open that settings screen."
                            )
                        }
                    }

                    Choice(
                        label = safeString(resources, R.string.recovery_android_settings, "Android settings"),
                        actionToken = currentActionToken,
                        viewToken = currentViewToken,
                        mode = currentMode,
                        admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                    ) {
                        val settingsName = safeString(resources, R.string.recovery_screen_name_settings, "Android settings")
                        val outcome = RecoveryEscapes.openAndroidSettings(context)
                        statusMessage = when (outcome) {
                            EscapeOutcome.AcceptedDirect,
                            EscapeOutcome.AcceptedFallbackSettings -> safeString(
                                resources,
                                R.string.recovery_escape_accepted,
                                "Android accepted opening %1\$s.",
                                settingsName
                            )
                            EscapeOutcome.Refused -> safeString(
                                resources,
                                R.string.recovery_escape_refused,
                                "Android refused to open that settings screen."
                            )
                        }
                    }

                    Choice(
                        label = safeString(resources, R.string.recovery_app_info, "App info"),
                        actionToken = currentActionToken,
                        viewToken = currentViewToken,
                        mode = currentMode,
                        admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                    ) {
                        val appInfoName = safeString(resources, R.string.recovery_screen_name_app_info, "App info")
                        val outcome = RecoveryEscapes.openAppInfo(context)
                        statusMessage = when (outcome) {
                            EscapeOutcome.AcceptedDirect -> safeString(
                                resources,
                                R.string.recovery_escape_accepted,
                                "Android accepted opening %1\$s.",
                                appInfoName
                            )
                            EscapeOutcome.AcceptedFallbackSettings -> safeString(
                                resources,
                                R.string.recovery_escape_fallback,
                                "%1\$s was unavailable; Android accepted opening Android settings instead.",
                                appInfoName
                            )
                            EscapeOutcome.Refused -> safeString(
                                resources,
                                R.string.recovery_escape_refused,
                                "Android refused to open that settings screen."
                            )
                        }
                    }
                }
            }

            statusMessage?.let { msg ->
                item(key = "header_status") {
                    Line(msg, 14, Accent)
                }
            }

            // Sub-view Body Area
            when (mode) {
                RecoveryMode.MAIN -> {
                    item(key = "main_safe_note") {
                        Line(
                            text = safeString(
                                resources,
                                if (starting && upgrading != null && !restoring) R.string.recovery_update_wait else R.string.recovery_safe,
                                if (starting && upgrading != null && !restoring) "Keep Goldenage open while the update finishes."
                                else "Try again, or choose a different Home app if you want to use your device while this is fixed."
                            ),
                            size = 14,
                            color = Muted
                        )
                    }

                    item(key = "main_choices") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Choice(
                                label = safeString(resources, R.string.recovery_help_choice, "Offline help"),
                                modifier = Modifier.focusRequester(helpOrigin),
                                actionToken = currentActionToken,
                                viewToken = currentViewToken,
                                mode = currentMode,
                                admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                            ) {
                                pendingFocusReturn = helpOrigin
                                viewToken = tokens.next()
                                actionToken = tokens.next()
                                mode = RecoveryMode.HELP
                            }

                            Choice(
                                label = safeString(resources, R.string.recovery_apps_choice, "Open an app"),
                                modifier = Modifier.focusRequester(appsOrigin),
                                actionToken = currentActionToken,
                                viewToken = currentViewToken,
                                mode = currentMode,
                                admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                            ) {
                                pendingFocusReturn = appsOrigin
                                viewToken = tokens.next()
                                actionToken = tokens.next()
                                mode = RecoveryMode.APPS
                            }
                        }
                    }
                }

                RecoveryMode.HELP -> {
                    if (helpTopics?.any { it.id == RecoveryHelp.FALLBACK_TOPIC.id } == true) {
                        item(key = "help_fallback_note") {
                            Line(safeString(resources, R.string.recovery_help_error,
                                "The offline help catalog could not be loaded. Showing basic safe mode guidance."), 14, Accent)
                        }
                    }
                    item(key = "help_header") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Line(
                                text = safeString(resources, R.string.recovery_help_title, "Safe mode help"),
                                size = 18,
                                color = Accent,
                                bold = true
                            )
                            Choice(
                                label = safeString(resources, R.string.recovery_back_to_safe, "◀ Safe mode menu"),
                                actionToken = currentActionToken,
                                viewToken = currentViewToken,
                                mode = currentMode,
                                admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                            ) {
                                returnToMain()
                            }
                        }
                    }

                    val topics = helpTopics
                    if (topics == null || helpLoadJob != null) {
                        item(key = "help_loading") {
                            Line(
                                text = safeString(resources, R.string.recovery_help_loading, "Loading offline help topics…"),
                                size = 14,
                                color = Muted
                            )
                        }
                    } else {
                        val currentTopic = selectedTopic
                        if (currentTopic != null) {
                            item(key = "help_topic_detail") {
                                Column(
                                    Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Line(currentTopic.title, 16, Accent, bold = true)
                                    Line(currentTopic.body, 14, Text)
                                }
                            }
                            item(key = "help_topic_back") {
                                Choice(
                                    label = safeString(resources, R.string.recovery_back_to_topics, "◀ Back to topics"),
                                    actionToken = currentActionToken,
                                    viewToken = currentViewToken,
                                    mode = currentMode,
                                    admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                                ) {
                                    viewToken = tokens.next()
                                    actionToken = tokens.next()
                                    selectedTopic = null
                                }
                            }
                        } else {
                            items(topics, key = { "help_topic_${it.id}" }) { topic ->
                                Choice(
                                    label = topic.title,
                                    actionToken = currentActionToken,
                                    viewToken = currentViewToken,
                                    mode = currentMode,
                                    admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                                ) {
                                    viewToken = tokens.next()
                                    actionToken = tokens.next()
                                    selectedTopic = topic
                                }
                            }
                        }
                    }
                }

                RecoveryMode.APPS -> {
                    item(key = "apps_header") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Line(
                                text = safeString(resources, R.string.recovery_apps_title, "Installed applications"),
                                size = 18,
                                color = Accent,
                                bold = true
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Choice(
                                    label = safeString(resources, R.string.apps_refresh, "Refresh"),
                                    enabled = !appsLoading,
                                    actionToken = currentActionToken,
                                    viewToken = currentViewToken,
                                    mode = currentMode,
                                    admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                                ) {
                                    launchAppsRead()
                                }
                                Choice(
                                    label = safeString(resources, R.string.recovery_back_to_safe, "◀ Safe mode menu"),
                                    actionToken = currentActionToken,
                                    viewToken = currentViewToken,
                                    mode = currentMode,
                                    admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) }
                                ) {
                                    returnToMain()
                                }
                            }
                        }
                    }

                    val snapshot = appsSnapshot
                    if (appsLoading && snapshot == null) {
                        item(key = "apps_loading") {
                            Line(
                                text = safeString(resources, R.string.recovery_apps_loading, "Loading installed applications…"),
                                size = 14,
                                color = Muted
                            )
                        }
                    } else if (snapshot == null || snapshot.status == AppsStatus.Unavailable) {
                        item(key = "apps_unavailable") {
                            Line(
                                text = safeString(
                                    resources,
                                    R.string.recovery_apps_unavailable,
                                    "Installed applications could not be read. Choose Refresh to try again."
                                ),
                                size = 14,
                                color = Accent
                            )
                        }
                    } else {
                        val items = snapshot.items
                        if (items.isEmpty()) {
                            item(key = "apps_empty_state") {
                                when (snapshot.status) {
                                    AppsStatus.Loading -> {
                                        Line(
                                            text = safeString(resources, R.string.recovery_apps_loading, "Loading installed applications…"),
                                            size = 14,
                                            color = Muted
                                        )
                                    }
                                    AppsStatus.Complete -> {
                                        Line(
                                            text = safeString(resources, R.string.recovery_apps_empty, "No installed applications found."),
                                            size = 14,
                                            color = Muted
                                        )
                                    }
                                    AppsStatus.Partial -> {
                                        Line(
                                            text = safeString(
                                                resources,
                                                R.string.recovery_apps_partial_empty,
                                                "No apps could be read for this profile right now."
                                            ),
                                            size = 14,
                                            color = Muted
                                        )
                                    }
                                    AppsStatus.RefreshFailed -> {
                                        Line(
                                            text = safeString(
                                                resources,
                                                R.string.recovery_apps_refresh_failed_empty,
                                                "Could not refresh installed applications. No apps are currently listed. Choose Refresh to try again."
                                            ),
                                            size = 14,
                                            color = Muted
                                        )
                                    }
                                    AppsStatus.Unavailable -> {
                                        Line(
                                            text = safeString(
                                                resources,
                                                R.string.recovery_apps_unavailable,
                                                "Installed applications could not be read. Choose Refresh to try again."
                                            ),
                                            size = 14,
                                            color = Accent
                                        )
                                    }
                                }
                            }
                        } else {
                            if (snapshot.status == AppsStatus.Partial) {
                                item(key = "apps_partial_note") {
                                    Line(
                                        text = safeString(
                                            resources,
                                            R.string.recovery_apps_partial,
                                            "Some apps could not be read and may be missing."
                                        ),
                                        size = 13,
                                        color = Muted
                                    )
                                }
                            } else if (snapshot.status == AppsStatus.RefreshFailed) {
                                item(key = "apps_refresh_failed_note") {
                                    Line(
                                        text = safeString(
                                            resources,
                                            R.string.apps_refresh_failed,
                                            "Couldn't refresh. Showing your apps as they were."
                                        ),
                                        size = 13,
                                        color = Muted
                                    )
                                }
                            }

                            items(
                                items = items,
                                key = { "app_${it.entry.component.flattenToString()}_${it.entry.user}" }
                            ) { item ->
                                val labelText = if (item.profileTag != null) {
                                    "${item.displayLabel} (${item.profileTag})"
                                } else {
                                    item.displayLabel
                                }
                                Choice(
                                    label = labelText,
                                    actionToken = currentActionToken,
                                    viewToken = currentViewToken,
                                    mode = currentMode,
                                    admitAction = { at, vt, m -> tryAdmitAction(at, vt, m, snapshot) }
                                ) {
                                    when (RecoveryApps.open(context, item.entry)) {
                                        RecoveryOpenOutcome.Accepted -> {
                                            statusMessage = safeString(
                                                resources,
                                                R.string.recovery_apps_opened,
                                                "Request to open %1\$s was accepted by Android.",
                                                item.displayLabel
                                            )
                                            returnToMain()
                                        }
                                        RecoveryOpenOutcome.Failed -> {
                                            statusMessage = safeString(
                                                resources,
                                                R.string.recovery_apps_open_failed,
                                                "Could not open %1\$s. It may have been uninstalled or disabled.",
                                                item.displayLabel
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Level 3 of the ladder (IMPLEMENTATION-BASELINE-56): shown while the library from the last good start is restored.
 * Reuses the unified recovery shell with restoring = true and a no-op tryAgain, retaining all safe system escapes,
 * offline help, and installed apps pathways.
 */
@Composable
internal fun RestoringScreen() {
    RecoveryScreen(
        tryAgain = {},
        retryPending = false,
        retryFailed = false,
        starting = false,
        restoring = true
    )
}

@Composable
private fun Line(text: String, size: Int, color: Color, bold: Boolean = false) {
    BasicText(
        text = text,
        modifier = Modifier.fillMaxWidth(),
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal
        )
    )
}

@Composable
private fun Choice(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    actionToken: Long,
    viewToken: Long,
    mode: RecoveryMode,
    admitAction: (Long, Long, RecoveryMode) -> Boolean,
    action: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    var keyPress by remember { mutableStateOf<ChoicePress?>(null) }
    val edge = if (!enabled) Muted.copy(alpha = 0.4f) else if (focused) Focus else Accent
    fun activate() {
        if (enabled && admitAction(actionToken, viewToken, mode)) action()
    }

    Box(
        modifier = modifier
            .onFocusChanged {
                focused = it.isFocused
                if (!focused) keyPress = null
            }
            .then(
                if (primary) Modifier.background(edge, RoundedCornerShape(16.dp))
                else Modifier.border(2.dp, edge, RoundedCornerShape(16.dp))
            )
            .semantics {
                role = Role.Button
                if (!enabled) disabled()
                onClick {
                    if (enabled) activate()
                    enabled
                }
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val activation = native.keyCode in setOf(
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A
                )
                if (!activation) return@onPreviewKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        keyPress = if (enabled && native.repeatCount == 0 &&
                            native.flags and KeyEvent.FLAG_CANCELED == 0
                        ) {
                            ChoicePress(native.keyCode, native.deviceId, native.source, native.downTime, ::activate)
                        } else null
                    }
                    KeyEventType.KeyUp -> {
                        val captured = keyPress
                        keyPress = null
                        if (enabled && captured != null && captured.code == native.keyCode &&
                            captured.deviceId == native.deviceId && captured.source == native.source &&
                            captured.downTime == native.downTime && native.flags and KeyEvent.FLAG_CANCELED == 0
                        ) captured.complete()
                    }
                }
                true
            }
            .focusable(enabled)
            .pointerInput(enabled, actionToken, viewToken, mode) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (enabled) {
                        down.consume()
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            up.consume()
                            activate()
                        }
                    }
                }
            }
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        val textColor = if (!enabled) Muted.copy(alpha = 0.6f)
            else if (primary) Background
            else if (focused) Focus
            else Text
        Line(label, 15, textColor, bold = primary)
    }
}
