/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.platform.app.InstrumentationRegistry

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.FoundationShell
import com.goldenageretro.launcher.SettingsCategory882
import com.goldenageretro.launcher.selectSettingsCategory
import com.goldenageretro.launcher.scrollIfNeeded
import com.goldenageretro.launcher.transfer.Receiving
import com.goldenageretro.launcher.transfer.Request
import com.goldenageretro.launcher.transfer.ThemeColorSession
import com.goldenageretro.theme.ThemeResolver
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ThemeElement
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real native composition, isolated editor package and UUID-owned look only; never changes Home or lock settings. */
@RunWith(AndroidJUnit4::class)
class ThemeColorScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var root: File
    private var returned = 0
    private var ownedCompanionOverlay = false
    private var priorPictureRoot: File? = null
    private val bundled = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Before fun ownLook() {
        priorPictureRoot = AppearancePictures.testRoot
        assertEquals("com.goldenageretro.launcher.themeproof", ui.activity.packageName)
        assertEquals("THEME TEST - GoldenAge Retro",
            ui.activity.packageManager.getApplicationLabel(ui.activity.applicationInfo).toString())
        root = File(ui.activity.cacheDir, "color-screen-" + UUID.randomUUID()).apply { check(mkdir()) }
        File(root, "appearance.json").apply {
            writeText(JSONObject().put("schema", 1).put("revision", 0)
                .put("look", JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject())).toString())
            Appearance.load(this)
        }
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val look by Appearance.shown.collectAsState()
            ThemeColorScreen(Appearance.theme(bundled, look)) { returned++ }
        } }
    }

    @After fun detach() {
        ComputerThemeEditor.stop()
        ui.activityRule.scenario.onActivity { it.setContent { } }
        if (ownedCompanionOverlay) com.goldenageretro.launcher.OverlayScreens.remove()
        AppearancePictures.testRoot = priorPictureRoot
        Appearance.load(ui.activity)
        if (::root.isInitialized) root.deleteRecursively()
    }

    @Test fun durableColorIsRenderedLiveAndUndoRestoresTheSamePreview() {
        val name = ui.activity.getString(R.string.theme_color_preview)
        ui.onNodeWithText(ui.activity.getString(R.string.theme_color_start)).assertIsDisplayed()
        ui.onNodeWithContentDescription(name).assertIsDisplayed()
        val before = coloredPixels(name)
        val generation = Appearance.colorGeneration()
        assertEquals("saved", Appearance.editColor(generation,
            ThemeColorCommand("1".padStart(32, '0'), 0, "#224488")).status)
        ui.waitForIdle()
        assertTrue("The actual native preview did not show the saved fill", coloredPixels(name) > before + 100)
        assertEquals("saved", Appearance.editColor(generation,
            ThemeColorCommand("2".padStart(32, '0'), 1, null)).status)
        ui.waitForIdle()
        assertEquals(before, coloredPixels(name))
        assertEquals(2, JSONObject(File(root, "appearance.json").readText()).getInt("revision"))
    }

    private fun viewReply(session: ThemeColorSession, path: String, query: String = ""): ByteArray =
        ByteArrayOutputStream().also { output ->
            session.route("native-view-test-peer", Request("GET", path, query, emptyMap(), byteArrayOf()),
                "synthetic-device").write(output)
        }.toByteArray()

    private fun viewCatalog(session: ThemeColorSession): JSONObject = JSONObject(
        viewReply(session, "/theme/views").toString(Charsets.ISO_8859_1).substringAfter("\r\n\r\n"))

    private fun currentView(session: ThemeColorSession, screen: String = "main"): JSONObject {
        fun matching(): List<JSONObject> {
            val views = viewCatalog(session).getJSONArray("views")
            return (0 until views.length()).map(views::getJSONObject).filter {
                it.getString("screen") == screen
            }
        }
        try { ui.waitUntil(10_000) { matching().size == 1 } }
        catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            var state = "not captured"
            ui.runOnUiThread {
                val root = ThemeContexts.registry.registrations.value
                val sources = ThemeViewSources.registry.snapshot().map {
                    "${it.screen}:${it.kind}:current=${it.current() != null}"
                }
                val windows = android.view.inspector.WindowInspector.getGlobalWindowViews().map {
                    "display=${it.display?.displayId},attached=${it.isAttachedToWindow},shown=${it.isShown}," +
                        "focus=${it.hasWindowFocus()},life=${it.findViewTreeLifecycleOwner()?.lifecycle?.currentState}"
                }
                state = "receiving=${ComputerThemeEditor.now.value::class.simpleName}," +
                    "root=${root != null},liveRoot=${ThemeContexts.registry.current() != null}," +
                    "mainFocus=${ui.activity.hasWindowFocus()},sources=$sources,windows=$windows"
            }
            throw AssertionError("Native source timeout for $screen: $state", timeout)
        }
        return matching().single()
    }

    private fun hasViewKind(session: ThemeColorSession, screen: String, kind: String): Boolean {
        val views = viewCatalog(session).getJSONArray("views")
        return (0 until views.length()).any {
            views.getJSONObject(it).getString("screen") == screen && views.getJSONObject(it).getString("kind") == kind
        }
    }

    private fun nativeViewColorPixels(session: ThemeColorSession,
        expected: Int = 0xff224488.toInt(), opaque: Boolean = false): Int {
        val entry = currentView(session)
        val revision = viewCatalog(session).getLong("revision")
        var response = byteArrayOf()
        val attempts = ArrayList<String>()
        for (attempt in 0 until 8) {
            // The HTTP worker is separate from the test clock that must advance the actual native rendering.
            val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val query = "screen=main&source=${entry.getString("source")}&revision=$revision" +
                    "&epoch=${entry.getLong("epoch")}"
                val pending = worker.submit<ByteArray> { viewReply(session, "/theme/view/frame", query) }
                ui.waitUntil(4_000) { pending.isDone }
                response = pending.get(1, java.util.concurrent.TimeUnit.SECONDS)
            } finally { worker.shutdownNow() }
            attempts += response.toString(Charsets.ISO_8859_1).substringBefore("\r\n")
            if (response.toString(Charsets.ISO_8859_1).startsWith("HTTP/1.1 200")) break
            android.os.SystemClock.sleep(100)
        }
        val envelope = response.toString(Charsets.ISO_8859_1)
        assertTrue(attempts.toString(), envelope.startsWith("HTTP/1.1 200"))
        val bytes = envelope.substringAfter("\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
        val image = checkNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        return try {
            assertEquals(entry.getInt("width"), image.width); assertEquals(entry.getInt("height"), image.height)
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            if (opaque) assertEquals("Full native view omitted its opaque background", 0,
                pixels.count { it ushr 24 != 255 })
            pixels.count { it == expected }
        } finally { image.recycle() }
    }

    @Test fun pairedReadoutShowsActualNativePixelsAndTheSavedColor() {
        val session = ThemeColorSession(ui.activity).also { it.claim("native-view-test-peer") }
        try {
            val entry = currentView(session)
            assertEquals("main", entry.getString("screen"))
            assertEquals("controls", entry.getString("kind"))
            assertEquals(ui.activity.display?.displayId, entry.getInt("display"))
            val before = nativeViewColorPixels(session)
            assertEquals("saved", Appearance.editColor(Appearance.colorGeneration(),
                ThemeColorCommand("8".padStart(32, '0'), 0, "#224488")).status)
            ui.waitForIdle()
            assertTrue("Encoded native view did not update", nativeViewColorPixels(session) > before + 100)
            browserViewIfRequested()
        } finally { session.close() }
    }

    /** Host opt-in keeps the real native source displayed and advances this test's rendering clock. */
    private fun browserViewIfRequested() {
        val nonce = androidx.test.platform.app.InstrumentationRegistry.getArguments()
            .getString("browserViewNonce") ?: return
        check(nonce.matches(Regex("[0-9a-f]{32}")))
        val server = com.goldenageretro.launcher.transfer.TransferServer(ui.activity,
            java.net.InetAddress.getByName("127.0.0.1"),
            com.goldenageretro.launcher.transfer.TransferStore(ui.activity, File(root, "view-browser-journal.jsonl")),
            ThemeColorSession(ui.activity)) { }
        try {
            server.start()
            val state = JSONObject().put("origin", server.origin).put("fingerprint", server.fingerprint)
                .put("code", server.code).put("nonce", nonce)
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(0,
                android.os.Bundle().apply { putString("goldenageBrowserView", state.toString()) })
            ui.waitUntil(180_000) { Appearance.shown.value.overrides["label.play"] == nonce }
            assertTrue("Browser's color edit was not preserved",
                Appearance.shown.value.overrides["el.primaryButton.fill"].equals("#7a2845", ignoreCase = true))
            // Let the marker's normal HTTP acknowledgement reach the PC before closing this owned receiver.
            android.os.SystemClock.sleep(250); server.stop(); ui.waitForIdle()
        } finally { server.stop() }
    }

    @Test fun disposingTheDisplayedSourceRetiresItsViewIdentity() {
        val session = ThemeColorSession(ui.activity).also { it.claim("native-view-test-peer") }
        try {
            val entry = currentView(session)
            ui.activityRule.scenario.onActivity { it.setContent { } }; ui.waitForIdle()
            assertEquals(0, viewCatalog(session).getJSONArray("views").length())
            val response = viewReply(session, "/theme/view/frame",
                "screen=main&source=${entry.getString("source")}&revision=0&epoch=${entry.getLong("epoch")}")
            assertTrue(response.toString(Charsets.ISO_8859_1).startsWith("HTTP/1.1 409"))
        } finally { session.close() }
    }

    @Test fun aPrivateDialogAndFocusReturnCannotReviveAnEarlierReadoutRequest() {
        val privateDialog = androidx.compose.runtime.mutableStateOf(false)
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val look by Appearance.shown.collectAsState()
            ThemeColorScreen(Appearance.theme(bundled, look)) { }
            if (privateDialog.value) androidx.compose.ui.window.Dialog(onDismissRequest = { }) {
                Box(Modifier.requiredSize(100.dp)) {
                    androidx.compose.foundation.text.BasicText("Private test dialog")
                }
            }
        } }
        val session = ThemeColorSession(ui.activity).also { it.claim("native-view-test-peer") }
        try {
            val before = currentView(session)
            ui.runOnIdle { privateDialog.value = true }
            ui.waitUntil(5_000) { viewCatalog(session).getJSONArray("views").length() == 0 }
            ui.runOnIdle { privateDialog.value = false }
            val after = currentView(session)
            assertEquals(before.getString("source"), after.getString("source"))
            assertTrue(after.getLong("epoch") > before.getLong("epoch"))
            android.os.SystemClock.sleep(550)
            val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val pending = worker.submit<ByteArray> { viewReply(session, "/theme/view/frame",
                    "screen=main&source=${before.getString("source")}&revision=0&epoch=${before.optLong("epoch", 0)}") }
                ui.waitUntil(4_000) { pending.isDone }
                val response = pending.get(1, java.util.concurrent.TimeUnit.SECONDS)
                assertTrue("A pre-dialog readout request was revived after focus returned",
                    response.toString(Charsets.ISO_8859_1).startsWith("HTTP/1.1 409"))
            } finally { worker.shutdownNow() }
        } finally { session.close() }
    }

    @Test fun disposingTheNativePageClosesItsLiveReceiver() {
        ComputerThemeEditor.start(ui.activity.applicationContext)
        ui.waitUntil(10_000) { ComputerThemeEditor.now.value is Receiving.Open }
        ui.onNodeWithText(ui.activity.getString(R.string.theme_color_stop)).assertIsDisplayed()
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitUntil(5_000) { ComputerThemeEditor.now.value == Receiving.Off }
        assertEquals(Receiving.Off, ComputerThemeEditor.now.value)
    }

    private fun selectShellText(id: Int) {
        val text = ui.activity.getString(id)
        ui.waitUntil(10_000) {
            ui.activity.hasWindowFocus() &&
                ui.onAllNodesWithText(text).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithText(text).filter(hasClickAction()).onFirst().scrollIfNeeded().performClick()
    }

    private fun nativeContextState(session: ThemeColorSession): JSONObject {
        var wire = ""
        ui.waitUntil(5_000) {
            val info = session.route("native-view-test-peer", Request("GET", "/theme/navigation", "",
                emptyMap(), byteArrayOf()), "synthetic-device")
            wire = ByteArrayOutputStream().also(info::write).toString("UTF-8")
            wire.startsWith("HTTP/1.1 200")
        }
        assertTrue(wire, wire.startsWith("HTTP/1.1 200"))
        return JSONObject(wire.substringAfter("\r\n\r\n"))
    }

    private fun selectNativeContext(session: ThemeColorSession, target: String, previous: JSONObject? = null): String {
        val command = JSONObject((previous ?: nativeContextState(session)).toString()).put("context", target)
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        return try {
            val pending = worker.submit<String> {
                ByteArrayOutputStream().also { session.route("native-view-test-peer",
                    Request("POST", "/theme/navigation", "", emptyMap(), command.toString().toByteArray()),
                    "synthetic-device").write(it) }.toString("UTF-8")
            }
            ui.waitUntil(4_000) { pending.isDone }
            pending.get(1, java.util.concurrent.TimeUnit.SECONDS)
        } finally { worker.shutdownNow() }
    }

    private fun refuseInterruptedContext(session: ThemeColorSession,
        privateDialog: androidx.compose.runtime.MutableState<Boolean>) {
        val oldContext = nativeContextState(session)
        ui.runOnIdle { privateDialog.value = true }
        ui.waitUntil(5_000) { ThemeContexts.registry.current() == null }
        ui.runOnIdle { privateDialog.value = false }
        val afterFocus = nativeContextState(session)
        assertTrue(afterFocus.getLong("turn") > oldContext.getLong("turn"))
        assertTrue("An earlier context command revived after private focus returned",
            selectNativeContext(session, "library", oldContext).startsWith("HTTP/1.1 409"))
        assertEquals("controls", currentView(session).getString("kind"))
    }

    private fun actualScreenColorPixels(expected: Int): Int {
        val pixels = ui.onRoot(useUnmergedTree = true).captureToImage().toPixelMap()
        var count = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            if (pixels[x, y].toArgb() == expected) count++
        }
        return count
    }

    private fun startContextReceiver() {
        ui.waitUntil(10_000) { com.goldenageretro.launcher.transfer.Transfer.localAddress(ui.activity) != null }
        selectShellText(R.string.theme_color_start)
        try { ui.waitUntil(10_000) { ComputerThemeEditor.now.value is Receiving.Open } }
        catch (failed: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Native editor state: ${ComputerThemeEditor.now.value.javaClass.simpleName}", failed)
        }
    }

    /** An owned loopback receiver exposes the real root/renderer to an opt-in, certificate-pinned host test. */
    private fun browserContextIfRequested() {
        val nonce = androidx.test.platform.app.InstrumentationRegistry.getArguments()
            .getString("browserContextNonce") ?: return
        check(nonce.matches(Regex("[0-9a-f]{32}")))
        val savedLook = androidx.test.platform.app.InstrumentationRegistry.getArguments()
            .getString("browserSavedLook") == "true"
        if (savedLook) assertTrue(Appearance.name("Browser fixture look"))
        val revision = checkNotNull(Appearance.workspaceState(Appearance.colorGeneration())).revision
        val server = com.goldenageretro.launcher.transfer.TransferServer(ui.activity,
            java.net.InetAddress.getByName("127.0.0.1"),
            com.goldenageretro.launcher.transfer.TransferStore(ui.activity,
                File(root, "context-browser-journal.jsonl")),
            ThemeColorSession(ui.activity)) { }
        try {
            server.start()
            val state = JSONObject().put("origin", server.origin).put("fingerprint", server.fingerprint)
                .put("code", server.code).put("nonce", nonce)
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(0,
                android.os.Bundle().apply { putString("goldenageBrowserContext", state.toString()) })
            ui.waitUntil(180_000) { Appearance.shown.value.overrides["label.play"] == nonce }
            assertTrue("The browser's live Library edit was not saved",
                Appearance.shown.value.overrides["color.background"].equals("#0c1d35", ignoreCase = true))
            val trialLook = androidx.test.platform.app.InstrumentationRegistry.getArguments()
                .getString("browserTrialLook") == "true"
            val iconLook = androidx.test.platform.app.InstrumentationRegistry.getArguments()
                .getString("browserIconLook") == "true"
            if (iconLook) {
                assertEquals("com.example.browser_icon_pack", Appearance.shown.value.iconDependency?.packageName)
                assertFalse(Appearance.shown.value.overrides.containsKey(IconDependency984.KEY))
            }
            val expectedChanges = (if (savedLook) 4 else 2) + (if (trialLook) 2 else 0) + if (iconLook) 6 else 0
            assertEquals("Only the declared color, look/icon/Undo and marker edits may add revisions",
                revision + expectedChanges,
                checkNotNull(Appearance.workspaceState(Appearance.colorGeneration())).revision)
            ui.waitForIdle()
        } finally { server.stop() }
    }

    @Test fun computerNavigationShowsTheActualLibraryAndReturnsWithoutRestartingTheReceiver() {
        val journal = File(root, "appearance.json")
        val seeded = JSONObject(journal.readText())
        seeded.getJSONObject("look").getJSONObject("overrides")
            .put("image.backdrop", "none").put("color.background", "#071c32")
        journal.writeText(seeded.toString()); Appearance.load(journal)
        val background = Appearance.theme(bundled, Appearance.shown.value).color(ColorRole.BACKGROUND).toInt()
        assertEquals("The fixture palette must pass the real native readability resolver",
            0xff071c32.toInt(), background)
        val privateDialog = androidx.compose.runtime.mutableStateOf(false)
        ui.activityRule.scenario.onActivity { it.setContent {
            val look by Appearance.shown.collectAsState()
            FoundationShell(Appearance.theme(bundled, look)) { false }
            if (privateDialog.value) androidx.compose.ui.window.Dialog(onDismissRequest = { }) {
                Box(Modifier.requiredSize(100.dp)) {
                    androidx.compose.foundation.text.BasicText("Private test context")
                }
            }
        } }
        selectShellText(R.string.settings)
        selectSettingsCategory(ui, SettingsCategory882.LOOK)
        selectShellText(R.string.look_title)
        selectShellText(R.string.theme_color_title)
        startContextReceiver()
        val receiver = ComputerThemeEditor.now.value as Receiving.Open
        val before = File(root, "appearance.json").readBytes()
        val session = ThemeColorSession(ui.activity).also { it.claim("native-view-test-peer") }
        try {
            val controls = currentView(session)
            assertEquals("controls", controls.getString("kind"))
            refuseInterruptedContext(session, privateDialog)
            assertTrue(selectNativeContext(session, "library").startsWith("HTTP/1.1 200"))
            ui.waitUntil(10_000) {
                hasViewKind(session, "main", "library")
            }
            val library = currentView(session)
            assertTrue("Full Library reused the earlier cropped Controls source",
                library.getString("source") != controls.getString("source"))
            assertTrue("The full native view is not a button-sized crop", library.getInt("height") > 200)
            ui.onNodeWithText(ui.activity.getString(R.string.browser_search)).assertIsDisplayed()
            val displayedPixels = actualScreenColorPixels(background)
            assertTrue("The actual screen must display the fixture background", displayedPixels > 100)
            val recordedPixels = nativeViewColorPixels(session, background, opaque = true)
            assertTrue("Displayed background pixels=$displayedPixels; recorded background pixels=$recordedPixels",
                recordedPixels > 100)
            verifyNativeSearchPrivacy(session, library.getString("source"))
            assertEquals(receiver.address, (ComputerThemeEditor.now.value as Receiving.Open).address)
            assertEquals(receiver.fingerprint, (ComputerThemeEditor.now.value as Receiving.Open).fingerprint)
            assertTrue(selectNativeContext(session, "controls").startsWith("HTTP/1.1 200"))
            ui.onNodeWithText(ui.activity.getString(R.string.theme_color_stop)).assertIsDisplayed()
            assertEquals("controls", currentView(session).getString("kind"))
            org.junit.Assert.assertArrayEquals(before, File(root, "appearance.json").readBytes())
            browserContextIfRequested()
            selectShellText(R.string.manual)
            ui.waitUntil(5_000) { ComputerThemeEditor.now.value == Receiving.Off }
            assertEquals(null, ThemeContexts.registry.current())
            assertEquals(0, viewCatalog(session).getJSONArray("views").length())
        } finally { session.close() }
    }

    private fun verifyNativeSearchPrivacy(session: ThemeColorSession, oldSource: String) {
        val field = ui.onNodeWithContentDescription(ui.activity.getString(R.string.a11y510_search_field))
        field.performTextReplacement("private-search-canary-5831")
        field.performImeAction()
        ui.waitUntil(10_000) { ui.activity.hasWindowFocus() }
        ui.waitForIdle()
        ui.onNodeWithText("private-search-canary-5831").assertIsDisplayed()
        val views = viewCatalog(session).getJSONArray("views")
        assertEquals("A foreground native search must withdraw the whole remote Library",
            0, (0 until views.length()).count { views.getJSONObject(it).getString("screen") == "main" })
        assertEquals(null, ThemeViewSources.registry.find(ScreenScope.MAIN, oldSource))
        field.performTextReplacement("")
        field.performImeAction()
        ui.waitUntil(10_000) {
            hasViewKind(session, "main", "library")
        }
        assertTrue("Clearing private content must never revive its earlier URL",
            oldSource != currentView(session).getString("source"))
    }

    @Test fun syntheticPrivateLibraryContentWithdrawsTheActualNativeSurface() {
        val quiet = ThemeLibraryContent("", false, com.goldenageretro.hardware.TalkState.Idle,
            false, emptyList(), emptyList())
        val content = androidx.compose.runtime.mutableStateOf(quiet)
        val label = "private-native-canary-8742"
        val nativeLabel = androidx.compose.runtime.mutableStateOf("Safe library")
        val host = ThemeContextHost(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main),
            { true }) { }
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalThemeContextHost provides host) {
                ThemeViewSurface(bundled, ScreenScope.MAIN, "library", "Library",
                    Modifier.requiredSize(240.dp), privacy = host.libraryPrivacy) {
                    LibraryThemeViewPrivacy(content.value)
                    androidx.compose.foundation.text.BasicText(nativeLabel.value)
                }
            }
        } }
        val android = com.goldenageretro.persistence.providers.GameProviderKind.ANDROID
        val shortcut = com.goldenageretro.persistence.providers.GameProviderKind.APP_SHORTCUT
        val card = com.goldenageretro.persistence.LibraryGamePreview(UUID.randomUUID(), null, label,
            com.goldenageretro.persistence.LibraryTitleSource.SOURCE_LABEL, false, null, null,
            0, 0, 0, false, providerKinds = listOf(android))
        val privateStates = listOf(
            quiet.copy(words = label), quiet.copy(heard = true),
            quiet.copy(talk = com.goldenageretro.hardware.TalkState.Heard(label)),
            quiet.copy(talk = com.goldenageretro.hardware.TalkState.Listening(1, 0, true)),
            quiet.copy(talk = com.goldenageretro.hardware.TalkState.Finishing(1, 0, true)),
            quiet.copy(interrupted = true), quiet.copy(cards = listOf(card)),
            quiet.copy(cards = listOf(card.copy(providerKinds = listOf(shortcut)))),
            quiet.copy(providerRows = listOf(com.goldenageretro.persistence.LibraryPages.providerKey(android) to 1L)),
            quiet.copy(providerRows = listOf(com.goldenageretro.persistence.LibraryPages.providerKey(shortcut) to 1L)))
        for (privateState in privateStates) {
            ui.runOnIdle { content.value = quiet; nativeLabel.value = "Safe library" }
            ui.waitUntil(5_000) { ThemeViewSources.registry.snapshot().any { it.current() != null } }
            val before = ThemeViewSources.registry.snapshot().single()
            ui.runOnIdle { content.value = privateState; nativeLabel.value = label }
            ui.waitForIdle()
            ui.onNodeWithText(label).assertIsDisplayed()
            assertEquals("Private Library content remained remotely describable", 0,
                ThemeViewSources.registry.snapshot().size)
            assertEquals("A retired native source retained pixels", null, before.current())
            ui.runOnIdle { content.value = quiet; nativeLabel.value = "Safe library" }
            ui.waitUntil(5_000) { ThemeViewSources.registry.snapshot().any { it.current() != null } }
            assertTrue("An earlier private-source URL revived",
                before.id != ThemeViewSources.registry.snapshot().single().id)
        }
    }

    @Test fun privacyEpochAndProducerIdentityFenceLatePublicationWithoutRevokingNewerSources() {
        val privacy = ThemeViewPrivacy()
        assertTrue(!privacy.permits(privacy.revision))
        val oldProducer = privacy.producer()
        oldProducer.publish(true)
        val oldEpoch = privacy.revision
        var retired = 0
        privacy.attach(oldEpoch, AutoCloseable { retired++ })
        oldProducer.publish(false)
        oldProducer.publish(true)
        assertEquals(1, retired)
        assertTrue("A private-to-safe ABA admitted an earlier read", !privacy.permits(oldEpoch))
        var staleLeaseClosed = false
        privacy.attach(oldEpoch, AutoCloseable { staleLeaseClosed = true })
        assertTrue(staleLeaseClosed)
        val newProducer = privacy.producer()
        newProducer.publish(true)
        val newEpoch = privacy.revision
        var successorClosed = false
        privacy.attach(newEpoch, AutoCloseable { successorClosed = true })
        oldProducer.close(); oldProducer.publish(false)
        assertTrue(privacy.permits(newEpoch))
        assertTrue(!successorClosed)
        newProducer.close()
        assertTrue(successorClosed)
        assertTrue(!privacy.permits(newEpoch))
    }

    private fun companionOverlay(): android.view.Display {
        val arguments = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue("Owned emulator overlay fixture requires explicit host admission",
            arguments.getString("ownedCompanionOverlay") == "true")
        assertTrue("Never alter physical-device display settings",
            android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        assertEquals("Fixture requires no pre-existing overlay", "null",
            shell("settings get global overlay_display_devices").trim())
        ownedCompanionOverlay = true
        shell("settings put global overlay_display_devices 1280x720/213")
        val manager = ui.activity.getSystemService(android.hardware.display.DisplayManager::class.java)
        ui.waitUntil(20_000) { manager.displays.size == 2 }
        // API37 opens secondary Home asynchronously; momentary main focus does not mean setup has settled.
        if (android.os.Build.VERSION.SDK_INT == 37) ui.waitUntil(10_000) {
            shell("dumpsys activity activities").lineSequence().any {
                it.contains("mCurrentFocus=Window{") && it.contains("SecondaryDisplayLauncher")
            }
        }
        // Creating this owned display can foreground Android's secondary Home. Restore only setup's controller.
        val controller = ui.activity
        controller.getSystemService(android.app.ActivityManager::class.java).appTasks
            .single { it.taskInfo?.taskId == controller.taskId }.moveToFront()
        ui.waitUntil(10_000) { controller.hasWindowFocus() }
        return manager.displays.single { it.displayId != ui.activity.display?.displayId }
    }

    private fun companionEditor(dialog: androidx.compose.runtime.MutableState<Boolean>? = null,
        dataContext: android.content.Context? = null): ThemeColorSession {
        val seeded = JSONObject(File(root, "appearance.json").readText())
        seeded.getJSONObject("look").getJSONObject("overrides")
            .put("image.backdrop", "none").put("color.background", "#071c32")
        File(root, "appearance.json").writeText(seeded.toString()); Appearance.load(File(root, "appearance.json"))
        AppearancePictures.testRoot = File(root, "companion-pictures").apply { check(mkdir()) }
        val picture = android.graphics.Bitmap.createBitmap(160, 90, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = try {
            picture.eraseColor(0xfffa00fa.toInt())
            ByteArrayOutputStream().also {
                picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }.toByteArray()
        } finally { picture.recycle() }
        val (hash, refusal) = AppearancePictures.store(ui.activity, bytes)
        assertEquals(null, refusal)
        assertTrue(Appearance.setBackdrop(ScreenScope.COMPANION, checkNotNull(hash)))
        assertTrue(!com.goldenageretro.launcher.CompanionWall.on(ui.activity))
        ui.activityRule.scenario.onActivity { it.setContent {
            val look by Appearance.shown.collectAsState()
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides
                (dataContext ?: ui.activity)) {
                FoundationShell(Appearance.theme(bundled, look)) { false }
            }
            if (dialog?.value == true) androidx.compose.ui.window.Dialog(onDismissRequest = { }) {
                androidx.compose.foundation.text.BasicText("Private native focus canary")
            }
        } }
        selectShellText(R.string.settings)
        selectSettingsCategory(ui, SettingsCategory882.LOOK)
        selectShellText(R.string.look_title)
        selectShellText(R.string.theme_color_title)
        startContextReceiver()
        return ThemeColorSession(ui.activity).also { it.claim("native-view-test-peer") }
    }

    private fun companionFrame(session: ThemeColorSession, entry: JSONObject): android.graphics.Bitmap {
        val revision = viewCatalog(session).getLong("revision")
        val query = "screen=companion&source=${entry.getString("source")}&revision=$revision" +
            "&epoch=${entry.getLong("epoch")}"
        var bytes = byteArrayOf()
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            repeat(12) {
                val pending = worker.submit<ByteArray> { viewReply(session, "/theme/view/frame", query) }
                ui.waitUntil(5_000) { pending.isDone }
                bytes = pending.get(1, java.util.concurrent.TimeUnit.SECONDS)
                if (bytes.toString(Charsets.ISO_8859_1).startsWith("HTTP/1.1 200")) {
                    val png = bytes.toString(Charsets.ISO_8859_1).substringAfter("\r\n\r\n")
                        .toByteArray(Charsets.ISO_8859_1)
                    return checkNotNull(android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size))
                }
                android.os.SystemClock.sleep(100)
            }
        } finally { worker.shutdownNow() }
        throw AssertionError("Companion frame refused: " + bytes.toString(Charsets.ISO_8859_1).substringBefore("\r\n"))
    }

    private fun companionSceneState(session: ThemeColorSession): JSONObject {
        var wire = ""
        ui.waitUntil(5_000) {
            wire = ByteArrayOutputStream().also { session.route("native-view-test-peer",
                Request("GET", "/theme/companion", "", emptyMap(), byteArrayOf()), "synthetic-device").write(it)
            }.toString("UTF-8")
            !wire.startsWith("HTTP/1.1 409")
        }
        assertTrue("Second-screen scene metadata must use the native root: $wire", wire.startsWith("HTTP/1.1 200"))
        return JSONObject(wire.substringAfter("\r\n\r\n"))
    }

    private fun selectCompanionScene(session: ThemeColorSession, target: String,
        previous: JSONObject = companionSceneState(session)): String {
        val command = JSONObject().put("source", previous.getString("source"))
            .put("turn", previous.getLong("turn")).put("companion", target)
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        return try {
            val pending = worker.submit<String> {
                ByteArrayOutputStream().also { session.route("native-view-test-peer",
                    Request("POST", "/theme/companion", "", emptyMap(), command.toString().toByteArray()),
                    "synthetic-device").write(it) }.toString("UTF-8")
            }
            ui.waitUntil(4_000) { pending.isDone }
            pending.get(1, java.util.concurrent.TimeUnit.SECONDS)
        } finally { worker.shutdownNow() }
    }

    @Test fun companionWallPreviewPreservesTheSavedSceneAndRetiresItsPreviousSource() {
        companionOverlay()
        val session = companionEditor()
        try {
            val first = currentView(session, "companion")
            val before = File(root, "appearance.json").readBytes()
            val state = companionSceneState(session)
            assertTrue(state.getBoolean("companionAvailable"))
            assertEquals("default", state.getString("companion"))
            assertTrue(selectCompanionScene(session, "wall", state).startsWith("HTTP/1.1 200"))
            ui.waitUntil(10_000) { hasViewKind(session, "companion", "wall") }
            val wall = currentView(session, "companion")
            assertTrue(first.getString("source") != wall.getString("source"))
            assertFalse(com.goldenageretro.launcher.CompanionWall.on(ui.activity))
            assertTrue(selectCompanionScene(session, "resting", state).startsWith("HTTP/1.1 409"))
            assertTrue(selectCompanionScene(session, "resting").startsWith("HTTP/1.1 200"))
            ui.waitUntil(10_000) { hasViewKind(session, "companion", "resting") }
            val returned = currentView(session, "companion")
            assertTrue(wall.getString("source") != returned.getString("source"))
            assertEquals(null, ThemeViewSources.registry.find(ScreenScope.COMPANION, wall.getString("source")))
            ui.runOnIdle { ComputerThemeEditor.stop() }
            ui.waitUntil(10_000) { ThemeContexts.registry.current() == null }
            assertFalse(com.goldenageretro.launcher.CompanionWall.on(ui.activity))
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
        } finally { session.close() }
    }

    @Test fun aSingleScreenRootCannotSelectACompanionSceneOrWriteAppearance() {
        val session = companionEditor()
        try {
            currentView(session, "main")
            val before = File(root, "appearance.json").readBytes()
            val state = companionSceneState(session)
            assertFalse(state.getBoolean("companionAvailable"))
            assertEquals("default", state.getString("companion"))
            assertTrue(selectCompanionScene(session, "wall", state).startsWith("HTTP/1.1 409"))
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
        } finally { session.close() }
    }

    @Test fun realLocalCoverPixelsAppearInTheNativeWallWithoutThemeWrites() {
        companionProofDisplay()
        val fixture = ThemeWallFixture(ui.activity)
        var session: ThemeColorSession? = null
        try {
            val editor = companionEditor(dataContext = fixture.context).also { session = it }
            currentView(editor, "companion")
            val before = File(root, "appearance.json").readBytes()
            assertTrue(selectCompanionScene(editor, "wall").startsWith("HTTP/1.1 200"))
            ui.waitUntil(10_000) { hasViewKind(editor, "companion", "wall") }
            val source = currentView(editor, "companion")
            var counts = emptyList<Int>()
            ui.waitUntil(10_000) {
                val frame = companionFrame(editor, source)
                try {
                    val pixels = IntArray(frame.width * frame.height)
                    frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                    counts = listOf(ThemeWallFixture.GREEN, ThemeWallFixture.PINK).map { color ->
                        pixels.count { it == color }
                    }
                    if (counts.all { it > 100 }) captureWallFrame(frame)
                    counts.all { it > 100 }
                } finally { frame.recycle() }
            }
            assertTrue("Both actual local covers must cross the native readout: $counts", counts.all { it > 100 })
            browserWallIfRequested()
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
            assertFalse(com.goldenageretro.launcher.CompanionWall.on(ui.activity))
        } finally {
            session?.close()
            ui.activityRule.scenario.onActivity { it.setContent { } }
            ui.waitForIdle()
            fixture.close()
        }
    }

    /** Opt-in browser qualification uses a private marker, so scene navigation cannot fake a theme edit. */
    private fun browserWallIfRequested() {
        val nonce = InstrumentationRegistry.getArguments().getString("browserSceneNonce") ?: return
        check(nonce.matches(Regex("[0-9a-f]{32}")))
        val completion = File(ui.activity.cacheDir, "scene-browser-$nonce.done")
        check(!completion.exists())
        val server = com.goldenageretro.launcher.transfer.TransferServer(ui.activity,
            java.net.InetAddress.getByName("127.0.0.1"),
            com.goldenageretro.launcher.transfer.TransferStore(ui.activity,
                File(root, "scene-browser-journal.jsonl")),
            ThemeColorSession(ui.activity)) { }
        try {
            server.start()
            val state = JSONObject().put("origin", server.origin).put("fingerprint", server.fingerprint)
                .put("code", server.code).put("nonce", nonce)
            InstrumentationRegistry.getInstrumentation().sendStatus(0,
                android.os.Bundle().apply { putString("goldenageBrowserScene", state.toString()) })
            ui.waitUntil(180_000) { completion.isFile }
            ui.waitForIdle()
        } finally {
            server.stop()
            completion.delete()
        }
    }

    /** Physical proof reads existing screens; only the separately admitted emulator path creates an overlay. */
    private fun companionProofDisplay(): android.view.Display {
        val physical = InstrumentationRegistry.getArguments().getString("physicalCompanionProof") == "true"
        if (!physical) return companionOverlay()
        assertFalse("Physical proof must refuse emulator hardware",
            android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val displays = ui.activity.getSystemService(android.hardware.display.DisplayManager::class.java)
            .displays.filter { it.isValid && it.state == android.view.Display.STATE_ON }
        assertEquals("Physical proof requires exactly two existing ON screens", 2, displays.size)
        val main = checkNotNull(ui.activity.display).displayId
        return displays.single { it.displayId != main }
    }

    /** Actual sampled pixels follow the selected style; earlier source identities and durable writes stay fenced. */
    @Test fun selectedNativeElementChangesTheRealSampleAndRetiresItsOldSourceWithoutThemeWrites() {
        assertTrue(Appearance.set("el.gameCard.fill", "#224488"))
        val session = companionEditor()
        try {
            val first = currentView(session)
            val beforePixels = nativeViewColorPixels(session)
            val before = File(root, "appearance.json").readBytes()
            assertTrue(selectNativeElement(session, "gameCard").startsWith("HTTP/1.1 200"))
            ui.waitForIdle()
            assertTrue("Selected Game card must change actual native pixels",
                nativeViewColorPixels(session) > beforePixels + 100)
            val selected = currentView(session)
            assertTrue("A different native sample needs a fresh source",
                first.getString("source") != selected.getString("source"))
            val old = "screen=main&source=${first.getString("source")}" +
                "&revision=${viewCatalog(session).getLong("revision")}&epoch=${first.getLong("epoch")}"
            assertTrue(viewReply(session, "/theme/view/frame", old).toString(Charsets.ISO_8859_1)
                .startsWith("HTTP/1.1 409"))
            val caption = ui.activity.getString(R.string.theme_element_preview,
                ui.activity.getString(elementName1052(ThemeElement.GAME_CARD)))
            ui.onNodeWithText(caption).assertIsDisplayed()
            themeElementBrowserProof(ui.activity, root) { completion ->
                ui.waitUntil(180_000) { completion.isFile }; ui.waitForIdle()
            }
            assertTrue(selectNativeElement(session, "primaryButton").startsWith("HTTP/1.1 200"))
            ui.waitForIdle()
            assertEquals("Returning to Primary restores the actual earlier sample", beforePixels,
                nativeViewColorPixels(session))
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
        } finally { session.close() }
    }

    private fun selectNativeElement(session: ThemeColorSession, target: String): String {
        val state = companionSceneState(session)
        val command = JSONObject().put("source", state.getString("source"))
            .put("turn", state.getLong("turn")).put("element", target)
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        return try {
            val pending = worker.submit<String> {
                ByteArrayOutputStream().also { session.route("native-view-test-peer",
                    Request("POST", "/theme/element", "", emptyMap(), command.toString().toByteArray()),
                    "synthetic-device").write(it) }.toString("UTF-8")
            }
            ui.waitUntil(4_000) { pending.isDone }
            pending.get(1, java.util.concurrent.TimeUnit.SECONDS)
        } finally { worker.shutdownNow() }
    }

    private fun captureWallFrame(frame: android.graphics.Bitmap) {
        val nonce = InstrumentationRegistry.getArguments().getString("nativeWallCapture")
            ?.takeIf { it.matches(Regex("[0-9a-f]{32}")) } ?: return
        val directory = File(ui.activity.cacheDir, "native-wall-$nonce").apply { check(mkdirs() || isDirectory) }
        File(directory, "safe-wall.png").outputStream().use {
            check(frame.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun anOpenWallRevokesLostLibrarySourcesAndReconnectsWithFreshIdentity() {
        companionOverlay()
        val fixture = ThemeWallFixture(ui.activity)
        var session: ThemeColorSession? = null
        try {
            val editor = companionEditor(dataContext = fixture.context).also { session = it }
            currentView(editor, "companion")
            val before = File(root, "appearance.json").readBytes()
            assertTrue(selectCompanionScene(editor, "wall").startsWith("HTTP/1.1 200"))
            ui.waitUntil(10_000) { hasViewKind(editor, "companion", "wall") }
            val old = currentView(editor, "companion")
            val revision = viewCatalog(editor).getLong("revision")
            companionFrame(editor, old).recycle()
            fixture.withdrawSource()
            try { ui.waitUntil(7_000) { !hasViewKind(editor, "companion", "wall") } }
            catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError("Wall readout stayed live after its library source was withdrawn", failure)
            }
            val query = "screen=companion&source=${old.getString("source")}&revision=$revision" +
                "&epoch=${old.getLong("epoch")}"
            assertTrue(viewReply(editor, "/theme/view/frame", query).toString(Charsets.ISO_8859_1)
                .startsWith("HTTP/1.1 409"))
            assertTrue(companionSceneState(editor).getBoolean("companionAvailable"))
            fixture.reconnectSource()
            ui.waitUntil(10_000) { hasViewKind(editor, "companion", "wall") }
            val fresh = currentView(editor, "companion")
            assertTrue("Reconnection cannot revive a retired source",
                old.getString("source") != fresh.getString("source"))
            val frame = companionFrame(editor, fresh)
            try {
                val pixels = IntArray(frame.width * frame.height)
                frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                assertTrue("Reconnected wall must contain the actual local cover", pixels.count {
                    it == ThemeWallFixture.GREEN || it == ThemeWallFixture.PINK
                } > 100)
            } finally { frame.recycle() }
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
        } finally {
            session?.close()
            ui.activityRule.scenario.onActivity { it.setContent { } }
            ui.waitForIdle()
            fixture.close()
        }
    }

    @Test fun everyWallFrameChecksSourcesEvenWithoutARoomInvalidationHint() {
        companionOverlay()
        val fixture = ThemeWallFixture(ui.activity)
        var session: ThemeColorSession? = null
        try {
            val editor = companionEditor(dataContext = fixture.context).also { session = it }
            currentView(editor, "companion")
            val before = File(root, "appearance.json").readBytes()
            assertTrue(selectCompanionScene(editor, "wall").startsWith("HTTP/1.1 200"))
            ui.waitUntil(10_000) { hasViewKind(editor, "companion", "wall") }
            val old = currentView(editor, "companion")
            val revision = viewCatalog(editor).getLong("revision")
            companionFrame(editor, old).recycle()
            fixture.removeSourceGrants()
            android.os.SystemClock.sleep(550) // Respect the existing two-starts-per-second frame budget.
            val active = currentView(editor, "companion")
            val query = "screen=companion&source=${active.getString("source")}&revision=$revision" +
                "&epoch=${active.getLong("epoch")}"
            val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
            val response = try {
                val pending = worker.submit<ByteArray> { viewReply(editor, "/theme/view/frame", query) }
                ui.waitUntil(4_000) { pending.isDone }
                pending.get(1, java.util.concurrent.TimeUnit.SECONDS).toString(Charsets.ISO_8859_1)
                    .substringBefore("\r\n")
            } finally { worker.shutdownNow() }
            assertTrue("A stale wall proof delivered pixels after source mutation: $response",
                response.startsWith("HTTP/1.1 409"))
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
            assertTrue(companionSceneState(editor).getBoolean("companionAvailable"))
        } finally {
            session?.close()
            ui.activityRule.scenario.onActivity { it.setContent { } }
            ui.waitForIdle()
            fixture.close()
        }
    }

    @Test fun nativeWallWithRealCoversButNoSafeSourcesNeverPublishesPixels() {
        companionOverlay()
        val fixture = ThemeWallFixture(ui.activity)
        var session: ThemeColorSession? = null
        try {
            fixture.removeSourceGrants()
            val editor = companionEditor(dataContext = fixture.context).also { session = it }
            val resting = currentView(editor, "companion")
            val before = File(root, "appearance.json").readBytes()
            assertTrue(selectCompanionScene(editor, "wall").startsWith("HTTP/1.1 200"))
            ui.waitUntil(10_000) {
                ui.onAllNodesWithTag(com.goldenageretro.launcher.WALL_COVER_TAG, useUnmergedTree = true)
                    .fetchSemanticsNodes().size == 2
            }
            assertFalse("Unsafe covers must remain native-only", hasViewKind(editor, "companion", "wall"))
            val state = companionSceneState(editor)
            assertTrue("Source privacy cannot remove the return-to-logo control",
                state.getBoolean("companionAvailable"))
            assertEquals("wall", state.getString("companion"))
            assertEquals(null, ThemeViewSources.registry.find(ScreenScope.COMPANION, resting.getString("source")))
            assertTrue(selectCompanionScene(editor, "resting", state).startsWith("HTTP/1.1 200"))
            ui.waitUntil(10_000) { hasViewKind(editor, "companion", "resting") }
            companionFrame(editor, currentView(editor, "companion")).recycle()
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
        } finally {
            session?.close()
            ui.activityRule.scenario.onActivity { it.setContent { } }
            ui.waitForIdle()
            fixture.close()
        }
    }

    @Test fun actualCompanionRestingViewHasItsOwnDisplayPixelsAndDisconnectRetiresIt() {
        val display = companionOverlay()
        val session = companionEditor()
        try {
            val second = currentView(session, "companion")
            val main = currentView(session, "main")
            assertEquals("resting", second.getString("kind"))
            assertEquals(display.displayId, second.getInt("display"))
            assertTrue(second.getInt("display") != main.getInt("display"))
            assertTrue(second.getString("source") != main.getString("source"))
            val image = companionFrame(session, second)
            try {
                assertEquals(second.getInt("width"), image.width)
                assertEquals(second.getInt("height"), image.height)
                val pixels = IntArray(image.width * image.height)
                image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                assertTrue("The actual companion source omitted its own managed picture", pixels.count {
                    android.graphics.Color.red(it) > 60 &&
                        android.graphics.Color.red(it) > android.graphics.Color.green(it) * 3 &&
                        android.graphics.Color.blue(it) > android.graphics.Color.green(it) * 3
                } > 1_000)
            } finally { image.recycle() }
            browserContextIfRequested()
            com.goldenageretro.launcher.OverlayScreens.remove(); ownedCompanionOverlay = false
            ui.waitUntil(10_000) {
                val views = viewCatalog(session).getJSONArray("views")
                (0 until views.length()).none { views.getJSONObject(it).getString("screen") == "companion" }
            }
            val retired = second.getString("source")
            assertEquals(null, ThemeViewSources.registry.find(ScreenScope.COMPANION, retired)?.current?.invoke())
            ui.waitUntil(10_000) { ThemeViewSources.registry.find(ScreenScope.COMPANION, retired) == null }
            assertEquals(null, ThemeViewSources.registry.find(ScreenScope.COMPANION, retired))
            assertTrue(ComputerThemeEditor.now.value is Receiving.Open)
        } finally { session.close() }
    }

    @Test fun actualCompanionReadoutNeedsItsExactControllerAndFencesFocusReturn() {
        companionOverlay()
        val dialog = androidx.compose.runtime.mutableStateOf(false)
        val session = companionEditor(dialog)
        try {
            val second = currentView(session, "companion")
            ui.runOnIdle { dialog.value = true }
            ui.waitForIdle()
            assertEquals(0, viewCatalog(session).getJSONArray("views").length())
            ui.runOnIdle { dialog.value = false }
            val returned = currentView(session, "companion")
            assertTrue("An earlier companion frame URL revived across controller focus loss",
                second.getLong("epoch") != returned.getLong("epoch") ||
                    second.getString("source") != returned.getString("source"))
            val source = checkNotNull(ThemeViewSources.registry.find(
                ScreenScope.COMPANION, returned.getString("source")))
            var replacement: AutoCloseable? = null
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main)
            try {
                ui.runOnIdle {
                    val fake = ThemeContextHost(scope, { true }, rootIdentity = Any()) { }
                    replacement = ThemeContexts.registry.register(fake)
                    assertEquals("A different root revived the old companion before recomposition",
                        null, source.current())
                }
            } finally {
                replacement?.close()
                scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        } finally { session.close() }
    }

    @Test fun aCompanionSourceBoundWhileItsControllerIsCoveredWaitsForSafeFocusReturn() {
        companionOverlay()
        val dialog = androidx.compose.runtime.mutableStateOf(false)
        val session = companionEditor(dialog)
        var replacement: AutoCloseable? = null
        try {
            val first = currentView(session, "companion")
            ui.runOnIdle { dialog.value = true }
            ui.waitForIdle()
            assertEquals(0, viewCatalog(session).getJSONArray("views").length())
            ui.runOnIdle {
                replacement = ThemeContexts.registry.register(
                    checkNotNull(ThemeContexts.registry.registrations.value).host)
            }
            ui.waitForIdle()
            assertEquals("Covered controller authorized pixels", 0,
                viewCatalog(session).getJSONArray("views").length())
            ui.runOnIdle { dialog.value = false }
            val returned = currentView(session, "companion")
            assertTrue("An older root's source revived after re-registration",
                first.getString("source") != returned.getString("source"))
        } finally { replacement?.close(); session.close() }
    }

    @Test fun aDelayedStartCannotReopenAfterThePageStops() {
        val requested = ComputerThemeEditor.generation()
        ComputerThemeEditor.stop()
        ComputerThemeEditor.start(ui.activity.applicationContext, requested)
        assertEquals(Receiving.Off, ComputerThemeEditor.now.value)
    }

    @Test fun tightPageShowsTheWholeMainButtonPreview() {
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) { ThemeColorScreen(bundled) { } }
            }
        } }
        ui.waitForIdle()
        val preview = ui.onNodeWithContentDescription(ui.activity.getString(R.string.theme_color_preview))
            .assertIsDisplayed().captureToImage()
        assertTrue("Main button preview was clipped by the page", preview.height >= 64)
        ui.onNodeWithText(ui.activity.getString(R.string.theme_color_start)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.theme_color_back)).assertIsDisplayed()
    }

    @Test fun controllerBackReturnsToThemingAndClosesEditing() {
        ComputerThemeEditor.start(ui.activity.applicationContext)
        ui.waitUntil(10_000) { ComputerThemeEditor.now.value is Receiving.Open }
        ui.waitForIdle()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(5_000) { returned == 1 }
        assertEquals(Receiving.Off, ComputerThemeEditor.now.value)
    }

    @Test fun nativeRepairKeepsTheThemeAndMakesStartAvailableAgain() {
        ui.activityRule.scenario.onActivity { activity ->
            val file = File(root, "appearance.json")
            file.writeText(JSONObject(file.readText()).put("workspaceReceipt", "owned-invalid-fixture").toString())
            Appearance.load(file)
            check(Appearance.set("metric.cornerDp", "12"))
            activity.setContent { ThemeColorScreen(bundled) { returned++ } }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.theme_workspace_repair)).assertIsDisplayed().performClick()
        ui.waitUntil(5_000) { !Appearance.workspaceProblem() }
        ui.onNodeWithText(ui.activity.getString(R.string.theme_workspace_repair_ok)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.theme_color_start)).assertIsDisplayed()
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        assertTrue(Appearance.canUndo())
        assertEquals(Receiving.Off, ComputerThemeEditor.now.value)
    }

    @Test fun nativeTrialExplainsNamingAndRetainsTheDraftAfterKeepOrCancel() {
        for (keep in listOf(false, true)) {
            val baseline = Appearance.shown.value
            val candidate = baseline.copy(overrides = baseline.overrides + ("color.accent" to "#F1CF8F"))
            ui.runOnIdle { Appearance.startTrial("Naming trial", candidate) }
            nativeNames(large = keep)
            ui.onNodeWithText("Keep or cancel this trial before naming a look.")
                .performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Name this look").assertDoesNotExist()
            assertTrue("Starting a new trial must clear the previous naming acknowledgement",
                ui.onAllNodesWithText("Named copy kept. Your theme still saves automatically.")
                    .fetchSemanticsNodes().isEmpty())
            captureNativeName(if (keep) "trial-large" else "trial-wide")
            val draft = if (keep) "Kept native trial" else "Cancelled native trial"
            ui.onNode(hasSetTextAction()).scrollIfNeeded().performTextReplacement(draft)
            assertTrue(Appearance.names().none { it.name == draft })
            ui.onNodeWithText(if (keep) "Keep" else "Cancel").scrollIfNeeded().performClick()
            ui.onNodeWithText("Name this look").scrollIfNeeded().assertIsDisplayed()
            ui.onNodeWithText("Keep or cancel this trial before naming a look.").assertDoesNotExist()
            ui.onNode(hasSetTextAction()).assertTextEquals(draft)
            ui.onNodeWithText("Name this look").performClick()
            val expected = if (keep) candidate else baseline
            assertEquals(expected, Appearance.names().first { it.name == draft }.look)
            assertEquals(expected, Appearance.shown.value)
        }
    }

    @Test fun nativeNamingReportsRealSuccessAndFailedWritesRetainTheDraft() {
        nativeNames()
        val file = File(root, "appearance.json"); val before = file.readBytes()
        val baseline = Appearance.shown.value
        ui.onNode(hasSetTextAction()).scrollIfNeeded().performTextReplacement("Native saved copy")
        ui.onNodeWithText("Name this look").scrollIfNeeded().performClick()
        val success = "Named copy kept. Your theme still saves automatically."
        ui.onNodeWithText(success).scrollIfNeeded().assertIsDisplayed()
        captureNativeName("success-wide")
        ui.onNode(androidx.compose.ui.test.SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.LiveRegion,
            androidx.compose.ui.semantics.LiveRegionMode.Polite)).assertExists()
        assertEquals(baseline, Appearance.names().single().look)
        assertEquals(0L, JSONObject(file.readText()).getLong("revision")); assertTrue(!Appearance.canUndo())
        assertTrue(!before.contentEquals(file.readBytes()))
        val bytes = file.readBytes(); val names = Appearance.names()
        ui.onNode(hasSetTextAction()).scrollIfNeeded().performTextReplacement("Retained retry")
        ui.onNodeWithText(success).assertDoesNotExist()
        val held = File(root.parentFile, root.name + "-held")
        assertTrue(root.renameTo(held)); root.writeText("synthetic write refusal")
        try {
            ui.onNodeWithText("Name this look").scrollIfNeeded().performClick()
            ui.onNodeWithText("That change could not be kept. Nothing was changed.")
                .scrollIfNeeded().assertIsDisplayed()
            ui.onNodeWithText(success).assertDoesNotExist()
            captureNativeName("failure-wide")
            ui.onNode(hasSetTextAction()).assertTextEquals("Retained retry")
            assertEquals(names, Appearance.names()); assertEquals(baseline, Appearance.shown.value)
        } finally { assertTrue(root.delete()); assertTrue(held.renameTo(root)) }
        assertTrue(bytes.contentEquals(file.readBytes()))
        ui.onNodeWithText("Name this look").scrollIfNeeded().performClick()
        ui.onNodeWithText(success).scrollIfNeeded().assertIsDisplayed()
        assertEquals(2, Appearance.names().size)
        assertEquals(0L, JSONObject(file.readText()).getLong("revision")); assertTrue(!Appearance.canUndo())
    }

    private fun nativeNames(large: Boolean = false) {
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val look by Appearance.shown.collectAsState()
            CompositionLocalProvider(LocalDensity provides Density(1f, if (large) 1.6f else 1f)) {
                Box(Modifier.requiredSize(if (large) 430.dp else 785.dp, if (large) 900.dp else 300.dp)
                    .testTag("native-name-test-panel")) { AppearancePage(Appearance.theme(bundled, look)) }
            }
        } }
        if (ui.onAllNodesWithText("Named looks ▾").fetchSemanticsNodes().isEmpty()) {
            ui.onNodeWithText("Elements ▾").performClick()
            ui.onNodeWithText("Named looks").scrollIfNeeded().performClick()
        }
        ui.onNodeWithContentDescription("Name for this look").assertExists()
    }

    private fun captureNativeName(label: String) {
        val nonce = androidx.test.platform.app.InstrumentationRegistry.getArguments()
            .getString("nativeNameCapture") ?: return
        check(Regex("[0-9a-f]{32}").matches(nonce))
        val folder = File(ui.activity.cacheDir, "native-name-" + nonce).apply { check(isDirectory || mkdir()) }
        File(folder, label + ".png").outputStream().use {
            check(ui.onNodeWithTag("native-name-test-panel").captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun coloredPixels(name: String): Int {
        val pixels = ui.onNodeWithContentDescription(name).captureToImage().toPixelMap()
        var count = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val color = pixels[x, y]
            if (kotlin.math.abs(color.red * 255 - 34) < 1 && kotlin.math.abs(color.green * 255 - 68) < 1 &&
                kotlin.math.abs(color.blue * 255 - 136) < 1) count++
        }
        return count
    }
}
