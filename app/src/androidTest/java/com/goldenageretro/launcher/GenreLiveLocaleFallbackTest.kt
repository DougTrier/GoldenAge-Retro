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
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline462 (IMP-28.07 qualification only; INV-01/09/19/21/44/51/89/90/93/96/109/117/152/157/161/162/164/166/175/
 * 177/329/332/367): a LIVE, test-owned locale change en-US → tr-TR/az-AZ → en-US over one kept composition, one kept
 * owner and one kept session. Android's global settings and the activity are not changed or recreated; only this
 * test's LocalConfiguration, LocalContext and LocalResources change. The release language set is unapproved, so the
 * shipped English text is the approved fallback, and these tests prove that it stays rendered, that canonical genre
 * IDs, the user's choice, its durable revision and receipts, and the user's own title are independent of the displayed
 * language, and that a display-only change writes nothing. They do not prove any translation, activity recreation,
 * live speech or the production effective voice input (455).
 *
 * Every visible expectation is a literal copied here, never generated from the production mapping or resources under
 * test. Because the fallback text is identical in every locale, each locale wrapper also records which resource IDs
 * were actually looked up THROUGH it ([LocaleView]); after each change the rendered UI must have re-read its words from
 * the new wrapper, otherwise the test fails by name instead of passing on unchanged pixels (a separate window that
 * re-provides its own configuration would otherwise conceal that the live change never reached it).
 */
