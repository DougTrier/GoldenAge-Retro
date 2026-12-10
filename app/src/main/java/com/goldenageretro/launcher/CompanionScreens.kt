/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementResolver
import com.goldenageretro.hardware.CapabilityObservation
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.Resolution
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ImageRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Null is the unchanged local behavior. The shell supplies one decision to its child game window. */
internal class CompanionOccupation {
    var details by mutableIntStateOf(0)
    var restingShown by mutableStateOf(false)
    //402: a local fallback dialog owns input even while its Activity decor does not.
    val localInputs = mutableSetOf<View>()
    var focusRevision by mutableIntStateOf(0)
    fun ownsLocalInput() = localInputs.any { it.isAttachedToWindow && it.hasWindowFocus() }
}
internal data class CompanionSurface(val display: Display?, val resolved: Boolean = true,
    val occupation: CompanionOccupation = CompanionOccupation(), val reservedForGames: Boolean = false)

private data class CompanionPermission(val allowed: Boolean, val reservedForGames: Boolean)
internal val LocalCompanionSurface = compositionLocalOf<CompanionSurface?> { null }

/**
 * Registers a local [Dialog] window as foreground input for [LocalCompanionSurface] so a resting Lower Deck
 * ([CompanionRestingScreen]) stays admissible while the dialog owns focus instead of MainActivity's root view.
 */
@Composable
internal fun RegisterLocalCompanionInput() {
    val entry = LocalCompanionEntry.current
    val occupation = LocalCompanionSurface.current?.occupation
    if (entry != null || occupation == null) return
    val input = LocalView.current
    val hostActivity = androidx.activity.compose.LocalActivity.current as? MainActivity
    DisposableEffect(input, occupation, hostActivity) {
        val focus = android.view.ViewTreeObserver.OnWindowFocusChangeListener {
            occupation.focusRevision++
            CompanionEntries.noteFocusChanged()
        }
        occupation.localInputs.add(input)
        hostActivity?.let {
            it.localDialogCount++
            it.activeLocalDialogViews.add(input)
        }
        input.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        occupation.focusRevision++
        CompanionEntries.noteFocusChanged()
        onDispose {
            occupation.localInputs.remove(input)
            hostActivity?.let {
                it.localDialogCount = (it.localDialogCount - 1).coerceAtLeast(0)
                it.activeLocalDialogViews.remove(input)
            }
            if (input.viewTreeObserver.isAlive) input.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            occupation.focusRevision++
            CompanionEntries.noteFocusChanged()
        }
    }
}

/** Same reviewed Dialog on either Activity; real dialog focus registers its ephemeral rendering lease. */
@Composable
internal fun CompanionDialog(onDismissRequest: () -> Unit, dismissOnClickOutside: Boolean = true,
    content: @Composable () -> Unit) {
    val entry = LocalCompanionEntry.current
    val occupation = LocalCompanionSurface.current?.occupation
    Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnClickOutside = dismissOnClickOutside)) {
        // Surfaces inside are drawn as the dialog element (baseline 1052).
        CompositionLocalProvider(LocalSurfaceElement provides com.goldenageretro.theme.ThemeElement.DIALOG) {
        if (entry == null) RegisterLocalCompanionInput()
        val input = LocalView.current
        DisposableEffect(entry, input, occupation) {
            entry?.inputViews?.add(input)
            val focus = android.view.ViewTreeObserver.OnWindowFocusChangeListener {
                CompanionEntries.noteFocusChanged()
                if (entry == null) occupation?.let { it.focusRevision++ }
            }
            input.viewTreeObserver.addOnWindowFocusChangeListener(focus)
            CompanionEntries.noteFocusChanged()
            if (entry == null && occupation != null) {
                occupation.localInputs.add(input)
                occupation.focusRevision++
            }
            onDispose {
                entry?.inputViews?.remove(input)
                if (input.viewTreeObserver.isAlive) input.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
                CompanionEntries.noteFocusChanged()
                if (entry == null && occupation != null) {
                    occupation.localInputs.remove(input)
                    occupation.focusRevision++
                }
            }
        }
        content()
        }
    }
}

