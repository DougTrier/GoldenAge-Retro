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
import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * A passive, bounded record of what Android did around the real on-screen keyboard (baseline 182, corrected in 182C1;
 * INV-307/329/330): the attached activity's window focus, each global layout that changed the keyboard's visibility,
 * its bottom inset or the root's size, the activity's lifecycle, and the test's own labelled user actions, each at a
 * monotonic time and tagged with its window's activity. It only listens: it never pumps a frame, forces a pre-draw,
 * redraws on a timer, shows or hides the keyboard, moves focus or retries anything. It keeps at most [records] records
 * and [bytes] UTF-8 bytes and counts what it dropped; a timeline that overflowed, was never attached, or watches a
 * retired, replaced or destroyed activity or a dead observer is unresolved, never a pass ([verdict]). Across a
 * recreation, [followNext] attaches to the new activity before its window's first layout, so nothing the new window
 * shows is missed, and [transition] tells the new window's keyboard apart from the old one's, or says it cannot. A
 * failure inside [diagnosed] is reported and then the same failure is thrown again; captured pixels are always
 * recycled ([writePixels]).
 */
internal class ImeTimeline(private val records: Int = RECORDS, private val bytes: Int = BYTES) {
    /** One observation: when, what, what was seen, the keyboard's visibility if read, and whose window it was. */
    data class Record(val nanos: Long, val kind: String, val detail: String, val ime: Boolean? = null,
        val owner: Int? = null)

    /** Whether the timeline can be read as a whole account of what happened. */
    enum class Verdict { COMPLETE, MISSING, STALE, OVERFLOW }

    /**
     * What a recreated activity's window showed: no keyboard (genuine readings, none shown); a keyboard of its own; a
     * keyboard that, after the old window had one or was never read, showed and then closed, which passive
     * observation cannot tell from the old one closing; no window reading at all; or readings that were all null
     * (182C2: missing data never counts as closed).
     */
    enum class Transition { NONE_SHOWN, OPENED_IN_NEW, UNRESOLVED_CARRIED, NOT_OBSERVED, NO_READING }

    private class Attachment(
        val activity: Activity,
        val view: View,
        var observer: ViewTreeObserver,
        val layout: ViewTreeObserver.OnGlobalLayoutListener,
        val focus: ViewTreeObserver.OnWindowFocusChangeListener,
        val lifecycle: LifecycleEventObserver,
    ) {
        /** The pending own handoff to the live window observer (182C2), until Android attaches the view. */
        var handoff: View.OnAttachStateChangeListener? = null
    }

    private val lock = Any()
    private val kept = ArrayList<Record>()
    private var used = 0
    private var attachment: Attachment? = null
    private var everAttached = false
    private var follower: Pair<Application, Application.ActivityLifecycleCallbacks>? = null

    /** How many global layouts the attached listener has seen, recorded or not (passive). */
    val layouts = AtomicInteger()

    /** How many records the caps refused. */
    var dropped = 0
        private set

    /** Records [kind] and [detail] unless a cap is reached, which is counted instead. */
    fun record(kind: String, detail: String, ime: Boolean? = null, owner: Int? = null) {
        val size = (kind + detail).toByteArray(Charsets.UTF_8).size
        synchronized(lock) {
            if (kept.size >= records || used + size > bytes) {
                dropped++
                return
            }
            used += size
            kept.add(Record(SystemClock.elapsedRealtimeNanos(), kind, detail, ime, owner))
        }
    }

    /** A labelled user action or moment; returns its position, from which [openings] counts. */
    fun mark(label: String): Int = synchronized(lock) {
        record("mark", label)
        kept.size
    }

    /** Every record kept, in order. */
    fun all(): List<Record> = synchronized(lock) { kept.toList() }

    /**
     * How many times the keyboard went from not shown to shown in layout records after position [from]; the
     * visibility before [from] is the starting point.
     */
    fun openings(from: Int): Int = synchronized(lock) {
        var last = kept.take(from).lastOrNull { it.ime != null }?.ime
        var count = 0
        kept.drop(from).forEach { record ->
            val ime = record.ime ?: return@forEach
            if (ime && last != true) count++
            last = ime
        }
        count
    }

