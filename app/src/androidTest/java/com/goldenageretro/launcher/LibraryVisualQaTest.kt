/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.CoverStyleEditor
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.LibraryView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real normal Main only; operated on a fresh three-file VM, never a personal library or physical installation. */
@RunWith(AndroidJUnit4::class)
class LibraryVisualQaTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private lateinit var games: Map<String, LibraryGamePreview>
    private lateinit var capture: LibraryVisualCapture
    private val routes by lazy { LibraryVisualRoutes(ui) }

    @Before fun requireOwnedVisualSlot() {
        assertEquals("prerequisite: exact slot", "com.goldenageretro.launcher.themeproof", context.packageName)
        assertEquals("prerequisite: exact label", "THEME TEST - GoldenAge Retro",
            context.applicationInfo.loadLabel(context.packageManager).toString())
        assertEquals("prerequisite: explicit operator", "operator", arguments.getString("libraryVisualQa-mode"))
        assertEquals("prerequisite: disposable VM", "ranchu", Build.HARDWARE)
        assertEquals("prerequisite: API30", 30, Build.VERSION.SDK_INT)
        val folder = arguments.getString("libraryVisualQa-folder").orEmpty()
        assertTrue("prerequisite: owned child", Regex("qa-normal-search-[0-9a-f]{32}").matches(folder))
        runBlocking {
            val folders = LibraryFolderSelection.open(context).folders()
            assertEquals("prerequisite: exactly one owned grant", listOf(folder), folders.map { it.name })
            assertEquals("prerequisite: exact tiny library", 3L, LibraryShelf.open(context).platforms().first)
            val read = LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null)
            assertEquals("prerequisite: exact authored sources", LibraryVisualFixture.all.map { it.source },
                read.map { it.title })
            assertEquals("prerequisite: three stable IDs", 3, read.map { it.gameId }.toSet().size)
            games = read.associateBy { checkNotNull(it.title) }
            val style = withTimeout(5_000L) { CoverStyleEditor.observe(context).first() }
            assertEquals("prerequisite: fresh flat covers", CoverStyle.Flat, style)
        }
        assertEquals("prerequisite: normal text", 1f, context.resources.configuration.fontScale)
        val nonce = arguments.getString("libraryVisualQa-capture").orEmpty()
        assertTrue("prerequisite: owned capture nonce", Regex("[0-9a-f]{32}").matches(nonce))
        val frames = File(context.cacheDir, "qa-library-visual-$nonce")
        check(frames.mkdir())
        capture = LibraryVisualCapture(ui, frames)
        ui.waitUntil(20_000L) { ui.onAllNodes(hasText("3 of 3 shown")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun editThreeTitlesAndCoversThroughNormalDetails() = LibraryPickerDiagnostics.around("libraryVisualEdit") {
        for (game in games.values) assertNull("prerequisite: unedited synthetic game", GameEdits(context)
            .media(game.gameId.toString()))
        capture.frame("initial-no-art")
        for (fixture in LibraryVisualFixture.all) edit(fixture)
        runBlocking {
            val after = LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null)
            assertEquals("display edits preserve the original IDs and source labels",
                games.values.map { it.gameId to it.title }, after.map { it.gameId to it.title })
        }
    }

    private fun edit(fixture: LibraryVisualFixture) {
        val id = checkNotNull(games[fixture.source]).gameId.toString()
        routes.card(fixture).performClick()
        routes.click(R.string.view1133_more)
        routes.click(R.string.edit1073_open)
        ui.waitUntil(10_000L) { ui.onAllNodes(hasText(context.getString(R.string.edit1073_title)))
            .fetchSemanticsNodes().isNotEmpty() }
        routes.titleField().performTextReplacement(fixture.title)
        ui.waitUntil(10_000L) { GameEdits(context).media(id)?.title == fixture.title }
        val child = arguments.getString("libraryVisualQa-art").orEmpty()
        FixturePicker(instrumentation).chooseOwnedVisualPicture(child, fixture.picture) {
            routes.click(R.string.edit1073_choose)
        }
        ui.waitUntil(10_000L) { GameEdits(context).media(id)?.ownCover != null }
        val bytes = checkNotNull(GameEdits(context).coverBytes(id))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        assertEquals("kept image width", fixture.width, bounds.outWidth)
        assertEquals("kept image height", fixture.height, bounds.outHeight)
        ui.waitUntil(10_000L) { ui.onAllNodes(hasText(context.getString(R.string.edit1073_saved)))
            .fetchSemanticsNodes().isNotEmpty() }
        capture.frame("kept-" + fixture.edition.lowercase())
        routes.click(R.string.edit1073_close)
        routes.click(R.string.view_close)
    }

    @Test
    fun realLibraryKeepsLongTitlesAndMixedCoversUsable() = LibraryPickerDiagnostics.around("libraryVisualRender") {
        val point = arguments.getString("libraryVisualQa-point")
        assertTrue("prerequisite: named point", point in setOf("portrait", "landscape"))
        assertEquals("prerequisite: actual orientation", if (point == "portrait") Configuration.ORIENTATION_PORTRAIT
            else Configuration.ORIENTATION_LANDSCAPE, context.resources.configuration.orientation)
        for (fixture in LibraryVisualFixture.all) {
            val id = checkNotNull(games[fixture.source]).gameId.toString()
            assertEquals("exact kept title", fixture.title, GameEdits(context).media(id)?.title)
            assertTrue("exact owned cover present", GameEdits(context).coverBytes(id) != null)
        }
        for (view in LibraryView.entries) {
            routes.chooseView(view)
            LibraryVisualFixture.all.forEachIndexed { index, fixture ->
                val game = checkNotNull(games[fixture.source])
                capture.card("$point-${view.key}-" + fixture.edition.lowercase(), routes.card(fixture),
                    fixture, game.gameId.toString(), index + 1)
            }
        }
    }
}
