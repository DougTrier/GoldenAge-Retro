/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.MediaStore
import android.system.Os
import android.view.WindowInsets
import androidx.activity.compose.LocalActivityResultRegistryOwner
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Share-page callbacks and owned shared files; injected picker returns are explicitly not external picker UI. */
@RunWith(AndroidJUnit4::class)
class LookShareUi896Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private lateinit var scene: LookScene896
    private var dismissKeyboard: () -> Unit = {}
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private class ReturnedFile(private val file: Uri?) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        var launches = 0
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            check(contract is ActivityResultContracts.OpenDocument)
            check((input as Array<*>).contains("application/json"))
            launches++
            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(checkNotNull(file)))
        }
    }

    @Before fun ownedPage() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", args.getString("look896-mode"))
        val library = hasText(real.getString(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui.waitUntil(20_000) { ui.onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
        scene = LookScene896(real)
        scene.create()
    }

    @After fun releaseOwnedPage() {
        try {
            ui.activityRule.scenario.onActivity { it.setContent {} }
            ui.waitForIdle()
        } finally {
            if (::scene.isInitialized) scene.release()
            AppearancePictures.testRoot = null
            Appearance.load(real)
        }
    }

    private fun stage(expected: String) = assertEquals(expected, args.getString("look896-stage"))

    private fun mount(file: Uri? = null, fontScale: Float? = null): ReturnedFile {
        val registry = ReturnedFile(file)
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            val density = LocalDensity.current
            val shownDensity = fontScale?.let { Density(density.density, it) } ?: density
            SideEffect { dismissKeyboard = { focus.clearFocus(force = true); keyboard?.hide() } }
            CompositionLocalProvider(LocalContext provides scene.context, LocalDensity provides shownDensity,
                LocalActivityResultRegistryOwner provides registry) { AppearancePage(theme) }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.onNodeWithText(real.getString(R.string.look872_dropdown, real.getString(R.string.theming1052_elements)))
            .performClick()
        ui.onNodeWithText(real.getString(R.string.look_share)).performScrollTo().assertIsDisplayed().performClick()
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        return registry
    }

    private fun click(id: Int) = ui.onNodeWithText(real.getString(id))
        .performScrollTo().assertIsDisplayed().performClick()

    private fun waitText(value: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(value).performScrollTo().assertIsDisplayed()
    }

    private fun review900(expectedFiles: Int = 0) {
        click(R.string.look_export)
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Review export").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Review export").assertIsDisplayed()
        reviewWindow900(1)
        assertEquals("review must not publish", expectedFiles, scene.sharedCount())
    }

    private fun confirm900() {
        ui.onNodeWithText(real.getString(R.string.look900_confirm)).assertIsDisplayed().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Review export").fetchSemanticsNodes().isEmpty() }
        waitText(real.getString(R.string.look_exported))
    }

    private fun detail900(current: Int, next: Int) {
        ui.onNodeWithText(real.getString(R.string.look872_dropdown, real.getString(current))).performClick()
        reviewWindow900(2)
        ui.onNodeWithText(real.getString(next)).performClick()
        reviewWindow900(1)
    }

    private fun reviewWindow900(count: Int) {
        ui.waitUntil(5_000) { ui.runOnIdle {
            val dialogs = WindowInspector.getGlobalWindowViews().filter {
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
            }
            dialogs.size == count && dialogs.any { it.hasWindowFocus() }
        } }
    }

    private fun fields(name: String, author: String? = null, credits: String? = null) {
        val nodes = ui.onAllNodes(hasSetTextAction())
        assertEquals(3, nodes.fetchSemanticsNodes().size)
        nodes[0].performTextReplacement(name)
        if (author != null) nodes[1].performTextReplacement(author)
        if (credits != null) nodes[2].performTextReplacement(credits)
        ui.runOnIdle { dismissKeyboard() }
        ui.waitUntil(5_000) { ui.runOnIdle {
            ui.activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
        } }
        ui.waitForIdle()
    }

    private fun image(name: String, dialog: Boolean = false) {
        val bitmap = (if (dialog) ui.onNode(isDialog()) else ui.onRoot()).captureToImage().asAndroidBitmap()
        File(scene.handoff, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun incoming(variant: Boolean = false): Pair<Uri, JSONObject> {
        val raw = android.util.Base64.decode(checkNotNull(args.getString("look896-data")), android.util.Base64.NO_WRAP)
        val expected = checkNotNull(args.getString("look896-sha"))
        assertTrue(expected.matches(Regex("[0-9a-f]{64}")))
        assertEquals(expected, LookScene896.sha(raw))
        val original = JSONObject(String(raw, Charsets.UTF_8))
        assertTrue(original.getString("name").startsWith("GAR896-"))
        val json = JSONObject(original.toString())
        if (variant) {
            json.put("future896", JSONObject())
            json.getJSONObject("overrides").put("color.accent", "not-a-colour896")
            json.getJSONObject("backdrops").put("MAIN", "0".repeat(64))
        }
        val file = File(scene.root, "incoming.json").apply {
            writeBytes(if (variant) json.toString().toByteArray(Charsets.UTF_8) else raw)
        }
        return Uri.fromFile(file) to json
    }

    private fun detail(label: String, text: String) {
        waitText(label)
        ui.onNodeWithText(label).performClick()
        val close = hasText("Back to preview") and
            SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)
        ui.waitUntil(5_000) { ui.onAllNodes(close).fetchSemanticsNodes().isNotEmpty() }
        waitText(text)
        ui.onNodeWithText("Back to preview").performClick()
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }

    private fun importAndPreview(registry: ReturnedFile, json: JSONObject) {
        val count = registry.launches
        click(R.string.look_import)
        val credits = real.getString(R.string.look_import_credits, json.getString("credits"))
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(credits).fetchSemanticsNodes().isNotEmpty() ||
                ui.onAllNodesWithText("Credits").fetchSemanticsNodes().isNotEmpty()
        }
        if (ui.onAllNodesWithText(credits).fetchSemanticsNodes().isEmpty()) detail("Credits", credits)
        else waitText(credits)
        assertEquals(count + 1, registry.launches)
        waitText(real.getString(R.string.look_import_name, json.getString("name"), json.getString("author")))
    }

    private fun pinnedScope955(id: Int) = ui.onNodeWithText(real.getString(id)).assertIsDisplayed().performClick()

    @Test fun scopeChooserClearAndCancelUseTheDialogWindow955() {
        stage("scope955")
        mount()
        fields(scene.token, "Scope creator955", "Scope notes955")
        val before = scene.saved.readBytes()
        click(R.string.look955_whole)
        ui.onNodeWithText(real.getString(R.string.look955_choose)).assertIsDisplayed()
        pinnedScope955(R.string.look955_none)
        ui.waitForIdle()
        assertEquals("Clear must leave no pending Done action", 0,
            ui.onAllNodesWithText(real.getString(R.string.look955_done)).fetchSemanticsNodes().size)
        pinnedScope955(R.string.look872_cancel)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(real.getString(R.string.look955_choose)).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText(real.getString(R.string.look955_whole)).assertIsDisplayed()
        val nodes = ui.onAllNodes(hasSetTextAction())
        nodes[0].assertTextEquals(scene.token)
        nodes[1].assertTextEquals("Scope creator955")
        nodes[2].assertTextEquals("Scope notes955")
        assertArrayEquals(before, scene.saved.readBytes())
        assertEquals(0, scene.sharedCount())
        image("scope-cancel955.png")
    }

    @Test fun selectedCategoryUsesTheNormalExportReviewAndWritesOnlyThatScope955() {
        stage("scope955")
        assertTrue(Appearance.set("font.body", "serif:400"))
        mount()
        fields(scene.token, "Scope creator955", "Scope notes955")
        val before = scene.saved.readBytes()
        click(R.string.look955_whole)
        pinnedScope955(R.string.look955_none)
        ui.onNodeWithText(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_categories)))
            .assertIsDisplayed().performClick()
        ui.onNodeWithText(real.getString(R.string.look955_elements)).assertIsDisplayed().performClick()
        val corner = real.getString(R.string.look955_checked, real.getString(propertyLabel900("metric.cornerDp")), 0, 1)
        ui.onNodeWithText(corner).performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_elements)))
            .assertIsDisplayed().performClick()
        ui.onNodeWithText(real.getString(R.string.look955_categories)).assertIsDisplayed().performClick()
        val sizes = real.getString(R.string.look955_checked, real.getString(R.string.look955_sizes),
            1, com.goldenageretro.theme.MetricRole.entries.size)
        ui.onNodeWithText(sizes).performScrollTo().assertIsDisplayed().performClick()
        pinnedScope955(R.string.look955_done)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(real.getString(R.string.look955_choose)).fetchSemanticsNodes().isEmpty() }
        review900()
        image("scope-selected-review955.png", dialog = true)
        confirm900()
        val json = JSONObject(String(scene.exportedBytes(), Charsets.UTF_8))
        assertEquals(2, json.getInt("schemaVersion"))
        assertEquals(2, json.getInt("minimumFeatureVersion"))
        val declared = json.getJSONArray("scope")
        val ids = (0 until declared.length()).map { declared.getString(it) }.toSet()
        assertEquals(com.goldenageretro.theme.MetricRole.entries.map { "metric.${it.key}" }.toSet(), ids)
        assertEquals(setOf("metric.cornerDp"), json.getJSONObject("overrides").keys().asSequence().toSet())
        assertEquals(0, json.getJSONObject("backdrops").length())
        assertEquals(0, json.getJSONObject("pictures").length())
        assertArrayEquals(before, scene.saved.readBytes())
        assertEquals("serif:400", Appearance.shown.value.overrides["font.body"])
        assertEquals(1, scene.sharedCount())
    }

    @Test fun scopedPackageUsesNormalImportTrialKeepAndUndoWithoutReplacingOtherChoices955() {
        stage("scope955")
        assertTrue(Appearance.set("font.body", "serif:400"))
        val json = JSONObject().put("schemaVersion", 2).put("minimumFeatureVersion", 2)
            .put("name", "Selected corner955").put("author", "Scope creator955").put("credits", "Scope notes955")
            .put("scope", org.json.JSONArray().put("metric.cornerDp"))
            .put("overrides", JSONObject().put("metric.cornerDp", "12"))
            .put("backdrops", JSONObject()).put("pictures", JSONObject())
        val file = File(scene.root, "scoped-incoming955.json").apply { writeText(json.toString()) }
        val before = scene.saved.readBytes()
        val names = Appearance.names()
        val registry = mount(Uri.fromFile(file))
        importAndPreview(registry, json)
        image("scope-import-preview955.png")
        click(R.string.look_import_try)
        waitText(real.getString(R.string.look_trying, json.getString("name")))
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals("serif:400", Appearance.shown.value.overrides["font.body"])
        assertArrayEquals(before, scene.saved.readBytes())
        click(R.string.look_cancel_trial)
        assertArrayEquals(before, scene.saved.readBytes())
        importAndPreview(registry, json)
        click(R.string.look_import_try)
        click(R.string.look_keep)
        ui.runOnIdle { Appearance.load(scene.saved) }
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals("serif:400", Appearance.shown.value.overrides["font.body"])
        assertEquals(names, Appearance.names())
        click(R.string.look_undo)
        ui.runOnIdle { Appearance.load(scene.saved) }
        assertEquals("4", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals("serif:400", Appearance.shown.value.overrides["font.body"])
        assertEquals(names, Appearance.names())
        image("scope-import-undo955.png")
    }

    @Test fun senderExportsActualSharedBytesThroughTheNormalPage() {
        stage("sender")
        val bitmap = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888)
        val pixels = try {
            bitmap.eraseColor(0x4088AA22)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        val hash = checkNotNull(AppearancePictures.store(scene.context, pixels).first)
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        assertTrue(Appearance.setBackdrop(ScreenScope.BOTH, hash))
        mount()
        fields(scene.token, "Synthetic creator896",
            "Self-created artwork896; attribution must travel with these pixels.")
        review900()
        confirm900()
        val raw = scene.exportedBytes()
        val json = JSONObject(String(raw, Charsets.UTF_8))
        assertEquals(scene.token, json.getString("name"))
        assertEquals("Synthetic creator896", json.getString("author"))
        assertEquals("Self-created artwork896; attribution must travel with these pixels.", json.getString("credits"))
        assertEquals(hash, json.getJSONObject("backdrops").getString("BOTH"))
        assertArrayEquals(pixels, android.util.Base64.decode(json.getJSONObject("pictures").getString(hash), 0))
        val outgoing = File(scene.handoff, "export.json")
        check(outgoing.createNewFile())
        outgoing.writeBytes(raw)
        assertEquals(LookScene896.sha(raw), LookScene896.sha(outgoing.readBytes()))
        image("sender.png")
    }

    @Test fun actualSenderPackageShowsCreditsAndExplicitTrialCancelKeepUndo() {
        stage("receiver")
        val (uri, json) = incoming()
        val before = scene.saved.readBytes()
        val names = Appearance.names()
        val registry = mount(uri)
        importAndPreview(registry, json)
        assertArrayEquals(before, scene.saved.readBytes())
        image("preview.png")
        click(R.string.look_import_try)
        waitText(real.getString(R.string.look_trying, json.getString("name")))
        assertArrayEquals(before, scene.saved.readBytes())
        image("trial.png")
        click(R.string.look_cancel_trial)
        ui.runOnIdle { assertEquals("4", Appearance.shown.value.overrides["metric.cornerDp"]) }
        assertArrayEquals(before, scene.saved.readBytes())
        importAndPreview(registry, json)
        click(R.string.look_import_try)
        click(R.string.look_keep)
        ui.runOnIdle { Appearance.load(scene.saved) }
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals(json.getJSONObject("backdrops").getString("BOTH"),
            Appearance.shown.value.backdrops[ScreenScope.BOTH])
        assertEquals(names, Appearance.names())
        click(R.string.look_undo)
        ui.runOnIdle { Appearance.load(scene.saved) }
        assertEquals("4", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals(names, Appearance.names())
        assertTrue(Appearance.shown.value.backdrops.isEmpty())
    }

    @Test fun visibleCompatibilityWarningsPrecedeAnExplicitTrial() {
        stage("warnings")
        val (uri, json) = incoming(variant = true)
        val before = scene.saved.readBytes()
        val registry = mount(uri)
        importAndPreview(registry, json)
        detail("Not usable here (1)", real.getString(R.string.look_import_refused, "color.accent"))
        detail("Parts left out (1)", real.getString(R.string.look_import_unknown, "future896"))
        detail("Missing pictures (1)", real.getString(R.string.look_import_missing, 1))
        assertArrayEquals(before, scene.saved.readBytes())
        assertEquals("4", Appearance.shown.value.overrides["metric.cornerDp"])
        image("warnings.png")
        click(R.string.look_import_try)
        waitText(real.getString(R.string.look_trying, json.getString("name")))
        assertArrayEquals(before, scene.saved.readBytes())
        click(R.string.look_cancel_trial)
        assertArrayEquals(before, scene.saved.readBytes())
    }

    @Test fun previewActionFitsWithoutScrollingAndBackKeepsExportDrafts() {
        stage("fit")
        val (_, json) = incoming(variant = true)
        json.put("name", (json.getString("name") + " long imported look").take(48))
        json.put("author", (json.getString("author") + " attribution".repeat(8)).take(64))
        json.put("credits", "Complete source attribution896 ".repeat(80).take(2000))
        val source = File(scene.root, "maximum-metadata.json").apply { writeText(json.toString()) }
        val before = scene.saved.readBytes()
        val registry = mount(Uri.fromFile(source))
        fields("Draft name896", "Draft author896", "Draft credits896")
        importAndPreview(registry, json)
        image("fit.png")
        val frame = ui.onRoot().getUnclippedBoundsInRoot()
        val action = ui.onNodeWithText(real.getString(R.string.look_import_try)).getUnclippedBoundsInRoot()
        assertTrue("preview action must fit without scrolling",
            action.top >= frame.top && action.bottom <= frame.bottom &&
                action.left >= frame.left && action.right <= frame.right)
        for (label in listOf("Credits", "Not usable here (1)", "Parts left out (1)",
            "Missing pictures (1)", "Back to sharing")) {
            val bounds = ui.onNodeWithText(label).getUnclippedBoundsInRoot()
            assertTrue("preview note must fit without scrolling: $label",
                bounds.top >= frame.top && bounds.bottom <= frame.bottom &&
                    bounds.left >= frame.left && bounds.right <= frame.right)
            ui.onNodeWithText(label).assertIsDisplayed()
        }
        ui.onNodeWithText("Back to sharing").performClick()
        val nodes = ui.onAllNodes(hasSetTextAction())
        assertEquals(3, nodes.fetchSemanticsNodes().size)
        nodes[0].assertTextEquals("Draft name896")
        nodes[1].assertTextEquals("Draft author896")
        nodes[2].assertTextEquals("Draft credits896")
        assertArrayEquals(before, scene.saved.readBytes())
        assertEquals("4", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun privateReferencesBlockReviewWithoutLosingDraftsOrCredits902() {
        stage("private")
        mount()
        val cases = listOf(null to "Photo: /s902/draft",
            LookCredits897("Earlier902", "Photo: C:/s902/source") to "New note902")
        for ((source, notes) in cases) {
            ui.runOnIdle { assertTrue(Appearance.commit(Appearance.shown.value.copy(sourceCredits = source))) }
            val durable = scene.saved.readBytes()
            val names = Appearance.names()
            fields("Draft902", "Maker902", notes)
            review900()
            val confirms = ui.onAllNodesWithText(real.getString(R.string.look900_confirm)).fetchSemanticsNodes().size
            if (confirms != 0) image("before-private-review.png", dialog = true)
            assertEquals("private references must block review confirmation902", 0, confirms)
            ui.onNodeWithText("Local file references or URL sign-in information cannot be shared. " +
                "Use portable names and credits.").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Back to sharing").performClick()
            ui.onAllNodes(hasSetTextAction())[0].assertTextEquals("Draft902")
            ui.onAllNodes(hasSetTextAction())[1].assertTextEquals("Maker902")
            ui.onAllNodes(hasSetTextAction())[2].assertTextEquals(notes)
            assertArrayEquals(durable, scene.saved.readBytes())
            assertEquals(names, Appearance.names())
            assertEquals(source, Appearance.shown.value.sourceCredits)
            assertEquals(0, scene.sharedCount())
        }
    }

    @Test fun reviewedPublicAttributionStillPublishesTheExactProtectedCredits902() {
        stage("public")
        val source = LookCredits897("Earlier902", "Photo: https://e.invalid/license?edition=2")
        ui.runOnIdle { assertTrue(Appearance.commit(Appearance.shown.value.copy(sourceCredits = source))) }
        val durable = scene.saved.readBytes()
        val names = Appearance.names()
        mount()
        fields(scene.token, "José902 / Team", "Art / type / colors")
        review900()
        confirm900()
        val json = JSONObject(String(scene.exportedBytes(), Charsets.UTF_8))
        assertEquals(scene.token, json.getString("name"))
        assertEquals("José902 / Team", json.getString("author"))
        assertEquals("Photo: https://e.invalid/license?edition=2\n\nSource author: Earlier902\n\n" +
            "Art / type / colors", json.getString("credits"))
        assertEquals("4", json.getJSONObject("overrides").getString("metric.cornerDp"))
        assertEquals(1, scene.sharedCount())
        assertArrayEquals(durable, scene.saved.readBytes())
        assertEquals(names, Appearance.names())
        assertEquals(source, Appearance.shown.value.sourceCredits)
    }

    @Test fun importPreviewCountsOnlyAdmittedSettings901() {
        stage("counts")
        val valid = mapOf("metric.cornerDp" to "9")
        val cases = listOf(
            (valid + (1..64).associate { "future.$it" to "value" }) to 0,
            (valid + mapOf("k".repeat(65) to "value")) to 0,
            (valid + mapOf("future" to "v".repeat(129))) to 0,
            (valid + (1..63).associate { "future.$it" to "value" }) to 1,
            (valid + mapOf("future" to "value")) to 1,
            (valid + mapOf("package-size" to "value")) to 1,
            (valid + mapOf("image.backdrop" to "none")) to 2,
            emptyMap<String, String>() to 0,
        )
        val file = File(scene.root, "counts901.json")
        val durable = scene.saved.readBytes()
        val names = Appearance.names()
        val registry = mount(Uri.fromFile(file))
        fields("Draft901", "Author901", "Credit901")
        for ((index, entry) in cases.withIndex()) {
            val (overrides, expected) = entry
            val json = JSONObject().put("schemaVersion", 1).put("minimumFeatureVersion", 1)
                .put("name", "Synthetic count901-$index").put("author", "Synthetic901").put("credits", "")
                .put("overrides", JSONObject(overrides)).put("backdrops", JSONObject()).put("pictures", JSONObject())
            file.writeText(json.toString())
            val launches = registry.launches
            click(R.string.look_import)
            waitText(real.getString(R.string.look_import_name, json.getString("name"), json.getString("author")))
            assertEquals(launches + 1, registry.launches)
            val summary = real.getString(R.string.look_import_counts, expected, 0)
            val matches = ui.onAllNodesWithText(summary).fetchSemanticsNodes().size
            if (matches != 1) {
                File(scene.handoff, "before-import-count.json").writeText(json.toString())
                image("before-import-count.png")
            }
            assertEquals("import preview must count admitted settings, case $index", 1, matches)
            assertArrayEquals(durable, scene.saved.readBytes())
            assertEquals(names, Appearance.names())
            assertEquals("4", Appearance.shown.value.overrides["metric.cornerDp"])
            assertEquals(0, scene.sharedCount())
            ui.onNodeWithText("Back to sharing").performClick()
            ui.onAllNodes(hasSetTextAction())[0].assertTextEquals("Draft901")
            ui.onAllNodes(hasSetTextAction())[1].assertTextEquals("Author901")
            ui.onAllNodes(hasSetTextAction())[2].assertTextEquals("Credit901")
        }
    }

    @Test fun exportRequiresReviewBeforeAnyFileIsPublished900() {
        stage("review")
        val before = scene.saved.readBytes()
        mount()
        fields(scene.token, "Synthetic reviewer900", "Synthetic source credit900")
        click(R.string.look_export)
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Review export").fetchSemanticsNodes().isNotEmpty() ||
                ui.onAllNodesWithText(real.getString(R.string.look_exported)).fetchSemanticsNodes().isNotEmpty()
        }
        if (scene.sharedCount() == 1) {
            File(scene.handoff, "before-review.json").writeBytes(scene.exportedBytes())
            image("before-review.png")
        }
        assertEquals("export review must precede every shared file", 0, scene.sharedCount())
        ui.onNodeWithText("Review export").assertIsDisplayed()
        image("export-review.png", dialog = true)
        ui.onNodeWithText("Back to sharing").assertIsDisplayed().performClick()
        val nodes = ui.onAllNodes(hasSetTextAction())
        nodes[0].assertTextEquals(scene.token)
        nodes[1].assertTextEquals("Synthetic reviewer900")
        nodes[2].assertTextEquals("Synthetic source credit900")
        assertEquals(0, scene.sharedCount())
        assertArrayEquals(before, scene.saved.readBytes())
    }

    @Test fun importedSourceCreditsSurviveKeepingReloadingAndAnotherExport() {
        stage("credits")
        val (uri, json) = incoming()
        val registry = mount(uri)
        importAndPreview(registry, json)
        click(R.string.look_import_try)
        click(R.string.look_keep)
        ui.runOnIdle { Appearance.load(scene.saved) }
        fields(scene.token)
        review900()
        confirm900()
        val raw = scene.exportedBytes()
        File(scene.handoff, "credit-export.json").writeBytes(raw)
        image("credit-export.png")
        assertEquals("source credits must survive import and another export", json.getString("credits"),
            JSONObject(String(raw, Charsets.UTF_8)).getString("credits"))
    }

    @Test fun confirmedExportKeepsTheReviewedSnapshotAndNewerEdits900() {
        stage("snapshot")
        mount()
        fields(scene.token, "Synthetic reviewer900", "Synthetic source credit900")
        review900()
        val property = real.getString(R.string.look900_property, real.getString(R.string.look872_metrics_corner), "4")
        ui.onNodeWithText(property).performScrollTo().assertIsDisplayed()
        detail900(R.string.look900_included, R.string.look900_credits)
        ui.onNode(hasText("Synthetic source credit900") and hasAnyAncestor(isDialog()))
            .performScrollTo().assertIsDisplayed()
        detail900(R.string.look900_credits, R.string.look900_excluded)
        ui.onNodeWithText(real.getString(R.string.look900_excluded_icons)).performScrollTo().assertIsDisplayed()
        detail900(R.string.look900_excluded, R.string.look900_included)
        ui.runOnIdle {
            assertTrue(Appearance.set("metric.cornerDp", "7"))
            assertTrue(Appearance.name("Newer900"))
        }
        val durable = scene.saved.readBytes()
        val action = checkNotNull(ui.onNodeWithText(real.getString(R.string.look900_confirm))
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnIdle { action(); action() }
        waitText(real.getString(R.string.look_exported))
        assertEquals("one confirmed opening publishes once", 1, scene.sharedCount())
        val raw = scene.exportedBytes()
        val json = JSONObject(String(raw, Charsets.UTF_8))
        assertEquals("4", json.getJSONObject("overrides").getString("metric.cornerDp"))
        assertEquals(scene.token, json.getString("name"))
        assertEquals("Synthetic reviewer900", json.getString("author"))
        assertEquals("Synthetic source credit900", json.getString("credits"))
        assertEquals("7", Appearance.shown.value.overrides["metric.cornerDp"])
        assertTrue(Appearance.names().any { it.name == "Newer900" })
        assertArrayEquals(durable, scene.saved.readBytes())
        File(scene.handoff, "reviewed-export.json").writeBytes(raw)
        ui.runOnIdle { action() }
        ui.waitForIdle()
        assertEquals(1, scene.sharedCount())
        // The same selected state/metadata is reproducible despite later history/naming and a new output URI.
        ui.runOnIdle { assertTrue(Appearance.set("metric.cornerDp", "4")) }
        val repeatedState = scene.saved.readBytes()
        review900(expectedFiles = 1)
        confirm900()
        assertEquals(2, scene.sharedCount())
        scene.allExportedBytes().forEach { assertArrayEquals(raw, it) }
        assertArrayEquals(repeatedState, scene.saved.readBytes())
    }

    @Test fun refusedReviewDependenciesNeverEnablePublication900() {
        stage("blocked")
        mount()
        fields(scene.token)
        ui.runOnIdle { assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "0".repeat(64))) }
        blocked900(R.string.look900_missing_art)
        ui.runOnIdle {
            assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, null))
            assertTrue(Appearance.set("future900.unsupported", "synthetic-only900"))
        }
        blocked900(R.string.look900_invalid_properties)
        ui.runOnIdle {
            assertTrue(Appearance.commit(Look(mapOf("metric.cornerDp" to "4"), emptyMap(),
                LookCredits897("Synthetic artist900", "C".repeat(2000)))))
        }
        fields(scene.token, credits = "Extra notes900")
        blocked900(R.string.look900_credits_full)
    }

    private fun blocked900(reason: Int) {
        val durable = scene.saved.readBytes()
        review900()
        ui.onNodeWithText(real.getString(reason)).performScrollTo().assertIsDisplayed()
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.look900_confirm)).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText("Back to sharing").performClick()
        assertEquals(0, scene.sharedCount())
        assertArrayEquals(durable, scene.saved.readBytes())
    }

    @Test fun retiredExportOwnersRejectLateAndRepeatedActions900() = runBlocking {
        stage("owner")
        val input = LookExportInput900("Synthetic900", "", "", Look.EMPTY)
        val first = prepareLookExport900(scene.context, input)
        val second = prepareLookExport900(scene.context, input)
        ui.runOnIdle {
            val owner = LookExportOwner900()
            val old = checkNotNull(owner.open())
            assertNull(owner.open())
            owner.prepared(old, first)
            assertSame(first, owner.preview)
            owner.cancel(first)
            val fresh = checkNotNull(owner.open())
            owner.prepared(old, first)
            assertNull("late export preparation must not replace a newer opening", owner.preview)
            assertTrue(owner.preparing)
            owner.prepared(fresh, second)
            assertNull(owner.begin(first))
            val publishing = checkNotNull(owner.begin(second))
            assertNull(owner.begin(second))
            owner.cancel(second)
            assertTrue(owner.publishing)
            assertFalse(owner.completed(old, first))
            assertTrue(owner.completed(publishing, second))
            assertFalse(owner.completed(publishing, second))
            val closing = checkNotNull(owner.open())
            owner.close()
            owner.prepared(closing, first)
            assertNull(owner.preview)
            assertNull(owner.open())
        }
        assertEquals(0, scene.sharedCount())
    }

    @Test fun enlargedReviewKeepsBothActionsInsideItsViewport900() {
        stage("large")
        val durable = scene.saved.readBytes()
        mount(fontScale = if (args.getString("dialog1002-control") == "standard") 1f else 2f)
        fields("N".repeat(48), "A".repeat(64), "C".repeat(2000))
        review900()
        requireRenderedDialogFont1002(ui.onNodeWithText("Review export", useUnmergedTree = true), 2f, "export900")
        val frame = ui.onNode(isDialog()).getUnclippedBoundsInRoot()
        for (label in listOf("Back to sharing", real.getString(R.string.look900_confirm))) {
            val node = ui.onNodeWithText(label).assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("review actions stay in the viewport at enlarged text: $label",
                bounds.top >= frame.top && bounds.bottom <= frame.bottom &&
                    bounds.left >= frame.left && bounds.right <= frame.right)
        }
        image("review-large.png", dialog = true)
        ui.onNodeWithText("Back to sharing").performClick()
        assertEquals(0, scene.sharedCount())
        assertArrayEquals(durable, scene.saved.readBytes())
    }
}

