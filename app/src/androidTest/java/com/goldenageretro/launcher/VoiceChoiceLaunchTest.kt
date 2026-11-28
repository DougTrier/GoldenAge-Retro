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
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A spoken choice started through the real launch (IMP-28.03, baseline 527; INV-163, INV-164, INV-162, INV-177). Unlike
 * [VoiceChoiceWiringTest], the screen's onChosen hook is left null, so the choice runs the screen's own send into the real
 * [GameLauncher] class: its preparation, durable journal and dispatch. Only what the launcher reads about the world is a
 * test-owned fixture: this test's own journals, a synthetic library and game files, one installed PPSSPP route, and a
 * recorder in place of Android's start, so no emulator is ever started. Library's Play makes the same launcher call
 * (`LibraryBrowser.play`: `launch(LaunchTarget(id, platform), RETURN_LIBRARY, null)`), made here for the same game on an
 * identical fixture over a second journal of its own. This proves which request would have been handed to Android and
 * what was journalled, never that a game ran.
 */
@RunWith(AndroidJUnit4::class)
class VoiceChoiceLaunchTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val now = AtomicLong(1_000)
    private val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
    @Volatile private var controller: VoiceController? = null
    // This test's own journals, never the app's: one for the voice launch, one for Library's Play of the same game.
    private val voiceJournal = CapabilityJournal280(context)
    private val libraryJournal = CapabilityJournal280(context)
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ARoms"
    // Synthetic PSP games with stable IDs whose titles differ only by number, so only the spoken place picks one.
    private val games = (1..5).map { SearchGame(UUID.randomUUID().toString(), "Star Racer %02d".format(it), "psp") }

    private fun document(game: SearchGame) = "1234-ABCD:Roms/PSP/${game.title}.iso"
    private fun present(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun count(n: Int) = context.resources.getQuantityString(R.plurals.voice_count, n, "$n")

    private var previousVoiceOn = true
    @Before fun voiceOn() { previousVoiceOn = VoiceSwitch.on(context); VoiceSwitch.set(context, true) }
    @After fun restore() {
        VoiceSwitch.set(context, previousVoiceOn)
        runBlocking { voiceJournal.delete(); libraryJournal.delete() }
    }

    /**
     * The launcher as these games reach it: one installed PPSSPP route with an available entry point, each game's file
     * present under a held folder grant, and no emulator chosen, so the single route is sent (as in
     * [PlaySessionWiringTest]). Every start is recorded in [sent]; nothing is read from an emulator on the device.
     */
    private fun launcher(journal: CapabilityJournal280, sent: MutableList<Intent>): GameLauncher {
        val absent = LaunchPreference(null, null, null, 0)
        val snapshots = ConcurrentHashMap<String, LaunchChoiceSnapshot>()
        val sources = games.associate { it.gameId to LaunchSource.Ready(tree, document(it), it.title, it.platformId) }
        return GameLauncher(context, journal.launches, installedVersion = { "1.18.1" }, start = { sent += it },
            routes = { system -> EmulatorRoutes.forSystem(system).filter { it.id == "ppsspp.view" } },
            now = { 1_000L }, sourceOf = { id -> sources[id] ?: LaunchSource.NotInLibrary }, later = { _, _ -> },
            installationIdentity = { "owned-voice527-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true },
            readPreferences = { game, system ->
                snapshots.getOrPut("$game/$system") {
                    LaunchChoiceSnapshot(UUID.randomUUID(), 1, game, system, UUID.randomUUID(), 1, absent, absent)
                }
            })
    }

    /** Voice search over [library], with onChosen left null: a choice goes to [launcher]. */
    private fun screen(launcher: GameLauncher, library: List<SearchGame> = games) {
        controller = null
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column(Modifier.fillMaxSize()) {
                    VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true },
                        recognizerCheck = { Recognizer.OnDevice }, inputCheck = { VoiceInput.Available },
                        effects = { e -> effects += e }, library = { SearchLibraryRead.Ready(library) },
                        onController = { c -> controller = c }, gameLauncher = launcher)
                }
            }
        }
        ui.waitUntil(5_000) { controller != null && ui.activity.unhandledY != null }
    }

    /** Y pressed through MainActivity's route; returns the session the press opened. */
    private fun hold(): Long {
        val before = effects.size
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(true) }
        ui.waitForIdle()
        return effects.drop(before).filterIsInstance<TalkEffect.Start>().single().session
    }
    private fun release() { ui.runOnUiThread { ui.activity.unhandledY!!.invoke(false) }; ui.waitForIdle() }
    /** Final words through the controller's own session check, as the recognizer delivers them. */
    private fun say(text: String) {
        val session = hold()
        release()
        ui.runOnUiThread { controller!!.deliver(session, text) }
        ui.waitForIdle()
    }

    @Test fun aSpokenNumberStartsThatExactGameOnceThroughTheRealLauncherAsLibraryPlayDoes() {
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        screen(launcher(voiceJournal, sent))
        // The send checks that its window is still in front, as a press would.
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        say("star racer")
        ui.waitUntil(5_000) { present(count(games.size)) }
        val order = (voiceSearch("star racer", SearchLibraryRead.Ready(games)) as VoiceOutcome.Results).all.map { it.game }
        assertEquals("every game is listed", games.toSet(), order.toSet())
        assertTrue("a search starts nothing", sent.isEmpty())

        // Not the highlighted first row: the third, by its spoken place.
        val target = order[2]
        say("number three")
        try {
            ui.waitUntil(5_000) { sent.isNotEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            val latest = runBlocking { voiceJournal.launches.latest() }
            throw AssertionError("the spoken choice never reached the launcher's start; journal: $latest", timeout)
        }
        // A full second more: one spoken choice is one start.
        repeat(10) { Thread.sleep(100); ui.waitForIdle(); assertEquals("one choice, one start", 1, sent.size) }
        val voiceIntent = sent.single()
        assertEquals("exactly the game chosen, by its place",
            DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree), document(target)), voiceIntent.data)
        assertEquals("through the PPSSPP route", "org.ppsspp.ppsspp", voiceIntent.component?.packageName)

        val voiceRecord = requireNotNull(runBlocking { voiceJournal.launches.latest() })
        assertEquals(target.gameId, voiceRecord.gameId)
        assertEquals("ppsspp.view", voiceRecord.route)
        assertEquals("recorded before dispatch and acknowledged", LaunchState.Dispatched, voiceRecord.state)
        assertEquals("the return comes back to Voice search", RETURN_VOICE, voiceRecord.returnSurface)
        assertNull("INV-162: no heard words are journalled", voiceRecord.returnQuery)
        assertEquals("one journal record for one choice", 1, runBlocking { voiceJournal.rows() }.size)

        // Library's Play of the same game: the same call LibraryBrowser.play makes, on an identical fixture.
        val librarySent = Collections.synchronizedList(mutableListOf<Intent>())
        val outcome = runBlocking {
            launcher(libraryJournal, librarySent).launch(LaunchTarget(target.gameId, target.platformId), RETURN_LIBRARY, null)
        }
        assertTrue("$outcome", outcome is LaunchOutcome.Sent && outcome.returnRecorded)
        val libraryIntent = librarySent.single()
        assertTrue("the same action, data, component and categories", voiceIntent.filterEquals(libraryIntent))
        assertEquals("the same flags and extras", libraryIntent.toUri(Intent.URI_INTENT_SCHEME),
            voiceIntent.toUri(Intent.URI_INTENT_SCHEME))
        val libraryRecord = requireNotNull(runBlocking { libraryJournal.launches.latest() })
        assertEquals(RETURN_LIBRARY, libraryRecord.returnSurface)
        assertEquals("the same record but for its own ID and the page the return comes back to",
            libraryRecord.copy(launchId = voiceRecord.launchId, returnSurface = RETURN_VOICE), voiceRecord)
    }

    /**
     * A game with no system yet (INV-439, baseline 527): choosing it by voice shows Library's own needs-system message and
     * sends nothing, rather than the launcher's refusal, which would only say to try again.
     */
    @Test fun aGameWithNoSystemSaysSoAsLibraryPlayDoesAndSendsNothing() {
        val lone = SearchGame(UUID.randomUUID().toString(), "Moon Racer", "")
        val sent = Collections.synchronizedList(mutableListOf<Intent>())
        screen(launcher(voiceJournal, sent), listOf(lone))
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        say("moon racer")
        ui.waitUntil(5_000) { present(count(1)) }
        say("number one")
        val needs = context.getString(R.string.launch_needs_system)
        try {
            ui.waitUntil(5_000) { present(needs) }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("the needs-system message was not shown", timeout)
        }
        repeat(10) { Thread.sleep(100); ui.waitForIdle(); assertTrue("nothing is sent", sent.isEmpty()) }
        assertEquals("nothing is journalled", 0, runBlocking { voiceJournal.rows() }.size)
    }
}
