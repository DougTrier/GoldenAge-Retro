/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryShelf
import kotlinx.coroutines.runBlocking

/**
 * The Library's state at the moment a case failed, read only (baseline 184), reported before the case's own `finally`
 * restores anything: the typed words, the platform button, the footer's count, the cards drawn (how many, the first
 * names), the store's visible, hidden and favorite counts and its first Hidden game (stored title, drawn name, id),
 * and, when asked, an action's layout against its own viewport, the root, the window's system bars, density, font and
 * API. With `-e nativeCapture true` the real screen is captured once through [NativeCapture] (owned cache, manifest,
 * recycled). It writes nothing to the store, moves nothing and never throws: a report that fails says so and the
 * original failure stands.
 */
internal object LibraryFailureProbe {
    const val TAG = "184 library"
    private const val CARDS = 6

    /** Reports [failure] in [what]; [layout] adds an action's geometry. Never throws. */
    fun report(what: String, method: String, profile: String,
        ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>, chrome: LibraryChromeHarness,
        failure: Throwable, layout: () -> String = { "not asked" }) {
        runCatching {
            println("$TAG $what failed: ${failure.javaClass.name}: ${failure.message}")
            println("$TAG page: ${page(ui, chrome)}")
            println("$TAG store: ${store(chrome)}")
            println("$TAG layout: ${layout()}")
            NativeCapture.frame(method, profile, "failure")
        }.onFailure { println("$TAG the report itself failed (${it.javaClass.simpleName}: ${it.message}); " +
            "the original failure stands") }
    }

    private fun page(ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
        chrome: LibraryChromeHarness): String = runCatching {
        val words = runCatching { chrome.field().config.getOrNull(SemanticsProperties.EditableText)?.text }.getOrNull()
        val platform = runCatching { text(chrome.platformButton().config.getOrNull(SemanticsProperties.Text)) }
            .getOrElse { "none" }
        val footer = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes().map { text(it.config.getOrNull(SemanticsProperties.Text)) }.filter { " shown" in it }
        val cards = ui.onAllNodes(hasAnyAncestor(hasTestTag(BROWSER_GRID)) and hasClickAction()).fetchSemanticsNodes()
        val names = cards.mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() }
        "words '$words', platform '$platform', footer $footer, cards ${cards.size} ${names.take(CARDS)}"
    }.getOrElse { "unreadable (${it.javaClass.simpleName}: ${it.message})" }

    private fun store(chrome: LibraryChromeHarness): String = runCatching {
        runBlocking {
            val shelf = LibraryShelf.open(chrome.context)
            val counts = "visible ${shelf.platforms().first}, hidden ${shelf.hidden()}, favorites ${shelf.favorites()}"
            val catalog = LibraryBrowseCatalog.open(chrome.context)
            val first = try {
                val view = catalog.firstFiltered(LibraryBrowseScope.LOCAL_HIDDEN)
                (view as? LibraryBrowseView.Page)?.games?.firstOrNull()
            } finally {
                catalog.close()
            }
            val drawn = first?.title?.let { GameTitles.split(it).first }
            "$counts; first Hidden '${first?.title}' drawn as '$drawn' id ${first?.gameId}"
        }
    }.getOrElse { "unreadable (${it.javaClass.simpleName}: ${it.message})" }

    /** The offered action [label]'s layout against its own viewport, the root and the window. Never throws. */
    fun geometry(ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
        chrome: LibraryChromeHarness, label: String): String = runCatching {
        val node = ui.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().firstOrNull()
            ?: return@runCatching "no '$label' action drawn"
        val viewport = chrome.viewportOf(node)
        val range = viewport?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        var window = "unread"
        ui.runOnUiThread {
            val view = ui.activity.window.decorView
            val bars = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.systemBars())
            val resources = ui.activity.resources
            window = "window ${view.width}x${view.height}, touch mode ${view.isInTouchMode}, system bars $bars, " +
                "density ${resources.displayMetrics.density}, font ${resources.configuration.fontScale}, " +
                "API ${Build.VERSION.SDK_INT}"
        }
        "action at ${node.positionInRoot} size ${node.size}; viewport ${viewport?.id} at ${viewport?.positionInRoot} " +
            "size ${viewport?.size} scroll ${range?.value?.invoke()}/${range?.maxValue?.invoke()}; root " +
            "${ui.onMainRoot().fetchSemanticsNode().size}; $window"
    }.getOrElse { "unreadable (${it.javaClass.simpleName}: ${it.message})" }

    private fun text(parts: List<AnnotatedString>?) = parts?.joinToString("") { it.text }.orEmpty()
}