/**
 * Library400: the current Activity surface is never guessed to be physically top. Exactly two usable surfaces
 * establish its companion; a saved single-screen choice and unreadable authority remain local. Only foreground
 * observation can introduce a new surface; background reconnects cannot create windows or take input.
 */
@Composable
internal fun rememberCompanionSurface(): CompanionSurface {
    val context = LocalContext.current
    var reservedForGames by remember { mutableStateOf(false) }
    val host = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val manager = remember(context) { context.getSystemService(DisplayManager::class.java) }
    var revision by remember { mutableIntStateOf(0) }
    var destination by remember { mutableStateOf<Display?>(null) }
    var resolved by remember { mutableStateOf(false) }
    val occupation = remember { CompanionOccupation() }
    fun foreground() = CompanionEntries.foreground(host) || occupation.ownsLocalInput()
    DisposableEffect(manager, host, lifecycle) {
        fun refresh() {
            val current = destination
            if (current != null && (!current.isValid || current.state == Display.STATE_OFF)) destination = null
            if (foreground() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) revision++
        }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = refresh()
            override fun onDisplayRemoved(displayId: Int) = refresh()
            override fun onDisplayChanged(displayId: Int) = refresh()
        }
        val windowFocus = android.view.ViewTreeObserver.OnWindowFocusChangeListener { if (it) refresh() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) refresh()
        }
        manager?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        host.viewTreeObserver.addOnWindowFocusChangeListener(windowFocus)
        lifecycle.addObserver(observer)
        refresh()
        host.post { refresh() }
        onDispose {
            manager?.unregisterDisplayListener(listener)
            if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnWindowFocusChangeListener(windowFocus)
            lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(revision, occupation.focusRevision, host) {
        if (!foreground() || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@LaunchedEffect
        val observation = AndroidCapabilityObserver(context).observe()
        val usable = UsableSurfaces.usable(observation)
        val primary = host.display?.displayId
        val other = usable.singleOrNull { it.sessionId != primary }
        if (usable.size != 2 || usable.none { it.sessionId == primary } || other == null) {
            destination = null
            resolved = true
            return@LaunchedEffect
        }
        val display = manager?.getDisplay(other.sessionId)
        //406: the smaller built-in default can be Secondary after cold Main moves to a larger public display.
        // Android omits the presentation-category flag on that default; native show/launch still decides access.
        if (display == null || !display.isValid ||
            (display.displayId != Display.DEFAULT_DISPLAY && display.flags and Display.FLAG_PRESENTATION == 0)) {
            destination = null
            resolved = true
            return@LaunchedEffect
        }
        val digest = DisplayArrangements.configurationDigest(Arrangement.configurationKey(usable.map(DisplaySignature::of)))
        val permission = try {
            withContext(Dispatchers.IO) {
                val saved = DisplayArrangements.open(context).read(digest)
                val arrangement = saved?.let { ArrangementCodec.decode(it.encoded) }
                val allowed = saved == null || arrangement?.let { it.layout !is PhysicalLayout.Single } == true
                val applied = arrangement?.let {
                    ArrangementResolver.resolve(observation, listOf(it), gameplayActive = false) as? Resolution.Apply
                }
                val reserved = applied?.let {
                    it.assignment[it.arrangement.roles.libraryOn] == primary &&
                        it.assignment[it.arrangement.roles.gamesOn] == other.sessionId
                } == true
                CompanionPermission(allowed, reserved)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            CompanionPermission(false, false) // Read failure is never an empty saved choice.
        }
        if (foreground() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            destination = if (permission.allowed && display.isValid && display.state != Display.STATE_OFF) {
                destination?.takeIf { it.displayId == display.displayId && it.isValid } ?: display
            } else null
            reservedForGames = permission.reservedForGames && destination != null
            resolved = true
        }
    }
    return CompanionSurface(destination, resolved, occupation, reservedForGames)
}

/** Display-specific UI resources/window service, with all app data and launch operations still owned by the caller. */
internal class CompanionContext(base: Context, private val windowContext: Context) : ContextWrapper(base) {
    override fun getResources() = windowContext.resources
    override fun getDisplay(): Display = windowContext.display
    override fun getSystemService(name: String): Any? =
        if (name == Context.WINDOW_SERVICE) windowContext.getSystemService(name) else super.getSystemService(name)
}

/** Public Activity display routing; one source-bound lease and read-only rendering of the original callbacks. */
@Composable
private fun companionActivity(display: Display, content: @Composable () -> Unit,
    interactive: Boolean = true, onPresence: (Boolean) -> Unit = {}, onTransition: (Boolean) -> Unit = {},
    canOpen: () -> Boolean = { true }, send: ((android.content.Intent, Int?) -> Unit)? = null,
    touchable: Boolean = false, ownsLocalInput: () -> Boolean = { false }, focusRevision: Int = 0): Boolean {
    val source = LocalView.current
    val base = LocalContext.current
    val parent = rememberCompositionContext()
    val entry = remember(display.displayId, source, interactive, touchable) {
        CompanionEntry(source, display.displayId, base, parent, content, interactive, send, touchable = touchable)
    }
    val latest by rememberUpdatedState(content)
    val latestOwnsLocalInput by rememberUpdatedState(ownsLocalInput)
    androidx.compose.runtime.SideEffect { entry.content = latest }
    var refused by remember(entry) { mutableStateOf(false) }
    LaunchedEffect(entry.rendered) { onPresence(entry.rendered) }
    var recheckOpen by remember(entry) { mutableStateOf<(() -> Unit)?>(null) }
    LaunchedEffect(focusRevision, recheckOpen) { recheckOpen?.invoke() }
    DisposableEffect(entry) {
        var requested = false
        fun isForeground() = CompanionEntries.foreground(source) || latestOwnsLocalInput()
        fun openWhenForeground() {
            if (!interactive && entry.rendered && entry.restingReturnRequested && isForeground()) {
                onTransition(false)
            }
            if (requested) return
            if (!canOpen() || !entry.sourceAlive() || !isForeground()) return
            requested = true
            if (!interactive) onTransition(true)
            CompanionEntries.add(entry)
            try { CompanionActivity.open(entry) }
            catch (error: android.content.ActivityNotFoundException) { refused = true; CompanionEntries.remove(entry) }
            catch (error: SecurityException) { refused = true; CompanionEntries.remove(entry) }
            catch (error: IllegalArgumentException) { refused = true; CompanionEntries.remove(entry) }
        }
        recheckOpen = ::openWhenForeground
        //402: withdraw the local dialog, then wait for genuine source focus; no historical admission or polling.
        val focus = android.view.ViewTreeObserver.OnWindowFocusChangeListener {
            if (it) {
                openWhenForeground()
                CompanionActivity.restoreInputFromSource(entry)
            }
        }
        val lifecycle = source.findViewTreeLifecycleOwner()?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if ((event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) && entry.sourceLaunchPending) {
                entry.sourceLaunchPending = false
                entry.sourceLaunchDeparted = true
            }
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) openWhenForeground()
        }
        source.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        lifecycle?.addObserver(observer)
        openWhenForeground()
        onDispose {
            recheckOpen = null
            if (source.viewTreeObserver.isAlive) source.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            lifecycle?.removeObserver(observer)
            val activity = entry.activity.get()
            val returnFocus = interactive && activity != null && display.isValid && entry.inFront()
            CompanionEntries.remove(entry)
            val last = activity?.detach(entry) != false
            if (last) activity?.finish()
            if (last && returnFocus) try { CompanionActivity.returnToSource(entry) }
                catch (_: android.content.ActivityNotFoundException) { }
                catch (_: SecurityException) { }
            entry.inputViews.clear()
            onPresence(false)
            onTransition(false)
        }
    }
    return !refused && !entry.refused
}

