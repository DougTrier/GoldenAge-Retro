/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Who owns input on the Apps page (baseline 258, INV-659): the list occurrence shown, the press epoch, the one open
 * dialog, where focus returns when it closes, whether the next tile chosen opens its actions, and which dialog to open
 * again after Android rebuilds the screen. [reopen] is saved by the screen; everything else is memory only.
 */
internal class AppsPageInput(private val reopen: MutableState<String?>) {
    /** The occurrence of the list shown; replaced with every list that replaces the apps (258 C2). */
    var occurrence by mutableStateOf(Any())
        private set

    /** Advances on a stop, any dialog opening and a list replacement; a press armed before it never acts. */
    var pressEpoch by mutableIntStateOf(0)
        private set

    /** The page's one active dialog, or null. While one is open it owns input. */
    var modal by mutableStateOf<AppsModal?>(null)
        private set

    /** A pending focus return, or null. */
    var returnTo by mutableStateOf<ReturnToken?>(null)
        private set

    /** The header's App actions: the next tile chosen opens its actions instead of the app. */
    var choosing by mutableStateOf(false)

    /** Where focus goes when the open dialog closes. */
    private var origin by mutableStateOf<FocusReturn?>(null)

    /** The dialog to open again after a rebuild, or null. */
    val reopenWanted: AppsReopen? get() = AppsReopen.parse(reopen.value)

    /** A read replaced the apps: a new occurrence, older presses and focus returns end. Returns the new occurrence. */
    fun listReplaced(): Any {
        val replaced = Any()
        occurrence = replaced
        pressEpoch++
        returnTo = null
        return replaced
    }

    /** True when a request rendered under [rendered] at [renderedEpoch] may act: still current, and no dialog open. */
    fun admits(rendered: Any, renderedEpoch: Int): Boolean =
        rendered === occurrence && renderedEpoch == pressEpoch && modal == null

    /** [next] takes input: choosing, armed presses and pending focus returns end; focus will return to [from]. */
    fun take(next: AppsModal, from: FocusReturn) {
        choosing = false
        pressEpoch++
        returnTo = null
        origin = from
        modal = next
    }

    /**
     * Closes [which] if it is still the open dialog: it retires, the reopen note stays only while Android is
     * [rebuilding], and focus is asked to return to where it was opened from, under the current occurrence.
     */
    fun close(which: AppsModal, rebuilding: Boolean): Boolean {
        if (modal !== which) return false
        if (!rebuilding) reopen.value = null
        which.retire()
        modal = null
        returnTo = origin?.let { ReturnToken(it, occurrence) }
        origin = null
        return true
    }

    /** Leaving the screen: the dialog's unsent work stops, armed presses and pending focus returns end. */
    fun stop() {
        modal?.stop()
        pressEpoch++
        returnTo = null
    }

    /** True while [token] may still move focus: the current return, under the current list, with no dialog open. */
    fun returnLive(token: ReturnToken): Boolean = returnTo === token && token.occurrence === occurrence && modal == null

    /** [token] has run or timed out; a newer return stays. */
    fun returned(token: ReturnToken) {
        if (returnTo === token) returnTo = null
    }

    /** New page input (a touch or a key) always wins over a delayed focus return. */
    fun inputArrived() {
        returnTo = null
    }

    /** Remembers [dialog] as the one to open again after a rebuild. */
    fun remember(dialog: AppsReopen) {
        reopen.value = dialog.key
    }

    /** Forgets the reopen note (its app is no longer listed). */
    fun forgetReopen() {
        reopen.value = null
    }
}

/** A pending focus return: its [target] and the list occurrence it was recorded under (258 C2). */
internal class ReturnToken(val target: FocusReturn, val occurrence: Any)

/** The dialog to open again after a rebuild, saved as its [key]. */
internal sealed interface AppsReopen {
    val key: String

    data object Sources : AppsReopen {
        override val key = "sources"
    }

    data object Home : AppsReopen {
        override val key = "home"
    }

    /** App actions for the app whose activity flattens to [component]. */
    data class Actions(val component: String) : AppsReopen {
        override val key get() = PREFIX + component
    }

    companion object {
        private const val PREFIX = "actions:"

        /** The dialog a saved [key] names, or null for none or an unknown key. */
        fun parse(key: String?): AppsReopen? = when {
            key == null -> null
            key == Sources.key -> Sources
            key == Home.key -> Home
            key.startsWith(PREFIX) -> Actions(key.removePrefix(PREFIX))
            else -> null
        }
    }
}
