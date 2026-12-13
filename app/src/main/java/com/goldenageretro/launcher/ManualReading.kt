/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView as revealInParent
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Where the reader was in the Manual, kept across activity recreation (baseline 171). Found on the emulator: the
 * restored position (141) was clamped to a first, transient measurement (a 672 px viewport with no insets yet, max 93)
 * before the final one (624 px, max 141) arrived, so the page came back short. The position wanted is therefore held
 * apart from the scroll until the first pre-draw after a real measurement, then applied once, clamped to that
 * measurement's range, and forgotten.
 */
internal class ManualReadingRestore(desired: Int) {
    private var pending: Int? = desired.coerceAtLeast(0)

    /** True once the position wanted has been applied, or given up for the reader's own scrolling. */
    val settled: Boolean get() = pending == null

    /** What to keep for the next recreation: the position still wanted, else where the reader is now. */
    fun saved(current: Int): Int = pending ?: current

    /**
     * At a pre-draw: the scroll change that puts the position wanted within the measured range, applied only once;
     * null while nothing is measured yet (no viewport, or no known range) or once settled.
     */
    fun settle(viewport: Int, max: Int, current: Int): Float? {
        val wanted = pending.takeIf { viewport > 0 && max != Int.MAX_VALUE }
        if (wanted != null) pending = null
        return wanted?.let { (it.coerceIn(0, max) - current).toFloat() }
    }

    /** The reader acted: their newer position wins, and nothing old is applied over it. */
    fun readerMoved() { pending = null }
}

/** The Manual page's scroll and the reading position it is to return to. */
internal class ManualReading(desired: Int, savedAbove: Int? = null) {
    val restore = ManualReadingRestore(desired)
    val scroll = ScrollState(desired)

    /** The scrolling viewport as last placed (baseline 178): measured topic anchors are taken against it. */
    var viewport: LayoutCoordinates? = null
        internal set

    // Snapshot state (baseline 178C2), so what waits for the anchor to settle hears when it does.
    private var pendingAnchorTarget by mutableStateOf<(() -> Int?)?>(null)

    /** Counts anchor requests, so a page that had settled listens for pre-draws again (baseline 178). */
    var anchorRequests by mutableIntStateOf(0)
        private set

    /** True while a remembered topic anchor still waits for its measured layout. */
    val anchorPending: Boolean get() = pendingAnchorTarget != null

    /** True once neither the saved position nor a requested anchor is left to apply. */
    val settled: Boolean get() = restore.settled && pendingAnchorTarget == null

    /**
     * Counts the reader's own intents (baselines 178C1, 178C2 and 180): press, wheel, key, and a scroll the page's own
     * scrollable is about to dispatch as user input or its fling. Each gives up anything old still waiting at once;
     * none is itself a place to remember (baseline 180: a press or key that moves nothing is not reading).
     */
    var intents by mutableIntStateOf(0)
        private set

    /**
     * Counts the reader's own consumed scrolling (baseline 180): a drag, fling, accessibility scroll action or focus
     * reveal the page's scrollable really moved by, outside the app's own scrolling, counted after the movement, so
     * the sample that sees a new count also sees its final position. A position is remembered only after this has
     * moved. A programmatic `scrollTo`/`animateScrollTo`, an applied anchor or restore, a delta at a bound that moves
     * nothing, and a press or key alone never count.
     */
    var moves by mutableIntStateOf(0)
        private set

    /** Open windows of the app's own scrolling (baseline 178C2): their user-input deltas are not the reader's. */
    private var ownScrollDepth = 0

    /**
     * Observes, never consumes (baselines 178C2 and 180): before a delta the page's scrollable dispatches as user input
     * (a drag, an accessibility scroll action, a focus reveal) or as a fling, the reader's intent; after it, what the
     * page really moved by is the reader's movement. The app's own scrolling is neither. Programmatic
     * `scrollTo`/`animateScrollTo` and an applied anchor never reach here.
     */
    val readerScroll = object : NestedScrollConnection {
        private var beforeDelta = -1

        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            beforeDelta = scroll.value
            if (reader(source) && available.y != 0f) readerMoved()
            return Offset.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            // A nested child or a fractional remainder can consume a delta at the edge while the
            // page stays put. Preserve the exact saved anchor until the reader moves the page.
            val after = scroll.value
            val stationaryEdge = beforeDelta == after && (after == 0 || after == scroll.maxValue)
            beforeDelta = -1
            val counted = reader(source) && consumed.y != 0f && !stationaryEdge
            if (counted) {
                // In scroll-value units (baseline 186): the page's nested-scroll offsets run opposite to its value.
                readerScrolled -= consumed.y
                moves++
            }
            if (consumed.y != 0f) observe { delta(-consumed.y, source, counted) }
            return Offset.Zero
        }

