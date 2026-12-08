/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.content.res.Resources
import android.view.KeyEvent
import com.goldenageretro.launcher.R
import kotlinx.coroutines.CancellationException

internal enum class RecoveryMode { MAIN, HELP, APPS }

/** Data class tracking paired controller key press state. */
internal data class ArmedPress(val code: Int, val deviceId: Int, val downTime: Long, val viewToken: Long) {
    /** Verifies a paired key-up matches the original press without cancellation. */
    fun matchesKeyUp(
        code: Int,
        deviceId: Int,
        downTime: Long,
        currentViewToken: Long,
        flags: Int,
    ): Boolean = this.code == code &&
        this.deviceId == deviceId &&
        this.downTime == downTime &&
        this.viewToken == currentViewToken &&
        (flags and KeyEvent.FLAG_CANCELED == 0)
}

/** The completion closure captures the rendered action from key down, never from a later render. */
internal data class ChoicePress(
    val code: Int,
    val deviceId: Int,
    val source: Int,
    val downTime: Long,
    val complete: () -> Unit,
)

/** Monotonically increasing opaque token generator to guarantee no A->B->A token reuse. */
internal class RecoveryTokens {
    private var sequence: Long = 0L
    fun next(): Long = ++sequence
}

/** Pure admission check guarding single-use recovery actions against stale views or unfocused windows. */
internal fun canAdmitRecoveryAction(
    alive: Boolean,
    hasWindowFocus: Boolean,
    resumed: Boolean,
    currentViewToken: Long,
    renderedViewToken: Long,
    currentActionToken: Long,
    renderedActionToken: Long,
    currentMode: RecoveryMode,
    renderedMode: RecoveryMode,
    snapshotMatches: Boolean,
): Boolean = alive &&
    hasWindowFocus &&
    resumed &&
    currentViewToken == renderedViewToken &&
    currentActionToken == renderedActionToken &&
    currentMode == renderedMode &&
    snapshotMatches

/** Scroll index of the main sub-view choices row inside the bounded recovery [LazyColumn]. */
internal fun mainChoicesScrollIndex(hasStatusMessage: Boolean): Int = if (hasStatusMessage) 4 else 3

/** Resolved escape-status message descriptor with resource ID, English fallback, and optional screen name arg. */
internal data class RecoveryEscapeMessage(
    val resId: Int,
    val fallback: String,
    val formatArg: String? = null,
)

/** Maps a system escape [outcome] to its user-visible status resource and compiled fallback. */
internal fun escapeOutcomeMessage(
    outcome: EscapeOutcome,
    screenName: String,
    supportsFallback: Boolean,
): RecoveryEscapeMessage = when (outcome) {
    EscapeOutcome.AcceptedDirect -> RecoveryEscapeMessage(
        R.string.recovery_escape_accepted,
        "Android accepted opening %1\$s.",
        screenName,
    )
    EscapeOutcome.AcceptedFallbackSettings -> if (supportsFallback) {
        RecoveryEscapeMessage(
            R.string.recovery_escape_fallback,
            "%1\$s was unavailable; Android accepted opening Android settings instead.",
            screenName,
        )
    } else {
        RecoveryEscapeMessage(
            R.string.recovery_escape_accepted,
            "Android accepted opening %1\$s.",
            screenName,
        )
    }
    EscapeOutcome.Refused -> RecoveryEscapeMessage(
        R.string.recovery_escape_refused,
        "Android refused to open that settings screen.",
    )
}

/** Formats a [RecoveryEscapeMessage] using [safeString]. */
internal fun formatEscapeMessage(resources: Resources?, message: RecoveryEscapeMessage): String =
    if (message.formatArg != null) {
        safeString(resources, message.resId, message.fallback, message.formatArg)
    } else {
        safeString(resources, message.resId, message.fallback)
    }

/**
 * Safely resolves a string resource with compiled English fallback.
 * Rethrows cancellation; catches ordinary platform exceptions so the shell always renders.
 * All JVM Errors propagate naturally without catch boilerplate.
 */
internal fun safeString(
    resources: Resources?,
    resId: Int,
    fallback: String,
    vararg formatArgs: Any,
): String {
    if (resources == null) return formatFallback(fallback, formatArgs)
    return try {
        if (formatArgs.isEmpty()) {
            resources.getString(resId)
        } else {
            resources.getString(resId, *formatArgs)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        formatFallback(fallback, formatArgs)
    }
}

private fun formatFallback(fallback: String, formatArgs: Array<out Any>): String =
    if (formatArgs.isEmpty()) {
        fallback
    } else {
        try {
            String.format(fallback, *formatArgs)
        } catch (_: Exception) {
            fallback
        }
    }
