/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule

/**
 * What the on-screen keyboard has made of the activity's layout, read as Android and Compose report it, never guessed
 * (baselines 189 and 189 C1; INV-20/44/51/307/329). Android reports the keyboard visible from the window's root insets,
 * which the layout follows later: on a window that fits the system windows (this app on Android 11 to 14) the root
 * insets resize the `ComposeView` in a later traversal, and on an edge-to-edge window (Android 15 and later, enforced)
 * the view stays whole while Compose pads it by its own animated insets.
 *
 * A [Reading] is consistent when Compose has measured exactly its view, with nothing pending, and either the view ends
 * exactly at the decor's height less the root insets' current bottom (the window resized it), or the view fills the
 * decor and this helper's own probe has heard no keyboard insets animation running and no progress for [QUIET]
 * frames. Consistency is not finality: the root insets may themselves be intermediate, so the harness also requires
 * the same reading across [QUIET] counted frames and calls that "stable", never "final"; a keyboard pausing mid-motion
 * that long would still pass, and that limit is stated wherever the result is used.
 *
 * The probe is a 0×0 invisible, non-focusable view the helper adds to the activity's content and owns, with its own
 * `WindowInsetsAnimationCompat` callback that continues dispatch to the rest of the tree; it replaces no callback, and
 * on a window that fits the system windows Android stops that dispatch above the content, so it then hears nothing and
 * changes nothing. It also counts frames, on request, so readings can be compared across frames.
 */
internal class LibraryKeyboardLayout(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
) {
    @Volatile private var probe: Probe? = null

    /** One reading of the layout and the keyboard, all taken in one main-thread turn; [frame] is the probe's count. */
    data class Reading(
        val keyboard: Boolean,
        val decorHeight: Int,
        val bottomInset: Int,
        val viewTop: Int,
        val viewHeight: Int,
        val composeHeight: Int,
        val pending: Boolean,
        val probed: Boolean,
        val running: Int,
        val quietFrames: Int,
        val progress: Int,
        val frame: Int,
    ) {
        val viewBottom: Int get() = viewTop + viewHeight

        /** The window resized the view to end exactly at the current reported bottom (possibly intermediate). */
        val resized: Boolean get() = viewBottom < decorHeight && viewBottom == decorHeight - bottomInset

        /** The view fills the decor, and the probe has heard the keyboard's insets animation end, or none. */
        val padded: Boolean get() = viewBottom == decorHeight && probed && running == 0 && quietFrames >= QUIET

        /** Consistent, not final: see the class description. */
        val settled: Boolean get() = !pending && composeHeight == viewHeight && (resized || padded)

        /** The same layout as [other], for measuring: the keyboard, the geometry and the animation's progress. */
        fun sameLayout(other: Reading): Boolean = keyboard == other.keyboard && bottomInset == other.bottomInset &&
            viewTop == other.viewTop && viewHeight == other.viewHeight && composeHeight == other.composeHeight &&
            progress == other.progress
    }

    /** Adds this helper's own probe to the shown activity, once per activity, before the keyboard can move. */
    fun install() {
        ui.runOnUiThread { probeOf(ui.activity) }
    }

    /** The layout now; the probe, if this activity has one, is asked to count the next frames. */
    fun read(): Reading = ui.runOnUiThread {
        val activity = ui.activity
        val decor = activity.window.decorView
        val view = composeView(activity)
        val root = view?.let(::rootOf)
        val at = IntArray(2).also { view?.getLocationInWindow(it) }
        val insets = ViewCompat.getRootWindowInsets(decor)
        val heard = probe?.takeIf { it.activity === activity }
        heard?.countFrames(QUIET + 1)
        Reading(
            keyboard = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true,
            decorHeight = decor.height,
            bottomInset = insets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
                ?.bottom ?: -1,
            viewTop = at[1],
            viewHeight = view?.height ?: -1,
            composeHeight = root?.semanticsOwner?.unmergedRootSemanticsNode?.size?.height ?: -1,
            pending = root?.hasPendingMeasureOrLayout ?: true,
            probed = heard != null,
            running = heard?.running ?: 0,
            quietFrames = heard?.quiet ?: 0,
            progress = heard?.progress ?: 0,
            frame = heard?.frames ?: 0,
        )
    }

    private fun probeOf(activity: Activity): Probe =
        probe?.takeIf { it.activity === activity } ?: Probe(activity).also { probe = it }

    private fun composeView(activity: Activity): ComposeView? {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        return (0 until content.childCount).map(content::getChildAt).filterIsInstance<ComposeView>().firstOrNull()
    }

    private fun rootOf(view: ViewGroup): ViewRootForTest? =
        (0 until view.childCount).map(view::getChildAt).filterIsInstance<ViewRootForTest>().firstOrNull()

    /** The helper's own passive listener to the keyboard's insets animation; its state lives on the main thread. */
    private class Probe(val activity: Activity) {
        var running = 0
        var progress = 0
        var frames = 0
        private var movedAt = 0
        private var ticksLeft = 0
        private var ticking = false
        private val choreographer = Choreographer.getInstance()

        /** Frames counted since the keyboard's insets last started, moved or ended. */
        val quiet: Int get() = frames - movedAt

        private val tick = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                frames++
                ticksLeft--
                if (ticksLeft > 0) choreographer.postFrameCallback(this) else ticking = false
            }
        }

        private val heard = object : WindowInsetsAnimationCompat.Callback(
            WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onStart(animation: WindowInsetsAnimationCompat,
                bounds: WindowInsetsAnimationCompat.BoundsCompat): WindowInsetsAnimationCompat.BoundsCompat {
                if (animation.ime()) running++
                movedAt = frames
                return bounds
            }

            override fun onProgress(insets: WindowInsetsCompat,
                runningAnimations: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat {
                if (runningAnimations.any { it.ime() }) {
                    progress++
                    movedAt = frames
                }
                return insets
            }

            override fun onEnd(animation: WindowInsetsAnimationCompat) {
                if (animation.ime()) running = (running - 1).coerceAtLeast(0)
                movedAt = frames
            }
        }

        init {
            val view = View(activity).apply {
                visibility = View.INVISIBLE
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            ViewCompat.setWindowInsetsAnimationCallback(view, heard)
            activity.findViewById<ViewGroup>(android.R.id.content).addView(view, ViewGroup.LayoutParams(0, 0))
        }

        /** Counts at least the next [count] frames. */
        fun countFrames(count: Int) {
            ticksLeft = maxOf(ticksLeft, count)
            if (!ticking) {
                ticking = true
                choreographer.postFrameCallback(tick)
            }
        }

        private fun WindowInsetsAnimationCompat.ime() = (typeMask and WindowInsetsCompat.Type.ime()) != 0
    }

    companion object {
        /** Frames a reading must hold, and quiet frames after the keyboard's insets last moved (one per frame). */
        const val QUIET = 2
    }
}
