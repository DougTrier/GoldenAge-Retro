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
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import com.goldenageretro.theme.MetricRole
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Complete real Share entry for a selected image; private proof/operator scene only. */
@RunWith(AndroidJUnit4::class)
class SingleImageExport1006Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private lateinit var scene: SingleImageScene1006
    private var dismissKeyboard: () -> Unit = {}
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private class ReturnedFile1006(private val file: Uri?) : ActivityResultRegistry(), ActivityResultRegistryOwner {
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
        assertEquals("operator", args.getString("look1006-mode"))
        val library = hasText(real.getString(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui.waitUntil(20_000) { ui.onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
        scene = SingleImageScene1006(real)
        scene.create()
    }

    @After fun releaseOwnedPage() {
        try {
            if (::scene.isInitialized) captureEnd1014()
            ui.activityRule.scenario.onActivity { it.setContent {} }
            ui.waitForIdle()
        } finally {
            if (::scene.isInitialized) scene.release()
            AppearancePictures.testRoot = null
            Appearance.load(real)
        }
    }

    private fun captureEnd1014() {
        val attempt = runCatching {
            val dialogs = ui.onAllNodes(isDialog())
            for (index in dialogs.fetchSemanticsNodes().indices) {
                File(scene.handoff, "image1014-end-$index.txt").writeText(dialogs[index].printToString())
                val bitmap = dialogs[index].captureToImage().asAndroidBitmap()
                File(scene.handoff, "image1014-end-$index.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
        attempt.exceptionOrNull()?.let {
            File(scene.handoff, "image1014-capture-error.txt").writeText(it.toString())
        }
    }

    private fun stage(expected: String) = assertEquals(expected, args.getString("look1006-stage"))

    private fun mount(file: Uri? = null, fontScale: Float? = null): ReturnedFile1006 {
        val registry = ReturnedFile1006(file)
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

    private fun readyNode1014(text: String) {
        ui.waitUntil(5_000) {
            val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().singleOrNull()
            val view = (node?.root as? ViewRootForTest)?.view
            view != null && ui.runOnIdle { view.isAttachedToWindow && view.hasWindowFocus() }
        }
    }

    private fun pinnedScope955(id: Int) {
        readyNode1014(real.getString(id))
        ui.onNodeWithText(real.getString(id)).assertIsDisplayed().performClick()
    }

    @Test fun creditCompanionCannotBeAppliedAsALook1006() {
        stage("credits1006")
        val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        val bytes = try {
            bitmap.eraseColor(0x4088AA22)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        val hash = checkNotNull(AppearancePictures.store(scene.context, bytes).first)
        val credit = LookCredits897("Earlier1006", "Original image credit1006")
        val look = Appearance.shown.value.copy(backdrops = mapOf(ScreenScope.BOTH to hash),
            sourceCredits = credit, elementCredits = mapOf("backdrop.BOTH" to credit))
        val result = prepareImage1006(scene.context, ImageInput1006(scene.token, "Exporter1006", "Notes1006", look,
            LookScope955(setOf("backdrop.BOTH"))))
        assertTrue(result.toString(), result is ImageReady1006)
        val prepared = (result as ImageReady1006).prepared
        try {
            val before = scene.saved.readBytes()
            val registry = mount(Uri.fromFile(prepared.credits.file))
            click(R.string.look_import)
            waitText1006(real.getString(R.string.look_import_not_package))
            assertEquals(1, registry.launches)
            assertTrue(ui.onAllNodesWithText(real.getString(R.string.look_import_try)).fetchSemanticsNodes().isEmpty())
            ui.onNodeWithText("Back to sharing").performClick()
            assertArrayEquals(before, scene.saved.readBytes())
            assertArrayEquals(bytes, AppearancePictures.original(scene.context, hash))
            assertEquals(0, scene.sharedCount())
        } finally { prepared.discard() }
    }

    private fun waitText1006(value: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(value).performScrollTo().assertIsDisplayed()
    }

    @Test fun selectedBackdropOffersStandardImageExportWithOriginalAndCredits1006() {
        stage("image1006")
        val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        val pixels = try {
            bitmap.eraseColor(0x4088AA22)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        val hash = checkNotNull(AppearancePictures.store(scene.context, pixels).first)
        val source = LookCredits897("Synthetic1006", "Original image credit1006")
        val current = Appearance.shown.value
        assertTrue(Appearance.commit(current.copy(backdrops = current.backdrops + (ScreenScope.BOTH to hash),
            sourceCredits = source,
            elementCredits = current.elementCredits + (LookParts955.picture(ScreenScope.BOTH) to source))))
        val before = scene.saved.readBytes()
        mount()
        fields(scene.token, "Synthetic1006", "Notes1006")
        click(R.string.look955_whole)
        pinnedScope955(R.string.look955_none)
        ui.onNodeWithText(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_categories)))
            .assertIsDisplayed().performClick()
        readyNode1014(real.getString(R.string.look955_elements))
        ui.onNodeWithText(real.getString(R.string.look955_elements)).assertIsDisplayed().performClick()
        val selected = real.getString(R.string.look955_checked, real.getString(R.string.look_scope_both), 0, 1)
        ui.onNodeWithText(selected).performScrollTo().assertIsDisplayed().performClick()
        pinnedScope955(R.string.look955_done)
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText(real.getString(R.string.look955_choose)).fetchSemanticsNodes().isEmpty()
        }
        val one = real.resources.getQuantityString(R.plurals.look955_selected_count, 1, 1)
        ui.onNodeWithText(one).performScrollTo().assertIsDisplayed()
        assertArrayEquals(before, scene.saved.readBytes())
        assertArrayEquals(pixels, AppearancePictures.original(scene.context, hash))
        assertEquals(0, scene.sharedCount())
        image("image1006-selection.png")
        assertTrue("A selected background must expose its standard-image export",
            ui.onAllNodesWithText("Export image").fetchSemanticsNodes().isNotEmpty())
        ui.onNodeWithText("Export image").performScrollTo().assertIsDisplayed().performClick()
        readyNode1014("Original file")
        ui.onNodeWithText("Review image export").assertIsDisplayed()
        ui.onNodeWithText("Original file", substring = true).assertIsDisplayed()
        ui.onNodeWithContentDescription(real.getString(R.string.image1014_preview)).performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(theme.metric(MetricRole.ACTION).dp)
        ui.onNodeWithText("Original image credit1006", substring = true).performScrollTo().assertIsDisplayed()
        image("image1014-review.png", dialog = true)
        ui.onNodeWithText("Back to sharing").performClick()
        assertArrayEquals(before, scene.saved.readBytes())
        assertArrayEquals(pixels, AppearancePictures.original(scene.context, hash))
        assertEquals(0, scene.sharedCount())
    }

}

/** Private state and exactly scoped shared rows; handoff remains until the bound adapter captures it. */
private class SingleImageScene1006(private val real: Context) {
    val token = "GAR1006-" + UUID.randomUUID().toString().replace("-", "").take(24)
    val root = File(real.cacheDir, token)
    val handoff = File(real.filesDir, "look1006-handoff")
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

}