/** Same reviewed popup, on the companion when usable; local fallback owns exactly the same selected game callbacks. */
@Composable
internal fun CompanionGameDetails(
    // Wiring-test hook only (baseline 559), null by default: Android's own start of the companion and of the return to
    // the Library. A test records each start and the screen it names; it replaces no check, choice or fallback.
    send: ((android.content.Intent, Int?) -> Unit)? = null,
    content: @Composable () -> Unit) {
    val surface = LocalCompanionSurface.current ?: rememberCompanionSurface()
    // Finish capability/choice resolution before opening a modal, which otherwise takes the host's focus.
    if (!surface.resolved) return
    val display = surface.display
    val occupation = surface.occupation
    DisposableEffect(occupation, display?.displayId) {
        if (display != null) occupation.details++
        onDispose { if (display != null) occupation.details-- }
    }
    var admitted by remember(occupation, display) { mutableStateOf(display == null) }
    LaunchedEffect(display, occupation.details, occupation.restingShown) {
        if (display != null && occupation.details > 0 && !occupation.restingShown) admitted = true
    }
    // Withdraw the static window before the selected modal replaces it; never overlap its native token lifetime.
    CompositionLocalProvider(LocalCompanionSurface provides surface) {
        if (admitted && (display == null || !companionActivity(display, content, send = send))) content()
    }
}

