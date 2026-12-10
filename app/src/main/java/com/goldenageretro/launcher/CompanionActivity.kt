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
    var sourceLaunchPending = false
    var sourceLaunchDeparted = false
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

    /**406: an explicit Play transfers focus to its live Library before dispatch, never the companion's task. */
    fun prepareSourceLaunch(main: MainActivity): CompanionEntry? {
        val bound = focusedLaunchEntry(main) ?: return null
        bound.sourceLaunchPending = true
        bound.sourceLaunchDeparted = false
        var moved = false
        try {
            val manager = main.getSystemService(android.app.ActivityManager::class.java)
                ?: throw IllegalStateException("The current Library task is unavailable")
            manager.appTasks?.singleOrNull {
                val info = it.taskInfo
                info?.taskId == main.taskId && info.baseIntent.component == main.componentName
            } ?: throw IllegalStateException("The current Library task is unavailable")
            //413: a new Main Intent pauses/resumes Main before external dispatch and falsely authorizes return.
            // Move only this existing caller task; the emulator Intent still originates from the same Main.
            // INV-851: not AppTask.moveToFront, which Android 11 runs as a start from recents: that put Home over the
            // details on the built-in screen and removed them (recent-task-trimmed; the Odin, baseline 1161).
            manager.moveTaskToFront(main.taskId, 0)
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
            // Tapping the touchable Lower Deck moves Android's FocusedDisplayId to Display 4; forward controller keys
            // seamlessly back to MainActivity while avoiding leaking D-pad/A behind an open local modal dialog.
            if (hasTouchableRestingRendering() && main != null && !main.hasControllerQuestion()) {
                if (main.localDialogCount > 0) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        renderings.keys.firstOrNull()?.let { entry ->
                            try { returnToSource(entry) }
                            catch (_: android.content.ActivityNotFoundException) { }
                            catch (_: SecurityException) { }
                        }
                    }
                    if (!main.dispatchActiveLocalDialogKeyEvent(event)) {
                        main.dispatchControllerInput(event) { translated ->
                            if (translated.keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
                                main.dispatchGlobalVoiceY(translated)
                            } else {
                                false
                            }
                        }
                    }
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
        onBackPressedDispatcher.addCallback(this, restingBack)
        attach(bound)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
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
        try {
            returnToSource(resting)
        } catch (_: android.content.ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }

    override fun onStop() {
        firstRestingFocus?.let { it.refused = true; finish() }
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
                if (bound.active) CompositionLocalProvider(LocalContext provides CompanionContext(bound.base, this@CompanionActivity),
                    LocalCompanionEntry provides bound) { bound.content() }
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) { bound.rendered = true }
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
            if (bound.activity.get() === this) bound.activity.clear()
            bound.rendered = false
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
        internal fun returnToSource(entry: CompanionEntry) {
            val display = entry.source.display?.takeIf { it.isValid } ?: return
            // The Library's screen leaving inside this start is the game start's case (baseline 547): the return goes
            // once more with no screen named, to wherever Android has put the Library; any other refusal stands (559).
            startOnScreenThatRemains(entry.source.context, Intent(entry.source.context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), display.displayId, entry::start)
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