        private fun reader(source: NestedScrollSource) = ownScrollDepth == 0 &&
            (source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect)
    }

    /** Runs [block] as the app's own scrolling (main thread): its user-input deltas are not the reader's. */
    suspend fun <T> ours(block: suspend () -> T): T {
        ownScrollDepth++
        try {
            return block()
        } finally {
            ownScrollDepth--
        }
    }

    /** How one of the app's own reveals ended (baseline 186). */
    enum class Reveal {
        Done, Shown, Refused, Retired, Interrupted,

        /** The live target could not be made visible: nothing more moved, or the bound passed (baseline 186 C2). */
        Unreachable;

        /** The target ended as visible as it can be: revealed now, or already shown. */
        val visible: Boolean get() = this == Done || this == Shown
    }

    /** The app's own reveals asked for, in total (baseline 186). */
    var ownReveals = 0
        private set

    /** The app's own reveals moving the page now (baseline 186). */
    var revealing = 0
        private set

    /** How the last of the app's own reveals ended; null before the first. */
    var lastReveal: Reveal? = null
        private set

    /** The scroll value the app's own reveals moved the page by, in total (baseline 186): never the reader's. */
    var ownRevealed = 0f
        private set

    /** The scroll value the reader's own consumed scrolling moved the page by, in total (baseline 186). */
    var readerScrolled = 0f
        private set

    /** What the page shows above the reader's place (baseline 546): the place's captions under the search band. */
    val above = ManualAboveReader().apply { restoredFrom(savedAbove) }

    /**
     * The scroll value the page moved by to keep the text being read still, in total (baseline 546): the app's own
     * movement, never the reader's.
     */
    var heldStill = 0f
        private set

    /**
     * Keeps the text being read still (baseline 546): called by the page's own measurement, once its content and range
     * are measured and before the content is placed, so a caption appearing or leaving above the reader's place and
     * the page's matching movement are placed together and no frame shows the text moved. The movement is the app's
     * own: it bypasses nested scrolling, so it reaches neither [readerScroll] nor [moves] and is never remembered as
     * reading; it gives up nothing still waiting and never stops the reader's own scrolling. Nothing here is observed,
     * so a scroll never measures the page again.
     *
     * [before] is the scroll as the page's measurement began. The scroll's own measurement may already have moved it:
     * a caption leaving at the page's end shrinks the range, and the scroll clamps to the new end by itself. The page
     * moves only what is still missing to stand at [before] plus the shift, never the shift again (root's device
     * finding, baseline 546: the end came back 178 px short, the clamp and the shift both taken).
     */
    fun holdTextStill(before: Int) = Snapshot.withoutReadObservation {
        val shift = above.shift(before)
        if (shift != 0) {
            val missing = before + shift - scroll.value
            if (missing != 0) scroll.dispatchRawDelta(missing.toFloat())
            heldStill += scroll.value - before
        }
    }

    /** The scroll as it stands, read without observing it (the page's measurement must not re-run on a scroll). */
    fun scrollNow(): Int = Snapshot.withoutReadObservation { scroll.value }

    /** The platform's default reveal distance, as its own default bring-into-view uses it (baseline 186). */
    private val revealSpec = object : BringIntoViewSpec {}

    /**
     * The app's own reveal of a target (baseline 186; INV-20/21/91/96/129/332). [target] answers the target's bounds
     * against the page's viewport ([placed]), or null once it is detached or replaced. The page's own scroll moves
     * programmatically by the platform's default reveal distance, so none of it reaches [readerScroll]: every
     * nested-scroll delta stays the reader's from its first, with no window or flag to close. It runs at the default
     * priority, so any newer scroll (the reader's drag or wheel, an accessibility scroll, a key's focus reveal)
     * pre-empts it; it never starts while a scroll is in progress, so the reader wins a tie. A target already as
     * visible as it can be is [Reveal.Shown]; an unmeasured page or target is [Reveal.Refused]; a target detached at
     * any frame ends it before it moves again ([Reveal.Retired]); a cancellation is [Reveal.Interrupted] and rethrown.
     * [Reveal.Done] is certified on the live target's measured geometry (baseline 186 C2), and a live target the page
     * cannot bring into view ends [Reveal.Unreachable], never visible: nothing after it may focus or forward.
     */
    suspend fun reveal(target: () -> Rect?): Reveal {
        ownReveals++
        val distance = distanceTo(target())
        val outcome = when {
            distance == null -> Reveal.Refused
            abs(distance) <= REVEAL_THRESHOLD -> Reveal.Shown
            else -> moveBy(target)
        }
        lastReveal = outcome
        return outcome
    }

    /** The default reveal distance to [bounds]; null while the page or [bounds] is unmeasured or a scroll runs. */
    private fun distanceTo(bounds: Rect?): Float? {
        val height = scroll.viewportSize
        val measured = height > 0 && scroll.maxValue != Int.MAX_VALUE
        if (bounds == null || !measured || scroll.isScrollInProgress) return null
        return revealSpec.calculateScrollDistance(bounds.top, bounds.height, height.toFloat())
    }

    /**
     * The page's own programmatic reveal of the live [target] (baseline 186 C2). At every frame, the same target's
     * live bounds against the live page give the remaining default-spec distance, as the platform's own reveal
     * recomputes it after each frame. It ends [Reveal.Done] only once that remainder is within the platform's
     * threshold, measured on laid-out geometry; [Reveal.Retired] once the target is gone; and [Reveal.Unreachable]
     * when a step moves nothing more, the page is unmeasured, or [REVEAL_FRAMES] frames pass. Each eased step is a
     * fraction of the live remainder, at least a pixel and never more than the remainder; every pixel is the app's.
     */
    private suspend fun moveBy(target: () -> Rect?): Reveal {
        revealing++
        var outcome = Reveal.Unreachable
        try {
            scroll.scroll(MutatePriority.Default) {
                var frames = 0
                var ended: Reveal? = null
                while (ended == null && frames++ < REVEAL_FRAMES) {
                    withFrameNanos { }
                    // The same live target against the live page at every frame: never a plan made at the start.
                    val bounds = target()
                    val remaining = bounds?.let {
                        revealSpec.calculateScrollDistance(it.top, it.height, scroll.viewportSize.toFloat())
                    }
                    ended = settled(bounds, remaining) { scrollBy(it) }
                }
                outcome = ended ?: Reveal.Unreachable
            }
        } catch (cancelled: CancellationException) {
            lastReveal = Reveal.Interrupted
            throw cancelled
        } finally {
            revealing--
        }
        return outcome
    }

    /**
     * One frame of an own reveal (baseline 186 C2): its end, or null after [move] took one eased step toward the
     * live [remaining] distance (a fraction of it, at least a pixel, never more than it), counted as the app's own.
     */
    private fun settled(bounds: Rect?, remaining: Float?, move: (Float) -> Float): Reveal? = when {
        bounds == null -> Reveal.Retired
        remaining == null || scroll.viewportSize <= 0 -> Reveal.Unreachable
        abs(remaining) <= REVEAL_THRESHOLD -> Reveal.Done
        else -> {
            val eased = remaining * REVEAL_EASING
            val consumed = move(if (abs(eased) >= 1f) eased else remaining.coerceIn(-1f, 1f))
            ownRevealed += consumed
            if (consumed == 0f) Reveal.Unreachable else null
        }
    }

    /**
     * Told synchronously of each reader intent, before anything acts on it (baseline 178C1): the one authority that
     * makes a remembered place still being read obsolete. Set by the Manual's search while it is shown.
     */
    var onReader: (() -> Unit)? = null

    /**
     * Asks for a remembered topic anchor (baseline 178): [target] answers the scroll position wanted, from the topic's
     * real measured layout, or null while that layout is not measured yet. It is applied once, at a pre-draw after the
     * saved position, clamped only to that pre-draw's measured range; the reader's own input cancels it first.
     */
    fun requestAnchor(target: () -> Int?) {
        pendingAnchorTarget = target
        anchorRequests++
    }

    /**
     * The reader's intent: their newer position wins, and no older position, anchor or remembered place over it. It
     * is not itself a place to remember (baseline 180); only consumed movement is ([moves]).
     */
    fun readerMoved() {
        released()
        intents++
        onReader?.invoke()
    }

    /**
     * A passive observer of the page (baselines 188 and 188 C1): every nested-scroll delta the page really consumed,
     * the search band's focus changes and the viewport's height changes, each where the page already handles it.
     * Observation only, on the main thread; null unless a test diagnosis installs it. Every call is isolated
     * ([observe]): an observer's failure never reaches scrolling, focus or layout, and is counted in
     * [observerRefusals]. The app's own programmatic movement never reaches it, as it never reaches [readerScroll].
     */
    internal var observer: ManualReadingObserver? = null

    /** Observer calls that failed (baseline 188 C1): a failing observer is named, never silent. */
    var observerRefusals = 0
        internal set

    /** The viewport height last told to the observer, so only actual changes are told (baseline 188 C1). */
    internal var observedViewport = -1

    /**
     * The current pre-draw owner's request for one more draw (baseline 180), installed and removed only by that owner
     * ([SettleManualReading]); null when no owner listens. Never snapshot state: a measurement writes nothing that
     * composition reads.
     */
    internal var wake: (() -> Unit)? = null

    private var wakeAsked = false

    /**
     * A measurement the settling depends on arrived (the page's viewport, a topic, a result row or the article;
     * baseline 180). While something is still to apply, asks the current owner for one more pre-draw, at most once
     * per pre-draw: a measurement placed after the last pre-draw otherwise waits for a draw nothing requests.
     */
    fun measured() {
        val owner = wake
        if (settled || wakeAsked || owner == null) return
        wakeAsked = true
        owner()
    }

    /**
     * A scroll is under way, whoever started it (171; baseline 178C2): the position still wanted and any anchor are
     * given up, so nothing old is applied over it, but this is not evidence of the reader.
     */
    fun released() {
        restore.readerMoved()
        above.forgetRestored()
        pendingAnchorTarget = null
    }

    /**
     * At a pre-draw: a scroll already under way is the reader's (nothing old is applied over it); otherwise applies
     * the position wanted once the page is measured, then any requested anchor. True once there is nothing left to do.
     */
    fun preDraw(): Boolean {
        wakeAsked = false
        if (scroll.isScrollInProgress) released()
        val change = restore.settle(scroll.viewportSize, scroll.maxValue, scroll.value)
        val target = pendingAnchorTarget
        val measured = scroll.viewportSize > 0 && scroll.maxValue != Int.MAX_VALUE
        // These coordinates were placed at the current scroll, before raw restore or caption compensation moves it.
        val wanted = if (restore.settled && target != null && measured) target() else null
        if (change != null && change != 0f) scroll.dispatchRawDelta(change)
        // A restored place, once the captions are placed: the text returns where it was saved (October 14).
        if (restore.settled) {
            val before = scroll.value
            val restored = above.takeRestored(before)
            if (restored != 0) {
                scroll.dispatchRawDelta(restored.toFloat())
                heldStill += scroll.value - before
            }
        }
        if (restore.settled) applyAnchor(wanted)
        return settled
    }

    private fun applyAnchor(wanted: Int?) {
        if (wanted != null) {
            pendingAnchorTarget = null
            val delta = (wanted.coerceIn(0, scroll.maxValue) - scroll.value).toFloat()
            if (delta != 0f) scroll.dispatchRawDelta(delta)
        }
    }

    companion object {
        /** The platform's own bring-into-view threshold (ContentInViewNode's MinScrollThreshold, 1.12.1). */
        private const val REVEAL_THRESHOLD = 0.5f

        /** At most this many frames for one own reveal (two seconds at 60 Hz), then [Reveal.Unreachable]. */
        private const val REVEAL_FRAMES = 120

        /** The fraction of the live remainder an own reveal moves each frame. */
        private const val REVEAL_EASING = 0.35f

        /** The place and the captions' height it was taken with (October 14), so a restore can return the text. */
        val Saver = Saver<ManualReading, IntArray>(
            save = { intArrayOf(it.restore.saved(it.scroll.value), it.above.heightToSave()) },
            restore = { ManualReading(it[0], it.getOrNull(1)) },
        )
    }
}

