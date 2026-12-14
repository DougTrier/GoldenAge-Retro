/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import android.view.inputmethod.EditorInfo
import androidx.annotation.StringRes
import com.goldenageretro.launcher.R

/** Keyboard character page modes. */
internal enum class TypewriterLayer {
    ALPHA,
    NUMERIC,
    SYMBOLS,
}

/** Shift / Caps Lock modifier state machine. */
internal enum class TypewriterShiftState {
    OFF,
    SHIFT_ONCE,
    CAPS_LOCK,
    ;

    val uppercase: Boolean get() = this != OFF
}

/** Visual silhouette of a keycap, mapping to blank WebP sprites in `assets/typewriter/keycaps/`. */
internal enum class TypewriterKeyStyle {
    ROUND,
    NARROW,
    WIDE,
    SEARCH,
    SPACE,
    UTILITY,
}

/** Authoritative action executed when a typewriter key is pressed. */
internal sealed interface TypewriterKeyAction {
    data class Text(val value: String) : TypewriterKeyAction
    data object Shift : TypewriterKeyAction
    data object CapsLock : TypewriterKeyAction
    data object Backspace : TypewriterKeyAction
    data object ForwardDelete : TypewriterKeyAction
    data object Space : TypewriterKeyAction
    data object PrimarySubmit : TypewriterKeyAction
    data class SwitchLayer(val target: TypewriterLayer) : TypewriterKeyAction
    data object CursorLeft : TypewriterKeyAction
    data object CursorRight : TypewriterKeyAction
    data object ToggleEditTools : TypewriterKeyAction
    data object Copy : TypewriterKeyAction
    data object Cut : TypewriterKeyAction
    data object Paste : TypewriterKeyAction
    data object SelectAll : TypewriterKeyAction
    data object Voice : TypewriterKeyAction
    data object UseAndroidKeyboard : TypewriterKeyAction
    data object Dismiss : TypewriterKeyAction
}

/** Single key descriptor in the mechanical typewriter grid. */
internal data class TypewriterKeySpec(
    val id: String,
    val label: String,
    @StringRes val descriptionRes: Int? = null,
    val action: TypewriterKeyAction,
    val style: TypewriterKeyStyle = TypewriterKeyStyle.ROUND,
    val weight: Float = 1f,
    /** Normalized horizontal origin (-1f = far left basket slot, 0f = center, +1f = far right). */
    val basketSlot: Float = 0f,
    val triggersTypebar: Boolean = false,
    val repeatable: Boolean = false,
    val activeHighlight: Boolean = false,
)

/**
 * Pure, JVM-testable mechanical keyboard layout generator and modifier state machine.
 */
internal object TypewriterLayouts {

    fun nextShiftOnTap(current: TypewriterShiftState, doubleTap: Boolean): TypewriterShiftState = when {
        doubleTap -> TypewriterShiftState.CAPS_LOCK
        current == TypewriterShiftState.OFF -> TypewriterShiftState.SHIFT_ONCE
        else -> TypewriterShiftState.OFF
    }

    fun nextShiftAfterCharacter(current: TypewriterShiftState): TypewriterShiftState =
        if (current == TypewriterShiftState.SHIFT_ONCE) TypewriterShiftState.OFF else current

    fun primaryActionLabel(imeOptions: Int, multiline: Boolean): String {
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        return when (action) {
            EditorInfo.IME_ACTION_SEARCH -> "SEARCH"
            EditorInfo.IME_ACTION_SEND -> "SEND"
            EditorInfo.IME_ACTION_GO -> "GO"
            EditorInfo.IME_ACTION_NEXT -> "NEXT"
            EditorInfo.IME_ACTION_DONE -> "DONE"
            else -> if (multiline) "RETURN" else "ENTER"
        }
    }

    fun isSearchLikeAction(imeOptions: Int): Boolean {
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        return action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_GO
    }

