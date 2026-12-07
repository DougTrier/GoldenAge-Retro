/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.capture.Capture
import com.goldenageretro.launcher.capture.LiveChoice
import com.goldenageretro.launcher.capture.StreamDestinations
import com.goldenageretro.launcher.capture.liveChoice
import com.goldenageretro.launcher.update.UpdateFeed
import com.goldenageretro.launcher.update.UpdateNoticeObserver
import com.goldenageretro.launcher.update.UpdateNoticeHeader
import com.goldenageretro.launcher.update.UpdateNotices
import com.goldenageretro.launcher.update.UpdateController
import com.goldenageretro.theme.ThemeLabel

import com.goldenageretro.launcher.appearance.LocalThemeContextHost
import com.goldenageretro.launcher.appearance.ThemeViewSurface
import com.goldenageretro.launcher.appearance.rememberThemeContextRoot
import com.goldenageretro.launcher.appearance.themeContextForRoot

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.ui.res.painterResource
import com.goldenageretro.theme.ImageRole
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
import androidx.lifecycle.LifecycleEventObserver
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.StillOpenNotice
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.hardware.input.InputManager
import android.view.KeyEvent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import com.goldenageretro.hardware.NavigationRoute
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.goldenageretro.persistence.LibraryClear
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.ScanPacing
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.TypeRole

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
    private var controllerQuestionBoundary: Any = Any()
    private val controllerInputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = Unit
        override fun onInputDeviceChanged(deviceId: Int) { retireControllerQuestion(deviceId) }
        override fun onInputDeviceRemoved(deviceId: Int) { retireControllerQuestion(deviceId) }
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
            when (val current = startup) {
                null, is PreparedStartup.Recovery -> RecoveryScreen(
                    tryAgain = ::retryStartup,
                    retryPending = retryPending,
                    retryFailed = retryFailed,
                    starting = current == null,
                    restoring = restoring && current == null,
                    upgrading = updating,
                )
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
                        onShown = { controllers.shown(it) }, onNotNow = { controllers.notNow(it) },
                        feedback = controllers.feedback, onRetry = { controllers.retryPersistence() },
                        retryAvailable = controllers.canRetryPersistence,
                        foreground = { hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                            !isFinishing && !isDestroyed }) {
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
                        if (backQuestion != null && hasWindowFocus() &&
                            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !isFinishing && !isDestroyed) {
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
        return dispatchControllerInput(event) { super.dispatchKeyEvent(it) }
    }

    /** Activity and owned dialog windows use the same translation/release policy (baseline141; INV-321). */
    internal fun dispatchControllerInput(event: KeyEvent, send: (KeyEvent) -> Boolean): Boolean {
        // What a controller press means (A confirms on release; cancelled and unplugged releases never press) is decided
        // once, here, for every screen (ControllerPress; INV-321).
        if (!::controllers.isInitialized) return presses.dispatch(event, send)
        if (controllers.questionToken != null) return dispatchQuestionInput(event, send)
        val boundary = controllerQuestionBoundary
        val translated = controllers.translate(event)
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
        if (!hasWindowFocus() || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
            isFinishing || isDestroyed) { retireControllerQuestion(); return true }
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

    /** Count of currently open Baseline-260 press-owned dialogs (e.g. Play with…) blocking global Y voice capture. */
    internal var modalPressDialogCount: Int = 0

    internal fun hasControllerQuestion(): Boolean =
        ::controllers.isInitialized && controllers.questionToken != null

    /** Routes a translated global Y hold/release from a dialog or companion window to the active voice owner. */
    internal fun dispatchGlobalVoiceY(event: KeyEvent): Boolean {
        if (hasControllerQuestion() || modalPressDialogCount > 0) return false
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
        val y = unhandledY
        if (y == null || keyCode != KeyEvent.KEYCODE_BUTTON_Y) return super.onKeyDown(keyCode, event)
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
        Thread({ com.goldenageretro.bbs.android.AndroidBbs.turnOnIfKept(app) }, "goldenage-keep-on").start()
    }

    private fun retireRetry() {
        retryOwner = null
        retryJob?.cancel()
        retryJob = null
        retryPending = false
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            homeEntryTransfer?.consider()
            HomeEntries.focused(this)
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

    override fun onStop() {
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

internal enum class Page { BBS, LIBRARY, APPS, SETTINGS, MANUAL }

/**
 * Whether the header (wordmark and tabs) is shown (INV-556): always, except on the BBS while the on-screen keyboard is
 * open, where the BBS's input and its choices need the height. Every tab is back the moment the keyboard closes.
 */
internal fun headerKept(onBbs: Boolean, keyboardOpen: Boolean): Boolean = !(onBbs && keyboardOpen)

/** The page a page destination opens (baseline 248); null for a setting. A closed map: nothing else is reachable. */
private fun pageOf(destination: LocalNavigationDestination): Page? = when (destination) {
    LocalNavigationDestination.BBS_PAGE -> Page.BBS
    LocalNavigationDestination.LIBRARY_PAGE -> Page.LIBRARY
    LocalNavigationDestination.APPS_PAGE -> Page.APPS
    LocalNavigationDestination.SETTINGS_PAGE -> Page.SETTINGS
    LocalNavigationDestination.MANUAL_PAGE -> Page.MANUAL
    else -> null
}

/** A destination's exact route, as 128's catalog resolves it. */
private val LocalNavigationDestination.route: NavigationRoute get() = NavigationRoute(kind, key)

/**
 * Wiring-test hooks for the shell's voice return only (baseline 116): in place of the launch journal's once-only
 * return, the library read and the launch call. Production passes none and uses the real ones.
 */
internal class VoiceShellHooks(val returns: suspend () -> LaunchRecord?, val library: suspend () -> SearchLibraryRead,
    val onChosen: (SearchGame, String?) -> Unit,
    /** Fixture words searched once when Voice search opens, held in memory only (baseline 118 shell test). */
    val restoreQuery: String? = null,
    /** The Library's and Voice search's holds, for a local navigation shell test (baseline 537); none by default. */
    val talk: TalkHooks? = null)

/**
 * The shell's side of coming back from a game (same task, home screen, or a cold start after the app was killed).
 * Each time the app resumes, the last dispatched launch is marked returned once (INV-21). A voice launch then opens
 * Voice search with [openVoice] unless [showingVoice], and is returned here by its stable game ID and platform only:
 * what was said is never stored, read back or passed on (INV-162, baseline 116). Saved state holds those identifiers
 * alone, so a recreated activity still shows the game after the journal's return was used. Once Voice search is
 * left, the return is forgotten. Nothing is ever relaunched (INV-177). [hooks] replace the journal in wiring tests only.
 */
@Composable
private fun rememberVoiceReturn(hooks: VoiceShellHooks?, showingVoice: () -> Boolean,
    openVoice: () -> Unit): VoiceReturn? {
    var voiceReturn by rememberSaveable(stateSaver = VoiceReturnSaver) { mutableStateOf<VoiceReturn?>(null) }
    val context = LocalContext.current
    val journal = remember { GameLauncher.open(context) }
    val returnedOnce: suspend () -> LaunchRecord? = hooks?.returns ?: { journal.returned() }
    // Read live: the resume observer outlives the composition that registered it.
    val showing by rememberUpdatedState(showingVoice)
    val open by rememberUpdatedState(openVoice)
    val lifecycle = (context as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val scope = kotlinx.coroutines.MainScope()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch {
                val returned = returnedOnce()
                // The one claim of this return also offers to close the emulator (INV-770); never a relaunch.
                returned?.let { back ->
                    com.goldenageretro.launcher.launch.StillOpenNotice.forReturn(context, back.launchId, back.emulatorPackage)
                        ?.let { com.goldenageretro.launcher.launch.StillOpenNotice.showing = it }
                }
                returned?.takeIf { it.returnSurface == RETURN_VOICE }?.let { back ->
                    voiceReturn = VoiceReturn(back.launchId, back.gameId, back.platformId)
                    if (!showing()) open()
                }
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer); scope.cancel() }
    }
    // Checked live again inside, so a return handled before this first runs is kept.
    val shown = showingVoice()
    LaunchedEffect(shown) { if (!showing()) voiceReturn = null }
    return voiceReturn
}

/**
 * The launcher shell (concept R001, IMPLEMENTATION-BASELINE-50): a header row with the title on the left and the other
 * pages on the right, and the page below it. The page itself does not scroll; a panel scrolls inside itself only when
 * large text needs it (INV-44). Settings and the Manual are always one action away (INV-23).
 */
@Composable
internal fun FoundationShell(theme: Theme, folders: LibraryFolderSelection? = null,
    scans: LibraryScanController? = null,
    review: NeedsReviewService? = null,
    onLibraryExit: () -> Unit = {},
    // Level 2 or 3 of the start-up ladder: nothing that reads the library's derived data is shown this start.
    libraryPaused: Boolean = false,
    /** Grows each time a BBS notice is tapped: the BBS page is opened (baseline 83). */
    openBbs: Int = 0,
    /** In-process Home navigation only; startup, store and retained Library state remain live. */
    homeReturn: Int = 0,
    voiceHooks: VoiceShellHooks? = null,
    // Read-only fixture forwarding; production null retains the page service read.
    reviewRead880: (suspend () -> NeedsReviewService.Load)? = null,
    openHomeSettings: () -> Boolean) {
    var pageName by rememberSaveable { mutableStateOf(Page.LIBRARY.name) }
    var section by rememberSaveable { mutableStateOf("") }
    var manualResources by rememberSaveable { mutableStateOf(false) }
    // Back returns to the screen it came from (INV-639): the Settings tile last opened and the group last chosen.
    var settingsTile by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsGroup by rememberSaveable { mutableStateOf<String?>(null) }
    // Controller quick actions (WF-10) and Random game (IMP-26.04), opened from the Menu/Start control.
    var quickOpen by remember { mutableStateOf(false) }
    var randomOpen by remember { mutableStateOf(false) }
    var androidOpen by remember { mutableStateOf(false) }
    var collectionsOpen by remember { mutableStateOf(false) }
    var discoverOpen by remember { mutableStateOf(false) }
    var shortcutsOpen by remember { mutableStateOf(false) }
    val appContext = LocalContext.current.applicationContext
    // Start pressed before anything is focused reaches the activity instead of the shell's key handler below.
    val shellActivity = androidx.activity.compose.LocalActivity.current as? MainActivity
    DisposableEffect(shellActivity) {
        val handler: () -> Unit = { if (!quickOpen && !randomOpen) quickOpen = true }
        shellActivity?.unhandledMenu = handler
        onDispose { if (shellActivity?.unhandledMenu === handler) shellActivity.unhandledMenu = null }
    }
    // Read again whenever a page returns, so a shortcut assigned in Recordings takes effect at once.
    val captureShortcut = remember(pageName, section) { com.goldenageretro.launcher.capture.CaptureShortcut(appContext).read() }
    // One bounded Library session (baseline250 root): tabs dispose its live work, but keep its small saved filters.
    // Heard words use a separate memory-only Activity owner; pending readers/launches never enter this holder.
    val librarySession = rememberSaveableStateHolder()
    val page = Page.entries.firstOrNull { it.name == pageName } ?: Page.LIBRARY
    LaunchedEffect(openBbs) { if (openBbs > 0) pageName = Page.BBS.name }
    LaunchedEffect(homeReturn) { if (homeReturn > 0) { pageName = Page.LIBRARY.name; section = "" } }
    var previousPage by remember { mutableStateOf(page) }
    BackHandler(enabled = page != Page.LIBRARY) { pageName = Page.LIBRARY.name }
    // Registered later, so it wins: Back from a Settings section returns to Settings.
    BackHandler(enabled = page == Page.SETTINGS && section.isNotEmpty()) { section = "" }
    LaunchedEffect(page) {
        if (previousPage == Page.LIBRARY && page != Page.LIBRARY) onLibraryExit()
        previousPage = page
    }
    // Local navigation (baseline 248). What can be found is what this shell actually has: the library and review as
    // given, never an optimistic default; a new language or availability is a new projection, so nothing found in the
    // old one can open.
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val availability = LocalNavigationAvailability(libraryAvailable = !libraryPaused, reviewAvailable = review != null)
    val projection = remember(resources, configuration, availability) {
        (LocalProjection.build(resources, availability) as? LocalProjectionBuild.Ready)?.projection
    }
    val liveProjection by rememberUpdatedState(projection)
    // Where a navigation landed (page and section) and where it came from, in memory only; Back from exactly that
    // landing returns there (baseline 248 C1).
    var returnTo by remember { mutableStateOf<Pair<Pair<Page, String>, LocalReturn>?>(null) }
    // The tile Artwork's navigation highlights, the Manual topic a navigation asked for, and the origin's words and scope
    // handed back by a navigation Back: each belongs to its own landing and is dropped as soon as that page or section
    // is left.
    var highlight by remember { mutableStateOf<String?>(null) }
    var manualRequest by remember { mutableStateOf<ManualTopicRequest?>(null) }
    var handedBack by remember { mutableStateOf<LocalReturn?>(null) }
    var platformRequest by remember { mutableStateOf<PlatformLibraryRequest?>(null) }
    // An explicit tab/Back transition revokes a caller already awaiting platform revalidation.
    var navigationTurn by remember { mutableIntStateOf(0) }
    val liveLibraryAvailable by rememberUpdatedState(!libraryPaused)
    // A landing ends the typing that found it (INV-845).
    val navigationView = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(page, section) {
        if (returnTo?.first != (page to section)) returnTo = null
        if (page != Page.SETTINGS || section.isNotEmpty()) highlight = null
        if (page != Page.MANUAL) manualRequest = null
        if (page != Page.LIBRARY) platformRequest = null
        if (handedBack?.let { it.page == page.name && it.section == section } != true) handedBack = null
    }
    // One closed transition for a place found in [from], after checking it again now: the live projection must still be
    // [from] and the place still exposed (a page or setting 128's catalog resolves exactly) or shipped (a Manual topic).
    // A setting opens its already-shipped section exactly as pressing its tile does (baseline 248 C1), and nothing in it
    // changes, scans, clears or starts by itself; Artwork alone only highlights its tile, so its page, which checks the
    // account over the network as it opens, is never reached. False opens nothing.
    fun open(place: LocalPlace, from: LocalProjection, query: String?, heard: Boolean, scope: LocalSearchScope): Boolean {
        val current = liveProjection
        if (current == null || current !== from) return false
        // The tile a setting names (baseline 521): its section opens as pressing it does, or, for a tile whose press
        // leaves the app or reaches the network (Android Home, Artwork), it is only highlighted.
        val tile = (place as? LocalPlace.Setting)?.destination?.let(SettingsTileKey::of)
        val landing = when (place) {
            is LocalPlace.Page -> place.destination.takeIf { current.places.resolve(it.route) == it }?.let(::pageOf)
            is LocalPlace.Setting ->
                Page.SETTINGS.takeIf { current.places.resolve(place.destination.route) == place.destination && tile != null }
            is LocalPlace.Help -> Page.MANUAL.takeIf { current.topicTitle(place.topicId) != null }
        } ?: return false
        val landingSection = tile?.landingSection ?: ""
        val origin = LocalReturn(pageName, section, query, heard, scope)
        highlight = tile?.landingHighlight
        manualRequest = (place as? LocalPlace.Help)?.let { ManualTopicRequest(it.topicId) }
        handedBack = null
        returnTo = if (origin.page == landing.name && origin.section == landingSection) null
            else (landing to landingSection) to origin
        pageName = landing.name
        section = landingSection
        putKeyboardAway(navigationView)
        return true
    }
    val navigation = remember(projection, navigationTurn, pageName, section) {
        val issuedTurn = navigationTurn
        val issuedPage = pageName
        val issuedSection = section
        ShellNavigation(projection, current = { liveProjection }, open = ::open,
            openSettings = { pageName = Page.SETTINGS.name; section = "" }, openManual = { pageName = Page.MANUAL.name },
            openPlatform = { view, query, heard, scope, supplied ->
                if (!liveLibraryAvailable || issuedTurn != navigationTurn || issuedPage != pageName ||
                    issuedSection != section) false else {
                    val origin = LocalReturn(pageName, section, query, heard, scope,
                        supplied?.libraryView.takeIf { pageName == Page.LIBRARY.name },
                        supplied?.libraryPlatform.takeIf { pageName == Page.LIBRARY.name },
                        libraryViewPresent = pageName == Page.LIBRARY.name && supplied?.libraryViewPresent == true)
                    // Same-page platform navigation also returns the originating filter/search once on Back.
                    returnTo = (Page.LIBRARY to "") to origin
                    handedBack = null
                    highlight = null; manualRequest = null
                    platformRequest = PlatformLibraryRequest(view)
                    pageName = Page.LIBRARY.name; section = ""
                    true
                }
            })
    }
    // Registered after the page and Settings-section Backs, so on exactly the landing it wins: back to the origin page
    // and section, with its words, their provenance and scope handed back once; never a capture, hold or action.
    BackHandler(enabled = returnTo?.first == (page to section)) {
        // A callback from the prior composition cannot undo a tab already selected by the user.
        if (returnTo?.first?.let { it.first.name == pageName && it.second == section } != true) return@BackHandler
        val origin = returnTo?.second ?: return@BackHandler
        navigationTurn++
        returnTo = null
        handedBack = origin
        pageName = origin.page
        section = origin.section
    }
    val gap = theme.metric(MetricRole.GAP).dp
    val padding = theme.metric(MetricRole.PADDING).dp
    // Coming back from a game: Voice search reopens on the exact game by its stable identity (baseline 116).
    val voiceReturn = rememberVoiceReturn(voiceHooks,
        showingVoice = { pageName == Page.SETTINGS.name && section == "voice" },
        openVoice = { pageName = Page.SETTINGS.name; section = "voice" })
    // Look up details (baseline 118) opens the Settings tiles with the artwork tile first, never the scraper page:
    // that page checks the account over the network as it opens. Kept within Settings, forgotten once it is left.
    var artFirst by remember(pageName) { mutableStateOf(false) }
    val primary = remember { FocusRequester() }
    var steered by remember(page, section) { mutableStateOf(false) }
    val input = LocalInputModeManager.current
    val steer = rememberCoroutineScope()
    val companion = rememberCompanionSurface()
    val thorDeckBus = remember { ThorDeckBus() }
    val activeModal = when {
        thorDeckBus.broadcast != null -> ThorDeckModal.BROADCAST
        randomOpen -> ThorDeckModal.RANDOM
        collectionsOpen -> ThorDeckModal.COLLECTIONS
        discoverOpen -> ThorDeckModal.DISCOVER
        else -> ThorDeckModal.NONE
    }
    val liveSettingsCategory = settingsGroup ?: SettingsCategory882.LIBRARY.name
    SideEffect {
        thorDeckBus.activePage = page
        thorDeckBus.activeModal = activeModal
        thorDeckBus.settings = ThorSettingsDeckState(
            selectedCategory = liveSettingsCategory,
            activeSection = section,
            onSelectCategory = { cat ->
                settingsGroup = cat
                val nextSection = if (cat == SettingsCategory882.SHARE.name) "share" else ""
                section = nextSection
                pageName = Page.SETTINGS.name
                thorDeckBus.settings = thorDeckBus.settings?.copy(
                    selectedCategory = cat,
                    activeSection = nextSection,
                )
            },
            onBackToSettings = { section = "" },
            onOpenUpdates = if (UpdateFeed.available) {
                { section = "updates"; pageName = Page.SETTINGS.name }
            } else null,
        )
    }
    // Apps and Android settings open on this companion screen, games on the Library's own (INV-613).
    SideEffect { if (companion.resolved) CompanionLaunches.publish(companion.display?.displayId) }
    // Games and emulators opened from the Apps page start on this, the Library's own screen (INV-620).
    val shellView = androidx.compose.ui.platform.LocalView.current
    SideEffect { CompanionLaunches.publishLibrary(shellView.display?.displayId) }
    CompositionLocalProvider(LocalThorDeckBus provides thorDeckBus) {
        if (section != "arrange") CompanionRestingScreen(theme, companion)
    }
    StillOpenNotice.showing?.let { shown ->
        CompositionLocalProvider(LocalCompanionSurface provides companion) {
            EmulatorReturnNotice(theme, shown) {
                StillOpenNotice.showing = null
            }
        }
    }
    val globalVoice = rememberGlobalSettingsVoice(pageName + ":" + section)
    // Only these native theme contexts may retain an explicitly opened computer editor.
    val themeContext = themeContextForRoot(page, section, libraryPaused,
        listOf(quickOpen, randomOpen, androidOpen, collectionsOpen, discoverOpen, shortcutsOpen))
    val themeNavigation = rememberThemeContextRoot(themeContext) { target ->
        navigationTurn++
        returnTo = null; handedBack = null; platformRequest = null
        highlight = null; manualRequest = null
        pageName = target.page.name; section = target.section
    }
    CompositionLocalProvider(LocalPrimary provides primary, LocalShellNavigation provides navigation,
        LocalCompanionSurface provides companion, LocalGlobalVoiceCommand provides globalVoice.command,
        LocalThemeContextHost provides themeNavigation, LocalThorDeckBus provides thorDeckBus) {
    // Library, Apps and Voice already own capture. Other normal pages share that same hold/session contract.
    val pageOwnsCapture = when (page) {
        Page.LIBRARY, Page.APPS -> true
        Page.SETTINGS -> section == "voice"
        else -> false
    }
    val globalHold = if (!pageOwnsCapture) {
        key(pageName, section) {
            rememberTalkHold(enabled = globalVoice.allowed) { heard ->
                if (heard.isNotBlank() && !libraryPaused) {
                    navigationTurn++
                    returnTo = null; platformRequest = null; highlight = null; manualRequest = null
                    handedBack = LocalReturn(Page.LIBRARY.name, "", heard, heard = true,
                        scope = LocalSearchScope.ALL, libraryView = null, libraryViewPresent = true)
                    pageName = Page.LIBRARY.name; section = ""
                }
            }
        }
    } else null
    val hostActivity = androidx.activity.compose.LocalActivity.current as? MainActivity
    DisposableEffect(hostActivity) {
        val dismiss: () -> Unit = {
            quickOpen = false; randomOpen = false; androidOpen = false
            collectionsOpen = false; discoverOpen = false; shortcutsOpen = false
        }
        hostActivity?.onGlobalVoiceStart = dismiss
        onDispose { if (hostActivity?.onGlobalVoiceStart === dismiss) hostActivity.onGlobalVoiceStart = null }
    }
    // The theme's backdrop behind every page, dimmed by its background colour (baseline 55, the approved C27 look).
    ThemeViewSurface(theme,
        com.goldenageretro.launcher.appearance.ScreenScope.MAIN, "library", stringResource(R.string.library),
        Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND)),
        enabled = themeNavigation.recordsLibrary(themeContext), privacy = themeNavigation.libraryPrivacy) { _ ->
    val (updateForeground, updateResumed) = com.goldenageretro.launcher.update.rememberUpdateNoticeForeground()
    UpdateNoticeObserver(updateForeground)
    val updateNotice by UpdateNotices.state.collectAsState()
    // The person's own background picture for this screen comes first (IMP-08.02), then the theme's.
    if (!com.goldenageretro.launcher.appearance.appearanceBackdrop(theme, com.goldenageretro.launcher.appearance.ScreenScope.MAIN) &&
        theme.image(ImageRole.BACKDROP) == "arcade") {
        androidx.compose.foundation.Image(painterResource(R.drawable.backdrop_arcade), contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
        theme.overlay().let { (shade, strength) -> Box(Modifier.fillMaxSize().background(Color(shade).copy(alpha = strength))) }
    }
    if (quickOpen) QuickActionsPanel(theme, onAction = { action ->
        quickOpen = false
        when (action) {
            QuickAction.RandomGame -> randomOpen = true
            QuickAction.Library -> { pageName = Page.LIBRARY.name; section = "" }
            QuickAction.VoiceSearch -> { pageName = Page.SETTINGS.name; section = "voice" }
            QuickAction.Apps -> pageName = Page.APPS.name
            QuickAction.Manual -> pageName = Page.MANUAL.name
            QuickAction.Settings -> { pageName = Page.SETTINGS.name; section = "" }
            QuickAction.Recording -> if (com.goldenageretro.launcher.capture.Capture.busy) {
                com.goldenageretro.launcher.capture.Capture.stop(appContext)
            } else { pageName = Page.SETTINGS.name; section = "recordings" }
        }
    }, onClose = { quickOpen = false })
    if (randomOpen) RandomGamePanel(theme, onHelp = { topic ->
        randomOpen = false
        pageName = Page.MANUAL.name
        section = ""
        manualRequest = ManualTopicRequest(topic)
    }) { randomOpen = false }
    if (androidOpen) com.goldenageretro.launcher.apps.AndroidGamesPanel(theme) { androidOpen = false }
    if (collectionsOpen) CollectionsPanel(theme) { collectionsOpen = false }
    if (discoverOpen) com.goldenageretro.launcher.catalog.DiscoverPanel(theme) { discoverOpen = false }
    if (shortcutsOpen) com.goldenageretro.launcher.shortcuts.GameShortcutsPanel(theme) { shortcutsOpen = false }
    fun selectTab(target: Page) {
        navigationTurn++
        returnTo = null; handedBack = null; platformRequest = null
        highlight = null; manualRequest = null
        pageName = target.name; section = ""
    }
    val pageInset = if (page == Page.BBS) padding / 3 else padding
    ShellViewports(
        Modifier.fillMaxSize()
            // The mapped Menu/Start control opens Quick actions from any page (WF-10); Back closes only the menu.
            .onPreviewKeyEvent {
                val code = it.nativeKeyEvent.keyCode
                // The person's own recording shortcut (IMP-24.03, CAP-14): none until assigned, only while Goldenage is in front.
                if (code == captureShortcut) {
                    if (it.nativeKeyEvent.action == android.view.KeyEvent.ACTION_UP) {
                        if (com.goldenageretro.launcher.capture.Capture.busy) com.goldenageretro.launcher.capture.Capture.stop(appContext)
                        else { pageName = Page.SETTINGS.name; section = "recordings" }
                    }
                    return@onPreviewKeyEvent true
                }
                if (code != android.view.KeyEvent.KEYCODE_BUTTON_START && code != android.view.KeyEvent.KEYCODE_MENU) {
                    return@onPreviewKeyEvent false
                }
                if (it.nativeKeyEvent.action == android.view.KeyEvent.ACTION_UP && !quickOpen && !randomOpen) quickOpen = true
                true
            }
            .globalVoiceKeys(globalHold)
            // The first time focus comes into a shown page by keys or D-pad, it lands on the page's primary action when it
            // has one (concept R001). Only the first: Tab's wrap-around also enters here, and steering it again would trap
            // keyboard users away from the header (INV-19, INV-23). Touch mode never counts. Moves within the page are unchanged.
            // The redirect runs after the entering move has finished: during the move, a request is refused.
            .onFocusChanged {
                if (it.hasFocus && !steered && input.inputMode == InputMode.Keyboard) {
                    steered = true
                    // The control becomes focusable a few frames after the switch to keys; try each frame, for at most ten.
                    steer.launch {
                        repeat(10) {
                            withFrameNanos { }
                            if (runCatching { primary.requestFocus() }.getOrDefault(false)) return@launch
                        }
                    }
                }
            }
            .focusGroup()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(start = pageInset, end = pageInset, bottom = if (page == Page.MANUAL) 0.dp else pageInset,
                top = if (page == Page.MANUAL) 0.dp else padding / 2),
        gap = when (page) { Page.LIBRARY -> gap / 2; Page.BBS -> gap / 3; else -> gap },
        least = theme.metric(MetricRole.ACTION).dp, key = page,
        wholePageWhenTight = mainWholePageWhenTight(page, section),
        topPadding = if (page == Page.MANUAL) padding / 2 else 0.dp,
        bottomPadding = if (page == Page.MANUAL) padding else 0.dp, header = {
        // With the keyboard open on the BBS, the wordmark and tabs step aside so the line being typed and its choices keep
        // the room (INV-556): on the Odin the header took the height the keyboard left and hid the chat and dial fields.
        val keyboardOpen = rememberKeyboardShown()
        if (headerKept(page == Page.BBS, keyboardOpen)) {
        // The page buttons move together to a second line when the title and they do not fit (narrow screens, large
        // text): an action is never pushed off the screen (INV-44, INV-51). On the Odin they share one row, as approved.
        // A phone held upright shows the wordmark and tabs smaller, on one row, as the approved phone design does.
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = padding - pageInset)) {
        val narrow = maxWidth < NARROW
        // A phone held sideways (Galaxy S25: a 360 dp tall window) keeps the wordmark and tabs on one row with a smaller
        // wordmark; stacked, they took 40% of the height (Doug, 2026-11-25). The whole window is measured, bars included:
        // Android 11-14 leave the navigation bar out of screenHeightDp (Thor 396, RG556 382), while their windows are
        // 455+ dp tall, so the handhelds keep the full wordmark.
        val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val short = !narrow && windowHeight < SHORT_WINDOW
        val brandUnit = rememberHeaderUnit(BRAND_UNIT)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (narrow) gap / 2 else gap),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            Box(Modifier.align(Alignment.CenterVertically).onSizeChanged { brandUnit(it.height) }) {
                BrandTitle(stringResource(R.string.brand_wordmark), theme, scale = if (narrow) NARROW_BRAND else if (short) SHORT_BRAND else 1f)
            }
            Spacer(Modifier.weight(1f))
            // C27's text tabs: every page is always one press away, the current one marked (baseline 55, INV-23).
            // They wrap onto further lines rather than being cut short when large text needs it (baseline 172, INV-44).
            FlowRow(horizontalArrangement = Arrangement.spacedBy(if (narrow) gap / 2 else gap),
                verticalArrangement = Arrangement.spacedBy(gap), itemVerticalAlignment = Alignment.CenterVertically) {
                // The BBS, left of Library as approved (baseline 77).

                // The record dot, left of the BBS (Doug, October 14, 2026; INV-559): recording is one press away.
                RecordDot(theme) { pageName = Page.SETTINGS.name; section = "recordings" }
                HeaderTab(stringResource(R.string.bbs_tab), theme, Page.BBS, page, narrow, com.goldenageretro.theme.ThemeLabel.TAB_BBS) { pageName = Page.BBS.name }
                HeaderTab(stringResource(R.string.library), theme, Page.LIBRARY, page, narrow,
                    ThemeLabel.TAB_LIBRARY) { selectTab(Page.LIBRARY) }
                HeaderTab(stringResource(R.string.apps), theme, Page.APPS, page, narrow,
                    ThemeLabel.TAB_APPS) { selectTab(Page.APPS) }
                HeaderTab(stringResource(R.string.manual), theme, Page.MANUAL, page, narrow,
                    ThemeLabel.TAB_MANUAL) { selectTab(Page.MANUAL) }
                UpdateNoticeHeader(theme, updateForeground, updateResumed, updateNotice,
                    onUpdate = { release ->
                        selectTab(Page.SETTINGS); section = "updates"
                        UpdateController.fromNotice(appContext, release)
                    }, onDismiss = { release, never ->
                        UpdateNotices.dismiss(appContext, release.version.code, never)
                    }) {
                    HeaderTab(stringResource(R.string.settings), theme, Page.SETTINGS, page, narrow,
                        ThemeLabel.TAB_SETTINGS) { selectTab(Page.SETTINGS) }
                }
            }
        }
        }
        }
        GlobalVoiceFeedback(theme, globalHold, globalVoice.message)
        },
        page = {
        Box(Modifier.fillMaxSize()) {
            when (page) {
                Page.BBS -> OpenPrivateBoard(theme)
                Page.LIBRARY -> if (libraryPaused) PausedLibrary(theme) else librarySession.SaveableStateProvider(Page.LIBRARY.name) {
                    LibraryBrowser(theme, onRandomGame = { randomOpen = true }, onAndroidGames = { androidOpen = true }, onCollections = { collectionsOpen = true }, onDiscover = { discoverOpen = true }, onShortcuts = { shortcutsOpen = true }, restore = handedBack?.takeIf { it.page == Page.LIBRARY.name },
                        landing = platformRequest, onLandingTaken = { taken -> if (platformRequest === taken) platformRequest = null },
                        talkHooks = voiceHooks?.talk,
                        // The destination has applied this exact origin; no frame timeout or stale replay.
                        onRestoreTaken = { taken -> if (handedBack === taken) handedBack = null }) {
                        section = "folders"; pageName = Page.SETTINGS.name
                    }
                }
                // The Apps page (baseline 54, approved design; INV-191): every app, so Goldenage as Home is never a dead end.
                Page.APPS -> com.goldenageretro.launcher.apps.AppsPage(theme)
                // Concept R001: Voice search is its own two-panel page, which scrolls inside its panels only.
                Page.SETTINGS -> when (section) {
                    // A navigation landing highlights its tile and reads no account state (baseline 248).
                    "" -> SettingsTiles(theme, openHomeSettings, review, artworkFirst = artFirst, highlight = highlight,
                        accountLookup = highlight == null, returnTile = settingsTile, onOpened = { settingsTile = it },
                        group = settingsGroup, onGroup = { settingsGroup = it }) { section = it }
                    // Two panels that fit the page, like Voice search; never the scrolling settings panel.
                    "scraper" -> com.goldenageretro.launcher.scrape.ScraperPage(theme, standalone = true)
                    "cover-style" -> CoverStylePage(theme)
                    // Check for updates (baseline 495): reachable only from its tile, in a build with a release source.
                    "updates" -> com.goldenageretro.launcher.update.UpdatePage(theme)
                    "history" -> PlayHistoryPage(theme)
                    "graphics" -> com.goldenageretro.launcher.graphics.GraphicsPage(theme)
                    "panels" -> PanelsPage(theme)
                    "retroachievements" -> com.goldenageretro.launcher.keys.RetroAchievementsPage(theme)
                    "steam" -> com.goldenageretro.launcher.keys.SteamPage(theme)
                    "storage" -> com.goldenageretro.launcher.storage.StoragePage(theme)
                    "bios" -> com.goldenageretro.launcher.bios.BiosPage(theme)
                    "share" -> com.goldenageretro.launcher.share.SharePage(theme)
                    "custom-source" -> com.goldenageretro.launcher.custom.CustomProviderPage(theme)
                    "appearance" -> com.goldenageretro.launcher.appearance.AppearancePage(theme)
                    "backup" -> com.goldenageretro.launcher.backup.BackupPage(theme)
                    "recordings" -> com.goldenageretro.launcher.capture.RecordingsPage(theme)
                    "transfer" -> com.goldenageretro.launcher.transfer.TransferScreen(theme)
                    "voice" -> if (libraryPaused) PausedLibrary(theme) else VoiceScreen(theme, returned = voiceReturn,
                        permittedCheck = voiceHooks?.talk?.permitted, recognizerCheck = voiceHooks?.talk?.recognizer,
                        inputCheck = voiceHooks?.talk?.input, effects = voiceHooks?.talk?.effects,
                        onController = voiceHooks?.talk?.onController,
                        library = voiceHooks?.library, onChosen = voiceHooks?.onChosen,
                        // A navigation Back hands its origin's heard words and scope back once, in memory, with no
                        // recognizer session, so they never act by themselves.
                        restoreQuery = voiceHooks?.restoreQuery
                            ?: handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" }?.query,
                        restoreScope = handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" }?.scope,
                        restoreRequest = handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" },
                        onRestoreTaken = { taken -> if (handedBack === taken) handedBack = null },
                        onLookUpDetails = { artFirst = true; section = "" })
                    "folders" -> if (libraryPaused) PausedLibrary(theme) else LibraryScreen(theme, folders, scans,
                        openLibrary = { selectTab(Page.LIBRARY) }) { section = "review" }
                    "advanced" -> SettingsPanel(theme, openHomeSettings, review, scans, section,
                        reviewRead880 = reviewRead880, onLibrary880 = { selectTab(Page.LIBRARY) }) { section = it }
                    else -> Column(Modifier.verticalScroll(rememberScrollState())) {
                        SettingsPanel(theme, openHomeSettings, review, scans, section,
                            reviewRead880 = reviewRead880, onLibrary880 = { selectTab(Page.LIBRARY) }) { section = it }
                    }
                }
                Page.MANUAL -> {
                    // The Manual keeps one reading owner; Settings has a separate finite viewport (baseline 801).
                    val reading = rememberManualReading()
                    ManualWorkspace(theme, openHomeSettings, reading, manualRequest,
                        onRequestTaken = { taken -> if (manualRequest === taken) manualRequest = null },
                        resources = manualResources, onResources = { manualResources = it },
                        onClose = { pageName = Page.LIBRARY.name }) {
                        section = it; pageName = Page.SETTINGS.name
                    }
                }
            }
            // An incoming BBS call, answered from whatever page is open (INV-316).
            ShowIncomingBoard(theme)
        }
        })
    // CRT scanlines over every page when the look asks for them (IMP-32.07, INV-692); nothing is drawn by default.
    com.goldenageretro.launcher.appearance.Scanlines(theme)
    BackHandler(enabled = thorDeckBus.cinemaMedia != null) { thorDeckBus.cinemaMedia?.onClose() }
    ThorUpperCinemaOverlay(theme, thorDeckBus)
    }
    }
}