/**
 * A passive observer of the Manual page (baseline 188 C1): what the page already handles, told as it happens, on the
 * main thread. Every method defaults to nothing; nothing it does can change the page ([observe] isolates it).
 */
internal interface ManualReadingObserver {
    /** A nested-scroll delta the page consumed, in scroll-value units, with its source and whether it was counted. */
    fun delta(amount: Float, source: NestedScrollSource, counted: Boolean) = Unit

    /** The search band's [role] ("host" or "field") gained or lost focus. */
    fun focus(role: String, focused: Boolean) = Unit

    /** The page's viewport height changed to [height]. */
    fun viewport(height: Int) = Unit
}

/**
 * Tells the page's observer, if any (baseline 188 C1): the call is isolated, so an observer's failure never reaches
 * scrolling, focus or layout; each failure is counted in [ManualReading.observerRefusals] instead.
 */
internal fun ManualReading.observe(call: ManualReadingObserver.() -> Unit) {
    val current = observer ?: return
    if (runCatching { current.call() }.isFailure) observerRefusals++
}

/**
 * [local], given in [coordinates], against the page's own viewport (baseline 186); null unless the page and
 * [coordinates] are both attached.
 */
internal fun ManualReading.placed(coordinates: LayoutCoordinates, local: Rect): Rect? {
    val page = viewport?.takeIf { it.isAttached && coordinates.isAttached } ?: return null
    return local.translate(page.localPositionOf(coordinates, Offset.Zero))
}

