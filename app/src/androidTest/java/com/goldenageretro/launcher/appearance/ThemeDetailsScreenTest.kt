/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.onFirst
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.FoundationShell
import com.goldenageretro.launcher.GAME_HEADING
import com.goldenageretro.launcher.GameTitles
import com.goldenageretro.launcher.GameViewHeld
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.OpenScrapeOffers
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.SettingsCategory882
import com.goldenageretro.launcher.art.ArtFetches
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrollIfNeeded
import com.goldenageretro.launcher.selectSettingsCategory
import com.goldenageretro.launcher.transfer.Receiving
import com.goldenageretro.launcher.transfer.Request
import com.goldenageretro.launcher.transfer.ThemeColorSession
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real private two-file Library, shared native renderer and scoped root/session; no personal game is launched. */
@RunWith(AndroidJUnit4::class)
class ThemeDetailsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var root: File
    private lateinit var fixture: ThemeWallFixture
    private lateinit var session: ThemeColorSession
    private val peer = "details-screen-test-peer"
    private val worker = Executors.newSingleThreadExecutor()
    private var canaryId: String? = null
    private var previousOffer: ScrapeLookup.Found? = null

    /** Isolate appearance and actual public Library/art readers under new UUID stores; keep Activity ownership native. */
    @Before fun actualLibrary() {
        check(ui.activity.packageName == "com.goldenageretro.launcher.themeproof")
        root = File(ui.activity.cacheDir, "details-screen-" + UUID.randomUUID()).apply { check(mkdir()) }
        File(root, "appearance.json").apply {
            writeText(JSONObject().put("schema", 1).put("revision", 0).put("look", JSONObject()
                .put("overrides", JSONObject().put("image.backdrop", "none").put("color.background", "#071c32"))
                .put("backdrops", JSONObject())).toString())
            Appearance.load(this)
        }
        fixture = ThemeWallFixture(ui.activity)
        val bundled = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { it.setContent {
            val look by Appearance.shown.collectAsState()
            CompositionLocalProvider(LocalContext provides fixture.context) {
                FoundationShell(Appearance.theme(bundled, look)) { false }
            }
        } }
        click(R.string.settings)
        selectSettingsCategory(ui, SettingsCategory882.LOOK)
        click(R.string.look_title); click(R.string.theme_color_title)
        ui.waitUntil(10_000) { com.goldenageretro.launcher.transfer.Transfer.localAddress(ui.activity) != null }
        click(R.string.theme_color_start)
        ui.waitUntil(10_000) { ComputerThemeEditor.now.value is Receiving.Open }
        session = ThemeColorSession(ui.activity).also { it.claim(peer) }
        ui.waitUntil(10_000) { ThemeContexts.registry.current()?.snapshot() != null }
        awaitInitialViews()
        navigate("library")
    }

    /** Close the actual receiver/UI before draining only this fixture's stores and synthetic global canaries. */
    @After fun restoreOwners() {
        ComputerThemeEditor.stop()
        if (::session.isInitialized) session.close()
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        canaryId?.let { id ->
            OpenScrapeOffers.set(id, previousOffer)
            listOf("free", "keyed", "scrape").forEach { ArtFetches.take("$it:$id") }
            GameViewHeld.drop(id)
        }
        if (::fixture.isInitialized) fixture.close()
        Appearance.load(ui.activity)
        if (::root.isInitialized) root.deleteRecursively()
        worker.shutdownNow()
    }

    /** Actual Ready games are offered, while an unhinted grant withdrawal immediately withholds old labels/tokens. */
    @Test fun actualLibraryOffersReadyGamesAndRejectsAnUnhintedSourceLoss() {
        val before = File(root, "appearance.json").readBytes()
        val choices = awaitChoices()
        val old = command(choices)
        fixture.removeSourceGrants()
        assertEquals(0, json("/theme/details").getJSONArray("choices").length())
        assertTrue(wire("/theme/details", old).startsWith("HTTP/1.1 409"))
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
    }

    /** Independent real-source seeding distinguishes missing rendering from missing automatic Library publication. */
    @Test fun sharedNativeDetailsShowsRealCoverWithoutConsumingNormalGameState() {
        val openPrefix = ui.activity.getString(R.string.browser_open_game, "")
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasContentDescription(openPrefix, substring = true)).fetchSemanticsNodes().size == 2
        }
        ui.waitForIdle()
        val game = runBlocking { LibraryShelf.every(fixture.context, LibraryBrowseScope.SOURCE_ALL, null).first() }
        val id = game.gameId.toString()
        val proof = runBlocking(Dispatchers.IO) {
            checkNotNull(wallThemeProof(listOf(id), GameLaunches.open(fixture.context)::source,
                LibraryShelf.open(fixture.context)::changeStamp))
        }
        ui.runOnIdle {
            checkNotNull(ThemeContexts.registry.current()).detailsPreview.offers.producer()
                .publish(listOf(ThemeDetailsCandidate(game, GameTitles.clean(game.title.orEmpty()))), proof)
        }
        canaryId = id
        val held = GameViewHeld.of(id).apply { edit.value = true; controls.value = true }
        previousOffer = OpenScrapeOffers.get(id)
        val offer = ScrapeLookup.Found(ScrapedGame(null, "Private normal offer canary", null, null, null, emptyMap()))
        OpenScrapeOffers.set(id, offer)
        val keys = listOf("free", "keyed", "scrape").map { "$it:$id" }
        for (key in keys) assertTrue(ArtFetches.start(key) { "normal outcome canary" })
        ui.waitUntil(5_000) { keys.all { ArtFetches.states.value[it] is ArtFetches.State.Done } }
        val outcomes = keys.associateWith { ArtFetches.states.value[it] }
        val before = File(root, "appearance.json").readBytes()
        val state = json("/theme/details")
        assertTrue(wire("/theme/details", command(state)).startsWith("HTTP/1.1 200"))
        val view = awaitDetails()
        coverFrame(view).useBitmap { coverPixels(it); capture(it, "read-only") }
        ui.onNodeWithTag(GAME_HEADING).assertIsDisplayed()
        ui.onNode(hasText(GameTitles.split(game.title.orEmpty()).first) and
            hasAnyAncestor(hasTestTag(GAME_HEADING))).assertIsDisplayed()
        val inside = hasAnyAncestor(hasContentDescription("Game details preview"))
        ui.onNode(hasText(ui.activity.getString(R.string.view_play)) and inside).performClick()
        ui.onNode(hasText(ui.activity.getString(R.string.view1133_more)) and inside).performClick()
        ui.waitForIdle()
        assertTrue(ui.activity.hasWindowFocus())
        assertTrue(held.edit.value && held.controls.value)
        assertSame(held, GameViewHeld.of(id)); assertSame(offer, OpenScrapeOffers.get(id))
        for (key in keys) assertSame(outcomes[key], ArtFetches.states.value[key])
        navigate("controls")
        assertSame(held, GameViewHeld.of(id)); assertSame(offer, OpenScrapeOffers.get(id))
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
    }

    /** Real public source removal retires old frames; reconnection certifies the same selected game with a fresh view. */
    @Test fun actualDetailsSourceWithdrawalAndReconnectionOwnFreshPixels() {
        chooseActual()
        val before = File(root, "appearance.json").readBytes()
        val old = awaitDetails()
        coverFrame(old).recycle()
        fixture.withdrawSource()
        ui.waitUntil(10_000) { mainKind() != "details" }
        assertTrue(frameWire(old).toString(Charsets.ISO_8859_1).startsWith("HTTP/1.1 409"))
        fixture.reconnectSource()
        val fresh = awaitDetails()
        assertTrue(old.getString("source") != fresh.getString("source"))
        coverFrame(fresh).useBitmap { coverPixels(it); capture(it, "reconnected") }
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
    }

    /** A committed grant change without Room invalidation still refuses each actual Details frame. */
    @Test fun everyDetailsFrameChecksItsSourceWithoutAnInvalidationHint() {
        chooseActual()
        val view = awaitDetails()
        coverFrame(view).recycle()
        val before = File(root, "appearance.json").readBytes()
        fixture.removeSourceGrants()
        android.os.SystemClock.sleep(550)
        val response = frameWire(view).toString(Charsets.ISO_8859_1).substringBefore("\r\n")
        assertTrue("Unhinted source mutation delivered actual Details pixels: $response", response.startsWith("HTTP/1.1 409"))
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
    }

    /** An ordinary PC style edit/Undo changes the actual shared Play button while the selected game stays present. */
    @Test fun aLivePlayStyleEditAndUndoPreserveTheSelectedDetailsGame() {
        if (browserDetailsIfRequested()) return
        val choices = awaitChoices()
        val second = command(choices).put("choice", choices.getJSONArray("choices").getJSONObject(1).getString("choice"))
        assertTrue(wire("/theme/details", second).startsWith("HTTP/1.1 200"))
        val before = Appearance.shown.value
        val initial = coverFrame(awaitDetails()).useBitmap { coverPixels(it); colorPixels(it, BLUE) }
        val workspace = json("/theme/workspace")
        val change = ThemeWorkspaceCommand(UUID.randomUUID().toString().replace("-", ""), workspace.getLong("revision"),
            "set", "el.primaryButton.fill", "#224488")
        assertEquals("saved", json("/theme/workspace", change.json()).getString("outcome"))
        var blue = 0
        ui.waitUntil(10_000) {
            frame(awaitDetails()).useBitmap { blue = colorPixels(it, BLUE); if (blue > initial + 100) capture(it, "play-blue") }
            blue > initial + 100
        }
        val state = json("/theme/workspace")
        val undo = ThemeWorkspaceCommand(UUID.randomUUID().toString().replace("-", ""), state.getLong("revision"), "undo")
        assertEquals("saved", json("/theme/workspace", undo.json()).getString("outcome"))
        ui.waitForIdle()
        coverFrame(awaitDetails()).useBitmap { coverPixels(it); capture(it, "play-restored") }
        assertEquals(before, Appearance.shown.value)
        assertEquals(workspace.getLong("revision") + 2, json("/theme/workspace").getLong("revision"))
    }

    /** The actual shared action words change visually, preserve canonical names, and Undo without changing the game. */
    @Test fun renamedActionsKeepTheirOriginalAccessibleNamesAndUndoOneAtATime() {
        chooseActual()
        coverFrame(awaitDetails()).useBitmap { coverPixels(it) }
        val before = Appearance.shown.value
        val workspace = json("/theme/workspace")
        val inside = hasAnyAncestor(hasContentDescription("Game details preview"))
        val play = ui.activity.getString(R.string.view_play)
        val favorite = ui.activity.getString(R.string.browser_favorite)
        ui.onNode(hasText(play) and inside).assertIsDisplayed()
        ui.onNode(hasText(favorite) and inside).assertIsDisplayed()
        fun edit(action: String, key: String? = null, value: String? = null) {
            val state = json("/theme/workspace")
            val command = ThemeWorkspaceCommand(UUID.randomUUID().toString().replace("-", ""),
                state.getLong("revision"), action, key, value)
            assertEquals("saved", json("/theme/workspace", command.json()).getString("outcome"))
            ui.waitForIdle()
        }
        edit("set", "label.play", "Start")
        ui.onNode(hasText("Start", substring = true) and inside).assertIsDisplayed()
        ui.onNode(hasText("Start", substring = true) and hasContentDescription(play) and inside).assertIsDisplayed()
        edit("set", "label.favorite", "Keep")
        ui.onNode(hasText("Keep") and hasContentDescription(favorite) and inside).assertIsDisplayed()
        edit("undo")
        ui.onNode(hasText(favorite) and inside).assertIsDisplayed()
        ui.onNode(hasText("Start", substring = true) and hasContentDescription(play) and inside).assertIsDisplayed()
        edit("undo")
        ui.onNode(hasText(play) and inside).assertIsDisplayed()
        assertEquals(before, Appearance.shown.value)
        val after = json("/theme/workspace")
        assertEquals(workspace.getLong("revision") + 4, after.getLong("revision"))
        assertEquals(workspace.getInt("undoDepth"), after.getInt("undoDepth"))
        coverFrame(awaitDetails()).useBitmap { coverPixels(it) }
    }

    /** Opt-in real browser path; a private completion marker never impersonates a durable theme edit. */
    private fun browserDetailsIfRequested(): Boolean {
        val nonce = InstrumentationRegistry.getArguments().getString("browserDetailsNonce") ?: return false
        check(nonce.matches(Regex("[0-9a-f]{32}")))
        val network = InstrumentationRegistry.getArguments().getString("browserDetailsNetwork")
        check(network == null || network == "lan")
        val completion = File(ui.activity.cacheDir, "details-browser-$nonce.done")
        check(!completion.exists())
        val choices = awaitChoices()
        val token = choices.getJSONArray("choices").getJSONObject(1).getString("choice")
        val expected = runBlocking {
            checkNotNull(ThemeContexts.registry.current()).detailsPreview.offers.select(token)
        }
        val game = checkNotNull(expected).game.gameId
        val ordinal = fixture.games.indexOf(game.toString())
        check(ordinal >= 0)
        val color = if (ordinal == 0) ThemeWallFixture.GREEN else ThemeWallFixture.PINK
        val before = Appearance.shown.value
        val workspace = json("/theme/workspace")
        val server = if (network == "lan") null else com.goldenageretro.launcher.transfer.TransferServer(ui.activity,
            java.net.InetAddress.getByName("127.0.0.1"),
            com.goldenageretro.launcher.transfer.TransferStore(ui.activity, File(root, "details-browser-journal.jsonl")),
            ThemeColorSession(ui.activity)) { }
        try {
            server?.start()
            val receiver = if (server == null) {
                checkNotNull(ComputerThemeEditor.now.value as? Receiving.Open)
            } else Receiving.Open(server.origin, server.code, server.fingerprint)
            val state = JSONObject().put("origin", receiver.address).put("fingerprint", receiver.fingerprint)
                .put("code", receiver.code).put("nonce", nonce).put("cover", color)
                .put("transport", network ?: "loopback")
            InstrumentationRegistry.getInstrumentation().sendStatus(0,
                android.os.Bundle().apply { putString("goldenageBrowserDetails", state.toString()) })
            ui.waitUntil(180_000) { completion.isFile }
            assertEquals(game, ThemeContexts.registry.current()?.detailsPreview?.selection?.game?.gameId)
            assertEquals(before, Appearance.shown.value)
            val after = json("/theme/workspace")
            assertEquals(workspace.getLong("revision") + 2, after.getLong("revision"))
            assertEquals(workspace.getInt("undoDepth"), after.getInt("undoDepth"))
            coverFrame(awaitDetails()).useBitmap { coverPixels(it); capture(it, "browser-restored") }
        } finally {
            if (server == null) ComputerThemeEditor.stop() else server.stop()
            completion.delete()
        }
        return true
    }

    /** Read setup authority after the real first frame and any shown companion have published their shared turn. */
    private fun awaitInitialViews() {
        ui.waitUntil(10_000) { mainKind() == "controls" }
        frame(views().single()).recycle()
        ui.waitUntil(10_000) {
            val main = ui.activity.display?.displayId
            val secondary = android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                it.isAttachedToWindow && it.isShown && it.display != null && it.display?.displayId != main
            }
            !secondary || ThemeContexts.registry.current()?.snapshot()?.companionAvailable == true
        }
    }

    private fun click(id: Int) {
        val text = ui.activity.getString(id)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText(text).filter(hasClickAction()).onFirst().scrollIfNeeded().performClick()
    }

    private fun reply(path: String, body: JSONObject? = null, query: String = ""): ByteArray {
        val pending = worker.submit<ByteArray> {
            ByteArrayOutputStream().also { output ->
                session.route(peer, Request(if (body == null) "GET" else "POST", path, query, emptyMap(),
                    body?.toString()?.toByteArray() ?: byteArrayOf()), "synthetic-device").write(output)
            }.toByteArray()
        }
        ui.waitUntil(5_000) { pending.isDone }
        return pending.get(1, TimeUnit.SECONDS)
    }

    private fun wire(path: String, body: JSONObject? = null): String = reply(path, body).toString(Charsets.UTF_8)
    private fun json(path: String, body: JSONObject? = null): JSONObject {
        val wire = wire(path, body)
        assertTrue(wire.substringBefore("\r\n"), wire.startsWith("HTTP/1.1 200"))
        return JSONObject(wire.substringAfter("\r\n\r\n"))
    }

    private fun navigate(context: String) {
        val command = json("/theme/navigation").put("context", context)
        val response = wire("/theme/navigation", command)
        if (!response.startsWith("HTTP/1.1 200")) {
            val root = ThemeContexts.registry.registrations.value
            val windows = android.view.inspector.WindowInspector.getGlobalWindowViews().map {
                "display=${it.display?.displayId},focus=${it.hasWindowFocus()},shown=${it.isShown}"
            }
            throw AssertionError("Native $context refused: ${response.substringBefore("\r\n")}, " +
                "expected=$command, registered=${root?.host?.snapshot()}, " +
                "current=${ThemeContexts.registry.current()?.snapshot()}, " +
                "receiving=${ComputerThemeEditor.now.value::class.simpleName}, " +
                "focus=${ui.activity.hasWindowFocus()},life=${ui.activity.lifecycle.currentState},windows=$windows")
        }
        ui.waitForIdle()
    }

    private fun command(state: JSONObject): JSONObject = JSONObject().put("source", state.getString("source"))
        .put("turn", state.getLong("turn")).put("choice", state.getJSONArray("choices").getJSONObject(0).getString("choice"))

    private fun awaitChoices(): JSONObject {
        var state = json("/theme/details")
        try { ui.waitUntil(10_000) { state = json("/theme/details"); state.getJSONArray("choices").length() == 2 } }
        catch (_: androidx.compose.ui.test.ComposeTimeoutException) {
            assertEquals("Actual Library must offer its two Ready local games", 2, state.getJSONArray("choices").length())
        }
        return state
    }

    private fun chooseActual() {
        val state = awaitChoices()
        assertTrue(wire("/theme/details", command(state)).startsWith("HTTP/1.1 200"))
    }

    private fun views(): List<JSONObject> = json("/theme/views").getJSONArray("views").let { array ->
        (0 until array.length()).map(array::getJSONObject).filter { it.getString("screen") == "main" }
    }
    private fun mainKind(): String? = views().firstOrNull()?.getString("kind")
    private fun awaitDetails(): JSONObject {
        try { ui.waitUntil(10_000) { mainKind() == "details" } }
        catch (failed: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Native Details preview must replace the actual Controls surface: ${mainKind()}", failed)
        }
        return views().single()
    }

    private fun frameWire(view: JSONObject): ByteArray = reply("/theme/view/frame", query =
        "screen=main&source=${view.getString("source")}&revision=${json("/theme/views").getLong("revision")}" +
            "&epoch=${view.getLong("epoch")}")

    private fun frame(view: JSONObject): Bitmap {
        repeat(12) {
            val raw = frameWire(view).toString(Charsets.ISO_8859_1)
            if (raw.startsWith("HTTP/1.1 200")) {
                val png = raw.substringAfter("\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                return checkNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            }
            android.os.SystemClock.sleep(550)
        }
        error("Native Details frame did not become readable")
    }

    /** Readable frames may precede the shared renderer's asynchronous cover; demand the exact selected pixels. */
    private fun coverFrame(view: JSONObject): Bitmap {
        repeat(12) {
            val bitmap = frame(view)
            if (colorPixels(bitmap, selectedCoverColor()) > 100) return bitmap
            capture(bitmap, "waiting-cover")
            bitmap.recycle()
            android.os.SystemClock.sleep(550)
        }
        error("The selected game's real cover never reached the native Details pixels")
    }

    private fun selectedCoverColor(): Int {
        val id = checkNotNull(ThemeContexts.registry.current()?.detailsPreview?.selection).game.gameId.toString()
        val ordinal = fixture.games.indexOf(id)
        check(ordinal >= 0) { "The selected game must belong to this actual private fixture" }
        return if (ordinal == 0) ThemeWallFixture.GREEN else ThemeWallFixture.PINK
    }

    private fun coverPixels(bitmap: Bitmap) {
        val expected = selectedCoverColor()
        assertTrue("The real local cover must cross the shared Details renderer",
            colorPixels(bitmap, expected) > 100)
    }
    private fun colorPixels(bitmap: Bitmap, color: Int): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { it == color }
    }
    private fun capture(bitmap: Bitmap, name: String) {
        val nonce = InstrumentationRegistry.getArguments().getString("nativeDetailsCapture") ?: return
        check(nonce.matches(Regex("[0-9a-f]{32}")))
        val file = File(ui.activity.cacheDir, "native-details-$nonce/$name.png")
        check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T = try { block(this) } finally { recycle() }
    private companion object { const val BLUE = 0xff224488.toInt() }
}
