/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionWrite
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollectionView
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual collection controls/adapters; all writes confined to the existing unique cache-root fixture. */
@RunWith(AndroidJUnit4::class)
class CollectionAdmission858Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private var owned: GenreEditorFixture? = null

    @After fun detach() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        owned?.close()
    }

    @Test fun refusedCreateKeepsTheEnteredNameAndShowsFailure() {
        val scene = scene()
        scene.database().use { it.execSQL("CREATE TRIGGER owned_create858 BEFORE INSERT ON library_collection " +
            "WHEN NEW.name='Owned refused858' BEGIN SELECT RAISE(ABORT,'owned create858'); END") }
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context) { CollectionsPanel(theme) { } }
        } }
        ui.waitUntil(20_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasSetTextAction()).performTextInput("Owned refused858")
        ui.onNode(hasText(scene.context.getString(R.string.collections_new)) and hasClickAction())
            .performScrollTo().performClick()
        scene.drain()
        ui.waitUntil(20_000) {
            ui.onAllNodes(hasText(scene.context.getString(R.string.collections_not_saved)))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("the unsaved new name must remain available", 1,
            ui.onAllNodes(hasSetTextAction() and hasText("Owned refused858")).fetchSemanticsNodes().size)
        assertTrue(runBlocking { CollectionAccess.all(scene.context).isEmpty() })
    }

    @Test fun refusedMetadataDoesNotReportSuccessOrChangeSavedFields() = runBlocking {
        val scene = scene()
        val row = collection(scene)
        scene.database().use { it.execSQL("CREATE TRIGGER owned_metadata858 BEFORE UPDATE ON library_collection " +
            "WHEN OLD.collectionId='${row.collectionId}' BEGIN SELECT RAISE(ABORT,'owned metadata858'); END") }
        val renamed = CollectionAccess.edit(scene.context, row) { it.rename("Refused rename858") }
        val moved = CollectionAccess.edit(scene.context, row) { it.reposition(99) }
        val deleted = CollectionAccess.edit(scene.context, row) { it.setActive(false) }
        scene.drain()
        assertEquals("admitted metadata is not saved metadata", listOf(false, false, false),
            listOf(renamed, moved, deleted))
        val saved = CollectionAccess.all(scene.context).single()
        assertEquals(row.name, saved.name)
        assertEquals(row.position, saved.position)
        assertTrue(saved.active)
    }

    @Test fun refusedMembershipDoesNotReportSuccessOrAddAGame() = runBlocking {
        val scene = scene()
        val row = collection(scene)
        scene.database().use { it.execSQL("CREATE TRIGGER owned_member858 BEFORE INSERT ON library_collection_member " +
            "WHEN NEW.collectionId='${row.collectionId}' BEGIN SELECT RAISE(ABORT,'owned member858'); END") }
        val saved = CollectionAccess.setMember(scene.context, row.collectionId, scene.games.first(), true)
        scene.drain()
        assertFalse("queue admission must not report a saved member", saved)
        assertTrue(CollectionAccess.members(scene.context, CollectionAccess.all(scene.context).single()).isEmpty())
        scene.database().use { it.execSQL("DROP TRIGGER owned_member858") }
        assertTrue(CollectionAccess.setMember(scene.context, row.collectionId, scene.games.first(), true))
        scene.database().use { it.execSQL("CREATE TRIGGER owned_remove858 BEFORE UPDATE ON library_collection_member " +
            "WHEN OLD.collectionId='${row.collectionId}' BEGIN SELECT RAISE(ABORT,'owned remove858'); END") }
        assertFalse(CollectionAccess.setMember(scene.context, row.collectionId, scene.games.first(), false))
        assertEquals(listOf(scene.games.first().gameId),
            CollectionAccess.members(scene.context, CollectionAccess.all(scene.context).single()))
    }

    @Test fun acknowledgedLifecycleReturnsOnlyAfterEachDurableChange() = runBlocking {
        val scene = scene()
        assertTrue(CollectionAccess.create(scene.context, "Owned normal858", 1))
        var row = CollectionAccess.all(scene.context).single()
        assertEquals("Owned normal858", row.name)
        assertTrue(CollectionAccess.edit(scene.context, row) { it.rename("Renamed normal858") })
        row = CollectionAccess.all(scene.context).single()
        assertEquals("Renamed normal858", row.name)
        assertTrue(CollectionAccess.edit(scene.context, row) { it.reposition(8) })
        row = CollectionAccess.all(scene.context).single()
        assertEquals(8L, row.position)
        val game = scene.games.first()
        assertTrue(CollectionAccess.setMember(scene.context, row.collectionId, game, true))
        row = CollectionAccess.all(scene.context).single()
        assertEquals(listOf(game.gameId), CollectionAccess.members(scene.context, row))
        assertTrue(CollectionAccess.setMember(scene.context, row.collectionId, game, false))
        row = CollectionAccess.all(scene.context).single()
        assertTrue(CollectionAccess.members(scene.context, row).isEmpty())
        assertTrue(CollectionAccess.edit(scene.context, row) { it.setActive(false) })
        row = CollectionAccess.all(scene.context).single()
        assertFalse(row.active)
        assertTrue(CollectionAccess.edit(scene.context, row) { it.setActive(true) })
        assertTrue(CollectionAccess.all(scene.context).single().active)
    }

    private fun scene() = GenreEditorFixture(2).also { owned = it }

    private suspend fun collection(scene: GenreEditorFixture): LibraryCollectionView {
        val created = LibraryCollectionCreate.submit(scene.context, "Owned initial858", 1)
            as CollectionCreateAdmission.Accepted
        val outcome = withTimeout(20_000) { created.handle.await() } as CollectionCreateOutcome.Written
        assertTrue(outcome.write is CollectionWrite.Durable)
        return CollectionAccess.all(scene.context).single()
    }
}
