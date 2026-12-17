/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.launcher.launch.startOnDisplay
import com.goldenageretro.launcher.launch.startOnScreenThatRemains
import java.lang.ref.WeakReference
import java.util.UUID

/** One ephemeral rendering lease. Library remains the sole selection/query/launch owner (Library400). */
internal class CompanionEntry(val source: View, val displayId: Int, val base: Context,
    val parent: CompositionContext, content: @Composable () -> Unit, val interactive: Boolean = true,
    // Test hook only, null by default: Android's own start. A test records each start and the screen it names (baseline 559).
    private val send: ((Intent, Int?) -> Unit)? = null,
    val touchable: Boolean = false) {
    val token = UUID.randomUUID().toString()
    var content by mutableStateOf(content)
    var active = true
    var refused by mutableStateOf(false)
    var rendered by mutableStateOf(false)
    var restingReturnRequested = false
    var deckLostWhileStopped = false
    var sourceLaunchPending = false
    var sourceLaunchDeparted = false
    /** An explicit Continue on this live setup window may redirect its one return to Main. */
    var setupReturn: Arrangement? = null
    var activity = WeakReference<CompanionActivity>(null)
    val inputViews = mutableSetOf<View>()
    fun sourceAlive() = active && source.isAttachedToWindow &&
        source.findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
    fun inFront() = sourceAlive() && (source.hasWindowFocus() || inputViews.any { it.isAttachedToWindow && it.hasWindowFocus() } ||
        (interactive && activity.get()?.window?.decorView?.hasWindowFocus() == true))

    fun canReturnInput(): Boolean {
        val currentMain = sourceAlive() && source.hasWindowFocus() &&
            source.findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
        val pendingReturn = interactive && sourceLaunchDeparted && !sourceLaunchPending
        return pendingReturn && currentMain
    }

    fun returnActivity(): CompanionActivity? {
        val native = activity.get() ?: return null
        val alive = !native.isFinishing && !native.isDestroyed
        val currentSurface = rendered && native.display?.displayId == displayId
        return native.takeIf { alive && currentSurface }
    }

    /** Android's start of [intent] from the Library, on the screen [display] when one is named. */
    fun start(intent: Intent, display: Int?) {
        val hook = send
        if (hook != null) hook(intent, display) else startOnDisplay(source.context, intent, display)
    }
}

internal val LocalCompanionEntry = compositionLocalOf<CompanionEntry?> { null }

/** Main-thread only; weak entries cannot turn a stale Intent or process restart into restored launch authority. */
internal object CompanionEntries {
    private val entries = mutableMapOf<String, WeakReference<CompanionEntry>>()
    var focusRevision by mutableIntStateOf(0)
        private set
    fun noteFocusChanged() { focusRevision++ }
    fun add(entry: CompanionEntry) { entries[entry.token] = WeakReference(entry); noteFocusChanged() }
    fun find(token: String?) = entries[token]?.get()?.takeIf { it.sourceAlive() }
    fun remove(entry: CompanionEntry) { entries.remove(entry.token); entry.active = false; noteFocusChanged() }
    fun foreground(source: View): Boolean {
        val observed = focusRevision >= 0
        return observed && (source.hasWindowFocus() || entries.values.any {
            it.get()?.let { entry -> entry.source === source && entry.inFront() } == true
        })
    }
    fun sameHost(entry: CompanionEntry): CompanionActivity? = entries.values.firstNotNullOfOrNull { reference ->
        reference.get()?.takeIf { it !== entry && it.source === entry.source && it.displayId == entry.displayId &&
            it.interactive == entry.interactive && it.touchable == entry.touchable && it.sourceAlive() }
            ?.activity?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
    }

    /** Only a verified existing Library task can receive a transfer of controller focus. */
    private fun focusLibraryTask(main: MainActivity) {
        val manager = main.getSystemService(android.app.ActivityManager::class.java)
            ?: throw IllegalStateException("The current Library task is unavailable")
        manager.appTasks?.singleOrNull {
            val info = it.taskInfo
            info?.taskId == main.taskId && info.baseIntent.component == main.componentName
        } ?: throw IllegalStateException("The current Library task is unavailable")
        // INV-851: AppTask.moveToFront can replace the built-in display's details with Home on Android 11.
        manager.moveTaskToFront(main.taskId, 0)
    }

