/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import org.json.JSONObject

/** One bounded command for the existing main-button fill; null color means Undo. Never carries authorization. */
internal data class ThemeColorCommand(val id: String, val expected: Long, val color: String?) {
    fun json(): JSONObject = JSONObject().put("id", id).put("revision", expected)
        .put("action", if (color == null) "undo" else "set").also { if (color != null) it.put("color", color) }

    /** A completed duplicate is read-only; other stale or native-owned Undo work is refused. */
    fun admission(state: ThemeColorState, receipt: ThemeColorReceipt?): ThemeColorOutcome? = when {
        receipt?.command?.id == id -> if (receipt.command == this) ThemeColorOutcome("saved", state, true)
            else ThemeColorOutcome("conflict", state)
        expected != state.revision -> ThemeColorOutcome("conflict", state)
        color == null && !state.canUndo -> ThemeColorOutcome("nothingToUndo", state)
        else -> null
    }

    companion object {
        const val KEY = "el.primaryButton.fill"
        const val MAX_BYTES = 512
        fun read(body: JSONObject?): ThemeColorCommand? {
            body ?: return null
            val id = body.opt("id") as? String ?: return null
            val revision = body.opt("revision")
            if (!id.matches(Regex("[0-9a-f]{32}")) || revision !is Long && revision !is Int) return null
            val expected = (revision as Number).toLong().takeIf { it >= 0 } ?: return null
            val action = body.opt("action") as? String ?: return null
            val keys = body.keys().asSequence().toSet()
            if (action == "undo" && keys == setOf("action", "id", "revision")) {
                return ThemeColorCommand(id, expected, null)
            }
            if (action != "set" || keys != setOf("action", "id", "revision", "color")) return null
            val color = body.opt("color") as? String ?: return null
            if (!color.matches(Regex("#[0-9a-fA-F]{6}"))) return null
            return ThemeColorCommand(id, expected, color.uppercase(java.util.Locale.ROOT))
        }
    }
}

internal data class ThemeColorReceipt(val command: ThemeColorCommand, val revision: Long) {
    fun json(): JSONObject = JSONObject().put("command", command.json()).put("revision", revision)
}

/** The picker seed is presentation only; desired/effective may keep the existing no-fill value. */
internal data class ThemeColorState(val revision: Long, val color: String, val effective: String, val canUndo: Boolean,
    val pickerColor: String = color)
internal data class ThemeColorOutcome(val status: String, val state: ThemeColorState?, val replayed: Boolean = false)
