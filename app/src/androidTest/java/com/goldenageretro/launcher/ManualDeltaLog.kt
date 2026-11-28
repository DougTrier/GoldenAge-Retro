/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry

/**
 * A passive, bounded account of the Manual page (baselines 188, 188 C1 and 188 C2; INV-20/21/91/96/329/330), heard
 * through [ManualReading.observer]: every consumed nested-scroll delta (amount, source, counted), the search band's
 * focus changes ("host" or "field"), the viewport's actual height changes, and named phase marks, each with the
 * page's state at that moment (intents, moves, value, scroll in progress, own reveals and the last outcome, viewport,
 * keyboard, anchor pending) and the owner's identity. At most [LIMIT] entries, the rest counted.
 *
 * It binds the ORDER of these events, not a producer: a host focus gained before counted deltas with no reader intent
 * is consistent with the host's own reveal, a viewport shrink before them with focused-child tracking, deltas before
 * the press's intent with its scroll-to; no public API names the platform's reveal request, so that ambiguity stays.
 *
 * Ownership is exact: [attach] installs one observer on the owner present then and remembers both; [detach] retires it
 * from that owner, only if it is still ours, before it reads anything else, and names a newer observer or a changed
 * owner instead of clearing. Every main-thread action is guarded inside the posted action itself (a failure there
 * would otherwise be thrown on the main thread, not to this caller), and every state read is guarded; each refusal is
 * kept for the whole account, so once anything was unreadable, refused or seen displaced the account says partial.
 * Displacement is only seen at the log's own observations (attach, marks, detach, the report): one made and undone
 * entirely between them cannot be excluded, and the account says so. [diagnosed] prints the account only when the case
 * fails, before the case's own cleanup, through [printer]; a print failure, even its fallback's, is kept suppressed on
 * the very same primary failure (never that failure on itself), which is then thrown.
 */
internal class ManualDeltaLog(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val reading: () -> ManualReading?,
    private val printer: (String) -> Unit = ::println,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val account = ManualDeltaAccount(LIMIT)
    private val start = SystemClock.uptimeMillis()
    @Volatile private var installed: Pair<ManualReading, ManualReadingObserver>? = null
    @Volatile private var refusalsAtAttach = 0

    /** Installs one observer on the owner shown now (main thread); a refusal is kept and the account partial. */
    fun attach() = onMain("attach") {
        val owner = reading()
        if (owner == null) {
            account.refuse(NO_PAGE)
            record(NO_PAGE)
        } else {
            val heard = Heard(owner)
            if (owner.observer != null) record("attach: replaced an observer already on owner ${identity(owner)}")
            owner.observer = heard
            refusalsAtAttach = owner.observerRefusals
            installed = owner to heard
            account.attachedNow()
            record("attached to owner ${identity(owner)}")
        }
    }

    /** A named phase, with the installed owner's state, naming a displacement or a different current owner. */
    fun mark(phase: String) = onMain("mark") {
        val owner = installed?.first
        seenDisplaced("mark '$phase'")
        val now = reading()
        val changed = if (now !== owner) " (current owner now ${now?.let { identity(it) } ?: "none"})" else ""
        record("mark '$phase' ${owner?.let { state(it) } ?: "no installed owner"}$changed")
    }

    /** Retires our observer from the very owner it was installed on, only while still ours, before anything else. */
    fun detach() = onMain("detach") {
        val (owner, heard) = installed ?: return@onMain
        if (owner.observer === heard) {
            owner.observer = null
        } else {
            seenDisplaced("detach")
            record("detach: a newer observer is installed on owner ${identity(owner)}; left in place")
        }
        installed = null
        if (reading() !== owner) record("detach: the current owner is no longer the installed one")
    }

    /** complete as observed, or partial with why; both say what the observations cannot exclude. */
    fun coverage(): String {
        val owner = installed?.first
        seenDisplaced("report")
        val refusedCalls = owner?.observerRefusals?.minus(refusalsAtAttach) ?: 0
        if (refusedCalls > 0) {
            account.refuse("observer calls refused since attach")
            record("$refusedCalls observer calls refused since attach (seen at report)")
        }
        val reasons = account.reasons()
        return if (reasons.isEmpty() && account.attached) "complete as observed; $BETWEEN"
        else "partial (${reasons.joinToString()}); $BETWEEN"
    }

    /** [block]; on its failure the account is printed before cleanup and the very same failure thrown. */
    fun <T> diagnosed(method: String, block: () -> T): T {
        var primary: Throwable? = null
        try {
            return block()
        } catch (failure: Throwable) {
            primary = failure
            report(method, failure)
            throw failure
        } finally {
            runCatching { detach() }.onFailure { problem -> primary?.keep(problem) }
        }
    }

    private fun report(method: String, failure: Throwable) {
        runCatching {
            val coverage = coverage()
            val (seen, dropped) = account.entries()
            printer("$TAG $method failed; $coverage; ${seen.size}/$LIMIT entries, $dropped dropped:")
            seen.forEach { printer("$TAG $it") }
        }.onFailure { problem ->
            failure.keep(problem)
            runCatching { printer("$TAG the account itself failed; the original failure stands") }
                .onFailure { failure.keep(it) }
        }
    }

    /** Notes, for the whole account, that the installed owner's observer is not ours at this observation. */
    private fun seenDisplaced(where: String) {
        val (owner, heard) = installed ?: return
        if (owner.observer !== heard) {
            account.refuse(DISPLACED)
            record("$DISPLACED (seen at $where)")
        }
    }

    private inner class Heard(private val owner: ManualReading) : ManualReadingObserver {
        override fun delta(amount: Float, source: NestedScrollSource, counted: Boolean) =
            record("delta $amount ${sourceName(source)} counted=$counted ${state(owner)}")

        override fun focus(role: String, focused: Boolean) =
            record("focus $role ${if (focused) "gained" else "lost"} ${state(owner)}")

        override fun viewport(height: Int) = record("viewport height $height ${state(owner)}")
    }

    /** [action] on the main thread, guarded inside the posted action itself, where its failure would be thrown. */
    private fun onMain(what: String, action: () -> Unit) {
        runCatching {
            instrumentation.runOnMainSync {
                runCatching(action).onFailure { refused("$what refused", it) }
            }
        }.onFailure { refused("main thread refused", it) }
    }

    private fun refused(kind: String, problem: Throwable) {
        account.refuse(kind)
        val detail = runCatching { problem.message }.getOrDefault("unreadable message")
        record("$kind (${problem.javaClass.simpleName}: $detail)")
    }

    private fun record(entry: String) = account.record("+${SystemClock.uptimeMillis() - start} ms $entry")

    /** The owner's state now (main thread); any part that cannot be read is named and kept, never invented. */
    private fun state(owner: ManualReading): String = runCatching {
        val insets = ViewCompat.getRootWindowInsets(ui.activity.window.decorView)
        "owner=${identity(owner)} intents=${owner.intents} moves=${owner.moves} value=${owner.scroll.value} " +
            "inProgress=${owner.scroll.isScrollInProgress} revealing=${owner.revealing} last=${owner.lastReveal} " +
            "ownReveals=${owner.ownReveals} viewport=${owner.scroll.viewportSize} " +
            "ime=${insets?.isVisible(WindowInsetsCompat.Type.ime())} anchorPending=${owner.anchorPending}"
    }.getOrElse {
        account.refuse(UNREADABLE)
        "$UNREADABLE (${it.javaClass.simpleName})"
    }

    private fun identity(owner: ManualReading) = Integer.toHexString(System.identityHashCode(owner))

    companion object {
        const val TAG = "188 deltas"
        const val LIMIT = 64
        const val NO_PAGE = "attach refused: no Manual page shown"
        const val DISPLACED = "observer displaced"
        const val UNREADABLE = "state unreadable"
        const val BETWEEN = "a displacement and reinstatement entirely between observations cannot be excluded"
    }
}