    /** A touch on a live deck needs input returned, but starting Main again pauses it on every tap. */
    fun refocusAfterTouch(main: MainActivity, deck: CompanionActivity, entry: CompanionEntry): Boolean {
        val library = main.display?.takeIf { it.isValid } ?: return false
        if (entry.interactive || !entry.touchable || entry.refused || !entry.restingReturnRequested ||
            entry.returnActivity() !== deck || !entry.sourceAlive() || entry.sourceLaunchPending ||
            entry.source.windowToken != main.window.decorView.windowToken ||
            library.displayId != entry.source.display?.displayId || library.displayId == entry.displayId ||
            main.isFinishing || main.isDestroyed || main.localDialogCount != 0 || main.hasControllerQuestion() ||
            deck.lifecycle.currentState != Lifecycle.State.RESUMED ||
            main.lifecycle.currentState != Lifecycle.State.RESUMED) return false
        return try {
            focusLibraryTask(main)
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    /** Return focus before removing a touched deck. Otherwise Android can focus Home on display zero,
     * leaving neither live app window able to authorize the new details activity. */
    fun prepareDeckDetails(main: MainActivity, owner: CompanionOccupation, displayId: Int) {
        if (owner.localInputs.isNotEmpty() || main.localDialogCount != 0) return
        focusFromDeck(main, owner, displayId)
    }

    private fun focusFromDeck(main: MainActivity, owner: CompanionOccupation, displayId: Int) {
        val bound = owner.restingEntry ?: return
        val deck = bound.returnActivity() ?: return
        val library = main.display?.takeIf { it.isValid } ?: return
        if (owner.details != 0 || bound.interactive || !bound.touchable || bound.refused ||
            !bound.restingReturnRequested || bound.displayId != displayId || !bound.sourceAlive() ||
            bound.source.windowToken != main.window.decorView.windowToken ||
            bound.displayId == library.displayId || !deck.hasWindowFocus() ||
            deck.lifecycle.currentState != Lifecycle.State.RESUMED ||
            main.lifecycle.currentState != Lifecycle.State.RESUMED ||
            main.isFinishing || main.isDestroyed || main.hasControllerQuestion()) return
        try {
            focusLibraryTask(main)
        } catch (_: RuntimeException) {
            // Do not synthesize input or open another task if the existing Library cannot take focus.
        }
    }

    /** 406: an explicit Play transfers focus to its live Library before dispatch, never the companion's task. */
    fun prepareSourceLaunch(main: MainActivity): CompanionEntry? {
        val bound = focusedLaunchEntry(main) ?: return null
        bound.sourceLaunchPending = true
        bound.sourceLaunchDeparted = false
        var moved = false
        try {
            //413: a new Main Intent pauses/resumes Main before external dispatch and falsely authorizes return.
            // Move only this existing caller task; the emulator Intent still originates from the same Main.
            focusLibraryTask(main)
            moved = true
        } finally {
            if (!moved) {
                bound.sourceLaunchPending = false
                bound.sourceLaunchDeparted = false
            }
        }
        return bound
    }

    private fun focusedLaunchEntry(main: MainActivity): CompanionEntry? {
        val token = main.window.decorView.windowToken ?: return null
        return entries.values.mapNotNull { reference ->
            reference.get()?.takeIf { it.interactive && it.sourceAlive() && it.source.windowToken == token }
                ?.takeIf { it.inputViews.any { view -> view.isAttachedToWindow && view.hasWindowFocus() } }
                ?.takeIf { it.returnActivity() != null }
        }.distinct().singleOrNull()
    }
}

/**
 * A real Android input window on the other display. It receives only a live rendering lease, never a game ID
 * or launch command. No lease after process loss means finish, not a database read or automatic game launch.
 */
class CompanionActivity : ComponentActivity() {
    private lateinit var surface: FrameLayout
    private val renderings = mutableMapOf<CompanionEntry, ComposeView>()
    private var firstRestingFocus: CompanionEntry? = null
    private val restingBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = Unit
    }

    private fun hasOnlyRestingRenderings() = renderings.isNotEmpty() && renderings.keys.none { it.interactive }

    private fun hasTouchableRestingRendering() = hasOnlyRestingRenderings() && renderings.keys.any { it.touchable }

    private fun sourceMainActivity(): MainActivity? {
        for (entry in renderings.keys) {
            var current: Context? = entry.source.context
            while (current is android.content.ContextWrapper) {
                if (current is MainActivity) return current.takeIf { !it.isFinishing && !it.isDestroyed }
                current = current.baseContext
            }
            if (current is MainActivity) return current.takeIf { !current.isFinishing && !current.isDestroyed }
        }
        return null
    }

    /**
     * A touch can be delivered before Android reports the deck as top-resumed. Request the same return as
     * onTopResumedActivityChanged while both tasks are still alive. Waiting for the details composition is
     * too late on the RG DS, where finishing the touched task can otherwise leave Home in front.
     */
    internal fun prepareDetailsTap(entry: CompanionEntry) {
        if (entry.returnActivity() !== this || !hasTouchableRestingRendering() ||
            renderings.keys.singleOrNull() !== entry || !entry.restingReturnRequested || entry.refused ||
            !entry.sourceAlive() || lifecycle.currentState != Lifecycle.State.RESUMED) return
        val main = sourceMainActivity() ?: return
        if (main.localDialogCount != 0 || main.hasControllerQuestion() ||
            main.lifecycle.currentState != Lifecycle.State.RESUMED ||
            main.display?.displayId == entry.displayId || (!hasWindowFocus() && !main.hasWindowFocus())) return
        try {
            returnToSource(entry)
        } catch (_: android.content.ActivityNotFoundException) {
            // The normal details path rechecks the live displays and foreground owner.
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    // Activity.dispatchKeyEvent is a public platform callback; AndroidX restricts its own override.
    // Match MainActivity's method-local treatment of that inherited annotation.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE || event.keyCode == KeyEvent.KEYCODE_HOME ||
            event.keyCode == KeyEvent.KEYCODE_POWER) {
            return super.dispatchKeyEvent(event)
        }
        val main = sourceMainActivity()
        if (hasOnlyRestingRenderings()) {
            // Tapping the touchable Lower Deck or landing on a non-touchable Cover Wall can leave Android's
            // FocusedDisplayId on the companion; forward controller keys seamlessly back to MainActivity while
            // avoiding leaking D-pad/A behind an open local modal dialog (DEF-22).
            if (main != null) {
                if (main.hasControllerQuestion()) {
                    // Android can still send the next key to this display. Only the live deck may answer
                    // Main's question. Its owner consumes the key even if it must retire for lost focus.
                    val deck = renderings.keys.singleOrNull()
                    if (deck != null && deck.restingReturnRequested && !deck.refused && deck.sourceAlive() &&
                        deck.returnActivity() === this &&
                        deck.source.windowToken == main.window.decorView.windowToken &&
                        lifecycle.currentState == Lifecycle.State.RESUMED) {
                        main.dispatchControllerInput(event) { true }
                    }
                } else if (main.localDialogCount > 0) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        renderings.keys.firstOrNull()?.let { entry ->
                            try { returnToSource(entry) }
                            catch (_: android.content.ActivityNotFoundException) { }
                            catch (_: SecurityException) { }
                        }
                    }
                    main.dispatchActiveLocalDialogKeyEvent(event)
                } else {
                    main.dispatchKeyEvent(event)
                }
            }
            return true
        }
        // Interactive companion screens (e.g. GameView on Display 4) pass through MainActivity's controller learning
        // and ControllerPress boundary once so Compose always receives canonical translated X/Y keys (INV-179/321).
        return if (main != null) {
            main.dispatchControllerInput(event) { translated -> super.dispatchKeyEvent(translated) }
        } else {
            super.dispatchKeyEvent(event)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val bound = CompanionEntries.find(intent.getStringExtra(TOKEN))
        if (bound == null || display?.displayId != bound.displayId) {
            bound?.refused = true
            finish(); return
        }
        //406: default0 refuses TYPE_PRESENTATION. The owned cold transition briefly receives native focus,
        // then returns it to the live Library. Resting input is dropped without making the window unfocusable.
        if (!bound.interactive) {
            firstRestingFocus = bound
            if (bound.touchable) {
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            } else {
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            }
        }
        surface = FrameLayout(this)
        setContentView(surface)
        applyCompanionNavigationBarPolicy()
        onBackPressedDispatcher.addCallback(this, restingBack)
        attach(bound)
        // LIVE-07: Apply immersive system-bar policy immediately on creation as well as resume/focus so
        // CompanionActivity on Thor Max bottom display doesn't show the Android navigation bar over Game Details.
        window.decorView.post { applyCompanionNavigationBarPolicy() }
    }

