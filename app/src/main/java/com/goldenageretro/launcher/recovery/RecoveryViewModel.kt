/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.content.Context
import android.content.res.Resources
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.goldenageretro.launcher.ManualTopic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Immutable UI state for [RecoveryScreen], isolating token admission, mode transitions, help/apps snapshots,
 * and focus-return coordination from the Compose tree so recovery transitions can be unit-tested on the JVM.
 */
internal data class RecoveryUiState(
    val hasWindowFocus: Boolean = false,
    val resumed: Boolean = false,
    val viewToken: Long = 0L,
    val actionToken: Long = 0L,
    val helpReadToken: Long = 0L,
    val appsReadToken: Long = 0L,
    val mode: RecoveryMode = RecoveryMode.MAIN,
    val statusMessage: String? = null,
    val activeArmedPress: ArmedPress? = null,
    val focusReturnViewToken: Long = 0L,
    val focusReturnFrameArmed: Boolean = false,
    val helpTopics: List<ManualTopic>? = null,
    val selectedTopic: ManualTopic? = null,
    val helpLoading: Boolean = false,
    val appsSnapshot: RecoveryAppsSnapshot? = null,
    val appsLoading: Boolean = false,
)

/**
 * State holder for [RecoveryScreen].
 *
 * Enforces single-use action admission tokens (INV-23), retires pending reads on pause/stop/focus-loss,
 * and exposes all recovery screen state through an immutable [StateFlow].
 */
