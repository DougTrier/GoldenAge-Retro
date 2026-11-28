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
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ManualPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * A test's deliberate geometry preparation of the actual Manual page, kept apart from any reader act (baselines 190
 * and 190 C1; INV-20/21/91/96/129/330/332). The page's own scroll is moved by an exact amount on the main thread with
 * `dispatchRawDelta`, the very primitive the page's own anchor uses: it reaches neither the reader's nested-scroll
 * accounting nor the app's own reveal accounting.
 *
 * Every preparation proves, as prerequisites: the page owner measured is exactly the one moved and the one after (its
 * identity is bound in one main-thread turn with its accounting, the move is applied to that captured owner only after
 * the provider is seen still to return it, and a replacement is named, never moved); the value moved by exactly that
 * amount; the reader's moves, scrolled total and intents, and the app's own reveals and revealed total, are unchanged;
 * and nothing was written: on a settled boundary (the actual [keeper] Idle or Kept, waited for, bounded), the keeper's
 * whole state, its latest operation's identity included, and the stored place ([stored]) are unchanged. A write of the
 * very same place is still a write: it ends Kept again under a new operation, which the whole state shows.
 *
 * A preparation is component-integration setup, never reader input, an own reveal or user navigation. Nothing is
 * thrown on the main thread: a refusal there is recorded and asserted on the test thread.
 */
internal class ManualPagePreparation(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val input: ManualRevealInput,
    private val keeper: ManualPlaceKeeper,
    private val stored: () -> ManualPlace?,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** One main-thread turn's reading: the owner itself, its accounting, the reader's intents, the keeper's state. */
    private data class Account(val owner: ManualReading, val frame: ManualRevealInput.Frame, val intents: Int,
        val viewport: Int, val keep: ManualKeepState)

    private fun read(owner: ManualReading) = Account(owner, ManualRevealInput.Frame(owner.scroll.value,
        owner.ownRevealed, owner.readerScrolled, owner.moves, owner.revealing, owner.ownReveals, owner.lastReveal,
        owner.scroll.isScrollInProgress, owner.viewport?.isAttached == true), owner.intents,
        owner.scroll.viewportSize, keeper.keep.value)

    private fun account(): Account {
        var seen: Account? = null
        instrumentation.runOnMainSync { seen = read(input.owner()) }
        return checkNotNull(seen)
    }

    /** The page's viewport height now. */
    fun viewport(): Int = account().viewport

    /** How far the page can still move forward from where it is. */
    fun room(): Int {
        var room = 0
        instrumentation.runOnMainSync { input.owner().scroll.let { room = it.maxValue - it.value } }
        return room
    }

    /** Waits, bounded, for the actual keeper to rest Idle or Kept: a boundary no write is still crossing. */
    private fun awaitSettledKeeper(moment: String) {
        var last: ManualKeepState? = null
        val settled = try {
            ui.waitUntil(WAIT_MS) {
                val now = account().keep
                last = now
                now.status == ManualKeepStatus.Idle || now.status == ManualKeepStatus.Kept
            }
            true
        } catch (_: ComposeTimeoutException) {
            false
        }
        assertTrue("prerequisite: the keeper rests Idle or Kept $moment within $WAIT_MS ms (last $last)", settled)
    }

    /**
     * Moves the actual page by exactly [delta] scroll units as the named preparation [why], proving its provenance.
     * [alongside] runs in the very main-thread turn of the move, on the verified owner; only the regression that proves
     * this check detects a real write uses it.
     */
    fun move(delta: Int, why: String, alongside: (ManualReading) -> Unit = {}) {
        awaitSettledKeeper("before the preparation '$why'")
        val before = account()
        val place = stored()
        assertTrue("prerequisite: nothing scrolls or reveals before the preparation '$why' (${before.frame})",
            !before.frame.scrolling && before.frame.revealing == 0)
        var current = false
        var refused: Throwable? = null
        instrumentation.runOnMainSync {
            current = input.owner() === before.owner
            if (current) {
                before.owner.scroll.dispatchRawDelta(delta.toFloat())
                refused = runCatching { alongside(before.owner) }.exceptionOrNull()
            }
        }
        assertTrue("prerequisite: the page owner measured before the preparation '$why' was still current when it " +
            "moved", current)
        assertTrue("prerequisite: the preparation '$why' ran whole on the main thread ($refused)", refused == null)
        ui.waitForIdle()
        awaitSettledKeeper("after the preparation '$why'")
        val after = account()
        assertTrue("prerequisite: no other page owner replaced the measured one across the preparation '$why'",
            after.owner === before.owner)
        assertEquals("prerequisite: the preparation '$why' moved the page by exactly $delta, programmatically",
            before.frame.value + delta, after.frame.value)
        assertTrue("prerequisite: the preparation '$why' is no reader movement or intent and no own reveal " +
            "(${before.frame}, intents ${before.intents} to ${after.frame}, intents ${after.intents})",
            after.frame.moves == before.frame.moves && after.frame.reader == before.frame.reader &&
                after.frame.own == before.frame.own && after.frame.reveals == before.frame.reveals &&
                after.intents == before.intents)
        assertEquals("prerequisite: the preparation '$why' $WROTE (the keeper's whole state, its latest operation " +
            "included, and the stored place)", before.keep to place, after.keep to stored())
    }

    /**
     * Waits until the page's viewport has held one height for [STABLE_MS] with the keyboard shown: stable, never
     * claimed final (a keyboard pausing that long mid-motion would pass). Returns that height; a bounded prerequisite.
     */
    fun awaitStableUnderTheKeyboard(what: String): Int {
        var last = -1
        var since = SystemClock.uptimeMillis()
        val held = try {
            ui.waitUntil(WAIT_MS) {
                val now = viewport()
                val time = SystemClock.uptimeMillis()
                if (now != last) {
                    last = now
                    since = time
                }
                keyboardShown() && time - since >= STABLE_MS
            }
            true
        } catch (_: ComposeTimeoutException) {
            false
        }
        assertTrue("prerequisite: the page's viewport held one height under the keyboard $what for $STABLE_MS ms " +
            "within $WAIT_MS ms (last $last)", held)
        return last
    }

    private fun keyboardShown(): Boolean = ui.runOnUiThread {
        ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    companion object {
        const val STABLE_MS = 500L
        const val WAIT_MS = 20_000L

        /** The named no-write prerequisite's words, as the regression that proves it detects a write reads them. */
        const val WROTE = "wrote no durable place"
    }
}
