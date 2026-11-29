/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.printToString
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorAvailability
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

/**
 * IMPLEMENTATION-BASELINE-304: Actual Library game return proof (real external activity, no synthetic test seams).
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterGameReturnTest {
    @get:Rule
    val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = chrome.context

    @Test
    fun realGameFilterReturn() {
        val pspRoute = checkNotNull(EmulatorRoutes.forSystem("psp").firstOrNull { it.id == "ppsspp.view" }) {
            "prerequisite: ppsspp.view route must be available"
        }
        assertEquals("prerequisite: route must be PPSSPP 1.18.1", "1.18.1", context.packageManager.getPackageInfo(pspRoute.packageName, 0).versionName)

        val entryPoint = EmulatorAvailability(context).entryPoint(pspRoute)
        assertTrue("prerequisite: ppsspp.view must be enabled/exported for current user", entryPoint)

        var beforeTaskId = -1
        var beforeActivity: MainActivity? = null
        ui.activityRule.scenario.onActivity {
            beforeActivity = it
            beforeTaskId = it.taskId
        }
        requireNotNull(beforeActivity)

        // Choose Library on the actual shell; another remembered page is not evidence of a missing platform picker.
        val libraryTab = hasText(context.getString(R.string.library)) and hasClickAction()
        chrome.await("actual Library navigation is ready") { ui.onAllNodes(libraryTab).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(libraryTab).onFirst().performClick()
        chrome.await("actual Library search field is ready") {
            ui.onAllNodes(hasContentDescription(LibraryChromeHarness.FIELD), useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }

        // 1. Select the exact PSP platform from the sidebar/pull-down
        val pspName = SearchLibrary.systemName("psp")
        val pspRow = hasText(pspName) and hasClickAction()
        val allLabel = context.getString(R.string.browser_all_platforms)
        val all = hasText(allLabel) and hasClickAction()

        if (ui.onAllNodes(all).fetchSemanticsNodes().isEmpty()) {
            chrome.await("compact layout offers Platforms pull-down") { chrome.dropdowns() == 1 }
            chrome.pressPlatform()
        }

        val holder = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and hasAnyDescendant(all)
        chrome.await("platform list holds the All row") {
            try { ui.onAllNodes(holder).fetchSemanticsNodes().isNotEmpty() } catch (e: IllegalStateException) { false }
        }
        val listId = ui.onAllNodes(holder).fetchSemanticsNodes().first().id
        val list = chrome.byId(listId)
        val listedPsp = pspRow and hasAnyAncestor(list)
        ui.onNode(list).performScrollToNode(listedPsp)
        ui.waitForIdle()
        chrome.await("selectable PSP row") {
            try { ui.onAllNodes(listedPsp).fetchSemanticsNodes().size == 1 } catch (e: IllegalStateException) { false }
        }
        val pspNode = ui.onAllNodes(listedPsp).fetchSemanticsNodes().single()
        chrome.press({ pspNode }, "PSP platform row")

        val platformOnlyText = context.getString(R.string.browser_filter_showing, pspName)
        chrome.await("filter shows platform") {
            try { ui.onAllNodes(hasText(platformOnlyText)).fetchSemanticsNodes().isNotEmpty() } catch (e: IllegalStateException) { false }
        }

        // 2. Type "Bomberman"
        val words = "Bomberman"
        chrome.typeWords(words)

        val wordsInText = context.getString(
            R.string.browser_filter_showing,
            listOf(pspName, context.getString(R.string.browser_filter_words, words)).joinToString(" · ")
        )
        val showAll = hasContentDescription(context.getString(R.string.browser_show_all_name))
        chrome.await("active search filter offers Show all and correct text") {
            try {
                ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodes(hasText(wordsInText)).fetchSemanticsNodes().isNotEmpty()
            } catch (e: IllegalStateException) { false }
        }

        val launches = runBlocking { GameLaunches.open(context) }
        val beforeLatest = runBlocking { launches.latest() }

        val read = runBlocking { SearchLibrary.read(context) }
        assertTrue("prerequisite: current library read is Ready", read is SearchLibraryRead.Ready)
        val matchingGames = (read as SearchLibraryRead.Ready).games.filter {
            it.title.contains(words, ignoreCase = true) && !it.hidden && SearchLibrary.canonicalSystem(it.platformId) == "psp"
        }
        if (matchingGames.size != 1) org.junit.Assert.fail("prerequisite: exact single-result shown blocker")
        val bomberman = matchingGames.first()
        val beforePreferences = runBlocking { launches.preferences().read(bomberman.gameId, "psp") }
        val offered = runBlocking { com.goldenageretro.launcher.launch.GameLauncher.open(context)
            .readOptions(com.goldenageretro.launcher.launch.LaunchTarget(bomberman.gameId, "psp")) }
        assertTrue("prerequisite: exact current launch options are readable",
            offered is com.goldenageretro.launcher.launch.OptionsOutcome.Ready)
        val choices = (offered as com.goldenageretro.launcher.launch.OptionsOutcome.Ready).choices
        val automatic = when (choices.reason) {
            com.goldenageretro.launcher.launch.RouteChoiceReason.Current -> choices.options.single { it.current }
            com.goldenageretro.launcher.launch.RouteChoiceReason.SingleEmulator -> checkNotNull(choices.automaticDefault)
            else -> error("prerequisite: this test cannot change a durable emulator choice or bypass a chooser")
        }
        assertEquals("prerequisite: normal Play must select the qualified route", "ppsspp.view", automatic.routeId)

        val source = runBlocking { launches.source(bomberman.gameId) }
        val readySource = source as? LaunchSource.Ready
        assertNotNull("prerequisite: launch source must be Ready", readySource)
        val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(readySource!!.treeUri.toUri(), readySource.documentId)
        context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
            assertNotNull("prerequisite: readable document file descriptor", fd)
        } ?: org.junit.Assert.fail("prerequisite: document must be readable")

        // 3. Read exact media title via art API or use fail block if missing
        val art = com.goldenageretro.launcher.art.GameArt.shared(context)
        val cardArt = runBlocking { art.cardOrEmpty(bomberman.gameId, 1) }

        val label = com.goldenageretro.launcher.GameTitles.release(bomberman.title, cardArt.media?.title)
        // Independently build the localized descriptive name; do not invoke a Composable outside composition.
        val description = when {
            !label.qualifiers.isNullOrBlank() && label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
                context.getString(R.string.release282_selection_full, label.title, label.qualifiers, label.sourceLabel)
            !label.qualifiers.isNullOrBlank() ->
                context.getString(R.string.release282_selection_qualifiers, label.title, label.qualifiers)
            label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
                context.getString(R.string.release282_selection_source, label.title, label.sourceLabel)
            else -> label.title
        }
        val selectionName = context.getString(R.string.release282_selection_numbered, 1L, description)
        val playDescription = context.getString(R.string.card_play_game, selectionName)

        val gameRow = hasContentDescription(playDescription)
        // The real IME reduces the lazy grid to its leading local-results rows. Dismiss only that keyboard,
        // then reveal the exact game in the real grid; a not-yet-composed item is not a missing launch action.
        if (chrome.keyboardUp()) {
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            chrome.await("keyboard has closed without leaving Library") { !chrome.keyboardUp() && chrome.resumed() }
        }
        try {
            // Domain read readiness does not prove the independently running UI query has completed.
            // Wait for its localized Ready count after IME/layout changes before scrolling the lazy grid.
            // The Games header is itself lazy and may be below the viewport. The non-lazy footer is
            // rendered only for LibraryQuery.Ready, so it is the observable readiness prerequisite.
            val one = java.text.NumberFormat.getIntegerInstance(context.resources.configuration.locales[0]).format(1)
            val readyGames = hasText(context.resources.getQuantityString(R.plurals.browser_found, 1, one))
            chrome.await("actual displayed game query has completed with one result") {
                ui.onAllNodes(readyGames).fetchSemanticsNodes().size == 1 &&
                    ui.onAllNodes(hasText(context.getString(R.string.browser_searching)))
                        .fetchSemanticsNodes().isEmpty()
            }
            ui.onNodeWithTag(BROWSER_GRID).performScrollToNode(gameRow)
            chrome.await("Bomberman row is visible") {
                try { ui.onAllNodes(gameRow).fetchSemanticsNodes().isNotEmpty() } catch (e: IllegalStateException) { false }
            }
        } catch (failure: AssertionError) {
            // Private instrument log only; preserve the assertion and inspect the actual rendered action, never guess a match.
            println("Expected actual Play description: $playDescription")
            println(ui.onRoot(useUnmergedTree = true).printToString(maxDepth = 12))
            throw failure
        }
        val node = ui.onAllNodes(gameRow).fetchSemanticsNodes().first()
        chrome.press({ node }, "Bomberman row")

        // Android dispatch is not gameplay proof; independently verify which external package has the foreground.
        chrome.await("PPSSPP actually owns the foreground") {
            instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == pspRoute.packageName && !chrome.resumed()
        }
        chrome.await("LaunchState.Dispatched recorded") {
            val current = runBlocking { launches.latest() }
            current != null && current.launchId != beforeLatest?.launchId && current.state == LaunchState.Dispatched
        }

        val afterLatest = runBlocking { launches.latest() }
        assertNotNull("Launch record must exist", afterLatest)
        assertEquals("Launch record gameId must match", bomberman.gameId, afterLatest!!.gameId)
        assertEquals("Launch record platformId must match", bomberman.platformId, afterLatest.platformId)
        assertEquals("Launch record emulator package must match", pspRoute.packageName, afterLatest.emulatorPackage)
        assertEquals("Launch record emulator version must match", "1.18.1", afterLatest.emulatorVersion)
        assertEquals("Launch record route must match", "ppsspp.view", afterLatest.route)

        // Observe a real external session long enough to capture loaded content before Home. Every
        // sample still requires the exact emulator foreground; elapsed time alone is never render proof.
        // Root reviews the bounded frame sequence independently; a black transition is not title proof.
        val captureDir = Files.createTempDirectory(context.cacheDir.toPath(), "closure304-")
        fun capture(name: String) {
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "takeScreenshot returned null" }
            try {
                File(captureDir.toFile(), name).outputStream().use { out ->
                    assertTrue("PNG compression/write success", bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
                }
            } finally {
                bitmap.recycle()
            }
        }
        repeat(30) { second ->
            android.os.SystemClock.sleep(1_000)
            assertEquals("qualified emulator retains the foreground during capture observation",
                pspRoute.packageName, instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString())
            assertTrue("Goldenage remains out of the foreground", !chrome.resumed())
            if ((second + 1) % 5 == 0) capture("game_${second + 1}s.png")
        }
        capture("game_dispatched.png")

        File(captureDir.toFile(), "dispatch_record.txt").writeText(
            "${android.os.Build.MANUFACTURER}/${android.os.Build.MODEL}/${android.os.Build.HARDWARE}; " +
                "Android ${android.os.Build.VERSION.RELEASE}/API ${android.os.Build.VERSION.SDK_INT}\n" +
                "source=$readySource\nlaunch=$afterLatest\nQualification=route/filter transport only; render review NOT_RUN\n",
        )
        android.util.Log.i("GoldenageQualification", "Private game capture: ${captureDir.fileName}")

        // Return Home
        assertTrue("Home accepted", instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        chrome.await("Home brings another app forward") {
            val foreground = try { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() } catch (e: IllegalStateException) { null }
            foreground != null && foreground != context.packageName && !chrome.resumed()
        }

        val launchIntent = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals("no task clearing flags", 0, launchIntent.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT))
        context.startActivity(launchIntent)

        chrome.await("Goldenage task in front again") {
            val foreground = try { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() } catch (e: IllegalStateException) { null }
            foreground == context.packageName && chrome.resumed()
        }

        var afterTaskId = -1
        var afterActivity: MainActivity? = null
        ui.activityRule.scenario.onActivity {
            afterActivity = it
            afterTaskId = it.taskId
        }
        assertEquals("same original taskId", beforeTaskId, afterTaskId)
        assertTrue("same activity instance", beforeActivity === afterActivity)

        assertEquals("no second dispatch on return", afterLatest.launchId, runBlocking { launches.latest() }?.launchId)
        assertEquals("no durable emulator preference mutation", beforePreferences,
            runBlocking { launches.preferences().read(bomberman.gameId, "psp") })
        assertEquals("typed filter retained", words, ui.onAllNodes(hasContentDescription(LibraryChromeHarness.FIELD), useUnmergedTree = true)
            .fetchSemanticsNodes().single().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
        chrome.await("filter intact") {
            try {
                ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodes(hasText(wordsInText)).fetchSemanticsNodes().isNotEmpty()
            } catch (e: IllegalStateException) { false }
        }
    }
}