/**
 * What of [local], given in [coordinates], the page's viewport shows, back in [coordinates] (baseline 186); null when
 * nothing of it is shown or either is detached.
 */
internal fun ManualReading.shown(coordinates: LayoutCoordinates, local: Rect): Rect? {
    val page = viewport?.takeIf { it.isAttached && coordinates.isAttached } ?: return null
    val offset = page.localPositionOf(coordinates, Offset.Zero)
    val inPage = local.translate(offset).intersect(Rect(Offset.Zero, page.size.toSize()))
    return inPage.takeUnless { it.isEmpty }?.translate(-offset)
}

/** The Manual page's reading position, saved with the activity and restored at the page's first measured draw. */
@Composable
internal fun rememberManualReading(): ManualReading {
    val reading = rememberSaveable(saver = ManualReading.Saver) { ManualReading(0) }
    SettleManualReading(reading)
    return reading
}

/**
 * The Manual page's scrolling, with the reader's own touches and keys noticed first; see [readerIntent]. Around the
 * scroll, the page's own measurement keeps the text being read still when a caption above it appears or leaves
 * ([ManualReading.holdTextStill], baseline 546): the scroll's range is this measurement's, and the content is placed
 * after the page moved.
 */
internal fun Modifier.manualReading(reading: ManualReading): Modifier =
    readerIntent(reading).nestedScroll(reading.readerScroll).onGloballyPositioned {
        reading.viewport = it
        val height = it.size.height
        if (height != reading.observedViewport) {
            reading.observedViewport = height
            reading.observe { viewport(height) }
        }
        reading.measured()
    }.layout { measurable, constraints ->
        val before = reading.scrollNow()
        val page = measurable.measure(constraints)
        reading.holdTextStill(before)
        layout(page.width, page.height) { page.place(0, 0) }
    }.fadeWhenMoreBelow(reading.scroll).verticalScroll(reading.scroll)