    /**
     * What the window of activity [new] showed after position [from], given activity [old]'s last reading (see
     * [Transition]).
     */
    fun transition(from: Int, old: Int, new: Int): Transition = synchronized(lock) {
        val window = kept.drop(from).filter { it.owner == new && it.kind in READINGS }
        val fresh = window.filter { it.ime != null }
        val before = kept.lastOrNull { it.owner == old && it.ime != null }?.ime
        when {
            window.isEmpty() -> Transition.NOT_OBSERVED
            fresh.isEmpty() -> Transition.NO_READING
            fresh.none { it.ime == true } -> Transition.NONE_SHOWN
            before != false && fresh.last().ime == false -> Transition.UNRESOLVED_CARRIED
            else -> Transition.OPENED_IN_NEW
        }
    }

    /**
     * Attaches to [activity]'s lifecycle and to [view]'s window (the decor view unless a case names its own view),
     * retiring any earlier attachment first. With [handoff] (182C2), a view not yet in its window is followed through
     * Android's own attach to the live observer its listeners are merged into ([awaitHandoff]). Main thread only.
     */
    fun attachTo(activity: Activity, view: View = activity.window.decorView, handoff: Boolean = false) {
        retire()
        val identity = identity(activity)
        var last: String? = null
        val layout = ViewTreeObserver.OnGlobalLayoutListener {
            layouts.incrementAndGet()
            val now = imeState(view)
            if (now != last) {
                last = now
                record("layout", "activity $identity $now", imeShown(view), identity)
            }
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener {
            record("window-focus", "activity $identity $it", owner = identity)
        }
        val lifecycle = LifecycleEventObserver { _, event ->
            record("lifecycle", "activity $identity $event", owner = identity)
        }
        val observer = view.viewTreeObserver
        observer.addOnGlobalLayoutListener(layout)
        observer.addOnWindowFocusChangeListener(focus)
        (activity as? LifecycleOwner)?.lifecycle?.addObserver(lifecycle)
        val made = Attachment(activity, view, observer, layout, focus, lifecycle)
        synchronized(lock) {
            attachment = made
            everAttached = true
        }
        if (handoff && !view.isAttachedToWindow) awaitHandoff(made, identity)
        if (handoff && view.isAttachedToWindow && observer.isAlive) {
            record("observer-ready", "activity $identity already attached live observer " +
                System.identityHashCode(observer), owner = identity)
        }
        record("attach", "activity $identity ${imeState(view)} window-focus ${view.hasWindowFocus()} " +
            "attached ${view.isAttachedToWindow} observer ${System.identityHashCode(observer)}",
            imeShown(view), identity)
    }

    /**
     * At Android's own attach of [made]'s view (after `ViewTreeObserver.merge` moved its listeners into the window's
     * observer and killed the floating one, before the window's first layout): the attachment moves to the live
     * observer only when it is still current, its floating observer is now dead and the view's observer is another,
     * live one. Anything else is recorded as refused and the attachment stays stale. The callback removes itself.
     */
    private fun awaitHandoff(made: Attachment, identity: Int) {
        val floating = made.observer
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                val live = v.viewTreeObserver
                val verified = synchronized(lock) {
                    made.handoff = null
                    val ok = attachment === made && made.observer === floating && !floating.isAlive &&
                        live.isAlive && live !== floating
                    if (ok) made.observer = live
                    ok
                }
                val pair = "${System.identityHashCode(floating)} to ${System.identityHashCode(live)}"
                if (verified) record("handoff", "activity $identity observer $pair", owner = identity)
                else record("handoff refused", "activity $identity observer $pair, floating alive " +
                    "${floating.isAlive}, live alive ${live.isAlive}", owner = identity)
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        made.handoff = listener
        made.view.addOnAttachStateChangeListener(listener)
    }

    /**
     * Removes exactly the listeners [attachTo] added, from the observer they were added to while it lives, else from
     * the view's live observer they were merged into; a window with no live observer is recorded, never assumed.
     * Stops any [followNext]. Main thread.
     */
    fun retire() {
        unfollow()
        val gone = synchronized(lock) { attachment.also { attachment = null } } ?: return
        gone.handoff?.let { gone.view.removeOnAttachStateChangeListener(it) }
        val who = identity(gone.activity)
        val live = when {
            gone.observer.isAlive -> gone.observer
            gone.view.isAttachedToWindow && gone.view.viewTreeObserver.isAlive -> gone.view.viewTreeObserver
            else -> null
        }
        if (live == null) {
            record("retire", "activity $who no live window observer")
        } else {
            live.removeOnGlobalLayoutListener(gone.layout)
            live.removeOnWindowFocusChangeListener(gone.focus)
            record("retire", "activity $who listeners removed from the " +
                if (live === gone.observer) "attached observer" else "live window observer")
        }
        (gone.activity as? LifecycleOwner)?.lifecycle?.removeObserver(gone.lifecycle)
    }

    /**
     * Before a recreation: the next activity of [previous]'s class created in [application] is attached from its
     * post-create, before its window's first layout. Retiring stops the watch.
     */
    fun followNext(application: Application, previous: Activity) {
        unfollow()
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity !== previous && activity.javaClass == previous.javaClass) {
                    attachTo(activity, handoff = true)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        synchronized(lock) { follower = application to callbacks }
        record("follow", "watching for the activity after ${identity(previous)}")
    }

    private fun unfollow() {
        val watch = synchronized(lock) { follower.also { follower = null } } ?: return
        watch.first.unregisterActivityLifecycleCallbacks(watch.second)
    }

    /** Whether this timeline is a whole account of [current] (see [Verdict]). */
    fun verdict(current: Activity?): Verdict = synchronized(lock) {
        val attached = attachment
        when {
            dropped > 0 -> Verdict.OVERFLOW
            !everAttached -> Verdict.MISSING
            attached == null || current == null || attached.activity !== current -> Verdict.STALE
            attached.activity.isDestroyed -> Verdict.STALE
            !attached.observer.isAlive -> Verdict.STALE
            else -> Verdict.COMPLETE
        }
    }

    /**
     * Runs [block]; if it fails, reports the failure, [observe]'s description of the moment and this timeline (then,
     * when asked for, one late observation and the native pixels), and throws the same failure again. A diagnosis that
     * itself fails is reported and never replaces the original failure.
     */
    fun <T> diagnosed(what: String, observe: () -> String, block: () -> T): T = try {
        block()
    } catch (failure: Throwable) {
        report(what, failure, observe)
        throw failure
    }

    private fun report(what: String, failure: Throwable, observe: () -> String) {
        try {
            println("$TAG $what failed: ${failure.javaClass.name}: ${failure.message}")
            println("$TAG at failure: ${observe()}")
            dump()
            if (argument(LATE)) {
                SystemClock.sleep(LATE_MS)
                println("$TAG late observation, $LATE_MS ms after the failure, no credit: ${observe()}")
            }
            if (argument(CAPTURE)) capture(what)
        } catch (problem: Throwable) {
            println("$TAG the diagnosis itself failed (${problem.javaClass.name}: ${problem.message}); " +
                "the original failure stands")
        }
    }

    /** Prints every record, relative to the first, then the caps and drops. */
    fun dump() {
        val all = all()
        val start = all.firstOrNull()?.nanos ?: 0L
        all.forEach { println("$TAG +${(it.nanos - start) / NANOS_PER_MS} ms ${it.kind}: ${it.detail}") }
        println("$TAG ${all.size}/$records records, $used/$bytes bytes, $dropped dropped")
    }

    private fun capture(what: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val pixels = instrumentation.uiAutomation.takeScreenshot()
        if (pixels == null) {
            println("$TAG native pixels unavailable")
            return
        }
        val name = "ime182-" + what.filter { it.isLetterOrDigit() }.take(NAME_CHARS) + ".png"
        val file = File(instrumentation.targetContext.cacheDir, name)
        println("$TAG native pixels $name written: ${writePixels(pixels) { file.outputStream() }}")
    }

    /**
     * Writes [pixels] as PNG to the stream [open] gives and recycles them on every path: opening, writing, compressing
     * or closing failing included. Returns what compression reported.
     */
    fun writePixels(pixels: Bitmap, open: () -> OutputStream): Boolean = try {
        open().use { pixels.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    } finally {
        pixels.recycle()
    }

    companion object {
        const val RECORDS = 512
        const val BYTES = 64 * 1024
        const val TAG = "182 timeline"
        const val LATE = "imeLateObservation"
        const val CAPTURE = "imeTimelineCapture"
        const val LATE_MS = 1_500L
        private const val NANOS_PER_MS = 1_000_000L
        private const val NAME_CHARS = 60
        private const val PNG_QUALITY = 100
        private val READINGS = setOf("attach", "layout")

        fun argument(name: String) = InstrumentationRegistry.getArguments().getString(name) == "true"

        fun identity(activity: Activity) = System.identityHashCode(activity)

        fun imeVisible(view: View): Boolean = imeShown(view) == true

        /** The keyboard's visibility in [view]'s root insets, or null while the window has none. */
        fun imeShown(view: View): Boolean? =
            ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime())

        fun imeState(view: View): String {
            val insets = ViewCompat.getRootWindowInsets(view)
            val bottom = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom
            val shown = insets?.isVisible(WindowInsetsCompat.Type.ime())
            return "ime $shown bottom $bottom root ${view.width}x${view.height}"
        }
    }
}
