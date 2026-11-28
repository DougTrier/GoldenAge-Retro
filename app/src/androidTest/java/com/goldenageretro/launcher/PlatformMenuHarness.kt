/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.PlatformMenu
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.NumberFormat
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * The actual platform menu on the actual activity, with the shipped bundled theme and resources (baseline 166). Its
 * games are fresh random identities; art, where a case needs it, is kept through the scraper's own public store for
 * those identities only and removed afterwards. The art loader is bound to the app, as the shipped app binds it; only
 * the account and choice reads see the existing disposable [GenreEditorFixture] context. Nothing here is a scraper,
 * account or hide result: the callbacks are counted, never carried out.
 *
 * A dialog's space is its window's, not the activity's, and a box inside the menu cannot resize that window. The space
 * is therefore measured by an identical dialog (same properties, same activity and configuration) before the menu is
 * shown, and geometry cases state the profile they need as a named prerequisite instead of assuming one.
 */
internal class PlatformMenuHarness(private val ui: AndroidComposeTestRule<*, MainActivity>) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val fixture = GenreEditorFixture()
    private val pictured = mutableListOf<LibraryGamePreview>()
    val context get() = fixture.context
    val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    val numbers: NumberFormat = NumberFormat.getIntegerInstance()
    val scrapes = AtomicInteger()
    val hides = AtomicInteger()
    val dismissals = AtomicInteger()
    val games = mutableStateOf<List<LibraryGamePreview>?>(null)
    val name = mutableStateOf(SHORT_NAME)

    init { GameArt.shared(target) }

    /** The space a dialog with the menu's own properties is given here, in pixels, with its density and font scale. */
    data class Space(val width: Int, val height: Int, val density: Float, val fontScale: Float) {
        val widthDp get() = width / density
    }

    fun space(): Space {
        val seen = AtomicReference<Space?>()
        ui.runOnUiThread {
            ui.activity.setContent {
                Dialog({}, DialogProperties(usePlatformDefaultWidth = false)) {
                    val density = LocalDensity.current
                    BoxWithConstraints {
                        SideEffect {
                            seen.set(Space(constraints.maxWidth, constraints.maxHeight, density.density,
                                density.fontScale))
                        }
                    }
                }
            }
        }
        await("an identical dialog reports its space") { seen.get() != null }
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        return checkNotNull(seen.get())
    }

    fun assertCompact(space: Space) = assertTrue("prerequisite: a compact (< $COMPACT_DP dp) dialog space; measured " +
        "${space.widthDp} dp", space.widthDp < COMPACT_DP)

    fun show(list: List<LibraryGamePreview>?, title: String = SHORT_NAME) {
        games.value = list
        name.value = title
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(LocalContext provides fixture.context) {
                    PlatformMenu(theme, name.value, games.value, { scrapes.incrementAndGet() },
                        { hides.incrementAndGet() }, { dismissals.incrementAndGet() }, screenScraperReady = true)
                }
            }
        }
        await("the menu is shown") { ui.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1 }
    }

    /** [count] fresh games no art has ever been kept for. */
    fun fresh(count: Int) = (1..count).map {
        LibraryGamePreview(UUID.randomUUID(), "gba", "Cloud Harbor $it", LibraryTitleSource.SOURCE_LABEL, false, false,
            false, 0, 0, 1, true)
    }

    /** [count] fresh games, each with a picture kept through the scraper's own store. */
    fun withArt(count: Int) = fresh(count).onEach { game ->
        pictured += game
        val kept = ScrapedMedia(target).save(game.gameId.toString(),
            ScrapedGame(null, null, null, null, null, emptyMap()), mapOf(MediaKind.BOX to png()))
        assertEquals("prerequisite: the game's picture is kept", 1, kept)
    }

    fun string(id: Int, vararg args: Any): String = context.getString(id, *args)
    fun gamesCount(count: Int): String =
        context.resources.getQuantityString(R.plurals.batch_games, count, numbers.format(count))
    fun counts(games: Int, withoutArt: Int) =
        string(R.string.batch_menu_counts, gamesCount(games), numbers.format(withoutArt))

    /** Waits on the test thread for [condition]; running out of time fails by [what], never as a bare timeout. */
    fun await(what: String, condition: () -> Boolean) {
        val met = try {
            ui.waitUntil(WAIT_MS) { condition() }
            true
        } catch (_: ComposeTimeoutException) { false }
        assertTrue("prerequisite: $what within $WAIT_MS ms", met)
    }

    fun drawn(text: String) = ui.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The menu's card: the dialog's own node, as large as what it holds. */
    fun card(): SemanticsNode = ui.onNode(isDialog()).fetchSemanticsNode()

    /** The menu's scrolling part, found by the name it holds; null when nothing in the menu scrolls. */
    fun scroller(): SemanticsNode? =
        ui.onAllNodes(hasScrollAction() and hasAnyDescendant(hasText(name.value))).fetchSemanticsNodes().singleOrNull()

    private fun axis() = scroller()?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
    fun scrollRange(): Float = axis()?.maxValue() ?: 0f
    fun scrolled(): Float = axis()?.value() ?: 0f

    /** The text's actual layout, through its own GetTextLayoutResult semantics action. */
    fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        var produced = false
        ui.runOnIdle {
            produced = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) == true
        }
        assertTrue("the text's layout is available", produced && results.size == 1)
        return results.single()
    }

    /** The one drawn text node whose text is exactly [text], or, with [partly], contains it. */
    fun textNode(text: String, partly: Boolean = false): SemanticsNode {
        await("\"$text\" is drawn") {
            ui.onAllNodes(hasText(text, substring = partly), useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        return ui.onAllNodes(hasText(text, substring = partly), useUnmergedTree = true).fetchSemanticsNodes().single()
    }

    /** [node]'s whole text is laid out: nothing cut off or ellipsized, and it lies inside the menu's width. */
    fun assertEntire(what: String, node: SemanticsNode): TextLayoutResult {
        val laid = layout(node)
        val shown = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
        assertEquals("$what: every character is laid out", shown, laid.layoutInput.text.text)
        // BasicText's semantic MultiParagraph can retain the available width while its
        // actual node wraps to the text width. Check laid-out lines, not allocated paragraph width.
        val cutOff = laid.didOverflowHeight || (0 until laid.lineCount).any {
            laid.isLineEllipsized(it) || laid.getLineLeft(it) < -EDGE_PX ||
                laid.getLineRight(it) > laid.size.width + EDGE_PX
        }
        assertFalse("$what is not cut off", cutOff)
        assertFalse("$what is not ellipsized", (0 until laid.lineCount).any { laid.isLineEllipsized(it) })
        val left = node.positionInRoot.x
        assertTrue("$what lies inside the menu's width",
            left >= 0f && left + node.size.width <= card().size.width + EDGE_PX)
        return laid
    }

    fun assertEntire(what: String, text: String) = assertEntire(what, textNode(text))

    fun assertNoCallbacks(moment: String) {
        assertEquals("no scrape $moment", 0, scrapes.get())
        assertEquals("no hide $moment", 0, hides.get())
        assertEquals("no dismissal $moment", 0, dismissals.get())
    }

    /** The menu's width the resolved design gives this space: less the theme's padding when compact, else 45%. */
    fun designedWidth(space: Space): Int {
        val margin = theme.metric(MetricRole.PADDING)
        val dp = space.widthDp
        return ((if (dp < COMPACT_DP) dp - 2 * margin else dp * WIDE_SHARE) * space.density).roundToInt()
    }

    fun close() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        pictured.forEach { File(target.filesDir, "scraped/${it.gameId}").deleteRecursively() }
        instrumentation.runOnMainSync { pictured.forEach { GameArt.shared(target).changed(it.gameId.toString()) } }
        fixture.close()
    }

    private fun png(): ByteArray = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).let { bitmap ->
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    companion object {
        const val SHORT_NAME = "Cloud Harbor"
        /** Longer than any compact menu is wide at the theme's sizes: it has to wrap. */
        const val LONG_NAME =
            "Cloud Harbor Adventures Collection: The Complete Archive of the Forgotten Island Expeditions"
        /** NARROW in Parts.kt: below this the menu is compact (the resolved 166 design). */
        const val COMPACT_DP = 600f
        /** The approved wide menu's share of its space. */
        const val WIDE_SHARE = 0.45f
        /** Pixel rounding between a measured size and a designed one. */
        const val EDGE_PX = 1f
        const val WAIT_MS = 10_000L
    }
}