/**
 * Notices the reader's own press, wheel or key on the Manual page before anything acts on it, and gives up the
 * position still wanted, so a completed newer input is never overwritten. It only watches: nothing is consumed,
 * changed or redirected.
 */
internal fun Modifier.readerIntent(reading: ManualReading): Modifier = pointerInput(reading) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressOrWheel = event.type == PointerEventType.Press || event.type == PointerEventType.Scroll
            if (pressOrWheel) reading.readerMoved()
        }
    }
}.onPreviewKeyEvent { event ->
    if (event.type == KeyEventType.KeyDown) reading.readerMoved()
    false
}

/**
 * While [reading] still waits, listens for pre-draws on the observer it registered with (only during the Manual's
 * lifetime), applies the position at the first measured one and stops listening; stops at once on detach, on
 * disposal and when the reader acts. A listener already retired never acts, even if a queued pre-draw still calls it.
 */
@Composable
internal fun SettleManualReading(reading: ManualReading) {
    val view = LocalView.current
    DisposableEffect(view, reading, reading.anchorRequests) {
        val listening = PreDrawListening(view, reading)
        listening.start()
        onDispose { listening.retire() }
    }
    LaunchedEffect(reading) {
        snapshotFlow { reading.scroll.isScrollInProgress }.first { it }
        reading.released()
    }
}