    override fun onResume() {
        super.onResume()
        applyCompanionNavigationBarPolicy()
    }

    private fun applyCompanionNavigationBarPolicy() {
        val hide = sourceMainActivity()?.hasGamepadButtons != false
        val controller = window.insetsController ?: return
        if (hide) {
            controller.systemBarsBehavior =
                android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(android.view.WindowInsets.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyCompanionNavigationBarPolicy()
        CompanionEntries.noteFocusChanged()
        val bound = firstRestingFocus
        if (hasFocus && bound != null) {
            firstRestingFocus = null // One fresh owned-window transition; no wake, return or background replay.
            if (!bound.sourceAlive() || isFinishing || isDestroyed) {
                bound.refused = true
                finish()
            } else try {
                bound.restingReturnRequested = true
                returnToSource(bound)
            } catch (_: android.content.ActivityNotFoundException) {
                bound.refused = true; finish()
            } catch (_: SecurityException) {
                bound.refused = true; finish()
            }
        }
    }

    /**
     * An app or Android settings opened on this screen (INV-613) covered the resting screen; when it closes, this is the
     * top activity again and Android keeps input on this screen, where nothing takes it. The Library on its own screen
     * takes input back, as at the first transition. A game's details here keep their own input.
     */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity || firstRestingFocus != null || isFinishing || isDestroyed) return
        if (renderings.keys.any { it.interactive }) return
        val resting = renderings.keys.singleOrNull { it.restingReturnRequested && it.sourceAlive() } ?: return
        if (resting.touchable) {
            val main = sourceMainActivity()
            if (main != null) {
                if (CompanionEntries.refocusAfterTouch(main, this, resting)) return
                // Do not relaunch MainActivity over an active local dialog (e.g. HopPanel) or an external system
                // picker sitting on top of MainActivity (e.g. SAF OpenDocumentTree) where MainActivity is not RESUMED.
                if (main.localDialogCount > 0 || main.lifecycle.currentState != Lifecycle.State.RESUMED) return
            }
        }
        try {
            returnToSource(resting)
        } catch (_: android.content.ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }

    private var companionVisible by mutableStateOf(false)

    override fun onStart() {
        super.onStart()
        companionVisible = true
        renderings.forEach { (bound, view) -> bound.rendered = view.isAttachedToWindow }
    }

    override fun onStop() {
        HapticFeedbackEngine.cancelPending()
        companionVisible = false
        renderings.keys.forEach { it.rendered = false }
        // LIVE-01: Do not permanently mark entry.refused when Home/Recents/Sleep stops CompanionActivity
        // before firstRestingFocus fires; finish cleanly so MainActivity resume can restore the resting deck.
        firstRestingFocus?.let { bound ->
            if (!bound.sourceAlive()) bound.refused = true
            finish()
        }
        firstRestingFocus = null
        super.onStop()
    }

    /** Dialogs from one primary owner share this Activity's real token and normal modal focus stack. */
    internal fun attach(bound: CompanionEntry) {
        if (!bound.sourceAlive() || display?.displayId != bound.displayId) { bound.refused = true; return }
        bound.activity = WeakReference(this)
        val view = ComposeView(this).apply {
            id = View.generateViewId()
            setParentCompositionContext(bound.parent)
            setContent {
                if (bound.active && companionVisible) CompositionLocalProvider(LocalContext provides CompanionContext(bound.base, this@CompanionActivity),
                    LocalCompanionEntry provides bound) { bound.content() }
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) { bound.rendered = companionVisible }
                override fun onViewDetachedFromWindow(view: View) { bound.rendered = false }
            })
        }
        renderings[bound] = view
        restingBack.isEnabled = hasOnlyRestingRenderings()
        surface.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    /** True only when the last rendering is gone; closing a chooser must return to its game, not to Library. */
    internal fun detach(bound: CompanionEntry): Boolean {
        renderings.remove(bound)?.let { view -> view.disposeComposition(); surface.removeView(view) }
        restingBack.isEnabled = hasOnlyRestingRenderings()
        bound.activity.clear()
        bound.rendered = false
        return renderings.isEmpty()
    }