/** The wordmark's role among the header's measured items (baseline 179C1); a tab's role is its page. */
private const val BRAND_UNIT = "brand"

/** The phone design's header: the wordmark at 0.4 of its size and the tabs at 14 sp (the default theme's body is 18 sp), so
 * both share one row at 360 dp; at larger text they still wrap rather than clip (INV-44). */
private const val NARROW_BRAND = 0.4f
private const val NARROW_TAB = 14f / 18f

/** A short landscape window (a phone held sideways): the wordmark at 0.55 of its size so it shares the tabs' row. */
private const val SHORT_BRAND = 0.55f
private val SHORT_WINDOW = 420.dp

/** One of C27's header tabs: the page's name, underlined in the focus colour when it is the page shown. */
/**
 * The record dot (baselines 656 and 658, INV-559). Doug: "the record button can be a red dot to the left of the BBS text in
 * the header it is a quick action that you do not need to dig through menus to get to", and "Record or Stream would be
 * cool on one button press". A press offers Record and Go live; either opens Android's own consent and uses the person's
 * Recordings choices. Go live with no service chosen opens Recordings to add one. While recording or streaming the dot is
 * a red square that stops. Android's consent is never skipped: the dot only opens it.
 */
@Composable
private fun RecordDot(theme: Theme, openRecordings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by com.goldenageretro.launcher.capture.Capture.now.collectAsState()
    val press = com.goldenageretro.launcher.capture.dotPress(state is com.goldenageretro.launcher.capture.CaptureState.Starting ||
        state is com.goldenageretro.launcher.capture.CaptureState.Recording)
    val stopping = press == com.goldenageretro.launcher.capture.DotPress.STOP
    val label = stringResource(if (stopping) R.string.capture_stop else R.string.capture_dot)
    var focused by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val mark = theme.metric(MetricRole.COMPACT).dp * 0.45f
    fun consent(live: Boolean) = context.startActivity(Intent(context, com.goldenageretro.launcher.capture.CaptureConsentActivity::class.java)
        .putExtra(com.goldenageretro.launcher.capture.CaptureConsentActivity.EXTRA_LIVE, live).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    Box(Modifier.onFocusChanged { focused = it.isFocused }
        .semantics { contentDescription = label }
        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
            if (stopping) com.goldenageretro.launcher.capture.Capture.stop(context) else choosing = true
        }
        .defaultMinSize(minWidth = theme.metric(MetricRole.COMPACT).dp, minHeight = theme.metric(MetricRole.COMPACT).dp)
        .border(theme.metric(MetricRole.OUTLINE).dp, if (focused) theme.ink(ColorRole.FOCUS) else androidx.compose.ui.graphics.Color.Transparent,
            androidx.compose.foundation.shape.CircleShape),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(mark).background(theme.ink(ColorRole.RECORD),
            if (stopping) androidx.compose.foundation.shape.RoundedCornerShape(mark / 6) else androidx.compose.foundation.shape.CircleShape))
        // The menu opens just below the dot, attached to it: it never joins the header row, so the tabs never move.
        val deckBus = LocalThorDeckBus.current
        fun startLive() {
            scope.launch {
                val ready = withContext(Dispatchers.IO) {
                    StreamDestinations(context).read().any { it.selected && it.usable }
                }
                when (liveChoice(ready)) {
                    LiveChoice.START -> consent(live = true)
                    LiveChoice.SET_UP -> openRecordings()
                }
            }
        }
        DisposableEffect(choosing, stopping, deckBus) {
            if (choosing && deckBus != null) {
                deckBus.broadcast = ThorBroadcastDeckState(
                    recording = stopping,
                    onRecord = { choosing = false; consent(live = false) },
                    onGoLive = { choosing = false; startLive() },
                    onStop = { choosing = false; Capture.stop(context) },
                    onOpenRecordings = { choosing = false; openRecordings() },
                    onClose = { choosing = false },
                )
            } else {
                deckBus?.broadcast = null
            }
            onDispose { if (deckBus?.broadcast != null) deckBus.broadcast = null }
        }
        val below = with(androidx.compose.ui.platform.LocalDensity.current) {
            (theme.metric(MetricRole.COMPACT).dp + 8.dp).roundToPx()
        }
        if (choosing && !stopping) {
            val first = remember { androidx.compose.ui.focus.FocusRequester() }
            val popupShape = RoundedCornerShape(theme.tight())
            androidx.compose.ui.window.Popup(alignment = Alignment.TopStart,
                offset = androidx.compose.ui.unit.IntOffset(0, below),
                onDismissRequest = { choosing = false },
                properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
                Column(Modifier.background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.98f), popupShape)
                    .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS), popupShape)
                    .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Copy("Broadcast & Capture", theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 700, maxLines = 1)
                    Row(horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                        Box(Modifier.focusRequester(first)) {
                            Action(stringResource(R.string.capture_record), theme, compact = true, primary = true) {
                                choosing = false; consent(live = false)
                            }
                        }
                        Action(stringResource(R.string.capture_go_live_short), theme, compact = true) {
                            choosing = false
                            startLive()
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        }
    }
}