/** Explicit setup is independent of saved Single/role permissions; its question must not share screen Two's number. */
@Composable
internal fun ScreenSetupHost(theme: Theme, observe: (() -> CapabilityObservation)?, onBack: () -> Unit,
    content: @Composable () -> Unit) {
    val source = LocalView.current
    // Preserve ordinary/default setup without an extra capability/store read.
    if (source.display == null || source.display?.displayId == Display.DEFAULT_DISPLAY) { content(); return }
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(DisplayManager::class.java) }
    var revision by remember(source) { mutableIntStateOf(0) }
    var retry by remember(source) { mutableIntStateOf(0) }
    var routed by remember(source) { mutableStateOf(false) }
    DisposableEffect(manager, source) {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) { revision++ }
            override fun onDisplayRemoved(displayId: Int) { revision++ }
            override fun onDisplayChanged(displayId: Int) { revision++ }
        }
        manager?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager?.unregisterDisplayListener(listener) }
    }
    val observation = remember(revision, retry, source) {
        try { (observe ?: { AndroidCapabilityObserver(context).observe() })() }
        catch (_: RuntimeException) { null }
    }
    val usable = observation?.let(UsableSurfaces::usable).orEmpty()
    val first = usable.firstOrNull { it.isDefault } ?: usable.firstOrNull()
    val second = usable.firstOrNull { it != first }
    val sourceId = source.display?.displayId
    val needsHost = second != null && second.sessionId == sourceId
    if (needsHost) androidx.compose.runtime.SideEffect { routed = true }
    if (observation != null && !needsHost && !routed) { content(); return }
    val target = first?.takeIf { observation?.displayOverflow == 0 && usable.size == 2 && needsHost }
        ?.let { manager?.getDisplay(it.sessionId) }
        ?.takeIf { it.isValid && it.state == Display.STATE_ON &&
            (it.displayId == Display.DEFAULT_DISPLAY || it.flags and Display.FLAG_PRESENTATION != 0) }
    // A refused attempt survives ordinary display callbacks. Only actual target availability or explicit retry renews it.
    key(target?.displayId, target?.state, target?.flags, retry) {
        if (target == null) {
            ScreenSetupUnavailable(theme, onBack) { retry++ }
        } else {
            val occupation = LocalCompanionSurface.current?.occupation ?: remember { CompanionOccupation() }
            DisposableEffect(occupation, target.displayId) {
                occupation.details++
                onDispose { occupation.details-- }
            }
            var admitted by remember { mutableStateOf(false) }
            LaunchedEffect(occupation.details, occupation.restingShown) {
                if (!occupation.restingShown) admitted = true
            }
            if (!admitted) {
                Copy(stringResource(R.string.screen1230_opening), theme)
                Action(stringResource(R.string.screen1230_back), theme, action = onBack)
            } else if (!companionActivity(target, content = {
                // Native refusal must never run the setup owner on the original, self-covered screen.
                if (LocalView.current.display?.displayId == target.displayId && LocalCompanionEntry.current != null) {
                    ScreenSetupQuestion(theme, onBack, content)
                }
            })) ScreenSetupUnavailable(theme, onBack) { retry++ }
        }
    }
}