/**
 * The bounded entries and the sticky refusal record of one [ManualDeltaLog] (baseline 188 C2): at most `limit` entries,
 * the rest counted; at most [KINDS] distinct refusal kinds in first-seen order, further kinds and every refusal
 * counted. Nothing here is ever reset, so a refusal keeps the account partial.
 */
internal class ManualDeltaAccount(private val limit: Int) {
    private val lines = mutableListOf<String>()
    private val kinds = LinkedHashSet<String>()
    private var dropped = 0
    private var moreKinds = 0
    private var refusals = 0

    /** Whether an attach succeeded at any time. */
    @Volatile var attached = false
        private set

    fun attachedNow() {
        attached = true
    }

    fun record(entry: String) {
        synchronized(this) {
            if (lines.size >= limit) dropped++ else lines.add(entry)
        }
    }

    fun refuse(kind: String) {
        synchronized(this) {
            refusals++
            if (kind !in kinds && kinds.size >= KINDS) moreKinds++ else kinds.add(kind)
        }
    }

    /** Every kept reason, with the counts that were bounded away; empty only when nothing was ever refused. */
    fun reasons(): List<String> = synchronized(this) {
        if (refusals == 0) emptyList()
        else kinds.toList() + listOfNotNull(moreKinds.takeIf { it > 0 }?.let { "$it of further kinds" }) +
            "noted $refusals times"
    }

    fun entries(): Pair<List<String>, Int> = synchronized(this) { lines.toList() to dropped }

    private companion object {
        const val KINDS = 8
    }
}

/** Keeps [problem] suppressed on this failure: never this failure on itself, and never letting suppression escape. */
private fun Throwable.keep(problem: Throwable) {
    if (problem !== this) runCatching { addSuppressed(problem) }
}

private fun sourceName(source: NestedScrollSource) = when (source) {
    NestedScrollSource.UserInput -> "UserInput"
    NestedScrollSource.SideEffect -> "SideEffect"
    else -> source.toString()
}
