/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-10.
/**
 * The shared KeyboardOnRequest itself (baseline 182; INV-307/329/330), with the real keyboard, on MainActivity's real
 * window and input dispatch, in a test-owned host: one plain focusable square above one box holding one text field,
 * wired exactly as the Library and the Manual wire theirs (`rememberKeyboardOnRequest`, `keyboardHost`,
 * `keyboardField`). The host only observes which key codes reach the box (MainActivity rewrites A to D-pad centre
 * before Compose sees it; the codes are printed on the timeline, never asserted). Input is real (RealInput); words are
 * typed by real keys.
 */
@RunWith(AndroidJUnit4::class)
class KeyboardOnRequestImeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val timeline = ImeTimeline()
    private val input = RealInput(ui, timeline)
    private val seen = CopyOnWriteArrayList<Int>()
    private val surface = object : ImeSurface {
        override val fieldName = FIELD
        override fun field(): SemanticsNode =
            ui.onNode(hasContentDescription(FIELD), useUnmergedTree = true).fetchSemanticsNode()
        override fun box(): SemanticsNode = ui.onNode(hasContentDescription(HOST)).fetchSemanticsNode()
        override fun reveal(node: SemanticsNode) = node
        override fun keyboardMode() = input.leaveTouchMode()
        override fun restoreTouchMode() = input.restoreTouchMode()
    }
    private val ime = ImeLifecycle(surface, input)

    @After fun retire() = input.retire()

    private fun hosted(what: String, block: () -> Unit) {
        input.attach()
        timeline.diagnosed(what, { "${input.describe(FIELD)}; key codes at the box $seen" }) {
            ui.activityRule.scenario.onActivity { it.setContent { Host() } }
            input.await("the test-owned host is shown") { input.fields(FIELD) == 1 }
            block()
            timeline.mark("key codes that reached the box: $seen")
        }
    }

    @Composable
    private fun Host() {
        val entry = rememberKeyboardOnRequest()
        var words by remember { mutableStateOf("") }
        Column(Modifier.fillMaxSize().padding(HOST_PADDING.dp)) {
            Box(Modifier.size(TARGET.dp).focusable().semantics { contentDescription = BEFORE })
            Box(Modifier.fillMaxWidth().heightIn(min = TARGET.dp)
                .onPreviewKeyEvent { seen += it.nativeKeyEvent.keyCode; false }
                .keyboardHost(entry).semantics { contentDescription = HOST }) {
                BasicTextField(words, { words = it }, Modifier.fillMaxWidth().keyboardField(entry)
                    .semantics { contentDescription = FIELD }, singleLine = true)
            }
        }
    }

    // 01
    @Test fun passiveDPadArrivalOnTheHostLeavesTheKeyboardClosed() = hosted("K01") { ime.passiveArrival() }

    // 02 (MainActivity delivers A as D-pad centre: the printed codes show what reached the box)
    @Test fun aRealButtonAOnTheHostOpensTheKeyboardOnce() =
        hosted("K02") { ime.keyAdmission(KeyEvent.KEYCODE_BUTTON_A, "A") }

    // 03
    @Test fun aRealDPadCentreOnTheHostOpensTheKeyboardOnce() =
        hosted("K03") { ime.keyAdmission(KeyEvent.KEYCODE_DPAD_CENTER, "D-pad centre") }

    // 04
    @Test fun aRealEnterOnTheHostOpensTheKeyboardOnce() =
        hosted("K04") { ime.keyAdmission(KeyEvent.KEYCODE_ENTER, "Enter") }

    // 05
    @Test fun aRawTouchOnTheFieldOpensTheKeyboardOnce() = hosted("K05") { ime.touchAdmission() }

    // 06
    @Test fun backClosesTheKeyboardKeepsTheWordsAndHandsFocusToTheBox() =
        hosted("K06") { ime.backKeepsWords(WORDS) }

    // 07
    @Test fun aFreshRequestAfterARealCloseOpensTheKeyboardOnceMore() =
        hosted("K07") { ime.freshRequestAfterClose(WORDS) }

    // 08 (INV-911)
    @Test fun aControllerBClosesTheKeyboardKeepsTheWordsAndHandsFocusToTheBox() =
        hosted("K08") { ime.bKeepsWords(WORDS) }

    private companion object {
        const val FIELD = "test-owned field"
        const val HOST = "test-owned field box"
        const val BEFORE = "test-owned square"
        const val WORDS = "zelda"
        const val TARGET = 64
        const val HOST_PADDING = 24
    }
}