/**
 * One owner's pre-draw listener on [view], removed from the very observer it was added to. While it listens it owns
 * [ManualReading.wake] (baseline 180): one invalidate of its own view, never after it retired.
 */
private class PreDrawListening(private val view: View, private val reading: ManualReading) :
    ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private var retired = reading.settled
    private var registered: ViewTreeObserver? = null
    private val wakeup: () -> Unit = { if (!retired) view.invalidate() }

    fun start() {
        if (retired) return
        registered = view.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        view.addOnAttachStateChangeListener(this)
        reading.wake = wakeup
        // The request itself is an event (baseline 180): an idle page that changes nothing visible still gets one
        // pre-draw to apply it, never more than one per request.
        wakeup()
    }

    override fun onPreDraw(): Boolean {
        if (!retired && reading.preDraw()) retire()
        return true
    }

    override fun onViewAttachedToWindow(attached: View) = Unit

    override fun onViewDetachedFromWindow(detached: View) = retire()

    /** Never acts again; removed from the observer it registered with, and from the view's current one. */
    fun retire() {
        retired = true
        if (reading.wake === wakeup) reading.wake = null
        view.removeOnAttachStateChangeListener(this)
        registered?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        view.viewTreeObserver.takeIf { it.isAlive && it !== registered }?.removeOnPreDrawListener(this)
        registered = null
    }
}

/**
 * Around the Manual's own search field (baseline 186): the field's own bring-into-view requests (Compose brings a
 * focused field's cursor into view when its text changes, and its selection when it gains focus) move the page as the
 * app's own reveal ([ManualReading.reveal]), never as the reader's scrolling. Each request is one whole lifetime in
 * this node's own scope (baseline 186 C1): its wait for the older request to end, its page reveal and its suspended
 * forwarding to the parent. Its owner and identity are taken before anything suspends, and checked again at every
 * step; a newer request retires the older one at once, another page's reading retires it, and detaching the field
 * cancels it, at whichever step it is. Only after a visible own reveal, with the node and the field still attached
 * and the request still current, is it passed up, as [BringIntoViewModifierNode] requires, for what the page shows
 * of the field: the page itself has nothing left to move, and no null bound ever stands for a detached field.
 */
internal fun Modifier.manualOwnReveal(reading: ManualReading): Modifier = this then ManualOwnRevealElement(reading)

private data class ManualOwnRevealElement(val reading: ManualReading) : ModifierNodeElement<ManualOwnRevealNode>() {
    override fun create() = ManualOwnRevealNode(reading)

    override fun update(node: ManualOwnRevealNode) = node.replace(reading)
}

private class ManualOwnRevealNode(private var reading: ManualReading) : Modifier.Node(), BringIntoViewModifierNode {
    /** The one whole request this node owns now (baseline 186 C1): its wait, its page reveal and its forwarding. */
    private var current: Job? = null

    /** That request's identity: replaced, before anything suspends, by a newer request or another reading. */
    private var token = Any()

    /** Another page's reading takes over (baseline 186 C1): the whole request of the old one is retired. */
    fun replace(next: ManualReading) {
        if (next === reading) return
        token = Any()
        current?.cancel()
        reading = next
    }

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        if (!isAttached || !childCoordinates.isAttached) return
        // Owner, identity and the older request are all taken before anything suspends; the older is retired now.
        val owner = reading
        val mine = Any().also { token = it }
        val older = current?.also { it.cancel() }
        val request = coroutineScope.launch {
            older?.join()
            val outcome = owner.reveal {
                if (owns(mine, owner)) boundsProvider()?.let { owner.placed(childCoordinates, it) } else null
            }
            if (outcome.visible && owns(mine, owner)) passUp(mine, owner, childCoordinates, boundsProvider)
        }
        current = request
        try {
            request.join()
        } catch (cancelled: CancellationException) {
            request.cancel()
            throw cancelled
        } finally {
            if (current === request) current = null
        }
        if (request.isCancelled) throw CancellationException("the field's reveal request was retired")
    }

    /** [mine] is still this attached node's request, for the very [owner] it began with (baseline 186 C1). */
    private fun owns(mine: Any, owner: ManualReading) = isAttached && token === mine && reading === owner

    /**
     * The request passed up (baseline 186 C3), its geometry read live on every call the ancestor makes, which may come
     * at any later time and repeatedly: the original child's current bounds in this node, clipped to [owner]'s page,
     * while this very request is current and the child attached. The forward starts only when the first read finds
     * the child. The read that finds it gone, or the request no longer current, retires the forward synchronously, in
     * that very call, and answers the child's last measured geometry: never null, because the public forwarding
     * stands this whole node in for a null answer while the node stays attached.
     */
    private suspend fun passUp(mine: Any, owner: ManualReading, child: LayoutCoordinates, boundsProvider: () -> Rect?) {
        var last = liveShown(mine, owner, child, boundsProvider) ?: return
        var forward: Job? = null
        var retired = false
        val live = {
            val now = liveShown(mine, owner, child, boundsProvider)
            if (now == null && !retired) {
                retired = true
                forward?.cancel()
            }
            (now ?: last).also { last = it }
        }
        kotlinx.coroutines.coroutineScope {
            forward = launch { revealInParent(live) }
            forward.join()
        }
        if (retired) throw CancellationException("the field's child left, or its request was retired, mid-forward")
    }

    /** What [owner]'s page shows of the original [child] now, in this node; null unless [mine] is still current. */
    private fun liveShown(mine: Any, owner: ManualReading, child: LayoutCoordinates,
        boundsProvider: () -> Rect?): Rect? {
        if (!owns(mine, owner) || !child.isAttached) return null
        val ours = requireLayoutCoordinates()
        return boundsProvider()?.translate(ours.localPositionOf(child, Offset.Zero))?.let { owner.shown(ours, it) }
    }
}