@Composable
internal fun HeaderTab(label: String, theme: Theme, role: Page, page: Page, narrow: Boolean,
    themeLabel: ThemeLabel, onClick: () -> Unit) {
    val current = role == page
    var focused by remember { mutableStateOf(false) }
    // The tab element and the person's own words for it (baseline 1052); the original name stays the accessible one, so
    // screen readers, voice commands and search are unchanged (INV-636).
    val style = theme.element(ThemeElement.TAB)
    val shown = theme.label(themeLabel) ?: label
    val ink = if (current || focused) theme.color(ColorRole.FOCUS) else style.content ?: theme.color(ColorRole.TEXT)
    // Its whole target's measured height feeds the shell's header floor under its page, never its label, for as
    // long as it is shown (baseline 179C1).
    val unit = rememberHeaderUnit(role)
    Column(Modifier.onSizeChanged { unit(it.height) }.onFocusChanged { focused = it.isFocused }
        .semantics { selected = current; if (shown != label) contentDescription = label }
        .clickable(role = androidx.compose.ui.semantics.Role.Tab, onClick = onClick)
        .defaultMinSize(minHeight = style.height?.dp ?: theme.metric(MetricRole.COMPACT).dp)
        .then(if (style.fill != null) Modifier.background(Color(style.fill!!), elementShape(theme, style.round)) else Modifier)
        .padding(horizontal = theme.tight() / 3), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Copy(shown, theme, ink = ink, weight = if (current) 600 else null, maxLines = 1, scale = if (narrow) NARROW_TAB else 1f)
        Box(Modifier.padding(top = 2.dp).height(3.dp).width(if (current || focused) 32.dp else 0.dp).background(theme.ink(ColorRole.FOCUS)))
    }
}

