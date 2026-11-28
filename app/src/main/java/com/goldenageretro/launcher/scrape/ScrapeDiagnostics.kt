/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * In a test build only: how many bulk-scrape games ended "Could not be read", by kind (the outcome's type, ScreenScraper's
 * answer code, the genre write's reason), kept in this copy's own files as `scrape-diagnostics.txt` so a failing run on a
 * device can be read with `run-as` (baseline 1115). Never a title, path, account or answer text; never written by a
 * release build, which records nothing.
 */
internal object ScrapeDiagnostics {
    private val counts = ConcurrentHashMap<String, AtomicInteger>()
    private const val LINE = "\n"

    fun failed(context: Context, outcome: ScrapeOutcome, genresOnly: Boolean, platformId: String?) {
        if (!com.goldenageretro.launcher.BuildConfig.DEBUG) return
        val kind = (if (genresOnly) "genres-only " else "full ") + kind(outcome) +
            (if (outcome == ScrapeOutcome.NoSystem) " platform=${platformId ?: "none"}" else "")
        counts.getOrPut(kind) { AtomicInteger() }.incrementAndGet()
        try {
            val text = counts.entries.sortedBy { it.key }.joinToString(LINE) { "${it.value.get()} ${it.key}" } + LINE
            File(context.filesDir, "scrape-diagnostics.txt").writeText(text)
        } catch (_: java.io.IOException) { }
    }

    internal fun kind(outcome: ScrapeOutcome): String = when (outcome) {
        is ScrapeOutcome.Saved -> "saved files=${outcome.files} details=${outcome.details} failures=${outcome.failures} genres=" +
            when (val g = outcome.genres) {
                is ScraperGenreOutcome.Durable -> "durable"
                is ScraperGenreOutcome.Refused -> "refused:${g.reason}"
                is ScraperGenreOutcome.NotAttempted -> "not-attempted:${g.reason}"
                ScraperGenreOutcome.Unavailable -> "unavailable"
            }
        ScrapeOutcome.NoSystem -> "no-system"
        ScrapeOutcome.NoFile -> "no-file"
        ScrapeOutcome.BackgroundBusy -> "background-busy"
        is ScrapeOutcome.Failed -> "failed:" + when (val r = outcome.result) {
            is ScraperResult.Refused -> "refused-${r.code}"
            is ScraperResult.Unreachable -> "unreachable"
            else -> r::class.simpleName ?: "other"
        }
    }
}
