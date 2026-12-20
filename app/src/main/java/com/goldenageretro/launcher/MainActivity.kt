/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.hop.HopSprites


import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.LaunchedEffect
import com.goldenageretro.launcher.recovery.RecoveryScreen
import com.goldenageretro.launcher.recovery.PreparedStartup
import com.goldenageretro.launcher.recovery.StartupPreparation
import com.goldenageretro.launcher.recovery.StartupVerification
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancel
import androidx.lifecycle.Lifecycle
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.hardware.input.InputManager
import android.view.KeyEvent
import android.view.View
import android.provider.Settings
import androidx.compose.ui.window.DialogWindowProvider
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.ScanPacing

class MainActivity : ComponentActivity() {
    internal var topResumedForUpdateNotices by mutableStateOf(false)
        private set

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumedForUpdateNotices = isTopResumedActivity
    }

    private val initialMainPlacement = InitialMainPlacement(this)
    private lateinit var scans: LibraryScanController
    private lateinit var controllers: ControllerLearning
    private var restoredControllerState1203: Bundle? = null
    private var controllerInputs: InputManager? = null
    internal var hasGamepadButtons by mutableStateOf(false)
        private set
    private var controllerProbe: Job? = null
    private var controllerQuestionBoundary: Any = Any()
    private val controllerInputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshGamepadHints()
        override fun onInputDeviceChanged(deviceId: Int) {
            refreshGamepadHints()
            retireControllerQuestion(deviceId)
        }
        override fun onInputDeviceRemoved(deviceId: Int) = onInputDeviceChanged(deviceId)
    }

    /** Use one observer for the search label and controller footer, including hot-plug changes. */
    private fun refreshGamepadHints() {
        controllerProbe?.cancel()
        controllerProbe = lifecycleScope.launch {
            hasGamepadButtons = withContext(Dispatchers.IO) {
                HapticFeedbackEngine.probeCapabilities(applicationContext)
                try {
                    AndroidControllerProbe.detectRealControllers().any { it.hasFaceButtons }
                } catch (_: SecurityException) {
                    false
                }
            }
            applyNavigationBarPolicy(hasGamepadButtons)
        }
    }

    /** On controller-equipped handhelds, hide both Android status and nav bars with swipe-to-reveal so the UI fills the entire screen. */
    private fun applyNavigationBarPolicy(hideForHandheld: Boolean) {
        val controller = window.insetsController ?: return
        if (hideForHandheld) {
            controller.systemBarsBehavior =
                android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(android.view.WindowInsets.Type.systemBars())
        } else {
            controller.show(android.view.WindowInsets.Type.systemBars())
        }
    }

    /** A prompt owns one device's press; OS identity changes invalidate it without touching admitted writes. */
    private fun retireControllerQuestion(deviceId: Int? = null) {
        if (::controllers.isInitialized) controllers.retireQuestion(deviceId)
    }

    private fun watchControllerInputs() {
        if (controllerInputs != null) return
        val input = getSystemService(InputManager::class.java) ?: return
        input.registerInputDeviceListener(controllerInputListener, Handler(Looper.getMainLooper()))
        controllerInputs = input
        refreshGamepadHints()
    }
    private var startup by mutableStateOf<PreparedStartup?>(null)
    private var holdsHome by mutableStateOf(false)
    private val homeReturn = androidx.compose.runtime.mutableIntStateOf(0)
    private var homeEntryTransfer: HomeEntryTransfer? = null
    private var homeEntryDeferred by mutableStateOf(false)
    private var retryPending by mutableStateOf(false)
    private var retryFailed by mutableStateOf(false)
    private var retryJob: Job? = null
    private var retryOwner: Any? = null
    private var verification = StartupVerification()

    override fun onSaveInstanceState(outState: Bundle) {
        val pending = if (::controllers.isInitialized) controllers.saveInstanceState() else restoredControllerState1203
        pending?.let { outState.putBundle(ControllerLearningSnapshot1203.KEY, it) }
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        restoredControllerState1203 = ControllerLearningSnapshot1203.fromActivity(savedInstanceState)
        val arrival = incoming(intent)
        homeEntryTransfer = HomeEntries.register(this, arrival == IncomingNavigation.Home)
        homeEntryDeferred = homeEntryTransfer != null
        initialMainPlacement.enableStart(arrival.ordinaryStart, fresh = savedInstanceState == null)
        // The BBS uses this device's Keystore identity, made the first time it is turned on; an identity Android will not
        // use leaves the BBS off with its reason (only the SYSOP may replace it; BBS-SERVICE.md).
        com.goldenageretro.bbs.android.BbsService.identity = {
            (com.goldenageretro.launcher.peer.KeystoreIdentity.create() as? com.goldenageretro.launcher.peer.IdentityRead.Ready)?.identity
        }
        // X06: Preserve persisted SAF read grants shared between BBS file shares and Background Music / Appearance.
        AndroidBbs.externalUriInUseCheck = { ctx, uriText ->
            com.goldenageretro.launcher.appearance.BackgroundMusic.isUriStillReferenced(ctx, uriText)
        }
        com.goldenageretro.launcher.appearance.BackgroundMusic.externalUriInUseCheck = { ctx, uriText ->
            AndroidBbs.isUriReferencedByBbs(ctx, uriText)
        }
        if (arrival is IncomingNavigation.OpenBbsPage) openBbs.intValue++
        // ScreenScraper keeps a host's request to slow down across restarts; it sends nothing until it has that record.
        com.goldenageretro.launcher.scrape.ScreenScraperClient.configure(this)
        setContent {
            // Nested page/dialog handlers are registered later and retain priority. Root Home never exits blank.
            BackHandler(enabled = holdsHome) { }
            val updateStatus = remember { com.goldenageretro.persistence.DatabaseUpgradeStatus.watch(this@MainActivity) }
            DisposableEffect(updateStatus) { onDispose { updateStatus.close() } }
            val updating by updateStatus.phase.collectAsState()
            val restoring by StartupPreparation.restoring.collectAsState()
            var startupGraceElapsed by remember { mutableStateOf(false) }
            LaunchedEffect(startup == null) {
                if (startup == null) {
                    startupGraceElapsed = false
                    kotlinx.coroutines.delay(STARTUP_RECOVERY_GRACE_MS)
                    startupGraceElapsed = true
                }
            }
            when (val current = startup) {
                null, is PreparedStartup.Recovery -> {
                    if (shouldShowStartupSplash(
                            startupReady = false,
                            startupFailed = current is PreparedStartup.Recovery,
                            restoring = restoring,
                            upgrading = updating != null,
                            graceElapsed = startupGraceElapsed,
                        )
                    ) {
                        CalmStartupSplash()
                    } else {
                        RecoveryScreen(
                            tryAgain = ::retryStartup,
                            retryPending = retryPending,
                            retryFailed = retryFailed,
                            starting = current == null,
                            restoring = restoring && current == null,
                            upgrading = updating,
                        )
                    }
                }
                is PreparedStartup.Ready -> {
                    LaunchedEffect(current) {
                        withFrameNanos { }
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            withContext(Dispatchers.IO) {
                                val recoveryContext = kotlinx.coroutines.currentCoroutineContext()
                                runCatching {
                                    com.goldenageretro.launcher.capture.CaptureRecovery.recover(applicationContext) {
                                        recoveryContext.ensureActive()
                                    }
                                }.onFailure { if (it is CancellationException) throw it }
                            }
                        }
                    }
                    // The person's look over the bundled theme, live as it is edited (IMP-08.04).
                    val look by com.goldenageretro.launcher.appearance.Appearance.shown.collectAsState()
                    val shownTheme = remember(current.theme, look) {
                        com.goldenageretro.launcher.appearance.Appearance.theme(current.theme, look)
                    }
                    ControllerQuestionLayer(shownTheme, controllers.questionToken,
                        questionScroll = controllers.questionScroll,
                        onShown = { controllers.shown(it) }, onNotNow = { controllers.notNow(it) },
                        feedback = controllers.feedback, onRetry = { controllers.retryPersistence() },
                        retryAvailable = controllers.canRetryPersistence,
                        foreground = ownsControllerQuestion) {
                        FoundationShell(
                            shownTheme,
                            folders = current.folders,
                            scans = current.scans,
                            review = current.review,
                            libraryPaused = current.paused,
                            openBbs = openBbs.intValue,
                            homeReturn = homeReturn.intValue,
                            openHomeSettings = ::openHomeSettings,
                        )
                        // Record and Stop on the screen that is not the games screen, by the person's setting (IMP-24.03).
                        com.goldenageretro.launcher.capture.CaptureControlLayer(shownTheme)
                    }
                    val backQuestion = controllers.questionToken
                    BackHandler(enabled = backQuestion != null) {
                        if (backQuestion != null && ownsControllerQuestion()) {
                            controllers.notNow(backQuestion)
                        }
                    }
                    LaunchedEffect(current) {
                        withFrameNanos { }
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            StartupPreparation.verified(applicationContext, current, verification)
                        }
                    }
                }
            }
            LaunchedEffect(homeEntryDeferred) {
                // The shell has reached a frame before even the counter directory getter is attempted (INV-23/185).
                withFrameNanos { }
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    if (!homeEntryDeferred && startup == null) prepareStartup()
                }
            }
        }
    }

    private suspend fun prepareStartup() {
        val result = StartupPreparation.prepare(applicationContext)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || isFinishing || isDestroyed) return
        if (result is PreparedStartup.Ready) {
            try {
                val ownerScope = lifecycleScope
                val learned = withContext(Dispatchers.IO) {
                    ControllerLearning(applicationContext, ownerScope, restoredControllerState1203)
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || isFinishing || isDestroyed) return
                retireControllerQuestion()
                controllers = learned
                watchControllerInputs()
                scans = result.scans
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                startup = StartupPreparation.failed(result)
                return
            }
        }
        startup = result
        if (result is PreparedStartup.Ready) initialMainPlacement.consider()
    }

    /** No recreation until the explicit retry's durable write is acknowledged by the still-current foreground owner. */
    private fun retryStartup() {
        val recovery = startup as? PreparedStartup.Recovery ?: return
        if (retryPending || !hasWindowFocus() || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val owner = Any()
        retryOwner = owner
        retryPending = true
        retryFailed = false
        retryJob = lifecycleScope.launch {
            try {
                val accepted = StartupPreparation.retry(applicationContext, recovery)
                ensureActive()
                if (retryOwner !== owner || startup !== recovery || !hasWindowFocus() ||
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                if (accepted) recreate() else retryFailed = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (retryOwner === owner && startup === recovery) retryFailed = true
            } finally {
                if (retryOwner === owner) {
                    retryOwner = null
                    retryPending = false
                }
            }
        }
    }

    /** Every controller key passes the learned X and Y layout first (INV-179); an answer to the question goes no further. */
    // Overriding Activity.dispatchKeyEvent and calling super is the platform's documented pattern; androidx marks its own
    // override of it library-internal, so lint reports the super call. Nothing restricted is called beyond that.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        initialMainPlacement.retire()
        // A screen that is skippable by any button takes the first press, wherever focus is (INV-213). Volume keys keep
        // their meaning: turning a sound down never skips it.
        if (::controllers.isInitialized && controllers.questionToken != null) {
            return dispatchQuestionInput(event) { super.dispatchKeyEvent(it) }
        }
        if (proofRefreshKeys.onKey(event.action, event.keyCode, event.isCanceled)) return true
        val skip = anyButton
        if (skip != null && event.action == KeyEvent.ACTION_DOWN && event.keyCode !in VOLUME_KEYS && skip()) return true
        // Interface sounds (baseline 1084), off by default: a soft click as the person moves and chooses.
        com.goldenageretro.launcher.appearance.UiSounds.kindFor(event)?.let {
            com.goldenageretro.launcher.appearance.UiSounds.play(this, it)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    HapticFeedbackEngine.emit(window?.decorView, this, HapticCue.DPAD_NAV)
                }
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_ESCAPE -> {
                    if (event.repeatCount == 0 && !event.isCanceled) {
                        HapticFeedbackEngine.emit(window?.decorView, this, HapticCue.BACK_CANCEL)
                    }
                }
            }
        }
        return dispatchControllerInput(event) { super.dispatchKeyEvent(it) }
    }

    /** Activity and owned dialog windows use the same translation/release policy (baseline141; INV-321). */
    internal fun dispatchControllerInput(event: KeyEvent, send: (KeyEvent) -> Boolean): Boolean {
        // What a controller press means (A confirms on release; cancelled and unplugged releases never press) is decided
        // once, here, for every screen (ControllerPress; INV-321).
        if (!::controllers.isInitialized) return presses.dispatch(event, send)
        if (controllers.questionToken != null) return dispatchQuestionInput(event, send)
        val boundary = controllerQuestionBoundary
        val translated = controllers.translate(event, canAsk = ownsControllerQuestion)
        if (controllers.questionToken != null) {
            controllerQuestionBoundary = Any()
            // An explicit foreground question ends behind-page holds, never already admitted writes.
            holds.toList().forEach { it() }
            unhandledY?.invoke(false)
        }
        return translated?.let { key -> presses.dispatch(key) { delivery ->
            // ControllerPress may settle an older long release later; a new question forbids its replay.
            if (controllerQuestionBoundary !== boundary || controllers.questionToken != null) true else send(delivery)
        } } ?: true
    }

    /** Current in-window question precedes every app shortcut; OS volume, Home and Power stay system-owned. */
    private fun dispatchQuestionInput(event: KeyEvent, send: (KeyEvent) -> Boolean): Boolean {
        if (event.keyCode in VOLUME_KEYS || event.keyCode == KeyEvent.KEYCODE_HOME ||
            event.keyCode == KeyEvent.KEYCODE_POWER) {
            if (event.keyCode == KeyEvent.KEYCODE_HOME || event.keyCode == KeyEvent.KEYCODE_POWER) {
                retireControllerQuestion()
            }
            return send(event)
        }
        if (!ownsControllerQuestion()) { retireControllerQuestion(); return true }
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_X || event.keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
            controllers.translate(event)
        } else controllers.dismiss(event)
        // Even the key that closes this question is consumed, not replayed to the newly visible page.
        return true
    }

    private val presses by lazy { ControllerPress(android.os.Handler(mainLooper), ::withhold) }

    /**
     * The active page's hold Y when no control took the key: before anything is focused, Android falls back here.
     * Library, Apps and Voice own their capture; other normal pages use the shared Settings command capture.
     * Only the current subscriber may clear this handler. Native modal and controller-question routing precede it.
     */
    internal var unhandledY: ((pressed: Boolean) -> Unit)? = null

    /** Dismisses transient top-screen dialogs (e.g. Slot Machine) when global Y voice search begins. */
    internal var onGlobalVoiceStart: (() -> Unit)? = null

    /** Count of currently attached local dialogs registered with [RegisterLocalCompanionInput]. */
    internal var localDialogCount: Int = 0

    // A dialog or the other display may forward input to Main while Main cannot show or own a question.
    private val ownsControllerQuestion = {
        startup is PreparedStartup.Ready && hasWindowFocus() && localDialogCount == 0 &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !isFinishing && !isDestroyed
    }

    /** Live local modal dialog root views so companion-display key forwarding reaches the active dialog. */
    internal val activeLocalDialogViews = mutableListOf<View>()

    internal fun dispatchActiveLocalDialogKeyEvent(event: KeyEvent): Boolean {
        val target = activeLocalDialogViews.lastOrNull { it.isAttachedToWindow } ?: return false
        val window = (target.parent as? DialogWindowProvider)?.window
        val callback = window?.callback
        if (callback is LibraryDialogKeyCallback) return callback.dispatchKeyEvent(event)
        return dispatchControllerInput(event) { translated ->
            val handled = callback?.dispatchKeyEvent(translated) ?: target.rootView.dispatchKeyEvent(translated)
            if (!handled && translated.keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
                dispatchGlobalVoiceY(translated)
            } else {
                handled
            }
        }
    }

    /** Count of currently open Baseline-260 press-owned dialogs (e.g. Play with…) blocking global Y voice capture. */
    internal var modalPressDialogCount: Int = 0

    /** True while the full-bleed upper-display cinema overlay is open, blocking hidden global Y voice capture. */
    internal var cinemaOverlayOpen: Boolean = false

    internal fun hasControllerQuestion(): Boolean =
        ::controllers.isInitialized && controllers.questionToken != null

    /** Routes a translated global Y hold/release from a dialog or companion window to the active voice owner. */
    internal fun dispatchGlobalVoiceY(event: KeyEvent): Boolean {
        if (hasControllerQuestion() || modalPressDialogCount > 0 || cinemaOverlayOpen) return false
        val y = unhandledY ?: return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0 && !event.isCanceled) {
                onGlobalVoiceStart?.invoke()
                y(true)
            }
            KeyEvent.ACTION_UP -> y(false)
            else -> return false
        }
        return true
    }

    /**
     * Quick actions from the Menu/Start control when no control took the key (WF-10): right after a start nothing is
     * focused, and the shell's own key handler only hears keys inside its focused tree. Only the shell sets it.
     */
    internal var unhandledMenu: (() -> Unit)? = null

    /**
     * Fallback L1/R1 bumper handler for active sub-pages (e.g., Emulators Hub) when opened in Android touch mode
     * before any Compose node inside the page holds focus. Cleared strictly by identity on page disposal.
     */
    internal var unhandledBumper: ((Int) -> Boolean)? = null

    /**
     * The holds on screen (Clear games database, hold to talk), each ended at once, inside the key's own dispatch, when a
     * release is withheld from the screens (INV-321; [EndsOnWithheldRelease]). Synchronous on purpose: a hold told a
     * frame later could complete first (LifecycleAttackTest.av03_aHoldInterruptedByLeavingTheAppNeverCompletes).
     */
    internal val holds = mutableSetOf<() -> Unit>()

    /** Owned buttons retire on canceled input; ordinary long-release settling still keeps their arm. */
    internal val canceledPresses = mutableSetOf<() -> Unit>()

    private fun withhold(event: KeyEvent) {
        if (event.isCanceled) canceledPresses.toList().forEach { it() }
        holds.toList().forEach { it() }
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_Y) unhandledY?.invoke(false)
    }

    private val proofRefreshKeys = ProofRefreshKeyGate()

    /** Retire an active verifying picture on controller input and consume the dismissing press (GA-IND-002). */
    internal fun bindProofRefreshKeyDown(handler: () -> Boolean): () -> Unit = proofRefreshKeys.bind(handler)

    /** A screen's "any button" (the paced BBS call, INV-213): true when it used the press. Null on every other screen. */
    internal var anyButton: (() -> Boolean)? = null
        private set

    private var buttonSubscription: Any? = null

    /**
     * A screen owns its subscription; disposing an older screen cannot clear a replacement, even for the same handler.
     */
    internal fun bindAnyButton(handler: () -> Boolean): () -> Unit {
        val subscription = Any()
        buttonSubscription = subscription
        anyButton = handler
        return {
            if (buttonSubscription === subscription) {
                anyButton = null
                buttonSubscription = null
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (unhandledMenu != null && (keyCode == KeyEvent.KEYCODE_BUTTON_START || keyCode == KeyEvent.KEYCODE_MENU)) return true
        if ((keyCode == KeyEvent.KEYCODE_BUTTON_L1 || keyCode == KeyEvent.KEYCODE_BUTTON_R1) &&
            event.repeatCount == 0 && unhandledBumper?.invoke(keyCode) == true
        ) return true
        val y = unhandledY
        if (y == null || keyCode != KeyEvent.KEYCODE_BUTTON_Y) return super.onKeyDown(keyCode, event)
        if (cinemaOverlayOpen) return true
        if (event.repeatCount == 0) y(true)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val menu = unhandledMenu
        if (menu != null && (keyCode == KeyEvent.KEYCODE_BUTTON_START || keyCode == KeyEvent.KEYCODE_MENU)) {
            menu()
            return true
        }
        val y = unhandledY
        if (y == null || keyCode != KeyEvent.KEYCODE_BUTTON_Y) return super.onKeyUp(keyCode, event)
        if (cinemaOverlayOpen) return true
        y(false)
        return true
    }

    // Leaving Goldenage no longer stops a scan (INV-45 as amended); it continues gently while another app is in front.
    override fun onStart() {
        super.onStart()
        holdsHome = homeRoleHeld()
        verification = StartupVerification()
        if (!homeEntryDeferred) markMainInFront()
    }

    /** One named foreground integration shared by normal start and admitted Home fallback. */
    private fun markMainInFront() {
        ScanPacing.throttled = false
        com.goldenageretro.bbs.android.AndroidBbs.inFront = true
        com.goldenageretro.launcher.appearance.BackgroundMusic.front(applicationContext, true)
    }

    override fun onResume() {
        super.onResume()
        window.decorView.post {
            if (startup is PreparedStartup.Ready) initialMainPlacement.consider()
        }
        homeEntryTransfer?.consider()
        HomeEntries.focused(this)
        // Keep my BBS on (baseline 653; INV-45 as amended): from the screen in front, once a run, read off the main thread.
        val app = applicationContext
        lifecycleScope.launch(Dispatchers.IO) { AndroidBbs.turnOnIfKept(app) }
    }

    private fun retireRetry() {
        retryOwner = null
        retryJob?.cancel()
        retryJob = null
        retryPending = false
    }

    /** The setup owner already has the exact acknowledged choice. */
    internal fun applySetupScreens(saved: Arrangement) {
        if (startup is PreparedStartup.Ready) initialMainPlacement.applyConfirmed(saved)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        CompanionEntries.noteFocusChanged()
        if (hasFocus) {
            applyNavigationBarPolicy(hasGamepadButtons)
            homeEntryTransfer?.consider()
            HomeEntries.focused(this)
            // LIVE-02: Restore window view focus after returning from Home/Recents/Sleep so D-pad input never dead-zones.
            window.decorView.post {
                if (hasWindowFocus() && currentFocus == null && localDialogCount == 0) {
                    window.decorView.requestFocus()
                }
            }
        }
        if (!hasFocus) { initialMainPlacement.retire(); retireRetry(); retireControllerQuestion() }
        else if (startup is PreparedStartup.Ready) initialMainPlacement.consider()
    }

    override fun onUserInteraction() {
        initialMainPlacement.retire()
        super.onUserInteraction()
    }

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        initialMainPlacement.retire()
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onTrimMemory(level: Int) {
        PlatformButtonSprites.trimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            com.goldenageretro.launcher.typewriter.TypewriterSprites.evictAll()
            com.goldenageretro.launcher.catalog.timemachine.TimeMachineSprites.evictAll()
            HopSprites.evictAll()
        }
        super.onTrimMemory(level)
    }

    override fun onStop() {
        HapticFeedbackEngine.cancelPending()
        initialMainPlacement.retire()
        retireControllerQuestion()
        verification.retire()
        retireRetry()
        if (!homeEntryDeferred) {
            ScanPacing.throttled = true
            com.goldenageretro.bbs.android.AndroidBbs.inFront = false
            com.goldenageretro.launcher.appearance.BackgroundMusic.front(applicationContext, false)
        }
        super.onStop()
    }

    override fun onDestroy() {
        HomeEntries.remove(this)
        initialMainPlacement.retire()
        retireControllerQuestion()
        controllerInputs?.unregisterInputDeviceListener(controllerInputListener)
        controllerInputs = null
        verification.retire()
        retireRetry()
        super.onDestroy()
    }

    /** A tapped BBS notice opens the BBS page (baseline 83). */
    private val openBbs = androidx.compose.runtime.mutableIntStateOf(0)

    /**
     * The only read of an arriving intent in this exported activity (IMP-17.03, baseline 493; a host check refuses any
     * other). Any app can start it explicitly with anything attached, so only navigation headers and the BBS notice's
     * one string extra are read, and [incomingNavigation] decides what they may become: a page, never an action.
     * A malformed extra cannot prevent the independent startup shell from drawing.
     */
    private fun incoming(arrived: Intent?, roleHeld: Boolean = homeRoleHeld()): IncomingNavigation =
        incomingNavigation(roleHeld, arrived?.action, arrived?.categories.orEmpty()) { key -> arrived?.getStringExtra(key) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        initialMainPlacement.retire()
        holdsHome = homeRoleHeld()
        when (val arrival = incoming(intent, holdsHome)) {
            IncomingNavigation.Home -> acceptHomeNavigation()
            is IncomingNavigation.OpenBbsPage -> openBbs.intValue++
            is IncomingNavigation.Ordinary -> if (arrival.iconStart) {
                initialMainPlacement.enableLauncherEntry()
                if (startup is PreparedStartup.Ready) initialMainPlacement.consider()
            }
        }
    }

    internal fun currentHomeRequest(): Boolean = incoming(intent) == IncomingNavigation.Home

    internal fun acceptHomeNavigation() { homeReturn.intValue++ }

    internal fun resumeOrdinaryHomeStartup() {
        homeEntryDeferred = false
        if (hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            markMainInFront()
        }
    }

    /** Public platform role only; intent data cannot make this activity the Home owner. */
    private fun homeRoleHeld(): Boolean = try {
        getSystemService(android.app.role.RoleManager::class.java)?.isRoleHeld(android.app.role.RoleManager.ROLE_HOME) == true
    } catch (_: RuntimeException) { false }

    private fun openHomeSettings(): Boolean = try {
        CompanionLaunches.start(this, Intent(Settings.ACTION_HOME_SETTINGS))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

private val VOLUME_KEYS = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)
