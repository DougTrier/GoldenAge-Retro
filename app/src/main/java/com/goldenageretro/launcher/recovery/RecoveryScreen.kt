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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.rememberScreenViewModel
import com.goldenageretro.persistence.DatabaseUpgradeStatus
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The minimal screen (INV-23 level 4; IMPLEMENTATION-BASELINE-260): reads no database, no theme and no settings,
 * and always offers a way out through Android's own Home chooser, Android settings, and App info.
 *
 * System escapes remain reachable in the same bounded scroller across all sub-views.
 * State transitions and token admission are delegated to [RecoveryViewModel]; layout sections live in
 * [RecoveryScreenSections.kt].
 */
@Composable
internal fun RecoveryScreen(
    tryAgain: () -> Unit,
    retryPending: Boolean = false,
    retryFailed: Boolean = false,
    starting: Boolean = false,
    restoring: Boolean = false,
    upgrading: DatabaseUpgradeStatus.Phase? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val accessibility = remember(context) {
        try { context.getSystemService(AccessibilityManager::class.java) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }
    val scroll = rememberLazyListState()
    val alive = remember(view, lifecycle) { AtomicBoolean(true) }
    val vm = rememberScreenViewModel(
        modelClass = RecoveryViewModel::class.java,
        factory = {
            RecoveryViewModel.factory(
                initialWindowFocus = view.hasWindowFocus(),
                initialResumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            )
        },
        onAttach = {
            it.syncEntryIfNeeded(
                hasWindowFocus = view.hasWindowFocus(),
                resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            )
        },
        resetOnExit = RecoveryViewModel::resetForExit,
    )
    val ui by vm.state.collectAsState()
    val helpOrigin = remember { FocusRequester() }
    val appsOrigin = remember { FocusRequester() }
    var pendingFocusReturn by remember { mutableStateOf<FocusRequester?>(null) }
    var focusReturnTarget by remember { mutableStateOf<FocusRequester?>(null) }

    fun isLiveForeground(): Boolean =
        alive.get() && view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    fun cancelFocusReturn() {
        focusReturnTarget = null
        vm.cancelFocusReturn()
    }

    fun returnToMain() {
        val target = pendingFocusReturn
        pendingFocusReturn = null
        focusReturnTarget = target
        vm.returnToMain(armFocusReturn = target != null)
    }

    fun tryAdmitAction(
        renderedActionToken: Long,
        renderedViewToken: Long,
        renderedMode: RecoveryMode,
        renderedSnapshot: RecoveryAppsSnapshot? = null,
    ): Boolean {
        val admitted = vm.tryAdmitAction(
            alive = alive.get(),
            hasWindowFocus = view.hasWindowFocus(),
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            renderedActionToken = renderedActionToken,
            renderedViewToken = renderedViewToken,
            renderedMode = renderedMode,
            renderedSnapshot = renderedSnapshot,
        )
        if (admitted) focusReturnTarget = null
        return admitted
    }

    RecoveryLifecycleEffects(
        view = view, lifecycle = lifecycle, alive = alive, vm = vm, ui = ui,
        accessibility = accessibility, scroll = scroll,
        getFocusReturnTarget = { focusReturnTarget },
        onClearFocusReturn = { cancelFocusReturn(); pendingFocusReturn = null },
        onReturnToMain = ::returnToMain,
        onLaunchHelp = { vm.launchHelpRead(scope, resources, ::isLiveForeground) },
        onLaunchApps = { vm.launchAppsRead(scope, context, ::isLiveForeground) },
        isLiveForeground = ::isLiveForeground,
    )

    Box(
        Modifier.fillMaxSize().background(RecoveryPalette.Background).padding(16.dp)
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
                            if (native.repeatCount == 0 && ui.mode != RecoveryMode.MAIN && isLiveForeground()) {
                                vm.armKeyPress(ArmedPress(code, native.deviceId, native.downTime, ui.viewToken))
                            }
                        }
                        KeyEventType.KeyUp -> {
                            val armed = vm.takeArmedPress()
                            val valid = armed != null && armed.matchesKeyUp(
                                code, native.deviceId, native.downTime, ui.viewToken, native.flags,
                            ) && isLiveForeground()
                            if (valid && ui.mode != RecoveryMode.MAIN) {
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
        LazyColumn(
            state = scroll,
            modifier = Modifier.widthIn(max = 700.dp).fillMaxWidth()
                .background(RecoveryPalette.Surface, RoundedCornerShape(16.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header_title") {
                RecoveryHeaderSection(resources, restoring, starting, upgrading, retryPending, retryFailed)
            }
            item(key = "header_escapes") {
                RecoveryEscapesBar(
                    context = context, resources = resources,
                    retryEnabled = !starting && !restoring && !retryPending,
                    actionToken = ui.actionToken, viewToken = ui.viewToken, mode = ui.mode,
                    admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                    onTryAgain = tryAgain, onStatusMessage = vm::setStatusMessage,
                )
            }
            ui.statusMessage?.let { msg ->
                item(key = "header_status") { Line(msg, 14, RecoveryPalette.Accent) }
            }
            when (ui.mode) {
                RecoveryMode.MAIN -> {
                    item(key = "main_safe_note") {
                        val isUpdateWait = starting && upgrading != null && !restoring
                        Line(
                            text = safeString(
                                resources,
                                if (isUpdateWait) R.string.recovery_update_wait else R.string.recovery_safe,
                                if (isUpdateWait) "Keep Goldenage open while the update finishes."
                                else "Try again, or choose a different Home app if you want to use your device " +
                                    "while this is fixed.",
                            ),
                            size = 14, color = RecoveryPalette.Muted,
                        )
                    }
                    item(key = "main_choices") {
                        RecoveryMainChoices(
                            resources = resources, helpOrigin = helpOrigin, appsOrigin = appsOrigin,
                            actionToken = ui.actionToken, viewToken = ui.viewToken, mode = ui.mode,
                            admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                            onOpenHelp = { pendingFocusReturn = helpOrigin; vm.openMode(RecoveryMode.HELP) },
                            onOpenApps = { pendingFocusReturn = appsOrigin; vm.openMode(RecoveryMode.APPS) },
                        )
                    }
                }
                RecoveryMode.HELP -> recoveryHelpItems(
                    resources = resources, helpTopics = ui.helpTopics, helpLoading = ui.helpLoading,
                    selectedTopic = ui.selectedTopic, currentActionToken = ui.actionToken,
                    currentViewToken = ui.viewToken, currentMode = ui.mode,
                    admitAction = { at, vt, m -> tryAdmitAction(at, vt, m) },
                    onReturnToMain = ::returnToMain, onSelectTopic = vm::selectTopic,
                )
                RecoveryMode.APPS -> recoveryAppsItems(
                    context = context, resources = resources, appsSnapshot = ui.appsSnapshot,
                    appsLoading = ui.appsLoading, currentActionToken = ui.actionToken,
                    currentViewToken = ui.viewToken, currentMode = ui.mode,
                    admitAction = { at, vt, m, snap -> tryAdmitAction(at, vt, m, snap) },
                    onRefresh = { vm.launchAppsRead(scope, context, ::isLiveForeground) },
                    onReturnToMain = ::returnToMain, onStatusMessage = vm::setStatusMessage,
                )
            }
        }
    }
}

@Composable
private fun RecoveryLifecycleEffects(
    view: android.view.View,
    lifecycle: Lifecycle,
    alive: AtomicBoolean,
    vm: RecoveryViewModel,
    ui: RecoveryUiState,
    accessibility: AccessibilityManager?,
    scroll: androidx.compose.foundation.lazy.LazyListState,
    getFocusReturnTarget: () -> FocusRequester?,
    onClearFocusReturn: () -> Unit,
    onReturnToMain: () -> Unit,
    onLaunchHelp: () -> Unit,
    onLaunchApps: () -> Unit,
    isLiveForeground: () -> Boolean,
) {
    BackHandler(enabled = ui.mode != RecoveryMode.MAIN) {
        if (isLiveForeground()) onReturnToMain()
    }
    LaunchedEffect(ui.mode, ui.hasWindowFocus, ui.resumed, alive) {
        if (ui.hasWindowFocus && ui.resumed && alive.get()) {
            withFrameNanos { }
            if (isLiveForeground()) {
                when (vm.current.mode) {
                    RecoveryMode.HELP -> if (vm.current.helpTopics == null && !vm.hasHelpLoadJob()) onLaunchHelp()
                    RecoveryMode.APPS -> if (!vm.hasAppsLoadJob()) onLaunchApps()
                    RecoveryMode.MAIN -> Unit
                }
            }
        }
    }
    LaunchedEffect(ui.focusReturnFrameArmed, ui.focusReturnViewToken) {
        val target = getFocusReturnTarget()
        val owner = ui.focusReturnViewToken
        fun current() = vm.current.focusReturnFrameArmed && target != null && getFocusReturnTarget() === target &&
            vm.current.focusReturnViewToken == owner && vm.current.viewToken == owner &&
            vm.current.mode == RecoveryMode.MAIN && isLiveForeground() &&
            accessibility?.isTouchExplorationEnabled == false
        if (current()) {
            withTimeoutOrNull(2_000L) {
                withFrameNanos { }
                if (!current()) return@withTimeoutOrNull
                scroll.scrollToItem(mainChoicesScrollIndex(vm.current.statusMessage != null))
                withFrameNanos { }
                if (!current()) return@withTimeoutOrNull
                try { target?.requestFocus() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: IllegalStateException) { /* Origin component detached or not in layout */ }
            }
        }
        if (vm.current.focusReturnViewToken == owner) onClearFocusReturn()
    }
    DisposableEffect(view, alive) {
        val windowFocusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            vm.onWindowFocusChanged(focused)
            if (!focused) onClearFocusReturn()
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(windowFocusListener)
        onDispose {
            alive.set(false)
            if (view.viewTreeObserver.isAlive) {
                view.viewTreeObserver.removeOnWindowFocusChangeListener(windowFocusListener)
            }
            vm.retireAllUnsent()
            onClearFocusReturn()
        }
    }
    DisposableEffect(lifecycle, alive) {
        val observer = LifecycleEventObserver { _, event ->
            vm.onLifecycleEvent(event)
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) onClearFocusReturn()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            alive.set(false)
            vm.retireAllUnsent()
            onClearFocusReturn()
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