@Composable
private fun ScreenSetupUnavailable(theme: Theme, onBack: () -> Unit, onRetry: () -> Unit) {
    Copy(stringResource(R.string.screen1230_unavailable), theme, color = ColorRole.ACCENT)
    Action(stringResource(R.string.arrange_try_again), theme, action = onRetry)
    Action(stringResource(R.string.screen1230_back), theme, action = onBack)
}

/** Reuse the owned native dialog input stack; dismissal goes to the source Settings dispatcher. */
@Composable
private fun ScreenSetupQuestion(theme: Theme, onBack: () -> Unit, content: @Composable () -> Unit) {
    CompanionDialog(onDismissRequest = onBack, dismissOnClickOutside = false) {
        LibraryDialogInput()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Panel(theme) {
                Action(stringResource(R.string.screen1230_back), theme, action = onBack)
                content()
            }
        }
    }
}

/** Static bundled identity: no key/touch ownership, animation, clock, wake lock, scan, second library or emulator control. */
@Composable
internal fun CompanionRestingScreen(theme: Theme, surface: CompanionSurface) {
    //1226: a confirmed games-only destination must not be covered when the Library returns.
    if (surface.reservedForGames) return
    val isDefault = surface.display?.displayId == Display.DEFAULT_DISPLAY
    var completing by remember(surface.display?.displayId, surface.occupation) { mutableStateOf(false) }
    // A selected game waits for the already-started native focus transition. Canceling its token before
    // onCreate would strand Main behind the just-launched default-display task. No historical focus is used.
    // On another screen the resting entry leaves at once, as the window did: kept under the details mid-transition,
    // its activity stopped and finished there and the logo never came back (CompanionGameDetailsTest, Oct 25).
    if (surface.occupation.details > 0 && (!isDefault || !completing)) return
    val wall = CompanionWall.rememberOn()
    val deckBus = LocalThorDeckBus.current
    surface.display?.let { display ->
        val presence: (Boolean) -> Unit = { surface.occupation.restingShown = it }
        val logo: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND)), contentAlignment = Alignment.Center) {
            // The person's own picture for the second screen comes first, then one for both screens, then the theme's
            // (Theming offers "Second screen"; found on the Thor, 2026-10-28, INV-640).
            if (!com.goldenageretro.launcher.appearance.appearanceBackdrop(theme,
                    com.goldenageretro.launcher.appearance.ScreenScope.COMPANION) &&
                theme.image(ImageRole.BACKDROP) == "arcade") {
                Image(painterResource(R.drawable.backdrop_arcade), contentDescription = null,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                theme.overlay().let { (shade, strength) -> Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(shade).copy(alpha = strength))) }
            }
            if (deckBus != null) {
                ThorDualDeckContent(theme, deckBus)
            } else {
                val brandScale = if (maxWidth.value < 640f) 0.65f else 1f
                BrandTitle(stringResource(R.string.brand_wordmark), theme, scale = brandScale)
            }
        }
        }
        // The game wall (IMP-32.06, baseline 1088), when chosen; still and untouchable like the logo (INV-708).
        val branding: @Composable () -> Unit = {
            com.goldenageretro.launcher.appearance.ThemeCompanionView(theme, wall) { shownWall ->
                if (shownWall) CompanionWallScreen(theme, logo) else logo()
            }
        }
        // An activity on every screen (INV-613), never a window over the screen: apps and Android settings opened on the
        // companion stack above it and it shows again when they close. A Presentation drew over them while staying
        // untouchable, so an app opened there was hidden yet took the touches (Thor, Oct 25).
        companionActivity(display, branding, interactive = false, onPresence = presence,
            onTransition = { completing = it }, canOpen = { surface.occupation.details == 0 },
            touchable = !wall && deckBus != null,
            ownsLocalInput = surface.occupation::ownsLocalInput,
            focusRevision = surface.occupation.focusRevision)
    }
}