internal class RecoveryViewModel(
    initialWindowFocus: Boolean = false,
    initialResumed: Boolean = false,
    private val tokens: RecoveryTokens = RecoveryTokens(),
) : ViewModel() {
    private val mutable = MutableStateFlow(
        RecoveryUiState(
            hasWindowFocus = initialWindowFocus,
            resumed = initialResumed,
            viewToken = tokens.next(),
            actionToken = tokens.next(),
            helpReadToken = tokens.next(),
            appsReadToken = tokens.next(),
        ),
    )
    val state: StateFlow<RecoveryUiState> = mutable.asStateFlow()
    val current: RecoveryUiState get() = mutable.value

    private var helpLoadJob: Job? = null
    private var appsLoadJob: Job? = null
    private var entryInitialized = true

    fun syncEntryIfNeeded(hasWindowFocus: Boolean, resumed: Boolean) {
        if (entryInitialized) return
        entryInitialized = true
        mutable.value = RecoveryUiState(
            hasWindowFocus = hasWindowFocus,
            resumed = resumed,
            viewToken = tokens.next(),
            actionToken = tokens.next(),
            helpReadToken = tokens.next(),
            appsReadToken = tokens.next(),
        )
    }

    fun resetForExit() {
        helpLoadJob?.cancel()
        helpLoadJob = null
        appsLoadJob?.cancel()
        appsLoadJob = null
        entryInitialized = false
        mutable.value = RecoveryUiState(
            viewToken = tokens.next(),
            actionToken = tokens.next(),
            helpReadToken = tokens.next(),
            appsReadToken = tokens.next(),
        )
    }

    override fun onCleared() {
        helpLoadJob?.cancel()
        helpLoadJob = null
        appsLoadJob?.cancel()
        appsLoadJob = null
    }

    fun setStatusMessage(message: String?) {
        mutable.update { it.copy(statusMessage = message) }
    }

    fun cancelFocusReturn() {
        mutable.update { it.copy(focusReturnViewToken = 0L, focusReturnFrameArmed = false) }
    }

    fun retireHelpRead() {
        helpLoadJob?.cancel()
        helpLoadJob = null
        mutable.update { it.copy(helpReadToken = tokens.next(), helpLoading = false) }
    }

    fun retireAppsRead() {
        appsLoadJob?.cancel()
        appsLoadJob = null
        mutable.update { it.copy(appsReadToken = tokens.next(), appsLoading = false) }
    }

    fun retireAllUnsent() {
        helpLoadJob?.cancel()
        helpLoadJob = null
        appsLoadJob?.cancel()
        appsLoadJob = null
        mutable.update {
            it.copy(
                actionToken = tokens.next(),
                helpReadToken = tokens.next(),
                appsReadToken = tokens.next(),
                helpLoading = false,
                appsLoading = false,
                activeArmedPress = null,
                focusReturnViewToken = 0L,
                focusReturnFrameArmed = false,
            )
        }
    }

    fun onWindowFocusChanged(focused: Boolean) {
        if (focused) {
            mutable.update { it.copy(hasWindowFocus = true) }
        } else {
            mutable.update { it.copy(hasWindowFocus = false) }
            retireAllUnsent()
        }
    }

    fun onLifecycleEvent(event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_RESUME -> mutable.update { it.copy(resumed = true) }
            Lifecycle.Event.ON_PAUSE -> {
                mutable.update { it.copy(resumed = false) }
                retireAllUnsent()
            }
            Lifecycle.Event.ON_STOP -> {
                mutable.update { it.copy(viewToken = tokens.next(), resumed = false) }
                retireAllUnsent()
            }
            else -> Unit
        }
    }

    fun returnToMain(armFocusReturn: Boolean): Long {
        helpLoadJob?.cancel()
        helpLoadJob = null
        appsLoadJob?.cancel()
        appsLoadJob = null
        val nextViewToken = tokens.next()
        mutable.update {
            it.copy(
                viewToken = nextViewToken,
                actionToken = tokens.next(),
                helpReadToken = tokens.next(),
                appsReadToken = tokens.next(),
                helpLoading = false,
                appsLoading = false,
                mode = RecoveryMode.MAIN,
                selectedTopic = null,
                activeArmedPress = null,
                focusReturnViewToken = if (armFocusReturn) nextViewToken else 0L,
                focusReturnFrameArmed = armFocusReturn,
            )
        }
        return nextViewToken
    }

    fun openMode(nextMode: RecoveryMode) {
        mutable.update {
            it.copy(viewToken = tokens.next(), actionToken = tokens.next(), mode = nextMode)
        }
    }

    fun selectTopic(topic: ManualTopic?) {
        mutable.update {
            it.copy(viewToken = tokens.next(), actionToken = tokens.next(), selectedTopic = topic)
        }
    }

    fun armKeyPress(press: ArmedPress) {
        mutable.update { it.copy(activeArmedPress = press) }
    }

    fun takeArmedPress(): ArmedPress? {
        var armed: ArmedPress? = null
        mutable.update {
            armed = it.activeArmedPress
            it.copy(activeArmedPress = null)
        }
        return armed
    }

    fun tryAdmitAction(
        alive: Boolean,
        hasWindowFocus: Boolean,
        resumed: Boolean,
        renderedActionToken: Long,
        renderedViewToken: Long,
        renderedMode: RecoveryMode,
        renderedSnapshot: RecoveryAppsSnapshot? = null,
    ): Boolean {
        val snap = current
        val admitted = canAdmitRecoveryAction(
            alive = alive,
            hasWindowFocus = hasWindowFocus,
            resumed = resumed,
            currentViewToken = snap.viewToken,
            renderedViewToken = renderedViewToken,
            currentActionToken = snap.actionToken,
            renderedActionToken = renderedActionToken,
            currentMode = snap.mode,
            renderedMode = renderedMode,
            snapshotMatches = renderedSnapshot == null || snap.appsSnapshot === renderedSnapshot,
        )
        if (!admitted) return false
        mutable.update {
            it.copy(actionToken = tokens.next(), focusReturnViewToken = 0L, focusReturnFrameArmed = false)
        }
        return true
    }

    fun hasHelpLoadJob(): Boolean = helpLoadJob != null
    fun hasAppsLoadJob(): Boolean = appsLoadJob != null

    fun launchAppsRead(
        scope: CoroutineScope,
        context: Context,
        isLiveForeground: () -> Boolean,
    ) {
        runAppsRead(scope, isLiveForeground) { previous ->
            withContext(Dispatchers.IO) { RecoveryApps.read(context, previous) }
        }
    }

    fun runAppsRead(
        scope: CoroutineScope,
        isLiveForeground: () -> Boolean,
        read: suspend (RecoveryAppsSnapshot?) -> RecoveryAppsSnapshot,
    ) {
        retireAppsRead()
        val capturedReadToken = current.appsReadToken
        val capturedViewToken = current.viewToken
        val previous = current.appsSnapshot
        mutable.update { it.copy(actionToken = tokens.next(), appsLoading = true) }
        appsLoadJob = scope.launch {
            try {
                if (isLiveForeground() && current.viewToken == capturedViewToken &&
                    current.appsReadToken == capturedReadToken && current.mode == RecoveryMode.APPS
                ) {
                    val next = read(previous)
                    if (isLiveForeground() && current.viewToken == capturedViewToken &&
                        current.appsReadToken == capturedReadToken && current.mode == RecoveryMode.APPS
                    ) {
                        mutable.update { it.copy(appsSnapshot = next, actionToken = tokens.next()) }
                    }
                }
            } finally {
                if (current.appsReadToken == capturedReadToken) {
                    appsLoadJob = null
                    mutable.update { it.copy(appsLoading = false) }
                }
            }
        }
    }

    fun launchHelpRead(
        scope: CoroutineScope,
        resources: Resources,
        isLiveForeground: () -> Boolean,
    ) {
        runHelpRead(scope, isLiveForeground) {
            withContext(Dispatchers.IO) { RecoveryHelp.loadTopics(resources) }
        }
    }

    fun runHelpRead(
        scope: CoroutineScope,
        isLiveForeground: () -> Boolean,
        read: suspend () -> List<ManualTopic>,
    ) {
        retireHelpRead()
        val capturedReadToken = current.helpReadToken
        val capturedViewToken = current.viewToken
        mutable.update { it.copy(helpLoading = true) }
        helpLoadJob = scope.launch {
            try {
                if (isLiveForeground() && current.viewToken == capturedViewToken &&
                    current.helpReadToken == capturedReadToken && current.mode == RecoveryMode.HELP
                ) {
                    val loaded = read()
                    if (isLiveForeground() && current.viewToken == capturedViewToken &&
                        current.helpReadToken == capturedReadToken && current.mode == RecoveryMode.HELP
                    ) {
                        mutable.update { it.copy(helpTopics = loaded) }
                    }
                }
            } finally {
                if (current.helpReadToken == capturedReadToken) {
                    helpLoadJob = null
                    mutable.update { it.copy(helpLoading = false) }
                }
            }
        }
    }

    companion object {
        fun factory(
            initialWindowFocus: Boolean = false,
            initialResumed: Boolean = false,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                requireNotNull(modelClass.cast(RecoveryViewModel(initialWindowFocus, initialResumed))) {
                    "Unsupported ViewModel class: ${modelClass.name}"
                }
        }
    }
}
