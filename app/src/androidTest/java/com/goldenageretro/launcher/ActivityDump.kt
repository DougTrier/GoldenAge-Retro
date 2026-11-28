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

/**
 * `dumpsys activity activities` read the same way on every supported Android (INV-510; baselines 572 and 574). Android 11
 * prints the last screen's section with nothing after it but the supervisor's state, which names the main screen's Home,
 * and spells a resumed activity `mResumedActivity:` where Android 13 and later print `topResumedActivity=`.
 */
internal object ActivityDump {
    /** [display]'s own lines in [dump]: the indented lines under its header, up to the next unindented line. */
    fun section(dump: String, display: Int): String {
        val lines = dump.lines()
        val start = lines.indexOfFirst { it.startsWith("Display #$display (activities from top to bottom):") }
        if (start < 0) return ""
        return lines.drop(start + 1).takeWhile { it.isEmpty() || it.first().isWhitespace() }.joinToString("\n")
    }

    /** Whether [text] shows a resumed activity matching [component], a regular-expression fragment, in either spelling. */
    fun resumed(text: String, component: String): Boolean =
        Regex("(topResumedActivity=|mResumedActivity: )[^\\n]*$component").containsMatchIn(text)

    /**
     * Waits up to [ms] for Android's own Home on [display], once one [appeared] there, until it is [ready]: true when
     * it got ready or none appeared (the API 30 image starts none on an overlay screen), false when one appeared and
     * never got ready. [pump] runs every pass so the app under test keeps advancing (INV-493).
     */
    fun homeSettled(ms: Long, display: Int, read: () -> String, pump: () -> Unit,
        appeared: (String) -> Boolean, ready: (String) -> Boolean): Boolean {
        var started = false
        val deadline = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < deadline) {
            val own = section(read(), display)
            started = started || appeared(own)
            if (started && ready(own)) return true
            pump()
            SystemClock.sleep(100)
        }
        return !started
    }
}