@Composable
private fun ManualWorkspace(theme: Theme, openHomeSettings: () -> Boolean, reading: ManualReading,
    request: ManualTopicRequest?, onRequestTaken: (ManualTopicRequest) -> Unit, onClose: () -> Unit = {},
    resources: Boolean = false, onResources: (Boolean) -> Unit = {},
    openSection: (String) -> Unit) {
    var workspaceBarHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val chrome = with(density) { workspaceBarHeight.toDp() } +
        theme.metric(MetricRole.GAP).dp + theme.metric(MetricRole.PADDING).dp * 2
    ManualPageFloor(theme, chrome) {
    // IMP-13.02/13.03: the workspace's own state, its two independent histories and Follow settings (kept).
    val context = LocalContext.current
    val follow = remember { ManualFollow(context) }
    val followOn = remember { follow.peek() }
    val followSelection = remember(context.applicationContext) { ManualFollowSelection.open(context) }
    val followView by followSelection.state.collectAsState()
    val state = rememberSaveable(saver = ManualWorkspaceState.saver(followOn)) { ManualWorkspaceState(followOn) }
    ManualRequestedInstructions(request, state.followRequest, onResources)
    BackHandler(enabled = state.active == WorkspacePane.SETTINGS && state.settingsRoute.isNotEmpty()) { state.back() }
    val selectBook: (Boolean) -> Unit = { selected ->
        state.active = WorkspacePane.MANUAL
        onResources(selected)
    }
    val dualScreen = LocalCompanionSurface.current?.display != null
    val deckBus = LocalThorDeckBus.current
    var dualSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var deckChapterRequest by remember { mutableStateOf<ManualTopicRequest?>(null) }
    var openTopicTitle by remember { mutableStateOf<String?>(null) }
    var resourceCategories by remember { mutableStateOf<List<ManualDeckEntry>>(emptyList()) }
    var activeResourceCategory by remember { mutableStateOf<String?>(null) }
    var resourceBreadcrumb by remember { mutableStateOf<String?>(null) }
    var resourceCategoryNonce by remember { mutableIntStateOf(0) }
    var deckCategoryRequest by remember { mutableStateOf<HelpResourceCategoryRequest?>(null) }
    if (dualScreen) {
        LaunchedEffect(state.active) {
            if (state.active == WorkspacePane.SETTINGS) dualSettingsOpen = true
        }
    }
    val linkedSection = if (!resources) ManualSettingLinks.section(state.openTopic) else null
    val linkedSettingLabel = linkedSection?.let { stringResource(ManualSettingLinks.label(it)) }
    val toggleDualSettings: () -> Unit = {
        val next = !dualSettingsOpen
        dualSettingsOpen = next
        state.active = if (next) WorkspacePane.SETTINGS else WorkspacePane.MANUAL
    }
    val openLinkedSetting: (() -> Unit)? = linkedSection?.let { target ->
        {
            dualSettingsOpen = true
            state.goTo(target)
        }
    }
    // Build snapshot in composition so Compose tracks followView, resourceCategories, and activeResourceCategory.
    val manualDeckState = ThorManualDeckState(
        showingResources = resources,
        followSettings = followView.desired,
        followLoaded = followView.loaded,
        settingsPaneOpen = dualSettingsOpen,
        activeTopicId = state.openTopic,
        activeResourceCategory = activeResourceCategory,
        linkedSettingLabel = linkedSettingLabel,
        chapters = MANUAL_CURATED_CHAPTERS,
        resourceCategories = resourceCategories,
        onSelectBook = selectBook,
        onToggleFollow = {
            followSelection.toggle(followView.id, follow::save)?.let(state::followChanged)
        },
        onToggleSettingsPane = toggleDualSettings,
        onGoToLinkedSetting = openLinkedSetting,
        onJumpChapter = { id ->
            onResources(false)
            state.active = WorkspacePane.MANUAL
            deckChapterRequest = ManualTopicRequest(id)
        },
        onSelectResourceCategory = { catId ->
            onResources(true)
            state.active = WorkspacePane.MANUAL
            val nextNonce = resourceCategoryNonce + 1
            resourceCategoryNonce = nextNonce
            deckCategoryRequest = HelpResourceCategoryRequest(nextNonce, catId)
        },
        onClose = onClose,
    )
    SideEffect { deckBus?.manual = manualDeckState }
    DisposableEffect(deckBus) { onDispose { deckBus?.manual = null } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val inlineBookActions = inlinesManualBookActions(theme, maxWidth, maxHeight, density.fontScale)
    ManualViewport945(theme, "workspace", state.active, Modifier.fillMaxSize().onPreviewKeyEvent { event ->
        // The bumpers move between the panes, here only (MANUAL.md: previous pane left, next pane right).
        if (event.nativeKeyEvent.action != KeyEvent.ACTION_UP) return@onPreviewKeyEvent false
        when (event.nativeKeyEvent.keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1 -> { state.active = WorkspacePane.MANUAL; true }
            KeyEvent.KEYCODE_BUTTON_R1 -> {
                if (dualScreen) dualSettingsOpen = true
                state.active = WorkspacePane.SETTINGS
                true
            }
            else -> false
        }
    }, header = {
        Box(Modifier.onSizeChanged { workspaceBarHeight = it.height }) {
            ManualWorkspaceBar(theme, state, followSaved = follow::save,
                showTopicActions = !resources, bookActions = {
                    if (inlineBookActions) ManualBookActions(theme, resources, selectBook)
                }, onClose = onClose, dualScreen = dualScreen, glassStrip = !dualScreen)
        }
    }) {
        // Baseline 180C3: the Manual's floor provider, above the switch and both panels (ManualWorkspacePanels).
        Box(Modifier.fillMaxSize()) {
            ManualWorkspacePanels(theme, manual = { onInputActive ->
                ManualGlassCard(theme, Modifier.fillMaxSize()) {
                    if (dualScreen) {
                        val badgeLabel = if (resources) "RESOURCES" else "GUIDE"
                        val breadcrumb = if (resources) {
                            resourceBreadcrumb ?: stringResource(R.string.help_resources)
                        } else {
                            openTopicTitle ?: stringResource(R.string.help_instructions)
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ManualGlassBadge(theme, badgeLabel, accent = resources)
                            Box(Modifier.weight(1f)) {
                                Copy(breadcrumb, theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1)
                            }
                            if (linkedSettingLabel != null && openLinkedSetting != null) {
                                ManualGlassChip(theme, "⚙ Open $linkedSettingLabel", accent = true) {
                                    openLinkedSetting()
                                }
                            }
                            if (!resources && state.fromGoTo && state.active == WorkspacePane.SETTINGS) {
                                ManualGlassChip(theme, "◀ Return") { state.returnToInstructions() }
                            }
                            ManualGlassChip(theme,
                                if (dualSettingsOpen) "⇄ Hide Settings" else "⇄ Split Settings",
                                selected = dualSettingsOpen) { toggleDualSettings() }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp)
                            .background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)))
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        ManualBookSection(theme, resources, onResources, state.active == WorkspacePane.MANUAL,
                            onActive = { state.active = WorkspacePane.MANUAL }, onInputActive = onInputActive,
                            showHeader = !dualScreen && !inlineBookActions, embedded = true,
                            categoryRequest = deckCategoryRequest,
                            onCategoriesLoaded = { loaded -> resourceCategories = loaded },
                            onActiveCategoryChanged = { catId, title ->
                                activeResourceCategory = catId
                                resourceBreadcrumb = title
                            }) {
                            val horizPad = if (dualScreen) 24.dp else 18.dp
                            Column(Modifier.fillMaxSize().manualReading(reading)
                                .padding(horizontal = horizPad, vertical = 14.dp)) {
                                ManualPanel(theme, reading, deckChapterRequest ?: request ?: state.followRequest,
                                    { taken ->
                                        if (deckChapterRequest === taken) deckChapterRequest = null
                                        else if (state.followRequest === taken) state.followRequest = null
                                        else onRequestTaken(taken)
                                    }, embedded = true, onOpenTopicTitle = { openTopicTitle = it }) {
                                    state.openTopic = it
                                }
                            }
                        }
                    }
                }
            }, settings = {
                val section = state.section
                ManualSettingsViewport(theme, section, { state.back() }, glassFrame = true) {
                    if (section.isEmpty()) ManualWorkspaceSettingsPanel(theme, openHomeSettings, onSection = { chosen ->
                        if (chosen in ManualSettingLinks.IN_PLACE) state.opened(chosen) else openSection(chosen)
                    }) else ManualContextHelpHost(theme, state) { WorkspaceSection(theme, section, openHomeSettings) }
                }
            }, active = state.active, onActive = { state.active = it },
                dualScreen = dualScreen, showSettingsPane = !dualScreen || dualSettingsOpen)
        }
    }
    }
    }
}