/**
 * One shown list's rows (baseline 186 C1): each row's own placed coordinates and focus requester, for this list only.
 * Retired, synchronously, when the list is replaced or leaves; a Back reveal begun on it then never moves, retargets
 * or focuses again, not even onto a same-ID row of the replacement list. A row's own layout movement within this
 * list is still read live.
 */
internal class ManualListGeneration {
    private val rows = mutableMapOf<String, LayoutCoordinates>()
    private val focus = mutableMapOf<String, FocusRequester>()
    private val bringers = mutableMapOf<String, BringIntoViewRequester>()

    /** True once this list was replaced or left. */
    var retired = false
        private set

    fun requester(id: String): FocusRequester = focus.getOrPut(id) { FocusRequester() }

    /** [id]'s own reveal through every scrolling container above the page (INV-846). */
    fun bringer(id: String): BringIntoViewRequester = bringers.getOrPut(id) { BringIntoViewRequester() }

    fun place(id: String, coordinates: LayoutCoordinates) {
        rows[id] = coordinates
    }

    fun retire() {
        retired = true
    }

    /** [id]'s whole bounds against [reading]'s page, read live; null once retired, unplaced or detached. */
    fun target(reading: ManualReading, id: String): Rect? =
        rows[id]?.takeUnless { retired }?.let { reading.placed(it, Rect(Offset.Zero, it.size.toSize())) }
}

/** The generation of the list showing [ids] (baseline 186 C1): a new one per list, each retired as it is replaced. */
@Composable
internal fun rememberManualListGeneration(ids: List<String>): ManualListGeneration {
    val list = remember(ids) { ManualListGeneration() }
    DisposableEffect(list) { onDispose { list.retire() } }
    return list
}

/** One row of [list] (baseline 186 C1): that list's own focus requester and placed coordinates for [id]. */
internal fun Modifier.manualListRow(list: ManualListGeneration, id: String,
    measured: (LayoutCoordinates) -> Unit = {}): Modifier =
    focusRequester(list.requester(id)).bringIntoViewRequester(list.bringer(id)).onGloballyPositioned {
        list.place(id, it)
        measured(it)
    }

/**
 * The app's own reveal of [list]'s row [id] (baseline 186 C1), then its focus, through that same list's requester and
 * only while that list is still live and the row ended as visible as it can be.
 */
internal suspend fun ManualReading.revealSelected(list: ManualListGeneration, id: String): ManualReading.Reveal {
    val revealed = reveal { list.target(this, id) }
    if (revealed.visible && !list.retired) {
        // The page has shown the row; a stack scrolling around the whole Manual (a tight window, ManualViewport945)
        // may still hold it out of sight, and focus alone never scrolls it there in touch mode (INV-846, QA-01.08,
        // 2026-11-06: at 1080 x 990 the row just read stood below the stack's viewport after Back).
        list.bringer(id).bringIntoView()
        if (!list.retired) runCatching { list.requester(id).requestFocus() }
    }
    return revealed
}