    fun buildRows(
        layer: TypewriterLayer,
        shift: TypewriterShiftState,
        includeNumberRow: Boolean,
        imeOptions: Int,
        multiline: Boolean,
        voiceAvailable: Boolean,
        editToolsOpen: Boolean,
    ): List<List<TypewriterKeySpec>> {
        val rows = ArrayList<List<TypewriterKeySpec>>(5)
        when (layer) {
            TypewriterLayer.ALPHA -> {
                if (includeNumberRow) {
                    rows.add(charRow("num", listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")))
                }
                val r1 = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
                val r2 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
                val r3 = listOf("z", "x", "c", "v", "b", "n", "m")
                rows.add(charRow("r1", r1.map { if (shift.uppercase) it.uppercase() else it }))
                rows.add(charRow("r2", r2.map { if (shift.uppercase) it.uppercase() else it }))
                val row3 = ArrayList<TypewriterKeySpec>(9)
                val shiftLabel = when (shift) {
                    TypewriterShiftState.OFF -> "⇧"
                    TypewriterShiftState.SHIFT_ONCE -> "⇧"
                    TypewriterShiftState.CAPS_LOCK -> "CAPS"
                }
                row3.add(
                    TypewriterKeySpec(
                        id = "shift",
                        label = shiftLabel,
                        descriptionRes = if (shift == TypewriterShiftState.CAPS_LOCK) R.string.typewriter_key_caps_on else R.string.typewriter_key_shift,
                        action = TypewriterKeyAction.Shift,
                        style = TypewriterKeyStyle.NARROW,
                        weight = 1.45f,
                        basketSlot = -0.92f,
                        activeHighlight = shift != TypewriterShiftState.OFF,
                    ),
                )
                row3.addAll(charRow("r3", r3.map { if (shift.uppercase) it.uppercase() else it }))
                row3.add(
                    TypewriterKeySpec(
                        id = "backspace",
                        label = "⌫",
                        descriptionRes = R.string.typewriter_key_backspace,
                        action = TypewriterKeyAction.Backspace,
                        style = TypewriterKeyStyle.NARROW,
                        weight = 1.45f,
                        basketSlot = 0.92f,
                        repeatable = true,
                    ),
                )
                rows.add(row3)
            }
            TypewriterLayer.NUMERIC -> {
                rows.add(charRow("n1", listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")))
                rows.add(charRow("n2", listOf("-", "/", ":", ";", "(", ")", "$", "&", "@", "\"")))
                val row3 = ArrayList<TypewriterKeySpec>(9)
                row3.add(
                    TypewriterKeySpec(
                        id = "to_sym",
                        label = "#+=",
                        descriptionRes = R.string.typewriter_key_symbols,
                        action = TypewriterKeyAction.SwitchLayer(TypewriterLayer.SYMBOLS),
                        style = TypewriterKeyStyle.NARROW,
                        weight = 1.45f,
                        basketSlot = -0.92f,
                    ),
                )
                row3.addAll(charRow("n3", listOf(".", ",", "?", "!", "'", "_", "-")))
                row3.add(
                    TypewriterKeySpec(
                        id = "backspace",
                        label = "⌫",
                        descriptionRes = R.string.typewriter_key_backspace,
                        action = TypewriterKeyAction.Backspace,
                        style = TypewriterKeyStyle.NARROW,
                        weight = 1.45f,
                        basketSlot = 0.92f,
                        repeatable = true,
                    ),
                )
                rows.add(row3)
            }
            TypewriterLayer.SYMBOLS -> {
                rows.add(charRow("s1", listOf("[", "]", "{", "}", "#", "%", "^", "*", "+", "=")))
                rows.add(charRow("s2", listOf("_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•")))
                val row3 = ArrayList<TypewriterKeySpec>(9)
                row3.add(
                    TypewriterKeySpec(
                        id = "to_num",
                        label = "123",
                        descriptionRes = R.string.typewriter_key_numbers,
                        action = TypewriterKeyAction.SwitchLayer(TypewriterLayer.NUMERIC),
                        style = TypewriterKeyStyle.NARROW,
                        weight = 1.45f,
                        basketSlot = -0.92f,
                    ),
                )
                row3.addAll(charRow("s3", listOf(".", ",", "?", "!", "'", "\"", "/")))
                row3.add(
                    TypewriterKeySpec(
                        id = "backspace",
                        label = "⌫",
                        descriptionRes = R.string.typewriter_key_backspace,
                        action = TypewriterKeyAction.Backspace,
                        style = TypewriterKeyStyle.NARROW,
                        weight = 1.45f,
                        basketSlot = 0.92f,
                        repeatable = true,
                    ),
                )
                rows.add(row3)
            }
        }
        rows.add(buildBottomRow(layer, imeOptions, multiline, voiceAvailable, editToolsOpen))
        return rows
    }

    private fun buildBottomRow(
        layer: TypewriterLayer,
        imeOptions: Int,
        multiline: Boolean,
        voiceAvailable: Boolean,
        editToolsOpen: Boolean,
    ): List<TypewriterKeySpec> {
        val row = ArrayList<TypewriterKeySpec>(7)
        val toggleTarget = if (layer == TypewriterLayer.ALPHA) TypewriterLayer.NUMERIC else TypewriterLayer.ALPHA
        val toggleLabel = if (layer == TypewriterLayer.ALPHA) "123" else "ABC"
        row.add(
            TypewriterKeySpec(
                id = "layer_toggle",
                label = toggleLabel,
                descriptionRes = if (layer == TypewriterLayer.ALPHA) R.string.typewriter_key_numbers_symbols else R.string.typewriter_key_letters,
                action = TypewriterKeyAction.SwitchLayer(toggleTarget),
                style = TypewriterKeyStyle.NARROW,
                weight = 1.25f,
                basketSlot = -0.88f,
            ),
        )
        row.add(
            TypewriterKeySpec(
                id = "android_ime",
                label = "ANDROID",
                descriptionRes = R.string.typewriter_key_use_android,
                action = TypewriterKeyAction.UseAndroidKeyboard,
                style = TypewriterKeyStyle.UTILITY,
                weight = 1.55f,
                basketSlot = -0.60f,
            ),
        )
        row.add(
            TypewriterKeySpec(
                id = "edit_tools",
                label = "◀▶",
                descriptionRes = R.string.typewriter_key_edit_tools,
                action = TypewriterKeyAction.ToggleEditTools,
                style = TypewriterKeyStyle.NARROW,
                weight = 1.05f,
                basketSlot = -0.35f,
                activeHighlight = editToolsOpen,
            ),
        )
        row.add(
            TypewriterKeySpec(
                id = "space",
                label = "SPACE",
                descriptionRes = R.string.typewriter_key_space,
                action = TypewriterKeyAction.Space,
                style = TypewriterKeyStyle.SPACE,
                weight = 3.2f,
                basketSlot = 0f,
                repeatable = true,
            ),
        )
        if (voiceAvailable) {
            row.add(
                TypewriterKeySpec(
                    id = "voice",
                    label = "🎙",
                    descriptionRes = R.string.typewriter_key_voice,
                    action = TypewriterKeyAction.Voice,
                    style = TypewriterKeyStyle.NARROW,
                    weight = 0.95f,
                    basketSlot = 0.45f,
                ),
            )
        }
        val submitLabel = primaryActionLabel(imeOptions, multiline)
        row.add(
            TypewriterKeySpec(
                id = "primary_submit",
                label = submitLabel,
                descriptionRes = null,
                action = TypewriterKeyAction.PrimarySubmit,
                style = TypewriterKeyStyle.SEARCH,
                weight = 1.85f,
                basketSlot = 0.72f,
            ),
        )
        row.add(
            TypewriterKeySpec(
                id = "dismiss",
                label = "✕",
                descriptionRes = R.string.typewriter_key_close,
                action = TypewriterKeyAction.Dismiss,
                style = TypewriterKeyStyle.NARROW,
                weight = 0.95f,
                basketSlot = 0.95f,
            ),
        )
        return row
    }

    fun buildEditToolRow(): List<TypewriterKeySpec> = listOf(
        TypewriterKeySpec("cur_left", "◀", R.string.typewriter_key_cursor_left, TypewriterKeyAction.CursorLeft, TypewriterKeyStyle.NARROW, 1f, -0.7f, repeatable = true),
        TypewriterKeySpec("cur_right", "▶", R.string.typewriter_key_cursor_right, TypewriterKeyAction.CursorRight, TypewriterKeyStyle.NARROW, 1f, -0.45f, repeatable = true),
        TypewriterKeySpec("sel_all", "ALL", R.string.typewriter_key_select_all, TypewriterKeyAction.SelectAll, TypewriterKeyStyle.NARROW, 1.1f, -0.2f),
        TypewriterKeySpec("cut", "CUT", R.string.typewriter_key_cut, TypewriterKeyAction.Cut, TypewriterKeyStyle.NARROW, 1.1f, 0.05f),
        TypewriterKeySpec("copy", "COPY", R.string.typewriter_key_copy, TypewriterKeyAction.Copy, TypewriterKeyStyle.NARROW, 1.15f, 0.3f),
        TypewriterKeySpec("paste", "PASTE", R.string.typewriter_key_paste, TypewriterKeyAction.Paste, TypewriterKeyStyle.NARROW, 1.25f, 0.55f),
        TypewriterKeySpec("fwd_del", "DEL", R.string.typewriter_key_delete_forward, TypewriterKeyAction.ForwardDelete, TypewriterKeyStyle.NARROW, 1.1f, 0.8f, repeatable = true),
        TypewriterKeySpec("caps", "CAPS", R.string.typewriter_key_caps_toggle, TypewriterKeyAction.CapsLock, TypewriterKeyStyle.NARROW, 1.15f, 0.92f),
    )

    private fun charRow(prefix: String, chars: List<String>): List<TypewriterKeySpec> {
        val count = chars.size.coerceAtLeast(1)
        return chars.mapIndexed { i, ch ->
            val slot = if (count == 1) 0f else ((i.toFloat() / (count - 1).toFloat()) * 2f - 1f) * 0.88f
            TypewriterKeySpec(
                id = "${prefix}_$i",
                label = ch,
                descriptionRes = null,
                action = TypewriterKeyAction.Text(ch),
                style = TypewriterKeyStyle.ROUND,
                weight = 1f,
                basketSlot = slot,
                triggersTypebar = true,
            )
        }
    }
}