/** One Settings section shown in place in the workspace's Settings pane (IMP-13.02). */
@Composable
private fun WorkspaceSection(theme: Theme, section: String, openHomeSettings: () -> Boolean) {
    when (section) {
        "scraper" -> com.goldenageretro.launcher.scrape.ScraperPage(theme)
        "cover-style" -> CoverStylePage(theme)
        "history" -> PlayHistoryPage(theme)
        "graphics" -> com.goldenageretro.launcher.graphics.GraphicsPage(theme)
        "panels" -> PanelsPage(theme)
        "retroachievements" -> com.goldenageretro.launcher.keys.RetroAchievementsPage(theme)
        "steam" -> com.goldenageretro.launcher.keys.SteamPage(theme)
        "storage" -> com.goldenageretro.launcher.storage.StoragePage(theme)
        "bios" -> com.goldenageretro.launcher.bios.BiosPage(theme)
        "share" -> com.goldenageretro.launcher.share.SharePage(theme)
        else -> SettingsPanel(theme, openHomeSettings, section = section)
    }
}

/** The Manual pane, with a topic local navigation asked for, if any (baseline 248). */
@Composable
private fun ManualPanel(theme: Theme, reading: ManualReading, request: ManualTopicRequest?,
    onRequestTaken: (ManualTopicRequest) -> Unit, embedded: Boolean = false,
    onOpenTopicTitle: (String?) -> Unit = {}, onOpenTopic: (String?) -> Unit = {}) =
    ManualSearchPane(theme, reading, request, onRequestTaken, embedded, onOpenTopicTitle, onOpenTopic)

