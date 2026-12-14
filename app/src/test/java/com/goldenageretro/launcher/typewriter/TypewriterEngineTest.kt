/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypewriterEngineTest {

    @Test fun alphaLayoutContainsCompleteAlphabetAndMandatoryAndroidFallback() {
        val rows = TypewriterLayouts.buildRows(
            layer = TypewriterLayer.ALPHA,
            shift = TypewriterShiftState.OFF,
            includeNumberRow = true,
            imeOptions = EditorInfo.IME_ACTION_SEARCH,
            multiline = false,
            voiceAvailable = true,
            editToolsOpen = false,
        )
        val keys = rows.flatten()
        val chars = keys.mapNotNull { (it.action as? TypewriterKeyAction.Text)?.value }.toSet()
        for (c in 'a'..'z') {
            assertTrue("Missing letter $c", c.toString() in chars)
        }
        for (d in '0'..'9') {
            assertTrue("Missing digit $d", d.toString() in chars)
        }
        assertTrue("Mandatory Android keyboard switch key missing",
            keys.any { it.action == TypewriterKeyAction.UseAndroidKeyboard })
        assertTrue("Dismiss key missing", keys.any { it.action == TypewriterKeyAction.Dismiss })
        assertTrue("Space key missing", keys.any { it.action == TypewriterKeyAction.Space })
        assertTrue("Backspace key missing", keys.any { it.action == TypewriterKeyAction.Backspace })
        val submit = keys.first { it.action == TypewriterKeyAction.PrimarySubmit }
        assertEquals("SEARCH", submit.label)
    }

    @Test fun shiftOneShotAutoReleasesAndDoubleTapLocksCaps() {
        assertEquals(TypewriterShiftState.SHIFT_ONCE, TypewriterLayouts.nextShiftOnTap(TypewriterShiftState.OFF, doubleTap = false))
        assertEquals(TypewriterShiftState.OFF, TypewriterLayouts.nextShiftAfterCharacter(TypewriterShiftState.SHIFT_ONCE))
        assertEquals(TypewriterShiftState.CAPS_LOCK, TypewriterLayouts.nextShiftOnTap(TypewriterShiftState.SHIFT_ONCE, doubleTap = true))
        assertEquals(TypewriterShiftState.CAPS_LOCK, TypewriterLayouts.nextShiftAfterCharacter(TypewriterShiftState.CAPS_LOCK))
        assertEquals(TypewriterShiftState.OFF, TypewriterLayouts.nextShiftOnTap(TypewriterShiftState.CAPS_LOCK, doubleTap = false))
    }

    @Test fun numericAndSymbolLayersProvidePunctuationAndReturnToAlpha() {
        val numeric = TypewriterLayouts.buildRows(
            layer = TypewriterLayer.NUMERIC,
            shift = TypewriterShiftState.OFF,
            includeNumberRow = false,
            imeOptions = EditorInfo.IME_ACTION_DONE,
            multiline = false,
            voiceAvailable = false,
            editToolsOpen = false,
        ).flatten()
        assertTrue(numeric.any { it.action == TypewriterKeyAction.SwitchLayer(TypewriterLayer.ALPHA) })
        assertTrue(numeric.any { it.action == TypewriterKeyAction.SwitchLayer(TypewriterLayer.SYMBOLS) })
        assertTrue(numeric.any { it.action == TypewriterKeyAction.UseAndroidKeyboard })
        assertEquals("DONE", numeric.first { it.action == TypewriterKeyAction.PrimarySubmit }.label)

        val symbols = TypewriterLayouts.buildRows(
            layer = TypewriterLayer.SYMBOLS,
            shift = TypewriterShiftState.OFF,
            includeNumberRow = false,
            imeOptions = EditorInfo.IME_ACTION_SEND,
            multiline = true,
            voiceAvailable = false,
            editToolsOpen = false,
        ).flatten()
        assertTrue(symbols.any { it.action == TypewriterKeyAction.SwitchLayer(TypewriterLayer.ALPHA) })
        assertTrue(symbols.any { it.action == TypewriterKeyAction.SwitchLayer(TypewriterLayer.NUMERIC) })
        assertEquals("SEND", symbols.first { it.action == TypewriterKeyAction.PrimarySubmit }.label)
    }

    @Test fun editToolRowCoversCursorClipboardAndForwardDelete() {
        val actions = TypewriterLayouts.buildEditToolRow().map { it.action }.toSet()
        assertTrue(TypewriterKeyAction.CursorLeft in actions)
        assertTrue(TypewriterKeyAction.CursorRight in actions)
        assertTrue(TypewriterKeyAction.SelectAll in actions)
        assertTrue(TypewriterKeyAction.Copy in actions)
        assertTrue(TypewriterKeyAction.Cut in actions)
        assertTrue(TypewriterKeyAction.Paste in actions)
        assertTrue(TypewriterKeyAction.ForwardDelete in actions)
    }

    @Test fun basketSlotsRemainWithinNormalizedFanBounds() {
        for (layer in TypewriterLayer.entries) {
            val keys = TypewriterLayouts.buildRows(
                layer = layer,
                shift = TypewriterShiftState.OFF,
                includeNumberRow = true,
                imeOptions = EditorInfo.IME_ACTION_SEARCH,
                multiline = false,
                voiceAvailable = true,
                editToolsOpen = false,
            ).flatten()
            for (k in keys) {
                assertTrue("basketSlot out of range for ${k.id}: ${k.basketSlot}",
                    k.basketSlot in -1f..1f)
            }
        }
    }

    @Test fun sensitivePasswordInputsAlwaysBypassTypewriter() {
        assertTrue(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(isSensitiveEditorInput(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))

        assertFalse(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT))
        assertFalse(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI))
        assertFalse(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertFalse(isSensitiveEditorInput(InputType.TYPE_CLASS_NUMBER))
    }

    @Test fun responsivePresentationAdaptsAcrossTargetDevices() {
        // Anbernic RG DS / RG Rotate 4:3 baseline (640x480 @ 1.5 density ~ 426x320 dp)
        assertEquals(
            TypewriterPresentation.COMPACT,
            resolveTypewriterPresentation(TypewriterPresentation.AUTO, 426f, 320f, onSecondaryDisplay = false),
        )
        // Retroid Pocket Flip 2 / RG556 landscape (1920x1080 @ 2.5 density ~ 768x432 dp) gets full mechanical experience
        assertEquals(
            TypewriterPresentation.FULL_MECHANICAL,
            resolveTypewriterPresentation(TypewriterPresentation.AUTO, 768f, 432f, onSecondaryDisplay = false),
        )
        // Samsung S25 portrait (1080x2340 @ 3.0 density ~ 360x780 dp)
        assertEquals(
            TypewriterPresentation.FULL_MECHANICAL,
            resolveTypewriterPresentation(TypewriterPresentation.AUTO, 360f, 780f, onSecondaryDisplay = false),
        )
        // AYN Thor / Retroid Pocket Duo secondary Command Center deck
        assertEquals(
            TypewriterPresentation.FULL_MECHANICAL,
            resolveTypewriterPresentation(TypewriterPresentation.AUTO, 560f, 480f, onSecondaryDisplay = true),
        )
        // RG DS secondary 4:3 compact deck (height < 280 dp) gracefully uses COMPACT
        assertEquals(
            TypewriterPresentation.COMPACT,
            resolveTypewriterPresentation(TypewriterPresentation.AUTO, 426f, 260f, onSecondaryDisplay = true),
        )
        // Explicit user overrides always win
        assertEquals(
            TypewriterPresentation.KEYS_ONLY,
            resolveTypewriterPresentation(TypewriterPresentation.KEYS_ONLY, 600f, 500f, onSecondaryDisplay = true),
        )
    }

    @Test fun secondaryPlacementRespectsUserChoiceAndDisplayLoss() {
        assertTrue(shouldUseSecondaryTypewriter(TypewriterPlacement.AUTO, secondaryAvailable = true))
        assertFalse(shouldUseSecondaryTypewriter(TypewriterPlacement.AUTO, secondaryAvailable = false))
        assertFalse(shouldUseSecondaryTypewriter(TypewriterPlacement.PRIMARY, secondaryAvailable = true))
        assertTrue(shouldUseSecondaryTypewriter(TypewriterPlacement.SECONDARY, secondaryAvailable = true))
        assertFalse(shouldUseSecondaryTypewriter(TypewriterPlacement.SECONDARY, secondaryAvailable = false))
    }

    @Test fun storageKeyRoundTripIsDeterministic() {
        for (m in KeyboardEngineMode.entries) assertEquals(m, KeyboardEngineMode.fromStorage(m.storageKey))
        for (p in TypewriterPresentation.entries) assertEquals(p, TypewriterPresentation.fromStorage(p.storageKey))
        for (d in TypewriterPlacement.entries) assertEquals(d, TypewriterPlacement.fromStorage(d.storageKey))
        for (s in TypewriterSize.entries) assertEquals(s, TypewriterSize.fromStorage(s.storageKey))
        assertEquals(KeyboardEngineMode.TYPEWRITER, KeyboardEngineMode.fromStorage("unknown"))
        assertEquals(TypewriterPresentation.AUTO, TypewriterPresentation.fromStorage(null))
    }
}
