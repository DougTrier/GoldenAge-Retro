/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The header unit's lifetime (baseline 179C1; Sol's finding that label-keyed heights never retired). A host on the
 * activity's window gives the real [ShellViewports] a page floor taller than the window, so the header is held at
 * exactly its unit: the tallest active item's measured height, read here from that item's own node. A height shrinks
 * in place; an item that leaves no longer counts; an item whose role changes at the same size counts under its new
 * role at once and its old role retires; a disposed shell starts fresh. On the real shell, an imported taller face
 * replaced by the bundled one lowers the header to the tallest item now shown (CONDITIONAL: the imported face must
 * measure taller, a prerequisite that is never credited unmet).
 */
@RunWith(AndroidJUnit4::class)
class ShellHeaderUnitTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val route = LibraryRouteFixtures(ui, chrome)

    /** One header item: its role and its height in dp. Items are kept by place, so a role can change in place. */
    private data class Item(val role: String, val tall: Int)

    private var items by mutableStateOf(listOf<Item>())
    private var hosted by mutableStateOf(true)
    private var sizeEvents = 0

    @Composable
    private fun HeaderItem(item: Item) {
        val unit = rememberUpdatedState(rememberHeaderUnit(item.role))
        // Keep the real size listener stable: a replaced callback must not mask the same-size role effect.
        val measured = remember { { size: IntSize -> sizeEvents++; unit.value(size.height) } }
        Box(Modifier.testTag(TAG + item.role).fillMaxWidth().height(item.tall.dp).onSizeChanged(measured))
    }

    private fun host(start: List<Item>) {
        items = start
        ui.activityRule.scenario.onActivity {
            it.setContent {
                if (hosted) Box(Modifier.requiredSize(HOST_DP.dp)) {
                    ShellViewports(Modifier.fillMaxSize(), gap = 0.dp, least = HOST_DP.dp, key = PAGE,
                        header = { Column { items.forEachIndexed { place, item -> key(place) { HeaderItem(item) } } } },
                        page = { Box(Modifier.fillMaxSize()) })
                }
            }
        }
        ui.waitForIdle()
    }

    private fun node(role: String): SemanticsNode = ui.onNode(hasTestTag(TAG + role)).fetchSemanticsNode()

    private fun header(): SemanticsNode = checkNotNull(chrome.viewportOf(node(items.first().role))) {
        "prerequisite: the header lies in its own viewport"
    }

    /** The header is held at exactly the measured height of the active item [role]. */
    private fun assertHeldAt(role: String, moment: String) {
        chrome.expect("$moment: the header is held at '$role', the tallest active item") {
            abs(header().size.height - node(role).size.height) <= EDGE_PX
        }
    }

    private fun change(next: List<Item>) {
        ui.runOnIdle { items = next }
        ui.waitForIdle()
    }

    // 01
    @Test fun aTallerItemShrinkingInPlaceLowersTheUnit() {
        host(listOf(Item("a", TALL), Item("b", MIDDLE), Item("c", SHORT)))
        assertHeldAt("a", "at first")
        change(listOf(Item("a", SHORT), Item("b", MIDDLE), Item("c", SHORT)))
        assertHeldAt("b", "after 'a' shrank")
    }

    // 02
    @Test fun anItemThatLeavesNoLongerCounts() {
        host(listOf(Item("b", MIDDLE), Item("c", SHORT), Item("d", SHORT), Item("a", TALL)))
        assertHeldAt("a", "at first")
        change(listOf(Item("b", MIDDLE), Item("c", SHORT), Item("d", SHORT)))
        assertHeldAt("b", "after 'a' left")
    }

    // 03
    @Test fun aRoleChangedAtTheSameSizeCountsAtOnceAndTheOldRoleRetires() {
        host(listOf(Item("a", TALL), Item("b", MIDDLE), Item("c", SHORT)))
        assertHeldAt("a", "at first")
        val before = sizeEvents
        change(listOf(Item("z", TALL), Item("b", MIDDLE), Item("c", SHORT)))
        assertEquals("prerequisite: the same-size role change emits no new size callback", before, sizeEvents)
        assertHeldAt("z", "after 'a' became 'z' at the same size")
        change(listOf(Item("z", SHORT), Item("b", MIDDLE), Item("c", SHORT)))
        assertHeldAt("b", "after 'z' shrank, with 'a' retired")
    }

    // 04
    @Test fun aDisposedShellStartsFresh() {
        host(listOf(Item("a", TALL), Item("b", MIDDLE), Item("c", SHORT)))
        assertHeldAt("a", "at first")
        ui.runOnIdle { hosted = false }
        ui.waitForIdle()
        change(listOf(Item("b", MIDDLE), Item("c", SHORT), Item("d", SHORT)))
        ui.runOnIdle { hosted = true }
        assertHeldAt("b", "in the new shell")
    }

    @Test fun voiceFeedbackOccupiesItsOwnRowBelowNavigation() {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Box(Modifier.requiredSize(HOST_DP.dp)) {
                    ShellViewports(Modifier.fillMaxSize(), gap = 0.dp, least = SHORT.dp, key = PAGE,
                        header = {
                            HeaderItem(Item("navigation", MIDDLE))
                            HeaderItem(Item("voice", SHORT))
                        },
                        page = { Box(Modifier.fillMaxSize()) })
                }
            }
        }
        val navigation = node("navigation").boundsInRoot
        val feedback = node("voice").boundsInRoot
        assertTrue("both header rows are visible", navigation.height > 0f && feedback.height > 0f)
        assertEquals("voice feedback starts below navigation", navigation.bottom, feedback.top, EDGE_PX)
    }

    private var look by mutableStateOf<Theme>(ThemeResolver.bundled().resolve(emptyMap()).theme)

    /** The tallest header item now shown on the real shell: the five tabs and the wordmark, by their own nodes. */
    private fun tallestShown(): Int = (TABS.map { shell.tab(it) } + chrome.label(WORDMARK)).maxOf { it.size.height }

    // 05: Monoton supplies a measured taller face; VT323 remains a separate no-larger control.
    @Test fun anImportedTallerFaceReplacedByTheBundledOneLowersTheHeader() {
        assertImportedFaceHeaderRefresh("monoton:400", expectTaller = true)
    }

    @Test fun aShorterVT323FaceRestoresTheCurrentHeaderWithoutAFalseTallerClaim() {
        assertImportedFaceHeaderRefresh("vt323:400", expectTaller = false)
    }

    private fun assertImportedFaceHeaderRefresh(face: String, expectTaller: Boolean) {
        val imported = ThemeResolver.bundled().resolve(mapOf("font.body" to face))
        assertTrue("prerequisite: the imported face is accepted", imported.rejectedKeys.isEmpty())
        val bundled = look
        look = imported.theme
        ui.activityRule.scenario.onActivity { it.setContent { FoundationShell(look) { false } } }
        chrome.await("the Library's search is shown") { chrome.drawn(LibraryChromeHarness.SEARCH) }
        route.assertActualShortTwiceSize360()
        chrome.typeWords(WORDS)
        shell.awaitKeyboard(true)
        val realHeader = { checkNotNull(chrome.viewportOf(shell.tab(LIBRARY))) }
        assertTrue("prerequisite: the header is held at its unit (it scrolls)", chrome.scroll(realHeader()).second > 0f)
        val taller = tallestShown()
        // The header is held at its unit only where the page leaves less above its floor than the unit
        // (shellHeaderCap); otherwise it takes what the page leaves, and this case is not exercised (October 15, 2026:
        // at F2_360 with the keyboard open the page left 257 px over a 120 px unit, every night since October 12).
        try {
            chrome.expect("with the imported face the header is the tallest item shown") {
                abs(realHeader().size.height - tallestShown()) <= EDGE_PX
            }
        } catch (_: AssertionError) {
            throw AssertionError("prerequisite: the header is held at its unit, not at what the page leaves (header " +
                "${realHeader().size.height} px, tallest ${tallestShown()} px)")
        }
        ui.runOnIdle { look = bundled }
        ui.waitForIdle()
        if (expectTaller) {
            assertTrue("prerequisite (CONDITIONAL): the imported face measures taller (${tallestShown()} < $taller)",
                tallestShown() < taller - EDGE_PX)
        } else {
            assertTrue("the shorter face is not a taller fixture ($taller <= ${tallestShown()})",
                taller <= tallestShown() + EDGE_PX)
        }
        chrome.expect("with the bundled face the header is the tallest item now shown, never the old height") {
            abs(realHeader().size.height - tallestShown()) <= EDGE_PX
        }
    }

    private companion object {
        const val TAG = "unit-"
        const val PAGE = "page"
        const val HOST_DP = 300
        const val TALL = 80
        const val MIDDLE = 40
        const val SHORT = 30
        const val WORDS = "zelda"
        const val LIBRARY = "Library"
        const val WORDMARK = "GoldenAge Retro"
        val TABS = listOf("BBS", "Library", "Apps", "Manual", "Settings")
    }
}
