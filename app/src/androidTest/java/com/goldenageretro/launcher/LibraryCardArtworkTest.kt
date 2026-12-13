/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.CoverCardCache
import com.goldenageretro.launcher.art.CoverMediaRead
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.art.GameMedia
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Exercise the artwork request shared by list, grid and carousel without opening a library or reading any files. */
class LibraryCardArtworkTest {
    @get:Rule val ui = createComposeRule()
    private val size = mutableStateOf(IntSize(140, 96))
    private val width = mutableIntStateOf(0)
    private val id = mutableStateOf("first")
    private val revision = mutableLongStateOf(0L)
    private val style = mutableStateOf(CoverStyle.Flat)
    private val renders = mutableListOf<GameCardArt?>()
    private val requests = CopyOnWriteArrayList<Request>()
    private val retired = GameCardArt(null, ImageBitmap(1, 1))
    private val loaded = GameCardArt(null, ImageBitmap(2, 2))

    private class Request(val id: String, val width: Int, val style: CoverStyle) {
        val reply = CompletableDeferred<GameCardArt>()
        var cancelled = false
    }

    private suspend fun read(id: String, width: Int, style: CoverStyle): GameCardArt {
        val request = Request(id, width, style)
        requests.add(request)
        return try {
            request.reply.await()
        } catch (_: CancellationException) {
            request.cancelled = true
            // A reader that finishes on cancellation must never be able to replace the current picture.
            retired
        }
    }

    private fun show() {
        ui.setContent {
            val result = rememberMeasuredCardArt(id.value, width, revision.longValue, style.value, ::read).value
            SideEffect { renders.add(result) }
            Layout(content = {
                Box(Modifier.fillMaxSize().testTag("art").focusable().onSizeChanged { width.intValue = it.width })
            }) { children, constraints ->
                val measured = size.value
                val box = children.single().measure(Constraints.fixed(measured.width, measured.height))
                layout(constraints.maxWidth, constraints.maxHeight) { box.place(0, 0) }
            }
        }
        ui.waitUntil(5_000) { requests.isNotEmpty() }
        ui.runOnIdle {
            assertEquals(140, requests.single().width)
            assertEquals("Measuring must not recompose the card", listOf(null), renders)
        }
    }

