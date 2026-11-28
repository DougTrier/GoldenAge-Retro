/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.content.ComponentName
import android.content.ContextWrapper
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.goldenageretro.launcher.ink
import com.goldenageretro.theme.ColorRole
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual Appearance controls/review, private look owner, no publication or external picker launch. */
@RunWith(AndroidJUnit4::class)
class IconDependencyUi984Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var root: File
    private lateinit var wrapped: Context
    private val canary = byteArrayOf(9, 8, 4)

    @Before fun ownUi984() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        ui.waitUntil(STARTUP_MS) {
            ui.onAllNodesWithText(text(R.string.library)).fetchSemanticsNodes().isNotEmpty()
        }
        root = File(context.cacheDir, "look-ui984-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwned984()
        File(root, "canary").writeBytes(canary)
        wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, MISSING_PACK))
    }

    @After fun detachUi984() {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        try {
            if (::root.isInitialized) {
                assertOwned984()
                assertArrayEquals(canary, File(root, "canary").readBytes())
                check(root.deleteRecursively())
            }
        } finally { Appearance.load(context) }
    }

    @Test fun compactOwnerAndExportReviewShowThePortableReference984() = exercise984(1f, "compact")

    @Test fun enlargedOwnerAndExportReviewShowThePortableReference984() = exercise984(2f, "enlarged")

    @Test fun perAppWriteFailureAndExplicitRetryAtStandardText999() = perAppRetry999(1f, "standard")

    @Test fun perAppWriteFailureAndExplicitRetryAtEnlargedText999() = perAppRetry999(2f, "enlarged")

    private fun perAppRetry999(font: Float, label: String) {
        val component = ComponentName(context.packageName, MainActivity::class.java.name)
        val unrelated = ComponentName(context.packageName, "Unrelated999")
        val before = File(root, "appearance.json").readBytes()
        val blocker = File(root, "icon-pack-own").apply { check(mkdir()) }
        val marker = File(blocker, "canary999").apply { writeText("retained999") }
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalContext provides wrapped,
                    LocalDensity provides Density(density.density, font)) {
                    Column(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND))) {
                        AppIconChoice(theme, component)
                    }
                }
            }
        }
        val desired = text(R.string.app_icon_own)
        wait984(desired)
        ui.waitUntil(READY_MS) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.onNodeWithText(desired).assertIsDisplayed().performClick()
        val failed = text(R.string.app_icon_not_saved)
        wait984(failed)
        ui.onNodeWithText(failed).assertIsDisplayed()
        assertTrue(ui.onAllNodesWithText(text(R.string.app_icon_pending)).fetchSemanticsNodes().isEmpty())
        val retry = text(R.string.app_icon_retry, desired)
        ui.onNodeWithText(retry).assertIsDisplayed()
        assertEquals("retained999", marker.readText())
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        assertTrue(IconPacks.ownIcons(wrapped).isEmpty())
        capture984("per-app-$label-failed999")
        check(marker.delete()); check(blocker.delete())
        ui.onNodeWithText(retry).performClick()
        ui.waitUntil(READY_MS) { component.flattenToString() in IconPacks.ownIcons(wrapped) }
        wait984(text(R.string.app_icon_pack))
        ui.onNodeWithText(text(R.string.app_icon_pack)).assertIsDisplayed()
        assertTrue(ui.onAllNodesWithText(failed).fetchSemanticsNodes().isEmpty())
        assertEquals(setOf(component.flattenToString()), IconPacks.ownIcons(wrapped))
        assertFalse(unrelated.flattenToString() in IconPacks.ownIcons(wrapped))
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        capture984("per-app-$label-kept999")
    }

    @Test fun missingDependencyPreviewBackCancelAndDeselectionPreserveTheOwner987() {
        val input = mountImport987(1f)
        val before = File(root, "appearance.json").readBytes()
        val incoming = "org.goldenage.incoming987"
        preview987(input, incoming, text(R.string.look984_icon_missing, incoming), "missing987")
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        click987(R.string.look_import_back)
        assertEquals(MISSING_PACK, IconPacks.chosen(wrapped))
        preview987(input, incoming, text(R.string.look984_icon_missing, incoming))
        click987(R.string.look_import_try)
        ui.waitUntil(READY_MS) { IconPacks.chosen(wrapped) == incoming }
        assertTrue(IconPacks.chosenMissing(wrapped))
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        click987(R.string.look_cancel_trial)
        assertEquals(MISSING_PACK, IconPacks.chosen(wrapped))
        preview987(input, incoming, text(R.string.look984_icon_missing, incoming))
        val two = context.resources.getQuantityString(R.plurals.look955_selected_count, 2, 2)
        ui.onNodeWithText(two).performScrollTo().assertIsDisplayed().performClick()
        val selected = text(R.string.look955_checked, text(R.string.look_icon_packs), 1, 1)
        wait984(selected)
        ui.onNodeWithText(selected).performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText(text(R.string.look955_done)).assertIsDisplayed().performClick()
        ui.waitUntil(READY_MS) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        click987(R.string.look_import_try)
        ui.waitUntil(READY_MS) { Appearance.trying.value != null }
        assertEquals(MISSING_PACK, IconPacks.chosen(wrapped))
        assertEquals("4", Appearance.shown.value.overrides["metric.cornerDp"])
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        click987(R.string.look_cancel_trial)
        assertEquals(MISSING_PACK, IconPacks.chosen(wrapped))
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
    }

    @Test fun installedAndOwnDependencyPreviewKeepUndoAtLargeText987() {
        val standard = InstrumentationRegistry.getArguments().getString("import1005-control") == "standard"
        val input = mountImport987(if (standard) 1f else 2f)
        val pack = instrumentation.context.packageName
        assertEquals(context.packageName + ".test", pack)
        assertTrue(IconPacks.installed(wrapped).any { it.packageName == pack })
        for (choice in listOf(pack, "")) {
            val before = File(root, "appearance.json").readBytes()
            val caption = if (choice.isEmpty()) text(R.string.look984_icon_own)
                else text(R.string.look984_icon_dependency, choice)
            preview987(input, choice, caption, if (choice.isEmpty()) "own987" else "installed987")
            requireRenderedDialogFont1002(ui.onNodeWithText(caption, useUnmergedTree = true), 2f,
                if (choice.isEmpty()) "import987-own" else "import987-installed")
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
            click987(R.string.look_import_try)
            ui.waitUntil(READY_MS) { Appearance.trying.value != null }
            assertEquals(choice.ifEmpty { null }, IconPacks.chosen(wrapped))
            assertFalse(IconPacks.chosenMissing(wrapped))
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
            click987(R.string.look_keep)
            ui.waitUntil(READY_MS) { Appearance.trying.value == null }
            Appearance.load(wrapped)
            assertEquals(IconDependency984(choice.ifEmpty { null }), Appearance.shown.value.iconDependency)
            click987(R.string.look_undo)
            ui.waitUntil(READY_MS) { IconPacks.chosen(wrapped) == MISSING_PACK }
        }
    }

    @Test fun importPreviewCountsAdmittedIconsAndPreservesLegacyAndRefusedControls988() {
        val input = mountImport987(1f)
        val before = File(root, "appearance.json").readBytes()
        val scenes = listOf("org.goldenage.count988" to 2, "" to 2, null to 1, 7 to 1)
        for ((index, scene) in scenes.withIndex()) {
            val (choice, expected) = scene
            val version = if (choice == null) 1 else 3
            val json = JSONObject().put("schemaVersion", version).put("minimumFeatureVersion", version)
                .put("name", "Count988").put("author", "Synthetic").put("credits", "")
                .put("overrides", JSONObject().put("metric.cornerDp", "4"))
                .put("backdrops", JSONObject()).put("pictures", JSONObject())
            if (choice != null) json.put("iconPack", choice)
                .put("scope", JSONArray(listOf(IconDependency984.KEY, "metric.cornerDp")))
            input.file.writeText(json.toString())
            click987(R.string.look_import)
            wait984(text(R.string.look_import_name, "Count988", "Synthetic"))
            capture984("count988-$index")
            ui.onNodeWithText(text(R.string.look_import_counts, expected, 0))
                .performScrollTo().assertIsDisplayed()
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
            assertEquals(MISSING_PACK, IconPacks.chosen(wrapped))
            assertEquals(null, Appearance.trying.value)
            click987(R.string.look_import_back)
            assertArrayEquals(before, File(root, "appearance.json").readBytes())
        }
    }

    @Test fun settledExportReviewFramesPreserveTheLook990() {
        mountImport987(1f)
        val before = File(root, "appearance.json").readBytes()
        click987(R.string.look_export)
        val caption = text(R.string.look984_icon_dependency, MISSING_PACK)
        wait984(caption)
        ui.onNodeWithText(caption).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.look900_confirm)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.look_import_back)).assertIsDisplayed()
        frames990("review990")
        ui.onNodeWithText(text(R.string.look_import_back)).performClick()
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        assertEquals(MISSING_PACK, IconPacks.chosen(wrapped))
    }

    @Test fun settledLargeImportFramesPreserveTheLook990() {
        val input = mountImport987(2f)
        val before = File(root, "appearance.json").readBytes()
        val pack = instrumentation.context.packageName
        val caption = text(R.string.look984_icon_dependency, pack)
        preview987(input, pack, caption)
        ui.onNodeWithText(text(R.string.look_import_counts, 2, 0)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(caption).performScrollTo().assertIsDisplayed()
        frames990("large990")
        click987(R.string.look_import_back)
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        assertEquals(MISSING_PACK, IconPacks.chosen(wrapped))
        assertEquals(null, Appearance.trying.value)
    }

    /** Accessibility idle is not render proof: retain all timed raw frames for explicit visual review. */
    private fun frames990(label: String) {
        ui.waitForIdle()
        instrumentation.uiAutomation.waitForIdle(500, READY_MS)
        val began = SystemClock.elapsedRealtime()
        for ((index, delay) in listOf(0L, 1_500L, 5_000L).withIndex()) {
            SystemClock.sleep(delay)
            capture984("$label-$index")
            val elapsed = SystemClock.elapsedRealtime() - began
            File(context.cacheDir, "look990-times.txt").appendText("$label/$index elapsedMs=$elapsed\n")
        }
    }

    private class ImportReturn987(val file: File) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            check(contract is ActivityResultContracts.OpenDocument)
            check(input is Array<*> && "application/json" in input)
            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        }
    }

    private fun mountImport987(scale: Float): ImportReturn987 {
        val registry = ImportReturn987(File(root, "incoming987.json"))
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalContext provides wrapped,
                LocalDensity provides Density(density.density, scale),
                LocalActivityResultRegistryOwner provides registry) { AppearancePage(theme) }
        } }
        pick984(text(R.string.theming1052_elements), text(R.string.look_share))
        ui.waitUntil(READY_MS) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        return registry
    }

    private fun preview987(input: ImportReturn987, choice: String, caption: String, capture: String? = null) {
        input.file.writeText(JSONObject().put("schemaVersion", 3).put("minimumFeatureVersion", 3)
            .put("name", "Private987").put("author", "Synthetic").put("credits", "")
            .put("scope", JSONArray(listOf(IconDependency984.KEY, "metric.cornerDp")))
            .put("overrides", JSONObject().put("metric.cornerDp", "4"))
            .put("backdrops", JSONObject()).put("pictures", JSONObject()).put("iconPack", choice).toString())
        click987(R.string.look_import)
        wait984(caption)
        ui.onNodeWithText(caption).performScrollTo().assertIsDisplayed()
        if (capture != null) capture984(capture)
        ui.onNodeWithText(text(R.string.look_import_try)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.look_import_back)).performScrollTo().assertIsDisplayed()
    }

    private fun click987(id: Int) = ui.onNodeWithText(text(id)).performScrollTo().assertIsDisplayed().performClick()

    private fun exercise984(fontScale: Float, label: String) {
        assertEquals(fontScale, context.resources.configuration.fontScale, 0.01f)
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalContext provides wrapped,
                    LocalActivityResultRegistryOwner provides activity) { AppearancePage(theme) }
            }
        }
        pick984(text(R.string.theming1052_elements), text(R.string.look_icon_packs))
        wait984(text(R.string.look_icon_pack_missing, MISSING_PACK))
        ui.onNodeWithText(text(R.string.look_icon_pack_none)).performScrollTo().assertIsDisplayed().performClick()
        ui.waitUntil(READY_MS) { IconPacks.chosen(wrapped) == null }
        ui.onNodeWithText(text(R.string.look_undo)).performScrollTo().assertIsDisplayed().performClick()
        ui.waitUntil(READY_MS) { IconPacks.chosen(wrapped) == MISSING_PACK }
        pick984(text(R.string.look_icon_packs), text(R.string.look_share))
        val before = File(root, "appearance.json").readBytes()
        ui.onNodeWithText(text(R.string.look_export)).performScrollTo().assertIsDisplayed().performClick()
        val caption = text(R.string.look984_icon_dependency, MISSING_PACK)
        wait984(caption)
        ui.onNodeWithText(caption).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.look900_confirm)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.look_import_back)).assertIsDisplayed()
        capture984(label)
        ui.onNodeWithText(text(R.string.look_import_back)).performClick()
        ui.waitUntil(READY_MS) { ui.onAllNodesWithText(caption).fetchSemanticsNodes().isEmpty() }
        assertArrayEquals("review and Back never publish or change the look", before,
            File(root, "appearance.json").readBytes())
        assertEquals(MISSING_PACK, IconPacks.chosen(wrapped))
    }

    private fun pick984(current: String, next: String) {
        ui.onNodeWithText("$current ▾").assertIsDisplayed().performClick()
        ui.waitUntil(READY_MS) { ui.runOnIdle {
            WindowInspector.getGlobalWindowViews().any { view ->
                val params = view.layoutParams
                params is WindowManager.LayoutParams && params.type == WindowManager.LayoutParams.TYPE_APPLICATION &&
                    view.hasWindowFocus()
            }
        } }
        wait984(next)
        ui.onNodeWithText(next).performScrollTo().assertIsDisplayed().performClick()
    }

    private fun wait984(label: String) {
        ui.waitUntil(READY_MS) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture984(label: String) {
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(context.cacheDir, "look984-$label.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    private fun assertOwned984() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }

    private fun text(id: Int, vararg values: Any): String = context.getString(id, *values)

    private companion object {
        const val MISSING_PACK = "org.goldenage.unavailable984"
        const val STARTUP_MS = 20_000L
        const val READY_MS = 10_000L
    }
}