/** Glass Settings companion panel inside the Manual workspace (preserves INV-437 & ManualWideSettingsTest labels). */
@Composable
private fun ManualWorkspaceSettingsPanel(theme: Theme, openHomeSettings: () -> Boolean,
    onSection: (String) -> Unit) {
    var unavailable by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Copy(stringResource(R.string.settings), theme, MetricRole.TITLE)
        Copy(stringResource(R.string.settings_message), theme, MetricRole.CAPTION, ColorRole.MUTED)
        ManualGlassSettingsTile(theme, "⌂", stringResource(R.string.system_home)) {
            unavailable = !openHomeSettings()
        }
        if (unavailable) Copy(stringResource(R.string.home_unavailable), theme, color = ColorRole.ACCENT)
        ManualGlassSettingsTile(theme, "⊞", stringResource(R.string.arrange_title)) { onSection("arrange") }
        ManualGlassSettingsTile(theme, "🎙", stringResource(R.string.voice_title)) { onSection("voice") }
        ManualGlassSettingsTile(theme, "⚙", stringResource(R.string.advanced)) { onSection("advanced") }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun SettingsPanel(theme: Theme, openHomeSettings: () -> Boolean, review: NeedsReviewService? = null,
    scans: LibraryScanController? = null, section: String = "",
    reviewRead880: (suspend () -> NeedsReviewService.Load)? = null,
    onLibrary880: (() -> Unit)? = null, onSection: (String) -> Unit = {}) = Panel(theme) {
    var unavailable by rememberSaveable { mutableStateOf(false) }
    if (section.isNotEmpty()) {
        if (section == "arrange") ScreenSetupPanel(theme)
        else if (section == "advanced") {
            val context = LocalContext.current
            val clear = remember { LibraryClear.open(context).choices() }
            // A scan left unfinished by an ended process is adopted first (recover() only reads), so the person's clear
            // stops it as it would a running one; otherwise "A scan is still finishing" never ends (October 14).
            ClearDatabasePanel(theme, clear) {
                scans?.let { if (!ScanSession.running.value) it.recover(); it.stop() }
            }
        }
        else if (review != null) NeedsReviewPanel(theme, review, scans, ignoredOnly = section == "ignored",
            readReview = reviewRead880 ?: { review.load(groupIgnored = section == "ignored") }, onLibrary880 = onLibrary880)
        return@Panel
    }
    Copy(stringResource(R.string.settings), theme, MetricRole.TITLE)
    Copy(stringResource(R.string.settings_message), theme)
    Action(stringResource(R.string.system_home), theme) { unavailable = !openHomeSettings() }
    if (unavailable) Copy(stringResource(R.string.home_unavailable), theme, color = ColorRole.ACCENT)
    Action(stringResource(R.string.arrange_title), theme) { onSection("arrange") }
    Action(stringResource(R.string.voice_title), theme) { onSection("voice") }
    Action(stringResource(R.string.advanced), theme) { onSection("advanced") }
    if (review != null) {
        Action(stringResource(R.string.review_title), theme) { onSection("review") }
        Action(stringResource(R.string.ignored_open), theme) { onSection("ignored") }
    }
}

/**
 * A panel, styled as the theme's panel element (baseline 1052): its fill, opacity, roundness and text colour, each the
 * person's own, their "Match all" value or the theme's.
 */
@Composable
internal fun Panel(theme: Theme, content: @Composable ColumnScope.() -> Unit) {
    val style = theme.element(ThemeElement.PANEL)
    val fill = Color(style.fill ?: theme.color(ColorRole.SURFACE)).copy(alpha = style.opacity ?: 1f)
    CompositionLocalProvider(LocalElementText provides style.content.takeIf { it != theme.color(ColorRole.TEXT) }) {
        Column(
            Modifier.fillMaxWidth().background(fill, elementShape(theme, style.round)).padding(theme.metric(MetricRole.PADDING).dp),
            verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp), content = content
        )
    }
}