/** Private state and exactly scoped shared rows; handoff remains until the bound adapter captures it. */
private class LookScene896(private val real: Context) {
    val token = "GAR896-" + UUID.randomUUID().toString().replace("-", "").take(24)
    val root = File(real.cacheDir, token)
    val handoff = File(real.filesDir, "look896-handoff")
    val saved = File(root, "appearance.json")
    private var created = false
    private var sharedAdmitted = false
    private val canary = byteArrayOf(8, 9, 6, 19, 26)
    val context = object : ContextWrapper(real) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = root
    }

    fun create() {
        check(root.mkdir())
        created = true
        assertEquals(real.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        File(root, "canary").writeBytes(canary)
        assertFalse(handoff.exists())
        check(handoff.mkdir())
        assertEquals(real.filesDir.canonicalFile, handoff.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(handoff.path).st_uid)
        saved.writeText("""{"schema":1,"revision":0,"look":{"overrides":{},"backdrops":{}},"history":[],"named":[]}""")
        Appearance.load(saved)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertTrue(Appearance.names().isEmpty())
        assertFalse(Appearance.canUndo())
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        assertTrue(Appearance.name("Independent896"))
        AppearancePictures.testRoot = File(root, "pictures")
        assertTrue(rows().isEmpty())
        sharedAdmitted = true
    }

    private fun rows(): List<Uri> {
        val columns = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.IS_PENDING, MediaStore.Downloads.OWNER_PACKAGE_NAME,
            MediaStore.Downloads.RELATIVE_PATH)
        val folder = "Download/Goldenage/Looks/"
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "(" + columns[1] + " LIKE ? OR " + columns[1] + " = ?) AND " +
                    columns[3] + " = ? AND " + columns[4] + " = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf("$token%", "N".repeat(48) + ".goldenage-look.json", real.packageName, folder))
        }
        return checkNotNull(real.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, columns, args, null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    assertTrue(cursor.getString(1).startsWith(token) ||
                        cursor.getString(1) == "N".repeat(48) + ".goldenage-look.json")
                    assertEquals(real.packageName, cursor.getString(3))
                    assertEquals(folder, cursor.getString(4))
                    add(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)))
                }
            }
        }
    }

    fun sharedCount(): Int = rows().size

    fun exportedBytes(): ByteArray = exportBytes(rows().single())

    fun allExportedBytes(): List<ByteArray> = rows().map { exportBytes(it) }

    private fun exportBytes(uri: Uri): ByteArray {
        checkNotNull(real.contentResolver.query(uri, arrayOf(MediaStore.Downloads.IS_PENDING),
            null, null, null)).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        return checkNotNull(real.contentResolver.openInputStream(uri)).use { it.readBytes() }
    }

    fun release() {
        try {
            if (sharedAdmitted) {
                for (uri in rows()) assertEquals(1, real.contentResolver.delete(uri, null, null))
                assertTrue(rows().isEmpty())
            }
            if (created) {
                assertEquals(real.cacheDir.canonicalFile, root.canonicalFile.parentFile)
                assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
                assertArrayEquals(canary, File(root, "canary").readBytes())
            }
        } finally { if (created) check(root.deleteRecursively()) }
    }

    companion object {
        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
