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
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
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

/** Complete normal Share workflow; proof/operator-only enlarged review witness. */
@RunWith(AndroidJUnit4::class)
class ExportReview1004Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private lateinit var scene: ExportScene1004
    private var dismissKeyboard: () -> Unit = {}
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private class ReturnedFile1004(private val file: Uri?) : ActivityResultRegistry(), ActivityResultRegistryOwner {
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
        assertEquals("operator", args.getString("look1004-mode"))
        val library = hasText(real.getString(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui.waitUntil(20_000) { ui.onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
        scene = ExportScene1004(real)
        scene.create()
        if (args.getString("dialog1004-control") == "oracle") {
            check(android.os.Build.HARDWARE == "ranchu")
            scene.injectPendingOracle()
        }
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

    private fun stage(expected: String) = assertEquals(expected, args.getString("look1004-stage"))

    private fun mount(file: Uri? = null, fontScale: Float? = null): ReturnedFile1004 {
        val registry = ReturnedFile1004(file)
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

    private fun review900(expectedFiles: Int = 0) {
        click(R.string.look_export)
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Review export").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Review export").assertIsDisplayed()
        reviewWindow900(1)
        assertEquals("review must not publish", expectedFiles, scene.sharedCount())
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
private class ExportScene1004(private val real: Context) {
    val token = "GAR1004-" + UUID.randomUUID().toString().replace("-", "").take(24)
    val root = File(real.cacheDir, token)
    val handoff = File(real.filesDir, "look1004-handoff")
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

    /** Disposable-emulator negative control: a real pending row with the exact long-form export name. */
    fun injectPendingOracle() {
        val values = android.content.ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "N".repeat(48) + ".goldenage-look.json")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Goldenage/Looks/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        checkNotNull(real.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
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