/** Which element a panel-like surface is drawn as: a dialog inside [CompanionDialog], else a panel (baseline 1052). */
internal val LocalSurfaceElement = androidx.compose.runtime.staticCompositionLocalOf { ThemeElement.PANEL }

/**
 * A panel-like surface in its element's fill, opacity and roundness (baseline 1052). The theme's own text colours are
 * drawn on it, so its fill is kept readable under them, changed as little as that needs.
 */
@Composable
internal fun Modifier.themedSurface(theme: Theme): Modifier {
    val style = theme.element(LocalSurfaceElement.current)
    val fill = theme.surfaceFill(style.fill ?: theme.color(ColorRole.SURFACE))
    return background(Color(fill).copy(alpha = style.opacity ?: 1f), elementShape(theme, style.round))
}

/** The text colour an element gives its plain text (TEXT), or null for the theme's (baseline 1052). */
internal val LocalElementText = androidx.compose.runtime.staticCompositionLocalOf<Long?> { null }

/**
 * A rounded shape (baseline 1052). Roundness 50 makes a button-sized element a pill; on a larger surface the corner stops
 * at half a button's height, so a panel or dialog stays a rounded rectangle and never clips its content into an oval.
 * The theme's corner size is the same scale's value, so an unset element draws as before.
 */
