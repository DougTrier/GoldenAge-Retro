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
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The owned Library population (baselines 181 and 181C1; INV-89/91/92 with 179's IDs) on the actual shell, store and
 * system picker. Runner contract (NATIVE-PLAN-181C1): in one freshly installed, explicitly owned qualification package
 * on a disposable emulator. In the zero-library phase run [withoutTheOwnedArgumentNothingIsWritten] and
 * [cleanupWithoutTheOwnedArgumentReadsAndChangesNothing] (no argument; nothing is read, written or removed); then
 * [seedOneHundredOwnedGames] alone with the instrumentation argument `ownedPopulation=<that package>`; then the
 * populated cases, including [aMissingRecordedRootIsNeverReplacedByAnother] and
 * [aRecordedRootWhoseIdentityIsNotTheRecordedGrantIsRefused] with the same argument (each refuses on its own synthetic
 * journal and leaves the population exactly as it was); then [cleanupRemovesExactlyTheOwnedPopulation] alone.
 */
@RunWith(AndroidJUnit4::class)
class LibraryOwnedPopulationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun text(id: Int) = chrome.context.getString(id)

    private fun clickable(label: String) =
        ui.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()

    private fun pressText(label: String) {
        val target = ui.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().first().id
        val control = ui.onNode(SemanticsMatcher(label) { it.id == target })
        control.performScrollTo()
        ui.waitForIdle()
        control.performClick()
        ui.waitForIdle()
    }

    /** The app's own Add folder, through the real DocumentsUI choice of the fixture's one owned child. */
    private fun addOwnedChild() {
        openGameFolders(ui)
        chrome.await("Add folder") { clickable(text(R.string.add_folder)) }
        LibraryPickerDiagnostics.around("choose the fixture's '${OwnedPopulation.CHILD}'") {
            FixturePicker(instrumentation).chooseFixtureChild(OwnedPopulation.CHILD) {
                pressText(text(R.string.add_folder))
            }
        }
        // DocumentsUI returns before the result callback finishes the durable Add folder operation.
        chrome.await("the chosen owned folder and its grant are committed") {
            runBlocking {
                LibraryFolderSelection.open(chrome.context).folders().any { it.name == OwnedPopulation.CHILD }
            } && chrome.context.contentResolver.persistedUriPermissions.any {
                it.uri.authority == ScanFixtureProvider.AUTHORITY &&
                    DocumentsContract.getTreeDocumentId(it.uri) ==
                    "${ScanFixtureProvider.ROOT}/${OwnedPopulation.CHILD}"
            }
        }
    }

    /** The app's own Scan games, pressed again only after a Busy answer's scan has ended; no fixed waits. */
    private fun scanOwnedChild(): LibraryScanStatus? {
        chrome.await("Scan games") { clickable(text(R.string.scan_games)) }
        var status: LibraryScanStatus? = null
        for (attempt in 1..SCAN_TRIES) {
            val before = ScanSession.finished.value?.sequence ?: 0L
            pressText(text(R.string.scan_games))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) FixturePicker(instrumentation).declineIfAsked()
            chrome.await("the scan to end", SCAN_MS) {
                (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value
            }
            status = ScanSession.finished.value?.status
            if (status != LibraryScanStatus.Busy) break
        }
        return status
    }

    // 01 (seed1)
    @Test fun seedOneHundredOwnedGames() {
        val population = OwnedPopulation(chrome.context, InstrumentationRegistry.getArguments())
        population.requireOwnedClone()
        chrome.show(Profile.P360, scanFixture = true)
        population.seed(::addOwnedChild, ::scanOwnedChild)
    }

    // 02 (cleanup1)
    @Test fun cleanupRemovesExactlyTheOwnedPopulation() {
        val population = OwnedPopulation(chrome.context, InstrumentationRegistry.getArguments())
        population.requireOwnedClone()
        population.cleanup()
        assertFalse("the owned population journal is gone", population.journal.exists())
    }

    // 03
    @Test fun withoutTheOwnedArgumentNothingIsWritten() {
        val before = runBlocking { LibraryShelf.open(chrome.context).let { it.platforms().first to it.hidden() } }
        val journal = PopulationJournal(File(chrome.context.noBackupFilesDir, REFUSAL_JOURNAL))
        val population = OwnedPopulation(chrome.context, Bundle(), journal)
        assertThrows(AssertionError::class.java) {
            population.seed({ fail("refused before any add") }, {
                throw AssertionError("refused before any scan")
            })
        }
        assertFalse("no journal was opened", journal.exists())
        assertEquals("nothing in the store changed", before,
            runBlocking { LibraryShelf.open(chrome.context).let { it.platforms().first to it.hidden() } })
    }

    /** What a refusal must leave exactly as it was: the store's counts, the listed folders and the fixture grants. */
    private fun observed(): Triple<Pair<Long, Long>, Set<String>, Set<String>> = runBlocking {
        Triple(LibraryShelf.open(chrome.context).let { it.platforms().first to it.hidden() },
            LibraryFolderSelection.open(chrome.context).folders().map { it.id }.toSet(),
            chrome.context.contentResolver.persistedUriPermissions
                .filter { it.uri.authority == ScanFixtureProvider.AUTHORITY }.map { it.uri.toString() }.toSet())
    }

    /** A test-owned synthetic journal of [lines] at its own path, never the population's own. */
    private fun synthetic(name: String, vararg lines: String): PopulationJournal {
        val journal = PopulationJournal(File(chrome.context.noBackupFilesDir, "instrumentation/$name.journal"))
        assertFalse("prerequisite: no earlier '$name' journal is waiting", journal.exists())
        lines.forEach(journal::append)
        return journal
    }

    /** The owned population is in place: one folder, its one fixture grant, exactly the owned games. */
    private fun assertPopulated(state: Triple<Pair<Long, Long>, Set<String>, Set<String>>) =
        assertTrue("prerequisite: the owned population is in place ($state)",
            state.first == ScanFixtureProvider.GAMES.toLong() to 0L && state.second.size == 1 && state.third.size == 1)

    /** Cleanup refuses on [journal]: it fails keeping the journal, marked, and changes nothing else. */
    private fun assertRefusedUntouched(journal: PopulationJournal, before: Any) {
        val refused = assertThrows(AssertionError::class.java) {
            OwnedPopulation(chrome.context, InstrumentationRegistry.getArguments(), journal).cleanup()
        }
        assertTrue("the refusal names the kept journal (${refused.message})",
            refused.message.orEmpty().contains("is kept"))
        assertTrue("the journal is kept, marked unresolved",
            journal.file.readLines().last().startsWith(PopulationJournal.UNRESOLVED))
        assertEquals("nothing was removed or released: counts, folders and grants are as they were", before, observed())
    }

    // 04 (181C1)
    @Test fun cleanupWithoutTheOwnedArgumentReadsAndChangesNothing() {
        val journal = synthetic("population-gate-181c1", "${PopulationJournal.PLAN} 0 0 - -",
            "${PopulationJournal.OUTCOME} ${PopulationJournal.ADD} $GHOST $GHOST_GRANT")
        try {
            val bytes = journal.file.readBytes()
            val before = observed()
            assertThrows(AssertionError::class.java) { OwnedPopulation(chrome.context, Bundle(), journal).cleanup() }
            assertTrue("the journal is untouched", bytes.contentEquals(journal.file.readBytes()))
            assertEquals("nothing was removed or released", before, observed())
        } finally {
            journal.file.delete()
        }
    }

    // 05 (181C1; seeded scope)
    @Test fun aMissingRecordedRootIsNeverReplacedByAnother() {
        OwnedPopulation(chrome.context, InstrumentationRegistry.getArguments()).requireOwnedClone()
        val before = observed()
        assertPopulated(before)
        val journal = synthetic("population-missing-181c1", "${PopulationJournal.PLAN} 0 0 - -",
            "${PopulationJournal.OUTCOME} ${PopulationJournal.ADD} $GHOST ${before.third.single()}")
        try {
            assertRefusedUntouched(journal, before)
        } finally {
            journal.file.delete()
        }
    }

    // 06 (181C1; seeded scope)
    @Test fun aRecordedRootWhoseIdentityIsNotTheRecordedGrantIsRefused() {
        OwnedPopulation(chrome.context, InstrumentationRegistry.getArguments()).requireOwnedClone()
        val before = observed()
        assertPopulated(before)
        val other = DocumentsContract.buildTreeDocumentUri(ScanFixtureProvider.AUTHORITY, OTHER_TREE).toString()
        val journal = synthetic("population-identity-181c1", "${PopulationJournal.PLAN} 0 0 - -",
            "${PopulationJournal.OUTCOME} ${PopulationJournal.ADD} ${before.second.single()} $other")
        try {
            assertRefusedUntouched(journal, before)
        } finally {
            journal.file.delete()
        }
    }

    private companion object {
        const val SCAN_TRIES = 3
        const val SCAN_MS = 240_000L
        const val REFUSAL_JOURNAL = "instrumentation/population-refusal-181.journal"
        const val GHOST = "ghost-root-181c1"
        val GHOST_GRANT = "content://" + ScanFixtureProvider.AUTHORITY + "/tree/ghost"
        const val OTHER_TREE = "scan-fixture/System 1"
    }
}
