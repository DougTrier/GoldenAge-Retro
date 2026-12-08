/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.ManualTopic
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.DatabaseUpgradeStatus
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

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
        renderedSnapshot: RecoveryAppsSnapshot? = null,
    ): Boolean {
        val admitted = canAdmitRecoveryAction(
            alive = alive.get(),
            hasWindowFocus = view.hasWindowFocus(),
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            currentViewToken = viewToken,
            renderedViewToken = renderedViewToken,
            currentActionToken = actionToken,
            renderedActionToken = renderedActionToken,
            currentMode = mode,
            renderedMode = renderedMode,
            snapshotMatches = renderedSnapshot == null || appsSnapshot === renderedSnapshot,
        )
        if (!admitted) return false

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
                scroll.scrollToItem(mainChoicesScrollIndex(statusMessage != null))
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
            .background(RecoveryPalette.Background)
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
                                alive.get() && view.hasWindowFocus() &&
                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                            ) {
                                activeArmedPress = ArmedPress(code, native.deviceId, native.downTime, currentViewToken)
                            }
                        }
                        KeyEventType.KeyUp -> {
                            val armed = activeArmedPress
                            activeArmedPress = null
                            val valid = armed != null &&
                                armed.matchesKeyUp(
                                    code, native.deviceId, native.downTime, currentViewToken, native.flags,
                                ) &&
                                alive.get() && view.hasWindowFocus() &&
                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

                            if (valid && mode != RecoveryMode.MAIN) {
                                returnToMain()
                                return@onPreviewKeyEvent true
                            }
                        }
                    }
                }
                false
            },
        contentAlignment = Alignment.Center,
    ) {
        // Single top-level bounded LazyColumn preserving viewport laziness for apps and topics
        LazyColumn(
            state = scroll,
            modifier = Modifier
                .widthIn(max = 700.dp)
                .fillMaxWidth()
                .background(RecoveryPalette.Surface, RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header: Title and explanation
            item(key = "header_title") {
                if (restoring) {
                    Line(
                        text = safeString(
                            resources,
                            R.string.restoring_title,
                            "Restoring your library from the last good start",
                        ),
                        size = 22,
                        color = RecoveryPalette.Accent,
                        bold = true,
                    )
                    Line(
                        text = safeString(
                            resources,
                            R.string.restoring_body,
                            "Goldenage had trouble starting several times in a row, so it is going back to your " +
                                "library as it was the last time it started well. The newer copy is kept. This can " +
                                "take a minute on a large library.",
                        ),
                        size = 15,
                        color = RecoveryPalette.Text,
                    )
                } else if (starting && upgrading != null) {
                    Line(
                        safeString(resources, R.string.recovery_updating_title, "Applying a library update"),
                        size = 22,
                        color = RecoveryPalette.Accent,
                        bold = true,
                    )
                    Line(
                        safeString(
                            resources,
                            R.string.recovery_updating_body,
                            "This update happens once. Your library is being prepared for this version of Goldenage. " +
                                "Your game files and saves stay unchanged.",
                        ),
                        size = 15,
                        color = RecoveryPalette.Text,
                    )
                    val phase = when (upgrading) {
                        DatabaseUpgradeStatus.Phase.Checking ->
                            safeString(resources, R.string.recovery_update_checking, "Checking your library…")
                        DatabaseUpgradeStatus.Phase.Copying ->
                            safeString(resources, R.string.recovery_update_copying, "Making a recovery copy…")
                        DatabaseUpgradeStatus.Phase.Updating ->
                            safeString(resources, R.string.recovery_update_applying, "Updating your library…")
                        DatabaseUpgradeStatus.Phase.Verifying ->
                            safeString(resources, R.string.recovery_update_verifying, "Checking the updated library…")
                        DatabaseUpgradeStatus.Phase.Finishing ->
                            safeString(resources, R.string.recovery_update_finishing, "Finishing the update…")
                    }
                    Box(Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
                        Line(phase, size = 15, color = RecoveryPalette.Accent)
                    }
                } else if (starting) {
                    Line(
                        text = safeString(resources, R.string.recovery_starting_title, "Starting Goldenage Retro…"),
                        size = 22,
                        color = RecoveryPalette.Accent,
                        bold = true,
                    )
                    Line(
                        text = safeString(
                            resources,
                            R.string.recovery_starting_body,
                            "Preparing to start. If startup takes a while or stops, safe recovery options remain " +
                                "available.",
                        ),
                        size = 15,
                        color = RecoveryPalette.Text,
                    )
                } else {
                    Line(
                        text = safeString(resources, R.string.recovery_title, "Goldenage Retro is in safe mode"),
                        size = 22,
                        color = RecoveryPalette.Accent,
                        bold = true,
                    )

                    if (retryFailed) {
                        Line(
                            text = safeString(
                                resources,
                                R.string.recovery_retry_failed,
                                "The start request was not acknowledged. Safe mode remains active.",
                            ),
                            size = 14,
                            color = RecoveryPalette.Accent,
                        )
                    } else if (retryPending) {
                        Line(
                            text = safeString(resources, R.string.recovery_retry_pending, "A start attempt is in progress…"),
                            size = 14,
                            color = RecoveryPalette.Muted,
                        )
                    } else {
                        Line(
                            text = safeString(
                                resources,
                                R.string.recovery_body,
                                "Goldenage had trouble starting normally and opened this safe recovery screen. " +
                                    "Safe mode does not delete your game files or saves.",
                            ),
                            size = 15,
                            color = RecoveryPalette.Text,
                        )
                    }
                }
            }

            // Shared Escapes Shell: Accessible in MAIN, HELP, APPS, starting, and restoring
            item(key = "header_escapes") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val retryEnabled = !starting && !restoring && !retryPending

                    Choice(
                        label = safeString(resources, R.string.recovery_try_again, "Try Goldenage again"),
                        primary = true,
                        enabled = retryEnabled,
                        actionToken = currentActionToken,
                        viewToken = currentViewToken,
                        mode = currentMode,
                        admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                    ) {
                        tryAgain()
                    }

                    Choice(
                        label = safeString(resources, R.string.recovery_change_home, "Change Home app"),
                        actionToken = currentActionToken,
                        viewToken = currentViewToken,
                        mode = currentMode,
                        admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                    ) {
                        val homeName = safeString(resources, R.string.recovery_screen_name_home, "Change Home app")
                        val outcome = RecoveryEscapes.openHomeSettings(context)
                        statusMessage = formatEscapeMessage(
                            resources,
                            escapeOutcomeMessage(outcome, homeName, supportsFallback = true),
                        )
                    }

                    Choice(
                        label = safeString(resources, R.string.recovery_android_settings, "Android settings"),
                        actionToken = currentActionToken,
                        viewToken = currentViewToken,
                        mode = currentMode,
                        admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                    ) {
                        val settingsName =
                            safeString(resources, R.string.recovery_screen_name_settings, "Android settings")
                        val outcome = RecoveryEscapes.openAndroidSettings(context)
                        statusMessage = formatEscapeMessage(
                            resources,
                            escapeOutcomeMessage(outcome, settingsName, supportsFallback = false),
                        )
                    }

                    Choice(
                        label = safeString(resources, R.string.recovery_app_info, "App info"),
                        actionToken = currentActionToken,
                        viewToken = currentViewToken,
                        mode = currentMode,
                        admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                    ) {
                        val appInfoName = safeString(resources, R.string.recovery_screen_name_app_info, "App info")
                        val outcome = RecoveryEscapes.openAppInfo(context)
                        statusMessage = formatEscapeMessage(
                            resources,
                            escapeOutcomeMessage(outcome, appInfoName, supportsFallback = true),
                        )
                    }
                }
            }

            statusMessage?.let { msg ->
                item(key = "header_status") {
                    Line(msg, 14, RecoveryPalette.Accent)
                }
            }

            // Sub-view Body Area
            when (mode) {
                RecoveryMode.MAIN -> {
                    item(key = "main_safe_note") {
                        Line(
                            text = safeString(
                                resources,
                                if (starting && upgrading != null && !restoring) {
                                    R.string.recovery_update_wait
                                } else {
                                    R.string.recovery_safe
                                },
                                if (starting && upgrading != null && !restoring) {
                                    "Keep Goldenage open while the update finishes."
                                } else {
                                    "Try again, or choose a different Home app if you want to use your device " +
                                        "while this is fixed."
                                },
                            ),
                            size = 14,
                            color = RecoveryPalette.Muted,
                        )
                    }

                    item(key = "main_choices") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Choice(
                                label = safeString(resources, R.string.recovery_help_choice, "Offline help"),
                                modifier = Modifier.focusRequester(helpOrigin),
                                actionToken = currentActionToken,
                                viewToken = currentViewToken,
                                mode = currentMode,
                                admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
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
                                admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                            ) {
                                pendingFocusReturn = appsOrigin
                                viewToken = tokens.next()
                                actionToken = tokens.next()
                                mode = RecoveryMode.APPS
                            }
                        }
                    }
                }

                RecoveryMode.HELP -> recoveryHelpItems(
                    resources = resources,
                    helpTopics = helpTopics,
                    helpLoading = helpLoadJob != null,
                    selectedTopic = selectedTopic,
                    currentActionToken = currentActionToken,
                    currentViewToken = currentViewToken,
                    currentMode = currentMode,
                    admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                    onReturnToMain = ::returnToMain,
                    onSelectTopic = { topic ->
                        viewToken = tokens.next()
                        actionToken = tokens.next()
                        selectedTopic = topic
                    },
                )

                RecoveryMode.APPS -> recoveryAppsItems(
                    context = context,
                    resources = resources,
                    appsSnapshot = appsSnapshot,
                    appsLoading = appsLoading,
                    currentActionToken = currentActionToken,
                    currentViewToken = currentViewToken,
                    currentMode = currentMode,
                    admitAction = { at, vt, m, snap -> tryAdmitAction(at, vt, m, snap) },
                    onRefresh = ::launchAppsRead,
                    onReturnToMain = ::returnToMain,
                    onStatusMessage = { statusMessage = it },
                )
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
        restoring = true,
    )
}
