/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertArrayEquals
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual page in a disposable proof app; no cleanup/folder/limit/alias action is invoked by the layout cases. */
@RunWith(AndroidJUnit4::class)
class StorageLayout873Test {
    private companion object {
        const val FOLDER = "content://com.android.externalstorage.documents/tree/primary%3AGoldenageTest873Copies"
        /** What the read-only list says, line by line. */
        val NOTE = listOf(R.string.copies_earlier_recorded, R.string.copies_earlier_changed,
            R.string.copies_earlier_unsafe, R.string.copies_earlier_decide)
    }

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private var ownedFingerprint: File? = null
    @Before fun proofOnly() { assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName) }
    @After fun detach() {
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ownedFingerprint?.let { folder ->
            val child = File(folder, "storage873-canary")
            assertArrayEquals(byteArrayOf(8, 7, 3), child.readBytes())
            assertTrue(child.delete()); assertTrue(folder.delete())
        }
    }

    @Test fun temporaryCleanupIsWholeWithoutScrollingTheStoragePage() {
        mount()
        val selector = "Downloaded videos and manuals ▾"
        if (ui.onAllNodesWithText(selector).fetchSemanticsNodes().isNotEmpty()) pick(selector, "Temporary files")
        whole(ui.activity.getString(R.string.storage_clear_temporary))
        ui.onNodeWithText(ui.activity.getString(R.string.storage_subtitle)).assertIsDisplayed()
    }

    /**
     * Kept copies are not offered in 1.33.0.0 (Doug, November 26, 2026: "Turn it off"): the Copies area says so and
     * offers no limit, folder or Remove.
     */
    @Test fun networkCopiesAreSaidOffOnTheStoragePage() {
        assertFalse(keptCopiesOffered)
        mount()
        if (ui.onAllNodesWithText("Cleanup ▾").fetchSemanticsNodes().isNotEmpty()) {
            pick("Cleanup ▾", ui.activity.getString(R.string.copies_title))
        }
        ui.onNodeWithText(ui.activity.getString(R.string.copies_off)).assertIsDisplayed()
        for (offer in listOf(R.string.copies_change_limit, R.string.copies_choose_folder, R.string.copies_remove)) {
            assertTrue(ui.onAllNodesWithText(ui.activity.getString(offer)).fetchSemanticsNodes().isEmpty())
        }
    }

    /**
     * Codex release re-audits 11 and 12 (Doug, November 26, 2026: "List, don't delete"); INV-884 (baseline 1175): with
     * kept copies off, the names an earlier version recorded are listed read only, an unfinished copy's included, each
     * with its card's own volume name and its path as recorded, so two cards with the same path, or a folder whose own
     * name holds "›" and two nested folders, read as four different places. The page says it cannot tell what is safe
     * to delete, offers nothing that deletes or writes, reads the record off the main thread (on it, the record's guard
     * would end the app), and the record is byte for byte as it was. The proof app's own record, put back as it was;
     * nothing on the device's storage is touched.
     */
    @Test fun leftoverCopiesAreListedAndNothingIsDeletedOrWritten() {
        val members = org.json.JSONArray()
            .put(org.json.JSONObject().put("copyDoc", "primary:Games › Backups/g873/Game.bin"))
            .put(org.json.JSONObject().put("copyDoc", "primary:Games/Backups/g873/Game.bin"))
        val seeded = org.json.JSONObject().put("folder", FOLDER).put("copies", org.json.JSONArray()
            .put(copy("g873", "Storage873 Game", "1111-AAAA:GoldenageTest873Copies/g873/Game.iso"))
            .put(copy("k873", "Storage873 Other", "2222-BBBB:GoldenageTest873Copies/g873/Game.iso", members)))
            .put("staged", org.json.JSONObject().put("h873", org.json.JSONArray()
                .put("primary:GoldenageTest873Copies/h873/Other.iso.1a2b3c4d.part")))
            .toString().toByteArray()
        withRecord(seeded) {
            val unfinished = ui.activity.getString(R.string.copies_left_unfinished,
                place(null, "GoldenageTest873Copies/h873/Other.iso.1a2b3c4d.part"))
            showCopies(unfinished)
            val places = listOf(place("1111-AAAA", "GoldenageTest873Copies/g873/Game.iso"),
                place("2222-BBBB", "GoldenageTest873Copies/g873/Game.iso"),
                place(null, "Games › Backups/g873/Game.bin"), place(null, "Games/Backups/g873/Game.bin"))
                .map { ui.activity.getString(R.string.copies_left_at, it) }
            assertEquals("four different places read differently", 4, places.toSet().size)
            places.forEach { assertEquals(it, 1, ui.onAllNodesWithText(it).fetchSemanticsNodes().size) }
            NOTE.forEach { ui.onNodeWithText(ui.activity.getString(it)).assertExists() }
            ui.onNodeWithText(ui.activity.getString(R.string.copies_folder, place(null, "GoldenageTest873Copies")))
                .assertExists()
            for (absent in listOf(R.string.copies_remove, R.string.copies_choose_folder, R.string.copies_change_limit,
                R.string.copies_record_partial, R.string.copies_left_none)) {
                assertTrue(ui.onAllNodesWithText(ui.activity.getString(absent)).fetchSemanticsNodes().isEmpty())
            }
            assertArrayEquals("nothing is written", seeded, record().readBytes())
        }
    }

    /**
     * Codex release re-audit 12: a record part of which cannot be read lists what it can (a copy whose member cannot
     * be read still shows its own file), says the list may be missing entries, and never says no copies are recorded.
     */
    @Test fun aPartlyUnreadableRecordIsSaidAndNeverTakenForEmpty() {
        val damagedMember = org.json.JSONArray().put(org.json.JSONObject().put("copyDoc", 5))
        val partly = org.json.JSONObject().put("folder", FOLDER).put("copies", org.json.JSONArray()
            .put(copy("g873", "Storage873 Game", "primary:GoldenageTest873Copies/g873/Game.cue", damagedMember)))
            .toString().toByteArray()
        withRecord(partly) {
            showCopies(ui.activity.getString(R.string.copies_left_at,
                place(null, "GoldenageTest873Copies/g873/Game.cue")))
            ui.onNodeWithText(ui.activity.getString(R.string.copies_record_partial)).assertExists()
            assertTrue(ui.onAllNodesWithText(ui.activity.getString(R.string.copies_left_none)).fetchSemanticsNodes()
                .isEmpty())
            assertArrayEquals("nothing is written", partly, record().readBytes())
        }
    }

    /**
     * Codex release re-audit 12: a record whose entries cannot be read at all lists nothing, says the list may be
     * missing entries, and never says no copies are recorded: an empty list is said only for a record read whole.
     */
    @Test fun aRecordWithNothingReadableIsNeverSaidEmpty() {
        val nothingListable = org.json.JSONObject().put("folder", FOLDER).put("copies", org.json.JSONArray().put(5))
            .put("staged", org.json.JSONObject().put("h873", org.json.JSONArray().put(7)))
            .toString().toByteArray()
        withRecord(nothingListable) {
            showCopies(ui.activity.getString(R.string.copies_record_partial))
            ui.onNodeWithText(ui.activity.getString(R.string.copies_earlier_recorded)).assertExists()
            assertTrue("not said empty while part of it was unreadable",
                ui.onAllNodesWithText(ui.activity.getString(R.string.copies_left_none)).fetchSemanticsNodes().isEmpty())
            assertArrayEquals("nothing is written", nothingListable, record().readBytes())
        }
    }

    /** Codex release re-audit 12: an unreadable record says so and lists nothing, and nothing is written over it. */
    @Test fun anUnreadableRecordOfEarlierCopiesListsNothing() {
        val unreadable = "{\"copies\":[".toByteArray()
        withRecord(unreadable) {
            showCopies(ui.activity.getString(R.string.copies_record_unreadable_off))
            for (absent in listOf(R.string.copies_left_none, R.string.copies_earlier_recorded)) {
                assertTrue(ui.onAllNodesWithText(ui.activity.getString(absent)).fetchSemanticsNodes().isEmpty())
            }
            assertArrayEquals("nothing is written", unreadable, record().readBytes())
        }
    }

    /**
     * Codex release re-audit 12; INV-51: every line of the read-only list is its own focus stop, the copies folder and
     * each line of what the list says included, and a copy that recorded many files (a 64-track sheet) is no
     * exception: ordinary D-pad presses, sent to the window as a controller's are, step from the folder through the
     * note to a middle track and the last one, each brought into view as it takes focus. Normal text size; the
     * enlarged-text Storage case stays open as recorded.
     */
    @Test fun everyRecordedLineIsReachedWithTheDpad() {
        val tracks = org.json.JSONArray()
        (1..64).forEach {
            tracks.put(org.json.JSONObject().put("copyDoc", "primary:GoldenageTest873Copies/g873/Track $it.bin"))
        }
        val seeded = org.json.JSONObject().put("folder", FOLDER).put("copies", org.json.JSONArray()
            .put(copy("g873", "Storage873 Sheet", "primary:GoldenageTest873Copies/g873/Game.cue", tracks)))
            .toString().toByteArray()
        withRecord(seeded) {
            val folderLine = ui.activity.getString(R.string.copies_folder, place(null, "GoldenageTest873Copies"))
            showCopies(folderLine)
            val heading = ui.activity.getString(R.string.copies_entry, "Storage873 Sheet",
                android.text.format.Formatter.formatShortFileSize(ui.activity, 4L))
            fun track(n: Int) = ui.activity.getString(R.string.copies_left_at,
                place(null, "GoldenageTest873Copies/g873/Track $n.bin"))
            fun focused(text: String) = ui.onAllNodes(hasText(text) and isFocused()).fetchSemanticsNodes().isNotEmpty()
            val checked = listOf(folderLine) + NOTE.map { ui.activity.getString(it) } +
                listOf(heading, track(32), track(64))
            val seen = mutableSetOf<String>()
            fun look() = checked.filter { it !in seen && focused(it) }.forEach { line ->
                ui.waitUntil(5_000) { shown(line) }
                seen += line
            }
            ui.onNodeWithText(folderLine).performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitUntil(5_000) { focused(folderLine) }
            look()
            var presses = 0
            val keys = InstrumentationRegistry.getInstrumentation()
            while (!focused(track(64)) && presses < 120) {
                presses++
                keys.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                ui.waitForIdle()
                look()
            }
            assertEquals("each checked line took focus and was shown", checked.toSet(), seen)
            assertArrayEquals("nothing is written", seeded, record().readBytes())
        }
    }

    /** Whether the node with [text] is at least partly on screen now. */
    private fun shown(text: String) = try {
        ui.onNodeWithText(text).assertIsDisplayed()
        true
    } catch (_: AssertionError) { false }

    private fun record() = File(ui.activity.applicationContext.filesDir, "game-copies.json")

    /** Runs [block] with the proof app's own copies record set to [bytes], then puts the record back as it was. */
    private fun withRecord(bytes: ByteArray, block: () -> Unit) {
        val record = record()
        val before = if (record.exists()) record.readBytes() else null
        try {
            record.writeBytes(bytes)
            block()
        } finally {
            if (before != null) record.writeBytes(before) else record.delete()
        }
    }

    /** Mounts the Storage page on its Copies area and waits until [shown] is there, once the record has been read. */
    private fun showCopies(shown: String) {
        mount()
        if (ui.onAllNodesWithText("Cleanup ▾").fetchSemanticsNodes().isNotEmpty()) {
            pick("Cleanup ▾", ui.activity.getString(R.string.copies_title))
        }
        ui.waitUntil(5_000) { ui.onAllNodesWithText(shown).fetchSemanticsNodes().isNotEmpty() }
    }

    /** A recorded place as the page shows it: a card by its own volume name ([volume]), else internal storage. */
    private fun place(volume: String?, path: String) = ui.activity.getString(R.string.copies_place,
        volume?.let { ui.activity.getString(R.string.copies_card_volume, it) }
            ?: ui.activity.getString(R.string.cleanup_internal_place), path)

    private fun copy(id: String, title: String, doc: String, members: org.json.JSONArray = org.json.JSONArray()) =
        org.json.JSONObject().put("gameId", id).put("title", title)
            .put("sourceTree", "content://goldenage.share873/tree/roms").put("sourceDoc", "roms/$id.iso")
            .put("size", 4L).put("modified", 7L).put("sha256", "0".repeat(64)).put("copyTree", FOLDER)
            .put("copyDoc", doc).put("lastUsed", 1L).put("pinned", false).put("members", members)

    @Test fun aRealRefusedCleanupRemainsVisibleAcrossSectionNavigation() {
        val folder = File(ui.activity.filesDir, "fingerprints")
        assertTrue(!folder.exists()); assertTrue(folder.mkdir()); ownedFingerprint = folder
        File(folder, "storage873-canary").writeBytes(byteArrayOf(8, 7, 3))
        mount()
        pick("Downloaded videos and manuals ▾", "Game file fingerprints")
        ui.onNodeWithText(ui.activity.getString(R.string.storage_clear_fingerprints)).performClick()
        val refused = ui.activity.getString(R.string.storage_not_cleared)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(refused).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(refused).assertIsDisplayed()
        pick("Cleanup ▾", ui.activity.getString(R.string.copies_title))
        ui.onNodeWithText(refused).assertIsDisplayed()
        assertArrayEquals(byteArrayOf(8, 7, 3), File(folder, "storage873-canary").readBytes())
    }

    @Test fun cancelAndSelectionNeverDispatchAnUnchosenCleanup() {
        val chosen = mutableListOf<StorageCache873>()
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                var cache by remember { mutableStateOf(StorageCache873.Extras) }
                Box(Modifier.requiredSize(785.dp, 300.dp)) {
                    StorageCleanup873(theme, StorageUse(1, 2, 3, 4, 5, 100, 200),
                        cache, { cache = it }) { chosen += it }
                }
            }
        } }
        pick("Downloaded videos and manuals ▾", "Cancel selection")
        assertTrue(chosen.isEmpty())
        pick("Downloaded videos and manuals ▾", "Temporary files")
        assertTrue(chosen.isEmpty())
        whole(ui.activity.getString(R.string.storage_clear_temporary))
        ui.onNodeWithText(ui.activity.getString(R.string.storage_clear_temporary)).performClick()
        assertEquals(listOf(StorageCache873.Temporary), chosen)
    }

    @Test fun enlargedTextHasABoundedReachableCleanupWithoutShrinkingControls() {
        mount(1.5f)
        ui.onNodeWithText("Downloaded videos and manuals ▾").performScrollTo().assertIsDisplayed()
        pick("Downloaded videos and manuals ▾", "Temporary files")
        val node = ui.onNodeWithText(ui.activity.getString(R.string.storage_clear_temporary)).performScrollTo()
        node.assertIsDisplayed()
        assertTrue(node.fetchSemanticsNode().boundsInRoot.height >= theme.metric(MetricRole.ACTION))
    }

    private fun whole(label: String) {
        val node = ui.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(theme.metric(MetricRole.ACTION), node.boundsInRoot.height, 0.5f)
    }

    private fun pick(button: String, choice: String) {
        ui.onNodeWithText(button).performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText(choice).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(choice).assertIsDisplayed().performClick()
    }

    private fun mount(fontScale: Float = 1f) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) { StoragePage(theme) }
            }
        } }
        ui.waitUntil(10_000) { ui.onAllNodesWithText(ui.activity.getString(R.string.storage_clear_temporary))
            .fetchSemanticsNodes().isNotEmpty() || ui.onAllNodesWithText("Downloaded videos and manuals ▾")
            .fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }
}