@RunWith(AndroidJUnit4::class)
class GenreLiveLocaleFallbackTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    /** Composition identity: every token remembered by the one hosting composition (must stay exactly one). */
    private val tokens: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())

    // ---- Literal English fallback (approved shipped copy; never read from the resources under test). ----

    private companion object {
        const val GENRES = "Genres"
        const val ACTION = "Action"
        const val AUTO_SAVE = "Changes save automatically."
        const val SAVED = "Saved"
        const val NO_GENRE = "No genre"
        const val USE_METADATA = "Use metadata"
        const val METADATA_HINT = "Only enabled, qualified metadata can supply genres. No genre is guessed."
        const val TITLE = "Cloud Harbor Dash 0: The Grand Tour of the Forgotten Islands"
        const val NO_DETAILS = "No genre details yet"
        const val LOOK_UP = "Look up details"
        const val THREE_MISSING = "None of the 3 games here has genre details yet, so a genre search can't check them."
        const val NO_MATCH = "No games match"
        const val SPOKEN = "racing games"
        const val STORE = "goldenage-retro.db"
        val EN_US: Locale = Locale.forLanguageTag("en-US")
        val TR_TR: Locale = Locale.forLanguageTag("tr-TR")
        val AZ_AZ: Locale = Locale.forLanguageTag("az-AZ")
    }

    /**
     * A display-only locale view over an EXISTING fixture context. Resources come from a configuration context of the
     * owner (used for nothing else and never exposed); application context, databases, files, no-backup and every
     * other ownership call are the owner's, through ContextWrapper delegation. Its Resources records the string and
     * plural IDs actually read through it, so a test can prove the rendered UI used this locale view.
     */
    private class LocaleView(val owner: Context, val locale: Locale, base: Configuration) : ContextWrapper(owner) {
        val configuration: Configuration = Configuration(base).apply { setLocales(LocaleList(this@LocaleView.locale)) }
        val looked: MutableSet<Int> = Collections.synchronizedSet(mutableSetOf())
        private val localized: Resources = owner.createConfigurationContext(configuration).resources

        // Apps are told not to construct Resources; this test does, to record which strings a locale looks up.
        @Suppress("DEPRECATION")
        private val recording: Resources = object : Resources(localized.assets, localized.displayMetrics,
            localized.configuration) {
            override fun getText(id: Int): CharSequence { looked += id; return super.getText(id) }
            override fun getQuantityText(id: Int, quantity: Int): CharSequence {
                looked += id; return super.getQuantityText(id, quantity)
            }
        }

        override fun getResources(): Resources = recording
        override fun getApplicationContext(): Context = owner.applicationContext
        override fun toString() = "LocaleView(${locale.toLanguageTag()})"
    }

    private val scene = mutableStateOf<LocaleView?>(null)

    private fun view(owner: Context, locale: Locale): LocaleView =
        LocaleView(owner, locale, ui.runOnUiThread { Configuration(ui.activity.resources.configuration) })

    /** Replaces only the test-owned locale view inside the SAME composition, then lets it recompose. */
    private fun switchTo(next: LocaleView) {
        ui.runOnIdle { scene.value = next }
        ui.waitForIdle()
        assertEquals("one hosting composition throughout", 1, tokens.size)
    }

    /** The view really reached the rendered UI: these IDs were re-read through it after the switch. */
    private fun assertRenderedThrough(view: LocaleView, ids: Map<Int, String>) {
        ui.waitForIdle()
        val missing = ids.filterKeys { it !in view.looked }.values
        assertTrue("$view did not reach the rendered UI for $missing: the live configuration never arrived where " +
            "these words are drawn (missing seam if a separate window re-provides its own configuration); " +
            "looked=${view.looked.size}", missing.isEmpty())
    }

    /** Wrapper ownership equals the fixture's, path by path and by the real shared store authority. */
    private fun assertSameOwnership(view: LocaleView, owner: Context) {
        assertSame("application context is the fixture's", owner.applicationContext, view.applicationContext)
        assertEquals("database path", owner.getDatabasePath(STORE).canonicalPath, view.getDatabasePath(STORE).canonicalPath)
        assertEquals("no-backup", owner.noBackupFilesDir.canonicalPath, view.noBackupFilesDir.canonicalPath)
        assertEquals("files", owner.filesDir.canonicalPath, view.filesDir.canonicalPath)
        assertEquals("one shared store owner", ProviderStore.open(owner, STORE).authority,
            ProviderStore.open(view, STORE).authority)
    }

    /** Global Android/JVM locale state that a test-owned change must leave alone. */
    private fun globalLocales(): Pair<String, String> = ui.runOnUiThread {
        ui.activity.resources.configuration.locales.toLanguageTags() to Locale.getDefault().toLanguageTag()
    }

    private fun present(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun assertVisible(vararg texts: String) {
        texts.forEach { assertTrue("\"$it\" is visible; ${tree()}", present(it)) }
    }

    /** No raw resource key, unformatted placeholder or bare no-match text anywhere in the shown trees. */
    private fun assertNoBrokenCopy() {
        val words = ui.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any text") {
            it.config.getOrNull(SemanticsProperties.Text) != null
        }, useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        words.forEach { word ->
            assertFalse("unformatted placeholder: \"$word\"", Regex("%\\d*\\$?[sd]").containsMatchIn(word))
            assertFalse("raw resource key: \"$word\"", Regex("^(genre|voice)_[a-z_]+$").matches(word))
        }
    }

    private fun tree(): String = runCatching { ui.onRoot(useUnmergedTree = true).printToString() }.getOrElse { "$it" }

    // ---- Editor scenes (Task1, Task2): actual GenreEditorDialog, existing GenreEditorFixture/workspace. ----

    /** The exact durable choice as the kept session and an independent public editor both read it. */
    private data class Durable(val identity: Any, val status: LibraryGenreStatus, val durable: List<String>?,
        val known: Boolean, val revision: Long, val receipts: Int, val independent: List<String>?,
        val independentRevision: Long, val independentKnown: Boolean)

    private fun durable(fixture: GenreEditorFixture, session: GenreSession): Durable {
        val stored = session.state.value.stored
        val editor = fixture.editor()
        try {
            val other = editor.state.value
            return Durable(session.identity, stored.status, stored.durable, stored.durableKnown, stored.durableRevision,
                fixture.receiptCount(), other.durable, other.durableRevision, other.durableKnown)
        } finally { editor.close() }
    }

    /**
     * One owned GenreEditorFixture and workspace; the test acquires the game's flow first (so it can hold and observe
     * the exact session the dialog shows; the dialog's acquire returns the same flow), shows the actual dialog under
     * the en-US view, runs [body], then: dispose the composition → release the test's acquisition → fixture.close()
     * (clears the ViewModelStore, drains and closes the shared store, erases only its root). A body failure stays
     * primary; a cleanup failure is suppressed onto it or fails alone.
     */
    private fun editorScene(body: (GenreEditorFixture, GenreSession, StateFlow<GenreOpenState>) -> Unit) {
        val fixture = GenreEditorFixture()
        var workspace: GenreWorkspace? = null
        var acquired: StateFlow<GenreOpenState>? = null
        var primary: Throwable? = null
        val visible = mutableStateOf(true)
        try {
            val owner = fixture.workspace().also { workspace = it }
            val game = fixture.games[0]
            assertEquals("the fictional title literal", TITLE, game.title)
            val flow = fixture.main { owner.acquire(game.gameId, game.identityLinkRevision, game.editable) }
            acquired = flow
            val opened = runBlocking { withTimeout(20_000) { flow.first { it != GenreOpenState.Loading } } }
            assertTrue("the actual editor opens: $opened", opened is GenreOpenState.Opened)
            val session = (opened as GenreOpenState.Opened).session
            scene.value = view(fixture.context, EN_US)
            ui.runOnUiThread {
                ui.activity.setContent {
                    val token = remember { Any() }
                    SideEffect { tokens += token }
                    val current = checkNotNull(scene.value)
                    CompositionLocalProvider(LocalContext provides current,
                        LocalConfiguration provides current.configuration,
                        LocalResources provides current.resources) {
                        if (visible.value) GenreEditorDialog(theme, game, owner) { visible.value = false }
                    }
                }
            }
            ui.waitUntil(20_000) { present(AUTO_SAVE) }
            body(fixture, session, flow)
            assertSame("the dialog's flow still holds the same session",
                session, (flow.value as? GenreOpenState.Opened)?.session)
        } catch (failure: Throwable) {
            primary = failure; throw failure
        } finally {
            try {
                ui.runOnUiThread { visible.value = false; ui.activity.setContent { } }
                ui.waitForIdle()
                val held = workspace
                val flow = acquired
                if (held != null && flow != null) fixture.main { held.release(fixture.games[0].gameId, flow) }
                fixture.close()
            } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
        }
    }

    /** The visible editor in English, with the user's own title untranslated and Action saved. */
    private fun assertEnglishEditor(vararg status: String) {
        assertVisible(GENRES, AUTO_SAVE, TITLE, *status)
        ui.onNodeWithTag("genre-action").assertIsOn()
        assertTrue("the Action row reads \"$ACTION\"",
            ui.onAllNodes(hasTestTag("genre-action") and hasText(ACTION)).fetchSemanticsNodes().size == 1)
        assertNoBrokenCopy()
    }

    /**
     * Task1: Action chosen through the editor's ordinary checkbox, acknowledged by the real writer; then en-US →
     * tr-TR → en-US in the same composition, owner and session. English fallback and the untranslated title stay
     * visible, the words are re-read through each new view, and the canonical choice, identity, revision and receipt
     * count are exactly unchanged: a display-only change writes nothing.
     */
    @Test fun liveLocaleChangeKeepsTheEditorsCanonicalChoiceAndEnglishFallback() = editorScene { fixture, session, flow ->
        val global = globalLocales()
        assertEquals("a fresh store has no receipt", 0, fixture.receiptCount())
        val start = session.state.value.stored.durableRevision
        ui.onNodeWithTag("genre-action").performClick()
        ui.waitUntil(20_000) {
            val stored = session.state.value.stored
            stored.status == LibraryGenreStatus.KEPT && stored.durableKnown && stored.durable == listOf("action") &&
                stored.durableRevision > start && present(SAVED)
        }
        val chosen = durable(fixture, session)
        assertEquals("the real writer recorded exactly one receipt", 1, chosen.receipts)
        assertEquals(listOf("action"), chosen.durable)
        assertEquals("independent public editor agrees", Pair(listOf("action"), chosen.revision),
            Pair(chosen.independent, chosen.independentRevision))
        assertEquals(fixture.identity(0), chosen.identity)
        assertEnglishEditor(SAVED)

        for (locale in listOf(TR_TR, EN_US)) {
            val next = view(fixture.context, locale)
            assertSameOwnership(next, fixture.context)
            switchTo(next)
            assertRenderedThrough(next, mapOf(R.string.genre_title to GENRES, R.string.genre_auto_save to AUTO_SAVE,
                R.string.genre_saved to SAVED, R.string.genre_label_action to ACTION))
            assertEnglishEditor(SAVED)
            assertSame("same session", session, (flow.value as? GenreOpenState.Opened)?.session)
            assertEquals("display-only change: identical durable choice, revision and receipts at $locale",
                chosen, durable(fixture, session))
        }
        assertEquals("global locales untouched", global, globalLocales())
    }

    /**
     * Task2: the real No genre action makes a durable explicit empty; en-US → az-AZ keeps it and its receipt count;
     * then the real Use metadata action (while az-AZ is shown) makes an acknowledged durable reset (null, distinct
     * from empty) with one more receipt; az-AZ → en-US keeps that reset, identity, revision and receipts exactly.
     */
    @Test fun explicitEmptyAndMetadataResetStayDistinctAcrossLiveLocaleChanges() = editorScene { fixture, session, flow ->
        val global = globalLocales()
        val start = session.state.value.stored.durableRevision
        ui.onNodeWithText(NO_GENRE).performClick()
        ui.waitUntil(20_000) {
            val stored = session.state.value.stored
            stored.status == LibraryGenreStatus.KEPT && stored.durableKnown && stored.durable == emptyList<String>() &&
                stored.durableRevision > start && present(SAVED)
        }
        val empty = durable(fixture, session)
        assertEquals(emptyList<String>(), empty.durable)
        assertTrue("explicit empty is a known durable value", empty.known && empty.independentKnown)
        assertEquals(emptyList<String>(), empty.independent)
        assertEquals("one receipt for the explicit empty", 1, empty.receipts)
        assertVisible(GENRES, AUTO_SAVE, TITLE, NO_GENRE, SAVED)
        assertFalse("explicit empty is not the metadata reset", present(METADATA_HINT))

        val az = view(fixture.context, AZ_AZ)
        assertSameOwnership(az, fixture.context)
        switchTo(az)
        assertRenderedThrough(az, mapOf(R.string.genre_title to GENRES, R.string.genre_none to NO_GENRE,
            R.string.genre_saved to SAVED))
        assertVisible(GENRES, AUTO_SAVE, TITLE, NO_GENRE, SAVED)
        assertFalse(present(METADATA_HINT))
        assertNoBrokenCopy()
        assertEquals("az-AZ display wrote nothing", empty, durable(fixture, session))

        ui.onNodeWithText(USE_METADATA).performClick()
        ui.waitUntil(20_000) {
            val stored = session.state.value.stored
            stored.status == LibraryGenreStatus.KEPT && stored.durableKnown && stored.durable == null &&
                stored.durableRevision > empty.revision && present(SAVED)
        }
        val reset = durable(fixture, session)
        assertEquals("reset is null, not empty", null, reset.durable)
        assertTrue("the reset is a known durable value", reset.known && reset.independentKnown)
        assertEquals(null, reset.independent)
        assertEquals("exactly one more receipt for the reset", empty.receipts + 1, reset.receipts)
        assertEquals(empty.identity, reset.identity)
        assertVisible(METADATA_HINT, SAVED)

        val en = view(fixture.context, EN_US)
        assertSameOwnership(en, fixture.context)
        switchTo(en)
        assertRenderedThrough(en, mapOf(R.string.genre_title to GENRES, R.string.genre_metadata_hint to METADATA_HINT,
            R.string.genre_saved to SAVED))
        assertVisible(GENRES, AUTO_SAVE, TITLE, USE_METADATA, METADATA_HINT, SAVED)
        assertNoBrokenCopy()
        assertSame("same session", session, (flow.value as? GenreOpenState.Opened)?.session)
        assertEquals("en-US display kept the reset, identity, revision and receipts", reset, durable(fixture, session))
        assertEquals("global locales untouched", global, globalLocales())
    }

    // ---- Task3: actual VoiceScreen over a literal no-genres library. ----

    private fun game(title: String, platform: String = "super-nintendo") =
        SearchGame(UUID.randomUUID().toString(), title, platform, emptySet(), false)

    /** Immutable literal library; fictional titles, none containing a genre word. */
    private val noGenres = listOf(game("Cloud Harbor Dash"), game("Sunset Karts"), game("Deep Orbit", "playstation"))

    /** Exact raw/user/source/receipt state of the owned fixture and the real Voice switch (read only). */
    private data class Untouched(val source: Any, val receipts: Long, val raw: ScraperGenreSignOutFixture.RawSource,
        val users: List<List<String>>, val voiceSwitch: Boolean)

    private fun untouched(owned: ScraperGenreSignOutFixture) = Untouched(
        runBlocking { owned.genres.source.state() },
        owned.genres.database().use { db ->
            db.prepare("SELECT COUNT(*) FROM operation_receipt").use { check(it.step()); it.getLong(0) }
        },
        owned.rawSource(), owned.games.indices.map { owned.rawUser(it) },
        VoiceSwitch.on(instrumentation.targetContext))

    /**
     * Task3: the actual VoiceScreen inside the existing ScraperGenreSignOutFixture context (VoiceScreen opens the
     * ordinary app store through the launch journal), with the hosting activity's real ActivityResultRegistry and the
     * existing explicit hooks: literal library read, recognizer/permission/input checks that are never exercised,
     * effects/choice/controller/Look up recorders. No Y, key, microphone, permission, account, network, source write,
     * launch or Look up activation. "racing games" is searched once; en-US → tr-TR → en-US keeps the same scene,
     * controller and single library read, and the English heading, exact three-game plural and Look up details stay.
     */
    @Test fun voiceMissingGenreEnglishPluralSurvivesLiveLocaleChanges() {
        val owned = ScraperGenreSignOutFixture()
        val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
        val chosen = Collections.synchronizedList(mutableListOf<String>())
        val controllers: MutableSet<VoiceController> = Collections.newSetFromMap(IdentityHashMap())
        val reads = AtomicInteger()
        val lookUps = AtomicInteger()
        var primary: Throwable? = null
        try {
            val global = globalLocales()
            val before = untouched(owned)
            val en = view(owned.context, EN_US)
            assertSameOwnership(en, owned.context)
            scene.value = en
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    val token = remember { Any() }
                    SideEffect { tokens += token }
                    val current = checkNotNull(scene.value)
                    CompositionLocalProvider(LocalContext provides current,
                        LocalConfiguration provides current.configuration,
                        LocalResources provides current.resources,
                        LocalActivityResultRegistryOwner provides activity) {
                        VoiceScreen(theme, clock = { 1_000L }, permittedCheck = { true },
                            recognizerCheck = { Recognizer.OnDevice }, inputCheck = { VoiceInput.Available },
                            effects = { effects += it }, restoreQuery = SPOKEN,
                            library = { reads.incrementAndGet(); SearchLibraryRead.Ready(noGenres) },
                            onChosen = { game, _ -> chosen += game.gameId }, onController = { controllers += it },
                            onLookUpDetails = { lookUps.incrementAndGet() })
                    }
                }
            }
            ui.waitUntil(10_000) { present(NO_DETAILS) || present(NO_MATCH) }
            assertEnglishVoice()
            assertRenderedThrough(en, mapOf(R.string.voice_genre_none to NO_DETAILS,
                R.plurals.voice_genre_all_missing to THREE_MISSING, R.string.voice_look_up_details to LOOK_UP))
            assertEquals("one library read for the one search", 1, reads.get())
            assertEquals("one controller", 1, controllers.size)
            val controller = controllers.single()

            for (locale in listOf(TR_TR, EN_US)) {
                val next = view(owned.context, locale)
                assertSameOwnership(next, owned.context)
                switchTo(next)
                assertRenderedThrough(next, mapOf(R.string.voice_genre_none to NO_DETAILS,
                    R.plurals.voice_genre_all_missing to THREE_MISSING, R.string.voice_look_up_details to LOOK_UP))
                assertEnglishVoice()
                assertEquals("no new search at $locale", 1, reads.get())
                assertSame("same controller at $locale", controller, controllers.single())
            }

            assertEquals("nothing captured", emptyList<TalkEffect>(), effects.filterIsInstance<TalkEffect.Start>())
            assertEquals("nothing chosen or launched", emptyList<String>(), chosen.toList())
            assertEquals("Look up details never activated", 0, lookUps.get())
            assertEquals("raw/user/source/receipt state and Voice switch exactly untouched", before, untouched(owned))
            assertEquals("global locales untouched", global, globalLocales())
        } catch (failure: Throwable) {
            primary = failure; throw failure
        } finally {
            try {
                ui.runOnUiThread { ui.activity.setContent { } }
                ui.waitForIdle()
                runBlocking { owned.finish() }
            } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
        }
    }

    private fun assertEnglishVoice() {
        assertVisible(NO_DETAILS, THREE_MISSING, LOOK_UP)
        assertFalse("never a bare no-match", present(NO_MATCH))
        assertNotNull(ui.onAllNodes(hasText(LOOK_UP)).fetchSemanticsNodes().firstOrNull())
        assertNoBrokenCopy()
    }
}