    @Test fun integratedShelfCardFollowsPictureTitleDetailsAndProofAtFixedWidth() {
        val game = LibraryGamePreview(UUID.randomUUID(), "psp", "Source", LibraryTitleSource.SOURCE_LABEL,
            unavailable = false, favorite = false, hidden = false, favoriteRevision = 0L, hiddenRevision = 0L,
            identityLinkRevision = 0L, editable = false)
        val key = game.gameId.toString()
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(cacheDir, "unused-art-$key")
        }
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val system = libraryGameSourceLabel(context.resources, game)
        val heights = HeaderUnits()
        val query = LibraryQueryContext("Source", "psp", 0)
        val original = ProofCardRender(QueryOccurrence(query))
        val proof = mutableStateOf(original)
        val unavailable = mutableStateOf(false)
        fun solid(color: Int) = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            .apply { eraseColor(color) }.asImageBitmap()
        val red = solid(Color.RED)
        val blue = solid(Color.BLUE)
        val cover = AtomicReference(red)
        val media = AtomicReference(GameMedia(null, null, null, null, Uri.EMPTY))
        val widths = CopyOnWriteArrayList<Int>()
        val cache = CoverCardCache({ requested ->
            assertEquals(key, requested)
            CoverMediaRead(media.get(), cacheable = true)
        }) { _, pixels -> widths.add(pixels); cover.get() }
        // Substitute only this instance's cache before first use. No shared art, library or provider reads.
        val art = GameArt(context)
        GameArt::class.java.getDeclaredField("cards").apply {
            isAccessible = true
            set(art, cache)
            assertSame(cache, get(art))
        }
        ui.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) {
                    ShelfCard(theme, game.copy(unavailable = unavailable.value), art, CoverStyle.Flat, 1L,
                        Modifier.fillMaxSize().testTag("integrated"), primary = false, footerHeights = heights,
                        onOptions = {}, onOpen = {}, onPlay = {}, onFavorite = {}, proofRender = proof.value)
                }
            }
        }
        fun text(label: String) = ui.onNodeWithText(label, useUnmergedTree = true)
        fun awaitCard(title: String, bitmap: ImageBitmap?) {
            ui.waitUntil(10_000) {
                ui.runOnUiThread { proof.value.picture == ProofCardPicture(title, system, bitmap) }
            }
            text(title).assertIsDisplayed()
            text(system).assertIsDisplayed()
            val name = if (title == "Source") title else
                context.getString(R.string.release282_selection_source, title, "Source")
            val numbered = context.getString(R.string.release282_selection_numbered, 1L, name)
            for (action in listOf(R.string.browser_open_game, R.string.card_play_game)) {
                ui.onNodeWithContentDescription(context.getString(action, numbered), useUnmergedTree = true)
                    .assertIsDisplayed()
            }
        }
        fun coverPixel() = ui.onNodeWithTag("integrated").captureToImage().toPixelMap().let {
            it[it.width / 2, it.height / 6]
        }
        awaitCard("Source", red)
        assertTrue(coverPixel().let { it.red > 0.85f && it.blue < 0.15f })
        ui.runOnIdle { cover.set(blue); cache.changed(key) }
        awaitCard("Source", blue)
        assertTrue(coverPixel().let { it.blue > 0.85f && it.red < 0.15f })
        ui.runOnIdle { media.set(media.get().copy(title = "Renamed")); cache.changed(key) }
        awaitCard("Renamed", blue)
        text("Source").assertDoesNotExist()
        ui.runOnIdle { media.set(media.get().copy(year = "1995", publisher = "Studio")); cache.changed(key) }
        val details = "1995 · Studio"
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(details, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        text(details).assertIsDisplayed()
        ui.runOnIdle { unavailable.value = true }
        text(context.getString(R.string.browser_unavailable_game)).assertIsDisplayed()
        text(details).assertDoesNotExist()
        ui.runOnIdle { unavailable.value = false; proof.value = ProofCardRender(QueryOccurrence(query)) }
        awaitCard("Renamed", blue)
        text(details).assertIsDisplayed()
        ui.runOnIdle { media.set(media.get().copy(image = null)); cache.changed(key) }
        awaitCard("Renamed", null)
        val missing = text(context.getString(R.string.browser_no_picture)).assertIsDisplayed()
        assertTrue(text("Renamed").fetchSemanticsNode().boundsInRoot.bottom <=
            missing.fetchSemanticsNode().boundsInRoot.top)
        text(details).assertIsDisplayed()
        ui.runOnIdle { assertSame(blue, original.picture?.cover) }
        assertTrue(widths.size >= 4)
        assertEquals(1, widths.distinct().size)
    }

    @Test fun heightAndWidthChangesKeepFocusAndOnlyTheNewestPictureRecomposesTheCard() {
        show()
        val focus = ui.onNodeWithTag("art")
        focus.performSemanticsAction(SemanticsActions.RequestFocus)
        focus.assertIsFocused()
        ui.runOnIdle { size.value = IntSize(140, 70) }
        ui.runOnIdle {
            assertEquals(1, requests.size)
            size.value = IntSize(200, 70)
        }
        ui.waitUntil(5_000) { requests.size >= 2 }
        ui.runOnIdle {
            assertEquals(200, requests.last().width)
            assertTrue(requests.first().cancelled)
            assertEquals(listOf(null), renders)
            requests.last().reply.complete(loaded)
        }
        ui.runOnIdle { assertEquals(listOf(null, loaded), renders) }
        focus.assertIsFocused()
        ui.runOnIdle { size.value = IntSize(0, 70) }
        ui.runOnIdle {
            assertEquals("Zero width must never decode", 2, requests.size)
            assertNull(renders.last())
        }
    }

    @Test fun styleRevisionAndIdentityStillRetireArtworkAtAnUnchangedWidth() {
        show()
        ui.runOnIdle { style.value = CoverStyle.Physical }
        ui.waitUntil(5_000) { requests.size >= 2 }
        ui.runOnIdle { revision.longValue++ }
        ui.waitUntil(5_000) { requests.size >= 3 }
        ui.runOnIdle {
            assertEquals(3, requests.size)
            assertTrue(requests.take(2).all { it.cancelled })
            assertTrue(requests.drop(1).all { it.style == CoverStyle.Physical && it.width == 140 })
            assertTrue(renders.all { it == null })
            requests.last().reply.complete(loaded)
        }
        ui.runOnIdle {
            assertSame(loaded, renders.last())
            id.value = "second"
        }
        ui.waitUntil(5_000) { requests.size >= 4 }
        val noPicture = GameCardArt(null, null)
        ui.runOnIdle {
            assertEquals("second", requests.last().id)
            assertNull("A new card cannot inherit the previous picture", renders.last())
            requests.last().reply.complete(noPicture)
        }
        ui.runOnIdle { assertSame(noPicture, renders.last()) }
    }

    @Test fun replacedReaderAtTheSameWidthCannotInheritAnotherLibrarysPicture() {
        val alternate = mutableStateOf(false)
        val fixed = mutableIntStateOf(120)
        val other: suspend (String, Int, CoverStyle) -> GameCardArt = { _, _, _ -> loaded }
        ui.setContent {
            val reader = if (alternate.value) other else ::read
            val card = rememberMeasuredCardArt("same", fixed, 0, CoverStyle.Flat, reader).value
            SideEffect { renders.add(card) }
        }
        ui.waitUntil(5_000) { requests.isNotEmpty() }
        ui.runOnIdle { alternate.value = true }
        ui.runOnIdle {
            assertTrue(requests.single().cancelled)
            assertTrue(retired !in renders)
            assertSame(loaded, renders.last())
        }
    }
}