internal fun elementShape(theme: Theme, round: Float?): androidx.compose.ui.graphics.Shape {
    round ?: return RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val fraction = round.coerceIn(0f, 50f) / 50f
    val cap = theme.metric(MetricRole.ACTION) / 2f
    return RoundedCornerShape(ElementCorner(fraction, cap))
}

/** A corner [fraction] of the way to the smaller of half the shorter side and [capDp]. */
internal class ElementCorner(private val fraction: Float, private val capDp: Float) : androidx.compose.foundation.shape.CornerSize {
    override fun toPx(shapeSize: androidx.compose.ui.geometry.Size, density: androidx.compose.ui.unit.Density): Float =
        fraction * minOf(shapeSize.minDimension / 2f, with(density) { capDp.dp.toPx() })
}

/**
 * A button. [primary] fills it with the accent colour (the one main action of a panel). [compact] draws it at the theme's
 * compact height, as in concept R001, while its touch and focus target stays at least the action height (INV-51;
 * IMPLEMENTATION-BASELINE-50). [description] names an icon-only button for screen readers. [modifier] attaches
 * caller-owned focus to this action's actual touch/focus target (baseline257), preserving the default styling.
 */
@Composable
internal fun Action(label: String, theme: Theme, modifier: Modifier = Modifier, primary: Boolean = false,
    compact: Boolean = false, description: String? = null, element: ThemeElement? = null,
    action: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // Styled as its element (baseline 1052): a named one such as the Play button, else a primary or plain button.
    val style = theme.element(element ?: if (primary) ThemeElement.PRIMARY_BUTTON else ThemeElement.BUTTON)
    val shape = elementShape(theme, style.round)
    val focus = theme.ink(ColorRole.FOCUS)
    val edge = if (focused) focus else Color(style.border ?: theme.color(ColorRole.ACCENT))
    val fill = style.fill?.let { if (focused) focus else Color(it) }
    val drawn = style.height?.dp
    val touch = maxOf(theme.metric(MetricRole.ACTION).dp, drawn ?: 0.dp)
    Box(
        modifier.defaultMinSize(minWidth = touch, minHeight = touch)
            .then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            // The drawn focus ring is the focus indication; the default one would shade the whole, larger touch area.
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = action)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.defaultMinSize(minWidth = style.width?.dp ?: if (compact) theme.metric(MetricRole.COMPACT).dp else touch,
                minHeight = drawn ?: if (compact) theme.metric(MetricRole.COMPACT).dp else touch)
                .then(if (fill != null) Modifier.background(fill, shape) else Modifier)
                .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
                .padding(horizontal = (theme.metric(MetricRole.GAP) * if (compact) 0.875f else 1.25f).dp),
            contentAlignment = Alignment.Center,
        ) {
            // A filled button's text is its element's text colour (the background colour on a focused fill, as before).
            val text = when {
                fill != null && focused -> theme.color(ColorRole.BACKGROUND)
                fill != null -> style.content ?: theme.color(ColorRole.BACKGROUND)
                focused -> theme.color(ColorRole.FOCUS)
                else -> style.content ?: theme.color(ColorRole.TEXT)
            }
            Copy(label, theme, size = if (compact) MetricRole.CAPTION else MetricRole.BODY, ink = text,
                weight = if (fill != null) 600 else null, scale = if (compact) COMPACT_TEXT else 1f)
        }
    }
}

/** The plain button, for callers that pass their action positionally. */
@Composable
internal fun Action(label: String, theme: Theme, action: () -> Unit) = Action(label, theme, primary = false, action = action)

/** A compact button's label, between the caption and body sizes as in concept R001 (16 sp at the default theme). */
internal const val COMPACT_TEXT = 16f / 15f

/**
 * Themed text. Body and caption sizes use the body typeface, larger sizes the title typeface; [weight] overrides the
 * weight (semibold titles and names in concept R001).
 */
@Composable
internal fun Copy(text: String, theme: Theme, size: MetricRole = MetricRole.BODY, color: ColorRole = ColorRole.TEXT, brand: Boolean = false,
    weight: Int? = null, scale: Float = 1f, maxLines: Int = Int.MAX_VALUE, centred: Boolean = false, ink: Long? = null) {
    // Plain text inside a themed element takes that element's text colour (baseline 1052).
    val shownInk = ink ?: LocalElementText.current.takeIf { color == ColorRole.TEXT } ?: theme.color(color)
    val type = theme.typography(if (brand) TypeRole.BRAND else if (size == MetricRole.BODY || size == MetricRole.CAPTION) TypeRole.BODY else TypeRole.TITLE)
    val shown = weight?.let { type.copy(weight = it) } ?: type
    BasicText(text, style = TextStyle(
        color = Color(shownInk), fontSize = (theme.metric(size) * scale).sp,
        fontFamily = fontFamily(shown),
        fontWeight = FontWeight(shown.weight),
        textAlign = if (centred) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Unspecified,
    ), maxLines = maxLines, overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis)
}

internal fun Theme.ink(role: ColorRole) = Color(color(role))

private val VOLUME_KEYS = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)