    override fun onDestroy() {
        renderings.forEach { (bound, view) ->
            view.disposeComposition()
            if (bound.activity.get() === this) {
                // A covered, stopped or rotating activity still owns its task. Recover only an actual finish
                // of a previously attached deck while its Library was away, never an intentional disposal.
                val state = bound.source.findViewTreeLifecycleOwner()?.lifecycle?.currentState
                bound.deckLostWhileStopped = isFinishing && !isChangingConfigurations && bound.active &&
                    bound.touchable && !bound.interactive && bound.restingReturnRequested && !bound.refused &&
                    state == Lifecycle.State.CREATED
                bound.activity.clear()
                bound.rendered = false
            }
        }
        renderings.clear()
        restingBack.isEnabled = hasOnlyRestingRenderings()
        super.onDestroy()
    }

    /** Public native operations over an existing ephemeral rendering lease. */
    companion object {
        private const val TOKEN = "goldenage.companion.rendering-lease"
        internal fun open(entry: CompanionEntry) {
            CompanionEntries.sameHost(entry)?.let { it.attach(entry); return }
            // The companion's screen is the whole point of this start, and onCreate refuses any other screen. A refusal,
            // also for that screen having just left, is never resent with no screen named: the caller shows the same
            // details on the Library's own screen, the one that remains (baseline 559, INV-68, INV-22).
            entry.start(Intent(entry.source.context, CompanionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra(TOKEN, entry.token), entry.displayId)
        }
        internal fun returnToSource(entry: CompanionEntry, saved: Arrangement? = null) {
            val display = entry.source.display?.takeIf { it.isValid } ?: return
            val context = entry.source.context
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val redirect = if (saved == null) null else try {
                val observation = AndroidCapabilityObserver(context).observe()
                val manager = context.getSystemService(android.app.ActivityManager::class.java)
                setupLibraryDisplay(observation, display.displayId, saved)?.takeIf {
                    it == entry.displayId && manager?.isActivityStartAllowedOnDisplay(context, it, intent) == true
                }
            } catch (_: RuntimeException) {
                null
            }
            // The Library's screen leaving inside this start is the game start's case (baseline 547): the return goes
            // once more with no screen named, to wherever Android has put the Library; any other refusal stands (559).
            startOnScreenThatRemains(context, intent, redirect ?: display.displayId, entry::start)
        }

        /** Brings an existing stopped resting Command Deck back onto its secondary display after Home/Recents/Sleep (LIVE-01). */
        internal fun restoreRestingDeck(entry: CompanionEntry, activity: CompanionActivity) {
            if (!entry.sourceAlive() || activity.isFinishing || activity.isDestroyed) return
            try {
                val manager = activity.getSystemService(android.app.ActivityManager::class.java) ?: return
                val owned = manager.appTasks?.any {
                    val info = it.taskInfo
                    info?.taskId == activity.taskId &&
                        info.baseActivity?.className == CompanionActivity::class.java.name
                } == true
                if (owned) {
                    manager.moveTaskToFront(activity.taskId, 0)
                    // Immediately return input focus to MainActivity on display 0 so D-pad controls stay active (LIVE-02).
                    (entry.source.context as? MainActivity)?.let { main ->
                        if (!main.isFinishing && !main.isDestroyed) {
                            main.window.decorView.post {
                                if (!main.isFinishing && !main.isDestroyed) {
                                    CompanionEntries.refocusAfterTouch(main, activity, entry)
                                }
                            }
                        }
                    }
                }
            } catch (_: RuntimeException) {
            }
        }

        /** One current external-launch return; never moves an external task or uses a remembered focus grant. */
        internal fun restoreInputFromSource(entry: CompanionEntry) {
            if (!entry.canReturnInput()) return
            val activity = entry.returnActivity() ?: return
            entry.sourceLaunchDeparted = false
            try {
                val manager = activity.getSystemService(android.app.ActivityManager::class.java)
                val task = manager?.appTasks?.singleOrNull {
                    val info = it.taskInfo
                    info?.taskId == activity.taskId &&
                        info.baseActivity?.className == CompanionActivity::class.java.name
                }
                if (task == null) entry.refused = true else {
                    //413: Home can leave global controller input on Main even when this task is resumed.
                    // NEW_TASK on this exact existing AppTask brings it forward without adding an Activity.
                    task.startActivity(activity, Intent(activity, CompanionActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(TOKEN, entry.token),
                        ActivityOptions.makeBasic().setLaunchDisplayId(entry.displayId).toBundle())
                }
            } catch (_: RuntimeException) {
                entry.refused = true // Existing local fallback; no claim that native focus was granted.
            }
        }
    }
}
