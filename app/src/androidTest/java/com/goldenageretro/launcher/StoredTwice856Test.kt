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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.storage.ContentHashWork
import com.goldenageretro.launcher.storage.StoredTwiceSection
import com.goldenageretro.launcher.storage.StoredTwice
import com.goldenageretro.launcher.storage.StoredTwiceOutcome
import com.goldenageretro.persistence.CollectionEditorEdit
import com.goldenageretro.persistence.CollectionEditorStatus
import com.goldenageretro.persistence.CollectionMemberEditorOpen
import com.goldenageretro.persistence.LibraryCollectionMemberEditors
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionWrite
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.GameAliases
import com.goldenageretro.persistence.GameContentHashes
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real owned app writers and Storage component; two cache-root generated files, never an owner game or SAF claim. */
@RunWith(AndroidJUnit4::class)
class StoredTwice856Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private var fixture: GenreEditorFixture? = null

    @After fun detach() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        fixture?.close()
    }

    @Test fun showOnceJoinsFavoriteAndCollectionThenShowBothRestoresBothIdentities() = runBlocking {
        val scene = scene()
        val context = scene.owned.context
        val initial = scene.aliases.pairs().single()
        assertEquals(ShelfWrite.Saved, LibraryShelf.open(context).favorite(initial.copy, true))
        val admission = LibraryCollectionCreate.submit(context, "Owned source shelf856", 0)
            as CollectionCreateAdmission.Accepted
        val created = withTimeout(20_000) { admission.handle.await() } as CollectionCreateOutcome.Written
        assertTrue("collection creation must be acknowledged before the tested workflow",
            created.write is CollectionWrite.Durable)
        val collection = CollectionAccess.all(context).single {
            it.collectionId == admission.handle.request.collectionId
        }
        val member = (LibraryCollectionMemberEditors.open(context, collection.collectionId,
            initial.copy.gameId, initial.copy.identityLinkRevision) as CollectionMemberEditorOpen.Opened).editor
        try {
            assertEquals(CollectionEditorEdit.Accepted, member.setPresent(true))
            val persisted = withTimeout(20_000) { member.state.first { it.status != CollectionEditorStatus.PENDING } }
            assertEquals("fixture membership must be durable: $persisted",
                CollectionEditorStatus.KEPT, persisted.status)
            assertTrue(persisted.durable)
        } finally { member.close() }
        val offered = scene.aliases.pairs().single()
        assertEquals(true, offered.copy.favorite)
        assertEquals(1, offered.copyCollections.size)
        assertEquals(false, offered.copyCollections.single().keptPresent)
        show(scene)
        click(scene, R.string.twice_show_once)
        await(scene, shownOnce = true)
        val kept = LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null).single()
        assertEquals(offered.kept.gameId, kept.gameId)
        assertEquals(true, kept.favorite)
        val currentCollection = CollectionAccess.all(context).single()
        assertEquals(setOf(offered.kept.gameId, offered.copy.gameId),
            CollectionAccess.members(context, currentCollection).toSet())
        assertEquals(offered.copy.gameId, scene.aliases.shownOnce().single().copy.gameId)
        assertEquals(listOf(offered.copy.gameId), scene.aliases.copiesOf(offered.kept.gameId))
        assertEquals(1L, LibraryShelf.open(context).hidden())
        click(scene, R.string.twice_show_both)
        await(scene, shownOnce = false)
        assertEquals(setOf(offered.kept.gameId, offered.copy.gameId),
            LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null).map { it.gameId }.toSet())
        assertTrue("the explicit split is durable and not offered again", GameAliases.open(context).pairs().isEmpty())
        assertTrue(scene.aliases.copiesOf(offered.kept.gameId).isEmpty())
        assertEquals(0L, LibraryShelf.open(context).hidden())
        scene.assertFilesUnchanged()
    }

    @Test fun sameNominationFieldsButDifferentCompleteBytesNeverOfferShowOnce() = runBlocking {
        val scene = scene(different = true)
        assertTrue(scene.aliases.pairs().isEmpty())
        show(scene)
        ui.waitForIdle()
        val action = scene.owned.context.getString(R.string.twice_show_once)
        assertTrue(ui.onAllNodes(hasText(action) and hasClickAction()).fetchSemanticsNodes().isEmpty())
        assertEquals(2, LibraryShelf.every(scene.owned.context, LibraryBrowseScope.LIBRARY_VISIBLE, null).size)
        assertTrue(scene.aliases.shownOnce().isEmpty())
        scene.assertFilesUnchanged()
    }

    @Test fun differentManualEmulatorChoicesAreNamedAndNeverOfferedAsShowOnce() = runBlocking {
        val scene = scene()
        val pair = scene.aliases.pairs().single()
        val launches = GameLaunches.open(scene.owned.context)
        launches.choose(pair.kept.gameId.toString(), "owned-route-one856")
        launches.choose(pair.copy.gameId.toString(), "owned-route-two856")
        show(scene)
        val differs = scene.owned.context.getString(R.string.twice_differs,
            scene.owned.context.getString(R.string.twice_differs_emulator))
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(differs)).fetchSemanticsNodes().isNotEmpty() }
        val action = scene.owned.context.getString(R.string.twice_show_once)
        assertTrue(ui.onAllNodes(hasText(action) and hasClickAction()).fetchSemanticsNodes().isEmpty())
        assertEquals("owned-route-one856",
            launches.preferences().read(pair.kept.gameId.toString(), "gameboy-color").game.routeId)
        assertEquals("owned-route-two856",
            launches.preferences().read(pair.copy.gameId.toString(), "gameboy-color").game.routeId)
        assertEquals(2, LibraryShelf.every(scene.owned.context, LibraryBrowseScope.LIBRARY_VISIBLE, null).size)
        assertTrue(scene.aliases.shownOnce().isEmpty())
        scene.assertFilesUnchanged()
    }

    /** A refused queued membership is never credited as a completed Show once or hidden alias. */
    @Test fun refusedKeptMembershipCannotHideTheCopyOrReportShowOnceDone() = runBlocking {
        val scene = scene()
        val context = scene.owned.context
        val pair = scene.aliases.pairs().single()
        val created = LibraryCollectionCreate.submit(context, "Owned refusal shelf857", 0)
            as CollectionCreateAdmission.Accepted
        val reply = withTimeout(20_000) { created.handle.await() } as CollectionCreateOutcome.Written
        assertTrue(reply.write is CollectionWrite.Durable)
        val collection = CollectionAccess.all(context).single()
        val member = (LibraryCollectionMemberEditors.open(context, collection.collectionId,
            pair.copy.gameId, pair.copy.identityLinkRevision) as CollectionMemberEditorOpen.Opened).editor
        try {
            assertEquals(CollectionEditorEdit.Accepted, member.setPresent(true))
            val kept = withTimeout(20_000) { member.state.first { it.status != CollectionEditorStatus.PENDING } }
            assertEquals(CollectionEditorStatus.KEPT, kept.status)
            assertTrue(kept.durable)
        } finally { member.close() }
        val offered = scene.aliases.pairs().single()
        assertEquals(1, offered.copyCollections.size)
        assertTrue(!offered.copyCollections.single().keptPresent)
        scene.owned.database().use { db ->
            db.execSQL("CREATE TRIGGER owned_member_refusal857 BEFORE INSERT ON library_collection_member " +
                "WHEN NEW.gameId='${offered.kept.gameId}' AND NEW.collectionId='${collection.collectionId}' " +
                "BEGIN SELECT RAISE(ABORT,'owned member refusal857'); END")
        }
        val result = StoredTwice.showOnce(context, offered)
        scene.owned.drain() // Both accepted store lanes finish before inspecting their durable state.
        val counts = scene.owned.database().use { db ->
            listOf("SELECT COUNT(*) FROM library_collection_member " +
                    "WHERE gameId='${offered.kept.gameId}' AND present=1",
                "SELECT COUNT(*) FROM library_game_state " +
                    "WHERE gameId='${offered.copy.gameId}' AND hidden=1",
                "SELECT COUNT(*) FROM game_alias WHERE copyGameId='${offered.copy.gameId}'").map { sql ->
                db.prepare(sql).use { row -> check(row.step()); row.getLong(0) }
            }
        }
        assertEquals("precondition: kept membership was not written", 0L, counts[0])
        assertTrue("refused membership must not complete Show once: result=$result, member/hidden/alias=$counts",
            result == StoredTwiceOutcome.NOT_SAVED || result == StoredTwiceOutcome.CHANGED)
        assertEquals("the refused transfer cannot hide its copy", 0L, counts[1])
        assertEquals("the refused transfer cannot publish an alias", 0L, counts[2])
        scene.assertFilesUnchanged()
    }

    /** Equal current values do not permit an older displayed membership revision to overwrite a newer decision. */
    @Test fun staleShowOnceCannotReaddMembershipAfterANewerExplicitAddAndRemove() = runBlocking {
        val scene = scene()
        val context = scene.owned.context
        val pair = scene.aliases.pairs().single()
        val created = LibraryCollectionCreate.submit(context, "Owned stale shelf857", 0)
            as CollectionCreateAdmission.Accepted
        val reply = withTimeout(20_000) { created.handle.await() } as CollectionCreateOutcome.Written
        assertTrue(reply.write is CollectionWrite.Durable)
        val collection = CollectionAccess.all(context).single()
        val copy = (LibraryCollectionMemberEditors.open(context, collection.collectionId,
            pair.copy.gameId, pair.copy.identityLinkRevision) as CollectionMemberEditorOpen.Opened).editor
        try {
            assertEquals(CollectionEditorEdit.Accepted, copy.setPresent(true))
            val saved = withTimeout(20_000) { copy.state.first { it.status != CollectionEditorStatus.PENDING } }
            assertEquals(CollectionEditorStatus.KEPT, saved.status)
            assertTrue(saved.durable)
        } finally { copy.close() }
        val offered = scene.aliases.pairs().single()
        val user = (LibraryCollectionMemberEditors.open(context, collection.collectionId,
            pair.kept.gameId, pair.kept.identityLinkRevision) as CollectionMemberEditorOpen.Opened).editor
        try {
            for (desired in listOf(true, false)) {
                assertEquals(CollectionEditorEdit.Accepted, user.setPresent(desired))
                val saved = withTimeout(20_000) { user.state.first { it.status != CollectionEditorStatus.PENDING } }
                assertEquals(CollectionEditorStatus.KEPT, saved.status)
                assertEquals(desired, saved.durable)
            }
            assertTrue(user.state.value.pairRevision > offered.copyCollections.single().keptMemberRevision)
            assertEquals(StoredTwiceOutcome.CHANGED, StoredTwice.showOnce(context, offered))
            assertTrue(!user.state.value.durable)
        } finally { user.close() }
        assertEquals(2, LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null).size)
        assertEquals(0L, LibraryShelf.open(context).hidden())
        assertTrue(scene.aliases.shownOnce().isEmpty())
        assertTrue(scene.aliases.copiesOf(pair.kept.gameId).isEmpty())
        assertEquals(setOf(pair.copy.gameId),
            CollectionAccess.members(context, CollectionAccess.all(context).single()).toSet())
        scene.assertFilesUnchanged()
    }

    @Test fun refusedAliasPublicationCannotHideCopyOrCommitHiddenReceipt() = runBlocking {
        val scene = scene()
        val pair = scene.aliases.pairs().single()
        scene.owned.database().use { db ->
            db.execSQL("CREATE TRIGGER owned_alias_refusal883 BEFORE INSERT ON game_alias " +
                "WHEN NEW.copyGameId='${pair.copy.gameId}' BEGIN SELECT RAISE(ABORT,'owned alias refusal883'); END")
        }
        val before = publicationState883(scene)
        val attempted = runCatching { StoredTwice.showOnce(scene.owned.context, pair) }
        assertEquals("failed alias publication must roll back Hide and its receipt",
            before, publicationState883(scene))
        assertEquals(StoredTwiceOutcome.NOT_SAVED, attempted.getOrNull())
        scene.assertFilesUnchanged()
    }

    @Test fun refusedSplitPublicationCannotUnhideCopyOrCommitVisibleReceipt() = runBlocking {
        val scene = scene()
        val pair = scene.aliases.pairs().single()
        assertEquals(StoredTwiceOutcome.DONE, StoredTwice.showOnce(scene.owned.context, pair))
        val shown = scene.aliases.shownOnce().single()
        scene.owned.database().use { db ->
            db.execSQL("CREATE TRIGGER owned_split_refusal883 BEFORE UPDATE ON game_alias " +
                "WHEN OLD.copyGameId='${shown.copy.gameId}' AND NEW.split=1 " +
                "BEGIN SELECT RAISE(ABORT,'owned split refusal883'); END")
        }
        val before = publicationState883(scene)
        val attempted = runCatching { StoredTwice.showBoth(scene.owned.context, shown) }
        assertEquals("failed split publication must roll back Unhide and its receipt",
            before, publicationState883(scene))
        assertEquals(StoredTwiceOutcome.NOT_SAVED, attempted.getOrNull())
        scene.assertFilesUnchanged()
    }

    @Test fun expiredContentProofCannotPublishAnOfferedShowOnce() = runBlocking {
        val scene = scene()
        val pair = scene.aliases.pairs().single()
        scene.owned.database().use { it.execSQL("DELETE FROM game_content_hash") }
        val before = publicationState883(scene)
        assertEquals(StoredTwiceOutcome.CHANGED, StoredTwice.showOnce(scene.owned.context, pair))
        assertEquals(before, publicationState883(scene))
        scene.assertFilesUnchanged()
    }

    @Test fun newerVisibleChoiceCannotBeHiddenByAnOlderShowOnce() = runBlocking {
        val scene = scene()
        val pair = scene.aliases.pairs().single()
        assertEquals(ShelfWrite.Saved, LibraryShelf.open(scene.owned.context).hide(pair.copy, false))
        val before = publicationState883(scene)
        assertEquals(StoredTwiceOutcome.CHANGED, StoredTwice.showOnce(scene.owned.context, pair))
        assertEquals(before, publicationState883(scene))
        scene.assertFilesUnchanged()
    }

    @Test fun newerHiddenChoiceCannotBeUnhiddenByAnOlderShowBoth() = runBlocking {
        val scene = scene()
        assertEquals(StoredTwiceOutcome.DONE,
            StoredTwice.showOnce(scene.owned.context, scene.aliases.pairs().single()))
        val shown = scene.aliases.shownOnce().single()
        assertEquals(ShelfWrite.Saved, LibraryShelf.open(scene.owned.context).hide(shown.copy, true))
        val before = publicationState883(scene)
        assertEquals(StoredTwiceOutcome.CHANGED, StoredTwice.showBoth(scene.owned.context, shown))
        assertEquals(before, publicationState883(scene))
        scene.assertFilesUnchanged()
    }

    @Test fun showBothBindsTheDisplayedRelationButDoesNotRequireFreshHashes() = runBlocking {
        val scene = scene()
        assertEquals(StoredTwiceOutcome.DONE,
            StoredTwice.showOnce(scene.owned.context, scene.aliases.pairs().single()))
        val shown = scene.aliases.shownOnce().single()
        val before = publicationState883(scene)
        assertEquals(StoredTwiceOutcome.CHANGED,
            StoredTwice.showBoth(scene.owned.context, shown.copy(keptGameId = java.util.UUID.randomUUID())))
        assertEquals(before, publicationState883(scene))
        scene.owned.database().use { it.execSQL("DELETE FROM game_content_hash") }
        assertEquals(StoredTwiceOutcome.DONE, StoredTwice.showBoth(scene.owned.context, shown))
        assertEquals(2, LibraryShelf.every(scene.owned.context, LibraryBrowseScope.LIBRARY_VISIBLE, null).size)
        assertTrue(scene.aliases.copiesOf(shown.keptGameId).isEmpty())
        scene.assertFilesUnchanged()
    }

    private fun publicationState883(scene: Scene): List<String> = scene.owned.database().use { db ->
        listOf("SELECT gameId||':'||COALESCE(hidden,-1)||':'||hiddenRevision " +
            "FROM library_game_state ORDER BY gameId",
            "SELECT copyGameId||':'||keptGameId||':'||split FROM game_alias ORDER BY copyGameId",
            "SELECT operationId||':'||digest||':'||resultFieldRevision||':'||resultStateRevision " +
                "FROM library_game_state_receipt ORDER BY operationId").map { sql ->
            db.prepare(sql).use { row -> buildList { while (row.step()) add(row.getText(0)) }.toString() }
        }
    }

    private class Scene(val owned: GenreEditorFixture, val aliases: GameAliases,
        private val files: List<File>, private val original: List<String>) {
        fun assertFilesUnchanged() = assertEquals("hashing/actions preserve complete source bytes",
            original, files.map(::digest))
    }

    private suspend fun scene(different: Boolean = false): Scene {
        val owned = GenreEditorFixture(2).also { fixture = it }
        assertEquals("com.goldenageretro.launcher.proof", owned.context.packageName)
        val root = File(owned.context.noBackupFilesDir, "owned-content856").apply { mkdirs() }
        val bytes = ByteArray(32 * 1024) { (it % 251).toByte() }
        val files = listOf("first", "second").mapIndexed { index, folder ->
            File(File(root, folder).apply { mkdirs() }, "Twin.gbc").apply {
                writeBytes(bytes.copyOf().also { if (different && index == 1) it[it.lastIndex] = 42 })
                check(setLastModified(1000))
            }
        }
        owned.database().use { db ->
            db.execSQL("INSERT INTO platform VALUES ('gameboy-color',1)")
            db.execSQL("UPDATE library_root SET grantUri='content://owned.fixture/tree/root'," +
                "providerAuthority='owned.fixture',treeDocumentId='root'")
            db.execSQL("UPDATE library_projection_entry SET platformId='gameboy-color'," +
                "classification='SingleSystemExtension'")
            db.execSQL("UPDATE library_browse_entry SET platformId='gameboy-color'," +
                "classification='SingleSystemExtension'")
            db.execSQL("UPDATE library_projection_count SET unclassifiedCount=0")
            db.execSQL("UPDATE library_browse_build SET unclassifiedCount=0")
            db.execSQL("INSERT INTO library_projection_count SELECT buildId,'platform','gameboy-color',2,0,0,0 " +
                "FROM library_projection_count WHERE scopeKind='all'")
            files.forEachIndexed { index, file ->
                db.prepare("UPDATE scan_observation SET displayName=?,sizeBytes=?,lastModifiedMillis=? " +
                    "WHERE documentId=?").use {
                    it.bindText(1, file.name); it.bindLong(2, file.length()); it.bindLong(3, file.lastModified())
                    it.bindText(4, index.toString()); it.step()
                }
            }
        }
        owned.publishUnified()
        val before = files.map(::digest)
        val count = ContentHashWork.run(GameContentHashes.open(owned.context)) { target ->
            digest(files[target.documentId.toInt()])
        }
        assertEquals("both actual fixture files are nominated and hashed", 2, count)
        return Scene(owned, GameAliases.open(owned.context), files, before)
    }

    private fun show(scene: Scene) {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.owned.context) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { StoredTwiceSection(theme) }
            }
        } }
    }

    private fun click(scene: Scene, id: Int) {
        val text = scene.owned.context.getString(id)
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    }

    private fun await(scene: Scene, shownOnce: Boolean) {
        val id = if (shownOnce) R.string.twice_show_both else R.string.twice_show_once
        if (shownOnce) ui.waitUntil(20_000) {
            ui.onAllNodes(hasText(scene.owned.context.getString(id)) and hasClickAction())
                .fetchSemanticsNodes().size == 1
        } else try {
            // Observe UI completion without taking the store's writer admission on every frame.
            ui.waitUntil(20_000) {
                ui.onAllNodes(hasText(scene.owned.context.getString(R.string.twice_show_both)) and hasClickAction())
                    .fetchSemanticsNodes().isEmpty()
            }
            assertTrue("the completed UI must match durable alias state",
                runBlocking { scene.aliases.shownOnce().isEmpty() })
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Show both did not complete. " + diagnostic(scene), timeout)
        }
    }

    /** Failure-only read of the unique owned graph and fictional Storage tree, before @After erases it. */
    private fun diagnostic(scene: Scene): String {
        val rows = scene.owned.database().use { db ->
            listOf("SELECT gameId,COALESCE(hidden,-1),hiddenRevision FROM library_game_state ORDER BY gameId",
                "SELECT copyGameId,keptGameId,split FROM game_alias ORDER BY copyGameId").joinToString("; ") { sql ->
                db.prepare(sql).use { row ->
                    buildList {
                        while (row.step()) add("${row.getText(0)}:${row.getText(1)}:${row.getLong(2)}")
                    }.toString()
                }
            }
        }
        return "windowFocus=${ui.activity.hasWindowFocus()}; rows=$rows; tree=" +
            ui.onRoot(useUnmergedTree = true).printToString().take(6000)
    }

    private companion object {
        fun digest(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
