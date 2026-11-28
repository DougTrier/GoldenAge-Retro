/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import com.goldenageretro.theme.MetricRole
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real native secondary content, controlled viewport; no second window, arrangement write or overlay setting. */
@RunWith(AndroidJUnit4::class)
class IdentifyPanel884Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private lateinit var panel: IdentifyPanel884
    private val events = mutableListOf<String>()
    private var keep: () -> Unit = { events.add("keep") }
    private var undo: () -> Unit = { events.add("undo") }
    private val roles get() = ui.activity.getString(R.string.arrange_roles, 1,
        ui.activity.getString(R.string.arrange_pos_top), 2, ui.activity.getString(R.string.arrange_pos_bottom))

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("identify884-mode"))
    }

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    private fun render(width: Int = 785, height: Int = 300, font: Float = 1f, preview: Boolean = true) {
        val configuration = Configuration(ui.activity.resources.configuration).apply {
            densityDpi = 160; fontScale = font
        }
        val nativeContext = ui.activity.createConfigurationContext(configuration)
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
                Box(Modifier.requiredSize(width.dp, height.dp).testTag("identify884")) {
                    AndroidView(factory = {
                        IdentifyPanel884(nativeContext, theme, { keep() }, { undo() }).let {
                            panel = it
                            if (preview) it.showPreview(10, roles) else it.showIdentify(2)
                            it.view
                        }
                    }, modifier = Modifier.fillMaxSize())
                }
            }
        } }
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(width, panel.view.width); assertEquals(height, panel.view.height)
            assertTrue("fixture content must be attached and shown",
                panel.view.isAttachedToWindow && panel.view.isShown)
            val root = Rect()
            assertTrue("fixture root must have a visible viewport", panel.view.getGlobalVisibleRect(root))
            assertEquals(width, root.width()); assertEquals(height, root.height())
        }
    }

    private fun texts(root: View = panel.view): List<TextView> = buildList {
        if (root is TextView && root.visibility == View.VISIBLE) add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(texts(root.getChildAt(index)))
    }

    private fun button(id: Int) = texts().filterIsInstance<Button>().single {
        it.text.toString() == ui.activity.getString(id)
    }

    private fun whole(view: TextView) {
        val visible = Rect()
        val bounds = "size=${view.width}x${view.height}, viewport=${panel.view.width}x${panel.view.height}, " +
            "textPx=${view.textSize}, layout=${view.layout?.height}, requested=${view.isLayoutRequested}, " +
            "padding=${view.compoundPaddingTop}/${view.compoundPaddingBottom}, fallback=${view.isFallbackLineSpacing}"
        assertTrue("${view.text}: must be visible; $bounds", view.getGlobalVisibleRect(visible))
        assertEquals("${view.text}: full width", view.width, visible.width())
        assertEquals("${view.text}: full height", view.height, visible.height())
        val layout = requireNotNull(view.layout)
        assertTrue("${view.text}: text is not clipped internally; $bounds",
            layout.height <= view.height - view.compoundPaddingTop - view.compoundPaddingBottom)
        assertTrue("${view.text}: no ellipsis", (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
    }

    private fun capture(name: String) {
        val bitmap = ui.onNodeWithTag("identify884").captureToImage().asAndroidBitmap()
        File(ui.activity.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun shortWidePreviewKeepsBothConfirmationActionsAndAllTextUnclipped() {
        render()
        capture("identify884-preview-wide.png")
        ui.runOnIdle {
            whole(button(R.string.arrange_keep)); whole(button(R.string.arrange_undo))
            texts().forEach(::whole)
        }
        capture("identify884-preview-wide.png")
        assertTrue(events.isEmpty())
    }

    @Test fun identityNumbersAndInstructionsFitNormalWideSecondaryAndNarrowSizes() {
        for ((width, height) in listOf(785 to 300, 683 to 360, 320 to 500)) {
            render(width, height, preview = false)
            capture("identify884-identity-${width}x$height.png")
            ui.runOnIdle {
                texts().forEach(::whole)
                assertTrue(texts().none { it is Button })
                assertTrue(texts().any { it.text.toString() == "2" })
            }
        }
        capture("identify884-identify-narrow.png")
    }

    @Test fun previewCountRolesAndFullButtonsFitEveryNormalSample() {
        for ((width, height) in listOf(785 to 300, 683 to 360, 320 to 500)) {
            render(width, height)
            for (seconds in listOf(1, 10, 999)) {
                ui.runOnIdle { panel.showPreview(seconds, roles) }
                ui.waitForIdle()
                capture("identify884-preview-${width}x$height-$seconds.png")
                ui.runOnIdle {
                    texts().forEach(::whole)
                    assertTrue(texts().any { it.text.toString() == seconds.toString() })
                    assertTrue(texts().any { it.text.toString() == roles })
                    assertTrue(button(R.string.arrange_keep).height >= 44)
                    assertTrue(button(R.string.arrange_undo).height >= 44)
                }
            }
        }
        capture("identify884-preview-narrow.png")
    }

    @Test fun largeTextCanRevealEveryInstructionAndConfirmationAction() {
        render(320, 300, 2f)
        val visible = ui.runOnIdle { texts() }
        for (view in visible) {
            if (view is Button) {
                ui.runOnIdle { view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true) }
                ui.waitForIdle()
                ui.runOnIdle { whole(view) }
            } else {
                // A readable paragraph may be taller than the viewport; each complete line must be revealable.
                val lines = ui.runOnIdle { requireNotNull(view.layout).lineCount }
                for (line in 0 until lines) {
                    ui.runOnIdle {
                        val layout = requireNotNull(view.layout)
                        view.requestRectangleOnScreen(Rect(0, view.compoundPaddingTop + layout.getLineTop(line),
                            view.width, view.compoundPaddingTop + layout.getLineBottom(line)), true)
                    }
                    ui.waitForIdle()
                    ui.runOnIdle { wholeLine(view, line) }
                }
            }
        }
        capture("identify884-preview-large.png")
        assertTrue(events.isEmpty())
    }

    private fun wholeLine(view: TextView, line: Int) {
        val location = IntArray(2); val origin = IntArray(2)
        view.getLocationOnScreen(location); panel.view.getLocationOnScreen(origin)
        val layout = requireNotNull(view.layout)
        val top = location[1] + view.compoundPaddingTop + layout.getLineTop(line)
        val bottom = location[1] + view.compoundPaddingTop + layout.getLineBottom(line)
        val revealed = top >= origin[1] && bottom <= origin[1] + panel.view.height
        assertTrue("${view.text}: line $line must be fully revealable", revealed)
        assertEquals(0, layout.getEllipsisCount(line))
        assertTrue(layout.height <= view.height - view.compoundPaddingTop - view.compoundPaddingBottom)
    }

    @Test fun localizedDigitsRetainNativeFallbackSpacingAndFitTheirLine() {
        val before = Locale.getDefault()
        val arabic = Locale.forLanguageTag("ar")
        try {
            Locale.setDefault(arabic)
            render(683, 360, preview = false)
            capture("identify884-identity-arabic.png")
            ui.runOnIdle {
                val formatted = NumberFormat.getIntegerInstance(arabic).format(2)
                val number = texts().single { it.text.toString() == formatted }
                assertEquals(TextView(panel.view.context).isFallbackLineSpacing, number.isFallbackLineSpacing)
                whole(number)
            }
        } finally { Locale.setDefault(before) }
        assertEquals(before, Locale.getDefault())
    }

    @Test fun actionTextUsesTheResolvedBodyMetricAtOrdinaryAndLargeFont() {
        for (font in listOf(1f, 2f)) {
            render(font = font)
            ui.runOnIdle {
                val expected = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                    theme.metric(MetricRole.BODY), panel.view.resources.displayMetrics)
                assertEquals(expected, button(R.string.arrange_keep).textSize, .01f)
                assertEquals(expected, button(R.string.arrange_undo).textSize, .01f)
            }
        }
    }

    @Test fun currentCallbacksReceiveOnlyTheirOwnTapAndIdentifyHidesBothActions() {
        render()
        keep = { events.add("current keep") }; undo = { events.add("current undo") }
        for (id in listOf(R.string.arrange_keep, R.string.arrange_undo)) {
            val at = ui.runOnIdle {
                val location = IntArray(2); val origin = IntArray(2); val target = button(id)
                target.getLocationOnScreen(location); panel.view.getLocationOnScreen(origin)
                Offset(location[0] - origin[0] + target.width / 2f, location[1] - origin[1] + target.height / 2f)
            }
            ui.onNodeWithTag("identify884").performTouchInput { click(at) }
            ui.waitForIdle()
        }
        assertEquals(listOf("current keep", "current undo"), events)
        ui.runOnIdle { panel.showIdentify(2) }
        ui.waitForIdle()
        ui.runOnIdle { assertTrue(texts().none { it is Button }) }
        assertEquals(listOf("current keep", "current undo"), events)
    }
}
